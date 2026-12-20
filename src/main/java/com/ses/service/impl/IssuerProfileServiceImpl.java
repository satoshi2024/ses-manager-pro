package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.dto.form.IssuerSnapshot;
import com.ses.entity.IssuerBankAccount;
import com.ses.entity.IssuerProfile;
import com.ses.entity.OrganizationUnit;
import com.ses.mapper.IssuerBankAccountMapper;
import com.ses.mapper.IssuerProfileMapper;
import com.ses.mapper.LegalEntityUsageMapper;
import com.ses.mapper.OrganizationUnitMapper;
import com.ses.service.IssuerProfileService;
import com.ses.service.SystemConfigService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * 発行法人プロフィールの解決・保存（#823）。
 *
 * <p>解決の優先順位: 有効期間内のプロフィール → legacy設定。
 * legacy設定は legal_entity.{id}.* を優先し、company.* は法人が特定できない場合
 * （legalEntityIdがNULL、組織の法人IDが未設定、またはその法人だけの場合）にだけ使う。
 * 複数法人の環境で別法人の company.* を流用しないためである（注文請書の旧挙動と同じ）。
 * プロフィールがあっても振込先口座が未登録なら、旧 company.bank-info の自由文を
 * bankInfoLegacy として使い続ける（移行で振込先が消えないように）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class IssuerProfileServiceImpl implements IssuerProfileService {

    private final IssuerProfileMapper issuerProfileMapper;
    private final IssuerBankAccountMapper issuerBankAccountMapper;
    private final OrganizationUnitMapper organizationUnitMapper;
    private final LegalEntityUsageMapper legalEntityUsageMapper;
    private final SystemConfigService systemConfigService;
    private final ObjectMapper objectMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.beans.factory.ObjectProvider<com.ses.service.DocumentService>
            documentServiceProvider;

    /** ロゴ・角印の現在の版番号。発行時点snapshotへ固定し、再発行で画像が変わらないようにする。 */
    private Integer imageVersionNo(Long documentId) {
        if (documentId == null || documentServiceProvider == null) {
            return null;
        }
        try {
            com.ses.service.DocumentService documentService = documentServiceProvider.getIfAvailable();
            return documentService == null ? null : documentService.latestVersionNo(documentId);
        } catch (Exception e) {
            log.warn("発行者画像の版番号を取得できませんでした（最新版で描画）: documentId={} error={}",
                    documentId, e.getMessage());
            return null;
        }
    }

    @Override
    public IssuerSnapshot resolve(Long legalEntityId, String formType) {
        IssuerProfile profile = legalEntityId == null ? null : findProfile(legalEntityId);
        if (profile != null && isEffective(profile, LocalDate.now())) {
            return fromProfile(profile, formType);
        }
        return fromLegacy(legalEntityId);
    }

    @Override
    public String toJson(IssuerSnapshot snapshot) {
        if (snapshot == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(snapshot);
        } catch (Exception e) {
            // snapshotを固定できないまま発行すると再発行で発行者が変わるため、黙ってNULLにしない。
            throw BusinessException.of(500, "error.issuerProfile.snapshotSerializeFailed");
        }
    }

    @Override
    public IssuerSnapshot fromJson(String json) {
        if (!StringUtils.hasText(json)) {
            return null;
        }
        try {
            return objectMapper.readValue(json, IssuerSnapshot.class);
        } catch (Exception e) {
            log.warn("発行者snapshot JSONを読めないため現在のプロフィールで解決します: {}", e.getMessage());
            return null;
        }
    }

    @Override
    public IssuerSnapshot resolveForDocument(String snapshotJson, Long legalEntityId, String formType) {
        IssuerSnapshot snapshot = fromJson(snapshotJson);
        return snapshot != null ? snapshot : resolve(legalEntityId, formType);
    }

    @Override
    public List<IssuerProfile> list() {
        return issuerProfileMapper.selectList(new LambdaQueryWrapper<IssuerProfile>()
                .orderByAsc(IssuerProfile::getLegalEntityId));
    }

    @Override
    public List<IssuerBankAccount> listBankAccounts(Long legalEntityId) {
        if (legalEntityId == null) {
            return List.of();
        }
        return issuerBankAccountMapper.selectList(new LambdaQueryWrapper<IssuerBankAccount>()
                .eq(IssuerBankAccount::getLegalEntityId, legalEntityId)
                .orderByAsc(IssuerBankAccount::getSortOrder)
                .orderByAsc(IssuerBankAccount::getId));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public IssuerProfile save(IssuerProfile profile, List<IssuerBankAccount> accounts) {
        validate(profile, accounts);
        List<IssuerBankAccount> safeAccounts = accounts == null ? List.of() : accounts;

        IssuerProfile existing = findProfile(profile.getLegalEntityId());
        if (existing == null) {
            profile.setId(null);
            profile.setProfileVersion(1);
            profile.setVersion(0);
            issuerProfileMapper.insert(profile);
        } else {
            profile.setId(existing.getId());
            if (profile.getVersion() == null) {
                profile.setVersion(existing.getVersion());
            }
            profile.setProfileVersion((existing.getProfileVersion() == null ? 1 : existing.getProfileVersion()) + 1);
            if (issuerProfileMapper.updateById(profile) == 0) {
                throw BusinessException.of(409, "error.issuerProfile.versionConflict");
            }
        }

        // 口座は全件置換する（論理削除して入れ直す。既定は検証で1件以下に絞ってある）。
        issuerBankAccountMapper.delete(new LambdaQueryWrapper<IssuerBankAccount>()
                .eq(IssuerBankAccount::getLegalEntityId, profile.getLegalEntityId()));
        boolean hasDefault = safeAccounts.stream().anyMatch(a -> Integer.valueOf(1).equals(a.getDefaultFlag()));
        for (int i = 0; i < safeAccounts.size(); i++) {
            IssuerBankAccount account = safeAccounts.get(i);
            account.setId(null);
            account.setLegalEntityId(profile.getLegalEntityId());
            account.setSortOrder(account.getSortOrder() == null ? i : account.getSortOrder());
            // 既定が1件も無ければ先頭を既定にする（振込先が決まらない状態を作らない）。
            account.setDefaultFlag(Integer.valueOf(1).equals(account.getDefaultFlag()) || (!hasDefault && i == 0) ? 1 : 0);
            issuerBankAccountMapper.insert(account);
        }
        return issuerProfileMapper.selectById(profile.getId());
    }

    private void validate(IssuerProfile profile, List<IssuerBankAccount> accounts) {
        if (profile == null || profile.getLegalEntityId() == null) {
            throw BusinessException.of("error.issuerProfile.legalEntityRequired");
        }
        if (!StringUtils.hasText(profile.getLegalName())) {
            throw BusinessException.of("error.issuerProfile.legalNameRequired");
        }
        if (StringUtils.hasText(profile.getRegistrationNumber())
                && !profile.getRegistrationNumber().trim().matches("T\\d{13}")) {
            throw BusinessException.of("error.issuerProfile.registrationNumberInvalid");
        }
        if (StringUtils.hasText(profile.getPostalCode())
                && !profile.getPostalCode().trim().matches("\\d{3}-?\\d{4}")) {
            throw BusinessException.of("error.issuerProfile.postalCodeInvalid");
        }
        if (profile.getEffectiveFrom() != null && profile.getEffectiveTo() != null
                && profile.getEffectiveFrom().isAfter(profile.getEffectiveTo())) {
            throw BusinessException.of("error.issuerProfile.effectiveRangeInvalid");
        }
        if (accounts == null) {
            return;
        }
        long defaults = accounts.stream().filter(a -> Integer.valueOf(1).equals(a.getDefaultFlag())).count();
        if (defaults > 1) {
            throw BusinessException.of("error.issuerProfile.multipleDefaultAccounts");
        }
        for (IssuerBankAccount account : accounts) {
            if (account == null || !StringUtils.hasText(account.getBankName())) {
                throw BusinessException.of("error.issuerProfile.bankNameRequired");
            }
            if (StringUtils.hasText(account.getAccountNumber())
                    && !account.getAccountNumber().trim().matches("[0-9-]+")) {
                throw BusinessException.of("error.issuerProfile.accountNumberInvalid");
            }
        }
    }

    private IssuerProfile findProfile(Long legalEntityId) {
        return issuerProfileMapper.selectOne(new LambdaQueryWrapper<IssuerProfile>()
                .eq(IssuerProfile::getLegalEntityId, legalEntityId));
    }

    private boolean isEffective(IssuerProfile profile, LocalDate today) {
        return (profile.getEffectiveFrom() == null || !today.isBefore(profile.getEffectiveFrom()))
                && (profile.getEffectiveTo() == null || !today.isAfter(profile.getEffectiveTo()));
    }

    private IssuerSnapshot fromProfile(IssuerProfile profile, String formType) {
        List<IssuerBankAccount> accounts = listBankAccounts(profile.getLegalEntityId());
        IssuerBankAccount account = accounts.stream()
                .filter(a -> Integer.valueOf(1).equals(a.getDefaultFlag()))
                .findFirst()
                .orElse(accounts.isEmpty() ? null : accounts.get(0));
        String legalName = StringUtils.hasText(profile.getLegalName())
                ? profile.getLegalName() : legacyLegalName(profile.getLegalEntityId());
        return new IssuerSnapshot(
                profile.getLegalEntityId(),
                legalName,
                profile.getPostalCode(),
                profile.getAddressLine1(),
                profile.getAddressLine2(),
                profile.getPhone(),
                profile.getFax(),
                profile.getRepresentativeTitle(),
                profile.getRepresentativeName(),
                profile.getRegistrationNumber(),
                account == null ? null : account.getBankName(),
                account == null ? null : account.getBranchName(),
                account == null ? null : account.getAccountType(),
                account == null ? null : account.getAccountNumber(),
                account == null ? null : account.getAccountHolderKana(),
                account == null ? legacyBankInfo(profile.getLegalEntityId()) : null,
                profile.getLogoDocumentId(),
                profile.getSealDocumentId(),
                defaultRemarks(profile.getDefaultRemarksJson(), formType),
                profile.getStaffName(),
                imageVersionNo(profile.getLogoDocumentId()),
                imageVersionNo(profile.getSealDocumentId()));
    }

    private IssuerSnapshot fromLegacy(Long legalEntityId) {
        boolean companyApplicable = isCompanyConfigApplicable(legalEntityId);
        return new IssuerSnapshot(
                legalEntityId,
                legacyLegalName(legalEntityId),
                null,
                firstNonBlank(legalEntityConfig(legalEntityId, "address"),
                        companyApplicable ? config("company.address") : null),
                null,
                null,
                null,
                null,
                companyApplicable ? config("company.representative") : null,
                firstNonBlank(legalEntityConfig(legalEntityId, "invoice-registration-number"),
                        companyApplicable ? config("company.invoice-registration-number") : null),
                null, null, null, null, null,
                legacyBankInfo(legalEntityId),
                null, null, null, null);
    }

    /** 正式名称のlegacy値。組織の最上位名を優先し、無ければcompany.name（適用可能な場合のみ）。 */
    private String legacyLegalName(Long legalEntityId) {
        String organizationName = legalEntityId == null ? null : rootOrganizationName(legalEntityId);
        if (StringUtils.hasText(organizationName)) {
            return organizationName;
        }
        return isCompanyConfigApplicable(legalEntityId) ? config("company.name") : null;
    }

    private String legacyBankInfo(Long legalEntityId) {
        return firstNonBlank(legalEntityConfig(legalEntityId, "bank-info"),
                isCompanyConfigApplicable(legalEntityId) ? config("company.bank-info") : null);
    }

    /**
     * company.*（法人を区別しない旧設定）を使ってよいか。
     * 法人未指定・組織に法人IDが無い・その法人だけの環境では従来どおり使う。
     * 複数法人のうちの1法人には使わない（別法人の名称・振込先を流用しない）。
     */
    private boolean isCompanyConfigApplicable(Long legalEntityId) {
        if (legalEntityId == null) {
            return true;
        }
        List<Long> ids = legalEntityUsageMapper.selectOrganizationLegalEntityIds();
        return ids == null || ids.isEmpty() || (ids.size() == 1 && ids.contains(legalEntityId));
    }

    private String rootOrganizationName(Long legalEntityId) {
        List<OrganizationUnit> units = organizationUnitMapper.selectList(
                new LambdaQueryWrapper<OrganizationUnit>()
                        .eq(OrganizationUnit::getLegalEntityId, legalEntityId));
        return units.stream()
                .sorted(Comparator
                        .comparing((OrganizationUnit unit) -> unit.getParentId() != null)
                        .thenComparing(OrganizationUnit::getId))
                .map(OrganizationUnit::getName)
                .filter(StringUtils::hasText)
                .findFirst()
                .orElse(null);
    }

    private String defaultRemarks(String defaultRemarksJson, String formType) {
        if (!StringUtils.hasText(defaultRemarksJson) || !StringUtils.hasText(formType)) {
            return null;
        }
        try {
            Map<String, String> remarks = objectMapper.readValue(defaultRemarksJson,
                    new TypeReference<Map<String, String>>() {
                    });
            String value = remarks == null ? null : remarks.get(formType);
            return StringUtils.hasText(value) ? value : null;
        } catch (Exception e) {
            log.warn("既定備考JSONを読めないため備考なしで解決します: {}", e.getMessage());
            return null;
        }
    }

    private String legalEntityConfig(Long legalEntityId, String suffix) {
        return legalEntityId == null ? null : config("legal_entity." + legalEntityId + "." + suffix);
    }

    private String config(String key) {
        String value = systemConfigService.getString(key, null);
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    private static String firstNonBlank(String first, String second) {
        return StringUtils.hasText(first) ? first : second;
    }
}
