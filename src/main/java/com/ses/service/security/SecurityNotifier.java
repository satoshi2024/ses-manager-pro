package com.ses.service.security;

import com.ses.common.constant.NotificationLinks;
import com.ses.common.constant.StatusConstants;
import com.ses.config.OidcSecurityProperties;
import com.ses.entity.SysUser;
import com.ses.mapper.SysUserMapper;
import com.ses.service.NotificationService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.MessageSource;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Component;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * 口座の安全に関わる出来事のアプリ内の通知（ENT-AUTH-D B3・B4・D4）。本人（と、管理者の操作なら全管理者）へ送る。
 *
 * <ul>
 *   <li>対象が管理者の操作の通知は、操作と同じ transaction で書く（失われない）。それ以外は、transaction の中なら commit の後に送る（取り消された操作を通知しない）。送るのは別の thread（{@code taskExecutor}）で、宛先ごとに {@code REQUIRES_NEW} の transaction と
 *       設定の tenant の文脈で書く（{@code FeatureEnablementNotifier} と同じ規則）。</li>
 *   <li>通知の失敗は操作の結果を変えない（log だけ）。操作の記録は別に必須監査が残る。</li>
 *   <li>遷移先（link_url）は出来事ごとに付ける（#1006）。管理者のアカウント変更は、管理者宛は利用者管理、
 *       本人宛は自分の安全の設定（管理者から外された本人は利用者管理を開けない）、認証アプリ関連の本人宛も自分の安全の設定、管理者宛で監査確認が要るものは監査ログ。安全な遷移先が無い出来事（設定コード完了・停止解除）は
 *       link なしとし、画面では押せる見た目にしない。自分の安全の設定は、認証アプリを使えない本人には404になるため、
 *       通知を読む時に開けるかを判定して遷移先を外す（{@code NotificationServiceImpl}）。</li>
 *   <li>本人宛で、menu に結ばない（通知の一覧は、この種類の本人宛を menu の有無に依らず出す。{@code NotificationMapper}）。</li>
 *   <li>文言に secret・code を入れない。管理者宛で対象を確かめる必要がある通知だけ、画面に出ない内部の
 *       利用者IDではなくログインIDと氏名を出す（#537。対象を確認できない時はIDも出さず監査へ案内する）。</li>
 *   <li>SMTP を設定した構成では、同じ宛先へメールも送る（{@link SecurityMailNotifier}。commit の後・別の thread。ENT-AUTH-F1
 *       裁定10）。ただし対象のログインID・氏名は画面の通知だけに出し、メールは対象を名指しせず監査の記録へ案内する
 *       別文言にする（PR #693 review。メールは転送・保管の経路が画面より広い）。</li>
 * </ul>
 */
@Slf4j
@Component
public class SecurityNotifier {

    /** 通知の種類（{@code t_notification.type}）。 */
    public static final String NOTIFICATION_TYPE = "ACCOUNT_SECURITY";

    private final ObjectProvider<NotificationService> notificationService;
    private final ObjectProvider<PlatformTransactionManager> transactionManager;
    private final SysUserMapper sysUserMapper;
    private final OidcSecurityProperties oidcProperties;
    private final MessageSource messageSource;
    private final ObjectProvider<TaskExecutor> taskExecutor;

    public SecurityNotifier(ObjectProvider<NotificationService> notificationService,
                            ObjectProvider<PlatformTransactionManager> transactionManager, SysUserMapper sysUserMapper,
                            OidcSecurityProperties oidcProperties, MessageSource messageSource,
                            @Qualifier("taskExecutor") ObjectProvider<TaskExecutor> taskExecutor) {
        this.taskExecutor = taskExecutor;
        this.notificationService = notificationService;
        this.transactionManager = transactionManager;
        this.sysUserMapper = sysUserMapper;
        this.oidcProperties = oidcProperties;
        this.messageSource = messageSource;
    }

    /** SMTP を設定した構成のメール（ENT-AUTH-F1 裁定10。未配線・SMTP 未設定なら送らない）。 */
    private SecurityMailNotifier mailNotifier;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setMailNotifier(SecurityMailNotifier mailNotifier) {
        this.mailNotifier = mailNotifier;
    }

    /** 回復コードを使った（本人へ）。 */
    public void recoveryCodeUsed(Long userId, int remaining, Long recoveryCodeId) {
        send(() -> List.of(userId), "securityNotice.recoveryCodeUsed.title", "securityNotice.recoveryCodeUsed.message",
                new Object[]{remaining}, "RECOVERY_CODE_USED:" + recoveryCodeId, NotificationLinks.SECURITY_SETTINGS);
    }

