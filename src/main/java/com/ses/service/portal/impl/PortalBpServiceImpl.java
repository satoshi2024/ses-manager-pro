package com.ses.service.portal.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.PageUtils;
import com.ses.dto.bpcompany.BpBankAccountDto;
import com.ses.dto.document.DocumentRegisterRequest;
import com.ses.dto.portal.PortalBpAvailabilityDto;
import com.ses.dto.portal.PortalBpAvailabilityRequest;
import com.ses.dto.portal.PortalBpBankAccountRequest;
import com.ses.dto.portal.PortalBpPaymentDto;
import com.ses.dto.portal.PortalBpSubmissionDto;
import com.ses.entity.BpAvailability;
import com.ses.entity.BpCompany;
import com.ses.entity.BpTerms;
import com.ses.entity.DocumentVersion;
import com.ses.mapper.BpAvailabilityMapper;
import com.ses.mapper.BpCompanyMapper;
import com.ses.mapper.BpPaymentMapper;
import com.ses.mapper.DocumentLinkMapper;
import com.ses.mapper.DocumentMapper;
import com.ses.mapper.DocumentVersionMapper;
import com.ses.service.BpCompanyService;
import com.ses.service.BpTermsResolver;
import com.ses.service.DocumentService;
import com.ses.service.approval.ApprovalTargetAdapterRegistry;
import com.ses.service.portal.PortalBpService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * BPポータルサービス実装。全クエリはbpCompanyId（portal org）をSQL境界に含める（design §6.2）。
 * 金額・支払状態の変更APIは存在させない（R3.3）。口座変更は承認engineへ委譲（design §3・R3.4）。
 */
@Service
@RequiredArgsConstructor
public class PortalBpServiceImpl implements PortalBpService {

    /** 空き要員: portal提出（内部review待ち） */
    public static final String AVAILABILITY_PENDING = "未確認";
    /** 空き要員: 内部reviewで却下 */
    public static final String AVAILABILITY_REJECTED = "却下";
    /** 空き要員: 有効（内部候補に出る） */
    public static final String AVAILABILITY_ACTIVE = "提案可能";
    /** 空き要員: 停止 */
    public static final String AVAILABILITY_EXPIRED = "失効";

    public static final String LINK_TARGET_BP_PAYMENT = "BP_PAYMENT";

    private final BpAvailabilityMapper availabilityMapper;
    private final BpPaymentMapper paymentMapper;
    private final BpCompanyMapper bpCompanyMapper;
    private final DocumentLinkMapper documentLinkMapper;
    private final DocumentVersionMapper documentVersionMapper;
    private final DocumentMapper documentMapper;
    private final BpCompanyService bpCompanyService;
    private final BpTermsResolver bpTermsResolver;
    private final DocumentService documentService;
    private final ApprovalTargetAdapterRegistry approvalTargetAdapterRegistry;
    private final Clock clock;

    /** NF05 法人境界: portal提出の空き要員にも権威法人を刻印する（内部review/promoteで必須）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.LegalEntityContextService legalEntityContextService;

    /** 社内へのお知らせ（#1205）。slice・単体生成では未配線で、その場合は通知だけを省く。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.beans.factory.ObjectProvider<com.ses.service.NotificationService>
            notificationServiceProvider;

    /** 通知の宛先（担当営業・管理者）の確認用（#1205）。未配線なら担当営業への通知だけを試みる。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.SysUserMapper sysUserMapper;

    /** 提出物通知を範囲外のマネージャーへ送らないための判定用（#1517）。slice・単体生成では任意。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.OrganizationScopeService organizationScopeService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.WorkRecordMapper workRecordMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.ContractMapper contractMapper;

    // ===== 空き要員 =====

    @Override
    public Page<PortalBpAvailabilityDto> availabilities(long current, long size, Long bpCompanyId) {
        if (bpCompanyId == null) {
            Page<PortalBpAvailabilityDto> empty = PageUtils.safePage(current, size);
            return new Page<>(empty.getCurrent(), empty.getSize(), 0);
        }
        requireBpTenant(bpCompanyId);
        Page<BpAvailability> page = availabilityMapper.selectPage(
                PageUtils.safePage(current, size),
                new LambdaQueryWrapper<BpAvailability>()
                        .eq(BpAvailability::getBpCompanyId, bpCompanyId)
                        .eq(BpAvailability::getTenantId, tenantId())
                        .orderByDesc(BpAvailability::getId));
        Page<PortalBpAvailabilityDto> result = new Page<>(page.getCurrent(), page.getSize(), page.getTotal());
        result.setRecords(page.getRecords().stream().map(this::toAvailabilityDto).toList());
        return result;
    }

    /** Bean Validationを経ない呼出しでも、必須・文字数・単価上限を400で拒否する（#470/#590）。 */
    private void validateAvailabilityRequest(PortalBpAvailabilityRequest request) {
        validateAvailabilityRequest(request, null);
    }

