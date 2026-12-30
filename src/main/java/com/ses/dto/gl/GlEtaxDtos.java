package com.ses.dto.gl;

import com.ses.entity.gl.GlEtaxCode;
import com.ses.entity.gl.GlEtaxExport;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** 電子申告用のファイル（AC-13 #1577）の受け渡し。 */
public final class GlEtaxDtos {

    private GlEtaxDtos() {
    }

    /** 直す所。画面にはそのまま message を出す。 */
    public record IssueView(String code, String message) {
    }

    public record MappingRow(Long accountId, String accountCode, String accountName, String displaySection,
                             String etaxAccountCode, String etaxLabel, String detailStatementType, boolean codeValid,
                             Integer version) {
    }

    /** version は一覧（MappingRow）で画面が持った値。送られたときだけ照合し、違えば409（未送信は互換）。 */
    @Data
    public static class MappingSaveRequest {
        private Integer version;
        @Size(max = 20, message = "error.gl.etax.codeInvalid")
        private String etaxAccountCode;
        @Size(max = 30, message = "error.gl.etax.detailTypeInvalid")
        private String detailStatementType;
    }

    @Data
    public static class MappingDefaultsRequest {
        @NotNull(message = "error.gl.validation.legalEntityRequired")
        private Long legalEntityId;
    }

    public record PeriodView(Long periodId, String name, LocalDate startDate, LocalDate endDate, String status,
                             Long finalizedStatementId, Integer finalizedVersionNo) {
    }

    public record Overview(List<PeriodView> periods, List<GlEtaxExport> exports) {
    }

    public record CodeSearchResult(String tableVersion, List<GlEtaxCode> codes) {
    }

    public record RowView(String name, String value, String kind, int level, String code) {
    }

    public record StatementRows(String type, String title, List<RowView> rows) {
    }

    /**
     * 財務諸表CSVの検査の結果。
     *
     * @param frozen 前に出したときの会社名と対応を使っているか
     * @param mappingChanged 前に出した後で、会社名か科目の対応が変わったか
     * @param exportable fileを出せるか（確定した期の最新の確定版で、直す所が無い）
     */
    public record StatementCheck(Long statementId, Integer versionNo, String statementStatus, String companyName,
                                 boolean frozen, boolean mappingChanged, boolean exportable,
                                 List<IssueView> issues, List<StatementRows> statements) {
    }

    // ---- 勘定科目内訳明細書（AC-14 #1578） ----

    public record ColumnView(int no, String name, String type, int maxLength, String allowedValues, boolean editable) {
    }

    public record DetailRowView(String status, Long id, Integer version, String sourceKey, List<String> values,
                                String amount, boolean always, String route) {
    }

    /**
     * @param manual 人が行を足せるか
     * @param fromLedger 帳簿から行を作るか
     */
    public record DetailSectionView(String code, String name, boolean manual, boolean fromLedger,
                                    List<ColumnView> columns, List<DetailRowView> rows) {
    }

    public record DetailFormView(String code, String name, String version, String fileName, boolean hasRows,
                                 String detailTotal, String accountTotal, List<IssueView> issues,
                                 List<IssueView> notices, List<DetailSectionView> sections) {
    }

    /**
     * @param statementId 比べた決算書の確定版。確定していない期は null（今の帳簿で作った途中の決算書と比べる）
     * @param exportable 全ての様式に直す所が無く、確定した期か
     */
    public record DetailView(Long periodId, Long statementId, Integer versionNo, boolean exportable,
                             List<IssueView> notices, List<DetailFormView> forms) {
    }

    // ---- 法人住民税・事業税の入力用一覧（AC-16 #1580） ----

    /** 事業所。address が null のときは組織マスタに住所が無い。months は期間内に保有した月数。 */
    public record LocalTaxOffice(String name, String address, int months) {
    }

    /**
     * 法人住民税・事業税の申告書へ写すための一覧。取れない項目は null で、理由は notes に入る。
     * incomeAmount（所得金額）と taxAmount（税額）は別表から人が写すため常に null。
     */
    public record LocalTaxView(Long legalEntityId, String companyName, String corporateNumber,
                               LocalDate periodStart, LocalDate periodEnd, int months,
                               BigDecimal capitalAmount, BigDecimal capitalEtcAmount,
                               long employeeCountAtPeriodEnd, List<LocalTaxOffice> offices,
                               BigDecimal incomeAmount, BigDecimal taxAmount, List<String> notes) {
    }

    @Data
    public static class DetailRowRequest {
        private Long id;
        private Integer version;
        @NotNull(message = "error.gl.etax.rowInvalid")
        @Size(max = 10, message = "error.gl.etax.rowInvalid")
        private String formCode;
        @NotNull(message = "error.gl.etax.rowInvalid")
        @Size(max = 10, message = "error.gl.etax.rowInvalid")
        private String sectionCode;
        @Size(max = 300, message = "error.gl.etax.rowInvalid")
        private String sourceKey;
        /** 項番 → 値 */
        private Map<Integer, String> values;
        private boolean always;
        @Size(max = 10, message = "error.gl.etax.rowInvalid")
        private String route;
    }
}