    /** 回復コードを作り直した（本人へ）。 */
    public void recoveryCodesReissued(Long userId, LocalDateTime at) {
        send(() -> List.of(userId), "securityNotice.recoveryCodesReissued.title",
                "securityNotice.recoveryCodesReissued.message", new Object[0], "RECOVERY_CODES_REISSUED:" + at, NotificationLinks.SECURITY_SETTINGS);
    }

    /** 認証アプリを登録した・登録し直した（本人へ）。 */
    public void authenticatorRegistered(Long userId, LocalDateTime at) {
        send(() -> List.of(userId), "securityNotice.authenticatorRegistered.title",
                "securityNotice.authenticatorRegistered.message", new Object[0], "AUTHENTICATOR_REGISTERED:" + at, NotificationLinks.SECURITY_SETTINGS);
    }

    /** 確認コードの誤りが続いて、確認を一時的に止めた（本人へ。パスワードを知る他人が試している可能性）。 */
    public void secondFactorLocked(Long userId, LocalDateTime lockedUntil) {
        send(() -> List.of(userId), "securityNotice.secondFactorLocked.title", "securityNotice.secondFactorLocked.message",
                new Object[0], "SECOND_FACTOR_LOCKED:" + lockedUntil, NotificationLinks.SECURITY_SETTINGS);
    }

    /** 確認コードの誤りが1日の上限に達して、確認を止めた（本人と、有効な管理者全員へ。管理者が解除できる）。 */
    public void secondFactorStopped(Long userId, LocalDateTime until) {
        send(() -> List.of(userId), "securityNotice.secondFactorStopped.title", "securityNotice.secondFactorStopped.message",
                new Object[0], "SECOND_FACTOR_STOPPED:" + until, NotificationLinks.SECURITY_SETTINGS);
        UserMessage stopped = userMessage("securityNotice.secondFactorStoppedAdmin.message", userId);
        send(() -> administratorsExcept(userId), "securityNotice.secondFactorStoppedAdmin.title",
                stopped.key(), stopped.args(),
                "SECOND_FACTOR_STOPPED_ADMIN:" + userId + ":" + until,
                stopped.mailKey(), new Object[0], NotificationLinks.USER_LIST);
    }

    /** 管理者が利用者の認証アプリの登録を解除した（本人と、有効な管理者全員へ）。 */
    public void authenticatorResetByAdministrator(Long targetUserId, LocalDateTime at) {
        send(() -> List.of(targetUserId), "securityNotice.authenticatorReset.title", "securityNotice.authenticatorReset.message",
                new Object[0], "AUTHENTICATOR_RESET:" + at, NotificationLinks.SECURITY_SETTINGS);
        UserMessage reset = userMessage("securityNotice.authenticatorResetAdmin.message", targetUserId);
        send(() -> administratorsExcept(targetUserId), "securityNotice.authenticatorResetAdmin.title",
                reset.key(), reset.args(),
                "AUTHENTICATOR_RESET_ADMIN:" + targetUserId + ":" + at,
                reset.mailKey(), new Object[0], NotificationLinks.AUDIT_LOG);
    }

    /** 管理者の口座（設定コードの発行・認証アプリの解除・停止の解除・role・権限 group・有効化）を別の管理者が変えた（本人と全ての管理者へ）。 */
    public void administratorAccountChanged(Long targetUserId, AccountSecurityEventType event, LocalDateTime at) {
        sendNow(() -> List.of(targetUserId), "securityNotice.accountChanged.title", event.isCooling()
                        ? "securityNotice.accountChanged.message" : "securityNotice.accountChanged.messageWithoutCooling",
                new Object[0], "ACCOUNT_" + event.name() + ":" + at, NotificationLinks.SECURITY_SETTINGS);
        UserMessage changed = userMessage("securityNotice.accountChangedAdmin.message", targetUserId);
        sendNow(() -> administratorsExcept(targetUserId), "securityNotice.accountChangedAdmin.title",
                changed.key(), changed.args(),
                "ACCOUNT_ADMIN_" + event.name() + ":" + targetUserId + ":" + at,
                changed.mailKey(), new Object[0], NotificationLinks.USER_LIST);
    }

