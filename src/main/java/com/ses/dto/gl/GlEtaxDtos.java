package com.ses.dto.gl;

import com.ses.entity.gl.GlEtaxCode;
import com.ses.entity.gl.GlEtaxExport;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.time.LocalDate;
import java.util.List;

/** 電子申告用のファイル（AC-13 #1577）の受け渡し。 */
public final class GlEtaxDtos {

    private GlEtaxDtos() {
    }

    /** 直す所。画面にはそのまま message を出す。 */
    public record IssueView(String code, String message) {
    }

    public record MappingRow(Long accountId, String accountCode, String accountName, String displaySection,
                             String etaxAccountCode, String etaxLabel, String detailStatementType, boolean codeValid) {
    }

    @Data
    public static class MappingSaveRequest {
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
}
