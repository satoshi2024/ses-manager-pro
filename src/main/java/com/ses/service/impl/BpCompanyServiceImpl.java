package com.ses.service.impl;

import com.ses.common.util.LikeEscape;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ses.common.constant.StatusConstants;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.BpCompanyNameNormalizer;
import com.ses.common.util.PageUtils;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.bpcompany.BpBankAccountDto;
import com.ses.dto.bpcompany.BpCompanyDto;
import com.ses.dto.bpcompany.BpCompanyReferenceCounts;
import com.ses.dto.bpcompany.BpDuplicateCandidateDto;
import com.ses.dto.bpcompany.BpTermsDto;
import com.ses.entity.BpBankAccount;
import com.ses.entity.BpCompany;
import com.ses.entity.BpTerms;
import com.ses.entity.SysUser;
import com.ses.mapper.BpBankAccountMapper;
import com.ses.mapper.BpCompanyMapper;
import com.ses.mapper.BpTermsMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.BpCompanyService;
import com.ses.service.BpTermsResolver;
import com.ses.service.security.DataScopeService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class BpCompanyServiceImpl extends ServiceImpl<BpCompanyMapper, BpCompany> implements BpCompanyService {

    private static final Map<String, Set<String>> ALLOWED_STATUS_TRANSITIONS = Map.of(
            "ACTIVE", Set.of("SUSPENDED", "INACTIVE"),
            "SUSPENDED", Set.of("ACTIVE", "INACTIVE"),
            "INACTIVE", Set.of("ACTIVE")
    );

    private final BpBankAccountMapper bankAccountMapper;
    private final BpTermsMapper termsMapper;
    private final BpTermsResolver termsResolver;
    private final SysUserMapper sysUserMapper;
    private final DataScopeService dataScopeService;

    @Value("${bp.bank-account-encryption-key:dev-only-change-this-bank-key}")
    private String bankAccountEncryptionKey;

    @Value("${spring.profiles.active:dev}")
    private String activeProfile;

    /** 帳簿に関わる変更前後の記録（#1579）。会計帳簿のスイッチが OFF なら何もしない。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.gl.GlBusinessMasterHistoryRecorder masterHistoryRecorder;

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    @EventListener(ApplicationReadyEvent.class)
    void validateBankKeyConfig() {
        if (activeProfile.contains("prod") && bankAccountEncryptionKey.startsWith("dev-only")) {
            throw new IllegalStateException("bp.bank-account-encryption-key must be configured in prod");
        }
    }

    @Override
    public Page<BpCompanyDto> searchBpCompanies(String keyword, String entityType, String status, long current, long size) {
        return searchBpCompanies(keyword, entityType, status, current, size, null);
    }

    @Override
    public Page<BpCompanyDto> searchBpCompaniesByIds(java.util.Collection<Long> ids, long current, long size) {
        if (ids == null || ids.isEmpty()) {
            return PageUtils.safePage(current, size);
        }
        return search(null, null, null, current, size, null, ids);
    }

    @Override
    public Page<BpCompanyDto> searchBpCompanies(String keyword, String entityType, String status, long current, long size,
                                                Long tenantId) {
        return search(keyword, entityType, status, current, size, tenantId, null);
    }

    private Page<BpCompanyDto> search(String keyword, String entityType, String status, long current, long size,
                                      Long tenantId, java.util.Collection<Long> ids) {
        Page<BpCompany> pageParam = PageUtils.safePage(current, size);
        LambdaQueryWrapper<BpCompany> wrapper = new LambdaQueryWrapper<>();
        if (tenantId != null) {
            // 取得上限（候補500件等）で自tenant分が打ち切られないようSQL側で絞る。
            wrapper.eq(BpCompany::getTenantId, tenantId);
        }

        if (ids != null) {
            wrapper.in(BpCompany::getId, ids);
        }
        if (StringUtils.hasText(keyword)) {
            wrapper.and(w -> w.like(BpCompany::getLegalName, LikeEscape.escape(keyword))
                    .or().like(BpCompany::getNameKana, LikeEscape.escape(keyword))
                    .or().like(BpCompany::getCorporateNumber, LikeEscape.escape(keyword))
                    .or().like(BpCompany::getInvoiceRegistrationNumber, LikeEscape.escape(keyword)));
        }
        if (StringUtils.hasText(entityType)) {
            wrapper.eq(BpCompany::getEntityType, entityType);
        }
        if (StringUtils.hasText(status)) {
            wrapper.eq(BpCompany::getStatus, status);
        }
        applySalesDataScope(wrapper);
        wrapper.orderByAsc(BpCompany::getId);

        Page<BpCompany> pageResult = this.page(pageParam, wrapper);

        // Sales user map for name resolution
        List<Long> userIds = pageResult.getRecords().stream()
                .map(BpCompany::getPrimarySalesUserId)
                .filter(Objects::nonNull)
                .distinct()
                .collect(Collectors.toList());

        Map<Long, String> userNameMap = userIds.isEmpty() ? Map.of() :
                sysUserMapper.selectBatchIds(userIds).stream()
                        .collect(Collectors.toMap(SysUser::getId, u -> u.getRealName() != null ? u.getRealName() : u.getUsername()));

        List<BpCompanyDto> dtoList = pageResult.getRecords().stream().map(c -> {
            BpCompanyDto dto = convertToDto(c);
            if (c.getPrimarySalesUserId() != null) {
                dto.setPrimarySalesUserName(userNameMap.get(c.getPrimarySalesUserId()));
            }
            return dto;
        }).collect(Collectors.toList());

        Page<BpCompanyDto> dtoPage = new Page<>(pageResult.getCurrent(), pageResult.getSize(), pageResult.getTotal());
        dtoPage.setRecords(dtoList);
        return dtoPage;
    }

    @Override
    public BpCompanyDto getBpCompanyDetail(Long id) {
        BpCompany entity = this.getById(id);
        if (entity == null) {
            throw new BusinessException(404, "BP会社が見つかりません: " + id);
        }
        assertInSalesDataScope(entity, "BP会社が見つかりません: " + id);
        BpCompanyDto dto = convertToDto(entity);
        if (entity.getPrimarySalesUserId() != null) {
            SysUser user = sysUserMapper.selectById(entity.getPrimarySalesUserId());
            if (user != null) {
                dto.setPrimarySalesUserName(user.getRealName() != null ? user.getRealName() : user.getUsername());
            }
        }
        return dto;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public BpCompany createBpCompany(BpCompany bpCompany) {
        if (bpCompany.getStatus() == null) {
            bpCompany.setStatus("ACTIVE");
        }
        if (bpCompany.getTenantId() == null) {
            bpCompany.setTenantId(1L);
        }
        validatePrimarySalesUser(bpCompany.getPrimarySalesUserId());
        validateNumberCheckDigits(bpCompany, null);
        if (bpCompany.getInvoiceRegDate() != null && bpCompany.getInvoiceCancelDate() != null
                && bpCompany.getInvoiceCancelDate().isBefore(bpCompany.getInvoiceRegDate())) {
            throw BusinessException.of(400, "error.bpCompany.validation.invoiceCancelBeforeReg");
        }
        // 基本契約名（#858 項目7）も空文字は NULL（未設定）へ倒す（顧客側 #826 と同じ）。
        bpCompany.setBasicContractName(StringUtils.hasText(bpCompany.getBasicContractName())
                ? bpCompany.getBasicContractName().trim() : null);
        if (isProvisional(bpCompany.getEntityType())) {
            // 仮BPは正規化名称で冪等生成するため、作成時から同期しておく。
            String normalized = BpCompanyNameNormalizer.normalize(bpCompany.getLegalName());
            bpCompany.setNormalizedName(normalized.isEmpty() ? null : normalized);
            assertNormalizedNameAvailable(bpCompany.getTenantId(), bpCompany.getNormalizedName(), null);
        }
        try {
            this.save(bpCompany);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw new BusinessException(409, "同じ正規化名称の仮BP会社が既に存在します");
        }
        if (masterHistoryRecorder != null && masterHistoryRecorder.isActive()) {
            masterHistoryRecorder.bpCompany(null, bpCompany);
        }
        return bpCompany;
    }

    @Override
    public List<BpDuplicateCandidateDto> findDuplicateCandidates(String legalName, String corporateNumber,
                                                                 String invoiceRegistrationNumber, Long excludeId) {
        String normalizedName = BpCompanyNameNormalizer.normalize(legalName);
        String corporate = normalizeNumberKey(corporateNumber);
        String invoice = normalizeNumberKey(invoiceRegistrationNumber);
        if (normalizedName.isEmpty() && corporate == null && invoice == null) {
            return List.of();
        }
        LambdaQueryWrapper<BpCompany> wrapper = new LambdaQueryWrapper<>();
        // 登録時と同じテナント（tenant_id=1）内だけで判定する
        wrapper.eq(BpCompany::getTenantId, 1L);
        if (excludeId != null) {
            wrapper.ne(BpCompany::getId, excludeId);
        }
        // 一覧・詳細と同じデータスコープを適用し、見えない会社の存在を漏らさない
        applySalesDataScope(wrapper);
        // 全件をメモリへ読み込まず、候補だけをSQLで絞る。
        // 法人番号・登録番号は既存索引（idx_bp_company_corporate_num / invoice_num）の
        // 完全一致、正規化名称は一意索引（uk_bp_company_normalized）の完全一致を使う。
        // 正規化名称は仮BP専用列で正式会社ではNULLのため、正式会社は legal_name へ
        // 法人格・空白除去と大文字化をSQL側でも適用して照合する（保存値の全角英数字は
        // この式では半角化できないため、その表記の正式会社は候補に上がらない）。
        // 番号は保存時の正規化前データ（全角・小文字）も拾えるよう表記ゆれを併せて渡す。
        wrapper.and(w -> {
            boolean started = false;
            if (!normalizedName.isEmpty()) {
                w.eq(BpCompany::getNormalizedName, normalizedName)
                        .or().apply(NORMALIZED_LEGAL_NAME_SQL + " = {0}", normalizedName);
                started = true;
            }
            if (corporate != null) {
                if (started) {
                    w.or();
                }
                w.in(BpCompany::getCorporateNumber, numberKeyVariants(corporate));
                started = true;
            }
            if (invoice != null) {
                if (started) {
                    w.or();
                }
                w.in(BpCompany::getInvoiceRegistrationNumber, numberKeyVariants(invoice));
            }
        });
        wrapper.select(BpCompany::getId, BpCompany::getLegalName, BpCompany::getNormalizedName,
                BpCompany::getCorporateNumber, BpCompany::getInvoiceRegistrationNumber,
                BpCompany::getStatus, BpCompany::getPrimarySalesUserId);
        wrapper.orderByAsc(BpCompany::getId);
        wrapper.last("LIMIT 100");
        return this.list(wrapper).stream()
                .map(c -> {
                    List<String> matchedBy = new java.util.ArrayList<>();
                    // SQL側は normalized_name 完全一致でも拾うため、matchedBy 判定にも
                    // 保存済み正規化名称を含める。含めないと、正式名称の再正規化結果が
                    // 保存値とずれる既存行（旧データ等）が真候補でも落とされる。
                    if (!normalizedName.isEmpty()
                            && (normalizedName.equals(c.getNormalizedName())
                                    || normalizedName.equals(
                                            BpCompanyNameNormalizer.normalize(c.getLegalName())))) {
                        matchedBy.add("NAME");
                    }
                    if (corporate != null && corporate.equals(normalizeNumberKey(c.getCorporateNumber()))) {
                        matchedBy.add("CORPORATE_NUMBER");
                    }
                    if (invoice != null && invoice.equals(normalizeNumberKey(c.getInvoiceRegistrationNumber()))) {
                        matchedBy.add("INVOICE_NUMBER");
                    }
                    return matchedBy.isEmpty() ? null : BpDuplicateCandidateDto.builder()
                            .id(c.getId())
                            .legalName(c.getLegalName())
                            .status(c.getStatus())
                            .matchedBy(matchedBy)
                            .build();
                })
                .filter(Objects::nonNull)
                .limit(20)
                .collect(Collectors.toList());
    }

    /** legal_name から法人格表記・空白を除き大文字化するSQL式（BpCompanyNameNormalizer の近似）。 */
    private static final String NORMALIZED_LEGAL_NAME_SQL =
            "UPPER(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(legal_name,"
                    + "'株式会社',''),'(株)',''),'（株）',''),'合同会社',''),'(同)',''),'（同）',''),"
                    + "'有限会社',''),'(有)',''),'（有）',''),' ',''),'　',''))";

    /** 正規化済み番号キーの保存表記ゆれ（小文字・全角）も完全一致で拾うための候補集合。 */
    private static java.util.Collection<String> numberKeyVariants(String normalizedKey) {
        java.util.Set<String> variants = new java.util.LinkedHashSet<>();
        variants.add(normalizedKey);
        variants.add(normalizedKey.toLowerCase(java.util.Locale.ROOT));
        variants.add(toFullWidth(normalizedKey));
        variants.add(toFullWidth(normalizedKey.toLowerCase(java.util.Locale.ROOT)));
        return variants;
    }

    private static String toFullWidth(String value) {
        StringBuilder sb = new StringBuilder(value.length());
        for (char ch : value.toCharArray()) {
            if (ch >= '!' && ch <= '~') {
                sb.append((char) (ch - '!' + '！'));
            } else if (ch == ' ') {
                sb.append('　');
            } else {
                sb.append(ch);
            }
        }
        return sb.toString();
    }

    private static String normalizeNumberKey(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        return java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFKC)
                .trim().toUpperCase(java.util.Locale.ROOT);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public BpCompany updateBpCompany(BpCompany bpCompany) {
        return updateBpCompany(bpCompany, Set.of());
    }

    /**
     * 法人番号と、法人の登録番号（T+法人番号）の検査用数字を確認する。個人事業者の登録番号は法人番号ではないため対象外。
     * 以前から登録済みの値は、変更しない限り他の項目の更新を妨げない。
     */
    private void validateNumberCheckDigits(BpCompany target, BpCompany existing) {
        String corporate = target.getCorporateNumber();
        if (StringUtils.hasText(corporate)
                && (existing == null || !corporate.equals(existing.getCorporateNumber()))
                && !com.ses.common.util.CorporateNumberUtils.isValid(corporate)) {
            throw BusinessException.of(400, "error.bpCompany.validation.corporateNumberCheckDigit");
        }
        String entityType = target.getEntityType() != null ? target.getEntityType()
                : existing == null ? null : existing.getEntityType();
        String invoice = target.getInvoiceRegistrationNumber();
        if ("CORPORATE".equals(entityType) && StringUtils.hasText(invoice)
                && (existing == null || !invoice.equals(existing.getInvoiceRegistrationNumber()))
                && !com.ses.common.util.CorporateNumberUtils.isValid(invoice.substring(1))) {
            throw BusinessException.of(400, "error.bpCompany.validation.invoiceRegistrationNumberCheckDigit");
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public BpCompany updateBpCompany(BpCompany bpCompany, Set<String> presentFields) {
        BpCompany existing = this.getById(bpCompany.getId());
        if (existing == null) {
            throw new BusinessException(404, "更新対象のBP会社が見つかりません");
        }
        // 詳細・一覧と同じ営業データ範囲。範囲外は存在自体を漏らさず404にする。
        assertInSalesDataScope(existing, "更新対象のBP会社が見つかりません");
        assertPrimarySalesUserChangeAllowed(existing, bpCompany,
                presentFields == null ? Set.of() : presentFields);
        if (bpCompany.getLegalName() != null && bpCompany.getLegalName().isBlank()) {
            throw new BusinessException(400, "正式名称は必須です");
        }
        if (bpCompany.getEntityType() != null && bpCompany.getEntityType().isBlank()) {
            throw new BusinessException(400, "区分は必須です");
        }
        if (bpCompany.getStatus() != null && !bpCompany.getStatus().equals(existing.getStatus())) {
            Set<String> allowedNext = ALLOWED_STATUS_TRANSITIONS.getOrDefault(existing.getStatus(), Set.of());
            if (!allowedNext.contains(bpCompany.getStatus())) {
                throw new BusinessException(400, "ステータス遷移が許可されていません: " + existing.getStatus() + " -> " + bpCompany.getStatus());
            }
        }
        validateNumberCheckDigits(bpCompany, existing);
        LocalDate effectiveRegDate = bpCompany.getInvoiceRegDate() != null ? bpCompany.getInvoiceRegDate()
                : (presentFields != null && presentFields.contains("invoiceRegDate") ? null : existing.getInvoiceRegDate());
        LocalDate effectiveCancelDate = bpCompany.getInvoiceCancelDate() != null ? bpCompany.getInvoiceCancelDate()
                : (presentFields != null && presentFields.contains("invoiceCancelDate") ? null : existing.getInvoiceCancelDate());
        if (effectiveRegDate != null && effectiveCancelDate != null && effectiveCancelDate.isBefore(effectiveRegDate)) {
            throw BusinessException.of(400, "error.bpCompany.validation.invoiceCancelBeforeReg");
        }
        // 取引停止への遷移は理由・期間・承認者を必須にする（#1142）。
        // 固定のダミー理由や期間なしの停止をAPI経由でも作らせない。
        if ("SUSPENDED".equals(bpCompany.getStatus()) && !"SUSPENDED".equals(existing.getStatus())) {
            if (!StringUtils.hasText(bpCompany.getSuspensionReason())) {
                throw BusinessException.of(400, "error.bpCompany.suspension.reasonRequired");
            }
            if (bpCompany.getSuspensionStartDate() == null || bpCompany.getSuspensionEndDate() == null) {
                throw BusinessException.of(400, "error.bpCompany.suspension.periodRequired");
            }
            if (bpCompany.getSuspensionEndDate().isBefore(bpCompany.getSuspensionStartDate())) {
                throw BusinessException.of(400, "error.bpCompany.suspension.periodInvalid");
            }
            if (bpCompany.getSuspensionApprovedBy() == null) {
                throw BusinessException.of(400, "error.bpCompany.suspension.approverRequired");
            }
        }
        boolean wasSuspended = "SUSPENDED".equals(existing.getStatus());
        boolean wasProvisional = isProvisional(existing.getEntityType());
        // existing は下で書き換えるため、変更前の値は別に読み直して持つ。
        BpCompany beforeUpdate = masterHistoryRecorder != null && masterHistoryRecorder.isActive()
                ? this.getById(existing.getId()) : null;
        applyNonNullFields(existing, bpCompany);
        // 仮BPの名称変更・仮BP化では正規化名称を同期する。同期しないと旧名称で
        // 冪等生成に一致し続け、新名称の仮BPが別に作られてしまう。
        boolean clearNormalizedName = false;
        if (isProvisional(existing.getEntityType())) {
            String normalized = BpCompanyNameNormalizer.normalize(existing.getLegalName());
            assertNormalizedNameAvailable(existing.getTenantId(),
                    normalized.isEmpty() ? null : normalized, existing.getId());
            existing.setNormalizedName(normalized.isEmpty() ? null : normalized);
            clearNormalizedName = normalized.isEmpty();
        }
        if (bpCompany.getVersion() == null) {
            throw new BusinessException(400, "楽観ロック用のversionが必要です");
        }
        existing.setVersion(bpCompany.getVersion());
        boolean updated;
        try {
            updated = this.updateById(existing);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw new BusinessException(409, "同じ正規化名称の仮BP会社が既に存在します");
        }
        if (!updated) {
            throw new BusinessException(409, "他のユーザーによって更新されました。画面を再読み込みしてください。");
        }
        // 取引停止から戻す（#314）ときは停止理由・期間・承認者を残さない。
        // applyNonNullFields は null を無視し update-strategy: not_null でも
        // NULL は書けないため、明示的に NULL 化する。
        if (wasSuspended && !"SUSPENDED".equals(existing.getStatus())) {
            this.update(new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<BpCompany>()
                    .eq(BpCompany::getId, existing.getId())
                    .set(BpCompany::getSuspensionReason, null)
                    .set(BpCompany::getSuspensionStartDate, null)
                    .set(BpCompany::getSuspensionEndDate, null)
                    .set(BpCompany::getSuspensionApprovedBy, null));
        }
        // 明示的に空で送信された任意項目だけを NULL クリアする（#315）。
        // 未送信項目は applyNonNullFields で既存値が保持されている。
        clearExplicitlyBlankFields(existing.getId(), bpCompany,
                presentFields == null ? Set.of() : presentFields);
        // 仮BPの正式化時は正規化名を外し、同名別法人の重複登録（R1.5警告・非block）を可能にする。
        // 正規化名称が空になる仮BPも、not_null戦略ではNULLを書けないため明示的に外す。
        if (clearNormalizedName
                || (wasProvisional
                && bpCompany.getEntityType() != null
                && !isProvisional(bpCompany.getEntityType()))) {
            this.update(new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<BpCompany>()
                    .eq(BpCompany::getId, existing.getId())
                    .set(BpCompany::getNormalizedName, null));
        }
        BpCompany updatedCompany = this.getById(bpCompany.getId());
        if (beforeUpdate != null) {
            masterHistoryRecorder.bpCompany(beforeUpdate, updatedCompany);
        }
        return updatedCompany;
    }

    /**
     * 出現記録があり値が空の任意項目を NULL 化する。
     * update-strategy: not_null では updateById で NULL を書けないため
     * LambdaUpdateWrapper で明示する（同一トランザクション内）。
     */
    private void clearExplicitlyBlankFields(Long id, BpCompany source, Set<String> presentFields) {
        com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<BpCompany> wrapper =
                new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<BpCompany>()
                        .eq(BpCompany::getId, id);
        boolean any = false;
        if (presentFields.contains("nameKana") && !StringUtils.hasText(source.getNameKana())) {
            wrapper.set(BpCompany::getNameKana, null); any = true;
        }
        if (presentFields.contains("corporateNumber") && !StringUtils.hasText(source.getCorporateNumber())) {
            wrapper.set(BpCompany::getCorporateNumber, null); any = true;
        }
        if (presentFields.contains("invoiceRegistrationNumber") && !StringUtils.hasText(source.getInvoiceRegistrationNumber())) {
            wrapper.set(BpCompany::getInvoiceRegistrationNumber, null); any = true;
        }
        if (presentFields.contains("invoiceRegDate") && source.getInvoiceRegDate() == null) {
            wrapper.set(BpCompany::getInvoiceRegDate, null); any = true;
        }
        if (presentFields.contains("invoiceCancelDate") && source.getInvoiceCancelDate() == null) {
            wrapper.set(BpCompany::getInvoiceCancelDate, null); any = true;
        }
        if (presentFields.contains("capitalBand") && !StringUtils.hasText(source.getCapitalBand())) {
            wrapper.set(BpCompany::getCapitalBand, null); any = true;
        }
        if (presentFields.contains("employeeBand") && !StringUtils.hasText(source.getEmployeeBand())) {
            wrapper.set(BpCompany::getEmployeeBand, null); any = true;
        }
        if (presentFields.contains("address") && !StringUtils.hasText(source.getAddress())) {
            wrapper.set(BpCompany::getAddress, null); any = true;
        }
        if (presentFields.contains("representative") && !StringUtils.hasText(source.getRepresentative())) {
            wrapper.set(BpCompany::getRepresentative, null); any = true;
        }
        if (presentFields.contains("primarySalesUserId") && source.getPrimarySalesUserId() == null) {
            wrapper.set(BpCompany::getPrimarySalesUserId, null); any = true;
        }
        if (presentFields.contains("basicContractName") && !StringUtils.hasText(source.getBasicContractName())) {
            wrapper.set(BpCompany::getBasicContractName, null); any = true;
        }
        if (presentFields.contains("basicContractDate") && source.getBasicContractDate() == null) {
            wrapper.set(BpCompany::getBasicContractDate, null); any = true;
        }
        if (any) {
            this.update(wrapper);
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateComplianceApplicability(Long id, String applicability, String note, Long operatorUserId) {
        // 適用区分は既知の3値（または未確認=null/空）だけ。長文・未知値を
        // VARCHAR(50)超過の500や不正値の保存にしない（#1445）。
        String normalizedApplicability = applicability == null || applicability.isBlank()
                ? null : applicability.trim();
        if (normalizedApplicability != null && !java.util.Set.of(
                "FREELANCE_ACT", "SUBCOMMITTEE_ACT", "EXEMPT").contains(normalizedApplicability)) {
            throw BusinessException.of(400, "error.bpCompany.validation.complianceApplicabilityInvalid");
        }
        BpCompany existing = this.getById(id);
        if (existing == null) {
            throw new BusinessException(404, "対象BP会社が見つかりません");
        }
        // 未確認（null）・メモ空欄への戻しも保存できるよう、null を明示する
        // LambdaUpdateWrapper で書く（updateById は not_null 戦略で null を書けない）。
        // version 条件＋加算で並行更新は409にする。
        LocalDateTime checkedAt = LocalDateTime.now();
        com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<BpCompany> wrapper =
                new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<BpCompany>()
                        .eq(BpCompany::getId, id);
        if (existing.getVersion() == null) {
            wrapper.isNull(BpCompany::getVersion);
        } else {
            wrapper.eq(BpCompany::getVersion, existing.getVersion());
        }
        wrapper.set(BpCompany::getComplianceApplicability, normalizedApplicability)
                .set(BpCompany::getApplicabilityNote, note)
                .set(BpCompany::getApplicabilityCheckedBy, operatorUserId)
                .set(BpCompany::getApplicabilityCheckedAt, checkedAt)
                .set(BpCompany::getUpdatedAt, checkedAt)
                .set(BpCompany::getVersion,
                        existing.getVersion() == null ? 1 : existing.getVersion() + 1);
        if (!this.update(wrapper)) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public BpBankAccountDto addBankAccount(Long bpCompanyId, String bankName, String branchName, String accountType, String accountNumber, String accountHolder, LocalDate validFrom, LocalDate validTo) {
        assertBpCompanyInSalesDataScope(bpCompanyId);
        // 画面/API以外の呼び出しでもDB列長超過で500にしない（#569）。項目名入りのkeyで400を返す。
        if (!StringUtils.hasText(accountNumber)) {
            throw BusinessException.of(400, "error.bpCompany.bankAccount.accountNumberRequired");
        }
        requireBankAccountLength(bankName, 100, "error.bpCompany.bankAccount.bankNameTooLong");
        requireBankAccountLength(branchName, 100, "error.bpCompany.bankAccount.branchNameTooLong");
        requireBankAccountLength(accountHolder, 100, "error.bpCompany.bankAccount.accountHolderTooLong");
        requireBankAccountLength(accountNumber, 100, "error.bpCompany.bankAccount.accountNumberTooLong");
        String normalizedAccountType = StringUtils.hasText(accountType) ? accountType.trim() : "ORDINARY";
        if (!"ORDINARY".equals(normalizedAccountType) && !"CURRENT".equals(normalizedAccountType)) {
            throw BusinessException.of(400, "error.bpCompany.bankAccount.accountTypeInvalid");
        }
        if (validFrom != null && validTo != null && validFrom.isAfter(validTo)) {
            throw BusinessException.of(400, "error.bpCompany.bankAccount.validPeriodInvalid");
        }
        String lastFour = accountNumber.length() >= 4 ? accountNumber.substring(accountNumber.length() - 4) : "";
        String masked = "****" + lastFour;
        String encrypted = encryptAccountNumber(accountNumber);

        BpBankAccount bankAccount = BpBankAccount.builder()
                .tenantId(1L)
                .bpCompanyId(bpCompanyId)
                .bankName(bankName)
                .branchName(branchName)
                .accountType(normalizedAccountType)
                .encryptedAccountNumber(encrypted)
                .accountHolder(accountHolder)
                .maskedLabel(masked)
                .validFrom(validFrom != null ? validFrom : LocalDate.now())
                .validTo(validTo)
                .approvalStatus("PENDING")
                .registeredBy(internalUserId())
                .build();

        bankAccountMapper.insert(bankAccount);
        if (masterHistoryRecorder != null && masterHistoryRecorder.isActive()) {
            masterHistoryRecorder.bpBankAccount(null, bankAccount);
        }
        return convertToBankDto(bankAccount);
    }

    /** 社内の利用者ID。外注先ポータルの利用者は社内の利用者ではないため null（#1630）。 */
    private static Long internalUserId() {
        var authentication = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        return authentication == null
                || authentication.getPrincipal() instanceof com.ses.portal.PortalLoginUser
                ? null : com.ses.common.util.SecurityUtils.currentUserId();
    }

    private static void requireBankAccountLength(String value, int max, String messageKey) {
        if (value != null && value.length() > max) {
            throw BusinessException.of(400, messageKey);
        }
    }

    @Override
    public List<BpBankAccountDto> getBankAccounts(Long bpCompanyId) {
        assertBpCompanyInSalesDataScope(bpCompanyId);
        LambdaQueryWrapper<BpBankAccount> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(BpBankAccount::getBpCompanyId, bpCompanyId)
                .orderByDesc(BpBankAccount::getId);
        return bankAccountMapper.selectList(wrapper).stream()
                .map(this::convertToBankDto)
                .collect(Collectors.toList());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateBankAccountApproval(Long bankAccountId, String approvalStatus, Long operatorUserId) {
        String nextStatus = "APPROVED".equalsIgnoreCase(approvalStatus) ? "APPROVED" : "REJECTED";
        BpBankAccount target = bankAccountMapper.selectById(bankAccountId);
        // 振込先の誤りと不正を防ぐため、登録した本人の承認は断る（#1630）。却下（取りやめ）は本人でもできる。
        if ("APPROVED".equals(nextStatus) && target != null && target.getRegisteredBy() != null
                && "PENDING".equals(target.getApprovalStatus())
                && target.getRegisteredBy().equals(operatorUserId)) {
            throw BusinessException.of(403, "error.bpCompany.bankAccount.selfApproval");
        }
        int updated = bankAccountMapper.update(null,
                new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<BpBankAccount>()
                        .eq(BpBankAccount::getId, bankAccountId)
                        .eq(BpBankAccount::getApprovalStatus, "PENDING")
                        .set(BpBankAccount::getApprovalStatus, nextStatus)
                        .set(BpBankAccount::getApprovedBy, operatorUserId)
                        .set(BpBankAccount::getApprovedAt, LocalDateTime.now()));
        if (updated == 0) {
            throw new BusinessException(409, "口座は申請中状態でないため承認/却下できません");
        }
        if ("APPROVED".equals(nextStatus) && target != null && target.getBpCompanyId() != null
                && target.getValidFrom() != null) {
            // 新しい口座の承認で、前の承認済み口座を終わらせる（#1201）。
            // 終わりは新しい口座の有効開始日の前日。既にそれより前に終わっている
            // 口座（履歴）は触らない。却下では前の口座をそのまま残す。
            LocalDate previousValidTo = target.getValidFrom().minusDays(1);
            List<BpBankAccount> replaced = masterHistoryRecorder != null && masterHistoryRecorder.isActive()
                    ? bankAccountMapper.selectList(new LambdaQueryWrapper<BpBankAccount>()
                            .eq(BpBankAccount::getBpCompanyId, target.getBpCompanyId())
                            .eq(BpBankAccount::getApprovalStatus, "APPROVED")
                            .ne(BpBankAccount::getId, bankAccountId)
                            .and(w -> w.isNull(BpBankAccount::getValidTo)
                                    .or().ge(BpBankAccount::getValidTo, target.getValidFrom())))
                    : List.of();
            bankAccountMapper.update(null,
                    new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<BpBankAccount>()
                            .eq(BpBankAccount::getBpCompanyId, target.getBpCompanyId())
                            .eq(BpBankAccount::getApprovalStatus, "APPROVED")
                            .ne(BpBankAccount::getId, bankAccountId)
                            .and(w -> w.isNull(BpBankAccount::getValidTo)
                                    .or().ge(BpBankAccount::getValidTo, target.getValidFrom()))
                            .set(BpBankAccount::getValidTo, previousValidTo));
            for (BpBankAccount old : replaced) {
                masterHistoryRecorder.bpBankAccount(old, bankAccountMapper.selectById(old.getId()));
            }
        }
        if (target != null && masterHistoryRecorder != null && masterHistoryRecorder.isActive()) {
            masterHistoryRecorder.bpBankAccount(target, bankAccountMapper.selectById(bankAccountId));
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public BpTerms addTerms(Long bpCompanyId, BpTerms terms) {
        assertBpCompanyInSalesDataScope(bpCompanyId);
        validateTerms(terms);
        terms.setTenantId(1L);
        terms.setBpCompanyId(bpCompanyId);
        if (terms.getEffectiveFrom() == null) {
            terms.setEffectiveFrom(LocalDate.now());
        }
        if (terms.getEffectiveTo() != null && terms.getEffectiveFrom().isAfter(terms.getEffectiveTo())) {
            throw BusinessException.of(400, "error.bpTerms.validation.periodInvalid");
        }
        LambdaQueryWrapper<BpTerms> overlapWrapper = new LambdaQueryWrapper<>();
        overlapWrapper.eq(BpTerms::getBpCompanyId, bpCompanyId);
        if (terms.getEffectiveTo() != null) {
            overlapWrapper.le(BpTerms::getEffectiveFrom, terms.getEffectiveTo());
        }
        overlapWrapper.and(w -> w.isNull(BpTerms::getEffectiveTo).or().ge(BpTerms::getEffectiveTo, terms.getEffectiveFrom()));
        List<BpTerms> overlapping = termsMapper.selectList(overlapWrapper);
        // 変更の通常経路（#1658）: 無期限の現行条件だけが重なり、新条件がその開始日より
        // 後に始まる場合は、現行条件を新条件の開始日の前日で終わらせて履歴を残す。
        // 開始日が同じ無期限条件は、その日の登録ミスの修正として同じ行を書き換える
        // （前日で閉じると開始日より前に終わってしまうため）。
        // それ以外の重なり（期間付き条件との衝突・遡及）は従来どおり409。
        BpTerms superseded = null;
        BpTerms sameDayCurrent = null;
        if (overlapping.size() == 1) {
            BpTerms current = overlapping.get(0);
            if (current.getEffectiveTo() == null && current.getEffectiveFrom() != null
                    && terms.getEffectiveFrom().isAfter(current.getEffectiveFrom())) {
                superseded = current;
            } else if (current.getEffectiveTo() == null
                    && terms.getEffectiveFrom().equals(current.getEffectiveFrom())) {
                sameDayCurrent = current;
            }
        }
        if (!overlapping.isEmpty() && superseded == null && sameDayCurrent == null) {
            throw BusinessException.of(409, "error.bpTerms.validation.periodOverlap");
        }
        if (sameDayCurrent != null) {
            inheritUnsetTermsFields(terms, sameDayCurrent);
            sameDayCurrent.setEffectiveTo(terms.getEffectiveTo());
            sameDayCurrent.setClosingDay(terms.getClosingDay());
            sameDayCurrent.setPaymentMonthOffset(terms.getPaymentMonthOffset());
            sameDayCurrent.setPaymentDay(terms.getPaymentDay());
            sameDayCurrent.setFeeBearer(terms.getFeeBearer());
            sameDayCurrent.setPaymentMethod(terms.getPaymentMethod());
            sameDayCurrent.setFeeBearerExceptionReason(terms.getFeeBearerExceptionReason());
            sameDayCurrent.setFeeBearerApprovedBy(terms.getFeeBearerApprovedBy());
            sameDayCurrent.setFeeBearerApprovedAt(terms.getFeeBearerApprovedAt());
            sameDayCurrent.setMaxPaymentDays(terms.getMaxPaymentDays());
            // 負担区分の変更で例外理由・承認者・承認日時を外す場合、updateById は
            // not_null 戦略で null を書けず旧承認が残るため、3列を含む全項目を
            // LambdaUpdateWrapper で明示する。version 条件＋加算で並行更新は409。
            int updated = termsMapper.update(null, termsUpdateWrapper(sameDayCurrent)
                    .set(BpTerms::getEffectiveTo, sameDayCurrent.getEffectiveTo())
                    .set(BpTerms::getClosingDay, sameDayCurrent.getClosingDay())
                    .set(BpTerms::getPaymentMonthOffset, sameDayCurrent.getPaymentMonthOffset())
                    .set(BpTerms::getPaymentDay, sameDayCurrent.getPaymentDay())
                    .set(BpTerms::getFeeBearer, sameDayCurrent.getFeeBearer())
                    .set(BpTerms::getPaymentMethod, sameDayCurrent.getPaymentMethod())
                    .set(BpTerms::getFeeBearerExceptionReason, sameDayCurrent.getFeeBearerExceptionReason())
                    .set(BpTerms::getFeeBearerApprovedBy, sameDayCurrent.getFeeBearerApprovedBy())
                    .set(BpTerms::getFeeBearerApprovedAt, sameDayCurrent.getFeeBearerApprovedAt())
                    .set(BpTerms::getMaxPaymentDays, sameDayCurrent.getMaxPaymentDays()));
            if (updated == 0) {
                throw BusinessException.of(409, "error.common.optimisticLock");
            }
            sameDayCurrent.setVersion(nextTermsVersion(sameDayCurrent));
            return sameDayCurrent;
        }
        if (superseded != null) {
            // 画面に無い項目（支払期限日数・手数料負担の例外理由と承認）は現行条件から
            // 引き継ぐ。引き継がないと締め日だけの変更でDB既定値へ戻ってしまう。
            inheritUnsetTermsFields(terms, superseded);
            superseded.setEffectiveTo(terms.getEffectiveFrom().minusDays(1));
            // 0件（並行更新・削除）で新条件だけ登録すると期間が重なるため409にする。
            int updated = termsMapper.update(null, termsUpdateWrapper(superseded)
                    .set(BpTerms::getEffectiveTo, superseded.getEffectiveTo()));
            if (updated == 0) {
                throw BusinessException.of(409, "error.common.optimisticLock");
            }
            superseded.setVersion(nextTermsVersion(superseded));
        }
        termsMapper.insert(terms);
        return terms;
    }

    /**
     * 取引条件の更新用Wrapper（#1658）。id＋version条件で並行更新を検出し、
     * version加算と更新日時を明示する。nullクリア対象列は呼び出し側で set する。
     */
    private static com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<BpTerms>
            termsUpdateWrapper(BpTerms current) {
        com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<BpTerms> wrapper =
                new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<BpTerms>()
                        .eq(BpTerms::getId, current.getId());
        if (current.getVersion() == null) {
            wrapper.isNull(BpTerms::getVersion);
        } else {
            wrapper.eq(BpTerms::getVersion, current.getVersion());
        }
        return wrapper.set(BpTerms::getUpdatedAt, LocalDateTime.now())
                .set(BpTerms::getVersion, nextTermsVersion(current));
    }

    private static int nextTermsVersion(BpTerms current) {
        return current.getVersion() == null ? 1 : current.getVersion() + 1;
    }

    /** 新条件で未指定の項目を現行条件から引き継ぐ（#1658）。 */
    private static void inheritUnsetTermsFields(BpTerms terms, BpTerms current) {
        if (terms.getClosingDay() == null) terms.setClosingDay(current.getClosingDay());
        if (terms.getPaymentMonthOffset() == null) terms.setPaymentMonthOffset(current.getPaymentMonthOffset());
        if (terms.getPaymentDay() == null) terms.setPaymentDay(current.getPaymentDay());
        if (terms.getPaymentMethod() == null) terms.setPaymentMethod(current.getPaymentMethod());
        if (terms.getMaxPaymentDays() == null) terms.setMaxPaymentDays(current.getMaxPaymentDays());
        boolean bearerUnchanged = terms.getFeeBearer() == null
                || terms.getFeeBearer().equalsIgnoreCase(current.getFeeBearer());
        if (terms.getFeeBearer() == null) terms.setFeeBearer(current.getFeeBearer());
        if (bearerUnchanged && terms.getFeeBearerExceptionReason() == null) {
            // 負担区分が同じで例外理由も未指定なら、承認記録ごと引き継ぐ。
            terms.setFeeBearerExceptionReason(current.getFeeBearerExceptionReason());
            terms.setFeeBearerApprovedBy(current.getFeeBearerApprovedBy());
            terms.setFeeBearerApprovedAt(current.getFeeBearerApprovedAt());
        }
        // 負担区分の変更・例外理由の明示指定では承認を引き継がない（再承認が必要）。
    }

    /**
     * 取引条件の値域検証（#1658）。画面・APIのどちらから来ても、支払期日を計算できない
     * 値や未知の負担区分を保存しない。未指定（null）はDB既定値に委ねる従来動作を保つ。
     */
    private static void validateTerms(BpTerms terms) {
        if (terms == null) {
            throw BusinessException.of(400, "error.bpTerms.validation.required");
        }
        if (terms.getClosingDay() != null && (terms.getClosingDay() < 1 || terms.getClosingDay() > 31)) {
            throw BusinessException.of(400, "error.bpTerms.validation.closingDayInvalid");
        }
        if (terms.getPaymentDay() != null && (terms.getPaymentDay() < 1 || terms.getPaymentDay() > 31)) {
            throw BusinessException.of(400, "error.bpTerms.validation.paymentDayInvalid");
        }
        if (terms.getPaymentMonthOffset() != null
                && (terms.getPaymentMonthOffset() < 0 || terms.getPaymentMonthOffset() > 12)) {
            throw BusinessException.of(400, "error.bpTerms.validation.paymentMonthOffsetInvalid");
        }
        if (terms.getFeeBearer() != null) {
            String feeBearer = terms.getFeeBearer().trim().toUpperCase(java.util.Locale.ROOT);
            if (!"PAYEE".equals(feeBearer) && !"PAYER".equals(feeBearer)) {
                throw BusinessException.of(400, "error.bpTerms.validation.feeBearerInvalid");
            }
            terms.setFeeBearer(feeBearer);
        }
        if (terms.getPaymentMethod() != null) {
            String paymentMethod = terms.getPaymentMethod().trim().toUpperCase(java.util.Locale.ROOT);
            if (!"BANK_TRANSFER".equals(paymentMethod)) {
                throw BusinessException.of(400, "error.bpTerms.validation.paymentMethodInvalid");
            }
            terms.setPaymentMethod(paymentMethod);
        }
        if (terms.getMaxPaymentDays() != null
                && (terms.getMaxPaymentDays() < 1 || terms.getMaxPaymentDays() > 365)) {
            throw BusinessException.of(400, "error.bpTerms.validation.maxPaymentDaysInvalid");
        }
        if (terms.getFeeBearerExceptionReason() != null
                && terms.getFeeBearerExceptionReason().length() > 500) {
            throw BusinessException.of(400, "error.bpTerms.validation.feeBearerExceptionReasonTooLong");
        }
    }

    @Override
    public BpTermsDto getActiveTermsAsOf(Long bpCompanyId, LocalDate targetDate) {
        assertBpCompanyInSalesDataScope(bpCompanyId);
        BpTerms terms = termsResolver.resolveTermsAsOf(bpCompanyId, targetDate);
        if (terms == null) {
            return null;
        }
        return BpTermsDto.builder()
                .id(terms.getId())
                .bpCompanyId(terms.getBpCompanyId())
                .effectiveFrom(terms.getEffectiveFrom())
                .effectiveTo(terms.getEffectiveTo())
                .closingDay(terms.getClosingDay())
                .paymentMonthOffset(terms.getPaymentMonthOffset())
                .paymentDay(terms.getPaymentDay())
                .feeBearer(terms.getFeeBearer())
                .paymentMethod(terms.getPaymentMethod())
                .maxPaymentDays(terms.getMaxPaymentDays())
                .version(terms.getVersion())
                .build();
    }

    private static boolean isProvisional(String entityType) {
        return "PROVISIONAL".equalsIgnoreCase(entityType);
    }

    /** 営業データ範囲が有効なとき、担当外のBP会社を404として扱う（詳細と同じ判定）。 */
    private void assertInSalesDataScope(BpCompany entity, String notFoundMessage) {
        if (!dataScopeService.isSalesDataScoped()) {
            return;
        }
        Long currentUserId = SecurityUtils.currentUserId();
        if (currentUserId == null || !Objects.equals(entity.getPrimarySalesUserId(), currentUserId)) {
            throw new BusinessException(404, notFoundMessage);
        }
    }

    /** 子リソース用。存在確認は常に行い、範囲制限時は担当外も404にする。 */
    private void assertBpCompanyInSalesDataScope(Long bpCompanyId) {
        requireAccessibleBpCompany(bpCompanyId);
    }

    /** 参照の件数と、理由に出す名前の対応（出す順）。 */
    private static final Map<String, java.util.function.ToLongFunction<BpCompanyReferenceCounts>> DELETE_BLOCKERS;

    static {
        Map<String, java.util.function.ToLongFunction<BpCompanyReferenceCounts>> blockers = new java.util.LinkedHashMap<>();
        blockers.put("bpCompany.delete.ref.affiliations", BpCompanyReferenceCounts::getAffiliations);
        blockers.put("bpCompany.delete.ref.availabilities", BpCompanyReferenceCounts::getAvailabilities);
        blockers.put("bpCompany.delete.ref.orders", BpCompanyReferenceCounts::getOrders);
        blockers.put("bpCompany.delete.ref.payments", BpCompanyReferenceCounts::getPayments);
        blockers.put("bpCompany.delete.ref.evaluations", BpCompanyReferenceCounts::getEvaluations);
        blockers.put("bpCompany.delete.ref.negotiations", BpCompanyReferenceCounts::getNegotiations);
        blockers.put("bpCompany.delete.ref.portalOrganizations", BpCompanyReferenceCounts::getPortalOrganizations);
        DELETE_BLOCKERS = java.util.Collections.unmodifiableMap(blockers);
    }

    /**
     * 取引の記録が無いBP会社だけを論理削除する（#1753）。要員・注文書・支払などが参照している会社は、
     * 記録の相手先が分からなくなるため削除せず、どの記録が何件あるかを返す。
     * 取引条件・担当者・銀行口座は会社に付く情報なので、あっても削除を妨げない。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteUnreferenced(Long id) {
        BpCompany company = requireAccessibleBpCompany(id);
        BpCompanyReferenceCounts counts = baseMapper.countReferences(id);
        String reasons = DELETE_BLOCKERS.entrySet().stream()
                .filter(entry -> entry.getValue().applyAsLong(counts) > 0)
                .map(entry -> com.ses.common.util.MessageUtils.getMessage(entry.getKey(),
                        entry.getValue().applyAsLong(counts)))
                .collect(Collectors.joining(" / "));
        if (!reasons.isEmpty()) {
            throw BusinessException.of(400, "error.bpCompany.deleteHasReferences", reasons);
        }
        if (baseMapper.deleteReleasingName(id, company.getVersion()) != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        if (masterHistoryRecorder != null && masterHistoryRecorder.isActive()) {
            masterHistoryRecorder.bpCompany(company, null);
        }
    }

    @Override
    public BpCompany requireAccessibleBpCompany(Long bpCompanyId) {
        BpCompany entity = bpCompanyId == null ? null : this.getById(bpCompanyId);
        if (entity == null) {
            throw new BusinessException(404, "BP会社が見つかりません: " + bpCompanyId);
        }
        assertInSalesDataScope(entity, "BP会社が見つかりません: " + bpCompanyId);
        return entity;
    }

    /**
     * 担当営業の変更は管理者のみとし、変更先は有効な営業ユーザーに限る。
     * 未送信・同値の再送は変更として扱わない（ステータス更新が現在値を
     * そのまま渡す経路を壊さないため）。
     */
    private void assertPrimarySalesUserChangeAllowed(BpCompany existing, BpCompany source,
                                                     Set<String> presentFields) {
        Long effective = presentFields.contains("primarySalesUserId")
                ? source.getPrimarySalesUserId()
                : (source.getPrimarySalesUserId() != null
                        ? source.getPrimarySalesUserId() : existing.getPrimarySalesUserId());
        if (Objects.equals(effective, existing.getPrimarySalesUserId())) {
            return;
        }
        if (!StatusConstants.ROLE_ADMIN.equals(SecurityUtils.currentRole())) {
            throw new BusinessException(403, "担当営業の変更は管理者のみ実行できます");
        }
        validatePrimarySalesUser(effective);
    }

    /** 担当営業は有効な営業ユーザーだけを許可する（要員担当営業の割当と同じ判定）。 */
    private void validatePrimarySalesUser(Long primarySalesUserId) {
        if (primarySalesUserId == null) {
            return;
        }
        SysUser user = sysUserMapper.selectById(primarySalesUserId);
        if (user == null || !StatusConstants.ROLE_SALES.equals(user.getRole())
                || user.getStatus() == null || user.getStatus() != 1) {
            throw new BusinessException(400, "担当営業は有効な営業ユーザーを指定してください");
        }
    }

    /** 正規化名称の一意制約（tenant_id, normalized_name）に当たる仮BPが無いか確認する。 */
    private void assertNormalizedNameAvailable(Long tenantId, String normalizedName, Long excludeId) {
        if (normalizedName == null) {
            return;
        }
        LambdaQueryWrapper<BpCompany> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(BpCompany::getTenantId, tenantId == null ? 1L : tenantId)
                .eq(BpCompany::getNormalizedName, normalizedName);
        if (excludeId != null) {
            wrapper.ne(BpCompany::getId, excludeId);
        }
        if (this.count(wrapper) > 0) {
            throw new BusinessException(409, "同じ正規化名称の仮BP会社が既に存在します");
        }
    }

    private void applySalesDataScope(LambdaQueryWrapper<BpCompany> wrapper) {
        if (!dataScopeService.isSalesDataScoped()) {
            return;
        }
        Long currentUserId = SecurityUtils.currentUserId();
        if (currentUserId == null) {
            // 許可集合が空のときはDB側で0件にする（空集合＝全件に化けない）。
            wrapper.eq(BpCompany::getId, -1L);
        } else {
            wrapper.eq(BpCompany::getPrimarySalesUserId, currentUserId);
        }
    }

    private void applyNonNullFields(BpCompany target, BpCompany source) {
        if (source.getLegalName() != null) target.setLegalName(source.getLegalName());
        if (source.getNameKana() != null) target.setNameKana(source.getNameKana());
        if (source.getEntityType() != null) target.setEntityType(source.getEntityType());
        if (source.getCorporateNumber() != null) target.setCorporateNumber(source.getCorporateNumber());
        if (source.getInvoiceRegistrationNumber() != null) target.setInvoiceRegistrationNumber(source.getInvoiceRegistrationNumber());
        if (source.getInvoiceRegDate() != null) target.setInvoiceRegDate(source.getInvoiceRegDate());
        if (source.getInvoiceCancelDate() != null) target.setInvoiceCancelDate(source.getInvoiceCancelDate());
        if (source.getCapitalBand() != null) target.setCapitalBand(source.getCapitalBand());
        if (source.getEmployeeBand() != null) target.setEmployeeBand(source.getEmployeeBand());
        if (source.getAddress() != null) target.setAddress(source.getAddress());
        if (source.getRepresentative() != null) target.setRepresentative(source.getRepresentative());
        if (source.getStatus() != null) target.setStatus(source.getStatus());
        if (source.getSuspensionReason() != null) target.setSuspensionReason(source.getSuspensionReason());
        if (source.getSuspensionStartDate() != null) target.setSuspensionStartDate(source.getSuspensionStartDate());
        if (source.getSuspensionEndDate() != null) target.setSuspensionEndDate(source.getSuspensionEndDate());
        if (source.getSuspensionApprovedBy() != null) target.setSuspensionApprovedBy(source.getSuspensionApprovedBy());
        if (source.getRating() != null) target.setRating(source.getRating());
        if (source.getPrimarySalesUserId() != null) target.setPrimarySalesUserId(source.getPrimarySalesUserId());
        if (source.getBasicContractName() != null) target.setBasicContractName(source.getBasicContractName());
        if (source.getBasicContractDate() != null) target.setBasicContractDate(source.getBasicContractDate());
        // applicabilityNote は管理者専用の法適用判定APIでのみ更新する（確認者・確認日時を残すため）。
    }

    private String encryptAccountNumber(String plain) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            byte[] iv = new byte[12];
            SECURE_RANDOM.nextBytes(iv);
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(
                    java.util.Arrays.copyOf(bankAccountEncryptionKey.getBytes(StandardCharsets.UTF_8), 32), "AES"),
                    new GCMParameterSpec(128, iv));
            byte[] encrypted = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] combined = new byte[iv.length + encrypted.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(encrypted, 0, combined, iv.length, encrypted.length);
            return Base64.getEncoder().encodeToString(combined);
        } catch (Exception e) {
            throw new BusinessException(500, "口座番号の暗号化に失敗しました");
        }
    }

    private BpCompanyDto convertToDto(BpCompany c) {
        return BpCompanyDto.builder()
                .id(c.getId())
                .tenantId(c.getTenantId())
                .legalName(c.getLegalName())
                .nameKana(c.getNameKana())
                .entityType(c.getEntityType())
                .corporateNumber(c.getCorporateNumber())
                .invoiceRegistrationNumber(c.getInvoiceRegistrationNumber())
                .invoiceRegDate(c.getInvoiceRegDate())
                .invoiceCancelDate(c.getInvoiceCancelDate())
                .capitalBand(c.getCapitalBand())
                .employeeBand(c.getEmployeeBand())
                .address(c.getAddress())
                .representative(c.getRepresentative())
                .status(c.getStatus())
                .rating(c.getRating())
                .primarySalesUserId(c.getPrimarySalesUserId())
                .complianceApplicability(c.getComplianceApplicability())
                .applicabilityCheckedBy(c.getApplicabilityCheckedBy())
                .applicabilityCheckedAt(c.getApplicabilityCheckedAt())
                .applicabilityNote(c.getApplicabilityNote())
                .basicContractName(c.getBasicContractName())
                .basicContractDate(c.getBasicContractDate())
                .version(c.getVersion())
                .createdAt(c.getCreatedAt())
                .updatedAt(c.getUpdatedAt())
                .build();
    }

    private BpBankAccountDto convertToBankDto(BpBankAccount b) {
        return BpBankAccountDto.builder()
                .id(b.getId())
                .bpCompanyId(b.getBpCompanyId())
                .bankName(b.getBankName())
                .branchName(b.getBranchName())
                .accountType(b.getAccountType())
                .accountHolder(b.getAccountHolder())
                .maskedLabel(b.getMaskedLabel())
                .validFrom(b.getValidFrom())
                .validTo(b.getValidTo())
                .approvalStatus(b.getApprovalStatus())
                .selfRegistered("PENDING".equals(b.getApprovalStatus()) && b.getRegisteredBy() != null
                        && b.getRegisteredBy().equals(com.ses.common.util.SecurityUtils.currentUserId()))
                .approvedBy(b.getApprovedBy())
                .approvedAt(b.getApprovedAt())
                .build();
    }
}
