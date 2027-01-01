package com.ses.dto.gl;

import com.ses.service.gl.GlConsumptionTaxCalculator;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/** 決算整理・決算書・消費税集計・次期繰越（AC-12 #1576）のDTO群。 */
public final class GlYearEndDtos {

    private GlYearEndDtos() {
    }

    @Data
    public static class ChecklistItem {
        private String code;
        private String label;
        private boolean ok;
        private String level; // OK / BLOCKER / WARNING
        private String detail;
        private BigDecimal amount;
        private Long count;
        private String linkUrl;
        private boolean overridable;
    }

    @Data
    public static class ChecklistView {
        private Long legalEntityId;
        private Long periodId;
        private String periodName;
        private LocalDate startDate;
        private LocalDate endDate;
        private String periodStatus;
        private LocalDate taxFilingDeadline;
        private boolean allOk;
        private List<ChecklistItem> items;
    }

    @Data
    public static class UnbilledRevenueCandidate {
        private Long invoiceId;
        private String invoiceNo;
        private String customerName;
        private LocalDate revenueDate;
        private BigDecimal subtotal;
        private BigDecimal taxAmount;
        private BigDecimal total;
        private String status;
    }

    @Data
    public static class AccrualDraftRequest {
        @NotNull(message = "error.gl.validation.legalEntityRequired")
        private Long legalEntityId;
        @NotNull(message = "error.gl.validation.periodRequired")
        private Long periodId;
        /** ACCRUED_EXPENSE / UNBILLED_REVENUE */
        @NotBlank(message = "error.gl.validation.typeRequired")
        private String kind;
        @NotNull(message = "error.gl.validation.accountRequired")
        private Long debitAccountId;
        @NotNull(message = "error.gl.validation.accountRequired")
        private Long creditAccountId;
        @NotNull(message = "error.gl.validation.amountRequired")
        @Digits(integer = 18, fraction = 100, message = "error.gl.validation.amountTooLarge")
        private BigDecimal amount;
        private String partnerName;
        @NotBlank(message = "error.gl.validation.summaryRequired")
        @Size(max = 500, message = "error.gl.validation.summaryTooLong")
        private String summary;
    }

    @Data
    public static class TaxSettlementDraftRequest {
        @NotNull(message = "error.gl.validation.legalEntityRequired")
        private Long legalEntityId;
        @NotNull(message = "error.gl.validation.periodRequired")
        private Long periodId;
        /** 申告ソフト計算値で上書きする場合に指定（未指定時は見積または仮受-仮払差額） */
        @Digits(integer = 18, fraction = 100, message = "error.gl.validation.amountTooLarge")
        private BigDecimal overridePayableAmount;
    }

    @Data
    public static class IncomeTaxDraftRequest {
        @NotNull(message = "error.gl.validation.legalEntityRequired")
        private Long legalEntityId;
        @NotNull(message = "error.gl.validation.periodRequired")
        private Long periodId;
        @NotNull(message = "error.gl.validation.amountRequired")
        @Digits(integer = 18, fraction = 100, message = "error.gl.validation.amountTooLarge")
        private BigDecimal taxAmount;
        @Size(max = 500, message = "error.gl.validation.summaryTooLong")
        private String summary;
    }

    /** 剰余金の配当の下書き。相手科目は未払金・普通預金など（純資産・損益の科目は不可）。 */
    @Data
    public static class DividendDraftRequest {
        @NotNull(message = "error.gl.validation.legalEntityRequired")
        private Long legalEntityId;
        @NotNull(message = "error.gl.validation.periodRequired")
        private Long periodId;
        @NotNull(message = "error.gl.validation.dateRequired")
        private LocalDate transactionDate;
        @NotNull(message = "error.gl.validation.amountRequired")
        @Digits(integer = 18, fraction = 100, message = "error.gl.validation.amountTooLarge")
        private BigDecimal amount;
        @NotNull(message = "error.gl.validation.accountRequired")
        private Long creditAccountId;
        @Size(max = 500, message = "error.gl.validation.summaryTooLong")
        private String summary;
    }

    @Data
    public static class StatementLine {
        private String accountCode;
        private String accountName;
        private String displaySection;
        private BigDecimal openingBalance;
        private BigDecimal closingBalance;
        private BigDecimal amount;
        private boolean contra;
    }

    @Data
    public static class BalanceSheetView {
        private List<StatementLine> currentAssets;
        private BigDecimal totalCurrentAssets;
        private List<StatementLine> fixedAssets;
        private BigDecimal totalFixedAssets;
        private List<StatementLine> deferredAssets;
        private BigDecimal totalDeferredAssets;
        private BigDecimal totalAssets;

        private List<StatementLine> currentLiabilities;
        private BigDecimal totalCurrentLiabilities;
        private List<StatementLine> fixedLiabilities;
        private BigDecimal totalFixedLiabilities;
        private BigDecimal totalLiabilities;

        private List<StatementLine> equityRows;
        private BigDecimal totalEquity;
        private BigDecimal totalLiabilitiesAndEquity;
    }

