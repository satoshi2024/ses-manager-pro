package com.ses.service.certification;

import com.ses.common.audit.ActorType;
import com.ses.common.audit.ConfirmationSource;
import com.ses.entity.AuditLog;
import com.ses.mapper.EngineerCertificationMapper;
import com.ses.privacy.production.provider.EngineerProfileProvider;
import com.ses.privacy.production.retention.hold.HoldSubjectResolver;
import com.ses.privacy.production.retention.hold.PrivacyHoldGate;
import com.ses.privacy.production.retention.hold.PrivacyHoldPath;
import com.ses.privacy.production.retention.hold.PrivacyHoldPathGuard;
import com.ses.service.AuditLogService;
import com.ses.service.scheduler.TenantAwareBatchRunner;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * 資格番号の保存期限の破棄（#698。2026-12-17 利用者決定で5年）。
 *
 * <p>起算日は資格の記録が使われなくなった日 = 記録が {@code CANCELLED}・{@code SUPERSEDED}
 * になった日、有効期限（{@code expires_on}）を過ぎた日（期限の翌日）、要員の退社日
 * （{@code t_engineer.resigned_at}。#697）と完了した退社案件の完了日のうち、最も早い日。
 * 起算日に設定年数（{@code certification.number-retention-years}、既定5）を加えた日に達したら、
 * 資格番号の4列（暗号文・鍵 version・形式・mask）だけを NULL にする。資格の記録の行・資格名・
 * 取得日・有効期限・event の履歴は残し、画面では番号が「未登録」表示になる。
 *
 * <p>NF07 保全hold（D19）: tenant ごとに回の初めに gate を1回だけ照会し（snapshot）、
 * hold に当たる要員の番号・分類が UNKNOWN・gate が判定できない場合は消さずに件数を警告する。
 * hold 機構を使っていない tenant では増える照会はこの1回だけで、結果は変わらない。
 * 機能スイッチ（NF03・NF03_CERTIFICATION_PII）の開閉には依存しない（閉じても保存済みの
 * 番号の期限は進む）。NF07 の署名付き保存期間の規則は使わない。
 *
 * <p>消した件数は tenant ごとに監査ログへ1件残す（資格番号の値は出さない）。
 * 破棄と監査は同じ transaction で行い、監査を書けなければ破棄も戻す。
 * 定期実行には {@code APP_SCHEDULING_ENABLED=true} が要る。
 */
@Slf4j
@Service
public class CertificationNumberRetentionService {

    private final EngineerCertificationMapper certificationMapper;
    private final PrivacyHoldPathGuard privacyHoldPathGuard;
    private final AuditLogService auditLogService;
    private final TenantAwareBatchRunner tenantAwareBatchRunner;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;

    /** 保存年数（既定5。2026-12-17 利用者決定）。 */
    @Value("${certification.number-retention-years:5}")
    private int numberRetentionYears = 5;

    public CertificationNumberRetentionService(EngineerCertificationMapper certificationMapper,
                                               PrivacyHoldPathGuard privacyHoldPathGuard,
                                               AuditLogService auditLogService,
                                               TenantAwareBatchRunner tenantAwareBatchRunner,
                                               TransactionTemplate transactionTemplate,
                                               Clock clock) {
        this.certificationMapper = certificationMapper;
        this.privacyHoldPathGuard = privacyHoldPathGuard;
        this.auditLogService = auditLogService;
        this.tenantAwareBatchRunner = tenantAwareBatchRunner;
        this.transactionTemplate = transactionTemplate;
        this.clock = clock;
    }

    /**
     * 定期実行の入口。ShedLock の PROXY_METHOD は primitive を返す method を lock できず、
     * 呼出しごとに {@code LockingNotSupportedException} になるため {@code void} にする
     * （件数は {@link #purgeExpired} が返す）。
     */
    @Scheduled(cron = "0 45 2 * * ?", zone = "Asia/Tokyo")
    @SchedulerLock(name = "certificationNumberRetentionDaily", lockAtLeastFor = "PT1M", lockAtMostFor = "PT30M")
    public void purgeExpiredDaily() {
        int purged = purgeExpired(null);
        log.info("[資格番号保存期限] 破棄完了: 件数={}", purged);
    }

