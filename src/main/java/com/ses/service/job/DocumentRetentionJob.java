package com.ses.service.job;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.util.LogRedaction;
import com.ses.entity.Document;
import com.ses.mapper.DocumentMapper;
import com.ses.privacy.production.retention.hold.HoldSubjectResolver;
import com.ses.privacy.production.retention.hold.PrivacyHoldGate;
import com.ses.privacy.production.retention.hold.PrivacyHoldPath;
import com.ses.privacy.production.retention.hold.PrivacyHoldPathGuard;
import com.ses.service.document.DocumentEligibilityService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 保存年数経過文書の自動廃棄候補抽出バッチジョブ（T026）。
 *
 * <p>NF01 F3: 廃棄申請の登録は文書の証跡利用可否を変えるため、{@link DocumentEligibilityService} を通して
 * 文書ごとの短いtransactionで行う（文書行のX lock → 条件の再確認 → 申請insert → epochの増分）。本jobは
 * tenant contextを持たずに全tenantの文書を扱うため、各文書の増分と照合は文書行自身のtenantで行う。</p>
 *
 * <p>NF07 A1H-2（D3）: 文書の tenant ごとに、その回の最初の文書の前に保全 hold の gate を1回だけ照会し（snapshot）、
 * hold に当たる・分類が UNKNOWN・gate が判定できない文書は申請を作らずに飛ばして件数を警告する。hold 機構を使っていない
 * tenant では増える照会はこの1回だけで、抽出の結果は変わらない。回の途中で開始された hold は次の回から効く。
 * 文書台帳の副本（履歴取込の {@code RESUME_INGESTION}）も同じ本人導出で止まる。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DocumentRetentionJob {

    private final DocumentMapper documentMapper;
    private final DocumentEligibilityService documentEligibilityService;
    private final PrivacyHoldPathGuard privacyHoldPathGuard;

    /**
     * 既存文書の確定・保存期限補完用（#1470・#1471）。単体生成の試験では未配線で、
     * その場合は補完を飛ばして従来の抽出だけ行う。
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.DocumentService documentService;

    /** 保存期限の判定に使う時計。直接生成する試験では未配線で、その場合は system の時計を使う。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private java.time.Clock clock;

    /** 生成済みなのに下書きのまま残り得る法定文書と、期限未確定を補う対象。 */
    private static final List<String> RETENTION_BACKFILL_TYPES = List.of(
            "INVOICE_OUT", "CONTRACT", "QUOTATION", "WORK_REPORT",
            "ORDER_ACKNOWLEDGEMENT", "LABOR_CONDITION_NOTICE",
            // 待遇の書類（#1520）。退職まで期限を空にしておき、ここで補う。
            "HIRING_TREATMENT_STATEMENT", "DISPATCH_TREATMENT_STATEMENT", "TREATMENT_EXPLANATION_MATERIAL");

    /**
     * 毎日深夜 02:30 に実行され、保存期限が切れた非ホールド文書を廃棄申請候補（PENDING）に追加する。
     */
    @Scheduled(cron = "0 30 2 * * ?")
    @net.javacrumbs.shedlock.spring.annotation.SchedulerLock(name = "DocumentRetentionJob_processExpiredDocuments", lockAtLeastFor = "PT1M", lockAtMostFor = "PT30M")
    public void processExpiredDocuments() {
        log.info("[保存期限ジョブ] 保存期限経過文書のチェックを開始します");

        backfillRetention();

        LocalDate today = clock == null ? LocalDate.now() : LocalDate.now(clock);

        List<Document> expiredDocs = documentMapper.selectList(new LambdaQueryWrapper<Document>()
                .le(Document::getRetentionUntil, today)
                .eq(Document::getLegalHoldFlag, 0)
                .eq(Document::getStatus, "CONFIRMED"));

        int createdCount = 0;
        int failedCount = 0;
        int heldCount = 0;
        Map<String, PrivacyHoldPathGuard.Batch> holdBatches = new LinkedHashMap<>();
        try {
            for (Document doc : expiredDocs) {
                // NF07 保全hold（D3）。tenant ごとの snapshot は最初の文書で1回だけ取る
                PrivacyHoldPathGuard.Batch holdBatch = holdBatches.computeIfAbsent(doc.getTenantId(),
                        tenantId -> privacyHoldPathGuard.openBatch(PrivacyHoldPath.D3, tenantId));
                PrivacyHoldGate.Verdict verdict = holdBatch.rowVerdict(
                        List.of(PrivacyHoldPath.documentElement(doc.getDocumentType())),
                        HoldSubjectResolver.DOCUMENT_TABLE, doc.getId());
                if (verdict != PrivacyHoldGate.Verdict.ALLOW) {
                    holdBatch.skip(verdict);
                    heldCount++;
                    continue;
                }
                try {
                    // 抽出時の行は古い可能性があるため、条件はserviceがlock取得後に読み直して再確認する。
                    if (documentEligibilityService.registerRetentionDisposalCandidate(doc.getTenantId(), doc.getId(), today)) {
                        createdCount++;
                    }
                } catch (RuntimeException failure) {
                    // 1文書の失敗（epoch上限・行の消失等）で残りの文書の抽出を止めない。
                    failedCount++;
                    log.warn("[保存期限ジョブ] 廃棄候補の登録に失敗したため次の文書へ進みます: documentId={} exceptionType={}",
                            doc.getId(), LogRedaction.exceptionType(failure));
                }
            }
        } finally {
            holdBatches.values().forEach(PrivacyHoldPathGuard.Batch::close);
        }

        if (failedCount > 0) {
            // 個別のWARNだけではDB障害等の系統的な失敗が埋もれるため、件数をERRORで1件だけ残す。
            log.error("[保存期限ジョブ] 廃棄候補の登録に失敗した文書があります: 失敗数={} 対象文書数={} 新規廃棄候補作成数={} 保全hold保留数={}",
                    failedCount, expiredDocs.size(), createdCount, heldCount);
        } else {
            log.info("[保存期限ジョブ] 抽出完了: 対象文書数={} 新規廃棄候補作成数={} 保全hold保留数={}",
                    expiredDocs.size(), createdCount, heldCount);
        }
    }

    /**
     * 確定漏れ・保存期限未確定の既存文書を補う（#1470・#1471）。
     *
     * <p>請求書・契約書等は生成時に確定するよう直したが、修正前に作られた文書は
     * DRAFT・保存期限NULLのまま残り、廃棄候補に永遠に抽出されない。退職済み要員への
     * 労働条件通知書も、確定済み・期限NULLのまま残った分がある。待遇の書類（#1520）は、
     * 退職まで期限NULLで待ち、起算日が決まった日の回で補う。対象種別に限って
     * {@code confirmIfDraftForRetentionJob}（文書行のtenantを渡すjob専用入口）を呼び直し、
     * 確定と期限算出（契約終了日・退職日から）を
     * 補う。起算日がまだ無い文書（在職中・契約終了日未登録）は期限NULLのまま残り、
     * 翌日以降の実行で再計算される。1文書の失敗で残りを止めない。</p>
     */
    private void backfillRetention() {
        if (documentService == null) {
            return;
        }
        List<Document> targets = documentMapper.selectList(new LambdaQueryWrapper<Document>()
                .in(Document::getDocumentType, RETENTION_BACKFILL_TYPES)
                .and(w -> w.eq(Document::getStatus, "DRAFT")
                        .or(inner -> inner.in(Document::getStatus, "CONFIRMED", "AMENDED")
                                .isNull(Document::getRetentionUntil)))
                .eq(Document::getLegalHoldFlag, 0)
                .orderByAsc(Document::getId));
        int failedCount = 0;
        for (Document doc : targets) {
            try {
                documentService.confirmIfDraftForRetentionJob(doc.getTenantId(), doc.getId());
            } catch (RuntimeException failure) {
                failedCount++;
                log.warn("[保存期限ジョブ] 確定・保存期限の補完に失敗したため次の文書へ進みます: documentId={} exceptionType={}",
                        doc.getId(), LogRedaction.exceptionType(failure));
            }
        }
        if (!targets.isEmpty()) {
            log.info("[保存期限ジョブ] 確定・保存期限の補完: 対象={} 失敗={}", targets.size(), failedCount);
        }
    }
}
