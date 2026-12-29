package com.ses.dto.form;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.entity.IssuerBankAccount;
import com.ses.entity.IssuerProfile;
import lombok.Data;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 発行法人プロフィール管理画面の入出力DTO（#823）。
 * プロフィール本体＋振込先口座一覧＋帳票種別ごとの既定備考を1件にまとめる。
 * プロフィール未登録の法人は id がNULLの雛形として返す（初回保存で作成される）。
 */
@Data
public class IssuerProfileDto {

    /** 既定備考を持つ帳票種別（表示順）。 */
    public static final List<String> FORM_TYPES = List.of("INVOICE", "QUOTATION", "SALES_ORDER", "TIMESHEET");

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private Long id;
    private Long legalEntityId;
    private String legalName;
    private String postalCode;
    private String addressLine1;
    private String addressLine2;
    private String phone;
    private String fax;
    private String representativeTitle;
    private String representativeName;
    private String registrationNumber;
    private Long logoDocumentId;
    private Long sealDocumentId;
    private String staffName;
    private LocalDate effectiveFrom;
    private LocalDate effectiveTo;
    private Integer profileVersion;
    private Integer version;
    /** 帳票種別→既定備考（INVOICE/QUOTATION/SALES_ORDER/TIMESHEET）。 */
    private Map<String, String> defaultRemarks = new LinkedHashMap<>();
    private List<BankAccountDto> bankAccounts = new ArrayList<>();

    @Data
    public static class BankAccountDto {
        private Long id;
        private String bankName;
        private String branchName;
        private String accountType;
        private String accountNumber;
        private String accountHolderKana;
        private Integer defaultFlag;
        private Integer sortOrder;
    }

    /** プロフィールと口座からDTOを作る。 */
    public static IssuerProfileDto from(IssuerProfile profile, List<IssuerBankAccount> accounts) {
        IssuerProfileDto dto = new IssuerProfileDto();
        dto.setId(profile.getId());
        dto.setLegalEntityId(profile.getLegalEntityId());
        dto.setLegalName(profile.getLegalName());
        dto.setPostalCode(profile.getPostalCode());
        dto.setAddressLine1(profile.getAddressLine1());
        dto.setAddressLine2(profile.getAddressLine2());
        dto.setPhone(profile.getPhone());
        dto.setFax(profile.getFax());
        dto.setRepresentativeTitle(profile.getRepresentativeTitle());
        dto.setRepresentativeName(profile.getRepresentativeName());
        dto.setRegistrationNumber(profile.getRegistrationNumber());
        dto.setLogoDocumentId(profile.getLogoDocumentId());
        dto.setSealDocumentId(profile.getSealDocumentId());
        dto.setStaffName(profile.getStaffName());
        dto.setEffectiveFrom(profile.getEffectiveFrom());
        dto.setEffectiveTo(profile.getEffectiveTo());
        dto.setProfileVersion(profile.getProfileVersion());
        dto.setVersion(profile.getVersion());
        dto.setDefaultRemarks(parseDefaultRemarks(profile.getDefaultRemarksJson()));
        if (accounts != null) {
            for (IssuerBankAccount account : accounts) {
                BankAccountDto bank = new BankAccountDto();
                bank.setId(account.getId());
                bank.setBankName(account.getBankName());
                bank.setBranchName(account.getBranchName());
                bank.setAccountType(account.getAccountType());
                bank.setAccountNumber(account.getAccountNumber());
                bank.setAccountHolderKana(account.getAccountHolderKana());
                bank.setDefaultFlag(account.getDefaultFlag());
                bank.setSortOrder(account.getSortOrder());
                dto.getBankAccounts().add(bank);
            }
        }
        return dto;
    }

    /** プロフィール未登録の法人向け雛形（正式名称は組織名を初期値にする）。 */
    public static IssuerProfileDto placeholder(Long legalEntityId, String legalName) {
        IssuerProfileDto dto = new IssuerProfileDto();
        dto.setLegalEntityId(legalEntityId);
        dto.setLegalName(legalName);
        return dto;
    }

