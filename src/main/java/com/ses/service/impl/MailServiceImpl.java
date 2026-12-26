package com.ses.service.impl;

import com.ses.common.util.TemplateRenderer;
import com.ses.dto.mail.MailAttachment;
import com.ses.dto.mail.MailDispatchResult;
import com.ses.entity.EmailTemplate;
import com.ses.entity.MailDelivery;
import com.ses.mapper.MailDeliveryMapper;
import com.ses.service.EmailTemplateService;
import com.ses.service.MailService;
import com.ses.service.NotificationService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.integration.EmailProviderAdapter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.Map;

/**
 * メール送信サービス実装。
 * SMTP（spring.mail.host）未設定時はドライラン（ログ出力のみ）として動作し、
 * 画面操作を妨げない。送信は@Asyncで非同期実行する。
 */
@Slf4j
@Service
public class MailServiceImpl implements MailService {

    /** send() が返す受付結果の状態。送信の結果（SENT・FAILED・DRY_RUN）は配信履歴に残る。 */
    static final String STATUS_QUEUED = "QUEUED";

    /** URLのクエリに載る1回限りtoken（ポータル招待の受諾リンク等）。配信履歴へは伏せて保存する（#651）。 */
    private static final java.util.regex.Pattern TOKEN_QUERY_PARAMETER = java.util.regex.Pattern.compile(
            "(?i)([?&](?:token|access_token|refresh_token|auth_token|id_token)=)[^\\s&#]+");

    private final EmailTemplateService emailTemplateService;
    private final ObjectProvider<JavaMailSender> mailSenderProvider;
    private final ObjectProvider<NotificationService> notificationServiceProvider;
    private final MailDeliveryMapper mailDeliveryMapper;
    private final String host;
    private final String from;
    @Autowired(required = false)
    private EmailProviderAdapter emailProviderAdapter;
    /** メール送信失敗通知の管理者フォールバック用（#797）。未配線sliceではnull。 */
    @Autowired(required = false)
    private com.ses.mapper.SysUserMapper sysUserMapper;
    /** 差出人の表示名の供給元（company.name）。未配線sliceではnull（#1231）。 */
    @Autowired(required = false)
    private com.ses.service.SystemConfigService systemConfigService;
    /**
     * commit後の受付失敗を配信履歴へ書くためのtransaction manager。
     * afterCommit中のDB書込みは完了済みtransactionのresourceに参加してしまうため、
     * REQUIRES_NEWで書く。未配線slice・単体テストではnull。
     */
    @Autowired(required = false)
    private org.springframework.transaction.PlatformTransactionManager transactionManager;
    /** 差出人の表示名の明示設定（app.mail.from-name / MAIL_FROM_NAME）。空なら会社名設定を使う（#1231）。 */
    @Value("${app.mail.from-name:}")
    private String fromName;

    /**
     * 自分自身のproxy（{@code executeSend} の {@code @Async} を効かせるため）。Spring Framework 6.2 まで、または
     * {@code spring.aop.proxy-target-class=false} では、{@code @EnableAsync} 既定のinterface proxyでbeanはJDK proxyになり
     * {@code MailServiceImpl} 型へ解決できないため、interface型で取得する（RB-PRERUN 2。
     * 実装class型の {@code @Lazy} 自己注入は初回送信時に {@code BeanNotOfRequiredTypeException} になり、配信がQUEUEDのまま残った）。
     * Spring Framework 7 では Spring Boot の {@code spring.aop.proxy-target-class}（既定 true）が {@code @Async} の proxy にも効き、
     * beanはCGLIB proxyになるが、proxyの方式に依らずproxyを通るようinterface型のままにする。
     * Springを使わない単体テストでは注入されずnullのまま。
     */
    @Autowired
    private ObjectProvider<MailService> selfProvider;

