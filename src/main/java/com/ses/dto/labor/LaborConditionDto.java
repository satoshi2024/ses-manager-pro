package com.ses.dto.labor;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 労働条件1版の応答（#1257）。マネージャーには期間・場所・業務・労働時間だけを返し、
 * 賃金・控除・退職手当などは null にして JSON 自体へ出さない（NON_NULL）。
 */
@Data
@JsonInclude(JsonInclude.Include.NON_NULL)
public class LaborConditionDto {
    private Long id;
    private Long candidateId;

    private Long engineerId;

    private Long legalEntityId;

    private Long previousId;

    private String revisionReason;

    private LocalDate contractConclusionDate;

    private LocalDate effectiveFrom;

    private LocalDate effectiveTo;

    private String status;

    private LocalDateTime confirmedAt;

    private Long confirmedBy;

    private String termType;

    private LocalDate contractStartDate;

    private LocalDate contractEndDate;

    private LocalDate continuousStartDate;

    private Integer probationFlag;

    private String probationDetail;

    private String renewalType;

    private String renewalCriteria;

    private String renewalLimitType;

    private BigDecimal renewalLimitValue;

    private LocalDate renewalLimitExplanationDate;

    private String conversionOpportunityDetail;

    private Integer conversionConditionChangeFlag;

    private String conversionConditionDetail;

    private String specialExceptionType;

    private String specialExceptionDetail;

    private LocalDate specialExceptionEndDate;

    private String workplaceInitial;

    private String workplaceScope;

    private String jobInitial;

    private String jobScope;

    private String workStartTime;

    private String workEndTime;

    private Integer breakMinutes;

    private String breakDetail;

    private String workStyle;

    private BigDecimal weeklyScheduledHours;

    private Integer shortTimeFlag;

    private Integer dispatchWorkerFlag;

    private Integer overtimeFlag;

    private String overtimeDetail;

    private String holidaysDetail;

    private String leaveDetail;

    private String wageType;

    private BigDecimal wageAmount;

    private BigDecimal overtimePremiumRate;

    private BigDecimal holidayPremiumRate;

    private BigDecimal lateNightPremiumRate;

    private String wageClosingDay;

    private String wagePaymentDay;

    private String wagePaymentMethod;

    private Integer deductionFlag;

    private String deductionDetail;

    private Integer salaryRaiseFlag;

    private String salaryRaiseDetail;

    private Integer bonusFlag;

    private String bonusDetail;

    private Integer retirementAllowanceFlag;

    private String retirementAllowanceDetail;

    private Integer retirementAge;

    private String retirementDetail;

    private String continuedEmploymentDetail;

    private Integer resignationNoticeDays;

    private String dismissalGroundsDetail;

    private String socialInsuranceDetail;

    private String employmentInsuranceDetail;

    private String consultationContactDetail;

    private String explanationRequestContactDetail;

    private String workRulesLocation;

    private LocalDate migrationPaperDeliveredDate;

    private String migrationDeliveryMethod;

    private String remarks;

    private Integer version;
    private List<LaborConditionAllowanceDto> allowances;
    /** 派遣の雇用条件との食い違い（項目コードだけ。値は出さない）。 */
    private List<String> dispatchDifferences;
    /** この版の通知書が交付済みか（#1258）。 */
    private Boolean noticeDelivered;
    /** 前の版との違い（項目名だけ）。 */
    private List<String> changedFields;
    /**
     * 確定の応答だけに入る。期間の短い版を確定して後続期間が空く場合に、
     * 元の条件に戻す復帰版の下書き（自動作成、または既にあった下書き）のID。
     */
    private Long revertDraftId;
    /** 上の復帰版の下書きの適用開始日（確定した版の終了日の翌日）。 */
    private LocalDate revertDraftEffectiveFrom;
    /** 復帰版の下書きをこの確定で自動作成したか（既にあった下書きなら false）。 */
    private Boolean revertDraftCreated;
}
