package com.ses.dto.customer;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** 項目別の入力エラーは message key で返し、利用者の言語で表示する（#520）。 */
@Data
public class CustomerSaveDto {
    @NotBlank(message = "error.customer.validation.companyNameRequired")
    @Size(max = 100, message = "error.customer.validation.companyNameTooLong")
    private String companyName;

    @Size(max = 100, message = "error.customer.validation.companyNameKanaTooLong")
    private String companyNameKana;

    @Size(max = 50, message = "error.customer.validation.contactPersonTooLong")
    private String contactPerson;

    @Email(message = "error.customer.validation.contactEmailInvalid")
    @Size(max = 255, message = "error.customer.validation.contactEmailTooLong")
    private String contactEmail;

    @Size(max = 20, message = "error.customer.validation.contactPhoneTooLong")
    private String contactPhone;

    @Size(max = 255, message = "error.customer.validation.addressTooLong")
    private String address;

    @Size(max = 20, message = "error.customer.validation.commercialFlowTooLong")
    private String commercialFlow;

    @Size(max = 1, message = "error.customer.validation.trustLevelTooLong")
    private String trustLevel;

    @Size(max = 20, message = "error.customer.validation.deliveryPreferenceTooLong")
    private String deliveryPreference;

    @Size(max = 1000, message = "error.customer.validation.remarksTooLong")
    private String remarks;

    /** 楽観ロック用バージョン。新規作成時は不要、更新時は必須。 */
    private Integer version;
}