    @Autowired
    public MailServiceImpl(EmailTemplateService emailTemplateService,
                           ObjectProvider<JavaMailSender> mailSenderProvider,
                           ObjectProvider<NotificationService> notificationServiceProvider,
                           MailDeliveryMapper mailDeliveryMapper,
                           @Value("${spring.mail.host:}") String host,
                           @Value("${app.mail.from:noreply@example.com}") String from) {
        this.emailTemplateService = emailTemplateService;
        this.mailSenderProvider = mailSenderProvider;
        this.notificationServiceProvider = notificationServiceProvider;
        this.mailDeliveryMapper = mailDeliveryMapper;
        this.host = host;
        this.from = from;
    }

    /** 既存の単体テストおよび簡易利用向け互換コンストラクタ。 */
    public MailServiceImpl(EmailTemplateService emailTemplateService,
                           ObjectProvider<JavaMailSender> mailSenderProvider,
                           ObjectProvider<NotificationService> notificationServiceProvider,
                           String host, String from) {
        this(emailTemplateService, mailSenderProvider, notificationServiceProvider, null, host, from);
    }

    @Override
    public MailDispatchResult sendWithTemplate(Long templateId, Map<String, String> params, String to, Long invoiceId) {
        if (!StringUtils.hasText(to) || !to.contains("@")) {
            throw com.ses.common.exception.BusinessException.of(400, "メール宛先が不正です");
        }
        EmailTemplate template = emailTemplateService.getById(templateId);
        if (template == null) {
            log.warn("メールテンプレートが見つかりません: id={}", templateId);
            throw com.ses.common.exception.BusinessException.of(400, "メールテンプレートが見つかりません: " + templateId);
        }
        assertAllVariablesResolved(template, params);
        String subject = TemplateRenderer.render(template.getSubjectTemplate(), params);
        String body = TemplateRenderer.render(template.getBodyTemplate(), params);
        return send(to, subject, body, invoiceId);
    }

    @Override
    public MailDispatchResult sendWithTemplate(Long templateId, Map<String, String> params, String to,
                                               Long invoiceId, Long contactId, Long opportunityId) {
        return sendWithTemplate(templateId, params, to, invoiceId, contactId, opportunityId, null);
    }

    @Override
    public MailDispatchResult sendWithTemplate(Long templateId, Map<String, String> params, String to,
                                               Long invoiceId, Long contactId, Long opportunityId,
                                               String purpose) {
        if (!StringUtils.hasText(to) || !to.contains("@")) {
            throw com.ses.common.exception.BusinessException.of(400, "メール宛先が不正です");
        }
        EmailTemplate template = emailTemplateService.getById(templateId);
        if (template == null) {
            throw com.ses.common.exception.BusinessException.of(400, "メールテンプレートが見つかりません: " + templateId);
        }
        assertAllVariablesResolved(template, params);
        String subject = TemplateRenderer.render(template.getSubjectTemplate(), params);
        String body = TemplateRenderer.render(template.getBodyTemplate(), params);
        return sendInternal(to, subject, body, invoiceId, contactId, opportunityId, null, purpose);
    }

    /**
     * 未解決変数（未定義・空値）や閉じていない波括弧が残るメールは送らない（#1172）。
     * 「{sender_name}」等の書きかけ文面が客先へ届くと取り消せないため、送信前に止めて変数名を知らせる。
     */
    private static void assertAllVariablesResolved(EmailTemplate template, Map<String, String> params) {
        java.util.List<String> unresolved = com.ses.common.util.EmailTemplateVariables.unresolvedKeys(
                template.getSubjectTemplate(), template.getBodyTemplate(), params);
        boolean malformed = TemplateRenderer.hasMalformedBraces(template.getSubjectTemplate())
                || TemplateRenderer.hasMalformedBraces(template.getBodyTemplate());
        if (!unresolved.isEmpty() || malformed) {
            java.util.List<String> names = new java.util.ArrayList<>();
            unresolved.forEach(key -> names.add("{" + key + "}"));
            if (malformed) {
                names.add("{...}");
            }
            throw com.ses.common.exception.BusinessException.of(
                    400, "error.mail.unresolvedVariables", String.join(", ", names));
        }
    }

