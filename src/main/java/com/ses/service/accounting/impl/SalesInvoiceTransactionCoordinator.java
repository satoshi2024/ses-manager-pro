package com.ses.service.accounting.impl;

import com.ses.dto.accounting.canonical.CanonicalDealResult;
import com.ses.entity.IntegrationConnection;
import com.ses.entity.IntegrationJob;
import com.ses.service.integration.IntegrationJobService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * 売上請求ジョブの外部呼出結果をDBトランザクション内で原子反映するコーディネーター。
 * in-flight 取消時の CANCELLED_EXTERNALLY_CREATED イベント記録と補償ジョブ作成を同一 Tx で実行し、
 * 補償ジョブ登録例外時には全ロールバックを保証する (R1-P1-02)。
 * ただし切り替え済み法人の送信停止（409）だけは例外で、補償取消を登録できない代わりに
 * 「freeeに取引が残った」要対応の印を元ジョブへ残して確定する（PR #1622 review 低2）。
 * ロールバックすると記録まで消え、freeeに残った取引がログでしか分からなくなるためである。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SalesInvoiceTransactionCoordinator {

    private final IntegrationJobService jobService;
    /**
     * 送信成功後に、既に消込済みの入金明細をfreeeへ反映するジョブを登録する（先に消込してから送信した場合）。
     * 売上連携サービスはこのコーディネーターに依存するため、循環しないよう遅延取得する。
     */
    private final org.springframework.beans.factory.ObjectProvider<com.ses.service.accounting.SalesInvoiceIntegrationService>
            salesInvoiceIntegration;

    /** 補償取消を登録できずfreeeに取引が残った要対応の理由コード。 */
    static final String COMPENSATION_CANCEL_NOT_QUEUED = "COMPENSATION_CANCEL_NOT_QUEUED";

    /** 要対応の案内文言キー（文言はmessages側で用意する）。 */
    static final String COMPENSATION_CANCEL_NOT_QUEUED_MESSAGE = "accounting.compensationCancel.notQueued";

    /**
     * 補償ジョブ登録を savepoint（NESTED）で実行するための自プロキシ。
     * 登録が409で失敗しても外側のTxを rollback-only にせず、要対応の記録を確定できるようにする。
     * テストslice等で未配線なら直接呼ぶ（その場合は従来どおり例外で全ロールバック）。
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.beans.factory.ObjectProvider<SalesInvoiceTransactionCoordinator> selfProvider;

    @Transactional(rollbackFor = Exception.class)
    public void handleSalesInvoiceResult(Long jobId, IntegrationJob job, IntegrationConnection conn, CanonicalDealResult result) {
        IntegrationJob currentJob = jobService.getById(jobId);
        if (currentJob == null) return;

        // #1713: freeeが返した取引IDは成否・取消状態にかかわらず先に保存する
        // （AMOUNT_MISMATCH・通信中取消でも、freeeに残った取引を画面から辿れるようにする）。
        if (result.getExternalId() != null && !result.getExternalId().isBlank()) {
            jobService.recordProviderMetadata(jobId, result.getExternalId(),
                    result.getProviderRequestId(), null);
        }

        if (result.isSuccess()) {
            if ("CANCELLED".equals(currentJob.getStatus())) {
                log.warn("Sales invoice job {} was cancelled in-flight but deal {} was created externally. Enqueueing compensation cancel job.",
                        jobId, result.getExternalId());
                jobService.recordJobEvent(jobId, "CANCELLED_EXTERNALLY_CREATED",
                        "外部取引(dealId=" + result.getExternalId() + ")が作成されましたがジョブは通信中にキャンセルされました", "CANCELLED_EXTERNALLY_CREATED");

                String compPayload = "{\"invoiceId\":" + job.getTargetId() + ",\"externalDealId\":\"" + result.getExternalId() + "\",\"reason\":\"IN_FLIGHT_CANCEL_COMPENSATION\"}";
                String compHash = calculateSha256(compPayload);
                try {
                    SalesInvoiceTransactionCoordinator self =
                            selfProvider == null ? null : selfProvider.getIfAvailable();
                    if (self != null) {
                        self.createCompensationCancelJob(job, conn, result.getExternalId(), compPayload, compHash);
                    } else {
                        createCompensationCancelJob(job, conn, result.getExternalId(), compPayload, compHash);
                    }
                } catch (com.ses.common.exception.BusinessException e) {
                    if (e.getCode() != 409
                            || !com.ses.service.integration.FreeeAccountingJobTypes.STOPPED_MESSAGE_KEY
                                    .equals(e.getMessageKey())) {
                        throw e;
                    }
                    // 切り替え済み法人では補償取消（freee取引の削除）も送信停止で登録できない。
                    // freeeに取引が残ったことを元ジョブの記録（取引ID・要対応の印・イベント）に残して確定する。
                    // ログだけにすると、freeeの画面でどの取引（取引ID）を消すべきか画面から辿れない。
                    // 取引IDは冒頭で保存済み（#1713）。
                    log.warn("補償取消ジョブを登録できませんでした（切り替え済み法人の送信停止）。freeeに取引が残っています（要対応）: jobId={} dealId={} error_code={}",
                            jobId, result.getExternalId(), COMPENSATION_CANCEL_NOT_QUEUED);
                    jobService.markCancelledActionRequired(jobId, COMPENSATION_CANCEL_NOT_QUEUED,
                            COMPENSATION_CANCEL_NOT_QUEUED_MESSAGE);
                }
            } else {
                if (result.isAdoptedExisting()) {
                    // 新しく作成せずfreeeに既にあった取引を採用した（再試行・タイムアウト後の照合）。新規作成と区別して残す
                    jobService.recordJobEvent(jobId, "ADOPTED_EXISTING_DEAL", "accounting.event.adoptedExistingDeal", null);
                }
                jobService.markSucceeded(jobId, result.getExternalId(), result.getProviderRequestId(),
                        "freee取引登録成功: dealId=" + result.getExternalId());
                reflectReconciledDeposits(job);
            }
        } else {
            if (result.isRetryable()) {
                jobService.markRetryable(jobId, result.getErrorCode(), result.getErrorMessageSafe(),
                        result.getRetryAfterSeconds());
            } else {
                jobService.markFailed(jobId, result.getErrorCode(), result.getErrorMessageSafe());
            }
        }
    }

    /**
     * 補償取消ジョブを savepoint（NESTED）で登録する。登録の失敗で外側のTx（イベント記録・要対応の印）まで
     * 巻き戻さないためである。既存の補償取消ジョブがCANCELLED（切り替え中の送信停止等）なら閉じた世代として
     * 次の世代キーで登録し直す（同じキーのまま返すと取消が実行されない。売上取消ジョブと同じ型）。
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NESTED,
            rollbackFor = Exception.class)
    public IntegrationJob createCompensationCancelJob(IntegrationJob job, IntegrationConnection conn,
                                                      String externalDealId, String compPayload, String compHash) {
        String baseKey = "COMPENSATE_CANCEL:" + job.getTargetId() + ":" + externalDealId;
        String key = baseKey;
        for (int generation = 0; generation < 1000; generation++) {
            key = generation == 0 ? baseKey : baseKey + ":g" + generation;
            IntegrationJob existing = jobService.getByIdempotencyKey(key);
            if (existing == null || !"CANCELLED".equals(existing.getStatus())) {
                break;
            }
        }
        return jobService.createJob(
                conn.getId(), "SALES_INVOICE_CANCEL", "INVOICE", job.getTargetId(), key, compHash,
                // NF09: 補償取消は元ジョブと同じ法人で実行する（接続の法人は全社共通ではNULL）
                compPayload, conn.getTenantId(), job.getLegalEntityId(), job.getOrganizationId());
    }

    /**
     * 請求書の取引が作成できたら、その請求書へ既に消込済みの入金明細をfreeeの消込へ反映する（消込が送信より先だと、
     * 消込の時点では反映先の取引が無く登録されないため）。登録は savepoint（NESTED）で行い、失敗しても送信成功の記録は残す。
     */
    private void reflectReconciledDeposits(IntegrationJob job) {
        if (job == null || job.getTargetId() == null || !"SALES_INVOICE_SYNC".equals(job.getJobType())
                || salesInvoiceIntegration == null) {
            return;
        }
        com.ses.service.accounting.SalesInvoiceIntegrationService sync = salesInvoiceIntegration.getIfAvailable();
        if (sync == null) {
            return;
        }
        try {
            sync.enqueueDepositReconcilesForInvoice(job.getTargetId());
        } catch (com.ses.common.exception.BusinessException e) {
            if (e.getCode() == 409
                    && com.ses.service.integration.FreeeAccountingJobTypes.STOPPED_MESSAGE_KEY
                            .equals(e.getMessageKey())) {
                // 切り替え済み法人の送信停止は失敗ではない（freeeへ反映しないのが正しい終端）
                log.info("切り替え済み法人の送信停止のため、送信後の入金消込の反映を行いません: invoiceId={}",
                        job.getTargetId());
            } else {
                log.warn("送信後の入金消込の反映ジョブを登録できませんでした（送信成功は記録済み）: invoiceId={} error_code=DEPOSIT_RECONCILE_ENQUEUE_FAILED exceptionClass={}",
                        job.getTargetId(), e.getClass().getSimpleName());
            }
        } catch (RuntimeException e) {
            log.warn("送信後の入金消込の反映ジョブを登録できませんでした（送信成功は記録済み）: invoiceId={} error_code=DEPOSIT_RECONCILE_ENQUEUE_FAILED exceptionClass={}",
                    job.getTargetId(), e.getClass().getSimpleName());
        }
    }

    private String calculateSha256(String input) {
        if (input == null) return null;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new RuntimeException("SHA-256 calculation failed", e);
        }
    }
}
