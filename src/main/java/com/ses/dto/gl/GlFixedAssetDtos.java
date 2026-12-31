package com.ses.dto.gl;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.ses.service.gl.GlDepreciationCalculator;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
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
import java.util.Map;

/** 固定資産・減価償却・前払費用・繰延資産（AC-11 #1575）のDTO群。 */
public final class GlFixedAssetDtos {

    private GlFixedAssetDtos() {
    }

    @Data
    public static class FixedAssetSaveRequest {
        @NotNull(message = "error.gl.validation.legalEntityRequired")
        private Long legalEntityId;
        @NotBlank(message = "error.gl.validation.codeRequired")
        @Size(max = 40, message = "error.gl.validation.codeTooLong")
        private String assetCode;
        @NotBlank(message = "error.gl.validation.nameRequired")
        @Size(max = 200, message = "error.gl.validation.nameTooLong")
        private String name;
        @NotBlank(message = "error.gl.validation.categoryRequired")
        private String assetKind;
        @NotBlank(message = "error.gl.validation.categoryRequired")
        private String assetCategory;
        @NotNull(message = "error.gl.validation.dateRequired")
        private LocalDate acquisitionDate;
        @NotNull(message = "error.gl.validation.dateRequired")
        private LocalDate inServiceDate;
        @NotNull(message = "error.gl.validation.amountRequired")
        @DecimalMin(value = "1", message = "error.gl.validation.amountPositive")
        @Digits(integer = 18, fraction = 100, message = "error.gl.validation.amountTooLarge")
        private BigDecimal acquisitionCost;
        @NotNull(message = "error.gl.validation.accountRequired")
        private Long accountId;
        private Long accumDeprAccountId;
        @NotNull(message = "error.gl.validation.accountRequired")
        private Long expenseAccountId;
        @NotBlank(message = "error.gl.validation.treatmentRequired")
        private String depreciationTreatment;
        @NotBlank(message = "error.gl.validation.methodRequired")
        private String depreciationMethod;
        private Integer usefulLifeYears;
        private Integer deferredAmortYears = 5;
        @Digits(integer = 18, fraction = 100, message = "error.gl.validation.amountTooLarge")
        private BigDecimal residualValue;
        private String postingMode = "INDIRECT";
        @Size(max = 200, message = "error.gl.validation.nameTooLong")
        private String location;
        private Long mAssetId;
        private Long acquisitionEntryId;
        @Size(max = 500, message = "error.gl.validation.reasonTooLong")
        private String note;
        private Integer version;

        // ---- 償却資産申告（eLTAX、AC-16 #1580）。項目名・検証は GlEltaxAssetDtos.AssetUpdateRequest と同じ。
        // 保存フォームは全量送信で null は消すが、elt* を1つも送らない旧クライアントの更新では
        // 既存値を消さない（eltFieldsPresent で「送っていない」と「nullで消す」を区別する）。
        // eltQuantity だけは null でも消さず、既存値（無ければ1）を残す。
        @Min(value = 1, message = "error.gl.eltax.assetTypeInvalid")
        @Max(value = 6, message = "error.gl.eltax.assetTypeInvalid")
        private Integer eltDepreciableType;
        @Size(max = 5, message = "error.gl.eltax.assetSubmissionInvalid")
        private String eltSubmissionGroupCode;
        @Size(max = 3, message = "error.gl.eltax.assetSubmissionInvalid")
        private String eltSubmissionOfficeCode;
        @Size(max = 100, message = "error.gl.eltax.assetSubmissionInvalid")
        private String eltSubmissionName;
        @Min(value = 0, message = "error.gl.eltax.assetReportFlagInvalid")
        @Max(value = 1, message = "error.gl.eltax.assetReportFlagInvalid")
        private Integer eltReportFlag;
        @Size(max = 200, message = "error.gl.eltax.assetReportFlagInvalid")
        private String eltReportReason;
        @Min(value = 1, message = "error.gl.eltax.assetQuantityInvalid")
        @Max(value = 999, message = "error.gl.eltax.assetQuantityInvalid")
        private Integer eltQuantity;
        @Size(max = 20, message = "error.gl.eltax.assetOwnerInvalid")
        private String eltOwnerCode;

        /** elt* のどれかが送られたか（JSONに無い項目は setter が呼ばれない）。 */
        @JsonIgnore
        private boolean eltFieldsPresent;

        public void setEltDepreciableType(Integer v) { this.eltDepreciableType = v; this.eltFieldsPresent = true; }
        public void setEltSubmissionGroupCode(String v) { this.eltSubmissionGroupCode = v; this.eltFieldsPresent = true; }
        public void setEltSubmissionOfficeCode(String v) { this.eltSubmissionOfficeCode = v; this.eltFieldsPresent = true; }
        public void setEltSubmissionName(String v) { this.eltSubmissionName = v; this.eltFieldsPresent = true; }
        public void setEltReportFlag(Integer v) { this.eltReportFlag = v; this.eltFieldsPresent = true; }
        public void setEltReportReason(String v) { this.eltReportReason = v; this.eltFieldsPresent = true; }
        public void setEltQuantity(Integer v) { this.eltQuantity = v; this.eltFieldsPresent = true; }
        public void setEltOwnerCode(String v) { this.eltOwnerCode = v; this.eltFieldsPresent = true; }
    }

