package com.ses.service.integration.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ses.common.exception.BusinessException;
import com.ses.common.exception.SafeErrorPolicy;
import com.ses.common.util.CorrelationContext;
import com.ses.entity.IntegrationJob;
import com.ses.entity.IntegrationJobEvent;
import com.ses.mapper.IntegrationJobEventMapper;
import com.ses.mapper.IntegrationJobMapper;
import com.ses.service.gl.GlLedgerSwitchService;
import com.ses.service.integration.FreeeAccountingJobTypes;
import com.ses.service.integration.IntegrationJobService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class IntegrationJobServiceImpl extends ServiceImpl<IntegrationJobMapper, IntegrationJob>
        implements IntegrationJobService {

    /**
     * FAILEDでも取消せるジョブ種別。freee取引を作成する送信ジョブ（世代付きの冪等キーで再送信できる）と、
     * 入金消込の反映ジョブ（freeeで既に消込済み等の失敗は再試行しても変わらず、取消しても世代・再送信に影響しない）。
     */
    private static final java.util.Set<String> FAILED_CANCELLABLE_JOB_TYPES = java.util.Set.of(
            "SALES_INVOICE_SYNC", "BP_PURCHASE_SYNC", "EXPENSE_DEAL_SYNC", "DEPOSIT_RECONCILE_SYNC");

    private final IntegrationJobEventMapper jobEventMapper;

    /**
     * 自社帳簿への切り替え状態（#1574 段8）。既存テストslice互換のため任意注入で、
     * 未配線の間は送信停止守衛を通さない（切り替え機能そのものが無い環境では
     * 切り替え済み法人も存在しない）。
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private GlLedgerSwitchService glLedgerSwitchService;

    /**
     * 接続ごとの送信抑制（#1711）の参照・解除用。既存テストslice互換のため任意注入で、
     * 未配線の間は抑制判定を通さない（抑制を設定する側も同じ配線で動く）。
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.IntegrationConnectionMapper integrationConnectionMapper;

    /** 利用制限による待機の合計上限（時間）。試行回数に数えない代わりの歯止め（#1711）。 */
    static final int SEND_WAIT_MAX_HOURS = 72;

    /** 試行回数に数えない待機になるエラーコード（利用制限の可能性・レート制限。#1711/#1716）。 */
    private static boolean isRateLimitWait(String errorCode) {
        return "RATE_LIMIT_SUSPECTED".equals(errorCode) || "RATE_LIMITED".equals(errorCode);
    }

    /**
     * 外部へ反映されたか確定できない結果不明の試行のエラーコード。最後のエラーコードが
     * 待機超過（RATE_LIMIT_WAIT_EXCEEDED）等で上書きされても区別できるよう、
     * {@link IntegrationJobService#RESULT_UNKNOWN_EVENT} イベントとして残す。
     */
    private static final java.util.Set<String> RESULT_UNKNOWN_ERROR_CODES = java.util.Set.of(
            "TIMEOUT", "SERVER_ERROR", "UNKNOWN_ERROR", "EXTERNAL_API_ERROR", "UNAUTHORIZED",
            "JOB_EXECUTION_EXCEPTION", "EXPENSE_JOB_EXCEPTION", "PAYMENT_SYNC_EXCEPTION", "STALE_LEASE");

    private static boolean isResultUnknown(String errorCode) {
        return errorCode != null && RESULT_UNKNOWN_ERROR_CODES.contains(errorCode);
    }

    /**
     * 切り替え済み法人の freee会計送信ジョブを新規に作らせない（#1574 段8）。
     *
     * <p>法人IDが無い会計ジョブはここでは止めない。作成経路は
     * {@code AccountingJobLegalEntityResolver} が法人を刻んでから呼ぶため通常は
     * 必ず法人を持ち、法人なしの行は Worker が {@code SCOPE_MISSING} で
     * fail-closed に失敗させる（freee へは決して送られない）。切り替え判定の
     * 対象法人を特定できない行をここで一律に拒否すると、法人なしジョブの
     * 既存の終端（SCOPE_MISSING として一覧に残る）まで変えてしまう。</p>
     */
    private void assertFreeeSendNotStopped(String jobType, String tenantId, Long legalEntityId) {
        if (glLedgerSwitchService == null || legalEntityId == null
                || !FreeeAccountingJobTypes.isFreeeAccountingJobType(jobType)) {
            return;
        }
        String effectiveTenantId = (tenantId != null && !tenantId.isBlank()) ? tenantId : "default";
        if (glLedgerSwitchService.isSwitched(effectiveTenantId, legalEntityId)) {
            throw BusinessException.of(409, FreeeAccountingJobTypes.STOPPED_MESSAGE_KEY);
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public IntegrationJob createJob(Long connectionId, String jobType, String targetType, Long targetId,
                                    String idempotencyKey, String payloadHash) {
        return createJob(connectionId, jobType, targetType, targetId, idempotencyKey, payloadHash, null, null, null, null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public IntegrationJob createJob(Long connectionId, String jobType, String targetType, Long targetId,
                                    String idempotencyKey, String payloadHash,
                                    String payloadSnapshot, String tenantId, Long legalEntityId, Long organizationId) {
        IntegrationJob existing = getByIdempotencyKey(idempotencyKey);
        if (existing != null) {
            if (payloadHash != null && existing.getPayloadHash() != null && !payloadHash.equals(existing.getPayloadHash())) {
                throw new BusinessException(409, "同一の冪等性キーに対して異なるペイロードでの再送は拒否されます");
            }
            log.info("連携ジョブの再送を既存ジョブへ統合: jobId={} correlationId={}",
                    existing.getId(), safeCorrelation());
            return existing;
        }

        // #1574 段8: 切り替え済み法人のfreee会計送信は新規登録を拒否する。
        // 既存ジョブへの統合（上のreturn）は止めない。切り替え前に登録された
        // 未実行ジョブはWorker側の再確認で取消され、経費の自動連携も
        // 「取消済み＝終端」として正しく終わる。
        assertFreeeSendNotStopped(jobType, tenantId, legalEntityId);

        IntegrationJob job = IntegrationJob.builder()
                .connectionId(connectionId)
                .jobType(jobType)
                .targetType(targetType)
                .targetId(targetId)
                .tenantId((tenantId != null && !tenantId.isBlank()) ? tenantId : "default")
                .legalEntityId(legalEntityId)
                .organizationId(organizationId)
                .payloadSnapshot(payloadSnapshot)
                .idempotencyKey(idempotencyKey)
                .payloadHash(payloadHash)
                .status("PENDING")
                .attemptCount(0)
                .maxAttempts(5)
                .version(0)
                .correlationId(safeCorrelation())
                .build();

        try {
            save(job);
            recordEvent(job.getId(), null, "PENDING", "ジョブ登録完了");
            return job;
        } catch (DuplicateKeyException e) {
            log.warn("連携ジョブの同時重複登録を既存ジョブへ統合: correlationId={}", safeCorrelation());
            IntegrationJob created = getByIdempotencyKey(idempotencyKey);
            if (created != null) {
                if (payloadHash != null && created.getPayloadHash() != null && !payloadHash.equals(created.getPayloadHash())) {
                    throw new BusinessException(409, "同一の冪等性キーに対して異なるペイロードでの再送は拒否されます");
                }
                return created;
            }
            throw new BusinessException(409, "同一の処理が既に登録されています");
        }
    }

    @Override
    public IntegrationJob getByIdempotencyKey(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return null;
        }
        return getOne(new LambdaQueryWrapper<IntegrationJob>()
                .eq(IntegrationJob::getIdempotencyKey, idempotencyKey));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public IntegrationJob claimJob(Long jobId) {
        IntegrationJob job = getById(jobId);
        if (job == null) {
            return null;
        }
        if (!"PENDING".equals(job.getStatus()) && !"RETRYABLE".equals(job.getStatus())) {
            return null;
        }
        if (job.getNextRetryAt() != null && job.getNextRetryAt().isAfter(LocalDateTime.now())) {
            return null;
        }
        // #1711: 接続が送信抑制中（利用制限・レート制限）はclaimしない。
        // 試行回数も増やさず、ほかの接続のジョブだけを進める。
        if (integrationConnectionMapper != null && job.getConnectionId() != null) {
            com.ses.entity.IntegrationConnection conn =
                    integrationConnectionMapper.selectById(job.getConnectionId());
            if (conn != null && conn.getSendSuspendedUntil() != null
                    && conn.getSendSuspendedUntil().isAfter(LocalDateTime.now())) {
                return null;
            }
        }

        String fromStatus = job.getStatus();
        LocalDateTime now = LocalDateTime.now();
        int updated = baseMapper.claimJobCas(jobId, job.getVersion(), now);
        if (updated == 1) {
            recordEvent(jobId, fromStatus, "RUNNING", "ワーカーによるジョブ実行開始");
            return getById(jobId);
        }
        return null;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void markSucceeded(Long jobId, String externalId, String providerRequestId, String safeDetail) {
        markSucceededWithProviderMetadata(jobId, externalId, providerRequestId, null, safeDetail);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void markSucceededWithProviderMetadata(Long jobId, String externalId, String providerRequestId,
                                                  String providerOperationId, String safeDetail) {
        IntegrationJob job = getById(jobId);
        if (job == null) return;
        if (!"RUNNING".equals(job.getStatus())) {
            log.warn("連携ジョブ成功遷移をスキップ: jobId={} status={}", jobId, job.getStatus());
            return;
        }

        String fromStatus = job.getStatus();
        String safeExternalId = safeIdentifier(externalId);
        String safeProviderRequestId = safeIdentifier(providerRequestId);
        String safeProviderOperationId = safeIdentifier(providerOperationId);
        int updated = baseMapper.transitionToSucceeded(
                jobId, job.getVersion(), safeExternalId, safeProviderRequestId, safeProviderOperationId, LocalDateTime.now());
        if (updated == 0) {
            log.warn("連携ジョブ成功遷移のCASに失敗: jobId={}", jobId);
            return;
        }

        // #1711: 送信（書き込み）が成功したら接続の送信抑制をすべて解く
        // （書き込みの403の印もここで消える）
        if (integrationConnectionMapper != null && job.getConnectionId() != null) {
            integrationConnectionMapper.clearSendSuspension(job.getConnectionId(), LocalDateTime.now());
        }
        recordEvent(jobId, fromStatus, "SUCCEEDED", SafeErrorPolicy.safeJobMessage("SUCCESS", safeDetail));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void recordProviderMetadata(Long jobId, String externalId, String providerRequestId,
                                       String providerOperationId) {
        baseMapper.updateProviderMetadata(jobId, safeIdentifier(externalId), safeIdentifier(providerRequestId),
                safeIdentifier(providerOperationId));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void markRetryable(Long jobId, String errorCode, String errorMessageSafe, int backoffSeconds) {
        IntegrationJob job = getById(jobId);
        if (job == null) return;
        if (!"RUNNING".equals(job.getStatus())) {
            log.warn("連携ジョブ再試行遷移をスキップ: jobId={} status={}", jobId, job.getStatus());
            return;
        }

        boolean rateLimitWait = isRateLimitWait(errorCode);
        LocalDateTime now = LocalDateTime.now();
        if (isResultUnknown(errorCode)) {
            // 試行上限超過で最後のコードが上書きされても、結果不明の試行を区別して残す
            recordEvent(jobId, job.getStatus(), RESULT_UNKNOWN_EVENT,
                    SafeErrorPolicy.safeJobMessage(errorCode, errorMessageSafe));
        }
        if (rateLimitWait) {
            // #1711: 利用制限の待機は試行回数に数えない。代わりに合計待機時間で上限を置く
            LocalDateTime waitStartedAt = job.getSendWaitStartedAt() != null
                    ? job.getSendWaitStartedAt() : now;
            if (waitStartedAt.plusHours(SEND_WAIT_MAX_HOURS).isBefore(now)) {
                failRateLimitWaitExceeded(job);
                return;
            }
        } else if (job.getAttemptCount() >= job.getMaxAttempts()) {
            markFailed(jobId, "MAX_ATTEMPTS_EXCEEDED", "error.integration.maxAttemptsExceeded");
            return;
        }

        // #1716: 5xx・タイムアウトの待機は試行ごとに延ばす（30秒→60秒→120秒…上限30分）
        int effectiveBackoff = backoffSeconds;
        if ("SERVER_ERROR".equals(errorCode) || "TIMEOUT".equals(errorCode)) {
            int attempt = job.getAttemptCount() != null ? job.getAttemptCount() : 1;
            int exponential = 30 << Math.min(Math.max(attempt - 1, 0), 6);
            effectiveBackoff = Math.max(backoffSeconds, Math.min(exponential, 1800));
        }
        String fromStatus = job.getStatus();
        LocalDateTime nextRetry = now.plusSeconds(Math.max(1, effectiveBackoff));
        int updated = baseMapper.updateStatusToRetryable(
                jobId, job.getVersion(), SafeErrorPolicy.safeErrorCode(errorCode),
                SafeErrorPolicy.errorCategory(errorCode), SafeErrorPolicy.safeJobMessage(errorCode, errorMessageSafe),
                nextRetry,
                // claimで増えた試行回数を、利用制限の待機では戻す
                rateLimitWait ? -1 : 0,
                rateLimitWait
                        ? (job.getSendWaitStartedAt() != null ? job.getSendWaitStartedAt() : now)
                        : null);
        if (updated == 0) {
            log.warn("連携ジョブ再試行遷移のCASに失敗: jobId={}", jobId);
            return;
        }

        recordEvent(jobId, fromStatus, "RETRYABLE",
                SafeErrorPolicy.safeJobMessage(errorCode, errorMessageSafe));
    }

    /** 待機上限超過の失敗。待機の試行は試行回数に数えず、結果不明の試行の有無はイベントで区別する。 */
    private void failRateLimitWaitExceeded(IntegrationJob job) {
        String errorCode = "RATE_LIMIT_WAIT_EXCEEDED";
        String safeMessage = "error.accounting.freeeRateLimitWaitExceeded";
        int updated = baseMapper.transitionRateLimitWaitExceeded(job.getId(), job.getVersion(),
                errorCode, SafeErrorPolicy.errorCategory(errorCode),
                SafeErrorPolicy.safeJobMessage(errorCode, safeMessage));
        if (updated == 0) {
            log.warn("連携ジョブ待機超過遷移のCASに失敗: jobId={}", job.getId());
            return;
        }
        recordEvent(job.getId(), job.getStatus(), "FAILED",
                SafeErrorPolicy.safeJobMessage(errorCode, safeMessage));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void markFailed(Long jobId, String errorCode, String safeMessage) {
        IntegrationJob job = getById(jobId);
        if (job == null) return;
        if ("SUCCEEDED".equals(job.getStatus()) || "FAILED".equals(job.getStatus()) || "CANCELLED".equals(job.getStatus())) {
            log.warn("連携ジョブ失敗遷移をスキップ: jobId={} status={}", jobId, job.getStatus());
            return;
        }

        String fromStatus = job.getStatus();
        int updated = baseMapper.transitionToFailed(jobId, job.getVersion(), fromStatus,
                SafeErrorPolicy.safeErrorCode(errorCode), SafeErrorPolicy.errorCategory(errorCode),
                SafeErrorPolicy.safeJobMessage(errorCode, safeMessage));
        if (updated == 0) {
            log.warn("連携ジョブ失敗遷移のCASに失敗: jobId={}", jobId);
            return;
        }

        if (isResultUnknown(errorCode)) {
            recordEvent(jobId, fromStatus, RESULT_UNKNOWN_EVENT,
                    SafeErrorPolicy.safeJobMessage(errorCode, safeMessage));
        }
        recordEvent(jobId, fromStatus, "FAILED", SafeErrorPolicy.safeJobMessage(errorCode, safeMessage));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void cancelJob(Long jobId, String reason) {
        IntegrationJob job = getById(jobId);
        if (job == null) {
            throw new BusinessException(404, "ジョブが見つかりません");
        }
        // 1. SALES_INVOICE_CANCEL は全状態で取消不可 (400)
        if ("SALES_INVOICE_CANCEL".equals(job.getJobType())) {
            throw new BusinessException(400, "CANNOT_CANCEL_CANCELLATION_JOB: 取消連携ジョブ(SALES_INVOICE_CANCEL)はキャンセルできません");
        }
        // 2. 終端状態 (SUCCEEDED, CANCELLED) は取消不可 (400)
        if ("SUCCEEDED".equals(job.getStatus()) || "CANCELLED".equals(job.getStatus())) {
            throw new BusinessException(400, "CANNOT_CANCEL_TERMINAL_JOB: 完了済みのジョブはキャンセルできません (status=" + job.getStatus() + ")");
        }
        // 3. RUNNING 状態の取消マトリクス:
        //    - BP仕入/支払/経費 (PURCHASE_PAYMENT_SYNC, EXPENSE_PAYMENT_SYNC, BP_PURCHASE_SYNC) は RUNNING 取消拒否 (400)
        //    - 売上/入金 (SALES_INVOICE_SYNC, INVOICE_PAYMENT_SYNC) は RUNNING 取消許可 -> CANCELLED 遷移
        //    - 入金消込の反映 (DEPOSIT_RECONCILE_SYNC) は RUNNING 取消拒否: freeeで消込が成立しても補償する手段が無く、
        //      ジョブだけ CANCELLED になってSESとfreeeの食い違いが見えなくなるため
        if ("RUNNING".equals(job.getStatus())) {
            if ("PURCHASE_PAYMENT_SYNC".equals(job.getJobType())
                    || "EXPENSE_PAYMENT_SYNC".equals(job.getJobType())
                    || "BP_PURCHASE_SYNC".equals(job.getJobType())
                    || "EXPENSE_DEAL_SYNC".equals(job.getJobType())
                    || "DEPOSIT_RECONCILE_SYNC".equals(job.getJobType())) {
                throw new BusinessException(400, "CANNOT_CANCEL_RUNNING_JOB: 仕入・経費・入金消込反映ジョブの実行中キャンセルは許可されていません");
            }
        }

        // 4. FAILED は取引作成系の送信ジョブと入金消込の反映ジョブだけ取消せる。FAILEDは再試行しても固定スナップショットのまま
        //    同じ失敗になり（freeeの期首日より前の発生日など）、送信ボタンも previousJobFailed で拒否するため、取消さないと二度と送れない。
        //    取消後の再送信は新しい世代になり、作成前にfreeeの既存取引を確認する（失敗前に作成されていれば作らない）。
        boolean failedCreateJob = "FAILED".equals(job.getStatus());
        if (failedCreateJob && !FAILED_CANCELLABLE_JOB_TYPES.contains(job.getJobType())) {
            throw new BusinessException(400, "CANNOT_CANCEL_TERMINAL_JOB: 失敗したジョブは再試行してください (status=FAILED)");
        }

        String fromStatus = job.getStatus();
        String safeReason = SafeErrorPolicy.safeJobMessage("USER_CANCELLED", reason);
        int updated = failedCreateJob
                ? baseMapper.transitionFailedToCancelled(jobId, job.getVersion(), safeReason)
                : baseMapper.transitionToCancelled(jobId, job.getVersion(), safeReason);
        if (updated == 0) {
            throw new BusinessException(409, "ジョブの状態が変更されました。再試行してください。");
        }

        recordEvent(jobId, fromStatus, "CANCELLED", SafeErrorPolicy.safeJobMessage("USER_CANCELLED", reason));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean cancelBySystem(IntegrationJob job, String errorCode, String safeMessage) {
        if (job == null || job.getId() == null || job.getStatus() == null) {
            return false;
        }
        String fromStatus = job.getStatus();
        String safe = SafeErrorPolicy.safeJobMessage(errorCode, safeMessage);
        int updated = baseMapper.transitionToCancelledBySystem(job.getId(), job.getVersion(), fromStatus,
                SafeErrorPolicy.safeErrorCode(errorCode), safe);
        if (updated == 0) {
            log.warn("連携ジョブのシステム取消をスキップ（状態が変わった）: jobId={} status={}", job.getId(), fromStatus);
            return false;
        }
        recordEvent(job.getId(), fromStatus, "CANCELLED", safe);
        return true;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean markActionRequired(Long jobId, String errorCode, String safeMessage) {
        if (jobId == null) {
            return false;
        }
        String safe = SafeErrorPolicy.safeJobMessage(errorCode, safeMessage);
        int updated = baseMapper.markSucceededActionRequired(jobId, SafeErrorPolicy.safeErrorCode(errorCode), safe);
        if (updated == 0) {
            return false;
        }
        recordEvent(jobId, "SUCCEEDED", "ACTION_REQUIRED", safe);
        return true;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean markCancelledActionRequired(Long jobId, String errorCode, String safeMessage) {
        if (jobId == null) {
            return false;
        }
        String safe = SafeErrorPolicy.safeJobMessage(errorCode, safeMessage);
        int updated = baseMapper.markCancelledActionRequired(jobId, SafeErrorPolicy.safeErrorCode(errorCode), safe);
        if (updated == 0) {
            return false;
        }
        recordEvent(jobId, "CANCELLED", "ACTION_REQUIRED", safe);
        return true;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void resetForManualRetry(Long jobId) {
        IntegrationJob job = getById(jobId);
        if (job == null) {
            throw new BusinessException(404, "ジョブが見つかりません");
        }
        if (!"RETRYABLE".equals(job.getStatus()) && !"FAILED".equals(job.getStatus())) {
            throw new BusinessException(400, "再試行可能なステータス(RETRYABLE / FAILED)ではありません (現在: " + job.getStatus() + ")");
        }
        // #1574 段8: 手動再試行も送信の再開であるため、切り替え済み法人の
        // freee会計ジョブは再実行待ちへ戻さない（戻してもWorkerが取消するだけ）。
        assertFreeeSendNotStopped(job.getJobType(), job.getTenantId(), job.getLegalEntityId());

        String fromStatus = job.getStatus();
        int updated = baseMapper.transitionToManualRetry(jobId, job.getVersion());
        if (updated == 0) {
            throw new BusinessException(409, "ジョブの状態が変更されました。再試行してください。");
        }

        recordEvent(jobId, fromStatus, "PENDING", "手動リトライにより再実行待ちへ変更");
    }

    @Override
    public List<IntegrationJobEvent> listEvents(Long jobId) {
        return jobEventMapper.selectList(new LambdaQueryWrapper<IntegrationJobEvent>()
                .eq(IntegrationJobEvent::getJobId, jobId)
                .orderByAsc(IntegrationJobEvent::getId));
    }

    @Override
    public IntegrationJob getLatestJob(String targetType, Long targetId, String jobType) {
        LambdaQueryWrapper<IntegrationJob> wrapper = new LambdaQueryWrapper<IntegrationJob>()
                .eq(IntegrationJob::getTargetType, targetType)
                .eq(IntegrationJob::getTargetId, targetId);
        if (jobType != null && !jobType.isBlank()) {
            wrapper.eq(IntegrationJob::getJobType, jobType);
        }
        return getOne(wrapper.orderByDesc(IntegrationJob::getId).last("LIMIT 1"));
    }

    @Override
    public List<IntegrationJob> listDueJobs(int limit) {
        // #1711: 送信抑制中の接続のジョブは取らない（ほかの接続は進める）
        return baseMapper.selectDueJobsExcludingSuspended(LocalDateTime.now(), Math.min(limit, 100));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public int recoverStaleRunningJobs(int leaseMinutes) {
        LocalDateTime threshold = LocalDateTime.now().minusMinutes(Math.max(1, leaseMinutes));
        return baseMapper.recoverStaleRunning(threshold);
    }

    @Override
    public List<IntegrationJob> listStaleRunningJobs(int leaseMinutes) {
        LocalDateTime threshold = LocalDateTime.now().minusMinutes(Math.max(1, leaseMinutes));
        return baseMapper.selectList(new LambdaQueryWrapper<IntegrationJob>()
                .eq(IntegrationJob::getStatus, "RUNNING")
                .lt(IntegrationJob::getUpdatedAt, threshold)
                .eq(IntegrationJob::getDeletedFlag, 0)
                .orderByAsc(IntegrationJob::getId));
    }

    @Override
    public void recordJobEvent(Long jobId, String eventType, String detail, String reasonCode) {
        String msg = reasonCode != null && !reasonCode.isBlank()
                ? SafeErrorPolicy.safeJobMessage(reasonCode, reasonCode)
                : SafeErrorPolicy.safeJobMessage(eventType, detail);
        recordEvent(jobId, null, eventType, msg);
    }

    private void recordEvent(Long jobId, String fromStatus, String toStatus, String safeDetail) {
        IntegrationJob job = getById(jobId);
        IntegrationJobEvent event = IntegrationJobEvent.builder()
                .jobId(jobId)
                .correlationId(job != null && job.getCorrelationId() != null ? job.getCorrelationId() : safeCorrelation())
                .fromStatus(fromStatus)
                .toStatus(toStatus)
                .occurredAt(LocalDateTime.now())
                .safeDetail(SafeErrorPolicy.safeJobMessage(toStatus, safeDetail))
                .build();
        jobEventMapper.insert(event);
    }

    private String safeCorrelation() {
        String current = CorrelationContext.current();
        return current != null ? current : "job-corr-" + java.util.UUID.randomUUID();
    }

    private String safeIdentifier(String value) {
        return CorrelationContext.safeIdentifier(value);
    }
}
