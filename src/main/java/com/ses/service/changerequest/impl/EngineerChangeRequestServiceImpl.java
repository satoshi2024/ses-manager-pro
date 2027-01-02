package com.ses.service.changerequest.impl;

import com.ses.common.util.LikeEscape;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.PageUtils;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.engineer.EngineerSkillDetailDto;
import com.ses.entity.ApprovalRequest;
import com.ses.entity.Contract;
import com.ses.entity.DocumentLink;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerCareer;
import com.ses.entity.EngineerChangeRequest;
import com.ses.entity.SkillTag;
import com.ses.entity.SysUser;
import com.ses.mapper.ApprovalRequestMapper;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.DocumentLinkMapper;
import com.ses.mapper.DocumentMapper;
import com.ses.mapper.DocumentVersionMapper;
import com.ses.mapper.EngineerCareerMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.EngineerChangeRequestMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.mapper.SkillTagMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.DocumentService;
import com.ses.service.EngineerSalesService;
import com.ses.service.EngineerSkillService;
import com.ses.service.changerequest.SkillChangeDiff;
import com.ses.service.NotificationService;
import com.ses.service.approval.ApprovalEngineService;
import com.ses.service.approval.ApprovalTargetAdapterRegistry;
import com.ses.service.changerequest.EngineerChangeRequestService;
import com.ses.service.document.DocumentLinkCommandService;
import com.ses.service.security.OrganizationScopeService;
import com.ses.service.skillsheet.SkillSheetGenerator;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * プロフィール/スキル変更申請サービス実装（T089 / design §1/§2/§6.3）。
 * payloadは request_type ごとのallowlistを通過した値のみを保存する（任意JSON→entity反映の禁止）。
 * masterへの反映は EngineerChangeRequestApprovalAdapter.applyApproved（最終承認時）でのみ行われる。
 * 承認前はEngineer masterを一切変更しない（R5）。
 */
@Service
@RequiredArgsConstructor
public class EngineerChangeRequestServiceImpl implements EngineerChangeRequestService {

    private static final Set<String> PROFILE_ALLOWED = Set.of(
            "fullName", "fullNameKana", "initialName", "gender", "birthDate", "nationality",
            "nearestStation", "prefecture", "railwayCompany", "expectedUnitPrice",
            "availableDate", "experienceYears", "japaneseLevel", "resumeSummary",
            "email", "phone");

    private final EngineerChangeRequestMapper changeRequestMapper;
    private final EngineerMapper engineerMapper;
    private final EngineerCareerMapper engineerCareerMapper;
    private final EngineerSkillService engineerSkillService;
    private final SkillTagMapper skillTagMapper;
    private final ApprovalRequestMapper approvalRequestMapper;
    private final DocumentLinkMapper documentLinkMapper;
    private final ContractMapper contractMapper;
    private final CustomerMapper customerMapper;
    private final ProjectMapper projectMapper;
    private final SysUserMapper sysUserMapper;
    private final EngineerSalesService engineerSalesService;
    private final ApprovalTargetAdapterRegistry approvalTargetAdapterRegistry;
    private final ApprovalEngineService approvalEngineService;
    private final DocumentService documentService;
    private final DocumentMapper documentMapper;
    private final DocumentVersionMapper documentVersionMapper;
    private final NotificationService notificationService;
    private final OrganizationScopeService organizationScopeService;
    private final SkillSheetGenerator skillSheetGenerator;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    /** スキルシート確認の付帯情報をlinkへ記録する（link書込みの集約先。NF01 F3）。 */
    private final DocumentLinkCommandService documentLinkCommandService;
    /** スキルシート確定で、文書のcommit後にlinkのtransactionを始めるために使う（RB-PRERUN 1）。 */
    private final PlatformTransactionManager transactionManager;
    /** 差戻し・却下の理由を本人画面へ出すため（#1152）。 */
    private final com.ses.mapper.ApprovalActionMapper approvalActionMapper;

    // ----------------------------------------------------------------
    // 本人
    // ----------------------------------------------------------------

    @Override
    @Transactional(readOnly = true)
    public Page<ChangeRequestDto> pageOwn(Long engineerId, String status, long current, long size) {
        LambdaQueryWrapper<EngineerChangeRequest> query = new LambdaQueryWrapper<EngineerChangeRequest>()
                .eq(EngineerChangeRequest::getEngineerId, engineerId);
        applyStatusFilter(query, status);
        query.orderByDesc(EngineerChangeRequest::getId);
        Page<EngineerChangeRequest> page = changeRequestMapper.selectPage(PageUtils.safePage(current, size), query);
        return toDtoPage(page, false);
    }

    @Override
    @Transactional(readOnly = true)
    public ChangeRequestDto detailOwn(Long engineerId, Long id) {
        EngineerChangeRequest req = requireOwned(engineerId, id);
        return toDto(req, approvalOf(req), null, true);
    }

