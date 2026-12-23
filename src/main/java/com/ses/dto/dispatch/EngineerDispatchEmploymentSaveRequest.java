package com.ses.dto.dispatch;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.time.LocalDate;

/**
 * 派遣雇用条件の登録・変更リクエスト（#1021）。
 * 検証メッセージはbundleのkeyで書き、利用者の言語で返す。
 * 無期／有期と雇用期間の組合せ（有期は終了日必須、無期は終了日なし）と
 * 適用期間の重なりはserviceで確かめる。
 */
@Data
public class EngineerDispatchEmploymentSaveRequest {

    /** INDEFINITE（無期）／FIXED_TERM（有期）。雇用形態から推測しない。 */
    @NotBlank(message = "dispatchEmployment.validation.termTypeRequired")
    @Pattern(regexp = "INDEFINITE|FIXED_TERM", message = "dispatchEmployment.validation.termTypeInvalid")
    private String employmentTermType;

    /** 雇用期間の開始日。 */
    @NotNull(message = "dispatchEmployment.validation.employmentStartRequired")
    private LocalDate employmentStartDate;

    /** 雇用期間の終了日（有期のみ必須、無期は空）。 */
    private LocalDate employmentEndDate;

    /** 派遣元での通算雇用の開始日（任意。未確認なら空のまま）。 */
    private LocalDate continuousEmploymentStartDate;

    /** この雇用条件の適用開始日。 */
    @NotNull(message = "dispatchEmployment.validation.validFromRequired")
    private LocalDate validFrom;

    /** この雇用条件の適用終了日（任意。空は無期限）。 */
    private LocalDate validTo;

    // ===== 待遇の値（#1026。空=未登録で、推測で埋めない） =====

    /** 昇給の有無（1=有 / 0=無）。 */
    private Integer salaryRaiseFlag;

    /** 退職手当の有無（1=有 / 0=無）。 */
    private Integer retirementAllowanceFlag;

    /** 賞与の有無（1=有 / 0=無）。 */
    private Integer bonusFlag;

    /** 賃金の決定に関する事項。 */
    @Size(max = 1000, message = "dispatchEmployment.validation.wageDeterminationTooLong")
    private String wageDeterminationDetail;

    /** 休暇に関する事項。 */
    @Size(max = 1000, message = "dispatchEmployment.validation.leaveTooLong")
    private String leaveDetail;

    /** 苦情の処理に関する事項。 */
    @Size(max = 1000, message = "dispatchEmployment.validation.complaintHandlingTooLong")
    private String complaintHandlingDetail;

    /** 待遇の説明を求める申出先。 */
    @Size(max = 500, message = "dispatchEmployment.validation.explanationContactTooLong")
    private String explanationContactDetail;

    /** 協定対象派遣労働者か否か（1=対象 / 0=対象でない）。 */
    private Integer agreementTargetFlag;

    /** 対象となる労使協定（m_labor_agreement.id）。 */
    private Long laborAgreementId;

    /** 変更時の楽観ロック用version（登録時は不要）。 */
    private Integer version;
}
