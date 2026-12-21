package com.ses.dto.customer;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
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

    /** 支払サイト締め日（1-31、99=月末。#824。月単位請求の期限計算には使わず、互換のため保持するだけ） */
    @Min(value = 1, message = "error.customer.validation.paymentDayInvalid")
    @Max(value = 99, message = "error.customer.validation.paymentDayInvalid")
    private Integer paymentClosingDay;

    /** 支払サイト支払月（締め月からの月数。1=翌月。#824） */
    @Min(value = 0, message = "error.customer.validation.paymentMonthOffsetInvalid")
    @Max(value = 12, message = "error.customer.validation.paymentMonthOffsetInvalid")
    private Integer paymentMonthOffset;

    /** 支払サイト支払日（1-31、99=月末。#824） */
    @Min(value = 1, message = "error.customer.validation.paymentDayInvalid")
    @Max(value = 99, message = "error.customer.validation.paymentDayInvalid")
    private Integer paymentDay;

    /** 請求書の既定件名（#824） */
    @Size(max = 200, message = "error.customer.validation.defaultSubjectTooLong")
    private String defaultSubject;

    /** 振込先上書き（#824。空欄は発行法人の既定口座を使う） */
    @Size(max = 100, message = "error.customer.validation.bankOverrideTooLong")
    private String bankNameOverride;

    @Size(max = 100, message = "error.customer.validation.bankOverrideTooLong")
    private String branchNameOverride;

    @Size(max = 20, message = "error.customer.validation.bankOverrideTooLong")
    private String accountTypeOverride;

    @Size(max = 20, message = "error.customer.validation.bankOverrideTooLong")
    private String accountNumberOverride;

    @Size(max = 100, message = "error.customer.validation.bankOverrideTooLong")
    private String accountHolderKanaOverride;

    /** 基本契約の名称（#826。注文請書の備考既定文用） */
    @Size(max = 200, message = "error.customer.validation.basicContractNameTooLong")
    private String basicContractName;

    /** 基本契約の締結日（#826） */
    private java.time.LocalDate basicContractDate;

    /** 楽観ロック用バージョン。新規作成時は不要、更新時は必須。 */
    private Integer version;

    /**
     * JSON に出現した基本契約項目名。未出現は既存値保持、明示 null は NULL 保存
     * （旧クライアントの部分更新で基本契約情報が黙って消えないようにする）。
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private final java.util.Set<String> presentBasicContractFields = new java.util.HashSet<>();

    @com.fasterxml.jackson.annotation.JsonIgnore
    public java.util.Set<String> getPresentBasicContractFields() {
        return java.util.Collections.unmodifiableSet(presentBasicContractFields);
    }

    public void setBasicContractName(String basicContractName) {
        this.basicContractName = basicContractName;
        presentBasicContractFields.add("basicContractName");
    }

    public void setBasicContractDate(java.time.LocalDate basicContractDate) {
        this.basicContractDate = basicContractDate;
        presentBasicContractFields.add("basicContractDate");
    }
}