    @Data
    public static class FixedAssetView {
        private Long id;
        private Long legalEntityId;
        private String assetCode;
        private String name;
        private String assetKind;
        private String assetCategory;
        private LocalDate acquisitionDate;
        private LocalDate inServiceDate;
        private BigDecimal acquisitionCost;
        private BigDecimal accumulatedDepreciation;
        private BigDecimal currentBookValue;
        private Long accountId;
        private String accountCode;
        private String accountName;
        private Long accumDeprAccountId;
        private String accumDeprAccountName;
        private Long expenseAccountId;
        private String expenseAccountName;
        private String depreciationTreatment;
        private String depreciationMethod;
        private Integer usefulLifeYears;
        private Integer deferredAmortYears;
        private BigDecimal residualValue;
        private String postingMode;
        private String location;
        private Long mAssetId;
        private String mAssetTag;
        private Long acquisitionEntryId;
        private String status;
        private LocalDate disposalDate;
        private String disposalType;
        private BigDecimal salePriceExclTax;
        private String saleTaxCode;
        private BigDecimal saleTaxAmount;
        private Long disposalDraftId;
        private Long disposalEntryId;
        private String disposalNote;
        private String note;
        // 償却資産申告（eLTAX、#1580）。保存APIと同じ項目名で返す。
        private Integer eltDepreciableType;
        private String eltSubmissionGroupCode;
        private String eltSubmissionOfficeCode;
        private String eltSubmissionName;
        private Integer eltReportFlag;
        private String eltReportReason;
        private Integer eltQuantity;
        private String eltOwnerCode;
        private boolean hasPostedDepreciation;
        private Integer version;
    }

    @Data
    public static class LinkableMAssetView {
        private Long id;
        private String assetTag;
        private String assetName;
        private String category;
        private String status;
        private LocalDate purchaseDate;
        private BigDecimal purchasePrice;
        private String location;
    }

    @Data
    public static class DepreciationRunRequest {
        @NotNull(message = "error.gl.validation.legalEntityRequired")
        private Long legalEntityId;
        @NotNull(message = "error.gl.validation.periodRequired")
        private Long periodId;
        private String runScope = "YEAR_END";
        /** MONTHLY 実行時のみ YYYY-MM */
        private String targetMonth;
        /** 繰延資産ID → 任意償却額 */
        private Map<Long, BigDecimal> customDeferredAmounts;
    }

    @Data
    public static class DepreciationPreviewItem {
        private Long fixedAssetId;
        private String assetCode;
        private String assetName;
        private String assetKind;
        private String treatment;
        private String method;
        private BigDecimal openingBookValue;
        private BigDecimal depreciationLimit;
        private BigDecimal suggestedAmount;
        private BigDecimal depreciationAmount;
        private BigDecimal closingBookValue;
        private BigDecimal appliedRate;
        private boolean revisedRateApplied;
        private int periodMonths;
        private int usedMonths;
        private boolean alreadyExists;
        private String skipReason;
    }

    @Data
    public static class DepreciationRunResult {
        private Long periodId;
        private String runScope;
        private String targetMonthKey;
        private int createdCount;
        private int skippedCount;
        private BigDecimal totalDepreciationAmount;
        private List<Long> createdDraftIds;
        private List<DepreciationHistoryView> items;
    }

    @Data
    public static class DepreciationHistoryView {
        private Long id;
        private Long fixedAssetId;
        private String assetCode;
        private String assetName;
        private Long periodId;
        private String periodName;
        private String runScope;
        private String targetMonthKey;
        private BigDecimal openingBookValue;
        private BigDecimal depreciationLimit;
        private BigDecimal depreciationAmount;
        private BigDecimal closingBookValue;
        private BigDecimal revisedAcquisitionCost;
        private Integer revisedRateApplied;
        private Integer periodMonths;
        private Integer usedMonths;
        private BigDecimal appliedRate;
        private Long draftId;
        private Long entryId;
        /** 表示用仕訳番号（entryId は遷移用内部IDで画面に出さない） */
        private Integer entryNumber;
        private String status;
        private LocalDateTime createdAt;
    }

