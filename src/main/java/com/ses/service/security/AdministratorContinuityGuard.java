package com.ses.service.security;

import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.config.AdministratorConditionCheck;
import com.ses.config.AdministratorConditionCheck.Condition;
import com.ses.config.AdministratorStartupConditions;
import com.ses.entity.SysUser;
import com.ses.mapper.SysUserMapper;
import com.ses.service.AuditLogService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;
import org.springframework.transaction.NoTransactionException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.interceptor.TransactionAspectSupport;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * 管理者の継続性guard（RB-ADMIN-GUARD、deploy-runbook §5.6）。
 *
 * <p>本番で、管理者の人数・状態に関する起動時検査（OIDCでログインできる管理者（break-glass以外）3名以上、
 * break-glass管理者2名（有効な管理者・MFA登録済み）、privacy-adminに所属しOIDCでログインできる有効な管理者2名以上）を
 * <b>変更の前は満たし、変更の後は満たさなくなる</b>書込みを、transactionごとrollbackして拒否する。人数の不足は従来、
 * 次の再起動で初めて起動時検査が止めて分かり、復旧にDBAかbootstrapの再開（§5.7）が要った。</p>
 *
 * <ul>
 *   <li><b>適用条件</b>: {@code Environment#acceptsProfiles("prod")} のときだけ判定する（起動時検査と同じ
 *       {@code @Profile("prod")} の判定。{@code spring.profiles.active} の値だけは見ない）。prod以外は何もしない。</li>
 *   <li><b>判定</b>: 起動時検査そのもの（{@link AdministratorStartupConditions}。{@code ProductionSecurityConfigurationValidator}・
 *       {@code PrivacyProductionConfigurationValidator}）を変更の前後に同じtransactionで呼び、条件の写しを持たない。
 *       起動時検査が判定しない条件（bootstrap中のOIDC管理者・break-glass、OIDCのtenant・issuerが未設定のOIDC管理者）は
 *       判定しない。privacy-adminは、NF07 を DB の開放状態で管理する間は NF07 保持・保全か DSAR が開いている時だけ
 *       判定する（起動時検査が {@code notEvaluated} を返す。開放状態を読めなければ {@code unverifiable} で全て拒否する。
 *       feature-enablement-console design §14・J-17）。DB で管理していない間は開閉に関わらず判定する。</li>
 *   <li><b>前から満たさない条件では拒否しない</b>: bootstrapで人数を揃えている途中などの変更を止めない（壊れていない状態を
 *       壊す変更だけを止める）。</li>
 *   <li><b>確認できなければ拒否する（fail-closed）</b>: 変更の前・後のどちらかで照会に失敗した（起動時検査の照会が例外になった、
 *       privacyの照会の失敗を起動時検査が握った、判定の源が揃わない）場合と、実際のtransactionが READ_COMMITTED でない場合は、
 *       人数を比べられないとして409（{@value #UNVERIFIABLE_MESSAGE_KEY}）で拒否する。</li>
 *   <li><b>直列化</b>: {@link #lockAndCapture} は、全tenantの未削除の管理者と変更対象の利用者の {@code sys_user} 行を
 *       {@code (tenant_id, id)} の昇順でX lockしてから変更前の判定を取る（NF01 lock rank 3 の最初のlockとして、呼出側が
 *       ほかのrank行をlockする前に呼ぶ。対象の行のlockを兼ねる）。lock後に発見をやり直し、lockしていない管理者が
 *       増えていれば409で止める。呼出側は READ_COMMITTED にする（lockを待つ間にcommitされた変更を、lock後の照会が見る。
 *       メソッドに宣言しても外側の REPEATABLE READ のtransactionへ参加すると無視されるため、実際のtransactionの分離レベルを
 *       実行時に確かめる）。2名の管理者が同時に別々の管理者を無効化しても、後の操作は先のcommitを待ってから数え直す。</li>
 *   <li>{@link #captureLocked} は、変更する利用者の行を呼出側が既にX lockしている経路（要員の削除・退社案件の完了による
 *       連携ユーザーの無効化。NF01のlock計画を変えない）で、利用者の行のlockを足さずに変更前の判定を取る。この経路どうしの
 *       同時の変更は利用者の行では直列化しない（{@link #lockAndCapture} の経路とは対象の行のlockで直列化される）。</li>
 *   <li><b>管理者を含まない変更は判定しない</b>: 3つの条件はどれも管理者だけを数える（実 SQL の試験で固定）。lockした対象に管理者が
 *       いなければ、判定の源を呼ばない（ENT-FE-C3b の P2-1）。判定の源のうち NF07 の条件は、開放状態を読む前に機能の開放の世代の行をX lock
 *       する（行が無ければ作る。{@code PrivacyEnablementStateReader}）。管理者を含む変更は、NF07 が開いているかに関わらず本番では常に取り、
 *       transactionの終わりまで持つ。</li>
 *   <li>同じtransactionで入れ子に呼ばれた場合（利用者の更新から権限groupの再割当）は外側の判定に任せる。</li>
 *   <li><b>commit の後の通知</b>: 管理者を含む変更を拒否しなかった時は、commit の後に {@link AdministratorChangeListener} へ知らせる（機能の
 *       開放が、定期の評価を待たずに条件を評価し直す。FE review の P3-12）。この guard を経ない減員（外部の認証の取消し・DB の直接の変更）は、
 *       次の管理者の変更か、定期の評価で閉じる。</li>
 *   <li><b>拒否</b>: {@link BusinessException}（400。既存の自己lockout防止と同じ）で、どの条件か・変更後の人数・必要な人数を
 *       返す。transactionをrollback-onlyにしてから投げ、rollback後に独立transactionで監査
 *       {@value #AUDIT_APPLICATION_CODE} を残す（best-effort。lock保持中に別transactionを開かない。NF01 §3.5 規則6）。</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AdministratorContinuityGuard {

    /** 拒否の監査の application_code。 */
    public static final String AUDIT_APPLICATION_CODE = "ADMIN_CONTINUITY_DENIED";
    /** 拒否の監査の method（{@code t_audit_log.method} は VARCHAR(10)）。 */
    static final String AUDIT_METHOD = "SECURITY";
    static final String ADMIN_ROLE = "管理者";
    /** 起動時条件を確認できないための拒否の文言（引数なし。409）。 */
    static final String UNVERIFIABLE_MESSAGE_KEY = "error.user.adminContinuity.unverifiable";
    private static final String PRODUCTION_PROFILE = "prod";
    private static final int AUDIT_URI_MAX = 500;
    private static final int DENIED_STATUS = 400;
    private static final int UNVERIFIABLE_STATUS = 409;

    /** 条件ごとの拒否の文言（引数: 変更後の人数、必要な人数）。 */
    static final Map<Condition, String> MESSAGE_KEYS = Map.of(
            Condition.OIDC_ADMINISTRATORS, "error.user.adminContinuity.oidcAdministrators",
            Condition.BREAK_GLASS_ADMINISTRATORS, "error.user.adminContinuity.breakGlassAdministrators",
            Condition.PRIVACY_ADMINISTRATORS, "error.user.adminContinuity.privacyAdministrators");

    /**
     * 同じtransactionで判定を開いていることの印（transactionの完了か {@link #verify} で外す）。
     *
     * <p>制限（RB-ADMIN-GUARD review P3-3）: この印は {@link TransactionSynchronizationManager} の thread に結び付く resource で、
     * {@code REQUIRES_NEW}・{@code NOT_SUPPORTED} で外側のtransactionを suspend しても退避されない。外側の判定を開いたまま、
     * 内側の新しいtransactionでguard付きのwriterを呼ぶと、内側は入れ子と見なされてlockも判定もせずに独立してcommitする。
     * 現在そのような経路は無い（guard付きのwriterはすべて REQUIRED で、判定を開いた後に REQUIRES_NEW の内側からguard付きの
     * writerを呼ばない。拒否の監査の REQUIRES_NEW はtransactionの完了後で、guard付きのwriterを呼ばない）。そのような経路を
     * 足す場合は、印をtransactionごとに持つ形へ改めること。</p>
     *
     * <p>制限（ENT-FE-C3b の P3-2）: 入れ子は、外側が判定を省いた（対象に管理者がいない）場合も外側に任せる。外側と別の利用者（管理者）を
     * 内側で変更すると、判定がどこでも行われない。現在の入れ子は、利用者の作成・更新（{@code SysUserServiceImpl}）から権限groupの再割当
     * （{@code replaceAssignments}）を<b>同じ利用者</b>で呼ぶ2か所だけで、そうならない。呼出しの関係は
     * {@code AdministratorContinuityNestingGuardTest} が原文で固定する。別の利用者を入れ子で変更する経路を足す場合は、判定を省いた外側の
     * 内側で管理者を変更する時に、入れ子として扱わない形へ改めること。</p>
     */
    private static final Object TRANSACTION_RESOURCE_KEY = new Object();

    private final Environment environment;
    private final SysUserMapper sysUserMapper;
    private final ObjectProvider<AdministratorStartupConditions> conditionSources;
    private final ObjectProvider<AuditLogService> auditLogService;
    private final ObjectProvider<PlatformTransactionManager> transactionManager;

    /** 管理者を含む変更の commit の後の通知先（手で組み立てる試験では無い）。 */
    private ObjectProvider<AdministratorChangeListener> administratorChangeListeners;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAdministratorChangeListeners(ObjectProvider<AdministratorChangeListener> administratorChangeListeners) {
        this.administratorChangeListeners = administratorChangeListeners;
    }

    /** 本番（{@code prod} profile）か。prod以外では判定しない。 */
    public boolean isActive() {
        return environment.acceptsProfiles(Profiles.of(PRODUCTION_PROFILE));
    }

    /**
     * 全tenantの未削除の管理者と {@code targetUserIds} の利用者行を {@code (tenant_id, id)} 昇順でX lockし、変更前の判定を取る。
     * NF01 lock rank 3 の最初のlockとして、READ_COMMITTED のtransactionの中で呼ぶ。
     *
     * @param operation     監査・logに残す操作名（固定値）
     * @param targetUserIds 変更する利用者（作成ではまだ無いので空）
     * @throws BusinessException 409 lockの間に管理者が増えた（lockしていない管理者が居る）場合、または起動時条件を確認できない場合
     */
    public Snapshot lockAndCapture(String operation, Collection<Long> targetUserIds) {
        if (!isActive()) {
            return Snapshot.inactive();
        }
        requireTransaction();
        if (TransactionSynchronizationManager.hasResource(TRANSACTION_RESOURCE_KEY)) {
            return Snapshot.nested();
        }
        List<Long> targets = normalizedTargets(targetUserIds);
        requireReadCommitted(operation, targets);
        Map<Long, SysUser> locked = lockAdministratorsAndTargets(targets);
        // lock後の発見（READ_COMMITTED の新しい読取）。lockしていない管理者が増えていれば、その管理者の変更とは
        // 直列化できていないため、lockを途中で足さず（rank順を崩さず）409で止める。
        for (SysUser current : sysUserMapper.selectAdministratorContinuityLockTargets(ADMIN_ROLE, targets)) {
            if (current != null && current.getId() != null && !locked.containsKey(current.getId())) {
                log.info("[admin-continuity] lockの間に管理者が増えたため操作を中断します: operation={} userId={}",
                        operation, current.getId());
                throw BusinessException.of(409, "error.common.optimisticLock");
            }
        }
        return includesAdministrator(targets, locked) ? open(operation, targets) : openWithoutChecks(operation, targets);
    }

    /**
     * 変更する利用者の行を呼出側が既にX lockしている経路で、利用者の行のlockを足さずに変更前の判定を取る
     * （要員の削除・退社案件の完了による連携ユーザーの無効化。NF01のlock計画を変えない）。
     *
     * <p>利用者が管理者でなければ判定しない（{@link Snapshot#inactive}）。3つの条件はどれも管理者だけを数えるため漏れは無く、NF07の世代の行
     * （{@code PrivacyEnablementStateReader}）を待たない。待つと、所属の行を先に持つ退社の完了と、世代の行を持って所属の行を待つ上長の停止が
     * 循環待ちになる（ENT-FE-C3b の P2-1）。管理者なら世代の行を取るが、{@link #lockAndCapture} は世代の行より先に全管理者の行をlockするため、
     * どちらかが利用者の行で待ち、循環しない。</p>
     *
     * @param lockedUser 呼出側がX lockして読んだ利用者の行（role はlockの間変わらない）
     * @throws BusinessException 409 起動時条件を確認できない場合
     */
    public Snapshot captureLocked(String operation, SysUser lockedUser) {
        if (!isActive()) {
            return Snapshot.inactive();
        }
        requireTransaction();
        if (TransactionSynchronizationManager.hasResource(TRANSACTION_RESOURCE_KEY)) {
            return Snapshot.nested();
        }
        if (lockedUser != null && !ADMIN_ROLE.equals(lockedUser.getRole())) {
            return Snapshot.inactive();
        }
        List<Long> targets = normalizedTargets(lockedUser == null || lockedUser.getId() == null ? List.of()
                : List.of(lockedUser.getId()));
        requireReadCommitted(operation, targets);
        return open(operation, targets);
    }

    /**
     * 変更後の判定を取り、変更前は満たし変更後は満たさない条件があれば、transactionをrollback-onlyにして拒否する。
     * 入れ子・prod以外の判定（{@link Snapshot#owner} でない）では何もしない。
     *
     * @throws BusinessException 400 起動時検査を満たさなくなる変更の場合。409 変更後の起動時条件を確認できない場合
     */
    public void verify(Snapshot snapshot) {
        if (snapshot == null || !snapshot.owner()) {
            return;
        }
        if (snapshot.before().isEmpty()) {
            // 管理者を含まない変更（判定していない）。続く別の操作を入れ子と取り違えないよう、印だけを外す
            TransactionSynchronizationManager.unbindResourceIfPossible(TRANSACTION_RESOURCE_KEY);
            return;
        }
        try {
            List<AdministratorConditionCheck> after = evaluateOrReject(snapshot.operation(), snapshot.targetUserIds());
            List<Violation> violations = violations(snapshot.before(), after);
            if (violations.isEmpty()) {
                notifyAfterCommit();
                return;
            }
            Violation first = violations.get(0);
            String detail = describe(violations);
            log.warn("[admin-continuity] 本番の起動時検査を満たさなくなる変更を拒否しました: operation={} targets={} {}",
                    snapshot.operation(), snapshot.targetUserIds(), detail);
            markRollbackOnly();
            registerDenialAudit(SecurityUtils.currentUsername(),
                    auditUri(snapshot.operation(), snapshot.targetUserIds(), detail), DENIED_STATUS);
            throw BusinessException.of(DENIED_STATUS, MESSAGE_KEYS.get(first.condition()),
                    first.after().count(), first.after().required());
        } finally {
            // 同じtransactionで続く別の操作は、この操作の後の状態から判定し直す。
            TransactionSynchronizationManager.unbindResourceIfPossible(TRANSACTION_RESOURCE_KEY);
        }
    }

    /**
     * 拒否しなかった変更の commit の後に通知する。機能の開放の条件（個人情報の管理者の人数など）は世代の行を先に lock して評価するため、変更の
     * transaction の中では評価しない（lock の順を変えない）。
     */
    private void notifyAfterCommit() {
        if (administratorChangeListeners != null) {
            TransactionSynchronizationManager.registerSynchronization(new CommittedNotice(administratorChangeListeners));
        }
    }

    private Snapshot open(String operation, List<Long> targets) {
        return bind(operation, targets, evaluateOrReject(operation, targets));
    }

    /**
     * 判定せずに開く（対象に管理者がいない変更・利用者の作成）。3つの条件は管理者だけを数え、対象はlock済みで役割が変わらないため、満たしていた
     * 条件を割ることが無い（管理者でない利用者を管理者にする変更・管理者の作成は人数を増やすだけ）。同じtransactionの入れ子（権限groupの再割当）は
     * 外側に任せる。NF07の世代の行をlockしない。
     */
    private Snapshot openWithoutChecks(String operation, List<Long> targets) {
        return bind(operation, targets, List.of());
    }

    /** 対象（lockした行）に管理者がいるか。行を読めなかった対象は、管理者かもしれないものとして判定する側に倒す。 */
    private static boolean includesAdministrator(List<Long> targets, Map<Long, SysUser> locked) {
        return targets.stream().map(locked::get).anyMatch(row -> row == null || ADMIN_ROLE.equals(row.getRole()));
    }

    private Snapshot bind(String operation, List<Long> targets, List<AdministratorConditionCheck> before) {
        TransactionSynchronizationManager.bindResource(TRANSACTION_RESOURCE_KEY, Boolean.TRUE);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                TransactionSynchronizationManager.unbindResourceIfPossible(TRANSACTION_RESOURCE_KEY);
            }
        });
        return new Snapshot(operation, targets, before, true);
    }

    /** 発見した管理者と対象を {@code (tenant_id, id)} 昇順で1行ずつX lockする（lock rank 3 の同rank昇順。NF01 §3.5 規則3）。 */
    private Map<Long, SysUser> lockAdministratorsAndTargets(List<Long> targets) {
        List<SysUser> ordered = new ArrayList<>();
        for (SysUser candidate : sysUserMapper.selectAdministratorContinuityLockTargets(ADMIN_ROLE, targets)) {
            if (candidate != null && candidate.getId() != null) {
                ordered.add(candidate);
            }
        }
        ordered.sort(Comparator.comparing((SysUser user) -> user.getTenantId() == null ? "" : user.getTenantId())
                .thenComparing(SysUser::getId));
        Map<Long, SysUser> locked = new LinkedHashMap<>();
        for (SysUser candidate : ordered) {
            if (!locked.containsKey(candidate.getId())) {
                locked.put(candidate.getId(), sysUserMapper.selectByIdForUpdateIncludingDeleted(candidate.getId()));
            }
        }
        return locked;
    }

    /**
     * 起動時検査の判定を集める。照会が例外になる・判定の源が揃わない・照会に失敗した条件がある場合は、人数を比べられない
     * として拒否する（fail-closed）。
     */
    private List<AdministratorConditionCheck> evaluateOrReject(String operation, List<Long> targets) {
        Map<Condition, AdministratorConditionCheck> byCondition = new EnumMap<>(Condition.class);
        try {
            conditionSources.orderedStream().forEach(source -> {
                List<AdministratorConditionCheck> checks = source.checkAdministratorConditions();
                if (checks != null) {
                    for (AdministratorConditionCheck check : checks) {
                        if (check != null && check.condition() != null) {
                            byCondition.put(check.condition(), check);
                        }
                    }
                }
            });
        } catch (RuntimeException e) {
            log.error("[admin-continuity] 起動時検査の条件を照会できません: operation={} exceptionClass={}",
                    operation, e.getClass().getName());
            throw rejectUnverifiable(operation, targets, "QUERY_FAILED");
        }
        if (byCondition.size() != Condition.values().length) {
            throw rejectUnverifiable(operation, targets, "SOURCES_MISSING");
        }
        String unverifiable = byCondition.values().stream()
                .filter(check -> !check.verifiable())
                .map(check -> check.condition().name())
                .collect(Collectors.joining(","));
        if (!unverifiable.isEmpty()) {
            throw rejectUnverifiable(operation, targets, unverifiable);
        }
        return List.copyOf(byCondition.values());
    }

    /**
     * 実際のtransactionの分離レベル（{@link TransactionSynchronizationManager#getCurrentTransactionIsolationLevel}。
     * 新しいtransactionを始めた宣言の値で、参加した内側の宣言では変わらない。既定の分離レベルなら null）が
     * READ_COMMITTED でなければ、lock後の照会が古いsnapshotを読み得るため拒否する。
     */
    private void requireReadCommitted(String operation, List<Long> targets) {
        Integer isolation = TransactionSynchronizationManager.getCurrentTransactionIsolationLevel();
        if (isolation == null || isolation != TransactionDefinition.ISOLATION_READ_COMMITTED) {
            log.error("[admin-continuity] READ_COMMITTED でないtransactionで呼ばれたため拒否します: operation={} isolation={}",
                    operation, isolation == null ? "DEFAULT" : isolation);
            throw rejectUnverifiable(operation, targets, "ISOLATION_" + (isolation == null ? "DEFAULT" : isolation));
        }
    }

    /** 起動時条件を確認できない拒否（409）。transactionをrollback-onlyにし、rollback後に監査を残す。 */
    private BusinessException rejectUnverifiable(String operation, List<Long> targets, String reason) {
        log.warn("[admin-continuity] 本番の起動時検査の条件を確認できないため変更を拒否しました: operation={} targets={} reason={}",
                operation, targets, reason);
        markRollbackOnly();
        registerDenialAudit(SecurityUtils.currentUsername(), auditUri(operation, targets, "unverifiable=" + reason),
                UNVERIFIABLE_STATUS);
        return BusinessException.of(UNVERIFIABLE_STATUS, UNVERIFIABLE_MESSAGE_KEY);
    }

    private static List<Violation> violations(List<AdministratorConditionCheck> before,
                                              List<AdministratorConditionCheck> after) {
        Map<Condition, AdministratorConditionCheck> afterByCondition = new EnumMap<>(Condition.class);
        after.forEach(check -> afterByCondition.put(check.condition(), check));
        List<Violation> violations = new ArrayList<>();
        for (AdministratorConditionCheck previous : before) {
            AdministratorConditionCheck current = afterByCondition.get(previous.condition());
            if (previous.evaluated() && previous.satisfied() && current != null && current.blocksStartup()) {
                violations.add(new Violation(previous.condition(), previous, current));
            }
        }
        return violations;
    }

    private static String describe(List<Violation> violations) {
        return "violations=" + violations.stream()
                .map(v -> v.condition().name() + "(before=" + v.before().count() + ",after=" + v.after().count()
                        + ",required=" + v.after().required() + ")")
                .collect(Collectors.joining(","));
    }

    private static String auditUri(String operation, List<Long> targets, String detail) {
        String uri = "/internal/admin-continuity/deny?operation=" + operation
                + "&targets=" + targets.stream().map(String::valueOf).collect(Collectors.joining(","))
                + "&" + detail;
        return uri.length() <= AUDIT_URI_MAX ? uri : uri.substring(0, AUDIT_URI_MAX);
    }

    /**
     * 拒否したtransactionのrollback後に、独立transaction（REQUIRES_NEW）で監査を残す。lockを保持したまま別transactionを
     * 開かない（NF01 §3.5 規則6）ため、完了後に書く。書けなくても拒否は変わらない（best-effort。WARNを残す）。
     */
    private void registerDenialAudit(String username, String uri, int status) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int completionStatus) {
                if (completionStatus == STATUS_COMMITTED) {
                    return;
                }
                writeDenialAudit(username, uri, status);
            }
        });
    }

    private void writeDenialAudit(String username, String uri, int status) {
        AuditLogService audit = auditLogService.getIfAvailable();
        PlatformTransactionManager manager = transactionManager.getIfAvailable();
        if (audit == null || manager == null) {
            log.warn("[admin-continuity] 拒否の監査を記録できません（監査またはtransaction managerが利用できません）: uri={}", uri);
            return;
        }
        try {
            TransactionTemplate template = new TransactionTemplate(manager);
            template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            template.executeWithoutResult(transaction -> audit.record(username, AUDIT_METHOD, uri, status,
                    AUDIT_APPLICATION_CODE, false));
        } catch (RuntimeException e) {
            log.warn("[admin-continuity] 拒否の監査を記録できませんでした: uri={} exceptionClass={}", uri,
                    e.getClass().getSimpleName());
        }
    }

    /** 呼出側が例外を握りつぶしてもcommitさせない（rollback-only）。 */
    private static void markRollbackOnly() {
        try {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
        } catch (NoTransactionException ignored) {
            // 宣言的transactionの外（手動のtransaction等）では、投げる例外で呼出側がrollbackする。
        }
    }

    private static void requireTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new IllegalStateException("管理者の継続性guardはtransactionの中で呼んでください");
        }
    }

    private static List<Long> normalizedTargets(Collection<Long> targetUserIds) {
        if (targetUserIds == null || targetUserIds.isEmpty()) {
            return List.of();
        }
        return List.copyOf(targetUserIds.stream().filter(Objects::nonNull).collect(Collectors.toCollection(TreeSet::new)));
    }

    /** 管理者を含む変更の commit の後の通知。 */
    public static final class CommittedNotice implements TransactionSynchronization {

        private final ObjectProvider<AdministratorChangeListener> listeners;

        private CommittedNotice(ObjectProvider<AdministratorChangeListener> listeners) {
            this.listeners = listeners;
        }

        @Override
        public void afterCommit() {
            listeners.orderedStream().forEach(listener -> {
                try {
                    listener.onAdministratorChangeCommitted();
                } catch (RuntimeException e) {
                    // 変更は commit 済み。通知先の失敗を、変更した人の失敗にしない
                    log.warn("[admin-continuity] 管理者の変更の後の通知に失敗しました: listener={} exceptionClass={}",
                            listener.getClass().getSimpleName(), e.getClass().getSimpleName());
                }
            });
        }
    }

    private record Violation(Condition condition, AdministratorConditionCheck before, AdministratorConditionCheck after) {
    }

    /**
     * 変更前の判定。{@link #owner} が true の判定だけが {@link #verify} で比べられる（prod以外・入れ子は何もしない）。
     */
    public record Snapshot(String operation, List<Long> targetUserIds, List<AdministratorConditionCheck> before,
                           boolean owner) {

        private static final Snapshot INACTIVE = new Snapshot("INACTIVE", List.of(), List.of(), false);
        private static final Snapshot NESTED = new Snapshot("NESTED", List.of(), List.of(), false);

        /** 判定しない（prod以外、または guard を配線していないテストスライス）。 */
        public static Snapshot inactive() {
            return INACTIVE;
        }

        /** 同じtransactionの外側の判定に任せる。 */
        static Snapshot nested() {
            return NESTED;
        }
    }
}
