package com.ses.dto.gl;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** 会計帳簿土台（AC-02 #1566）のDTO群。バリデーション文言はメッセージキーを使用する。 */
public final class GlFoundationDtos {

    private GlFoundationDtos() {
    }

    @Data
    public static class SettingSaveRequest {
        /**
         * 画面が開いた設定のID。適用開始日を別の既存設定の日付へ変えた場合に、
         * 「その日付の設定が既にある」ことと本当の楽観ロック競合を区別するために使う。
         * 未送信（旧画面・API利用者）は従来どおり適用開始日で対象を決める。
         */
        private Long id;
        @NotNull(message = "error.gl.validation.legalEntityRequired")
        private Long legalEntityId;
        @NotNull(message = "error.gl.validation.effectiveFromRequired")
        private LocalDate effectiveFrom;
        @NotNull(message = "error.gl.validation.bookkeepingStartRequired")
        private LocalDate bookkeepingStartDate;
        private LocalDate autoPostingStartDate;
        @NotBlank(message = "error.gl.validation.taxAccountingMethodRequired")
        private String taxAccountingMethod;
        @NotBlank(message = "error.gl.validation.taxPayerTypeRequired")
        private String taxPayerType;
        private String taxCalculationMethod = "GENERAL";
        // 既定値をDTOに持たせると「未送信」と「明示送信」が区別できず、編集で既存値が
        // 既定値へ戻る（#1675）。null=未送信として、更新時は既存値を保持し新規時だけ既定値を入れる。
        private Integer smallAmountExceptionEnabled;
        private String depreciationPostingFrequency;
        private String outsourcingDisplaySection;
        @NotBlank(message = "error.gl.validation.taxRoundingModeRequired")
        private String taxRoundingMode;
        @Min(value = 1, message = "error.gl.validation.cycleMonthsRange")
        @Max(value = 2, message = "error.gl.validation.cycleMonthsRange")
        private Integer normalBusinessCycleMonths;
        @Min(value = 1, message = "error.gl.validation.cycleDaysRange")
        @Max(value = 60, message = "error.gl.validation.cycleDaysRange")
        private Integer normalBusinessCycleDays;
        @Size(max = 500, message = "error.gl.validation.reasonTooLong")
        private String reason;
        /** 画面が持った version。送られたときだけ照合し、違えば409（未送信は互換）。 */
        private Integer version;
    }

    @Data
    public static class PeriodSaveRequest {
        @NotNull(message = "error.gl.validation.legalEntityRequired")
        private Long legalEntityId;
        @NotNull(message = "error.gl.validation.periodNumberRequired")
        @Min(value = 1, message = "error.gl.validation.periodNumberRange")
        private Integer periodNumber;
        @NotBlank(message = "error.gl.validation.nameRequired")
        @Size(max = 100, message = "error.gl.validation.nameTooLong")
        private String name;
        @NotNull(message = "error.gl.validation.startDateRequired")
        private LocalDate startDate;
        @NotNull(message = "error.gl.validation.endDateRequired")
        private LocalDate endDate;
        @Size(max = 500, message = "error.gl.validation.reasonTooLong")
        private String reason;
        /** 画面が持った version。送られたときだけ照合し、違えば409（未送信は互換）。 */
        private Integer version;
    }

    @Data
    public static class AccountSaveRequest {
        @NotNull(message = "error.gl.validation.legalEntityRequired")
        private Long legalEntityId;
        @NotBlank(message = "error.gl.validation.codeRequired")
        @Size(max = 20, message = "error.gl.validation.codeTooLong")
        private String code;
        @NotBlank(message = "error.gl.validation.nameRequired")
        @Size(max = 100, message = "error.gl.validation.nameTooLong")
        private String name;
        @Size(max = 100, message = "error.gl.validation.nameTooLong")
        private String nameKana;
        @NotBlank(message = "error.gl.validation.categoryRequired")
        private String category;
        @NotBlank(message = "error.gl.validation.displaySectionRequired")
        private String displaySection;
        @NotBlank(message = "error.gl.validation.normalBalanceRequired")
        private String normalBalance;
        // 未送信（null/空）は更新時に既存値を保持し、新規時だけ NONE を入れる（#1675）
        private String subledgerType;
        @Size(max = 40, message = "error.gl.validation.codeTooLong")
        private String defaultTaxCode;
        @Size(max = 20, message = "error.gl.validation.codeTooLong")
        private String etaxAccountCode;
        @Size(max = 30, message = "error.gl.validation.codeTooLong")
        private String detailStatementType;
        private LocalDate validFrom;
        private LocalDate validTo;
        // 編集画面の表示順・有効欄から送る。未送信（null）は既存値を保持し、
        // 明示送信（表示順0・無効0含む）だけを反映する（#1675）。
        // 表示順は小さい順に並ぶため0以上（既定は初期科目と同じく科目コードの数値）。
        @Min(value = 0, message = "error.gl.validation.sortOrderRange")
        private Integer sortOrder;
        private Integer enabled;
        @Size(max = 500, message = "error.gl.validation.reasonTooLong")
        private String reason;
        /** 画面が持った version。送られたときだけ照合し、違えば409（未送信は互換）。 */
        private Integer version;
    }

    @Data
    public static class AccountView {
        private Long id;
        private Long legalEntityId;
        private String code;
        private String name;
        private String nameKana;
        private String category;
        private String displaySection;
        private String normalBalance;
        private String subledgerType;
        private String defaultTaxCode;
        private String etaxAccountCode;
        private String detailStatementType;
        private LocalDate validFrom;
        private LocalDate validTo;
        private Integer sortOrder;
        private Integer enabled;
        private boolean usedInPostedEntry;
        private boolean hasEtaxCode;
        private Integer version;
    }

    @Data
    public static class TaxCodeScheduleView {
        private Long id;
        private String code;
        private String name;
        private String taxCategory;
        private BigDecimal taxRate;
        private BigDecimal nationalRate;
        private BigDecimal localRate;
        private BigDecimal deductibleRatio;
        private Integer requiresInvoiceReg;
        private LocalDate effectiveFrom;
        private LocalDate effectiveTo;
        private boolean activeToday;
        private LocalDate nextChangeDate;
        private BigDecimal nextTaxRate;
        private BigDecimal nextDeductibleRatio;
        private List<TaxCodePeriodItem> schedule;
    }

    @Data
    public static class TaxCodePeriodItem {
        private Long id;
        private BigDecimal taxRate;
        private BigDecimal nationalRate;
        private BigDecimal localRate;
        private BigDecimal deductibleRatio;
        private LocalDate effectiveFrom;
        private LocalDate effectiveTo;
    }

    @Data
    public static class MasterHistoryView {
        private Long id;
        private Long legalEntityId;
        private String masterType;
        private Long masterId;
        private String operation;
        private String beforeJson;
        private String afterJson;
        private Long changedBy;
        private String changedByName;
        private LocalDateTime changedAt;
        private String reason;
    }

    @Data
    public static class TaxPreviewResponse {
        private String taxCode;
        private String taxCodeName;
        private LocalDate transactionDate;
        private BigDecimal baseAmount;
        private BigDecimal fullTaxAmount;
        private BigDecimal deductibleTaxAmount;
        private BigDecimal nonDeductibleTaxAmount;
        private BigDecimal grossAmount;
        private BigDecimal expenseAmount;
        private BigDecimal appliedRate;
        private BigDecimal deductibleRatio;
    }
}
