package com.ses.dto.bpcompany;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.text.Normalizer;
import java.util.Collections;
import java.util.Locale;
import java.util.HashSet;
import java.util.Set;

/**
 * BP会社保存・更新リクエストDTO (Mass Assignment防止)
 *
 * <p>任意項目は setter で出現を記録する（#315）。更新時に
 * 「未送信（出現なし）」は既存値を保持し、「明示的に空で送信（出現あり＋空）」
 * だけを NULL クリアとして扱うため、出現記録をサービスへ渡す。
 */
@Data
@Builder
// applicabilityNote 等の専用API項目を送られても黙って無視する（汎用編集では書けない）。
@com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
@NoArgsConstructor
@AllArgsConstructor
public class BpCompanySaveDto {

    @NotBlank(message = "error.bpCompany.validation.legalNameRequired")
    @Size(max = 255, message = "error.bpCompany.validation.legalNameTooLong")
    private String legalName;

    @Size(max = 255, message = "error.bpCompany.validation.nameKanaTooLong")
    private String nameKana;

    @NotBlank(message = "error.bpCompany.validation.entityTypeRequired")
    @Pattern(regexp = "^(CORPORATE|INDIVIDUAL|FREELANCE|PROVISIONAL)$",
            message = "error.bpCompany.validation.entityTypeInvalid")
    private String entityType; // CORPORATE / INDIVIDUAL / FREELANCE / PROVISIONAL

    @Pattern(regexp = "^([0-9]{13})?$",
            message = "error.bpCompany.validation.corporateNumberInvalid")
    private String corporateNumber;
    @Pattern(regexp = "^(T[0-9]{13})?$",
            message = "error.bpCompany.validation.invoiceRegistrationNumberInvalid")
    private String invoiceRegistrationNumber;
    /** 適格請求書発行事業者の登録年月日（#1571）。 */
    private java.time.LocalDate invoiceRegDate;
    /** 適格請求書発行事業者の取消年月日（#1571）。 */
    private java.time.LocalDate invoiceCancelDate;
    @Size(max = 50, message = "error.bpCompany.validation.capitalBandTooLong")
    private String capitalBand;
    @Size(max = 50, message = "error.bpCompany.validation.employeeBandTooLong")
    private String employeeBand;
    @Size(max = 500, message = "error.bpCompany.validation.addressTooLong")
    private String address;
    @Size(max = 100, message = "error.bpCompany.validation.representativeTooLong")
    private String representative;
    private Long primarySalesUserId;
    /** 基本契約の名称（#858 項目7。BP注文書の基本契約行用） */
    @Size(max = 200, message = "error.bpCompany.validation.basicContractNameTooLong")
    private String basicContractName;
    /** 基本契約の締結日（#858 項目7） */
    private java.time.LocalDate basicContractDate;
    // applicabilityNote は管理者専用の法適用判定APIでのみ更新するため、ここには持たない。

    /** 楽観ロック用バージョン。新規作成時は不要、更新時は必須。 */
    private Integer version;

    /**
     * JSON に出現した任意項目名。Bean プロパティとしてコピーされると
     * 変更不可ビューへの add で壊れるため setter は生成しない。
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @EqualsAndHashCode.Exclude
    @Setter(AccessLevel.NONE)
    @Builder.Default
    private final Set<String> presentAlwaysFields = new HashSet<>();

    @com.fasterxml.jackson.annotation.JsonIgnore
    public Set<String> getPresentAlwaysFields() {
        return Collections.unmodifiableSet(presentAlwaysFields);
    }

    public void setNameKana(String nameKana) {
        this.nameKana = nameKana;
        presentAlwaysFields.add("nameKana");
    }

    public void setCorporateNumber(String corporateNumber) {
        this.corporateNumber = normalizeNumber(corporateNumber, false);
        presentAlwaysFields.add("corporateNumber");
    }

    public void setInvoiceRegistrationNumber(String invoiceRegistrationNumber) {
        this.invoiceRegistrationNumber = normalizeNumber(invoiceRegistrationNumber, true);
        presentAlwaysFields.add("invoiceRegistrationNumber");
    }

    public void setInvoiceRegDate(java.time.LocalDate invoiceRegDate) {
        this.invoiceRegDate = invoiceRegDate;
        presentAlwaysFields.add("invoiceRegDate");
    }

    public void setInvoiceCancelDate(java.time.LocalDate invoiceCancelDate) {
        this.invoiceCancelDate = invoiceCancelDate;
        presentAlwaysFields.add("invoiceCancelDate");
    }

    public void setCapitalBand(String capitalBand) {
        this.capitalBand = capitalBand;
        presentAlwaysFields.add("capitalBand");
    }

    public void setEmployeeBand(String employeeBand) {
        this.employeeBand = employeeBand;
        presentAlwaysFields.add("employeeBand");
    }

    public void setAddress(String address) {
        this.address = address;
        presentAlwaysFields.add("address");
    }

    public void setRepresentative(String representative) {
        this.representative = representative;
        presentAlwaysFields.add("representative");
    }

    public void setPrimarySalesUserId(Long primarySalesUserId) {
        this.primarySalesUserId = primarySalesUserId;
        presentAlwaysFields.add("primarySalesUserId");
    }

    public void setBasicContractName(String basicContractName) {
        this.basicContractName = basicContractName;
        presentAlwaysFields.add("basicContractName");
    }

    public void setBasicContractDate(java.time.LocalDate basicContractDate) {
        this.basicContractDate = basicContractDate;
        presentAlwaysFields.add("basicContractDate");
    }

    /** 全角→半角・空白除去（登録番号は大文字化）。形式検証は正規化後の値で行う（#316）。 */
    private static String normalizeNumber(String value, boolean upperCase) {
        if (value == null) {
            return null;
        }
        String normalized = Normalizer.normalize(value, Normalizer.Form.NFKC).trim();
        return upperCase ? normalized.toUpperCase(Locale.ROOT) : normalized;
    }
}