    /** 全 tenant 分の破棄（test から基準日を指定できる）。消した件数を返す。 */
    public int purgeExpired(LocalDate asOf) {
        requireValidRetentionYears();
        LocalDate today = asOf == null ? LocalDate.now(clock) : asOf;
        return tenantAwareBatchRunner.runAndSum(tenantId -> purgeTenant(tenantId, today));
    }

    /** 1 tenant 分の破棄（test から tenant を限定して呼べるよう package-private）。 */
    int purgeTenant(String tenantId, LocalDate asOf) {
        requireValidRetentionYears();
        PrivacyHoldPathGuard.Batch holdBatch = privacyHoldPathGuard.openBatch(PrivacyHoldPath.D19, tenantId);
        try {
            List<CertificationNumberRetentionCandidate> due = new ArrayList<>();
            for (CertificationNumberRetentionCandidate candidate
                    : certificationMapper.selectNumberRetentionCandidates(tenantId)) {
                if (!isDue(candidate, asOf, numberRetentionYears)) {
                    continue;
                }
                PrivacyHoldGate.Verdict verdict = holdBatch.rowVerdict(
                        List.of(EngineerProfileProvider.CERTIFICATION_PII),
                        HoldSubjectResolver.CERTIFICATION_TABLE, candidate.getId());
                if (verdict != PrivacyHoldGate.Verdict.ALLOW) {
                    holdBatch.skip(verdict);
                    continue;
                }
                due.add(candidate);
            }
            if (due.isEmpty()) {
                return 0;
            }
            Integer purged = transactionTemplate.execute(status -> {
                int count = 0;
                for (CertificationNumberRetentionCandidate candidate : due) {
                    count += certificationMapper.purgeCertificateNumber(
                            candidate.getId(), tenantId, candidate.getVersion());
                }
                if (count > 0) {
                    auditLogService.recordDomainEventRequired(auditEntry(tenantId, count));
                }
                return count;
            });
            return purged == null ? 0 : purged;
        } finally {
            holdBatch.close();
        }
    }

    /** 起算日（記録が使われなくなった最も早い日）。材料が無ければ null（消さない）。 */
    static LocalDate retentionStart(CertificationNumberRetentionCandidate candidate) {
        LocalDate start = null;
        start = earlier(start, candidate.getTerminalOn());
        if (candidate.getExpiresOn() != null) {
            // 有効期限の当日はまだ有効。使われなくなるのは期限を過ぎた日（翌日）から。
            start = earlier(start, candidate.getExpiresOn().plusDays(1));
        }
        start = earlier(start, candidate.getResignedAt());
        start = earlier(start, candidate.getResignationCompletedOn());
        return start;
    }

    /** 起算日に保存年数を加えた日に達したら期限切れ（証憑の retention_until と同じ数え方）。 */
    static boolean isDue(CertificationNumberRetentionCandidate candidate, LocalDate asOf, int retentionYears) {
        LocalDate start = retentionStart(candidate);
        return start != null && !asOf.isBefore(start.plusYears(retentionYears));
    }

    private static LocalDate earlier(LocalDate current, LocalDate candidate) {
        if (candidate == null) {
            return current;
        }
        return current == null || candidate.isBefore(current) ? candidate : current;
    }

    private void requireValidRetentionYears() {
        if (numberRetentionYears < 1) {
            throw new IllegalStateException(
                    "certification.number-retention-yearsは1以上で設定してください");
        }
    }

    /** 件数だけの監査（資格番号の値・要員・記録の ID は出さない）。 */
    private AuditLog auditEntry(String tenantId, int purgedCount) {
        AuditLog entry = new AuditLog();
        entry.setUsername("system");
        entry.setMethod("PURGE");
        entry.setUri("/certification-number-retention/" + tenantId);
        entry.setStatus(200);
        entry.setApplicationCode("CERTIFICATION_NUMBER_PURGED");
        entry.setSuccessFlag(true);
        entry.setReferenceType("CERTIFICATION_PII");
        entry.setActorType(ActorType.SYSTEM.name());
        entry.setConfirmationSource(ConfirmationSource.SCHEDULER_POLL.name());
        entry.setAfterState("purgedCount=" + purgedCount);
        return entry;
    }
}