    /** 設定コードで、パスワードか認証アプリが設定された（本人へ。本人でなければ、コードか本人の資格情報が漏れている）。 */
    public void activationCompleted(Long userId, LocalDateTime at) {
        send(() -> List.of(userId), "securityNotice.activationCompleted.title", "securityNotice.activationCompleted.message",
                new Object[0], "ACTIVATION_COMPLETED:" + at, null);
    }

    /** 配備の設定による緊急の入口が開いた（有効な管理者全員へ。ticket ごとに1回）。 */
    public void emergencyAccessOpened(String ticket, LocalDateTime until) {
        send(() -> administratorsExcept(null), "securityNotice.emergencyAccessOpened.title",
                "securityNotice.emergencyAccessOpened.message", new Object[]{until.toString().replace('T', ' ')},
                "EMERGENCY_ACCESS_OPENED:" + ticket, NotificationLinks.AUDIT_LOG);
    }

    /** 配備の設定を外した再起動で、緊急の入口を期限の前に閉じた（有効な管理者全員へ。ticket ごとに1回）。 */
    public void emergencyAccessClosed(String ticket) {
        send(() -> administratorsExcept(null), "securityNotice.emergencyAccessClosed.title",
                "securityNotice.emergencyAccessClosed.message", new Object[0], "EMERGENCY_ACCESS_CLOSED:" + ticket, NotificationLinks.AUDIT_LOG);
    }

    /** 本番の管理者の人数が足りないまま起動した（有効な管理者全員へ。1日1回まで）。 */
    public void administratorsShort(java.time.LocalDate day) {
        send(() -> administratorsExcept(null), "securityNotice.administratorsShort.title",
                "securityNotice.administratorsShort.message", new Object[0], "ADMINISTRATORS_SHORT:" + day, NotificationLinks.USER_LIST);
    }

    /** 管理者がログインの停止を解除した（本人へ）。 */
    public void loginStopReleased(Long userId, LocalDateTime at) {
        send(() -> List.of(userId), "securityNotice.loginStopReleased.title", "securityNotice.loginStopReleased.message",
                new Object[0], "LOGIN_STOP_RELEASED:" + at, null);
    }

    /**
     * 対象利用者を示す画面の文言と引数（対象を確認できない時は内部IDを出さない別文言）と、
     * 対象を名指ししないメールの文言（{@code messageKey + "Mail"}。引数なし）。
     */
    private record UserMessage(String key, Object[] args, String mailKey) {
    }

    /**
     * 管理者宛の対象表示（#537）。内部の利用者IDは利用者管理の画面にも出ず誰か確かめられないため、
     * ログインIDと氏名で出す。対象が居ない・照会できない時は、IDで補わず監査の記録へ案内する文言
     * （{@code messageKey + "UnknownUser"}）にし、通知の失敗で操作の結果も変えない。
     * 行の競合と transaction の例外だけは {@link #sendNow} と同じく握らない。
     */
    private UserMessage userMessage(String messageKey, Long userId) {
        String display = null;
        try {
            SysUser user = userId == null ? null : sysUserMapper.selectByIdAndTenant(userId, tenantId());
            if (user != null) {
                String loginId = StringUtils.hasText(user.getUsername()) ? user.getUsername().trim() : null;
                String realName = StringUtils.hasText(user.getRealName()) ? user.getRealName().trim() : null;
                display = loginId == null ? realName
                        : realName == null || realName.equals(loginId) ? loginId
                        : loginId + "（" + realName + "）";
            }
        } catch (PessimisticLockingFailureException | TransactionException e) {
            throw e;
        } catch (RuntimeException e) {
            log.warn("[口座の安全] 通知の対象を照会できません: event={} exceptionClass={}",
                    messageKey, e.getClass().getSimpleName());
        }
        return display == null
                ? new UserMessage(messageKey + "UnknownUser", new Object[0], messageKey + "Mail")
                : new UserMessage(messageKey, new Object[]{display}, messageKey + "Mail");
    }

    private List<Long> administratorsExcept(Long userId) {
        List<Long> administrators = new ArrayList<>();
        for (SysUser administrator : sysUserMapper.selectActiveByRoleAndTenant(StatusConstants.ROLE_ADMIN, tenantId())) {
            if (administrator != null && administrator.getId() != null && !administrator.getId().equals(userId)) {
                administrators.add(administrator.getId());
            }
        }
        return administrators;
    }

