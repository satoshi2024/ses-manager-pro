package com.ses.dto.dispatch;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.time.LocalDate;

/**
 * 労使協定台帳の登録・変更リクエスト（#1026）。
 * 検証メッセージはbundleのkeyで書き、利用者の言語で返す。
 * 有効期間の前後と事業所の存在はserviceで確かめる。
 */
@Data
public class LaborAgreementSaveRequest {

    private Long dispatchOfficeId;

    @Size(max = 10000, message = "laborAgreement.validation.targetScopeTooLong")
    private String targetScope;

    @NotNull(message = "laborAgreement.validation.validFromRequired")
    private LocalDate validFrom;

    @NotNull(message = "laborAgreement.validation.validToRequired")
    private LocalDate validTo;

    @NotBlank(message = "laborAgreement.validation.counterpartyTypeRequired")
    @Pattern(regexp = "MAJORITY_UNION|MAJORITY_REPRESENTATIVE",
            message = "laborAgreement.validation.counterpartyTypeInvalid")
    private String counterpartyType;

    @Size(max = 200, message = "laborAgreement.validation.counterpartyNameTooLong")
    private String counterpartyName;

    private LocalDate concludedDate;

    private LocalDate notifiedDate;

    @Size(max = 500, message = "laborAgreement.validation.notificationMethodTooLong")
    private String notificationMethod;

    private Integer generalWageFiscalYear;

    @Pattern(regexp = "ACTIVE|INACTIVE", message = "laborAgreement.validation.statusInvalid")
    private String status;

    /** 変更時の楽観ロック用version（登録時は不要）。 */
    private Integer version;
}
