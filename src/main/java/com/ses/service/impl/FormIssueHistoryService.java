package com.ses.service.impl;

import com.ses.entity.FormIssueHistory;
import com.ses.mapper.FormIssueHistoryMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.function.Function;

/**
 * 帳票の発行回数・初回発行日時と発行時 snapshot（#858 項目4・5）。
 *
 * <p>対象帳票は現行のPDF発行経路から特定した5種:
 * 請求書（返還請求書含む）・見積書（下書きプレビューを除く）・注文請書・
 * BP注文書・作業報告書（提出済／確定のみ）。注文請書とBP注文書は台帳正本を
 * 返す方式のため、再ダウンロードでは正本の写しに再発行印を重ねる
 * （正本自体は変えない）。注文請書・BP注文書とも生成／発行操作では
 * snapshot だけを固定して数えず、最初の交付（社内・ポータルの
 * ダウンロード）を1回目と数える（PR #961 高2・再review 中2）。</p>
 *
 * <p>発行カウントはPDF生成・交付が成功したときだけ残る。動的生成の帳票は
 * {@link #issue} が「現在の回数+1」を想定して描画し、成功後に原子加算する。
 * 並行発行で想定と実数がずれた場合は実数で描き直すため、2回目のPDFに
 * 再発行表示が欠けることはない。描き直しや交付が失敗したら加算を補償する。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class FormIssueHistoryService {

    public static final String INVOICE = "INVOICE";
    public static final String QUOTATION = "QUOTATION";
    public static final String SALES_ORDER = "SALES_ORDER";
    public static final String BP_ORDER = "BP_ORDER";
    public static final String WORK_REPORT = "WORK_REPORT";

    private final FormIssueHistoryMapper mapper;

    /**
     * 発行状態。staffName / basicContractName / basicContractDate は
     * 描画に使う実効値（snapshot取得済みなら snapshot、未取得なら現在値）。
     */
    public record IssueState(int issueCount, LocalDateTime firstIssuedAt,
                             String staffName, String basicContractName,
                             LocalDate basicContractDate, boolean snapshotCaptured) {

        /** 2回目以降の発行か（再発行表示の要否）。 */
        public boolean reissue() {
            return issueCount >= 2;
        }

        /** 再発行表示に出す初回発行日（初回・未発行は null）。 */
        public LocalDate reissueDate() {
            return reissue() && firstIssuedAt != null ? firstIssuedAt.toLocalDate() : null;
        }
    }

    /** 現在の発行状態（未発行は回数0。snapshot未取得時は現在値を実効値にする）。 */
    public IssueState peek(String tenantId, String formType, Long formId,
                           String currentStaffName, String currentBasicContractName,
                           LocalDate currentBasicContractDate) {
        FormIssueHistory row = formId == null ? null
                : mapper.selectByForm(tenantOf(tenantId), formType, formId);
        if (row == null) {
            return new IssueState(0, null, currentStaffName, currentBasicContractName,
                    currentBasicContractDate, false);
        }
        return toState(row, currentStaffName, currentBasicContractName, currentBasicContractDate);
    }

    /**
     * 動的生成帳票の発行。renderer には今回の発行状態（回数・初回発行日時・
     * 実効snapshot値）を渡す。生成成功後にだけ回数を残す。
     */
    public <T> T issue(String tenantId, String formType, Long formId,
                       String currentStaffName, String currentBasicContractName,
                       LocalDate currentBasicContractDate,
                       Function<IssueState, T> renderer) {
        String tenant = tenantOf(tenantId);
        IssueState before = peek(tenant, formType, formId, currentStaffName,
                currentBasicContractName, currentBasicContractDate);
        LocalDateTime now = LocalDateTime.now();
        IssueState assumed = new IssueState(before.issueCount() + 1,
                before.firstIssuedAt() != null ? before.firstIssuedAt() : now,
                before.staffName(), before.basicContractName(), before.basicContractDate(),
                before.snapshotCaptured());
        T rendered = renderer.apply(assumed);
        IssueState claimed = claim(tenant, formType, formId, currentStaffName,
                currentBasicContractName, currentBasicContractDate, now);
        if (claimed.issueCount() == assumed.issueCount()
                && java.util.Objects.equals(claimed.firstIssuedAt(), assumed.firstIssuedAt())) {
            return rendered;
        }
        // 並行発行で回数がずれた。実数の状態で描き直し、失敗したら加算を戻す。
        try {
            return renderer.apply(claimed);
        } catch (RuntimeException e) {
            compensate(tenant, formType, formId);
            throw e;
        }
    }

    /**
     * 発行時 snapshot だけを固定し、発行回数は数えない（PR #961 高2・再review 中2）。
     * 台帳正本方式の生成／発行操作（注文請書・BP注文書）で使い、
     * 最初の交付を1回目にする。
     */
    public void captureSnapshot(String tenantId, String formType, Long formId,
                                String currentStaffName, String currentBasicContractName,
                                LocalDate currentBasicContractDate) {
        mapper.captureSnapshot(tenantOf(tenantId), formType, formId,
                trimToNull(currentStaffName), trimToNull(currentBasicContractName),
                currentBasicContractDate);
    }

    /**
     * 台帳正本方式の帳票（注文請書・BP注文書）の交付を記録する。
     * PDFを実際に渡すダウンロード経路（社内・ポータル）で呼ぶこと。戻り値が
     * 2回目以降なら呼び出し側で写しに再発行印を重ねる。
     */
    public IssueState recordIssue(String tenantId, String formType, Long formId,
                                  String currentStaffName, String currentBasicContractName,
                                  LocalDate currentBasicContractDate) {
        return claim(tenantOf(tenantId), formType, formId, currentStaffName,
                currentBasicContractName, currentBasicContractDate, LocalDateTime.now());
    }

    /** 記録済み発行の取り消し（交付失敗時の補償）。失敗しても元の例外を優先する。 */
    public void compensate(String tenantId, String formType, Long formId) {
        try {
            String tenant = tenantOf(tenantId);
            if (mapper.compensateIssue(tenant, formType, formId) == 0) {
                mapper.deleteIfFirstIssue(tenant, formType, formId);
            }
        } catch (Exception e) {
            log.warn("[帳票] 発行回数の補償に失敗しました: formType={} formId={} error={}",
                    formType, formId, e.getMessage());
        }
    }

    private IssueState claim(String tenant, String formType, Long formId,
                             String currentStaffName, String currentBasicContractName,
                             LocalDate currentBasicContractDate, LocalDateTime issuedAt) {
        mapper.claimIssue(tenant, formType, formId, issuedAt,
                trimToNull(currentStaffName), trimToNull(currentBasicContractName),
                currentBasicContractDate);
        FormIssueHistory row = mapper.selectByForm(tenant, formType, formId);
        if (row == null) {
            // upsert直後に読めないのは想定外。想定状態で生成を止めない。
            log.warn("[帳票] 発行履歴を読み戻せませんでした: formType={} formId={}", formType, formId);
            return new IssueState(1, issuedAt, currentStaffName, currentBasicContractName,
                    currentBasicContractDate, true);
        }
        return toState(row, currentStaffName, currentBasicContractName, currentBasicContractDate);
    }

    private IssueState toState(FormIssueHistory row, String currentStaffName,
                               String currentBasicContractName,
                               LocalDate currentBasicContractDate) {
        boolean captured = Integer.valueOf(1).equals(row.getSnapshotCaptured());
        return new IssueState(
                row.getIssueCount() == null ? 0 : row.getIssueCount(),
                row.getFirstIssuedAt(),
                captured ? row.getStaffNameSnapshot() : currentStaffName,
                captured ? row.getBasicContractNameSnapshot() : currentBasicContractName,
                captured ? row.getBasicContractDateSnapshot() : currentBasicContractDate,
                captured);
    }

    /**
     * 履歴のtenant区分。帳票自体の認可は呼び出し側で済んでいるため、ここでは
     * 明示tenant、無ければ現在のtenant文脈、最後に default へ寄せる。
     */
    static String tenantOf(String tenantId) {
        if (StringUtils.hasText(tenantId)) {
            return tenantId.trim();
        }
        return com.ses.service.accounting.AccountingTenantContextHolder.getTenantId();
    }

    private static String trimToNull(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }
}