    /** @param recipients 宛先（送る時に照会する。照会の失敗も通知の失敗として扱い、操作を取り消さない） */
    private void send(Supplier<List<Long>> recipients, String titleKey, String messageKey, Object[] args, String dedupeKey,
                      String linkUrl) {
        send(recipients, titleKey, messageKey, args, dedupeKey, messageKey, args, linkUrl);
    }

    /** @param mailMessageKey メールの本文（対象を名指しする通知は画面と分ける） */
    private void send(Supplier<List<Long>> recipients, String titleKey, String messageKey, Object[] args, String dedupeKey,
                      String mailMessageKey, Object[] mailArgs, String linkUrl) {
        Runnable delivery = () -> deliver(recipients, titleKey, messageKey, args, dedupeKey, mailMessageKey, mailArgs, linkUrl);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    dispatch(delivery, titleKey);
                }
            });
        } else {
            dispatch(delivery, titleKey);
        }
    }

    /**
     * 要求の thread と別の thread で送る。commit の後でも要求の thread は接続を持ったままで、そこで送ると1つの要求が接続を2本持つ
     * （pool を超える並行の登録で互いを待って詰まる。ENT-AUTH-E B18）。送れなくても操作の結果は変えない。{@code taskExecutor} が満杯だと
     * 呼出元の thread で実行しようとするため、その時は送らずに log に残す（操作の記録は監査に残っている）。
     */
    private void dispatch(Runnable delivery, String titleKey) {
        TaskExecutor executor = taskExecutor == null ? null : taskExecutor.getIfAvailable();
        if (executor == null) {
            delivery.run();
            return;
        }
        Thread caller = Thread.currentThread();
        AtomicBoolean submitting = new AtomicBoolean(true);
        try {
            executor.execute(() -> {
                if (submitting.get() && Thread.currentThread() == caller) {
                    log.warn("[口座の安全] 非同期の処理が混んでいるため通知を送れません: event={}", titleKey);
                    return;
                }
                delivery.run();
            });
        } catch (RuntimeException e) {
            log.warn("[口座の安全] 通知を始められません: event={} exceptionClass={}", titleKey, e.getClass().getSimpleName());
        } finally {
            submitting.set(false);
        }
    }

    /**
     * 対象が管理者の操作の通知。操作と同じ transaction の savepoint で書く（ENT-AUTH-E2 P3-7）。非同期の処理を埋めてから操作して通知を
     * 失わせることができず、別の接続も取らない。書けなくても操作の結果は変えない（savepoint へ戻す。記録と監査は残る）。
     *
     * <p>行の競合と transaction の例外だけは握らず、操作全体を失敗させる（409。E3 P2-B）。MySQL の deadlock は transaction 全体を戻すため、
     * savepoint も消えている。握ると、役割の変更・記録・必須監査が全て消えたまま、画面は成功と答える。</p>
     */
    private void sendNow(Supplier<List<Long>> recipients, String titleKey, String messageKey, Object[] args, String dedupeKey,
                         String linkUrl) {
        sendNow(recipients, titleKey, messageKey, args, dedupeKey, messageKey, args, linkUrl);
    }

    private void sendNow(Supplier<List<Long>> recipients, String titleKey, String messageKey, Object[] args, String dedupeKey,
                         String mailMessageKey, Object[] mailArgs, String linkUrl) {
        NotificationService notifications = notificationService.getIfAvailable();
        if (notifications == null) {
            return;
        }
        List<Long> targets;
        try {
            targets = recipients.get();
        } catch (RuntimeException e) {
            log.warn("[口座の安全] 通知の宛先を照会できません: event={} exceptionClass={}", titleKey, e.getClass().getSimpleName());
            return;
        }
        // #1230: 画面の通知は日本語で解決して保存せず、題名・本文ともkey形式で保存し
        // 表示時に閲覧者の言語で解決する。題名に引数は要らない（対象者名等を題名列へ残さない）。
        // メールは従来どおりkeyから解決して送る（SecurityMailNotifier）。
        String title = com.ses.service.notification.NotificationMessageText.keyForm(titleKey);
        String body = com.ses.service.notification.NotificationMessageText.keyForm(messageKey, args);
        for (Long userId : new LinkedHashSet<>(targets)) {
            try {
                AccountingTenantContextHolder.runWithTenant(tenantId(), () -> notifications.publishToUserAndGetOutboxIdWithoutDispatch(
                        userId, NOTIFICATION_TYPE, title, body, linkUrl, "SECURITY:" + dedupeKey + ":" + userId, null));
            } catch (PessimisticLockingFailureException | TransactionException e) {
                throw new CannotAcquireLockException("口座の安全の通知を書く間に行の競合が起きました", e);
            } catch (RuntimeException e) {
                log.warn("[口座の安全] 通知を登録できません: event={} exceptionClass={}", titleKey, e.getClass().getSimpleName());
            }
        }
        // メールは操作の commit の後に別の thread で送る（取り消された操作を知らせない・送信の失敗で操作を戻さない）
        Set<Long> mailTargets = new LinkedHashSet<>(targets);
        mailTargets.removeIf(Objects::isNull);
        if (mailEnabled() && !mailTargets.isEmpty()) {
            Runnable mail = () -> mail(mailTargets, titleKey, mailMessageKey, mailArgs);
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        dispatch(mail, titleKey);
                    }
                });
            } else {
                dispatch(mail, titleKey);
            }
        }
    }

    private boolean mailEnabled() {
        SecurityMailNotifier mailer = mailNotifier;
        return mailer != null && mailer.enabled();
    }

    /** 宛先へメールを送る（SMTP を設定した構成だけ。失敗は log だけで、通知と操作の結果を変えない）。 */
    private void mail(Set<Long> recipients, String titleKey, String messageKey, Object[] args) {
        SecurityMailNotifier mailer = mailNotifier;
        if (mailer == null || !mailer.enabled() || recipients.isEmpty()) {
            return;
        }
        try {
            mailer.deliver(recipients, titleKey, messageKey, args);
        } catch (RuntimeException e) {
            log.warn("[口座の安全] メールを送れません: event={} exceptionClass={}", titleKey, e.getClass().getSimpleName());
        }
    }

    private void deliver(Supplier<List<Long>> recipientLookup, String titleKey, String messageKey, Object[] args, String dedupeKey,
                         String mailMessageKey, Object[] mailArgs, String linkUrl) {
        NotificationService notifications = notificationService.getIfAvailable();
        if (notifications == null && !mailEnabled()) {
            return;
        }
        Set<Long> recipients = new LinkedHashSet<>();
        try {
            inNewTransaction(() -> recipients.addAll(recipientLookup.get()));
            recipients.removeIf(Objects::isNull);
        } catch (RuntimeException e) {
            log.warn("[口座の安全] 通知の宛先を照会できません: event={} exceptionClass={}", titleKey, e.getClass().getSimpleName());
            return;
        }
        // #1230: 画面の通知は日本語で解決して保存せず、題名・本文ともkey形式で保存し
        // 表示時に閲覧者の言語で解決する。題名に引数は要らない（対象者名等を題名列へ残さない）。
        // メールは従来どおりkeyから解決して送る（SecurityMailNotifier）。
        String title = com.ses.service.notification.NotificationMessageText.keyForm(titleKey);
        String body = com.ses.service.notification.NotificationMessageText.keyForm(messageKey, args);
        for (Long userId : notifications == null ? Set.<Long>of() : recipients) {
            try {
                // 登録だけを行い、配信は outbox の job（毎分。tenant の文脈を持つ）に任せる。ここで配信すると、commit の後の（文脈の外の）
                // 配信の失敗を登録の失敗と取り違え、webhook の送信の間この thread が接続を持つ（ENT-AUTH-E4）
                inNewTransaction(() -> AccountingTenantContextHolder.runWithTenant(tenantId(),
                        () -> notifications.publishToUserAndGetOutboxIdWithoutDispatch(userId, NOTIFICATION_TYPE, title, body, linkUrl,
                                "SECURITY:" + dedupeKey + ":" + userId, null)));
            } catch (RuntimeException e) {
                log.warn("[口座の安全] 通知を登録できません: event={} exceptionClass={}", titleKey,
                        e.getClass().getSimpleName());
            }
        }
        mail(recipients, titleKey, mailMessageKey, mailArgs);
    }

    private void inNewTransaction(Runnable action) {
        PlatformTransactionManager manager = transactionManager.getIfAvailable();
        if (manager == null) {
            action.run();
            return;
        }
        TransactionTemplate requiresNew = new TransactionTemplate(manager);
        requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        requiresNew.executeWithoutResult(status -> action.run());
    }

    private String message(String key, Object[] args) {
        try {
            return messageSource.getMessage(key, args, Locale.JAPANESE);
        } catch (RuntimeException e) {
            return key;
        }
    }

    private String tenantId() {
        return StringUtils.hasText(oidcProperties.getTenantId()) ? oidcProperties.getTenantId() : "default";
    }
}