    @Override
    public MailDispatchResult send(String to, String subject, String body, Long invoiceId) {
        return send(to, subject, body, invoiceId, null, null);
    }

    @Override
    public MailDispatchResult sendWithAttachment(String to, String subject, String body,
                                                 Long invoiceId, MailAttachment attachment) {
        // 空の添付で「添付します」だけのメールを送らない（#1125 fail closed）。
        if (attachment == null || attachment.isEmpty()
                || attachment.fileName() == null || attachment.fileName().isBlank()) {
            throw com.ses.common.exception.BusinessException.of(400, "error.mail.attachmentRequired");
        }
        return sendInternal(to, subject, body, invoiceId, null, null, attachment, null);
    }

    @Override
    public MailDispatchResult sendWithAttachment(String to, String subject, String body,
                                                 Long invoiceId, MailAttachment attachment, String purpose) {
        if (attachment == null || attachment.isEmpty()
                || attachment.fileName() == null || attachment.fileName().isBlank()) {
            throw com.ses.common.exception.BusinessException.of(400, "error.mail.attachmentRequired");
        }
        return sendInternal(to, subject, body, invoiceId, null, null, attachment, purpose);
    }

    @Override
    public MailDispatchResult send(String to, String subject, String body, Long invoiceId,
                                   Long contactId, Long opportunityId) {
        return sendInternal(to, subject, body, invoiceId, contactId, opportunityId, null, null);
    }

    private MailDispatchResult sendInternal(String to, String subject, String body, Long invoiceId,
                                            Long contactId, Long opportunityId,
                                            MailAttachment attachment, String purpose) {
        // recipientはNOT NULL。宛先なしを制約違反（500）にせず業務エラーで返す（#668）。
        if (!StringUtils.hasText(to)) {
            throw com.ses.common.exception.BusinessException.of(400, "error.mail.recipientRequired");
        }
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        MailDelivery delivery = new MailDelivery();
        delivery.setRecipient(to);
        delivery.setSubject(subject == null ? "" : subject);
        // 実送信の本文（招待token入りリンク等）はDBへ残さない。履歴にはtokenを伏せた本文を保存し、
        // 原文は非同期送信へ渡す複製にだけ載せる（#651。招待テーブルがhashだけを保存する設計と揃える）。
        String originalBody = body == null ? "" : body;
        delivery.setBody(redactTokenParameters(originalBody));
        delivery.setStatus(STATUS_QUEUED);
        delivery.setAttemptCount(0);
        delivery.setQueuedAt(java.time.LocalDateTime.now());
        delivery.setInvoiceId(invoiceId);
        delivery.setPurpose(purpose);
        delivery.setContactId(contactId);
        delivery.setOpportunityId(opportunityId);
        if (mailDeliveryMapper != null) {
            mailDeliveryMapper.insert(delivery);
        }
        // 返すのは受付結果（QUEUED）で、送信結果は配信履歴（deliveryId）で追う。非同期threadが書き換える
        // オブジェクトを呼出元と共有しないよう、渡す前に値を固定し、非同期側には複製を渡す（RB-PRERUN 追加 P2-1。
        // 共有すると返却値が QUEUED / DRY_RUN のどちらになるか定まらず、一括督促が送信受付を失敗と数えた）。
        MailDispatchResult accepted = new MailDispatchResult(delivery.getId(), STATUS_QUEUED);
        MailDelivery handoff = copyForSend(delivery);
        handoff.setBody(originalBody);
        handoff.setAttachment(attachment);
        dispatchAfterCommit(handoff, tenantId);
        return accepted;
    }

