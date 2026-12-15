package com.ses.dto.crm;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;
import java.math.BigDecimal;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;

/** リード登録・更新リクエスト。 */
@Data
public class LeadSaveRequest {
    /** 電話番号: 空欄、または数字を含み 数字・+・ハイフン・括弧・空白（全角含む）だけで構成される値（#539）。 */
    public static final String PHONE_PATTERN =
            "^$|^(?=.*[0-9０-９])[+＋]?[0-9０-９()（）\\-－‐ー 　]+$";

    @NotBlank(message = "error.crm.leadCompanyRequired")
    @Size(max = 200, message = "error.crm.leadCompanyTooLong")
    private String companyName;
    @Size(max = 100, message = "error.crm.leadContactNameTooLong")
    private String contactName;
    @Email(message = "error.crm.leadContactEmailInvalid")
    @Size(max = 255, message = "error.crm.leadContactEmailTooLong")
    private String contactEmail;
    @Size(max = 50, message = "error.crm.leadContactPhoneTooLong")
    @Pattern(regexp = PHONE_PATTERN, message = "error.crm.leadContactPhoneInvalid")
    private String contactPhone;
    @Size(max = 100, message = "error.crm.leadSourceTooLong")
    private String source;
    @DecimalMin(value = "0", message = "error.crm.leadSourceCostNegative")
    @Digits(integer = 14, fraction = 0, message = "error.crm.leadSourceCostDigits")
    private BigDecimal sourceCost;
    private Long ownerUserId;
    private String status;
    private Integer version;
}
