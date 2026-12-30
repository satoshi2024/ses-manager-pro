package com.ses.service.gl;

import com.ses.config.gl.GeneralLedgerProperties;
import com.ses.entity.BpBankAccount;
import com.ses.entity.BpCompany;
import com.ses.entity.Customer;
import com.ses.entity.IssuerBankAccount;
import com.ses.entity.IssuerProfile;
import com.ses.entity.OrganizationUnit;
import com.ses.entity.gl.GlFixedAsset;
import com.ses.service.accounting.AccountingTenantContextHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 帳簿の取引先・自社を特定する業務マスタと固定資産台帳の変更前後を、会計マスタ履歴（{@code m_gl_master_history}、追記専用）へ残す
 * （AC-15 #1579、電子帳簿保存法 一問一答 問18）。
 *
 * <ul>
 *   <li>会計帳簿のスイッチが OFF の間は何もしない（業務マスタの動きを変えない）。</li>
 *   <li>マスタの更新と同じtransactionで書く。値が変わっていなければ書かない。</li>
 *   <li>帳簿の記載に使う項目（名称・住所・法人番号・登録番号・口座）だけを残し、連絡先・評価などは写さない。</li>
 *   <li>BP の口座番号は暗号化して持つ値なので、下4桁の表示用の値だけを残す。</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class GlBusinessMasterHistoryRecorder {

    public static final String TYPE_CUSTOMER = "CUSTOMER";
    public static final String TYPE_BP_COMPANY = "BP_COMPANY";
    public static final String TYPE_LEGAL_ENTITY = "LEGAL_ENTITY";
    public static final String TYPE_ISSUER_BANK_ACCOUNT = "ISSUER_BANK_ACCOUNT";
    public static final String TYPE_BP_BANK_ACCOUNT = "BP_BANK_ACCOUNT";
    public static final String TYPE_FIXED_ASSET = "FIXED_ASSET";

    private final GeneralLedgerProperties properties;
    private final GlMasterHistoryService historyService;
    private final GlScopeService scopeService;

    /** 記録するか。更新後の行を読み直す呼出し側が、OFF の時に余計な照会をしないために使う。 */
    public boolean isActive() {
        return properties.isEnabled();
    }

    /** {@code after} が null なら削除として記録する。 */
    public void customer(Customer before, Customer after) {
        write(TYPE_CUSTOMER, before, after, Customer::getId, Customer::getLegalEntityId, c -> values(
                "companyName", c.getCompanyName(),
                "companyNameKana", c.getCompanyNameKana(),
                "address", c.getAddress(),
                "bankNameOverride", c.getBankNameOverride(),
                "branchNameOverride", c.getBranchNameOverride(),
                "accountTypeOverride", c.getAccountTypeOverride(),
                "accountNumberOverride", c.getAccountNumberOverride(),
                "accountHolderKanaOverride", c.getAccountHolderKanaOverride()));
    }

    /** BP会社は法人に属さないため、法人IDは空（tenant共通）で残す。 */
    public void bpCompany(BpCompany before, BpCompany after) {
        write(TYPE_BP_COMPANY, before, after, BpCompany::getId, b -> null, b -> values(
                "legalName", b.getLegalName(),
                "nameKana", b.getNameKana(),
                "entityType", b.getEntityType(),
                "address", b.getAddress(),
                "corporateNumber", b.getCorporateNumber(),
                "invoiceRegistrationNumber", b.getInvoiceRegistrationNumber(),
                "invoiceRegDate", b.getInvoiceRegDate(),
                "invoiceCancelDate", b.getInvoiceCancelDate(),
                "status", b.getStatus()));
    }

    public void bpBankAccount(BpBankAccount before, BpBankAccount after) {
        write(TYPE_BP_BANK_ACCOUNT, before, after, BpBankAccount::getId, a -> null, a -> values(
                "bpCompanyId", a.getBpCompanyId(),
                "bankName", a.getBankName(),
                "branchName", a.getBranchName(),
                "accountType", a.getAccountType(),
                "maskedLabel", a.getMaskedLabel(),
                "accountHolder", a.getAccountHolder(),
                "validFrom", a.getValidFrom(),
                "validTo", a.getValidTo(),
                "approvalStatus", a.getApprovalStatus()));
    }

    /** 発行法人プロフィール（請求書などに出る自社の名称・住所・登録番号）。 */
    public void issuerProfile(IssuerProfile before, IssuerProfile after) {
        write(TYPE_LEGAL_ENTITY, before, after, IssuerProfile::getId, IssuerProfile::getLegalEntityId, p -> values(
                "source", "ISSUER_PROFILE",
                "legalName", p.getLegalName(),
                "postalCode", p.getPostalCode(),
                "addressLine1", p.getAddressLine1(),
                "addressLine2", p.getAddressLine2(),
                "registrationNumber", p.getRegistrationNumber(),
                "effectiveFrom", p.getEffectiveFrom(),
                "effectiveTo", p.getEffectiveTo()));
    }

    /** 帳簿と決算書の法人名に使う最上位の組織。下位の組織は対象にしない。 */
    public void organization(OrganizationUnit before, OrganizationUnit after) {
        OrganizationUnit row = after != null ? after : before;
        if (row == null || row.getLegalEntityId() == null
                || ((before == null || before.getParentId() != null) && (after == null || after.getParentId() != null))) {
            return;
        }
        write(TYPE_LEGAL_ENTITY, before, after, OrganizationUnit::getId, OrganizationUnit::getLegalEntityId, o -> values(
                "source", "ORGANIZATION",
                "name", o.getName(),
                "legalEntityId", o.getLegalEntityId()));
    }

    public void issuerBankAccount(IssuerBankAccount before, IssuerBankAccount after) {
        write(TYPE_ISSUER_BANK_ACCOUNT, before, after, IssuerBankAccount::getId, IssuerBankAccount::getLegalEntityId,
                a -> values(
                        "bankName", a.getBankName(),
                        "branchName", a.getBranchName(),
                        "branchNumber", a.getBranchNumber(),
                        "accountType", a.getAccountType(),
                        "accountNumber", a.getAccountNumber(),
                        "accountHolderKana", a.getAccountHolderKana(),
                        "defaultFlag", a.getDefaultFlag(),
                        "depositSource", a.getDepositSource()));
    }

    /** 固定資産台帳の法定の記載事項（償却額は償却の記録と仕訳に残るため、ここには写さない）。 */
    public void fixedAsset(GlFixedAsset before, GlFixedAsset after) {
        write(TYPE_FIXED_ASSET, before, after, GlFixedAsset::getId, GlFixedAsset::getLegalEntityId, a -> values(
                "assetCode", a.getAssetCode(),
                "name", a.getName(),
                "assetKind", a.getAssetKind(),
                "assetCategory", a.getAssetCategory(),
                "acquisitionDate", a.getAcquisitionDate(),
                "inServiceDate", a.getInServiceDate(),
                "acquisitionCost", a.getAcquisitionCost(),
                "depreciationTreatment", a.getDepreciationTreatment(),
                "depreciationMethod", a.getDepreciationMethod(),
                "usefulLifeYears", a.getUsefulLifeYears(),
                "location", a.getLocation(),
                "status", a.getStatus(),
                "disposalDate", a.getDisposalDate(),
                "disposalType", a.getDisposalType(),
                "salePriceExclTax", a.getSalePriceExclTax(),
                "eltDepreciableType", a.getEltDepreciableType(),
                "eltSubmissionGroupCode", a.getEltSubmissionGroupCode(),
                "eltSubmissionOfficeCode", a.getEltSubmissionOfficeCode(),
                "eltSubmissionName", a.getEltSubmissionName(),
                "eltReportFlag", a.getEltReportFlag(),
                "eltReportReason", a.getEltReportReason(),
                "eltQuantity", a.getEltQuantity(),
                "eltOwnerCode", a.getEltOwnerCode()));
    }

    private <T> void write(String type, T before, T after, java.util.function.Function<T, Long> idOf,
                           java.util.function.Function<T, Long> legalEntityOf,
                           java.util.function.Function<T, Map<String, Object>> valuesOf) {
        if (!properties.isEnabled() || (before == null && after == null)) {
            return;
        }
        T row = after != null ? after : before;
        Map<String, Object> beforeValues = before == null ? null : valuesOf.apply(before);
        Map<String, Object> afterValues = valuesOf.apply(row);
        String operation = before == null ? "CREATE" : after == null ? "DELETE" : "UPDATE";
        if ("UPDATE".equals(operation) && Objects.equals(beforeValues, afterValues)) {
            return;
        }
        if ("DELETE".equals(operation)) {
            afterValues.put("deleted", true);
        }
        historyService.record(AccountingTenantContextHolder.requireTenantContext(), legalEntityOf.apply(row), type,
                idOf.apply(row), operation, beforeValues, afterValues, scopeService.currentUserId(), scopeService.currentUserName(), null);
    }

    /** 日付と金額は文字列、空文字は null にそろえる（保存前の入力値と読み直した値を同じ値として比べるため）。 */
    private static Map<String, Object> values(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            Object value = pairs[i + 1];
            if (value instanceof String text && text.isBlank()) {
                value = null;
            }
            if (value instanceof java.math.BigDecimal number) {
                value = number.stripTrailingZeros().toPlainString();
            }
            map.put((String) pairs[i], value instanceof java.time.LocalDate ? value.toString() : value);
        }
        return map;
    }
}
