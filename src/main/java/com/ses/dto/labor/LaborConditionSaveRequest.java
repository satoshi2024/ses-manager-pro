package com.ses.dto.labor;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** 労働条件の下書き登録・変更（#1257）。確定済み版はこの入口では変えられない。 */
@Data
public class LaborConditionSaveRequest {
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
    /** 法人ひな型から会社の決まった値を入れる場合のひな型ID。 */
    private Long templateId;
}