    /**
     * 実送信（{@code executeSend}）への引き渡しを呼出元transactionのcommit後に行う
     * （PR #1110 review 中1。請求書の承認送付が該当）。
     *
     * <p>宛先解決・PDF生成・配信履歴（QUEUED）のinsertは呼出元transaction内で
     * 終わらせ、失敗すれば承認ごとrollbackする。一方、送信だけは取り消せないため、
     * commit前に非同期送信を始めると、その後の通知処理やcommitの失敗で承認と
     * 「送付済」がrollbackされても顧客へメールが届いてしまう。また非同期側が
     * 未commitの配信履歴行を更新しようとして結果を記録できないこともある。
     * commit後に引き渡せば、rollback時は送信されず、配信履歴もcommit済みの行を
     * 更新できる。transactionが無い呼出（直接API・定時処理等）は従来どおり即時送信する。
     *
     * <p>commit後の非同期受付失敗（executor満杯等）は、確定済みの呼出元結果を
     * 変えないようここで捕捉する。ただし配信履歴をQUEUEDのまま残すと、
     * 送信待ちと区別が付かず失敗が見えないため、FAILED・失敗日時・エラー種別を
     * 配信履歴へ書いて可視化する（再送・手動確認の対象になる）。
     */
    private void dispatchAfterCommit(MailDelivery handoff, String tenantId) {
        Runnable dispatch = () -> {
            // thisで直接呼ぶと@Asyncのproxyを通らず、呼出元のthreadでSMTP送信まで行ってしまう。
            MailService self = selfProvider == null ? null : selfProvider.getIfAvailable();
            if (self != null) {
                self.executeSend(handoff, tenantId);
            } else {
                executeSend(handoff, tenantId); // Springを使わない単体テスト向け（同期実行）
            }
        };
        if (org.springframework.transaction.support.TransactionSynchronizationManager
                        .isActualTransactionActive()
                && org.springframework.transaction.support.TransactionSynchronizationManager
                        .isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager
                    .registerSynchronization(
                            new org.springframework.transaction.support.TransactionSynchronization() {
                                @Override
                                public void afterCommit() {
                                    try {
                                        dispatch.run();
                                    } catch (RuntimeException e) {
                                        log.error("commit後のメール送信受付に失敗しました"
                                                        + "（配信履歴をFAILEDにします）: deliveryId={} errorType={}",
                                                handoff.getId(), e.getClass().getSimpleName());
                                        markDispatchFailed(handoff, e);
                                    }
                                }
                            });
        } else {
            dispatch.run();
        }
    }

