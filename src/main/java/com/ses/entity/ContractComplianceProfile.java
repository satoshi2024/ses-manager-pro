package com.ses.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 契約ごとの派遣・準委任コンプライアンス項目（mutable current row）。
 * 帳票再生成用の不変値は t_contract_compliance_snapshot へversion付きで保存する。
 * 明示NULL（値→NULL）はclear可能なnullable列のみ、full DTO＋FieldStrategy.ALWAYSで行う
 * （design §5.5 explicit NULL / field-mapping §4.3。省略PATCHはT063のAPIでrejectする）。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_contract_compliance_profile")
public class ContractComplianceProfile extends BaseEntity {

    private String tenantId;
    private Long contractId;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String contractTypeDetail;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long workplaceId;
    /** 組織単位（m_workplace_unit）。未選択なら旧 organization_unit 列の値を使う。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long workplaceUnitId;
    /** 派遣元事業所（m_dispatch_office）。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long dispatchOfficeId;
    /** 事業報告の業務の分類（日本標準職業分類の中分類の番号。#1028）。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String businessClassificationCode;

    /** WORK_DESCRIPTION_TYPED */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String workDescription;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer statutoryJobFlag;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String statutoryJobReference;

    /** RESPONSIBILITY_TYPED */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String responsibilityLevel;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String responsibilityDetail;

    /** 指揮命令者（RESPONSIBILITY_TYPED） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long commandPersonContactId;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String commandPersonDepartment;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String commandPersonTitle;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String commandPersonName;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String commandPersonPhone;

    /** 派遣先責任者（RESPONSIBILITY_TYPED） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long clientResponsibleContactId;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String clientResponsibleDepartment;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String clientResponsibleTitle;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String clientResponsibleName;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String clientResponsiblePhone;

    /** 派遣元責任者（RESPONSIBILITY_TYPED） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long dispatchResponsibleUserId;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String dispatchResponsibleDepartment;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String dispatchResponsibleTitle;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String dispatchResponsibleName;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String dispatchResponsiblePhone;

    /** WORK_TIME_TYPED（分整数。0=00:00） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer workStartMinute;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer workEndMinute;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer workSpanNextDayFlag;
    /** 休憩開始/終了（分整数）。複数休憩は t_compliance_break_detail の反復行 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer breakStartMinute;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer breakEndMinute;

    /** WORK_CALENDAR_HISTORY（current部分。除外日は t_compliance_work_calendar） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String workDayCode;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String holidayCalendarCode;

    /** OVERTIME_AGREEMENT_SNAPSHOT */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long agreementReferenceId;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer overtimeDailyLimit;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer overtimeMonthlyLimit;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer overtimeYearlyLimit;
    /** 就業日以外の日の就業の定め（#1023。NULL=未登録、推測で埋めない）。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String holidayWorkDetail;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate overtimePeriodFrom;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate overtimePeriodTo;

    /** LIMITATION_DUAL_TYPED（NULL=未算定。「抵触日なし」ではない） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate workplaceLimitationDate;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate organizationLimitationDate;

    /** SAFETY_TYPED */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String safetyResponsibilityDetail;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String safetyRuleReference;

    /** BENEFITS_TYPED */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String benefitsDetail;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer benefitsProvidedFlag;

    /** HEADCOUNT_TYPED */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer dispatchHeadcount;

    /** AGREEMENT_FLAG_TYPED（#1026: treatmentSchemeは選択式。旧い自由入力は残して選び直しを求める） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer agreementTargetFlag;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String treatmentScheme;
    /** 選択した労使協定（m_labor_agreement.id。協定方式のときだけ入る、#1026） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long laborAgreementId;

    /** COMPLAINT_HISTORY（current窓口。実際の申出は t_compliance_complaint_history） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String sourceComplaintContactDepartment;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String sourceComplaintContactTitle;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String sourceComplaintContactName;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String sourceComplaintContactPhone;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String clientComplaintContactDepartment;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String clientComplaintContactTitle;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String clientComplaintContactName;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String clientComplaintContactPhone;

    /** EMPLOYMENT_STABILITY_HISTORY（current希望） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String employmentStabilityPreference;

    /**
     * 法定帳票の長文項目（#1024）。派遣元事業所の既定文から入れて契約ごとに直せる。
     * 既定文は空で出し、法的な文案をシステムが勝手に決めない。
     */
    /** 苦情の処理の方法と派遣元・派遣先の連携（個別契約書・就業条件明示書）。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String complaintHandlingDetail;
    /** 派遣契約を途中で解除するときの雇用の安定の措置。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String contractTerminationStabilityDetail;
    /** 派遣が終わった後に派遣先が雇うときの紛争を防ぐ措置。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String disputePreventionDetail;
    /** 協定対象派遣労働者に限るか（1=限る、0=限らない、NULL=未入力）。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer agreementTargetOnlyFlag;
    /** 無期雇用・60歳以上の者に限るか（1=限る、0=限らない、NULL=未入力）。 */
    @TableField(value = "indefinite_or_over_60_only_flag",
            updateStrategy = FieldStrategy.ALWAYS)
    private Integer indefiniteOrOver60OnlyFlag;

    /** LIMITATION_EXEMPTION_TYPED */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String limitationExemptionType;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String limitationExemptionDetail;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String limitationExemptionBasis;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate limitationExemptionFrom;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate limitationExemptionTo;

    /** DISPATCH_FEE_TYPED（売上/粗利列とは分離） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private BigDecimal dispatchFeeAmount;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String dispatchFeeBasis;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String dispatchFeeCurrency;

    /** INSURANCE_TYPED（SRC-E⑱単一理由＋3保険別status/reason/expected_date） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String socialInsuranceProcedureIncompleteReason;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String healthInsuranceStatus;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String healthInsuranceMissingReason;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate healthInsuranceExpectedDate;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String pensionInsuranceStatus;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String pensionInsuranceMissingReason;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate pensionInsuranceExpectedDate;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String employmentInsuranceStatus;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String employmentInsuranceMissingReason;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate employmentInsuranceExpectedDate;

    /** 準委任/請負 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String instructionRoute;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer subcontractAllowed;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String acceptanceMethod;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate dispatchPeriodStart;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate dispatchPeriodEnd;

    /** RETENTION_METADATA */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate retentionDueDate;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer legalHoldFlag;

    /** current snapshot pointer（FK/CAS） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long currentSnapshotId;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer currentSnapshotVersion;

    @Version
    private Integer version;
}