    @Override
    @Transactional(readOnly = true)
    public List<SkillOptionDto> listSkillOptions() {
        return skillTagMapper.selectList(new LambdaQueryWrapper<SkillTag>()
                        .orderByAsc(SkillTag::getCategory)
                        .orderByAsc(SkillTag::getSkillName))
                .stream()
                .map(t -> new SkillOptionDto(t.getId(), t.getSkillName(), t.getCategory()))
                .toList();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ChangeRequestDto createDraft(Long engineerId, String requestType, Map<String, Object> payload,
                                        String reason, Long attachmentDocumentId) {
        validatePayload(requestType, payload);
        if (reason != null && reason.length() > 1000) {
            throw BusinessException.of(400, "error.changeRequest.fieldTooLong", 1000);
        }
        if (attachmentDocumentId != null) {
            validateAttachment(engineerId, attachmentDocumentId);
        }
        Engineer engineer = engineerOrThrow(engineerId);
        String diffJson = buildDiff(requestType, engineerId, payload);
        EngineerChangeRequest draft = EngineerChangeRequest.builder()
                .engineerId(engineerId)
                .requestType(requestType)
                .payloadJson(writeJson(payload))
                .diffJson(diffJson)
                .reason(reason)
                .attachmentDocumentId(attachmentDocumentId)
                .status(STATUS_DRAFT)
                .version(0)
                .build();
        changeRequestMapper.insert(draft);
        return toDto(draft, null, null);
    }

    private void validateAttachment(Long engineerId, Long documentId) {
        com.ses.entity.Document doc = documentMapper.selectById(documentId);
        if (doc == null || (doc.getDeletedFlag() != null && doc.getDeletedFlag() != 0)) {
            throw BusinessException.of(404, "error.document.notFound");
        }
        List<DocumentLink> links = documentLinkMapper.selectList(new LambdaQueryWrapper<DocumentLink>()
                .eq(DocumentLink::getDocumentId, documentId)
                .eq(DocumentLink::getTargetType, "ENGINEER")
                .eq(DocumentLink::getTargetId, engineerId));
        if (links.isEmpty()) {
            throw BusinessException.of(404, "error.document.notFound");
        }
        List<com.ses.entity.DocumentVersion> versions = documentVersionMapper.selectList(
                new LambdaQueryWrapper<com.ses.entity.DocumentVersion>()
                        .eq(com.ses.entity.DocumentVersion::getDocumentId, documentId)
                        .orderByDesc(com.ses.entity.DocumentVersion::getVersionNo)
                        .last("LIMIT 1"));
        com.ses.entity.DocumentVersion latest = versions.isEmpty() ? null : versions.get(0);
        if (latest == null || !"CLEAN".equals(latest.getScanStatus())) {
            throw BusinessException.of(400, "error.document.notClean");
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ChangeRequestDto submit(Long engineerId, Long id) {
        EngineerChangeRequest request = requireOwned(engineerId, id);
        if (!STATUS_DRAFT.equals(request.getStatus())) {
            throw BusinessException.of(400, "error.changeRequest.invalidTransition",
                    request.getStatus(), STATUS_APPLIED);
        }
        ApprovalRequest approval = approvalTargetAdapterRegistry.request(
                request.getRequestType(), "CHANGE_REQUEST", id,
                Map.of("action", "submit"), SecurityUtils.currentUserId());
        int version = value(request.getVersion());
        int updated = changeRequestMapper.update(null, new UpdateWrapper<EngineerChangeRequest>()
                .eq("id", id).eq("status", STATUS_DRAFT).eq("version", version)
                .set("status", STATUS_APPLIED)
                .set("approval_request_id", approval.getId())
                .set("version", version + 1)
                .set("updated_at", LocalDateTime.now(clock)));
        if (updated != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        return toDto(requireOwned(engineerId, id), approval, null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ChangeRequestDto withdraw(Long engineerId, Long id) {
        EngineerChangeRequest request = requireOwned(engineerId, id);
        if (!STATUS_APPLIED.equals(request.getStatus()) || request.getApprovalRequestId() == null) {
            throw BusinessException.of(400, "error.changeRequest.invalidTransition",
                    request.getStatus(), STATUS_WITHDRAWN);
        }
        approvalEngineService.withdraw(request.getApprovalRequestId(), SecurityUtils.currentUserId(), null);
        int version = value(request.getVersion());
        int updated = changeRequestMapper.update(null, new UpdateWrapper<EngineerChangeRequest>()
                .eq("id", id).eq("status", STATUS_APPLIED).eq("version", version)
                .set("status", STATUS_WITHDRAWN)
                .set("version", version + 1)
                .set("updated_at", LocalDateTime.now(clock)));
        if (updated != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        return toDto(requireOwned(engineerId, id),
                approvalRequestMapper.selectByIdAndTenant(request.getApprovalRequestId(),
                        com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext()), null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ChangeRequestDto resubmit(Long engineerId, Long id) {
        EngineerChangeRequest request = requireOwned(engineerId, id);
        if (!STATUS_APPLIED.equals(request.getStatus()) || request.getApprovalRequestId() == null) {
            throw BusinessException.of(400, "error.changeRequest.invalidTransition",
                    request.getStatus(), STATUS_APPLIED);
        }
        ApprovalRequest approval = approvalRequestMapper.selectByIdAndTenant(request.getApprovalRequestId(),
                com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext());
        if (approval == null
                || (!"returned".equals(approval.getStatus()) && !"conflict".equals(approval.getStatus()))) {
            throw BusinessException.of(400, "error.changeRequest.notReturned");
        }
        approvalEngineService.resubmit(approval.getId(), SecurityUtils.currentUserId(), null, null, null);
        return toDto(requireOwned(engineerId, id),
                approvalRequestMapper.selectByIdAndTenant(request.getApprovalRequestId(),
                        com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext()), null);
    }

    // ----------------------------------------------------------------
    // 管理
    // ----------------------------------------------------------------

    @Override
    @Transactional(readOnly = true)
    public Page<ChangeRequestDto> pageManagement(String engineerName, String requestType, String status,
                                                 long current, long size) {
        Set<Long> scopeIds = managementScopeEngineerIds();
        if (scopeIds != null && scopeIds.isEmpty()) {
            return new Page<>(current <= 0 ? 1 : current, size <= 0 ? PageUtils.DEFAULT_PAGE_SIZE : size);
        }
        LambdaQueryWrapper<EngineerChangeRequest> query = new LambdaQueryWrapper<EngineerChangeRequest>()
                .orderByDesc(EngineerChangeRequest::getId);
        if (scopeIds != null) {
            query.in(EngineerChangeRequest::getEngineerId, scopeIds);
        }
        if (requestType != null && !requestType.isBlank()) {
            query.eq(EngineerChangeRequest::getRequestType, requestType);
        }
        applyStatusFilter(query, status);
        if (engineerName != null && !engineerName.isBlank()) {
            Set<Long> nameIds = engineerMapper.selectList(new LambdaQueryWrapper<Engineer>()
                            .like(Engineer::getFullName, LikeEscape.escape(engineerName.trim())))
                    .stream().map(Engineer::getId).collect(Collectors.toSet());
            if (nameIds.isEmpty()) {
                return new Page<>(current <= 0 ? 1 : current, size <= 0 ? PageUtils.DEFAULT_PAGE_SIZE : size);
            }
            if (scopeIds != null) {
                nameIds.retainAll(scopeIds);
                if (nameIds.isEmpty()) {
                    return new Page<>(current <= 0 ? 1 : current, size <= 0 ? PageUtils.DEFAULT_PAGE_SIZE : size);
                }
            }
            query.in(EngineerChangeRequest::getEngineerId, nameIds);
        }
        Page<EngineerChangeRequest> page = changeRequestMapper.selectPage(PageUtils.safePage(current, size), query);
        return toDtoPage(page, true);
    }

    /**
     * 状態絞り込み（#1707）。保存状態は下書き/申請中/反映済/取下げだけのため、
     * 差戻し・却下・競合は保存状態「申請中」＋承認状態で、承認済（未反映）・取下げは
     * 保存状態か承認状態のどちらかで絞る。「申請中」は承認が終了（差戻し・却下・競合・
     * 取下げ・承認済）した行を除き、承認待ちだけを出す。表示側の導出
     * （{@link #effectiveStatus}）と必ず同じ対応にする。経費申請（#477・#645）と同じ方式で、
     * 既存の終了済み行もmigrationなしで正しく絞り込める。
     * 全tenant分の承認IDをメモリへ読み込んでINリストを組み立てると件数に上限が無いため、
     * サブクエリで絞る（#611）。apply の {0}/{1} はバインド変数になる（H2/MySQL共通）。
     */
    private void applyStatusFilter(LambdaQueryWrapper<EngineerChangeRequest> query, String status) {
        if (status == null || status.isBlank()) {
            return;
        }
        String requested = status.trim();
        if (!Set.of(STATUS_RETURNED, STATUS_REJECTED, STATUS_CONFLICT, STATUS_APPLIED,
                STATUS_WITHDRAWN, STATUS_APPROVED).contains(requested)) {
            query.eq(EngineerChangeRequest::getStatus, requested);
            return;
        }
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        switch (requested) {
            case STATUS_RETURNED, STATUS_REJECTED, STATUS_CONFLICT -> query
                    .eq(EngineerChangeRequest::getStatus, STATUS_APPLIED)
                    .apply("approval_request_id IN (SELECT id FROM t_approval_request"
                                    + " WHERE tenant_id = {0} AND target_type = 'CHANGE_REQUEST'"
                                    + " AND status = {1} AND deleted_flag = 0)",
                            tenantId, approvalStatusOf(requested));
            case STATUS_APPLIED -> query
                    .eq(EngineerChangeRequest::getStatus, STATUS_APPLIED)
                    .apply("(approval_request_id IS NULL OR approval_request_id NOT IN"
                                    + " (SELECT id FROM t_approval_request"
                                    + " WHERE tenant_id = {0} AND target_type = 'CHANGE_REQUEST'"
                                    + " AND status IN ('returned', 'rejected', 'conflict', 'withdrawn', 'approved')"
                                    + " AND deleted_flag = 0))",
                            tenantId);
            case STATUS_WITHDRAWN, STATUS_APPROVED -> query.and(w -> w
                    .eq(EngineerChangeRequest::getStatus, requested)
                    .or(o -> o.eq(EngineerChangeRequest::getStatus, STATUS_APPLIED)
                            .apply("approval_request_id IN (SELECT id FROM t_approval_request"
                                            + " WHERE tenant_id = {0} AND target_type = 'CHANGE_REQUEST'"
                                            + " AND status = {1} AND deleted_flag = 0)",
                                    tenantId, approvalStatusOf(requested))));
            default -> query.eq(EngineerChangeRequest::getStatus, requested);
        }
    }

    /** 導出状態（表示・絞り込み用）に対応する承認状態。対応が無い状態はnull。 */
    private static String approvalStatusOf(String derivedStatus) {
        return switch (derivedStatus) {
            case STATUS_RETURNED -> "returned";
            case STATUS_REJECTED -> "rejected";
            case STATUS_CONFLICT -> "conflict";
            case STATUS_WITHDRAWN -> "withdrawn";
            case STATUS_APPROVED -> "approved";
            default -> null;
        };
    }

    /**
     * 表示状態の導出（#1707）。保存状態「申請中」の行は承認状態で読み替え、
     * 終了した申請が「申請中」のまま出ないようにする。それ以外の保存状態はそのまま。
     */
    private static String effectiveStatus(EngineerChangeRequest request, String approvalStatus) {
        if (!STATUS_APPLIED.equals(request.getStatus()) || approvalStatus == null) {
            return request.getStatus();
        }
        return switch (approvalStatus) {
            case "returned" -> STATUS_RETURNED;
            case "rejected" -> STATUS_REJECTED;
            case "conflict" -> STATUS_CONFLICT;
            case "withdrawn" -> STATUS_WITHDRAWN;
            case "approved" -> STATUS_APPROVED;
            default -> request.getStatus();
        };
    }

    /**
     * 承認待ち件数から、承認が終了した（差戻し・却下・競合・取下げ）保存状態「申請中」の行を除く（#1707）。
     * 承認済（未反映）は反映待ちとして件数に残す。
     */
    private void excludeEndedApproval(LambdaQueryWrapper<EngineerChangeRequest> query) {
        query.apply("(approval_request_id IS NULL OR approval_request_id NOT IN"
                        + " (SELECT id FROM t_approval_request"
                        + " WHERE tenant_id = {0} AND target_type = 'CHANGE_REQUEST'"
                        + " AND status IN ('returned', 'rejected', 'conflict', 'withdrawn')"
                        + " AND deleted_flag = 0))",
                com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext());
    }

    @Override
    @Transactional(readOnly = true)
    public ChangeRequestDto detailManagement(Long id) {
        EngineerChangeRequest request = require(id);
        Long engineerId = request.getEngineerId();
        Set<Long> scopeIds = managementScopeEngineerIds();
        if (scopeIds != null && (engineerId == null || !scopeIds.contains(engineerId))) {
            throw BusinessException.of(404, "error.organization.scope.notFound");
        }
        return toDto(request, approvalOf(request), engineerNameOf(engineerId), true);
    }

    @Override
    @Transactional(rollbackFor = Exception.class) // ダウンロードは閲覧記録を書くため readOnly にしない（#1873）
    public AttachmentDownload downloadAttachment(Long engineerId, Long requestId) {
        EngineerChangeRequest request = requireOwned(engineerId, requestId);
        return resolveAttachment(request.getAttachmentDocumentId(), request.getEngineerId());
    }

    @Override
    @Transactional(rollbackFor = Exception.class) // ダウンロードは閲覧記録を書くため readOnly にしない（#1873）
    public AttachmentDownload downloadAttachmentManagement(Long requestId) {
        // scope検証（HR/管理者=全件、マネージャー=組織scope配下。営業はcontrollerの@PreAuthorizeで403）
        detailManagement(requestId);
        EngineerChangeRequest request = require(requestId);
        return resolveAttachment(request.getAttachmentDocumentId(), request.getEngineerId());
    }

    /** 添付文書を本人のENGINEERリンク・CLEAN scanの確認後に開く（IDOR防止。design §6.2/§6.3）。 */
    private AttachmentDownload resolveAttachment(Long attachmentDocumentId, Long engineerId) {
        if (attachmentDocumentId == null) {
            throw BusinessException.of(404, "error.changeRequest.attachmentNotFound");
        }
        List<DocumentLink> links = documentLinkMapper.selectList(new LambdaQueryWrapper<DocumentLink>()
                .eq(DocumentLink::getDocumentId, attachmentDocumentId)
                .eq(DocumentLink::getTargetType, "ENGINEER")
                .eq(DocumentLink::getTargetId, engineerId)
                .last("LIMIT 1"));
        if (links.isEmpty()) {
            throw BusinessException.of(404, "error.changeRequest.attachmentNotFound");
        }
        List<com.ses.entity.DocumentVersion> versions = documentVersionMapper.selectList(
                new LambdaQueryWrapper<com.ses.entity.DocumentVersion>()
                        .eq(com.ses.entity.DocumentVersion::getDocumentId, attachmentDocumentId)
                        .orderByDesc(com.ses.entity.DocumentVersion::getVersionNo)
                        .last("LIMIT 1"));
        com.ses.entity.DocumentVersion latest = versions.isEmpty() ? null : versions.get(0);
        if (latest == null || latest.getScanStatus() == null || !"CLEAN".equals(latest.getScanStatus())) {
            throw BusinessException.of(403, "error.file.scanNotReady");
        }
        java.io.InputStream stream = documentService.download(attachmentDocumentId, null);
        return new AttachmentDownload(stream,
                latest.getContentType() == null ? "application/octet-stream" : latest.getContentType(),
                latest.getOriginalName() == null ? "attachment" : latest.getOriginalName());
    }

    // ----------------------------------------------------------------
    // my profile / skill sheet
    // ----------------------------------------------------------------

    @Override
    @Transactional(readOnly = true)
    public MyProfileView myProfile(Long engineerId) {
        Engineer engineer = engineerOrThrow(engineerId);
        List<EngineerSkillDetailDto> skills = engineerSkillService.listDetail(engineerId);
        List<EngineerCareer> careers = sortedCareers(engineerId);
        Long salesUserId = engineerSalesService.findPrimarySalesUserId(engineerId);
        String salesName = null;
        if (salesUserId != null) {
            SysUser sales = sysUserMapper.selectById(salesUserId);
            salesName = sales == null ? null : sales.getRealName();
        }
        List<PublicContract> contracts = currentPublicContracts(engineerId);
        LambdaQueryWrapper<EngineerChangeRequest> pendingQuery = new LambdaQueryWrapper<EngineerChangeRequest>()
                .eq(EngineerChangeRequest::getEngineerId, engineerId)
                .eq(EngineerChangeRequest::getStatus, STATUS_APPLIED);
        excludeEndedApproval(pendingQuery);
        long pending = changeRequestMapper.selectCount(pendingQuery);
        Long currentUserId = SecurityUtils.currentUserId();
        String email = null;
        String phone = engineer.getPhone();
        if (currentUserId != null) {
            SysUser u = sysUserMapper.selectById(currentUserId);
            if (u != null) {
                email = u.getEmail();
            }
        }
        return new MyProfileView(engineerId, engineer.getFullName(), engineer.getFullNameKana(), engineer.getInitialName(),
                engineer.getGender(), engineer.getBirthDate(), engineer.getNationality(), engineer.getNearestStation(),
                engineer.getPrefecture(), engineer.getRailwayCompany(), engineer.getEmploymentType(), engineer.getStatus(),
                engineer.getExpectedUnitPrice(), engineer.getAvailableDate(), engineer.getExperienceYears(),
                engineer.getJapaneseLevel(), engineer.getResumeSummary(), email, phone, skills, careers, salesName, salesUserId,
                contracts, pending, engineer.getVersion());
    }

    @Override
    @Transactional(readOnly = true)
    public SkillSheetPreview skillSheetPreview(Long engineerId) {
        Engineer engineer = engineerOrThrow(engineerId);
        List<SkillSheetSkillRow> skills = engineerSkillService.listDetail(engineerId).stream()
                .map(s -> new SkillSheetSkillRow(nullToEmpty(s.getSkillName()), nullToEmpty(s.getCategory()),
                        nullToEmpty(s.getProficiency()), s.getExperienceYears()))
                .toList();
        List<SkillSheetCareerRow> careers = sortedCareers(engineerId).stream()
                .map(c -> new SkillSheetCareerRow(c.getPeriodFrom(), c.getPeriodTo(), c.getProjectName(),
                        c.getClientIndustry(), c.getRole(), c.getDescription(), c.getTechStack(), c.getTeamSize(),
                        c.getPhases(), c.getOs(), c.getDb(), c.getFramework()))
                .toList();
        String fingerprint = fingerprint(engineer, skills, careers);
        DocumentLink confirmed = latestConfirmedLink(engineerId);
        LocalDateTime confirmedAt = confirmed == null ? null : confirmed.getSkillSheetConfirmedAt();
        String confirmedVersion = confirmed == null ? null : confirmed.getSkillSheetConfirmedVersion();
        return new SkillSheetPreview(engineer.getFullName(), engineer.getNearestStation(), engineer.getPrefecture(),
                engineer.getRailwayCompany(), engineer.getAvailableDate(), engineer.getJapaneseLevel(),
                engineer.getResumeSummary(), skills, careers, fingerprint, confirmedAt, confirmedVersion,
                fingerprint.equals(confirmedVersion));
    }

    /**
     * スキルシートを確定する。
     *
     * <p>このmethod自体はtransactionを持たない（NOT_SUPPORTED）。{@code registerGenerated}（NOT_SUPPORTED）は文書行を
     * 別の接続でcommitするため、その前に外側のtransactionで1件でも読むと、REPEATABLE READのread viewが文書のcommitより前に
     * 作られ、続く {@code DocumentService.link} の文書存在確認（非lock読み）が新しい文書を見られず、初回の確定だけが
     * 404 {@code error.document.notFound} になる（2回目は冪等登録が既存文書を返すため成功していた。RB-PRERUN 1）。
     * そのためpreviewとPDFは読取専用の1つのtransaction（同じread view）で読んで登録の前に閉じ、ENGINEER linkの挿入と
     * 確認日時の記録は、文書のcommit後に始める別のtransactionで一緒に行う。登録する文書（PDF）と確認版（fingerprint）は
     * 同じ時点のデータから作る（並行の変更がpreviewとPDFの間に入ると、新しいデータのPDFに古い確認版が付くため。
     * RB-PRERUN 追加 P3-1）。</p>
     */
    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED, rollbackFor = Exception.class)
    public SkillSheetConfirmResult confirmSkillSheet(Long engineerId, String fingerprint) {
        TransactionTemplate readTransaction = new TransactionTemplate(transactionManager);
        readTransaction.setReadOnly(true);
        SkillSheetSnapshot snapshot = readTransaction.execute(status -> {
            SkillSheetPreview current = skillSheetPreview(engineerId);
            if (current == null || fingerprint == null || !fingerprint.equals(current.fingerprint())) {
                throw BusinessException.of(409, "error.changeRequest.skillSheetStale");
            }
            return new SkillSheetSnapshot(current, skillSheetGenerator.generatePdf(engineerId));
        });
        if (snapshot == null) {
            throw BusinessException.of(409, "error.changeRequest.skillSheetStale");
        }
        SkillSheetPreview preview = snapshot.preview();
        byte[] pdf = snapshot.pdf();
        String businessKey = "SKILL_SHEET:" + engineerId;
        com.ses.entity.Document document = documentService.registerGenerated(
                com.ses.dto.document.DocumentRegisterRequest.builder()
                        .documentType("SKILL_SHEET")
                        .title("スキルシート " + preview.engineerName())
                        .sourceType("GENERATED")
                        .direction("INTERNAL")
                        .counterpartyType("INTERNAL")
                        .transactionDate(LocalDate.now(clock))
                        .businessKey(businessKey)
                        .versionDiscriminator(fingerprint)
                        .originalName("skill-sheet-" + engineerId + ".pdf")
                        .contentType("application/pdf")
                        .build(), new java.io.ByteArrayInputStream(pdf));
        // scan・storage・commitNew（registerGeneratedはNOT_SUPPORTED）を文書行のlockなしで終えてから、
        // 文書のcommit後に始めるtransactionで、文書行のX lock → ENGINEER link挿入 → 証跡利用可否epochの増分を行う
        // （NF01 F3。lock順 15 → 17）。文書の存在確認・tenant照合は DocumentService.link のものをそのまま使う。
        LocalDateTime confirmedAt = LocalDateTime.now(clock);
        TransactionTemplate writeTransaction = new TransactionTemplate(transactionManager);
        writeTransaction.executeWithoutResult(status -> {
            documentService.link(document.getId(), "ENGINEER", engineerId);
            // 確認時点をt_document_linkへ記録する（design §6.1: 確認ごとに更新）。付帯情報は利用可否を変えないため増分しない。
            documentLinkCommandService.recordSkillSheetConfirmation(document.getTenantId(), document.getId(), engineerId,
                    confirmedAt, fingerprint);
        });
        return new SkillSheetConfirmResult(fingerprint, confirmedAt);
    }

    /** 同じread viewで読んだpreviewとPDF。 */
    private record SkillSheetSnapshot(SkillSheetPreview preview, byte[] pdf) { }

    @Override
    @Transactional(readOnly = true)
    public long pendingChangeRequestCount(Long engineerId) {
        LambdaQueryWrapper<EngineerChangeRequest> query = new LambdaQueryWrapper<EngineerChangeRequest>()
                .eq(EngineerChangeRequest::getEngineerId, engineerId)
                .in(EngineerChangeRequest::getStatus, List.of(STATUS_APPLIED, STATUS_APPROVED));
        excludeEndedApproval(query);
        return changeRequestMapper.selectCount(query);
    }

    // ----------------------------------------------------------------
    // allowlist検証（design §6.3）。allowlist外のkeyはリクエストを拒否する。
    // ----------------------------------------------------------------

    void validatePayload(String requestType, Map<String, Object> payload) {
        if (payload == null) {
            throw BusinessException.of(400, "error.changeRequest.payloadRequired");
        }
        switch (requestType == null ? "" : requestType) {
            case TYPE_PROFILE -> validateProfilePayload(payload);
            case TYPE_SKILL -> validateSkillPayload(payload);
            case TYPE_CAREER -> validateCareerPayload(payload);
            default -> throw BusinessException.of(400, "error.changeRequest.invalidType");
        }
    }

    /** #494: 下書き作成時点で形式・負数・カラム長を項目別400で検証する。 */
    private void validateProfilePayload(Map<String, Object> payload) {
        Set<String> unknown = payload.keySet().stream()
                .filter(k -> !PROFILE_ALLOWED.contains(k)).collect(Collectors.toSet());
        if (!unknown.isEmpty()) {
            throw BusinessException.of(400, "error.changeRequest.unknownField", String.join(", ", unknown));
        }
        if (payload.isEmpty()) {
            throw BusinessException.of(400, "error.changeRequest.emptyPayload");
        }
        checkText(payload, "fullName", 100);
        checkText(payload, "fullNameKana", 100);
        checkText(payload, "initialName", 10);
        checkText(payload, "nationality", 50);
        checkText(payload, "nearestStation", 100);
        checkText(payload, "prefecture", 50);
        checkText(payload, "railwayCompany", 150);
        checkText(payload, "japaneseLevel", 20);
        checkText(payload, "resumeSummary", 5000);
        String gender = textValue(payload.get("gender"));
        if (gender != null && !gender.isBlank() && !Set.of("男性", "女性").contains(gender)) {
            throw BusinessException.of(400, "error.changeRequest.invalidGender");
        }
        String email = checkText(payload, "email", 100);
        if (email != null && !email.isBlank()
                && !email.matches("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")) {
            throw BusinessException.of(400, "error.changeRequest.invalidEmail");
        }
        String phone = checkText(payload, "phone", 50);
        if (phone != null && !phone.isBlank()) {
            long digits = phone.chars().filter(Character::isDigit).count();
            if (!phone.matches("\\+?[0-9][0-9\\- ()]*") || digits < 10 || digits > 15) {
                throw BusinessException.of(400, "error.changeRequest.invalidPhone");
            }
        }
        LocalDate birthDate = checkDate(payload.get("birthDate"));
        if (birthDate != null && birthDate.isAfter(LocalDate.now())) {
            throw BusinessException.of(400, "error.engineer.validation.birthDateFuture");
        }
        checkDate(payload.get("availableDate"));
        if (payload.get("experienceYears") != null) {
            checkExperienceYears(payload.get("experienceYears"));
        }
        Object exp = payload.get("expectedUnitPrice");
        if (exp != null) {
            BigDecimal v;
            try {
                v = new BigDecimal(String.valueOf(exp));
            } catch (NumberFormatException e) {
                throw BusinessException.of(400, "error.changeRequest.invalidExpectedUnitPrice");
            }
            if (v.compareTo(BigDecimal.ZERO) < 0 || v.scale() > 0
                    || v.compareTo(new BigDecimal("9999999999")) > 0) {
                throw BusinessException.of(400, "error.changeRequest.invalidExpectedUnitPrice");
            }
        }
    }

    private void validateSkillPayload(Map<String, Object> payload) {
        Object skills = payload.get("skills");
        if (!(skills instanceof List<?> list) || list.isEmpty()) {
            throw BusinessException.of(400, "error.changeRequest.skillsRequired");
        }
        if (list.size() > 200) {
            throw BusinessException.of(400, "error.changeRequest.tooManySkills");
        }
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> m)) {
                throw BusinessException.of(400, "error.changeRequest.invalidSkill");
            }
            Set<Object> allowed = Set.of("skillId", "proficiency", "experienceYears");
            if (!m.keySet().stream().allMatch(allowed::contains) || m.get("skillId") == null
                    || parsePositiveLong(m.get("skillId")) == null) {
                throw BusinessException.of(400, "error.changeRequest.invalidSkill");
            }
            String proficiency = textValue(m.get("proficiency"));
            if (proficiency != null && !proficiency.isBlank()
                    && !Set.of("初級", "中級", "上級").contains(proficiency)) {
                throw BusinessException.of(400, "error.changeRequest.invalidProficiency");
            }
            if (m.get("experienceYears") != null) {
                checkExperienceYears(m.get("experienceYears"));
            }
        }
    }

    private void validateCareerPayload(Map<String, Object> payload) {
        Object careers = payload.get("careers");
        if (!(careers instanceof List<?> list) || list.isEmpty()) {
            throw BusinessException.of(400, "error.changeRequest.careersRequired");
        }
        if (list.size() > 200) {
            throw BusinessException.of(400, "error.changeRequest.tooManyCareers");
        }
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> m)) {
                throw BusinessException.of(400, "error.changeRequest.invalidCareer");
            }
            // #1692: 担当工程・OS・DB・フレームワークも申請内容に含める（含めないと承認で消える）。
            Set<Object> allowed = Set.of("periodFrom", "periodTo", "projectName", "clientIndustry", "role",
                    "description", "techStack", "teamSize", "phases", "os", "db", "framework");
            if (!m.keySet().stream().allMatch(allowed::contains)) {
                throw BusinessException.of(400, "error.changeRequest.invalidCareer");
            }
            String projectName = checkText(m, "projectName", 200);
            if (projectName == null || projectName.isBlank()) {
                throw BusinessException.of(400, "error.changeRequest.invalidCareer");
            }
            checkText(m, "clientIndustry", 100);
            checkText(m, "role", 100);
            checkText(m, "description", 5000);
            checkText(m, "techStack", 500);
            checkText(m, "phases", 200);
            checkText(m, "os", 200);
            checkText(m, "db", 200);
            checkText(m, "framework", 200);
            LocalDate from = checkDate(m.get("periodFrom"));
            LocalDate to = checkDate(m.get("periodTo"));
            if (from != null && to != null && to.isBefore(from)) {
                throw BusinessException.of(400, "error.changeRequest.invalidPeriod");
            }
            if (m.get("teamSize") != null) {
                Long teamSize = parseIntegral(m.get("teamSize"));
                if (teamSize == null || teamSize < 1 || teamSize > 100000) {
                    throw BusinessException.of(400, "error.changeRequest.invalidTeamSize");
                }
            }
        }
    }

    private String textValue(Object value) {
        if (value == null) {
            return null;
        }
        if (!(value instanceof String text)) {
            throw BusinessException.of(400, "error.changeRequest.invalidType");
        }
        return text;
    }

    private String checkText(Map<?, ?> payload, String field, int maxLength) {
        String value = textValue(payload.get(field));
        if (value != null && value.length() > maxLength) {
            throw BusinessException.of(400, "error.changeRequest.fieldTooLong", maxLength);
        }
        return value;
    }

    private LocalDate checkDate(Object value) {
        if (value == null || (value instanceof String text && text.isBlank())) {
            return null;
        }
        try {
            return LocalDate.parse(String.valueOf(value));
        } catch (RuntimeException e) {
            throw BusinessException.of(400, "error.changeRequest.invalidDate");
        }
    }

    private void checkExperienceYears(Object value) {
        Long years = parseIntegral(value);
        if (years == null || years < 0 || years > 100) {
            throw BusinessException.of(400, "error.changeRequest.invalidExperienceYears");
        }
    }

    private Long parseIntegral(Object value) {
        try {
            BigDecimal number = new BigDecimal(String.valueOf(value));
            return number.scale() > 0 && number.stripTrailingZeros().scale() > 0
                    ? null : number.longValueExact();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private Long parsePositiveLong(Object value) {
        Long parsed = parseIntegral(value);
        return parsed == null || parsed <= 0 ? null : parsed;
    }

    private String buildDiff(String requestType, Long engineerId, Map<String, Object> payload) {
        Map<String, Object> diff = new LinkedHashMap<>();
        switch (requestType) {
            case TYPE_PROFILE -> {
                Engineer engineer = engineerOrThrow(engineerId);
                for (Map.Entry<String, Object> e : payload.entrySet()) {
                    Object before = fieldValue(engineer, e.getKey());
                    Object after = e.getValue();
                    if (!Objects.equals(before, after)) {
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("before", before);
                        row.put("after", after);
                        diff.put(e.getKey(), row);
                    }
                }
            }
            case TYPE_SKILL -> diff.put("skills", SkillChangeDiff.diffItem(
                    currentSkillsText(engineerId), payloadSkillsText(payload)));
            case TYPE_CAREER -> diff.put("careers", payload.get("careers"));
            default -> {
            }
        }
        return writeJson(diff);
    }

    /** 現在のスキル一覧（変更前）をスキル名入りの可読表現にする（#736）。 */
    private String currentSkillsText(Long engineerId) {
        return SkillChangeDiff.join(engineerSkillService.listDetail(engineerId).stream()
                .map(skill -> SkillChangeDiff.formatOne(skill.getSkillName(),
                        skill.getProficiency(), skill.getExperienceYears()))
                .toList());
    }

    /** 申請payloadのスキル一覧（変更後）をスキル名入りの可読表現にする（#736）。 */
    private String payloadSkillsText(Map<String, Object> payload) {
        if (!(payload.get("skills") instanceof List<?> list)) {
            return "";
        }
        Map<Long, String> names = skillNamesOf(list);
        List<String> rows = new java.util.ArrayList<>();
        for (Object item : list) {
            if (item instanceof Map<?, ?> m) {
                Long skillId = parsePositiveLong(m.get("skillId"));
                rows.add(SkillChangeDiff.formatOne(
                        skillId == null ? null : names.getOrDefault(skillId, "スキルID " + skillId),
                        m.get("proficiency"), m.get("experienceYears")));
            }
        }
        return SkillChangeDiff.join(rows);
    }

    private Map<Long, String> skillNamesOf(List<?> skills) {
        List<Long> ids = skills.stream()
                .filter(item -> item instanceof Map<?, ?>)
                .map(item -> parsePositiveLong(((Map<?, ?>) item).get("skillId")))
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        List<SkillTag> tags = skillTagMapper.selectBatchIds(ids);
        return (tags == null ? List.<SkillTag>of() : tags).stream()
                .collect(Collectors.toMap(SkillTag::getId, SkillTag::getSkillName, (a, b) -> a));
    }

    private Object fieldValue(Engineer engineer, String field) {
        try {
            var method = Engineer.class.getMethod("get" + Character.toUpperCase(field.charAt(0)) + field.substring(1));
            return method.invoke(engineer);
        } catch (Exception e) {
            return null;
        }
    }

    private List<EngineerCareer> sortedCareers(Long engineerId) {
        return engineerCareerMapper.selectList(new LambdaQueryWrapper<EngineerCareer>()
                .eq(EngineerCareer::getEngineerId, engineerId)
                .orderByDesc(EngineerCareer::getPeriodFrom));
    }

    private List<PublicContract> currentPublicContracts(Long engineerId) {
        List<Contract> contracts = contractMapper.selectListForTenant(new LambdaQueryWrapper<Contract>()
                .eq(Contract::getEngineerId, engineerId)
                .eq(Contract::getStatus, "稼動中")
                .orderByAsc(Contract::getStartDate),
                com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext());
        return contracts.stream().map(c -> {
            String customerName = null;
            if (c.getCustomerId() != null) {
                var customer = customerMapper.selectById(c.getCustomerId());
                customerName = customer == null ? null : customer.getCompanyName();
            }
            String projectName = null;
            if (c.getProjectId() != null) {
                var project = projectMapper.selectById(c.getProjectId());
                projectName = project == null ? null : project.getProjectName();
            }
            return new PublicContract(c.getContractNo(), projectName, customerName, c.getStartDate(), c.getEndDate(),
                    c.getContractType(), c.getStatus(), c.getJobDescription(), c.getWorkLocation());
        }).toList();
    }

    private DocumentLink latestConfirmedLink(Long engineerId) {
        return documentLinkMapper.selectList(new LambdaQueryWrapper<DocumentLink>()
                        .eq(DocumentLink::getTargetType, "ENGINEER")
                        .eq(DocumentLink::getTargetId, engineerId)
                        .isNotNull(DocumentLink::getSkillSheetConfirmedAt)
                        .orderByDesc(DocumentLink::getSkillSheetConfirmedAt)
                        .last("LIMIT 1"))
                .stream().findFirst().orElse(null);
    }

    private String fingerprint(Engineer engineer, List<SkillSheetSkillRow> skills, List<SkillSheetCareerRow> careers) {
        StringBuilder sb = new StringBuilder();
        sb.append(engineer.getId()).append('|').append(engineer.getUpdatedAt());
        sb.append("|skills=").append(writeJson(skills.stream()
                .sorted(java.util.Comparator.comparing(s -> String.valueOf(s.experienceYears())))
                .toList()));
        sb.append("|careers=").append(writeJson(careers.stream()
                .sorted(java.util.Comparator.comparing(SkillSheetCareerRow::projectName,
                        java.util.Comparator.nullsLast(String::compareTo)))
                .toList()));
        return sha256(sb.toString());
    }

    private String sha256(String value) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256が利用できません", e);
        }
    }

    private String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private EngineerChangeRequest requireOwned(Long engineerId, Long id) {
        if (id == null || engineerId == null) {
            throw BusinessException.of(404, "error.changeRequest.notFound");
        }
        EngineerChangeRequest request = changeRequestMapper.selectOne(new LambdaQueryWrapper<EngineerChangeRequest>()
                .eq(EngineerChangeRequest::getId, id)
                .eq(EngineerChangeRequest::getEngineerId, engineerId));
        if (request == null) {
            throw BusinessException.of(404, "error.changeRequest.notFound");
        }
        return request;
    }

    private EngineerChangeRequest require(Long id) {
        EngineerChangeRequest request = id == null ? null : changeRequestMapper.selectById(id);
        if (request == null) {
            throw BusinessException.of(404, "error.changeRequest.notFound");
        }
        return request;
    }

    private Engineer engineerOrThrow(Long engineerId) {
        Engineer engineer = engineerId == null ? null : engineerMapper.selectById(engineerId);
        if (engineer == null) {
            throw BusinessException.of(404, "error.engineer.notFound");
        }
        return engineer;
    }

    private ApprovalRequest approvalOf(EngineerChangeRequest request) {
        if (request.getApprovalRequestId() == null) {
            return null;
        }
        return approvalRequestMapper.selectByIdAndTenant(request.getApprovalRequestId(),
                com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext());
    }

    /** 管理画面の母集団（design §6.2）: HR/管理者=全件(null)、マネージャー=組織scope配下。 */
    private Set<Long> managementScopeEngineerIds() {
        String role = SecurityUtils.currentRole();
        if (!Set.of("HR", "管理者", "マネージャー").contains(role)) {
            throw BusinessException.of(403, "error.accessDenied");
        }
        if ("HR".equals(role) || "管理者".equals(role) || organizationScopeService.hasFullAccess()) {
            return null;
        }
        Set<Long> allowed = organizationScopeService.allowedEngineerIds(LocalDate.now(clock));
        return allowed == null ? Set.of() : new HashSet<>(allowed);
    }

    private Page<ChangeRequestDto> toDtoPage(Page<EngineerChangeRequest> page, boolean withEngineerName) {
        Set<Long> approvalIds = page.getRecords().stream()
                .map(EngineerChangeRequest::getApprovalRequestId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, ApprovalRequest> approvals = approvalIds.isEmpty() ? Map.of()
                : approvalRequestMapper.selectList(new LambdaQueryWrapper<ApprovalRequest>()
                        .in(ApprovalRequest::getId, approvalIds)
                        .eq(ApprovalRequest::getTenantId,
                                com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext())).stream()
                .collect(Collectors.toMap(ApprovalRequest::getId, Function.identity()));
        Map<Long, String> names = withEngineerName
                ? engineerNamesOf(page.getRecords().stream()
                        .map(EngineerChangeRequest::getEngineerId).collect(Collectors.toSet()))
                : Map.of();
        Map<Long, String> approvalComments = approvalCommentsOf(approvals.values());
        List<ChangeRequestDto> dtos = page.getRecords().stream()
                .map(r -> toDto(r, r.getApprovalRequestId() == null ? null : approvals.get(r.getApprovalRequestId()),
                        names.get(r.getEngineerId()), false,
                        r.getApprovalRequestId() == null ? null : approvalComments.get(r.getApprovalRequestId())))
                .toList();
        Page<ChangeRequestDto> result = new Page<>(page.getCurrent(), page.getSize(), page.getTotal());
        result.setRecords(dtos);
        return result;
    }

    private Map<Long, String> engineerNamesOf(Set<Long> engineerIds) {
        if (engineerIds.isEmpty()) {
            return Map.of();
        }
        return engineerMapper.selectBatchIds(engineerIds).stream()
                .collect(Collectors.toMap(Engineer::getId,
                        e -> e.getFullName() == null ? "" : e.getFullName()));
    }

    private String engineerNameOf(Long engineerId) {
        if (engineerId == null) {
            return null;
        }
        Engineer engineer = engineerMapper.selectById(engineerId);
        return engineer == null ? null : engineer.getFullName();
    }

    private ChangeRequestDto toDto(EngineerChangeRequest request, ApprovalRequest approval, String engineerName) {
        return toDto(request, approval, engineerName, false);
    }

    private ChangeRequestDto toDto(EngineerChangeRequest request, ApprovalRequest approval, String engineerName,
                                   boolean resolveSkillNames) {
        String approvalComment = approval == null ? null
                : approvalCommentsOf(List.of(approval)).get(approval.getId());
        return toDto(request, approval, engineerName, resolveSkillNames, approvalComment);
    }

    private ChangeRequestDto toDto(EngineerChangeRequest request, ApprovalRequest approval, String engineerName,
                                   boolean resolveSkillNames, String approvalComment) {
        String approvalStatus = approval == null ? null : approval.getStatus();
        // 状態列は導出状態で出す（#1707）。却下・差戻し・競合で終わった申請を「申請中」と出さない。
        String status = effectiveStatus(request, approvalStatus);
        boolean unappliedApproved = STATUS_APPROVED.equals(status)
                && request.getAppliedAt() == null;
        return new ChangeRequestDto(request.getId(), request.getRequestType(), status,
                request.getPayloadJson(), request.getDiffJson(), request.getReason(), request.getAttachmentDocumentId(),
                request.getApprovalRequestId(), approvalStatus, approvalComment,
                request.getAppliedAt(), unappliedApproved, request.getCreatedAt(), engineerName,
                resolveSkillNames ? skillNamesOf(request) : Map.of());
    }

    /** 差戻し・却下の理由（#1152）。再申請後に古い理由が残らないよう、その2状態のときだけ出す。 */
    private Map<Long, String> approvalCommentsOf(java.util.Collection<ApprovalRequest> approvals) {
        List<Long> ids = approvals.stream()
                .filter(a -> "rejected".equals(a.getStatus()) || "returned".equals(a.getStatus()))
                .map(ApprovalRequest::getId)
                .toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        return com.ses.service.approval.ApprovalActionComments.latestRejectOrReturnComments(
                approvalActionMapper,
                com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext(), ids);
    }

    /**
     * payload/diff 内の skillId をスキルマスタの名前へ解決する（#612）。
     * スキルタグはtenant共通マスタ（tenant列なし）のためIDで引く。マスタから消えたIDは
     * 名前を出さず、画面側で従来どおりID表示へfallbackさせる（値を黙って消さない）。
     */
    private Map<Long, String> skillNamesOf(EngineerChangeRequest request) {
        Set<Long> skillIds = new HashSet<>();
        collectSkillIds(request.getPayloadJson(), skillIds);
        collectSkillIds(request.getDiffJson(), skillIds);
        if (skillIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, String> names = new LinkedHashMap<>();
        for (SkillTag tag : skillTagMapper.selectBatchIds(skillIds)) {
            if (tag.getId() != null && tag.getSkillName() != null && !tag.getSkillName().isBlank()) {
                names.put(tag.getId(), tag.getSkillName());
            }
        }
        return names;
    }

    private void collectSkillIds(String json, Set<Long> skillIds) {
        if (json == null || json.isBlank()) {
            return;
        }
        try {
            collectSkillIds(objectMapper.readTree(json), skillIds);
        } catch (JsonProcessingException e) {
            // 壊れたJSONで詳細表示全体を落とさない（名前解決だけを諦める）
        }
    }

    private void collectSkillIds(com.fasterxml.jackson.databind.JsonNode node, Set<Long> skillIds) {
        if (node == null) {
            return;
        }
        if (node.isObject()) {
            node.fields().forEachRemaining(field -> {
                if ("skillId".equals(field.getKey()) && field.getValue().isNumber()) {
                    skillIds.add(field.getValue().longValue());
                } else if ("skillId".equals(field.getKey()) && field.getValue().isTextual()) {
                    // 文字列で保存された skillId（"25"）も名前解決の対象にする（#612）。
                    parseSkillId(field.getValue().asText()).ifPresent(skillIds::add);
                } else {
                    collectSkillIds(field.getValue(), skillIds);
                }
            });
        } else if (node.isArray()) {
            node.forEach(child -> collectSkillIds(child, skillIds));
        }
    }

    /** 正の整数として解釈できる文字列だけを skillId とみなす（"25" は可、"0"/"-1"/"abc" は不可）。 */
    private java.util.Optional<Long> parseSkillId(String text) {
        if (text == null) {
            return java.util.Optional.empty();
        }
        String trimmed = text.trim();
        if (!trimmed.matches("[0-9]+")) {
            return java.util.Optional.empty();
        }
        try {
            long value = Long.parseLong(trimmed);
            return value > 0 ? java.util.Optional.of(value) : java.util.Optional.empty();
        } catch (NumberFormatException e) {
            return java.util.Optional.empty();
        }
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("変更申請JSONのシリアライズに失敗しました", e);
        }
    }

    private int value(Integer version) {
        return version == null ? 0 : version;
    }
}