    /**
     * @param unchangedAvailableFrom 更新時に変更していない開始可能日（過去日でも、そのままなら編集を止めない。#1206）
     */
    private void validateAvailabilityRequest(PortalBpAvailabilityRequest request,
                                             LocalDate unchangedAvailableFrom) {
        // #1206: 開始可能日に過去の日は入れられない（今日は可）。
        if (request != null && request.getAvailableFrom() != null
                && request.getAvailableFrom().isBefore(LocalDate.now(clock))
                && !request.getAvailableFrom().equals(unchangedAvailableFrom)) {
            throw BusinessException.of(400, "error.portal.bp.availableFromPast");
        }
        if (request == null || request.getInitialName() == null || request.getInitialName().isBlank()) {
            throw BusinessException.of(400, "error.portal.bp.availabilityNameRequired");
        }
        if (request.getInitialName().trim().length() > 50) {
            throw BusinessException.of(400, "error.portal.bp.availabilityNameTooLong");
        }
        if (request.getSkillsJson() != null
                && request.getSkillsJson().length() > com.ses.service.impl.BpAvailabilityFieldRules.SKILLS_MAX_LENGTH) {
            throw BusinessException.of(400, "error.portal.bp.skillsTooLong");
        }
        if (request.getRemarks() != null && request.getRemarks().length() > 500) {
            throw BusinessException.of(400, "error.portal.bp.remarksTooLong");
        }
        if (request.getUnitPrice() == null) {
            throw BusinessException.of(400, "error.portal.bp.unitPriceRequired");
        }
        if (request.getUnitPrice() != null) {
            if (request.getUnitPrice().signum() < 0) {
                throw BusinessException.of(400, "error.portal.bp.unitPriceNegative");
            }
            if (request.getUnitPrice().stripTrailingZeros().scale() > 0) {
                throw BusinessException.of(400, "error.portal.bp.unitPriceInvalid");
            }
            if (request.getUnitPrice().compareTo(java.math.BigDecimal.valueOf(
                    com.ses.service.impl.BpAvailabilityFieldRules.UNIT_PRICE_MAX)) > 0) {
                throw BusinessException.of(400, "error.portal.bp.unitPriceTooLarge");
            }
        }
        if (request.getExperienceYears() != null && request.getExperienceYears() < 0) {
            throw BusinessException.of(400, "error.portal.bp.experienceYearsNegative");
        }
        if (request.getExperienceYears() != null && request.getExperienceYears() > 100) {
            throw BusinessException.of(400, "error.portal.bp.experienceYearsTooLarge");
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PortalBpAvailabilityDto createAvailability(Long bpCompanyId, PortalBpAvailabilityRequest request) {
        requireBpTenant(bpCompanyId);
        validateAvailabilityRequest(request);
        BpAvailability entity = new BpAvailability();
        entity.setTenantId(tenantId());
        entity.setBpCompanyId(bpCompanyId);
        BpCompany company = bpCompanyMapper.selectByIdForTenant(bpCompanyId, legacyTenantId());
        entity.setBpCompany(company == null ? null : company.getLegalName());
        entity.setInitialName(request.getInitialName().trim());
        entity.setSkillsJson(request.getSkillsJson());
        entity.setUnitPrice(request.getUnitPrice() == null ? null : request.getUnitPrice().longValueExact());
        entity.setAvailableFrom(request.getAvailableFrom());
        entity.setExperienceYears(request.getExperienceYears());
        entity.setStatus(AVAILABILITY_PENDING);
        // #1690: 登録応答でも版を返す（DB既定値と同じ0から始める）。
        entity.setVersion(0);
        entity.setRemarks(request.getRemarks());
        // portal principalは内部組織scopeを持たないが、NF05書込み境界のため権威法人を刻印する。
        // 1L のハードコードは禁止。bean 欠落は 503、解決不能は LegalEntityContextService 側で fail-closed。
        if (legalEntityContextService == null) {
            throw BusinessException.of(503, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        entity.setLegalEntityId(legalEntityContextService.requireCurrentLegalEntityId());
        // #1206: 保存の二重押し・再送で同じ未確認の行を2件作らない。全項目が同じ未確認の行が
        // 既にあれば、その行をそのまま返す（冪等）。内容が少しでも違う登録は通常どおり作る。
        BpAvailability duplicate = findIdenticalPending(entity);
        if (duplicate != null) {
            return toAvailabilityDto(duplicate);
        }
        availabilityMapper.insert(entity);
        notifyInternal(company, "PORTAL_BP_AVAILABILITY",
                "BPポータルから空き要員が提出されました",
                (company == null || company.getLegalName() == null ? "BP会社" : company.getLegalName())
                        + " から空き要員「" + entity.getInitialName() + "」が提出され、確認待ちです。"
                        + "外部要員在庫の一覧で確認してください。",
                com.ses.common.constant.NotificationLinks.bpAvailabilityPending(),
                "PORTAL_BP_AVAILABILITY:" + entity.getId(), "bp-availability");
        return toAvailabilityDto(entity);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PortalBpAvailabilityDto updateAvailability(Long availabilityId, Long bpCompanyId,
                                                      PortalBpAvailabilityRequest request) {
        requireBpTenant(bpCompanyId);
        BpAvailability existing = availabilityMapper.selectOne(new LambdaQueryWrapper<BpAvailability>()
                .eq(BpAvailability::getId, availabilityId)
                .eq(BpAvailability::getBpCompanyId, bpCompanyId)
                .eq(BpAvailability::getTenantId, tenantId()));
        if (existing == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        // 開始可能日を変えていない編集は、元の日が過去になっていても止めない（#1206）
        validateAvailabilityRequest(request, existing.getAvailableFrom());
        // review済み（提案可能）の行はBP側から内容変更できない（停止のみ可能）
        if (!java.util.Set.of(AVAILABILITY_PENDING, AVAILABILITY_REJECTED).contains(existing.getStatus())) {
            throw BusinessException.of(409, "error.portal.bp.availabilityReviewed");
        }
        // #1690: 編集画面を開いた時の版が必須。社内画面（BpAvailabilityServiceImpl）と
        // 同じく未送信・古い版はどちらも409にし、社内で先に編集された未確認の行を
        // 古いポータル画面から上書きしない。最終判定は下の更新条件（version CAS）でも行う。
        if (request.getVersion() == null || !request.getVersion().equals(existing.getVersion())) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        String previousStatus = existing.getStatus();
        existing.setInitialName(request.getInitialName().trim());
        existing.setSkillsJson(request.getSkillsJson());
        existing.setUnitPrice(request.getUnitPrice() == null ? null : request.getUnitPrice().longValueExact());
        existing.setAvailableFrom(request.getAvailableFrom());
        existing.setExperienceYears(request.getExperienceYears());
        existing.setRemarks(request.getRemarks());
        // 却下後の編集は再提出（未確認へ戻す）
        if (AVAILABILITY_REJECTED.equals(previousStatus)) {
            existing.setStatus(AVAILABILITY_PENDING);
        }
        // 編集モーダルは全項目を送る全件更新であり、任意項目のnullは明示クリアである。
        // updateByIdはnot_null戦略でnull列を除外するため、UpdateWrapperで全列を明示的にsetする（#589）。
        // 条件は取得時と同じid・自社・tenant・status・versionに固定し、reviewや
        // 社内編集との競合時は上書きしない（#1690）。
        int updated = availabilityMapper.update(null, new UpdateWrapper<BpAvailability>()
                .eq("id", availabilityId)
                .eq("bp_company_id", bpCompanyId)
                .eq("tenant_id", tenantId())
                .eq("status", previousStatus)
                .eq("version", request.getVersion())
                .set("initial_name", existing.getInitialName())
                .set("skills_json", existing.getSkillsJson())
                .set("unit_price", existing.getUnitPrice())
                .set("available_from", existing.getAvailableFrom())
                .set("experience_years", existing.getExperienceYears())
                .set("remarks", existing.getRemarks())
                .set("status", existing.getStatus())
                .setSql("version = version + 1")
                .set("updated_at", LocalDateTime.now(clock)));
        if (updated == 0) {
            // CAS敗北の理由を再読して区別する: reviewで状態が変わったのか、
            // 社内編集で版だけ進んだのか（#1690）。
            BpAvailability current = availabilityMapper.selectOne(new LambdaQueryWrapper<BpAvailability>()
                    .eq(BpAvailability::getId, availabilityId)
                    .eq(BpAvailability::getBpCompanyId, bpCompanyId)
                    .eq(BpAvailability::getTenantId, tenantId()));
            if (current == null) {
                throw BusinessException.of(404, "error.scope.notFound");
            }
            if (!java.util.Set.of(AVAILABILITY_PENDING, AVAILABILITY_REJECTED).contains(current.getStatus())) {
                throw BusinessException.of(409, "error.portal.bp.availabilityReviewed");
            }
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        existing.setVersion(request.getVersion() + 1);
        if (AVAILABILITY_REJECTED.equals(previousStatus)) {
            // 却下後の再提出も確認待ちとして社内へ知らせる（#1205）
            BpCompany company = bpCompanyMapper.selectByIdForTenant(bpCompanyId, legacyTenantId());
            notifyInternal(company, "PORTAL_BP_AVAILABILITY",
                    "BPポータルから空き要員が再提出されました",
                    (company == null || company.getLegalName() == null ? "BP会社" : company.getLegalName())
                            + " から空き要員「" + existing.getInitialName() + "」が再提出され、確認待ちです。"
                            + "外部要員在庫の一覧で確認してください。",
                    com.ses.common.constant.NotificationLinks.bpAvailabilityPending(),
                    "PORTAL_BP_AVAILABILITY_RESUBMIT:" + existing.getId() + ":" + clock.millis(),
                    "bp-availability");
        }
        return toAvailabilityDto(existing);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void stopAvailability(Long availabilityId, Long bpCompanyId) {
        requireBpTenant(bpCompanyId);
        int updated = availabilityMapper.update(null, new UpdateWrapper<BpAvailability>()
                .eq("id", availabilityId)
                .eq("bp_company_id", bpCompanyId)
                .eq("tenant_id", tenantId())
                .eq("status", AVAILABILITY_ACTIVE)
                .set("status", AVAILABILITY_EXPIRED)
                .setSql("version = version + 1"));
        if (updated == 0) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
    }

    // ===== 発注・作業実績 =====

    @Override
    public Page<PortalBpPaymentDto> payments(long current, long size, Long bpCompanyId, String status) {
        if (bpCompanyId == null) {
            Page<PortalBpPaymentDto> empty = PageUtils.safePage(current, size);
            return new Page<>(empty.getCurrent(), empty.getSize(), 0);
        }
        requireBpTenant(bpCompanyId);
        Page<PortalBpPaymentDto> page = paymentMapper.selectPortalPageDto(
                PageUtils.safePage(current, size), bpCompanyId, status);
        page.getRecords().forEach(dto -> {
            dto.setPaymentScheduleDate(estimatePaymentDate(bpCompanyId, dto));
            dto.setSubmissionCount(documentLinkMapper.findDocumentIdsByTargetForTenant(
                    tenantId(), LINK_TARGET_BP_PAYMENT, dto.getId()).size());
        });
        return page;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void confirmReceipt(Long paymentId, Long bpCompanyId) {
        // SQL境界で自社分のみ（他BPのIDは404秘匿。R4.3）
        com.ses.entity.BpPayment payment = requirePayment(paymentId, bpCompanyId);
        assertReceiptConfirmable(payment);
        int updated = paymentMapper.confirmReceipt(paymentId, bpCompanyId, LocalDateTime.now(clock));
        if (updated == 0) {
            // CAS敗北時は競合相手の結果を再読して理由を区別する（#848）。
            // 支払済（未確認）を「既に受領確認済み」と誤って返さない。
            assertReceiptConfirmable(requirePayment(paymentId, bpCompanyId));
            throw BusinessException.of(409, "error.portal.bp.receiptAlreadyConfirmed");
        }
    }

    /** 受領確認できるのは未払かつ未確認のみ。拒否理由は実態に合わせて区別する（#848）。 */
    private void assertReceiptConfirmable(com.ses.entity.BpPayment payment) {
        if (payment.getReceivedConfirmedAt() != null) {
            throw BusinessException.of(409, "error.portal.bp.receiptAlreadyConfirmed");
        }
        if (!"未払".equals(payment.getStatus())) {
            throw BusinessException.of(409, "error.portal.bp.receiptNotAllowedForStatus");
        }
    }

    // ===== 提出物 =====

    @Override
    public PortalBpSubmissionDto submitDocument(Long paymentId, Long bpCompanyId, String originalName,
                                                String contentType, byte[] content) {
        requireBpTenant(bpCompanyId);
        if (content == null || content.length == 0) {
            throw BusinessException.of(400, "error.portal.bp.documentRequired");
        }
        if (content.length > 10L * 1024 * 1024) {
            throw BusinessException.of(400, "error.portal.bp.documentTooLarge");
        }
        validateSubmissionPdf(originalName, contentType, content);
        // SQL境界（id AND bp_company_id）で対象行を解決（他BPのIDは404秘匿。R4.3）
        PortalBpPaymentDto scope = paymentMapper.selectPortalDetailById(paymentId, bpCompanyId);
        if (scope == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        // 同一内容の再送は冪等に同一文書を返す（S13-R1-P2-04: businessKey=paymentId:contentHash）
        String contentHash = com.ses.common.util.SecurityHashUtil.sha256(
                java.util.Base64.getEncoder().encodeToString(content));
        String businessKey = "BP_PORTAL_SUBMISSION:" + paymentId + ":" + contentHash;
        // t_document_version.created_by はNOT NULL。portal principalには内部user IDがないため、
        // BPの担当営業（内部user）を明示的に作成者として指定する（監査の一貫性。R4.2）
        BpCompany company = bpCompanyMapper.selectByIdForTenant(bpCompanyId, legacyTenantId());
        DocumentRegisterRequest req = DocumentRegisterRequest.builder()
                .tenantId(tenantId())
                .documentType("BP_SUBMISSION")
                .title("BP提出物: " + (scope.getWorkMonth() == null ? "未確定" : scope.getWorkMonth()))
                .counterpartyType("BP")
                .counterpartyId(bpCompanyId)
                .counterpartyNameSnapshot(null)
                .transactionDate(LocalDate.now(clock))
                .amount(scope.getAmount())
                .direction("INCOMING")
                .sourceType("RECEIVED")
                .originalName(originalName)
                .contentType(contentType)
                .businessKey(businessKey)
                .versionDiscriminator("1")
                .createdBy(company == null ? null : company.getPrimarySalesUserId())
                .targetType(LINK_TARGET_BP_PAYMENT)
                .targetId(paymentId)
                .build();
        com.ses.entity.Document doc;
        try (InputStream is = new ByteArrayInputStream(content)) {
            doc = documentService.registerReceived(req, is);
        } catch (java.io.IOException e) {
            throw BusinessException.of(500, "error.portal.bp.documentSaveFailed");
        }
        // S13-R1-P2-04: portalはconfirmしない（DRAFTのまま。内部側のreview後に確定する）。
        // download gateはscan CLEANのみでDRAFTでも利用可能。
        // #1205: 提出物が届いたことを社内へ知らせる。同一内容の再送は同じ文書が返り、
        // dedupeKey（文書ID）で通知も重ならない。
        notifyInternal(company, "PORTAL_BP_SUBMISSION",
                "BPポータルから書類が提出されました",
                (company == null || company.getLegalName() == null ? "BP会社" : company.getLegalName())
                        + " から" + (scope.getWorkMonth() == null ? "" : scope.getWorkMonth() + "分の")
                        + "書類が提出されました。法定文書台帳で確認してください。",
                com.ses.common.constant.NotificationLinks.document(doc.getId()),
                "PORTAL_BP_SUBMISSION:" + doc.getId(), "document-archive", paymentId);
        return toSubmissionDto(doc.getId(), doc.getTitle(), originalName, true);
    }

    @Override
    public List<PortalBpSubmissionDto> submissions(Long paymentId, Long bpCompanyId) {
        requirePayment(paymentId, bpCompanyId);
        String tenantId = tenantId();
        return documentLinkMapper.findDocumentIdsByTargetForTenant(tenantId, LINK_TARGET_BP_PAYMENT, paymentId).stream()
                .map(documentId -> {
                    com.ses.entity.Document doc = documentMapper.selectOne(new LambdaQueryWrapper<com.ses.entity.Document>()
                            .eq(com.ses.entity.Document::getId, documentId)
                            .eq(com.ses.entity.Document::getTenantId, tenantId));
                    // 健康の文書は提出物の一覧にも出さない（#1439同型）。
                    // 誤ってlinkされた行が残っていても、題名・ファイル名を
                    // BPポータルの利用者へ見せない。
                    if (doc == null || doc.getDocumentType() == null
                            || doc.getDocumentType().startsWith("HEALTH")) {
                        return null;
                    }
                    DocumentVersion latest = documentVersionMapper.findLatestByTenantAndDocumentId(tenantId, documentId);
                    boolean clean = latest != null && "CLEAN".equals(latest.getScanStatus());
                    return toSubmissionDto(documentId, doc.getTitle(),
                            latest == null ? null : latest.getOriginalName(), clean);
                })
                .filter(java.util.Objects::nonNull)
                .toList();
    }

    @Override
    public InputStream downloadSubmission(Long documentId, Long paymentId, Long bpCompanyId) {
        requirePayment(paymentId, bpCompanyId);
        List<Long> documentIds = documentLinkMapper.findDocumentIdsByTargetForTenant(
                tenantId(), LINK_TARGET_BP_PAYMENT, paymentId);
        if (!documentIds.contains(documentId)) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        return documentService.download(documentId, null);
    }

    /**
     * BP提出物は画面案内どおりPDFのみ（#692）。拡張子・Content-Type・実体の組で検証し、
     * 実体は証憑専用の {@code FileKind.isEvidenceContentAllowed}（%PDF- 先頭＋%%EOF有無）を
     * 再利用する。末尾一致まで求める厳しい基線は、末尾に余分なバイトがある正当なPDFまで
     * 拒否するため借りない（検収書 #595 と同じ判断）。
     */
    private void validateSubmissionPdf(String originalName, String contentType, byte[] content) {
        String name = originalName == null ? "" : originalName.trim();
        int dot = name.lastIndexOf('.');
        String extension = dot < 0 ? "" : name.substring(dot + 1).toLowerCase(java.util.Locale.ROOT);
        if (!"pdf".equals(extension)
                || !com.ses.common.enums.FileKind.CONTRACT_PDF.isContentTypeAllowed("pdf", contentType)
                || !com.ses.common.enums.FileKind.isEvidenceContentAllowed("pdf", content)) {
            throw BusinessException.of(400, "error.portal.bp.documentPdfRequired");
        }
    }

    @Override
    public String downloadSubmissionFileName(Long documentId, Long paymentId, Long bpCompanyId) {
        requirePayment(paymentId, bpCompanyId);
        if (!documentLinkMapper.findDocumentIdsByTargetForTenant(
                tenantId(), LINK_TARGET_BP_PAYMENT, paymentId).contains(documentId)) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        // #692以前に登録された非PDFを.pdfと偽らない。元の拡張子が安全な形のときだけ使い、
        // それ以外は拡張子なしにする（Content-Typeは常にoctet-streamのattachment）。
        String base = "提出物_" + documentId;
        String original = documentService.getLatestOriginalName(documentId);
        if (original != null) {
            int dot = original.lastIndexOf('.');
            if (dot >= 0 && dot < original.length() - 1) {
                String ext = original.substring(dot + 1).toLowerCase(java.util.Locale.ROOT);
                if (ext.matches("[a-z0-9]{1,10}")) {
                    return base + "." + ext;
                }
            }
        }
        return base;
    }

    // ===== 支払状況 =====

    @Override
    public PortalBpPaymentDto payment(Long paymentId, Long bpCompanyId) {
        requireBpTenant(bpCompanyId);
        // SQL境界（id AND bp_company_id）で1行解決（S13-R1-P1-02: 一覧の並びに依存しない）
        PortalBpPaymentDto dto = paymentMapper.selectPortalDetailById(paymentId, bpCompanyId);
        if (dto == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        dto.setPaymentScheduleDate(estimatePaymentDate(bpCompanyId, dto));
        dto.setSubmissionCount(documentLinkMapper.findDocumentIdsByTargetForTenant(
                tenantId(), LINK_TARGET_BP_PAYMENT, paymentId).size());
        return dto;
    }

    // ===== 口座変更申請 =====

    @Override
    public List<BpBankAccountDto> bankAccounts(Long bpCompanyId) {
        requireBpTenant(bpCompanyId);
        List<BpBankAccountDto> accounts = bpCompanyService.getBankAccounts(bpCompanyId);
        // 内部user ID（approvedBy）をportalへ露出しない（S13-R1-P2-13）
        accounts.forEach(account -> account.setApprovedBy(null));
        return accounts;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void requestBankAccountChange(Long bpCompanyId, PortalBpBankAccountRequest request) {
        requireBpTenant(bpCompanyId);
        BpCompany company = bpCompanyMapper.selectById(bpCompanyId);
        if (company == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        // 口座はPENDINGとして登録（暗号化・マスク保存。支払先としては未反映）→ 承認engineへ申請
        BpBankAccountDto account = bpCompanyService.addBankAccount(bpCompanyId,
                request.getBankName().trim(), request.getBranchName().trim(), request.getAccountType(),
                request.getAccountNumber().trim(), request.getAccountHolder().trim(), null, null);
        // 申請者=BPの担当営業（内部ユーザー）。未割当なら申請不可（R3.4の内部承認者フロー）
        Long applicantId = company.getPrimarySalesUserId();
        if (applicantId == null) {
            throw BusinessException.of(400, "error.portal.bp.noSalesOwner");
        }
        approvalTargetAdapterRegistry.request(
                "bp_bank_account.change", "BP_BANK_ACCOUNT", account.getId(),
                java.util.Map.of("source", "BP_PORTAL"), applicantId);
    }

    // ===== ヘルパー =====

    private com.ses.entity.BpPayment requirePayment(Long paymentId, Long bpCompanyId) {
        // 支払行の有無を調べる前にBP会社とtenantを確定し、別tenantの存在を観測できないようにする。
        requireBpTenant(bpCompanyId);
        com.ses.entity.BpPayment payment = paymentMapper.selectOne(new LambdaQueryWrapper<com.ses.entity.BpPayment>()
                .eq(com.ses.entity.BpPayment::getId, paymentId)
                .eq(com.ses.entity.BpPayment::getBpCompanyId, bpCompanyId));
        if (payment == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        return payment;
    }

    private String tenantId() {
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.getExplicitTenantId();
        if (tenantId == null || tenantId.isBlank()) {
            throw BusinessException.of(403, "error.tenant.contextRequired");
        }
        return tenantId;
    }

    private void requireBpTenant(Long bpCompanyId) {
        BpCompany company = bpCompanyMapper.selectByIdForTenant(bpCompanyId, legacyTenantId());
        if (company == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
    }

    private Long legacyTenantId() {
        String tenantId = tenantId();
        if ("default".equals(tenantId)) return 1L;
        try {
            return Long.valueOf(tenantId);
        } catch (NumberFormatException e) {
            throw BusinessException.of(403, "error.tenant.mappingRequired");
        }
    }

    private PortalBpAvailabilityDto toAvailabilityDto(BpAvailability a) {
        return PortalBpAvailabilityDto.builder()
                .id(a.getId())
                .initialName(a.getInitialName())
                .skillsJson(a.getSkillsJson())
                .unitPrice(a.getUnitPrice() == null ? null : java.math.BigDecimal.valueOf(a.getUnitPrice()))
                .availableFrom(a.getAvailableFrom())
                .experienceYears(a.getExperienceYears())
                .status(a.getStatus())
                .remarks(a.getRemarks())
                .createdAt(a.getCreatedAt())
                .version(a.getVersion())
                .build();
    }

    private PortalBpSubmissionDto toSubmissionDto(Long documentId, String title, String originalName,
                                                  boolean downloadable) {
        return PortalBpSubmissionDto.builder()
                .documentId(documentId)
                .title(title)
                .originalName(originalName)
                .downloadable(downloadable)
                .build();
    }

    /** 全項目が同じ未確認の行（#1206 の二重保存の冪等判定）。無ければ null。 */
    private BpAvailability findIdenticalPending(BpAvailability entity) {
        return availabilityMapper.selectList(new LambdaQueryWrapper<BpAvailability>()
                        .eq(BpAvailability::getBpCompanyId, entity.getBpCompanyId())
                        .eq(BpAvailability::getTenantId, entity.getTenantId())
                        .eq(BpAvailability::getStatus, AVAILABILITY_PENDING)
                        .eq(BpAvailability::getInitialName, entity.getInitialName())
                        .orderByAsc(BpAvailability::getId))
                .stream()
                .filter(row -> java.util.Objects.equals(row.getSkillsJson(), entity.getSkillsJson())
                        && java.util.Objects.equals(row.getUnitPrice(), entity.getUnitPrice())
                        && java.util.Objects.equals(row.getAvailableFrom(), entity.getAvailableFrom())
                        && java.util.Objects.equals(row.getExperienceYears(), entity.getExperienceYears())
                        && java.util.Objects.equals(row.getRemarks(), entity.getRemarks()))
                .findFirst()
                .orElse(null);
    }

    /**
     * BPポータルの提出を社内へ知らせる（#1205）。宛先は担当営業（今も同じtenantの有効な利用者の場合だけ）、
     * 居なければ管理者・マネージャー全員（誰にも届かない状態を作らない。顧客ポータルの問い合わせ通知 #652 と同じ倒し方）。
     * 通知の失敗で提出そのものを失敗させない。
     */
    private void notifyInternal(BpCompany company, String type, String title, String message,
                                String link, String dedupeKey, String menuKey) {
        notifyInternal(company, type, title, message, link, dedupeKey, menuKey, null);
    }

    private void notifyInternal(BpCompany company, String type, String title, String message,
                                String link, String dedupeKey, String menuKey, Long bpPaymentId) {
        com.ses.service.NotificationService notifications =
                notificationServiceProvider == null ? null : notificationServiceProvider.getIfAvailable();
        if (notifications == null) {
            return;
        }
        try {
            Long salesUserId = company == null ? null : company.getPrimarySalesUserId();
            if (salesUserId != null && isActiveInternalUser(salesUserId)) {
                notifications.publishToUser(salesUserId, type, title, message, link, dedupeKey, menuKey);
                return;
            }
            if (sysUserMapper == null) {
                if (salesUserId != null) {
                    notifications.publishToUser(salesUserId, type, title, message, link, dedupeKey, menuKey);
                }
                return;
            }
            BpPaymentContractScope paymentScope = resolvePaymentContractScope(bpPaymentId);
            for (com.ses.entity.SysUser user : sysUserMapper.selectList(
                    new LambdaQueryWrapper<com.ses.entity.SysUser>()
                            .in(com.ses.entity.SysUser::getRole,
                                    com.ses.common.constant.StatusConstants.ROLE_ADMIN,
                                    com.ses.common.constant.StatusConstants.ROLE_MANAGER)
                            .eq(com.ses.entity.SysUser::getTenantId, tenantId())
                            .eq(com.ses.entity.SysUser::getStatus, 1))) {
                // BP提出物（#1517）は、組織スコープでその文書を開けないマネージャーには送らない。
                if (bpPaymentId != null
                        && com.ses.common.constant.StatusConstants.ROLE_MANAGER.equals(user.getRole())
                        && !managerCanViewPayment(user.getId(), paymentScope)) {
                    continue;
                }
                notifications.publishToUser(user.getId(), type, title, message, link, dedupeKey, menuKey);
            }
        } catch (RuntimeException e) {
            // 提出は成立している。通知だけの失敗で巻き戻さない（確認待ち件数の表示でも気づける）。
        }
    }

    private record BpPaymentContractScope(boolean scoped, Long contractId, LocalDate asOf) {
    }

    private BpPaymentContractScope resolvePaymentContractScope(Long bpPaymentId) {
        if (bpPaymentId == null || organizationScopeService == null
                || organizationScopeService.hasFullAccessFor(
                        com.ses.common.constant.StatusConstants.ROLE_MANAGER)
                || workRecordMapper == null || contractMapper == null) {
            return new BpPaymentContractScope(false, null, null);
        }
        com.ses.entity.BpPayment payment = paymentMapper.selectById(bpPaymentId);
        if (payment == null || payment.getWorkRecordId() == null) {
            return new BpPaymentContractScope(true, null, null);
        }
        com.ses.entity.WorkRecord workRecord = workRecordMapper.selectById(payment.getWorkRecordId());
        if (workRecord == null || workRecord.getContractId() == null) {
            return new BpPaymentContractScope(true, null, null);
        }
        String month = workRecord.getWorkMonth();
        LocalDate asOf = (month == null || month.isBlank())
                ? LocalDate.now(clock)
                : com.ses.common.util.DateUtils.parseYearMonth(month).atDay(1);
        return new BpPaymentContractScope(true, workRecord.getContractId(), asOf);
    }

    private boolean managerCanViewPayment(Long managerUserId, BpPaymentContractScope scope) {
        if (!scope.scoped()) {
            return true;
        }
        if (scope.contractId() == null || scope.asOf() == null) {
            return false;
        }
        String role = com.ses.common.constant.StatusConstants.ROLE_MANAGER;
        java.util.List<Long> allowedContracts = contractMapper.selectContractIdsByOrganizationScope(
                new java.util.ArrayList<>(organizationScopeService.allowedOrganizationIdsFor(
                        managerUserId, role, scope.asOf())),
                new java.util.ArrayList<>(organizationScopeService.allowedDirectUserIdsFor(
                        managerUserId, role, scope.asOf())),
                scope.asOf(), tenantId());
        return allowedContracts != null && allowedContracts.contains(scope.contractId());
    }

    private boolean isActiveInternalUser(Long userId) {
        if (sysUserMapper == null) {
            return true;
        }
        com.ses.entity.SysUser user = sysUserMapper.selectById(userId);
        return user != null && tenantId().equals(user.getTenantId())
                && Integer.valueOf(1).equals(user.getStatus());
    }

    /**
     * 支払予定日の概算（#1198）。基準は今日ではなく対象の作業月の締め日。
     * 支払済には予定を出さない（null）。取引条件は作業月の締め日時点で引き、
     * その時点で有効な条件が無ければ現在の条件で概算する（条件を後から登録した
     * 会社で過去月が一律「未確定」にならないため）。
     */
    private String estimatePaymentDate(Long bpCompanyId, PortalBpPaymentDto dto) {
        if (dto == null || dto.getPaidDate() != null
                || "支払済".equals(dto.getStatus()) || "PAID".equalsIgnoreCase(dto.getStatus())) {
            return null;
        }
        java.time.YearMonth workMonth;
        try {
            workMonth = java.time.YearMonth.parse(
                    dto.getWorkMonth() == null ? "" : dto.getWorkMonth().trim());
        } catch (java.time.format.DateTimeParseException e) {
            return null;
        }
        LocalDate monthEnd = workMonth.atEndOfMonth();
        BpTerms terms = bpTermsResolver.resolveTermsAsOf(bpCompanyId, monthEnd);
        if (terms == null) {
            terms = bpTermsResolver.resolveTermsAsOf(bpCompanyId, LocalDate.now(clock));
        }
        if (terms == null || terms.getPaymentMonthOffset() == null || terms.getPaymentDay() == null) {
            return null;
        }
        int closingDay = terms.getClosingDay() == null ? 31 : terms.getClosingDay();
        LocalDate ref = closingDay >= 28
                ? monthEnd
                : workMonth.atDay(Math.min(closingDay, workMonth.lengthOfMonth()));
        java.time.YearMonth dueMonth = java.time.YearMonth.from(ref)
                .plusMonths(terms.getPaymentMonthOffset());
        LocalDate due = dueMonth.atDay(Math.min(terms.getPaymentDay(), dueMonth.lengthOfMonth()));
        return due.toString();
    }
}
