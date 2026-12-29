package com.ses.dto.gl;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** freee との月次比較（AC-10 #1574 比較部分）の DTO 群。 */
public final class GlComparisonDtos {

    private GlComparisonDtos() {
    }

    /** 差の理由コード（issue #1574 の6択）。 */
    public static final List<String> REASON_CODES = List.of(
            "DATE_BASIS", "TAX_CALC", "LOCAL_MISSING", "FREEE_MISSING", "LOCAL_BUG", "FREEE_INPUT_ERROR");

    @Data
    public static class MappingSaveRequest {
        private Long legalEntityId;
        private Long freeeAccountItemId;
        @NotBlank(message = "error.gl.validation.freeeAccountNameRequired")
        @Size(max = 200, message = "error.gl.validation.nameTooLong")
        private String freeeAccountName;
        @NotNull(message = "error.gl.validation.accountRequired")
        private Long glAccountId;
    }

    @Data
    public static class MappingView {
        private Long id;
        private Long legalEntityId;
        private Long freeeAccountItemId;
        private String freeeAccountName;
        private Long glAccountId;
        private String glAccountCode;
        private String glAccountName;
    }

    @Data
    public static class ImportRequest {
        private Long legalEntityId;
        @NotBlank(message = "error.gl.validation.targetMonthRequired")
        private String targetMonth;
    }

    @Data
    public static class ReasonSaveRequest {
        private Long legalEntityId;
        @NotBlank(message = "error.gl.validation.targetMonthRequired")
        private String targetMonth;
        @NotBlank(message = "error.gl.validation.diffTargetRequired")
        private String targetType;
        @NotBlank(message = "error.gl.validation.diffTargetRequired")
        private String targetKey;
        @NotBlank(message = "error.gl.validation.diffReasonRequired")
        private String reasonCode;
        @Size(max = 1000, message = "error.gl.validation.memoTooLong")
        private String memo;
    }

    /** 科目ごとの4数字（期首・借方・貸方・期末）。残高は正常残高側を正とする。 */
    @Data
    public static class Amounts {
        private BigDecimal opening = BigDecimal.ZERO;
        private BigDecimal debit = BigDecimal.ZERO;
        private BigDecimal credit = BigDecimal.ZERO;
        private BigDecimal closing = BigDecimal.ZERO;
    }

    @Data
    public static class ComparisonRow {
        private Long glAccountId;
        private String glAccountCode;
        private String glAccountName;
        private String category;
        private String normalBalance;
        private List<String> freeeAccountNames;
        private Amounts local;
        private Amounts freee;
        private Amounts diff;
        private boolean hasDiff;
        private String reasonCode;
        private String memo;
        /** 理由が付いていて、付けた時点から差の数値が変わっていないか。 */
        private boolean reasonEffective;
        /** 差行から自社仕訳一覧へ移るためのリンク先（画面が使う）。 */
        private String localJournalPath;
        /** 差行から freee 仕訳一覧（取込済み明細）へ移るためのリンク先。 */
        private String freeeJournalPath;
    }

    @Data
    public static class UnmappedAccount {
        private Long freeeAccountItemId;
        private String freeeAccountName;
        private String reportType;
        private Amounts freee;
    }

    @Data
    public static class JournalLineView {
        private Long id;
        private LocalDate transactionDate;
        private String side;
        private Long glAccountId;
        private String glAccountCode;
        private String accountName;
        private String freeeAccountName;
        private BigDecimal amount;
        private String summary;
        private Integer entryNumber;
        private String reasonCode;
        private String memo;
        private boolean reasonEffective;
    }

    @Data
    public static class JournalComparison {
        private boolean imported;
        private LocalDateTime fetchedAt;
        private int matchedCount;
        private List<JournalLineView> freeeOnly;
        private List<JournalLineView> localOnly;
        /** 対応表に無い freee 科目の明細（対応付けできないため片方のみとして数える）。 */
        private int unmappedLineCount;
    }

    @Data
    public static class ComparisonView {
        private Long legalEntityId;
        private String targetMonth;
        /** NOT_IMPORTED / INCOMPLETE / NO_DIFF / DIFF / AGREED / RECHECK */
        private String status;
        private boolean snapshotImported;
        private String snapshotSource;
        private LocalDateTime snapshotFetchedAt;
        private Boolean upToDate;
        private String upToDateReasons;
        private List<ComparisonRow> rows;
        private List<UnmappedAccount> unmappedAccounts;
        private int unexplainedDiffCount;
        private boolean canAgree;
        private LocalDateTime agreedAt;
        private JournalComparison journal;
    }
}