    @Data
    public static class IncomeStatementView {
        private String outsourcingDisplaySection;
        private List<StatementLine> revenueRows;
        private BigDecimal totalRevenue;
        private List<StatementLine> costOfSalesRows;
        private BigDecimal totalCostOfSales;
        private BigDecimal grossProfit;
        private List<StatementLine> sgaRows;
        private BigDecimal totalSga;
        private BigDecimal operatingIncome;
        private List<StatementLine> nonOperatingIncomeRows;
        private BigDecimal totalNonOperatingIncome;
        private List<StatementLine> nonOperatingExpenseRows;
        private BigDecimal totalNonOperatingExpense;
        private BigDecimal ordinaryIncome;
        private List<StatementLine> extraordinaryIncomeRows;
        private BigDecimal totalExtraordinaryIncome;
        private List<StatementLine> extraordinaryExpenseRows;
        private BigDecimal totalExtraordinaryExpense;
        private BigDecimal incomeBeforeTax;
        private List<StatementLine> incomeTaxRows;
        private BigDecimal totalIncomeTax;
        private BigDecimal netIncome;
    }

    @Data
    public static class EquityColumn {
        private String accountCode;
        private String accountName;
    }

    @Data
    public static class EquityChangeRow {
        private static final Map<String, String> CODES = Map.of(
                "当期首残高", "OPENING", "新株の発行（資本増加）", "ISSUED", "剰余金の配当", "DIVIDEND",
                "当期純利益", "NET_INCOME", "その他増減", "OTHER", "当期変動額合計", "TOTAL_CHANGE", "当期末残高", "ENDING");

        /** 法定の書類（PDF・e-Tax）と保存した版で使う日本語の行の名前。 */
        private String label;
        private Map<String, BigDecimal> values;
        private BigDecimal total;

        /** 画面で訳すための行の種類。以前に保存した版にも付くよう、行の名前から決める（#1612）。 */
        @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY)
        public String getCode() {
            return label == null ? null : CODES.get(label);
        }
    }

    @Data
    public static class EquityChangesView {
        private List<EquityColumn> columns;
        private List<EquityChangeRow> rows;
        private BigDecimal netIncome;
        private Map<String, BigDecimal> endingBalances;
        private BigDecimal endingTotal;
    }

    @Data
    public static class StatementNotesView {
        private String depreciationPolicy;
        private String deferredAssetPolicy;
        private String consumptionTaxPolicy;
        private String equityChangesNote;
        private String otherNotes;
        /**
         * 編集を始めた時の版（#1780）。一度も保存していなければ null。
         * 保存する注記と、確定・スナップショットの内容には含めない。
         */
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        private Integer version;
    }

    @Data
    public static class ValidationEquation {
        private String code;
        private String label;
        private boolean valid;
        private BigDecimal leftValue;
        private BigDecimal rightValue;
        private BigDecimal difference;
        /** 保存した版に残す日本語の説明。画面は detailCode・detailAccounts・差額から利用者の言語で組み立てる（#1612）。 */
        private String detail;
        private String detailCode;
        private List<String> detailAccounts;
    }

    @Data
    public static class StatementValidationView {
        private boolean allValid;
        private List<ValidationEquation> equations;
    }

    @Data
    public static class ConsumptionTaxRow {
        private String taxCategory;
        private String taxCode;
        private String taxCodeName;
        private BigDecimal taxRate;
        private BigDecimal deductibleRatio;
        private boolean bookOnlyException;
        private BigDecimal baseAmount;
        private BigDecimal taxAmount;
        private long lineCount;
    }

    @Data
    public static class ConsumptionTaxSummaryView {
        private Long legalEntityId;
        private Long periodId;
        private String periodName;
        private LocalDate startDate;
        private LocalDate endDate;
        private String taxAccountingMethod;
        private List<ConsumptionTaxRow> rows;
        private GlConsumptionTaxCalculator.TaxEstimate estimate;
        private BigDecimal outputLedgerBalance;
        private BigDecimal inputLedgerBalance;
        private boolean matchesLedgerTotals;
    }

    @Data
    public static class StatementsBundleView {
        private Long statementId;
        private Integer versionNo;
        private String statementStatus;
        private Long legalEntityId;
        private Long periodId;
        private String periodName;
        private LocalDate startDate;
        private LocalDate endDate;
        private String outsourcingDisplaySection;
        private String taxAccountingMethod;
        private LocalDateTime generatedAt;
        private String generatedByName;
        private BalanceSheetView balanceSheet;
        private IncomeStatementView incomeStatement;
        private EquityChangesView equityChanges;
        private StatementNotesView notes;
        private StatementValidationView validation;
    }

    @Data
    public static class StatementVersionView {
        private Long id;
        private Integer versionNo;
        private String statementStatus;
        private BigDecimal totalAssets;
        private BigDecimal totalLiabilities;
        private BigDecimal totalEquity;
        private BigDecimal netIncome;
        private LocalDateTime generatedAt;
        private String generatedByName;
    }

    @Data
    public static class CarryForwardView {
        private Long id;
        private Long fromPeriodId;
        private Long toPeriodId;
        private boolean provisional;
        private Long closingEntryId;
        private Long statementId;
        private LocalDateTime executedAt;
        private Map<String, BigDecimal> balances;
    }

    @Data
    public static class FinalizePeriodRequest {
        @NotNull(message = "error.gl.validation.legalEntityRequired")
        private Long legalEntityId;
        @NotNull(message = "error.gl.validation.periodRequired")
        private Long periodId;
        @Size(max = 500, message = "error.gl.validation.reasonTooLong")
        private String reason;
        @Size(max = 500, message = "error.gl.validation.reasonTooLong")
        private String bankOverrideReason;
        @Size(max = 500, message = "error.gl.validation.reasonTooLong")
        private String abnormalBalanceOverrideReason;
        @Size(max = 500, message = "error.gl.validation.reasonTooLong")
        private String businessArOverrideReason;
    }
}
