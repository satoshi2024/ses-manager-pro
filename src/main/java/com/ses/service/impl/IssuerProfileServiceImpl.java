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

    /** 帳簿に関わる変更前後の記録（#1579）。会計帳簿のスイッチが OFF なら何もしない。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.gl.GlBusinessMasterHistoryRecorder masterHistoryRecorder;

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
    public boolean hasEffectiveProfile(Long legalEntityId) {
        IssuerProfile profile = legalEntityId == null ? null : findProfile(legalEntityId);
        return profile != null && isEffective(profile, LocalDate.now());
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
        // 発行法人の登録番号は T＋法人番号。以前から登録済みの値は変更しない限り通す。
        String registrationNumber = StringUtils.hasText(profile.getRegistrationNumber())
                ? profile.getRegistrationNumber().trim() : null;
        if (registrationNumber != null
                && (existing == null || !registrationNumber.equals(existing.getRegistrationNumber()))
                && !com.ses.common.util.CorporateNumberUtils.isValid(registrationNumber.substring(1))) {
            throw BusinessException.of(400, "error.bpCompany.validation.invoiceRegistrationNumberCheckDigit");
        }
        if (existing != null) {
            // ロゴ・角印はアップロード画面（uploadImage/deleteImage）が正本。
            // プロフィール保存の古い画面値で参照を巻き戻さない（#858項目3）。
            profile.setLogoDocumentId(existing.getLogoDocumentId());
            profile.setSealDocumentId(existing.getSealDocumentId());
        }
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

        // 口座はIDを維持する差分更新とする（銀行明細・規則・会計残高の参照IDを壊さないため）。
        // 画面に無い項目（branch_number / deposit_source / freee_walletable_id）は既存値を残す。
        List<IssuerBankAccount> existingAccounts = listBankAccounts(profile.getLegalEntityId());
        Map<Long, IssuerBankAccount> existingById = new java.util.LinkedHashMap<>();
        for (IssuerBankAccount old : existingAccounts) {
            existingById.put(old.getId(), old);
        }
        java.util.Set<Long> retainedIds = new java.util.HashSet<>();
        boolean hasDefault = safeAccounts.stream().anyMatch(a -> Integer.valueOf(1).equals(a.getDefaultFlag()));
        for (int i = 0; i < safeAccounts.size(); i++) {
            IssuerBankAccount account = safeAccounts.get(i);
            int sortOrder = account.getSortOrder() == null ? i : account.getSortOrder();
            // 既定が1件も無ければ先頭を既定にする（振込先が決まらない状態を作らない）。
            int defaultFlag = Integer.valueOf(1).equals(account.getDefaultFlag()) || (!hasDefault && i == 0) ? 1 : 0;
            IssuerBankAccount existingAccount = account.getId() != null ? existingById.get(account.getId()) : null;
            if (existingAccount != null && retainedIds.add(existingAccount.getId())) {
                account.setId(existingAccount.getId());
                account.setLegalEntityId(profile.getLegalEntityId());
                account.setSortOrder(sortOrder);
                account.setDefaultFlag(defaultFlag);
                account.setBranchNumber(account.getBranchNumber() != null
                        ? account.getBranchNumber() : existingAccount.getBranchNumber());
                account.setDepositSource(account.getDepositSource() != null
                        ? account.getDepositSource() : existingAccount.getDepositSource());
                account.setFreeeWalletableId(account.getFreeeWalletableId() != null
                        ? account.getFreeeWalletableId() : existingAccount.getFreeeWalletableId());
                account.setDeletedFlag(0);
                issuerBankAccountMapper.updateById(account);
                if (masterHistoryRecorder != null && masterHistoryRecorder.isActive()) {
                    masterHistoryRecorder.issuerBankAccount(existingAccount,
                            issuerBankAccountMapper.selectById(account.getId()));
                }
            } else {
                account.setId(null);
                account.setLegalEntityId(profile.getLegalEntityId());
                account.setSortOrder(sortOrder);
                account.setDefaultFlag(defaultFlag);
                if (account.getDepositSource() == null) {
                    account.setDepositSource("FREEE");
                }
                issuerBankAccountMapper.insert(account);
                if (masterHistoryRecorder != null && masterHistoryRecorder.isActive()) {
                    masterHistoryRecorder.issuerBankAccount(null, account);
                }
            }
        }
        for (IssuerBankAccount old : existingAccounts) {
            if (!retainedIds.contains(old.getId())) {
                issuerBankAccountMapper.deleteById(old.getId());
                if (masterHistoryRecorder != null && masterHistoryRecorder.isActive()) {
                    masterHistoryRecorder.issuerBankAccount(old, null);
                }
            }
        }
        IssuerProfile savedProfile = issuerProfileMapper.selectById(profile.getId());
        if (masterHistoryRecorder != null && masterHistoryRecorder.isActive()) {
            masterHistoryRecorder.issuerProfile(existing, savedProfile);
        }
        return savedProfile;
    }

    /** ロゴ・角印の容量上限。帳票描画側（IssuerImageLoader）の読込上限と同値に揃える。 */
    static final int MAX_IMAGE_BYTES = 2 * 1024 * 1024;

    @Override
    public IssuerProfile uploadImage(Long legalEntityId, ImageKind kind,
                                     String originalName, String contentType, byte[] bytes) {
        IssuerProfile profile = requireProfile(legalEntityId);
        String extension = validateImage(originalName, contentType, bytes);
        com.ses.service.DocumentService documentService = requireDocumentService();
        String label = kind == ImageKind.LOGO ? "ロゴ" : "角印";
        com.ses.dto.document.DocumentRegisterRequest request =
                com.ses.dto.document.DocumentRegisterRequest.builder()
                        .legalEntityId(legalEntityId)
                        .documentType("ISSUER_IMAGE")
                        .title("発行法人" + label + "画像: " + profile.getLegalName())
                        .counterpartyType("INTERNAL")
                        .counterpartyNameSnapshot(profile.getLegalName())
                        .transactionDate(LocalDate.now())
                        .direction("INTERNAL")
                        .sourceType("MANUAL")
                        .businessKey("ISSUER_IMAGE:" + legalEntityId + ":" + kind.name()
                                + ":" + java.util.UUID.randomUUID())
                        .originalName("issuer-" + kind.name().toLowerCase(java.util.Locale.ROOT)
                                + "-" + legalEntityId + "." + extension)
                        .contentType("png".equals(extension) ? "image/png" : "image/jpeg")
                        .targetType("ISSUER_PROFILE")
                        .targetId(profile.getId())
                        .build();
        com.ses.entity.Document document;
        try (java.io.InputStream in = new java.io.ByteArrayInputStream(bytes)) {
            document = documentService.registerReceived(request, in);
        } catch (java.io.IOException e) {
            throw BusinessException.of(500, "error.issuerProfile.imageUploadFailed");
        }
        // 台帳登録は独立commitされるため、確定や参照更新（409等）が失敗したら
        // どこからも参照されない確定済み ISSUER_IMAGE を補償取消する
        // （BP注文書の項目12と同じ方式。PR #961 低2）。本メソッドは
        // transaction外のため、取消はその場で行ってよい。
        try {
            documentService.confirm(document.getId());
            return updateImageReference(profile, kind, document.getId());
        } catch (RuntimeException e) {
            compensateCancelDocument(documentService, document.getId());
            throw e;
        }
    }

    /** 独立commit済みの台帳文書を補償取消する。取消失敗は元の失敗を上書きせずログに残す。 */
    private void compensateCancelDocument(com.ses.service.DocumentService documentService,
                                          Long documentId) {
        if (documentId == null) {
            return;
        }
        try {
            documentService.cancelRegistration(documentId);
        } catch (RuntimeException e) {
            log.error("[発行法人画像] 孤児文書の補償取消に失敗しました（台帳に残存・要確認）: "
                    + "documentId={} error={}", documentId, e.getMessage());
        }
    }

    @Override
    public IssuerProfile deleteImage(Long legalEntityId, ImageKind kind) {
        IssuerProfile profile = requireProfile(legalEntityId);
        // 台帳の実体は消さない。発行済み帳票のsnapshotが旧版を参照し続けるため。
        return updateImageReference(profile, kind, null);
    }

    @Override
    public ImageContent imageContent(Long legalEntityId, ImageKind kind) {
        IssuerProfile profile = legalEntityId == null ? null : findProfile(legalEntityId);
        if (profile == null) {
            return null;
        }
        Long documentId = kind == ImageKind.LOGO
                ? profile.getLogoDocumentId() : profile.getSealDocumentId();
        if (documentId == null || documentServiceProvider == null) {
            return null;
        }
        com.ses.service.DocumentService documentService = documentServiceProvider.getIfAvailable();
        if (documentService == null) {
            return null;
        }
        byte[] bytes = IssuerImageLoader.loadOne(documentServiceProvider, documentId);
        if (bytes == null) {
            return null;
        }
        return new ImageContent(bytes, isPng(bytes) ? "image/png" : "image/jpeg");
    }

    private IssuerProfile requireProfile(Long legalEntityId) {
        IssuerProfile profile = legalEntityId == null ? null : findProfile(legalEntityId);
        if (profile == null) {
            throw BusinessException.of(400, "error.issuerProfile.profileNotRegistered");
        }
        return profile;
    }

    private com.ses.service.DocumentService requireDocumentService() {
        com.ses.service.DocumentService documentService = documentServiceProvider == null
                ? null : documentServiceProvider.getIfAvailable();
        if (documentService == null) {
            throw BusinessException.of(500, "error.issuerProfile.imageUploadFailed");
        }
        return documentService;
    }

    /** 画像参照だけを切り替える（口座・他項目は触らない）。版も進める。 */
    private IssuerProfile updateImageReference(IssuerProfile profile, ImageKind kind,
                                               Long documentId) {
        com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<IssuerProfile> update =
                new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<IssuerProfile>()
                        .eq("id", profile.getId())
                        .set(kind == ImageKind.LOGO ? "logo_document_id" : "seal_document_id",
                                documentId)
                        .setSql("profile_version = profile_version + 1")
                        .setSql("version = version + 1");
        if (issuerProfileMapper.update(null, update) == 0) {
            throw BusinessException.of(409, "error.issuerProfile.versionConflict");
        }
        return issuerProfileMapper.selectById(profile.getId());
    }

    /**
     * ロゴ・角印の形式・容量検証（#858項目3）。PNG/JPEGのみ・2MB以下。
     * 拡張子とContent-Typeの組に加え、実体を画像としてデコードできること
     * （マジックバイト・寸法上限を含む FileKind.PHOTO の検証）まで確認する。
     * 角印の透過にはPNGを推奨する（画面の案内文言）。
     *
     * @return 正規化した拡張子（png/jpg）
     */
    static String validateImage(String originalName, String contentType, byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            throw BusinessException.of(400, "error.issuerProfile.imageRequired");
        }
        if (bytes.length > MAX_IMAGE_BYTES) {
            throw BusinessException.of(400, "error.issuerProfile.imageTooLarge");
        }
        String extension = extensionOf(originalName);
        if (!com.ses.common.enums.FileKind.PHOTO.isExtensionAllowed(extension)
                || !com.ses.common.enums.FileKind.PHOTO.isContentTypeAllowed(extension, contentType)
                || !com.ses.common.enums.FileKind.PHOTO.isMagicBytesAllowed(extension, bytes)) {
            throw BusinessException.of(400, "error.issuerProfile.imageFormatInvalid");
        }
        return "jpeg".equals(extension) ? "jpg" : extension;
    }

    private static String extensionOf(String originalName) {
        if (!StringUtils.hasText(originalName)) {
            return null;
        }
        String name = originalName.trim();
        int dot = name.lastIndexOf('.');
        return dot < 0 || dot == name.length() - 1 ? null
                : name.substring(dot + 1).toLowerCase(java.util.Locale.ROOT);
    }

    private static boolean isPng(byte[] bytes) {
        return bytes.length >= 4
                && (bytes[0] & 0xFF) == 0x89 && bytes[1] == 'P'
                && bytes[2] == 'N' && bytes[3] == 'G';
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