    /**
     * commit後の受付失敗を配信履歴へFAILEDとして書く。
     *
     * <p>afterCommitの時点では元のtransactionの接続はまだpoolへ返っておらず、
     * そのままmapperを呼ぶと完了済みtransactionのresourceに参加して書込みが
     * commitされないことがあるため、transaction managerがあればREQUIRES_NEWで書く。
     * 書込み自体が失敗しても、確定済みの呼出元結果を変えないよう例外は外へ出さず、
     * ログだけ残す（その場合はQUEUEDのまま残る）。本文は {@link #persistResult} が
     * tokenを伏せてから書くので、原文がDBへ書き戻ることはない。</p>
     */
    private void markDispatchFailed(MailDelivery handoff, RuntimeException cause) {
        handoff.setStatus("FAILED");
        handoff.setFailedAt(java.time.LocalDateTime.now());
        handoff.setErrorMessage(safeErrorMessage(cause));
        if (mailDeliveryMapper == null) {
            return;
        }
        try {
            if (transactionManager == null) {
                persistResult(handoff);
                return;
            }
            org.springframework.transaction.support.TransactionTemplate requiresNew =
                    new org.springframework.transaction.support.TransactionTemplate(transactionManager);
            requiresNew.setPropagationBehavior(
                    org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            requiresNew.executeWithoutResult(status -> persistResult(handoff));
        } catch (RuntimeException e) {
            log.error("メール受付失敗を配信履歴へ書けませんでした: deliveryId={} errorType={}",
                    handoff.getId(), e.getClass().getSimpleName());
        }
    }

    /** 非同期送信へ渡す配信履歴の複製（呼出元のオブジェクトと状態を共有しない）。 */
    private static MailDelivery copyForSend(MailDelivery source) {
        MailDelivery copy = new MailDelivery();
        copy.setId(source.getId());
        copy.setRecipient(source.getRecipient());
        copy.setSubject(source.getSubject());
        copy.setBody(source.getBody());
        copy.setStatus(source.getStatus());
        copy.setAttemptCount(source.getAttemptCount());
        copy.setErrorMessage(source.getErrorMessage());
        copy.setInvoiceId(source.getInvoiceId());
        copy.setPurpose(source.getPurpose());
        copy.setContactId(source.getContactId());
        copy.setOpportunityId(source.getOpportunityId());
        copy.setQueuedAt(source.getQueuedAt());
        copy.setSentAt(source.getSentAt());
        copy.setFailedAt(source.getFailedAt());
        copy.setCreatedAt(source.getCreatedAt());
        copy.setUpdatedAt(source.getUpdatedAt());
        copy.setAttachment(source.getAttachment());
        return copy;
    }

    /** 旧呼出し口は現在の明示tenantを要求し、非同期処理には値を引数で渡す。 */
    public void executeSend(MailDelivery delivery) {
        executeSend(delivery, AccountingTenantContextHolder.requireTenantContext());
    }

    /** 実際の SMTP 呼び出し。send() が作成した履歴を必ず結果で更新する。 */
    @Override
    @Async
    public void executeSend(MailDelivery delivery, String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            throw com.ses.common.exception.BusinessException.of(403, "error.tenant.contextRequired");
        }
        JavaMailSender sender = mailSenderProvider.getIfAvailable();
        // SMTP未設定（host空 or JavaMailSender未生成）はドライラン
        if (!StringUtils.hasText(host) || sender == null) {
            delivery.setStatus("DRY_RUN");
            delivery.setAttemptCount(1);
            persistResult(delivery);
            // 本文・件名・宛先アドレス・招待トークン等の機密情報はログに残さない（ACC-SEC-P1-006）。
            // 配信ID・状態・宛先ドメインのみ記録する。
            log.info("【メールドライラン】deliveryId={} recipientDomain={} status=DRY_RUN",
                    delivery.getId(), recipientDomain(delivery.getRecipient()));
            return;
        }
        try {
            delivery.setAttemptCount(1);
            if (delivery.getAttachment() != null && !delivery.getAttachment().isEmpty()) {
                if (emailProviderAdapter != null) {
                    // 添付を落として本文だけ送らない（#1125/#1255）。provider の添付付き送信へ委譲し、
                    // 未対応 provider は例外→FAILEDとして残る。
                    emailProviderAdapter.sendWithAttachment(delivery.getRecipient(), delivery.getSubject(),
                            delivery.getBody(), delivery.getAttachment());
                    delivery.setStatus("SENT");
                    delivery.setSentAt(java.time.LocalDateTime.now());
                    persistResult(delivery);
                    log.info("メールを送信しました: deliveryId={} recipientDomain={} status=SENT",
                            delivery.getId(), recipientDomain(delivery.getRecipient()));
                    return;
                }
                jakarta.mail.internet.MimeMessage message = sender.createMimeMessage();
                org.springframework.mail.javamail.MimeMessageHelper helper =
                        new org.springframework.mail.javamail.MimeMessageHelper(
                                message, true, java.nio.charset.StandardCharsets.UTF_8.name());
                // #1231: 差出人に会社名の表示名を付ける（アドレスだけにしない）。
                if (from != null && from.contains("<")) {
                    helper.setFrom(from);
                } else {
                    helper.setFrom(from == null ? "" : from.trim(), displayName());
                }
                helper.setTo(delivery.getRecipient());
                helper.setSubject(delivery.getSubject());
                helper.setText(delivery.getBody() == null ? "" : delivery.getBody());
                MailAttachment attachment = delivery.getAttachment();
                helper.addAttachment(attachment.fileName(),
                        new org.springframework.core.io.ByteArrayResource(attachment.content()),
                        attachment.contentType() == null || attachment.contentType().isBlank()
                                ? "application/octet-stream" : attachment.contentType());
                sender.send(message);
            } else if (emailProviderAdapter != null) {
                emailProviderAdapter.send(delivery.getRecipient(), delivery.getSubject(), delivery.getBody());
            } else {
                SimpleMailMessage message = new SimpleMailMessage();
                message.setFrom(com.ses.common.util.MailFromAddress.format(from, displayName()));
                message.setTo(delivery.getRecipient());
                message.setSubject(delivery.getSubject());
                message.setText(delivery.getBody());
                sender.send(message);
            }
            delivery.setStatus("SENT");
            delivery.setSentAt(java.time.LocalDateTime.now());
            persistResult(delivery);
            // 宛先アドレス・件名・本文はログに残さない（ACC-SEC-P1-006）。
            log.info("メールを送信しました: deliveryId={} recipientDomain={} status=SENT",
                    delivery.getId(), recipientDomain(delivery.getRecipient()));
        } catch (Exception e) {
            delivery.setStatus("FAILED");
            delivery.setFailedAt(java.time.LocalDateTime.now());
            delivery.setErrorMessage(safeErrorMessage(e));
            persistResult(delivery);
            // 例外メッセージやスタックトレースには本文・トークンが混入し得るため、例外の型のみを記録する。
            // 宛先アドレス・件名・本文は残さない（ACC-SEC-P1-006）。
            log.error("メール送信に失敗しました: deliveryId={} recipientDomain={} status=FAILED errorType={}",
                    delivery.getId(), recipientDomain(delivery.getRecipient()), e.getClass().getName());
            // #797: 宛先未指定のpublishはSYSTEM以外破棄されるため、tenantの管理者へ個別に送る。
            notificationServiceProvider.ifAvailable(ns ->
                    AccountingTenantContextHolder.runWithTenant(tenantId, () -> {
                        // #1230: 本文もkey形式で保存し、表示時に閲覧者の言語で解決する。
                        String message = com.ses.service.notification.NotificationMessageText.keyForm(
                                "notification.msg.MAIL_FAILED", maskEmail(delivery.getRecipient()));
                        String dedupeKey = "MAIL_FAILED:" + delivery.getId()
                                + ":" + System.currentTimeMillis();
                        java.util.List<Long> adminIds = activeAdminIds(tenantId);
                        // 労働条件通知書のメール交付が失敗したら、渡した側のHRにも知らせる
                        // （#1368。管理者だけだと交付済みのまま気付けない）。
                        // HR宛は専用種別にする（PR #1424 review 中2）。MAIL_FAILED は
                        // user メニューに結び付いており、HR はそのメニューを持たないため
                        // 一覧・未読に出ず、リンク先の監査ログも管理者専用だった。
                        // 専用種別は HR が持つ labor-contract-deadlines メニューに結び付け
                        // （NotificationServiceImpl.menuKeyForType）、リンク先も労働条件の
                        // 画面にする。管理者宛は従来どおり MAIL_FAILED・監査ログのまま。
                        java.util.Set<Long> hrIds = new java.util.LinkedHashSet<>();
                        if ("LABOR_CONDITION_NOTICE".equals(delivery.getPurpose())
                                && sysUserMapper != null) {
                            java.util.List<com.ses.entity.SysUser> hrUsers =
                                    sysUserMapper.selectActiveByRoleAndTenant(
                                            com.ses.common.constant.StatusConstants.ROLE_HR,
                                            tenantId);
                            if (hrUsers != null) {
                                hrUsers.forEach(user -> {
                                    if (user != null && user.getId() != null) {
                                        hrIds.add(user.getId());
                                    }
                                });
                            }
                            // 管理者と重なる宛先へ二重に通知しない（role は単一のため通常は重ならない）。
                            hrIds.removeAll(adminIds);
                        }
                        if (adminIds.isEmpty() && hrIds.isEmpty()) {
                            log.warn("メール送信失敗通知の宛先（管理者）を解決できません: deliveryId={}",
                                    delivery.getId());
                            return;
                        }
                        adminIds.forEach(adminId -> ns.publishToUser(adminId, "MAIL_FAILED",
                                com.ses.service.notification.NotificationMessageText.keyForm(
                                        "notification.title.MAIL_FAILED"), message,
                                com.ses.common.constant.NotificationLinks.AUDIT_LOG, dedupeKey));
                        String laborMessage = com.ses.service.notification.NotificationMessageText.keyForm(
                                "notification.msg.LABOR_CONDITION_MAIL_FAILED",
                                maskEmail(delivery.getRecipient()));
                        hrIds.forEach(hrId -> ns.publishToUser(hrId, "LABOR_CONDITION_MAIL_FAILED",
                                com.ses.service.notification.NotificationMessageText.keyForm(
                                        "notification.title.LABOR_CONDITION_MAIL_FAILED"), laborMessage,
                                com.ses.common.constant.NotificationLinks.LABOR_CONTRACT_DEADLINES,
                                dedupeKey));
                    }));
        }
    }