    @Data
    public static class DisposalRequest {
        @NotBlank(message = "error.gl.validation.typeRequired")
        private String disposalType;
        @NotNull(message = "error.gl.validation.dateRequired")
        private LocalDate disposalDate;
        /** SALE 時の税抜売却価格 */
        @Digits(integer = 18, fraction = 100, message = "error.gl.validation.amountTooLarge")
        private BigDecimal salePriceExclTax;
        /** SALE 時の税区分（既定 SALE_10） */
        private String saleTaxCode = "SALE_10";
        /** SALE 時の受取口座科目ID（既定 1120 普通預金 または 1130 売掛金等） */
        private Long receivableAccountId;
        @Size(max = 500, message = "error.gl.validation.reasonTooLong")
        private String note;
    }

    @Data
    public static class DisposalResult {
        private Long fixedAssetId;
        private String disposalType;
        private LocalDate disposalDate;
        private BigDecimal midPeriodDepreciation;
        private BigDecimal bookValueAtDisposal;
        private BigDecimal salePriceExclTax;
        private BigDecimal saleTaxAmount;
        private BigDecimal gainOrLoss;
        private Long depreciationDraftId;
        private Long disposalDraftId;
    }

    @Data
    public static class BsReconciliationRow {
        private Long accountId;
        private String accountCode;
        private String accountName;
        private BigDecimal ledgerBookValue;
        private BigDecimal glBalance;
        private BigDecimal difference;
        private boolean matched;
    }

    @Data
    public static class BsReconciliationView {
        private Long legalEntityId;
        private Long periodId;
        private LocalDate asOfDate;
        private BigDecimal totalLedgerBookValue;
        private BigDecimal totalGlBalance;
        private boolean allMatched;
        private List<BsReconciliationRow> rows;
    }

    @Data
    public static class Beppyo16Row {
        private String groupKey;
        private String groupLabel;
        private int assetCount;
        private BigDecimal acquisitionCostTotal;
        private BigDecimal openingBookValueTotal;
        private BigDecimal depreciationLimitTotal;
        private BigDecimal depreciationAmountTotal;
        private BigDecimal closingBookValueTotal;
    }

    @Data
    public static class Beppyo16SummaryView {
        private Long legalEntityId;
        private Long periodId;
        private String periodName;
        private LocalDate startDate;
        private LocalDate endDate;
        private int periodMonths;
        private BigDecimal smePeriodCap;
        private BigDecimal smeUsedInPeriod;
        private BigDecimal smeRemainingCap;
        private List<Beppyo16Row> groups;
    }

    @Data
    public static class DeferralSaveRequest {
        @NotNull(message = "error.gl.validation.legalEntityRequired")
        private Long legalEntityId;
        @NotBlank(message = "error.gl.validation.nameRequired")
        @Size(max = 200, message = "error.gl.validation.nameTooLong")
        private String name;
        private Long sourceEntryId;
        @NotNull(message = "error.gl.validation.accountRequired")
        private Long prepaidAccountId;
        @NotNull(message = "error.gl.validation.accountRequired")
        private Long expenseAccountId;
        @NotNull(message = "error.gl.validation.amountRequired")
        @DecimalMin(value = "1", message = "error.gl.validation.amountPositive")
        @Digits(integer = 18, fraction = 100, message = "error.gl.validation.amountTooLarge")
        private BigDecimal totalAmount;
        @NotBlank(message = "error.gl.validation.monthRequired")
        private String startMonth;
        @NotBlank(message = "error.gl.validation.monthRequired")
        private String endMonth;
        private LocalDate paymentDate;
        private Integer shortTermExpenseFlag = 0;
        @Size(max = 100, message = "error.gl.validation.codeTooLong")
        private String contractGroupKey;
        @Size(max = 500, message = "error.gl.validation.reasonTooLong")
        private String note;
        private Integer version;
    }

    @Data
    public static class DeferralLineView {
        private Long id;
        private String workMonth;
        private BigDecimal amount;
        private BigDecimal remainingAfter;
        private Long draftId;
        private Long entryId;
        /** 表示用仕訳番号（entryId は遷移用内部IDで画面に出さない） */
        private Integer entryNumber;
        private String status;
    }

    @Data
    public static class DeferralView {
        private Long id;
        private Long legalEntityId;
        private String name;
        private Long sourceEntryId;
        private Long prepaidAccountId;
        private String prepaidAccountName;
        private Long expenseAccountId;
        private String expenseAccountName;
        private BigDecimal totalAmount;
        private BigDecimal remainingBalance;
        private String startMonth;
        private String endMonth;
        private LocalDate paymentDate;
        private Integer shortTermExpenseFlag;
        private String contractGroupKey;
        private String consistencyWarningNote;
        private String status;
        private String note;
        private Integer version;
        private List<DeferralLineView> lines;
    }

    @Data
    public static class DeferralDraftRunResult {
        private String workMonth;
        private int createdCount;
        private int skippedCount;
        private List<Long> createdDraftIds;
    }

    @Data
    public static class TreatmentEvalView {
        private GlDepreciationCalculator.TreatmentEvaluation evaluation;
        private Integer priorShortTermDefault;
    }
}
