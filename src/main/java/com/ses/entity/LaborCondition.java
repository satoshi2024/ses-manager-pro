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
import java.time.LocalDateTime;

/**
 * 労働条件台帳の1版（#1257 MR-04）。雇入れ・更新・変更・無期転換・導入前移行の
 * たびに1行を残し、確定した版は変更・削除しない（serviceで拒否）。
 * 対象は候補者（最終面談以後）か要員（BP以外）の少なくとも一方で、
 * 候補者を要員へ結び付けると同じ行へ engineer_id が入る。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_labor_condition")
public class LaborCondition extends BaseEntity {

    public static final String STATUS_DRAFT = "DRAFT";
    public static final String STATUS_CONFIRMED = "CONFIRMED";
    public static final String REASON_HIRE = "HIRE";
    public static final String REASON_RENEWAL = "RENEWAL";
    public static final String REASON_CHANGE = "CHANGE";
    public static final String REASON_CONVERSION = "INDEFINITE_CONVERSION";
    public static final String REASON_MIGRATION = "MIGRATION";
    public static final String TERM_INDEFINITE = "INDEFINITE";
    public static final String TERM_FIXED = "FIXED_TERM";

    /** テナント境界 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String tenantId;

    /** 候補者ID */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long candidateId;

    /** 要員ID */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long engineerId;

    /** 法人ID */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long legalEntityId;

    /** 前の版ID */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long previousId;

    /** 理由 HIRE/RENEWAL/CHANGE/INDEFINITE_CONVERSION/MIGRATION */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String revisionReason;

    /** 労働契約を結ぶ日 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate contractConclusionDate;

    /** 適用開始日 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate effectiveFrom;

    /** 適用終了日 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate effectiveTo;

    /** DRAFT/CONFIRMED */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String status;

    /** 確定日時 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDateTime confirmedAt;

    /** 確定者 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long confirmedBy;

    /** INDEFINITE/FIXED_TERM */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String termType;

    /** 契約開始日 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate contractStartDate;

    /** 契約終了日 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate contractEndDate;

    /** 通算開始日 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate continuousStartDate;

    /** 試用期間有無 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer probationFlag;

    /** 試用期間内容 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String probationDetail;

    /** AUTOMATIC/POSSIBLE/NONE/OTHER */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String renewalType;

    /** 更新判断基準 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String renewalCriteria;

    /** NONE/COUNT/TOTAL_YEARS */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String renewalLimitType;

    /** 更新上限値 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private BigDecimal renewalLimitValue;

    /** 上限理由説明日 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate renewalLimitExplanationDate;

    /** 無期転換申込み機会 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String conversionOpportunityDetail;

    /** 転換後条件変更有無 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer conversionConditionChangeFlag;

    /** 転換後条件 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String conversionConditionDetail;

    /** NONE/HIGHLY_SKILLED/POST_RETIREMENT */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String specialExceptionType;

    /** 特例期間・認定 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String specialExceptionDetail;

    /** 特例終了日 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate specialExceptionEndDate;

    /** 就業場所（雇入れ直後） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String workplaceInitial;

    /** 就業場所変更範囲 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String workplaceScope;

    /** 業務（雇入れ直後） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String jobInitial;

    /** 業務変更範囲 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String jobScope;

    /** 始業時刻 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String workStartTime;

    /** 終業時刻 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String workEndTime;

    /** 休憩分 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer breakMinutes;

    /** 休憩内容 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String breakDetail;

    /** FIXED/VARIABLE/FLEX/DEEMED/DISCRETIONARY/SHIFT */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String workStyle;

    /** 週所定労働時間 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private BigDecimal weeklyScheduledHours;

    /** 短時間労働者か */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer shortTimeFlag;

    /** 派遣労働者か */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer dispatchWorkerFlag;

    /** 所定外労働有無 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer overtimeFlag;

    /** 所定外労働内容 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String overtimeDetail;

    /** 休日 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String holidaysDetail;

    /** 休暇 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String leaveDetail;

    /** MONTHLY/DAILY/HOURLY/ANNUAL/PIECE */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String wageType;

    /** 基本賃金額 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private BigDecimal wageAmount;

    /** 時間外割増率% */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private BigDecimal overtimePremiumRate;

    /** 休日割増率% */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private BigDecimal holidayPremiumRate;

    /** 深夜割増率% */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private BigDecimal lateNightPremiumRate;

    /** 賃金締切日 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String wageClosingDay;

    /** 賃金支払日 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String wagePaymentDay;

    /** 賃金支払方法 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String wagePaymentMethod;

    /** 控除有無 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer deductionFlag;

    /** 控除内容 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String deductionDetail;

    /** 昇給有無 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer salaryRaiseFlag;

    /** 昇給内容 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String salaryRaiseDetail;

    /** 賞与有無 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer bonusFlag;

    /** 賞与内容 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String bonusDetail;

    /** 退職手当有無 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer retirementAllowanceFlag;

    /** 退職手当内容 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String retirementAllowanceDetail;

    /** 定年年齢 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer retirementAge;

    /** 定年・退職規定 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String retirementDetail;

    /** 継続雇用 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String continuedEmploymentDetail;

    /** 自己都合届出日数 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer resignationNoticeDays;

    /** 解雇事由 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String dismissalGroundsDetail;

    /** 社会保険 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String socialInsuranceDetail;

    /** 雇用保険等 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String employmentInsuranceDetail;

    /** 相談窓口 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String consultationContactDetail;

    /** 説明を求める先 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String explanationRequestContactDetail;

    /** 就業規則閲覧場所 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String workRulesLocation;

    /** 移行時紙交付日 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate migrationPaperDeliveredDate;

    /** 移行時交付方法 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String migrationDeliveryMethod;

    /** 自由記述 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String remarks;

    @Version
    private Integer version;
}