    /** 保存用プロフィールへ変換する（空文字はNULLへ寄せる）。 */
    public IssuerProfile toProfile() {
        IssuerProfile profile = new IssuerProfile();
        profile.setId(id);
        profile.setLegalEntityId(legalEntityId);
        profile.setLegalName(blankToNull(legalName));
        profile.setPostalCode(blankToNull(postalCode));
        profile.setAddressLine1(blankToNull(addressLine1));
        profile.setAddressLine2(blankToNull(addressLine2));
        profile.setPhone(blankToNull(phone));
        profile.setFax(blankToNull(fax));
        profile.setRepresentativeTitle(blankToNull(representativeTitle));
        profile.setRepresentativeName(blankToNull(representativeName));
        profile.setRegistrationNumber(blankToNull(registrationNumber));
        profile.setLogoDocumentId(logoDocumentId);
        profile.setSealDocumentId(sealDocumentId);
        profile.setStaffName(blankToNull(staffName));
        profile.setEffectiveFrom(effectiveFrom);
        profile.setEffectiveTo(effectiveTo);
        profile.setVersion(version);
        profile.setDefaultRemarksJson(toDefaultRemarksJson(defaultRemarks));
        return profile;
    }

    /** 保存用口座一覧へ変換する（全項目が空の行は捨てる）。 */
    public List<IssuerBankAccount> toBankAccounts() {
        List<IssuerBankAccount> accounts = new ArrayList<>();
        if (bankAccounts == null) {
            return accounts;
        }
        for (BankAccountDto bank : bankAccounts) {
            if (bank == null || (!StringUtils.hasText(bank.getBankName())
                    && !StringUtils.hasText(bank.getBranchName())
                    && !StringUtils.hasText(bank.getAccountNumber())
                    && !StringUtils.hasText(bank.getAccountHolderKana()))) {
                continue;
            }
            IssuerBankAccount account = new IssuerBankAccount();
            account.setId(bank.getId());
            account.setBankName(blankToNull(bank.getBankName()));
            account.setBranchName(blankToNull(bank.getBranchName()));
            account.setAccountType(blankToNull(bank.getAccountType()));
            account.setAccountNumber(blankToNull(bank.getAccountNumber()));
            account.setAccountHolderKana(blankToNull(bank.getAccountHolderKana()));
            account.setDefaultFlag(Integer.valueOf(1).equals(bank.getDefaultFlag()) ? 1 : 0);
            account.setSortOrder(bank.getSortOrder());
            accounts.add(account);
        }
        return accounts;
    }

    private static Map<String, String> parseDefaultRemarks(String json) {
        Map<String, String> result = new LinkedHashMap<>();
        if (StringUtils.hasText(json)) {
            try {
                Map<String, String> parsed = OBJECT_MAPPER.readValue(json,
                        new TypeReference<Map<String, String>>() {
                        });
                if (parsed != null) {
                    result.putAll(parsed);
                }
            } catch (Exception e) {
                // 壊れた既定備考JSONは空として表示し、保存時に上書きできるようにする。
            }
        }
        return result;
    }

    private static String toDefaultRemarksJson(Map<String, String> remarks) {
        if (remarks == null || remarks.isEmpty()) {
            return null;
        }
        Map<String, String> filtered = new LinkedHashMap<>();
        for (String formType : FORM_TYPES) {
            String value = remarks.get(formType);
            if (StringUtils.hasText(value)) {
                filtered.put(formType, value.trim());
            }
        }
        if (filtered.isEmpty()) {
            return null;
        }
        try {
            return OBJECT_MAPPER.writeValueAsString(filtered);
        } catch (Exception e) {
            throw new IllegalStateException("既定備考JSONの生成に失敗しました", e);
        }
    }

    private static String blankToNull(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }
}