    /** tenant内の有効な管理者ID（メール送信失敗通知の宛先）。 */
    private java.util.List<Long> activeAdminIds(String tenantId) {
        if (sysUserMapper == null || tenantId == null || tenantId.isBlank()) {
            return java.util.List.of();
        }
        java.util.List<com.ses.entity.SysUser> admins =
                sysUserMapper.selectActiveByRoleAndTenant("管理者", tenantId);
        if (admins == null) {
            return java.util.List.of();
        }
        return admins.stream().filter(java.util.Objects::nonNull)
                .map(com.ses.entity.SysUser::getId).filter(java.util.Objects::nonNull)
                .distinct().toList();
    }

    /**
     * 送信結果を配信履歴へ書く。非同期送信の複製は実送信のため原文（token入り）を持つので、
     * {@code updateById} で原文がDBへ書き戻らないよう、保存直前に必ずtokenを伏せる（#651）。
     */
    private void persistResult(MailDelivery delivery) {
        delivery.setBody(redactTokenParameters(delivery.getBody()));
        if (mailDeliveryMapper != null) {
            mailDeliveryMapper.updateById(delivery);
        }
    }

    /** URLクエリのtoken値だけを伏せる（本文の他の内容は履歴としてそのまま残す）。 */
    static String redactTokenParameters(String body) {
        return body == null ? null : TOKEN_QUERY_PARAMETER.matcher(body).replaceAll("$1***");
    }

