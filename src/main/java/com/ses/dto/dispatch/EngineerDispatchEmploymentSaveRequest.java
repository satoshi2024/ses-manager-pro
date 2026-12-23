package com.ses.dto.dispatch;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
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

    /** 変更時の楽観ロック用version（登録時は不要）。 */
    private Integer version;
}
