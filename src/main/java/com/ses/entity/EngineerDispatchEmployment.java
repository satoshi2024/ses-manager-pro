package com.ses.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;

/**
 * 派遣労働者の雇用条件（#1021）。要員ごとの履歴で、適用期間
 * （{@code validFrom}〜{@code validTo}）は重ならない（serviceで拒否する）。
 *
 * <p>無期／有期は {@code employmentTermType}（{@code INDEFINITE}／{@code FIXED_TERM}）へ
 * 明示登録する。要員の雇用形態（正社員／契約社員／BP）から推測で埋めない。
 * worker snapshot の {@code employment_term_type} にも同じ値を写す。</p>
 *
 * <p>任意の日付は編集で空にしたらNULL保存できるよう {@code FieldStrategy.ALWAYS} とする。
 * そのため {@code updateById} には必ず全項目を持つentityを渡すこと。</p>
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_engineer_dispatch_employment")
public class EngineerDispatchEmployment extends BaseEntity {

    /** 無期雇用。 */
    public static final String TERM_INDEFINITE = "INDEFINITE";

    /** 有期雇用。 */
    public static final String TERM_FIXED_TERM = "FIXED_TERM";

    private String tenantId;

    private Long engineerId;

    /** INDEFINITE（無期）／FIXED_TERM（有期）。 */
    private String employmentTermType;

    /** 雇用期間の開始日。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate employmentStartDate;

    /** 雇用期間の終了日。有期のときだけ入る。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate employmentEndDate;

    /** 派遣元での通算雇用の開始日。未確認ならNULLのままにする。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate continuousEmploymentStartDate;

    /** この雇用条件の適用開始日。 */
    private LocalDate validFrom;

    /** この雇用条件の適用終了日（NULLは無期限）。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate validTo;

    // ===== 待遇の値（#1026。NULL=未登録で、推測で埋めない） =====

    /** 昇給の有無（1=有 / 0=無）。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer salaryRaiseFlag;

    /** 退職手当の有無（1=有 / 0=無）。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer retirementAllowanceFlag;

    /** 賞与の有無（1=有 / 0=無）。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer bonusFlag;

    /** 賃金の決定に関する事項。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String wageDeterminationDetail;

    /** 休暇に関する事項。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String leaveDetail;

    /** 苦情の処理に関する事項。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String complaintHandlingDetail;

    /** 待遇の説明を求める申出先。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String explanationContactDetail;

    /** 協定対象派遣労働者か否か（1=対象 / 0=対象でない）。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer agreementTargetFlag;

    /** 対象となる労使協定（m_labor_agreement.id）。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long laborAgreementId;

    @Version
    private Integer version;
}