    /** 宛先アドレスのドメイン部分のみを返す（ローカルパートは記録しない）。 */
    private String recipientDomain(String email) {
        if (email == null) return "***";
        int atIdx = email.lastIndexOf("@");
        if (atIdx < 0 || atIdx == email.length() - 1) return "***";
        return email.substring(atIdx + 1);
    }

    /**
     * DB保存用のエラー要約。例外の型名のみを保持し、本文・トークン等が混入し得る
     * 例外メッセージ本体は保存しない（ACC-SEC-P1-006）。
     */
    private String safeErrorMessage(Throwable e) {
        return e == null ? "UNKNOWN" : e.getClass().getName();
    }

    /**
     * 差出人の表示名（#1231）。優先順は明示設定 app.mail.from-name → 会社名設定
     * company.name（発行法人の名前。設定画面で変更できる既存設定）→ 製品名。
     * 設定の読取に失敗しても送信自体は止めず、製品名で送る。
     */
    private String displayName() {
        String name = com.ses.common.util.MailFromAddress.sanitizeDisplayName(fromName);
        if (!name.isEmpty()) {
            return name;
        }
        if (systemConfigService != null) {
            try {
                name = com.ses.common.util.MailFromAddress.sanitizeDisplayName(
                        systemConfigService.getString("company.name", ""));
            } catch (RuntimeException e) {
                log.warn("会社名設定を読めないため差出人の表示名に製品名を使います: errorType={}",
                        e.getClass().getName());
                name = "";
            }
        }
        return name.isEmpty() ? com.ses.common.util.MailFromAddress.FALLBACK_DISPLAY_NAME : name;
    }

    private String maskEmail(String email) {
        return com.ses.common.util.LogRedaction.maskEmail(email);
    }
}
