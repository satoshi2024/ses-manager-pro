package com.ses.service.servicedesk.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.LogRedaction;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.portal.PortalCsatCreateRequest;
import com.ses.dto.portal.PortalServiceCommentDto;
import com.ses.dto.portal.PortalAttachmentResponse;
import com.ses.dto.portal.PortalServiceRequestDto;
import com.ses.dto.servicedesk.ServiceCommentCreateRequest;
import com.ses.dto.servicedesk.ServiceCommentDto;
import com.ses.dto.servicedesk.ServiceDeskOwnerOptionDto;
import com.ses.dto.servicedesk.ServiceRequestCreateRequest;
import com.ses.dto.servicedesk.ServiceRequestDto;
import com.ses.dto.servicedesk.ServiceRequestStatusChangeRequest;
import com.ses.dto.servicedesk.ServiceRequestUpdateRequest;
import com.ses.dto.servicedesk.ServiceSlaClockDto;
import com.ses.dto.servicedesk.ServiceStateEventDto;
import com.ses.entity.CostCenter;
import com.ses.entity.Contract;
import com.ses.entity.Customer;
import com.ses.entity.CustomerContact;
import com.ses.entity.CustomerCsat;
import com.ses.entity.Engineer;
import com.ses.entity.PortalUser;
import com.ses.entity.Project;
import com.ses.entity.ServiceComment;
import com.ses.entity.ServiceRequest;
import com.ses.entity.ServiceSlaClock;
import com.ses.entity.ServiceSlaPolicy;
import com.ses.entity.ServiceStateEvent;
import com.ses.entity.SysUser;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.CostCenterMapper;
import com.ses.mapper.CustomerContactMapper;
import com.ses.mapper.CustomerCsatMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.PortalUserMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.mapper.ServiceCommentMapper;
import com.ses.mapper.ServiceRequestMapper;
import com.ses.mapper.ServiceRequestSequenceMapper;
import com.ses.mapper.ServiceSlaClockMapper;
import com.ses.mapper.ServiceSlaPolicyMapper;
import com.ses.mapper.ServiceStateEventMapper;
import com.ses.mapper.ServiceRequestSequenceMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.security.DataScopeService;
import com.ses.service.security.CustomerScopeResolver;
import com.ses.service.security.TenantOwnershipResolver;
import com.ses.service.servicedesk.ServiceDeskAssigneeEligibility;
import com.ses.service.servicedesk.ServiceRequestService;
import com.ses.service.servicedesk.ServiceSlaCalculator;
import com.ses.service.servicedesk.ServiceDeskExecutionContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class ServiceRequestServiceImpl implements ServiceRequestService {

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private CustomerScopeResolver customerScopeResolver;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ServiceRequestSequenceMapper requestSequenceMapper;

    /**
     * 顧客ポータルへ出してよい問い合わせの範囲。portal経路（一覧・詳細・返信・CSAT）だけが使い、内部経路は使わない。
     * 既存constructorを保つためfield injectionにする。未注入ならportal起票のみ（fail-closed）。
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.servicedesk.PortalServiceRequestVisibilityPolicy portalVisibilityPolicy;

    /**
     * 担当者適格性（顧客scope + service-desk menu、#333）。既存constructorを保つため
     * field injectionにする。未注入時は {@link #roleMenuMapper} 等から組み立てる。
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ServiceDeskAssigneeEligibility assigneeEligibility;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.RoleMenuMapper roleMenuMapper;

    /** portal詳細の添付一覧用。既存constructorを保つためfield injectionにする（未注入時は空一覧）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.ServiceAttachmentLinkMapper attachmentLinkMapper;

    private final ServiceRequestMapper serviceRequestMapper;
    private final ServiceRequestSequenceMapper sequenceMapper;
    private final ServiceSlaPolicyMapper slaPolicyMapper;
    private final ServiceSlaClockMapper slaClockMapper;
    private final ServiceCommentMapper commentMapper;
    private final ServiceStateEventMapper stateEventMapper;
    private final CustomerCsatMapper csatMapper;
    private final CustomerMapper customerMapper;
    private final CustomerContactMapper contactMapper;
    private final ContractMapper contractMapper;
    private final CostCenterMapper costCenterMapper;
    private final ProjectMapper projectMapper;
    private final EngineerMapper engineerMapper;
    private final SysUserMapper sysUserMapper;
    private final PortalUserMapper portalUserMapper;
    private final ServiceSlaCalculator slaCalculator;
    private final DataScopeService dataScopeService;
    private final Clock clock;
    private final TenantOwnershipResolver tenantOwnershipResolver;

    private static final Set<String> VALID_CATEGORIES = Set.of(
            "CONTRACT", "BILLING", "ATTENDANCE", "QUALITY", "SYSTEM", "OTHER"
    );

    private static final Set<String> VALID_PRIORITIES = Set.of(
            "P0", "P1", "P2", "P3"
    );

    private static final Set<String> VALID_CHANNELS = Set.of(
            "PORTAL", "EMAIL", "PHONE", "MEETING", "INTERNAL"
    );

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ServiceRequest createRequest(ServiceRequestCreateRequest req, Long actorUserId, boolean isPortal, Long portalUserId) {
        return createRequest(req, isPortal, portalUserId,
                legacyContext(actorUserId, isPortal, portalUserId));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ServiceRequest createRequest(ServiceRequestCreateRequest req, boolean isPortal, Long portalUserId,
                                        ServiceDeskExecutionContext executionContext) {
        if (!VALID_CATEGORIES.contains(req.getCategory())) {
            throw BusinessException.of(400, "error.serviceDesk.invalidCategory");
        }
        if (!VALID_PRIORITIES.contains(req.getPriority())) {
            throw BusinessException.of(400, "error.serviceDesk.invalidPriority");
        }

        requireExecutionContext(executionContext);

        String tenantId = currentTenant();
        if (!tenantId.equals(executionContext.tenantId().trim())) {
            throw BusinessException.of(403, "error.tenant.mismatch");
        }

        // チャネルの検証およびポータル強制上書き
        String effectiveChannel;
        if (isPortal) {
            effectiveChannel = "PORTAL";
        } else {
            effectiveChannel = StringUtils.hasText(req.getChannel()) ? req.getChannel().trim() : "INTERNAL";
            if (!VALID_CHANNELS.contains(effectiveChannel)) {
                throw BusinessException.of(400, "error.serviceDesk.invalidChannel");
            }
        }

        Customer customer = tenantOwnershipResolver != null
                ? tenantOwnershipResolver.selectCustomer(tenantId, req.getCustomerId())
                : customerMapper.selectById(req.getCustomerId());
        if (customer == null || Integer.valueOf(1).equals(customer.getDeletedFlag())) {
            throw BusinessException.of(404, "error.serviceDesk.customerNotFound");
        }

        if (!isPortal) {
            assertInternalCustomerAllowed(req.getCustomerId());
        }

        validateLinkedEntities(tenantId, req.getCustomerId(), req.getContactId(), req.getContractId(),
                req.getProjectId(), req.getEngineerId(), isPortal);

        // 担当者検証 (ポータル起票時は常にnull。内部起票時は存在・有効・適格ロールに加え、
        // 当該顧客を閲覧できるか（顧客scope + service-desk menu）まで検証する、#333)
        Long effectiveOwnerUserId = isPortal ? null : req.getOwnerUserId();
        validateOwnerUser(effectiveOwnerUserId, req.getCustomerId());

        executionContext = bindCalendarScope(executionContext, req.getCustomerId(), req.getContractId());

        // SLA ポリシー取得（存在しない場合は起票トランザクションを即時fail-closedロールバック）
        ServiceSlaPolicy policy = getActivePolicy(req.getPriority());
        if (policy == null) {
            throw BusinessException.of(400, "error.serviceDesk.slaPolicyNotFound");
        }

        LocalDateTime now = executionContext.occurredAt().atZone(executionContext.zoneId()).toLocalDateTime();
        String requestNo = generateRequestNo(now, executionContext.tenantId());
        Long effectiveActorId = isPortal ? portalUserId : executionContext.actorId();

        ServiceRequest serviceRequest = ServiceRequest.builder()
                .tenantId(executionContext.tenantId())
                .requestNo(requestNo)
                .customerId(req.getCustomerId())
                .contactId(req.getContactId())
                .contractId(req.getContractId())
                .projectId(req.getProjectId())
                .engineerId(req.getEngineerId())
                .category(req.getCategory())
                .priority(req.getPriority())
                .channel(effectiveChannel)
                .subject(req.getSubject())
                .description(req.getDescription())
                .ownerUserId(effectiveOwnerUserId)
                .status("RECEIVED")
                .reopenCount(0)
                .portalUserId(isPortal ? portalUserId : null)
                .createdBy(isPortal ? null : effectiveActorId)
                .version(0)
                .createdAt(now)
                .updatedAt(now)
                .build();

        try {
            serviceRequestMapper.insert(serviceRequest);

            LocalDateTime responseDeadline = slaCalculator.calculateDeadline(executionContext.occurredAt(),
                    policy.getResponseTimeHours(), policy, executionContext.organizationId(),
                    executionContext.legalEntityId(), executionContext.zoneId(), serviceRequest.getId())
                    .atZone(executionContext.zoneId()).toLocalDateTime();
            LocalDateTime resolveDeadline = slaCalculator.calculateDeadline(executionContext.occurredAt(),
                    policy.getResolveTimeHours(), policy, executionContext.organizationId(),
                    executionContext.legalEntityId(), executionContext.zoneId(), serviceRequest.getId())
                    .atZone(executionContext.zoneId()).toLocalDateTime();

            ServiceSlaClock slaClock = ServiceSlaClock.builder()
                    .serviceRequestId(serviceRequest.getId())
                    .roundNo(1)
                    .policyId(policy.getId())
                    .responseDeadline(responseDeadline)
                    .resolveDeadline(resolveDeadline)
                    .responseBreached(false)
                    .responseBreachedAt(null)
                    .resolveBreached(false)
                    .resolveBreachedAt(null)
                    .totalPauseMinutes(0)
                    .status("RUNNING")
                    .version(0)
                    .createdAt(now)
                    .updatedAt(now)
                    .build();
            slaClockMapper.insert(slaClock);

            // 初期監査イベント記録
            ServiceStateEvent event = ServiceStateEvent.builder()
                    .serviceRequestId(serviceRequest.getId())
                    .roundNo(1)
                    .fromStatus(null)
                    .toStatus("RECEIVED")
                    .reason("新規起票")
                    .actorType(executionContext.actorType())
                    .actorId(effectiveActorId != null ? effectiveActorId : 0L)
                    .actorName(StringUtils.hasText(executionContext.actorName()) ? executionContext.actorName()
                            : (isPortal ? resolvePortalUserName(portalUserId) : resolveUserName(effectiveActorId)))
                    .createdAt(now)
                    .build();
            stateEventMapper.insert(event);

            return serviceRequest;
        } catch (BusinessException be) {
            throw be;
        } catch (DuplicateKeyException dke) {
            // DB例外のmessageは一意制約の値（Duplicate entry '...'）やSQLを含み得るため、型と件数だけの安全な要約を出す
            // （RB-I18N P3-N2-7）。応答の文言もkeyで返し、例外の内容を含めない。
            log.warn("サービスリクエスト起票で一意制約違反が発生しました: {}", LogRedaction.safeThrowableSummary(dke));
            throw BusinessException.of(409, "service.request.numberConflict");
        } catch (TransientDataAccessException tdae) {
            log.warn("サービスリクエスト起票でトランザクション競合が発生しました: {}", LogRedaction.safeThrowableSummary(tdae));
            throw BusinessException.of(503, "service.request.temporarilyUnavailable");
        } catch (DataAccessException dae) {
            log.error("サービスリクエスト起票でDB例外が発生しました: {}", LogRedaction.safeThrowableSummary(dae));
            throw BusinessException.of(503, "service.request.registerFailed");
        }
    }

    /** 理由を入力しなかった状態変更の記録（状態イベントのreason。「新規起票」等と同じく既定の理由は日本語で持つ）。 */
    static final String DEFAULT_STATUS_CHANGE_REASON = "ステータス更新";

    @Override
    @Transactional(readOnly = true)
    public ServiceRequestDto getInternalDetail(Long id) {
        ServiceRequest req = serviceRequestMapper.selectByIdAndTenant(id, currentTenant());
        if (req == null || !currentTenant().equals(req.getTenantId())) {
            throw BusinessException.of(404, "error.serviceDesk.requestNotFound");
        }
        assertInternalCustomerAllowed(req.getCustomerId());

        return convertToInternalDto(req, true);
    }

    @Override
    @Transactional(readOnly = true)
    public PortalServiceRequestDto getPortalDetail(Long id, Long customerId) {
        ServiceRequest req = serviceRequestMapper.selectByIdAndTenant(id, currentTenant());
        if (req == null || !currentTenant().equals(req.getTenantId()) || !Objects.equals(req.getCustomerId(), customerId)
                || !isPortalVisible(req)) {
            // 他社・存在しない・portalへ出さない範囲（初回リリース中の社内登録分等）は同じ404で秘匿
            throw BusinessException.of(404, "error.serviceDesk.requestNotFound");
        }

        return convertToPortalDto(req, true);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<ServiceRequestDto> searchInternalRequests(int page, int size, String keyword, String status,
                                                          String priority, String category, Long customerId) {
        // 負・0のsizeによる全件取得を防ぎ、上限を全体のmaxLimitにそろえる（P3-N2-3）。
        Page<ServiceRequest> mpPage = com.ses.common.util.PageUtils.safePage(page, size);
        LambdaQueryWrapper<ServiceRequest> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(ServiceRequest::getTenantId, currentTenant());

        if (customerId != null) {
            assertInternalCustomerAllowed(customerId);
            wrapper.eq(ServiceRequest::getCustomerId, customerId);
        } else {
            Set<Long> allowed = resolvedCustomerIds();
            if (allowed == null) {
                // all件可視
            } else {
                if (allowed.isEmpty()) {
                    return new Page<>(mpPage.getCurrent(), mpPage.getSize(), 0);
                }
                wrapper.in(ServiceRequest::getCustomerId, allowed);
            }
        }

        if (StringUtils.hasText(status)) {
            wrapper.eq(ServiceRequest::getStatus, status);
        }
        if (StringUtils.hasText(priority)) {
            wrapper.eq(ServiceRequest::getPriority, priority);
        }
        if (StringUtils.hasText(category)) {
            wrapper.eq(ServiceRequest::getCategory, category);
        }
        if (StringUtils.hasText(keyword)) {
            wrapper.and(w -> w.like(ServiceRequest::getRequestNo, keyword)
                    .or().like(ServiceRequest::getSubject, keyword)
                    .or().like(ServiceRequest::getDescription, keyword));
        }

        wrapper.orderByDesc(ServiceRequest::getId);

        Page<ServiceRequest> result = serviceRequestMapper.selectPage(mpPage, wrapper);
        List<ServiceRequestDto> dtos = result.getRecords().stream()
                .map(req -> convertToInternalDto(req, false))
                .collect(Collectors.toList());

        Page<ServiceRequestDto> dtoPage = new Page<>(result.getCurrent(), result.getSize(), result.getTotal());
        dtoPage.setRecords(dtos);
        return dtoPage;
    }

    @Override
    @Transactional(readOnly = true)
    public Page<PortalServiceRequestDto> searchPortalRequests(int page, int size, String keyword, String status, Long customerId) {
        if (customerId == null) {
            throw BusinessException.of(400, "error.serviceDesk.customerOrganizationRequired");
        }

        Page<ServiceRequest> mpPage = com.ses.common.util.PageUtils.safePage(page, size);
        LambdaQueryWrapper<ServiceRequest> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(ServiceRequest::getTenantId, currentTenant());
        wrapper.eq(ServiceRequest::getCustomerId, customerId);
        // portalへ出してよい範囲（portal起票、または公開開始時刻以降の作成）だけに絞る。件数もこの範囲で数える。
        portalVisibility().restrict(wrapper, com.ses.service.accounting.AccountingTenantContextHolder.getZoneId());

        if (StringUtils.hasText(status)) {
            wrapper.eq(ServiceRequest::getStatus, status);
        }
        if (StringUtils.hasText(keyword)) {
            wrapper.and(w -> w.like(ServiceRequest::getRequestNo, keyword)
                    .or().like(ServiceRequest::getSubject, keyword));
        }

        wrapper.orderByDesc(ServiceRequest::getId);

        Page<ServiceRequest> result = serviceRequestMapper.selectPage(mpPage, wrapper);
        List<PortalServiceRequestDto> dtos = result.getRecords().stream()
                .map(req -> convertToPortalDto(req, false))
                .collect(Collectors.toList());

        Page<PortalServiceRequestDto> dtoPage = new Page<>(result.getCurrent(), result.getSize(), result.getTotal());
        dtoPage.setRecords(dtos);
        return dtoPage;
    }

    /**
     * 担当者候補。顧客文脈が無い呼び出し（起票画面で顧客未選択の初期表示・起票後のリセット）は
     * 残す: 顧客選択時に候補は顧客scopeで引き直され、選択済み担当者が外れれば未割当に戻り、
     * 最終担保は割当検証（{@link #validateOwnerUser}）が顧客scope + menu適格性で行うため、
     * 文脈なし候補から割当できない担当者が確定することはない。開示範囲は次のとおりに絞る。
     * <ul>
     *   <li>呼出し側は管理者・営業・マネージャーだけ（SecurityConfig の静的境界と
     *       service-desk action権限に加えたservice層の二重防御。認証文脈が無い内部呼出しは除く）。</li>
     *   <li>候補は自tenantの有効な管理者・営業・マネージャーのうち menu適格者だけ。
     *       顧客文脈がある場合はさらに顧客scopeで絞る。</li>
     *   <li>返すのは id・氏名・役割だけで、username等の余分な項目は開示しない。</li>
     * </ul>
     */
    @Override
    @Transactional(readOnly = true)
    public List<ServiceDeskOwnerOptionDto> ownerOptions(Long customerId) {
        String tenantId = currentTenant();
        String callerRole = SecurityUtils.currentRole();
        if (callerRole != null && !Set.of("管理者", "営業", "マネージャー").contains(callerRole)) {
            throw BusinessException.of(403, "error.forbidden");
        }
        if (customerId != null) {
            // 顧客が特定できる文脈では、その顧客を閲覧できる呼出し側にだけ候補を絞って返す
            // （他顧客のscope所属を候補の有無から推測させない）。
            assertInternalCustomerAllowed(customerId);
        }
        ServiceDeskAssigneeEligibility eligibility = assigneeEligibility();
        List<ServiceDeskOwnerOptionDto> options = new java.util.ArrayList<>();
        for (String role : List.of("管理者", "営業", "マネージャー")) {
            List<SysUser> users = sysUserMapper.selectActiveByRoleAndTenant(role, tenantId);
            if (users == null) {
                continue;
            }
            for (SysUser user : users) {
                // 顧客文脈では顧客scopeまで、無い場合はmenu適格性までで絞る（#333）。
                // usernameは開示せず、氏名と役割だけを返す。
                boolean eligible = customerId != null
                        ? eligibility.isEligible(user, customerId, tenantId)
                        : eligibility.isMenuEligible(user, tenantId);
                if (eligible) {
                    options.add(new ServiceDeskOwnerOptionDto(user.getId(), user.getRealName(), user.getRole()));
                }
            }
        }
        options.sort(java.util.Comparator.comparing(ServiceDeskOwnerOptionDto::realName,
                java.util.Comparator.nullsLast(String::compareTo)));
        return options;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateRequest(Long id, ServiceRequestUpdateRequest req) {
        if (req == null || req.getVersion() == null) {
            throw BusinessException.of(400, "error.serviceDesk.versionRequired");
        }
        ServiceRequest existing = serviceRequestMapper.selectByIdAndTenant(id, currentTenant());
        if (existing == null || !currentTenant().equals(existing.getTenantId())) {
            throw BusinessException.of(404, "error.serviceDesk.requestNotFound");
        }
        assertInternalCustomerAllowed(existing.getCustomerId());

        // 部分更新（#333）: 未送信項目は既存値を保持し、明示nullだけをクリアする。
        // builder等のプログラム経由（presentFieldsが空）では非nullの指定値を適用する。
        Long contactId = effective(req, "contactId", req.getContactId(), existing.getContactId());
        Long contractId = effective(req, "contractId", req.getContractId(), existing.getContractId());
        Long projectId = effective(req, "projectId", req.getProjectId(), existing.getProjectId());
        Long engineerId = effective(req, "engineerId", req.getEngineerId(), existing.getEngineerId());
        String category = effective(req, "category", req.getCategory(), existing.getCategory());
        String priority = effective(req, "priority", req.getPriority(), existing.getPriority());
        String subject = effective(req, "subject", req.getSubject(), existing.getSubject());
        String description = effective(req, "description", req.getDescription(), existing.getDescription());
        Long ownerUserId = effective(req, "ownerUserId", req.getOwnerUserId(), existing.getOwnerUserId());

        if (!VALID_CATEGORIES.contains(category)) {
            throw BusinessException.of(400, "error.serviceDesk.invalidCategory");
        }
        if (!VALID_PRIORITIES.contains(priority)) {
            throw BusinessException.of(400, "error.serviceDesk.invalidPriority");
        }
        if (!StringUtils.hasText(subject)) {
            throw BusinessException.of(400, "error.serviceDesk.subjectRequired");
        }
        if (subject.length() > 255) {
            throw BusinessException.of(400, "error.serviceDesk.subjectTooLong");
        }
        if (!StringUtils.hasText(description)) {
            throw BusinessException.of(400, "error.serviceDesk.descriptionRequired");
        }

        // 紐付けは変更された項目だけを再検証する（#333）。既存の紐付けに不整合が残っていても、
        // 担当者・件名だけの修正が塞がれないようにするため。未変更項目は既存値をそのまま保持する。
        validateChangedLinkedEntities(currentTenant(), existing, contactId, contractId, projectId, engineerId);
        // 担当者は変更された時だけ検証する（顧客scope + menu適格性込み、#333）。
        // 既存担当者が無効化・scope外になっていても、未変更のまま件名だけの更新を止めない。
        if (!Objects.equals(ownerUserId, existing.getOwnerUserId())) {
            validateOwnerUser(ownerUserId, existing.getCustomerId());
        }

        int expectedVersion = req.getVersion();
        int updated = serviceRequestMapper.update(null, new LambdaUpdateWrapper<ServiceRequest>()
                .eq(ServiceRequest::getId, id)
                .eq(ServiceRequest::getTenantId, currentTenant())
                .eq(ServiceRequest::getVersion, expectedVersion)
                .set(ServiceRequest::getContactId, contactId)
                .set(ServiceRequest::getContractId, contractId)
                .set(ServiceRequest::getProjectId, projectId)
                .set(ServiceRequest::getEngineerId, engineerId)
                .set(ServiceRequest::getCategory, category)
                .set(ServiceRequest::getPriority, priority)
                .set(ServiceRequest::getSubject, subject)
                .set(ServiceRequest::getDescription, description)
                .set(ServiceRequest::getOwnerUserId, ownerUserId)
                .set(ServiceRequest::getUpdatedBy, SecurityUtils.currentUserId())
                .set(ServiceRequest::getUpdatedAt, LocalDateTime.now(clock))
                .set(ServiceRequest::getVersion, expectedVersion + 1));
        if (updated != 1) {
            throw BusinessException.of(409, "error.serviceDesk.staleReload");
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void changeStatus(Long id, ServiceRequestStatusChangeRequest req, Long actorId, String actorType, String actorName) {
        // 既存のservice直呼び出し互換でも、クライアントのexpectedVersionを省略した更新は許可しない。
        if (req == null || req.getVersion() == null) {
            throw BusinessException.of(400, "error.serviceDesk.versionRequired");
        }
        changeStatus(id, req, legacyContext(actorId, "PORTAL_USER".equals(actorType), actorId,
                actorType, actorName, null, null));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void changeStatus(Long id, ServiceRequestStatusChangeRequest req,
                             ServiceDeskExecutionContext executionContext) {
        if (req == null || req.getVersion() == null) {
            throw BusinessException.of(400, "error.serviceDesk.versionRequired");
        }
        requireExecutionContext(executionContext);
        ServiceRequest existing = serviceRequestMapper.selectByIdAndTenant(id, currentTenant());
        if (existing == null || !currentTenant().equals(existing.getTenantId())) {
            throw BusinessException.of(404, "error.serviceDesk.requestNotFound");
        }
        // クライアント指定の法人は受理せず、顧客・契約から解決した法人既定カレンダーを使う。
        executionContext = bindCalendarScope(executionContext, existing.getCustomerId(), existing.getContractId());
        if ("INTERNAL_USER".equals(executionContext.actorType())) {
            assertInternalCustomerAllowed(existing.getCustomerId());
        }

        String fromStatus = existing.getStatus();
        String requestedStatus = req.getToStatus();
        if (!isAllowedTransition(fromStatus, requestedStatus)) {
            throw BusinessException.of(409, "error.serviceDesk.transitionNotAllowed");
        }
        // 同一状態への再送は成功扱いにせず、状態機械の辺として明示的に拒否する。
        // REOPENED は保存値が IN_PROGRESS になるため、正規化前に判定する必要がある。
        if (Objects.equals(fromStatus, requestedStatus)) {
            throw BusinessException.of(409, "error.serviceDesk.sameStatusTransition");
        }
        String toStatus = "REOPENED".equals(requestedStatus) ? "IN_PROGRESS" : requestedStatus;

        int expectedVersion = req.getVersion();
        int currentVersion = existing.getVersion() != null ? existing.getVersion() : 0;
        if (expectedVersion != currentVersion) {
            throw BusinessException.of(409, "error.serviceDesk.staleReload");
        }

        LocalDateTime now = executionContext.occurredAt().atZone(executionContext.zoneId()).toLocalDateTime();
        int currentRound = existing.getReopenCount() == null ? 1 : (existing.getReopenCount() + 1);

        // SLA クロック取得
        ServiceSlaClock clockRow = slaClockMapper.selectOne(
                new LambdaQueryWrapper<ServiceSlaClock>()
                        .eq(ServiceSlaClock::getServiceRequestId, existing.getId())
                        .eq(ServiceSlaClock::getRoundNo, currentRound)
        );

        // WAITING_CUSTOMERを経由して解決・終了する場合も、停止区間を営業分だけ精算する。
        // 壁時計の経過時間を加算しないことがSLA停止の不変条件である。
        if (clockRow != null && "PAUSED".equals(clockRow.getStatus())
                && !"WAITING_CUSTOMER".equals(requestedStatus)) {
            resumePausedClock(clockRow, now, executionContext);
        }

        // ステータス別状態遷移処理
        switch (requestedStatus) {
            case "IN_PROGRESS":
                if (existing.getFirstResponseAt() == null) {
                    existing.setFirstResponseAt(now);
                }
                if (clockRow != null) {
                    if (clockRow.getFirstRespondedAt() == null) {
                        clockRow.setFirstRespondedAt(now);
                    if (clockRow.getResponseDeadline() != null && now.isAfter(clockRow.getResponseDeadline())) {
                        markResponseBreach(clockRow, now);
                        }
                    }
                }
                break;

            case "WAITING_CUSTOMER":
                if (clockRow != null && "RUNNING".equals(clockRow.getStatus())) {
                    clockRow.setStatus("PAUSED");
                    clockRow.setLastPausedAt(now);
                }
                break;

            case "RESOLVED":
                existing.setResolvedAt(now);
                if (clockRow != null) {
                    clockRow.setResolvedAt(now);
                    clockRow.setStatus("COMPLETED");
                    if (clockRow.getResolveDeadline() != null && now.isAfter(clockRow.getResolveDeadline())) {
                        markResolveBreach(clockRow, now);
                    }
                }
                break;

            case "CLOSED":
                existing.setClosedAt(now);
                if (clockRow != null && !"COMPLETED".equals(clockRow.getStatus())) {
                    clockRow.setStatus("COMPLETED");
                    if (clockRow.getResolvedAt() == null) {
                        clockRow.setResolvedAt(now);
                    }
                    if (clockRow.getResolveDeadline() != null && now.isAfter(clockRow.getResolveDeadline())) {
                        markResolveBreach(clockRow, now);
                    }
                }
                break;

            case "REOPENED":
                // 再オープン処理
                if ("RESOLVED".equals(fromStatus) || "CLOSED".equals(fromStatus)) {
                    int newReopenCount = (existing.getReopenCount() != null ? existing.getReopenCount() : 0) + 1;
                    existing.setReopenCount(newReopenCount);
                    existing.setReopenedAt(now);
                    existing.setResolvedAt(null);
                    existing.setClosedAt(null);
                    toStatus = "IN_PROGRESS";

                    // 新規ラウンド SLA クロック作成
                    ServiceSlaPolicy policy = getActivePolicy(existing.getPriority());
                    if (policy == null) {
                        throw BusinessException.of(400, "error.serviceDesk.slaPolicyNotFound");
                    }
                    LocalDateTime responseDeadline = slaCalculator.calculateDeadline(executionContext.occurredAt(),
                                policy.getResponseTimeHours(), policy, executionContext.organizationId(),
                                executionContext.legalEntityId(), executionContext.zoneId(), existing.getId())
                                .atZone(executionContext.zoneId()).toLocalDateTime();
                        LocalDateTime resolveDeadline = slaCalculator.calculateDeadline(executionContext.occurredAt(),
                                policy.getResolveTimeHours(), policy, executionContext.organizationId(),
                                executionContext.legalEntityId(), executionContext.zoneId(), existing.getId())
                                .atZone(executionContext.zoneId()).toLocalDateTime();

                        ServiceSlaClock newClock = ServiceSlaClock.builder()
                                .serviceRequestId(existing.getId())
                                .roundNo(newReopenCount + 1)
                                .policyId(policy.getId())
                                .responseDeadline(responseDeadline)
                                .resolveDeadline(resolveDeadline)
                                .responseBreached(false)
                                .responseBreachedAt(null)
                                .resolveBreached(false)
                                .resolveBreachedAt(null)
                                .totalPauseMinutes(0)
                                .status("RUNNING")
                                .version(0)
                                .createdAt(now)
                                .updatedAt(now)
                                .build();
                        slaClockMapper.insert(newClock);
                    // 旧ラウンドは履歴として不変。今回の状態変更では更新しない。
                    clockRow = null;
                }
                break;

            default:
                throw BusinessException.of(400, "error.serviceDesk.invalidStatus");
        }

        existing.setStatus(toStatus);
        existing.setUpdatedBy("INTERNAL_USER".equals(executionContext.actorType()) ? executionContext.actorId() : null);
        existing.setUpdatedAt(now);
        LambdaUpdateWrapper<ServiceRequest> requestUpdate = new LambdaUpdateWrapper<ServiceRequest>()
                .eq(ServiceRequest::getId, existing.getId())
                .eq(ServiceRequest::getTenantId, currentTenant())
                .eq(ServiceRequest::getVersion, expectedVersion)
                .eq(ServiceRequest::getStatus, fromStatus)
                .set(ServiceRequest::getStatus, existing.getStatus())
                .set(ServiceRequest::getFirstResponseAt, existing.getFirstResponseAt())
                .set(ServiceRequest::getResolvedAt, existing.getResolvedAt())
                .set(ServiceRequest::getClosedAt, existing.getClosedAt())
                .set(ServiceRequest::getReopenedAt, existing.getReopenedAt())
                .set(ServiceRequest::getReopenCount, existing.getReopenCount())
                .set(ServiceRequest::getUpdatedBy, existing.getUpdatedBy())
                .set(ServiceRequest::getUpdatedAt, existing.getUpdatedAt())
                .set(ServiceRequest::getVersion, expectedVersion + 1);
        if (serviceRequestMapper.update(null, requestUpdate) != 1) {
            throw BusinessException.of(409, "error.serviceDesk.staleStateEvent");
        }
        existing.setVersion(expectedVersion + 1);

        if (clockRow != null && !"RECEIVED".equals(toStatus)) {
            clockRow.setUpdatedAt(now);
            int clockVersion = clockRow.getVersion() != null ? clockRow.getVersion() : 0;
            LambdaUpdateWrapper<ServiceSlaClock> clockUpdate = new LambdaUpdateWrapper<ServiceSlaClock>()
                    .eq(ServiceSlaClock::getId, clockRow.getId())
                    .eq(ServiceSlaClock::getVersion, clockVersion)
                    .set(ServiceSlaClock::getFirstRespondedAt, clockRow.getFirstRespondedAt())
                    .set(ServiceSlaClock::getResponseBreached, clockRow.getResponseBreached())
                    .set(ServiceSlaClock::getResponseBreachedAt, clockRow.getResponseBreachedAt())
                    .set(ServiceSlaClock::getResolvedAt, clockRow.getResolvedAt())
                    .set(ServiceSlaClock::getResolveBreached, clockRow.getResolveBreached())
                    .set(ServiceSlaClock::getResolveBreachedAt, clockRow.getResolveBreachedAt())
                    .set(ServiceSlaClock::getTotalPauseMinutes, clockRow.getTotalPauseMinutes())
                    .set(ServiceSlaClock::getLastPausedAt, clockRow.getLastPausedAt())
                    .set(ServiceSlaClock::getResolveDeadline, clockRow.getResolveDeadline())
                    .set(ServiceSlaClock::getStatus, clockRow.getStatus())
                    .set(ServiceSlaClock::getUpdatedAt, clockRow.getUpdatedAt())
                    .set(ServiceSlaClock::getVersion, clockVersion + 1);
            if (slaClockMapper.update(null, clockUpdate) != 1) {
                throw BusinessException.of(409, "error.serviceDesk.slaClockStaleStateEvent");
            }
            clockRow.setVersion(clockVersion + 1);
        }

        Long effectiveActorId = executionContext.actorId();
        String effectiveActorName = executionContext.actorName();

        // 状態変更監査イベント記録（追記専用）
        ServiceStateEvent event = ServiceStateEvent.builder()
                .serviceRequestId(existing.getId())
                .roundNo(currentRound)
                .fromStatus(fromStatus)
                .toStatus(toStatus)
                // 理由が空の変更は言語に依らない既定の理由で記録する（画面の言語ごとに既定文言が混ざらないようにする）。
                .reason(StringUtils.hasText(req.getReason()) ? req.getReason().trim() : DEFAULT_STATUS_CHANGE_REASON)
                .actorType(executionContext.actorType())
                .actorId(effectiveActorId != null ? effectiveActorId : 0L)
                .actorName(effectiveActorName)
                .createdAt(now)
                .build();
        stateEventMapper.insert(event);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ServiceCommentDto addComment(Long id, ServiceCommentCreateRequest req, Long actorId,
                                       String authorType, String authorName, boolean isPortal) {
        return addComment(id, req, isPortal,
                legacyContext(actorId, isPortal, actorId, authorType, authorName, null, null));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ServiceCommentDto addComment(Long id, ServiceCommentCreateRequest req, boolean isPortal,
                                        ServiceDeskExecutionContext executionContext) {
        requireExecutionContext(executionContext);
        ServiceRequest existing = serviceRequestMapper.selectByIdAndTenant(id, currentTenant());
        if (existing == null || (isPortal && !isPortalVisible(existing))) {
            // portalからの返信は、portalへ出してよい範囲の問い合わせだけに限る（controllerの自社scope検証に加えた防御）
            throw BusinessException.of(404, "error.serviceDesk.requestNotFound");
        }
        // 顧客返信による WAITING_CUSTOMER→IN_PROGRESS 自動復帰でも法人既定カレンダーを使う。
        executionContext = bindCalendarScope(executionContext, existing.getCustomerId(), existing.getContractId());
        if (!isPortal && "INTERNAL_USER".equals(executionContext.actorType())) {
            assertInternalCustomerAllowed(existing.getCustomerId());
        }

        // 問い合わせ自体が顧客ポータルの対象外（社内限定）の間は、公開返信を既定にしない（#360）。
        // 明示的に PORTAL_VISIBLE を選ぶことは将来の公開範囲拡大に備えて許すが、顧客に届いていない
        // 返信を初回応答として記録しない（下の初回応答判定で portalVisible を見る）。
        boolean portalVisible = isPortalVisible(existing);
        String visibility = isPortal ? "PORTAL_VISIBLE"
                : (StringUtils.hasText(req.getVisibility()) ? req.getVisibility().trim()
                        : (portalVisible ? "PORTAL_VISIBLE" : "INTERNAL"));
        if (!"PORTAL_VISIBLE".equals(visibility) && !"INTERNAL".equals(visibility)) {
            throw BusinessException.of(400, "error.serviceDesk.commentVisibilityInvalid");
        }

        LocalDateTime now = executionContext.occurredAt().atZone(executionContext.zoneId()).toLocalDateTime();
        Long effectiveAuthorId = executionContext.actorId();
        String effectiveAuthorName = executionContext.actorName();

        ServiceComment comment = ServiceComment.builder()
                .serviceRequestId(existing.getId())
                .authorType(executionContext.actorType())
                .authorId(effectiveAuthorId != null ? effectiveAuthorId : 0L)
                .authorName(effectiveAuthorName)
                .visibility(visibility)
                .commentText(req.getCommentText())
                .createdAt(now)
                .updatedAt(now)
                .build();

        commentMapper.insert(comment);

        // 内部担当者が顧客公開コメントを投稿した際、現在ラウンドが未初回応答であれば初回応答を記録する。
        // 本体の firstResponseAt は1回目ラウンドの値が残るため、それで判定すると再オープン後の
        // ラウンドで記録されない（#335）。判定は現在ラウンドのSLAクロックで行う。
        // 問い合わせ自体がポータル対象外なら返信は顧客に届かないため、初回応答にしない（#360）。
        // 既存の記録済み初回応答は、顧客へ別経路で連絡した可能性を否定できないため遡って消さない。
        if (!isPortal && portalVisible && "PORTAL_VISIBLE".equals(visibility)) {
            int currentRound = existing.getReopenCount() == null ? 1 : (existing.getReopenCount() + 1);
            ServiceSlaClock clockRow = slaClockMapper.selectOne(
                    new LambdaQueryWrapper<ServiceSlaClock>()
                            .eq(ServiceSlaClock::getServiceRequestId, existing.getId())
                            .eq(ServiceSlaClock::getRoundNo, currentRound)
            );
            boolean clockUnresponded = clockRow != null && clockRow.getFirstRespondedAt() == null;
            if (clockUnresponded || (clockRow == null && existing.getFirstResponseAt() == null)) {
                if (existing.getFirstResponseAt() == null) {
                    existing.setFirstResponseAt(now);
                    int requestVersion = existing.getVersion() == null ? 0 : existing.getVersion();
                    int requestUpdated = serviceRequestMapper.update(null, new LambdaUpdateWrapper<ServiceRequest>()
                            .eq(ServiceRequest::getId, existing.getId())
                            .eq(ServiceRequest::getTenantId, currentTenant())
                            .eq(ServiceRequest::getVersion, requestVersion)
                            .set(ServiceRequest::getFirstResponseAt, existing.getFirstResponseAt())
                            .set(ServiceRequest::getUpdatedAt, now)
                            .set(ServiceRequest::getVersion, requestVersion + 1));
                    if (requestUpdated != 1) {
                        throw BusinessException.of(409, "error.serviceDesk.staleComment");
                    }
                    existing.setVersion(requestVersion + 1);
                }
                if (clockUnresponded) {
                    clockRow.setFirstRespondedAt(now);
                    if (clockRow.getResponseDeadline() != null && now.isAfter(clockRow.getResponseDeadline())) {
                        markResponseBreach(clockRow, now);
                    }
                    clockRow.setUpdatedAt(now);
                    int clockVersion = clockRow.getVersion() == null ? 0 : clockRow.getVersion();
                    int clockUpdated = slaClockMapper.update(null, new LambdaUpdateWrapper<ServiceSlaClock>()
                            .eq(ServiceSlaClock::getId, clockRow.getId())
                            .eq(ServiceSlaClock::getVersion, clockVersion)
                            .set(ServiceSlaClock::getFirstRespondedAt, clockRow.getFirstRespondedAt())
                            .set(ServiceSlaClock::getResponseBreached, clockRow.getResponseBreached())
                            .set(ServiceSlaClock::getResponseBreachedAt, clockRow.getResponseBreachedAt())
                            .set(ServiceSlaClock::getUpdatedAt, clockRow.getUpdatedAt())
                            .set(ServiceSlaClock::getVersion, clockVersion + 1));
                    if (clockUpdated != 1) {
                        throw BusinessException.of(409, "error.serviceDesk.slaClockStaleComment");
                    }
                }
            }
        }

        // ポータル顧客からの返信時、WAITING_CUSTOMER であれば自動的に IN_PROGRESS に復帰
        if (isPortal && "WAITING_CUSTOMER".equals(existing.getStatus())) {
            changeStatus(existing.getId(),
                    ServiceRequestStatusChangeRequest.builder()
                            .toStatus("IN_PROGRESS")
                            .reason("顧客返信により自動再開")
                            .version(existing.getVersion() == null ? 0 : existing.getVersion())
                            .organizationId(executionContext.organizationId())
                            .legalEntityId(executionContext.legalEntityId())
                            .build(),
                    executionContext);
        }

        return ServiceCommentDto.builder()
                .id(comment.getId())
                .serviceRequestId(comment.getServiceRequestId())
                .authorType(comment.getAuthorType())
                .authorId(comment.getAuthorId())
                .authorName(comment.getAuthorName())
                .visibility(comment.getVisibility())
                .commentText(comment.getCommentText())
                .createdAt(comment.getCreatedAt())
                .updatedAt(comment.getUpdatedAt())
                .build();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void submitCsat(Long id, PortalCsatCreateRequest req, Long customerId, Long portalUserId) {
        ServiceRequest existing = serviceRequestMapper.selectByIdAndTenant(id, currentTenant());
        if (existing == null || !currentTenant().equals(existing.getTenantId()) || !Objects.equals(existing.getCustomerId(), customerId)
                || !isPortalVisible(existing)) {
            throw BusinessException.of(404, "error.serviceDesk.requestNotFound");
        }

        if (!"RESOLVED".equals(existing.getStatus()) && !"CLOSED".equals(existing.getStatus())) {
            throw BusinessException.of(400, "error.serviceDesk.csatNotResolved");
        }

        CustomerCsat csat = CustomerCsat.builder()
                .serviceRequestId(existing.getId())
                .customerId(customerId)
                .portalUserId(portalUserId)
                .score(req.getScore())
                .feedbackComment(req.getFeedbackComment())
                // 顧客ヘルスの90日の窓（tenantのtimezone）と同じ基準にするため、他の問い合わせの日時と同じくtenantの
                // timezoneのローカル日時で保存する（P3-N2-5）。
                .answeredAt(LocalDateTime.now(clock.withZone(com.ses.service.accounting.AccountingTenantContextHolder.getZoneId())))
                .build();

        try {
            // 事前selectは競合防止に使わず、uk_csat_requestを最終防線とする。
            csatMapper.insert(csat);
        } catch (org.springframework.dao.DuplicateKeyException duplicate) {
            throw BusinessException.of(409, "error.serviceDesk.csatAlreadySubmitted");
        }
    }

    private ServiceSlaPolicy getActivePolicy(String priority) {
        return slaPolicyMapper.selectOne(
                new LambdaQueryWrapper<ServiceSlaPolicy>()
                        .eq(ServiceSlaPolicy::getPriority, priority)
                        .eq(ServiceSlaPolicy::getStatus, "ACTIVE")
                        .orderByDesc(ServiceSlaPolicy::getId)
                        .last("LIMIT 1")
        );
    }

    private ServiceDeskExecutionContext legacyContext(Long actorId, boolean portal, Long portalUserId) {
        String effectiveActorType = portal ? "PORTAL_USER" : "INTERNAL_USER";
        Long effectiveActorId = portal ? portalUserId : actorId;
        String actorName = portal ? resolvePortalUserName(effectiveActorId) : resolveUserName(effectiveActorId);
        return legacyContext(effectiveActorId, portal, effectiveActorId, effectiveActorType, actorName, null, null);
    }

    private ServiceDeskExecutionContext legacyContext(Long actorId, boolean portal, Long ignored,
                                                      String actorType, String actorName,
                                                      Long organizationId, Long legalEntityId) {
        ZoneId zone = com.ses.service.accounting.AccountingTenantContextHolder.getZoneId();
        return new ServiceDeskExecutionContext(
                com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext(),
                zone, Instant.now(clock), organizationId, legalEntityId, actorId,
                actorType, StringUtils.hasText(actorName) ? actorName : "内部ユーザー",
                portal ? "PORTAL_REQUEST" : "INTERNAL_REQUEST");
    }

    private void requireExecutionContext(ServiceDeskExecutionContext context) {
        if (context == null || context.tenantId() == null || context.tenantId().isBlank()) {
            throw BusinessException.of(400, "error.serviceDesk.executionContextRequired");
        }
        String explicitTenantId = currentTenant();
        if (!explicitTenantId.equals(context.tenantId().trim())) {
            throw BusinessException.of(403, "error.tenant.mismatch");
        }
    }

    @Override
    @Transactional(readOnly = true)
    public ServiceDeskExecutionContext bindCalendarScope(ServiceDeskExecutionContext base, Long customerId, Long contractId) {
        requireExecutionContext(base);
        Long resolvedLegalEntityId = resolveLegalEntityId(customerId, contractId);
        if (base.legalEntityId() != null && resolvedLegalEntityId != null
                && !Objects.equals(base.legalEntityId(), resolvedLegalEntityId)) {
            throw BusinessException.of(403, "error.serviceDesk.legalEntityCalendarMismatch");
        }
        if (base.organizationId() != null) {
            // 法人既定カレンダーのみを使う。組織スコープのクライアント指定は受け入れない。
            throw BusinessException.of(403, "error.serviceDesk.defaultCalendarOnly");
        }
        Long legalEntityId = resolvedLegalEntityId != null ? resolvedLegalEntityId : base.legalEntityId();
        return new ServiceDeskExecutionContext(
                base.tenantId(),
                base.zoneId(),
                base.occurredAt(),
                null,
                legalEntityId,
                base.actorId(),
                base.actorType(),
                base.actorName(),
                base.source());
    }

    /**
     * 契約の原価部門、なければ顧客の有効契約から法人IDを解決する。organizationは法人既定のため使わない。
     */
    private Long resolveLegalEntityId(Long customerId, Long contractId) {
        if (contractId != null) {
            Contract contract = contractMapper.selectByIdForCustomerAndTenant(contractId, customerId, currentTenant());
            if (contract != null && (customerId == null || Objects.equals(contract.getCustomerId(), customerId))) {
                Long fromContract = legalEntityFromCostCenter(contract.getCostCenterId());
                if (fromContract != null) {
                    return fromContract;
                }
            }
        }
        if (customerId == null) {
            return null;
        }
        List<Contract> contracts = contractMapper.selectByCustomerAndTenant(customerId, currentTenant());
        for (Contract contract : contracts) {
            Long legalEntityId = legalEntityFromCostCenter(contract.getCostCenterId());
            if (legalEntityId != null) {
                return legalEntityId;
            }
        }
        return null;
    }

    private Long legalEntityFromCostCenter(Long costCenterId) {
        if (costCenterId == null) {
            return null;
        }
        CostCenter costCenter = costCenterMapper.selectById(costCenterId);
        return costCenter != null ? costCenter.getLegalEntityId() : null;
    }

    private boolean isAllowedTransition(String fromStatus, String requestedStatus) {
        return switch (fromStatus) {
            case "RECEIVED" -> Set.of("IN_PROGRESS", "WAITING_CUSTOMER", "CLOSED").contains(requestedStatus);
            case "IN_PROGRESS" -> Set.of("WAITING_CUSTOMER", "RESOLVED", "CLOSED").contains(requestedStatus);
            case "WAITING_CUSTOMER" -> Set.of("IN_PROGRESS", "RESOLVED", "CLOSED").contains(requestedStatus);
            case "RESOLVED" -> Set.of("CLOSED", "REOPENED").contains(requestedStatus);
            case "CLOSED" -> "REOPENED".equals(requestedStatus);
            default -> false;
        };
    }

    private void resumePausedClock(ServiceSlaClock clockRow, LocalDateTime now,
                                   ServiceDeskExecutionContext executionContext) {
        if (clockRow.getLastPausedAt() == null) {
            clockRow.setStatus("RUNNING");
            return;
        }
        ServiceSlaPolicy policy = slaPolicyMapper.selectById(clockRow.getPolicyId());
        int pausedMinutes = slaCalculator.businessMinutesBetween(clockRow.getLastPausedAt(), now,
                policy, executionContext.organizationId(), executionContext.legalEntityId(), executionContext.zoneId(), clockRow.getServiceRequestId());
        int total = (clockRow.getTotalPauseMinutes() != null ? clockRow.getTotalPauseMinutes() : 0) + pausedMinutes;
        clockRow.setTotalPauseMinutes(total);
        clockRow.setLastPausedAt(null);
        clockRow.setStatus("RUNNING");

        if (policy != null && clockRow.getResolveDeadline() != null) {
            LocalDateTime extended = slaCalculator.calculateExtendedDeadline(
                    clockRow.getResolveDeadline(), pausedMinutes, policy,
                    executionContext.organizationId(), executionContext.legalEntityId(), executionContext.zoneId(), clockRow.getServiceRequestId());
            clockRow.setResolveDeadline(extended);
        }
    }

    /**
     * 問い合わせに紐づく4種の業務対象が同一顧客に属することをservice境界で保証する。
     *
     * <p>ポータルからの起票（{@code isPortal}）では、各対象を「存在しない」と「自社のものではない」で区別しない
     * （同じ status・key）。社外の利用者に他社や社内の業務対象のIDが存在するかを判別させないため
     * （RB-POSTLAUNCH review P2-1。controller の検証と同じ key で、service 境界でも同じ秘匿を保つ）。</p>
     */
    private void validateLinkedEntities(String tenantId, Long customerId, Long contactId, Long contractId,
                                        Long projectId, Long engineerId, boolean isPortal) {
        if (contactId != null) {
            CustomerContact contact = contactMapper.selectByIdForTenant(contactId, customerId, tenantId);
            if (contact == null || !Objects.equals(customerId, contact.getCustomerId())) {
                throw BusinessException.of(400, isPortal ? "error.serviceDesk.portalContactNotOwned"
                        : "error.serviceDesk.contactCustomerMismatch");
            }
        }
        Contract contract = null;
        if (contractId != null) {
            contract = contractMapper.selectByIdForCustomerAndTenant(contractId, customerId, tenantId);
            if (contract == null || !Objects.equals(customerId, contract.getCustomerId())) {
                throw BusinessException.of(400, isPortal ? "error.serviceDesk.portalContractNotOwned"
                        : "error.serviceDesk.contractCustomerMismatch");
            }
        }
        if (projectId != null) {
            Project project = projectMapper.selectByIdForCustomerAndTenant(projectId, customerId, tenantId);
            if (project == null || !Objects.equals(customerId, project.getCustomerId())) {
                throw BusinessException.of(400, isPortal ? "error.serviceDesk.portalProjectNotOwned"
                        : "error.serviceDesk.projectCustomerMismatch");
            }
            if (contract != null && !Objects.equals(projectId, contract.getProjectId())) {
                throw BusinessException.of(400, "error.serviceDesk.projectContractMismatch");
            }
        }
        if (engineerId != null) {
            Engineer engineer = tenantOwnershipResolver.selectEngineer(tenantId, engineerId);
            if (isPortal) {
                // 存在しない要員と自社の契約に無い要員を同じ key にする（自社の契約に居ることを確かめてから、
                // 指定された契約との一致を見る。一致しない場合はどちらも自社の業務対象なので区別してよい）
                Long ownContracts = contractMapper.countByCustomerAndEngineerForTenant(customerId, engineerId, tenantId);
                if (engineer == null || ownContracts == null || ownContracts == 0) {
                    throw BusinessException.of(400, "error.serviceDesk.portalEngineerNotOnOwnContract");
                }
            } else if (engineer == null) {
                throw BusinessException.of(400, "error.serviceDesk.engineerNotFound");
            }
            if (contract != null && !Objects.equals(engineerId, contract.getEngineerId())) {
                throw BusinessException.of(400, "error.serviceDesk.engineerContractMismatch");
            }
            if (!isPortal && contract == null
                    && contractMapper.countByCustomerAndEngineerForTenant(customerId, engineerId, tenantId) == 0) {
                throw BusinessException.of(400, "error.serviceDesk.engineerNotOnCustomerContract");
            }
        }
    }

    /**
     * 部分更新時の紐付け検証（#333）。既存値から変更された項目だけを検証し、
     * 未変更の紐付けは既存不整合があっても免除する（担当者・件名だけの修正を塞がない）。
     *
     * <p>項目同士の整合（案件×契約、要員×契約）は、どちらか一方が変更された場合にだけ
     * 新しい組み合わせとして検証する。要員を新規指定した場合は当該顧客の契約に
     * 就いていることも確認し、契約を外して要員だけが残る変更でも同じ確認を行う。</p>
     */
    private void validateChangedLinkedEntities(String tenantId, ServiceRequest existing,
                                               Long contactId, Long contractId, Long projectId, Long engineerId) {
        Long customerId = existing.getCustomerId();
        boolean contactChanged = !Objects.equals(contactId, existing.getContactId());
        boolean contractChanged = !Objects.equals(contractId, existing.getContractId());
        boolean projectChanged = !Objects.equals(projectId, existing.getProjectId());
        boolean engineerChanged = !Objects.equals(engineerId, existing.getEngineerId());
        if (!contactChanged && !contractChanged && !projectChanged && !engineerChanged) {
            return;
        }

        if (contactChanged && contactId != null) {
            CustomerContact contact = contactMapper.selectByIdForTenant(contactId, customerId, tenantId);
            if (contact == null || !Objects.equals(customerId, contact.getCustomerId())) {
                throw BusinessException.of(400, "error.serviceDesk.contactCustomerMismatch");
            }
        }

        Contract contract = null;
        if (contractId != null && (contractChanged || projectChanged || engineerChanged)) {
            if (contractChanged) {
                contract = contractMapper.selectByIdForCustomerAndTenant(contractId, customerId, tenantId);
                if (contract == null || !Objects.equals(customerId, contract.getCustomerId())) {
                    throw BusinessException.of(400, "error.serviceDesk.contractCustomerMismatch");
                }
            } else {
                // 未変更の契約自体の顧客整合は免除し、組み合わせ判定に必要な行だけを引く。
                contract = contractMapper.selectByIdForTenant(contractId, tenantId);
            }
        }

        if (projectChanged && projectId != null) {
            Project project = projectMapper.selectByIdForCustomerAndTenant(projectId, customerId, tenantId);
            if (project == null || !Objects.equals(customerId, project.getCustomerId())) {
                throw BusinessException.of(400, "error.serviceDesk.projectCustomerMismatch");
            }
        }
        if (projectId != null && contractId != null && (projectChanged || contractChanged)
                && (contract == null || !Objects.equals(projectId, contract.getProjectId()))) {
            throw BusinessException.of(400, "error.serviceDesk.projectContractMismatch");
        }

        if (engineerId != null && (engineerChanged || contractChanged)) {
            if (engineerChanged && tenantOwnershipResolver.selectEngineer(tenantId, engineerId) == null) {
                throw BusinessException.of(400, "error.serviceDesk.engineerNotFound");
            }
            if (contractId != null && (engineerChanged || contractChanged)
                    && (contract == null || !Objects.equals(engineerId, contract.getEngineerId()))) {
                throw BusinessException.of(400, "error.serviceDesk.engineerContractMismatch");
            }
            // 新規指定した要員、または契約を外して残る要員は、当該顧客の契約に就いていること。
            // （未変更の要員×未変更の契約の既存不整合はここでも免除する）
            if ((engineerChanged || contractId == null)
                    && contractMapper.countByCustomerAndEngineerForTenant(customerId, engineerId, tenantId) == 0) {
                throw BusinessException.of(400, "error.serviceDesk.engineerNotOnCustomerContract");
            }
        }
    }

    private String generateRequestNo(LocalDateTime now, String executionTenantId) {
        String month = now.format(DateTimeFormatter.ofPattern("yyyyMM"));
        ServiceRequestSequenceMapper seqMapper = requestSequenceMapper != null ? requestSequenceMapper : sequenceMapper;
        if (seqMapper == null) {
            throw BusinessException.of(503, "service.request.sequenceUnavailable");
        }
        if (executionTenantId == null || executionTenantId.isBlank()) {
            throw BusinessException.of(403, "error.tenant.contextRequired");
        }
        String tenantId = executionTenantId.trim();
        seqMapper.ensureRow(tenantId, month);
        if (seqMapper.incrementIfAvailable(tenantId, month) != 1) {
            throw BusinessException.of(400, "error.serviceDesk.monthlySequenceExceeded");
        }
        Integer next = seqMapper.selectLastNumber(tenantId, month);
        if (next == null || next < 1 || next > 9999) {
            throw BusinessException.of(409, "error.serviceDesk.sequenceStateInvalid");
        }
        return String.format("REQ-%s-%04d", month, next);
    }

    /** 部分更新の合成値。JSON出現時はその値（明示null含む）、未出現時は既存値。 */
    private <T> T effective(ServiceRequestUpdateRequest req, String field, T value, T existingValue) {
        if (req.getPresentFields().contains(field)) {
            return value;
        }
        return value != null ? value : existingValue;
    }

    /**
     * 担当割当の最終担保（#333）。存在・tenant・有効状態・対象ロールに加え、
     * 当該顧客を閲覧できるか（顧客scope + {@code service-desk} menu。管理者はbypass）を
     * SLA通知受信者と共通の判定で検証する。理由は同一のsafe errorにし、
     * 別tenant・無効・scope外userの識別情報を返さない。
     */
    private void validateOwnerUser(Long ownerUserId, Long customerId) {
        if (ownerUserId == null) {
            return;
        }
        String tenantId = currentTenant();
        SysUser user = sysUserMapper.selectByIdAndTenant(ownerUserId, tenantId);
        ServiceDeskAssigneeEligibility eligibility = assigneeEligibility();
        boolean eligible = user != null && (customerId != null
                ? eligibility.isEligible(user, customerId, tenantId)
                : eligibility.isMenuEligible(user, tenantId));
        if (!eligible) {
            throw BusinessException.of(400, "error.serviceDesk.assigneeNotAllowed");
        }
    }

    private ServiceDeskAssigneeEligibility assigneeEligibility() {
        return assigneeEligibility != null ? assigneeEligibility
                : new ServiceDeskAssigneeEligibility(roleMenuMapper, customerScopeResolver, clock);
    }

    private String currentTenant() {
        return com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
    }

    private Set<Long> resolvedCustomerIds() {
        String tenantId = currentTenant();
        Set<Long> owned = new java.util.HashSet<>(tenantOwnershipResolver.resolveCustomerIds(tenantId));
        if (customerScopeResolver != null) {
            Set<Long> scoped = customerScopeResolver.resolve(java.time.LocalDate.now(clock));
            // nullは「現在のtenant内でscope制限なし」を表す。全DBを意味しないため、
            // tenant ownership resolverが解決した母集団はそのまま維持する。
            if (scoped != null) owned.retainAll(scoped);
        } else if (dataScopeService.isScoped()) {
            Set<Long> scoped = dataScopeService.allowedCustomerIds();
            if (scoped == null) owned.clear(); else owned.retainAll(scoped);
        }
        return owned;
    }

    private void assertInternalCustomerAllowed(Long customerId) {
        String tenantId = currentTenant();
        if (tenantOwnershipResolver.selectCustomer(tenantId, customerId) == null) {
            throw BusinessException.of(404, "error.serviceDesk.customerNotFound");
        }
        if (SecurityUtils.currentRole() == null) return;
        if (customerScopeResolver == null) {
            if (dataScopeService.isScoped()) {
                dataScopeService.assertAllowedCustomer(customerId);
            }
            return;
        }
        customerScopeResolver.assertAllowed(customerId);
    }

    private ServiceRequestDto convertToInternalDto(ServiceRequest req, boolean includeStateEvents) {
        int currentRound = req.getReopenCount() == null ? 1 : (req.getReopenCount() + 1);

        ServiceSlaClock clockRow = slaClockMapper.selectOne(
                new LambdaQueryWrapper<ServiceSlaClock>()
                        .eq(ServiceSlaClock::getServiceRequestId, req.getId())
                        .eq(ServiceSlaClock::getRoundNo, currentRound)
        );

        ServiceSlaClockDto clockDto = null;
        if (clockRow != null) {
            ServiceSlaPolicy policy = slaPolicyMapper.selectById(clockRow.getPolicyId());
            clockDto = ServiceSlaClockDto.builder()
                    .id(clockRow.getId())
                    .serviceRequestId(clockRow.getServiceRequestId())
                    .roundNo(clockRow.getRoundNo())
                    .policyId(clockRow.getPolicyId())
                    .policyName(policy != null ? policy.getName() : null)
                    .responseDeadline(clockRow.getResponseDeadline())
                    .resolveDeadline(clockRow.getResolveDeadline())
                    .firstRespondedAt(clockRow.getFirstRespondedAt())
                    .responseBreached(clockRow.getResponseBreached())
                    .responseBreachedAt(clockRow.getResponseBreachedAt())
                    .responseBreachTimeUnknown(clockRow.getResponseBreachTimeUnknown())
                    .resolvedAt(clockRow.getResolvedAt())
                    .resolveBreached(clockRow.getResolveBreached())
                    .resolveBreachedAt(clockRow.getResolveBreachedAt())
                    .resolveBreachTimeUnknown(clockRow.getResolveBreachTimeUnknown())
                    .totalPauseMinutes(clockRow.getTotalPauseMinutes())
                    .lastPausedAt(clockRow.getLastPausedAt())
                    .status(clockRow.getStatus())
                    .build();
        }

        List<ServiceComment> comments = commentMapper.selectList(
                new LambdaQueryWrapper<ServiceComment>()
                        .eq(ServiceComment::getServiceRequestId, req.getId())
                        .orderByAsc(ServiceComment::getCreatedAt)
        );

        List<ServiceCommentDto> commentDtos = comments.stream()
                .map(c -> ServiceCommentDto.builder()
                        .id(c.getId())
                        .serviceRequestId(c.getServiceRequestId())
                        .authorType(c.getAuthorType())
                        .authorId(c.getAuthorId())
                        .authorName(c.getAuthorName())
                        .visibility(c.getVisibility())
                        .commentText(c.getCommentText())
                        .createdAt(c.getCreatedAt())
                        .updatedAt(c.getUpdatedAt())
                        .build())
                .collect(Collectors.toList());

        // 状態変更履歴（変更理由メモ含む）は詳細表示の時だけ読む（一覧の行ごとのqueryを増やさない、#336）。
        List<ServiceStateEventDto> stateEventDtos = includeStateEvents
                ? stateEventMapper.selectList(
                        new LambdaQueryWrapper<ServiceStateEvent>()
                                .eq(ServiceStateEvent::getServiceRequestId, req.getId())
                                .orderByAsc(ServiceStateEvent::getCreatedAt)
                                .orderByAsc(ServiceStateEvent::getId))
                        .stream()
                        .map(e -> ServiceStateEventDto.builder()
                                .id(e.getId())
                                .roundNo(e.getRoundNo())
                                .fromStatus(e.getFromStatus())
                                .toStatus(e.getToStatus())
                                .reason(e.getReason())
                                .actorType(e.getActorType())
                                .actorName(e.getActorName())
                                .createdAt(e.getCreatedAt())
                                .build())
                        .collect(Collectors.toList())
                : List.of();

        CustomerCsat csat = csatMapper.selectOne(
                new LambdaQueryWrapper<CustomerCsat>().eq(CustomerCsat::getServiceRequestId, req.getId())
        );

        String tenantId = currentTenant();
        Customer customer = tenantOwnershipResolver.selectCustomer(tenantId, req.getCustomerId());
        CustomerContact contact = req.getContactId() != null
                ? contactMapper.selectByIdForTenant(req.getContactId(), req.getCustomerId(), tenantId) : null;
        Contract contract = req.getContractId() != null
                ? contractMapper.selectByIdForCustomerAndTenant(req.getContractId(), req.getCustomerId(), tenantId) : null;
        Project project = req.getProjectId() != null
                ? projectMapper.selectByIdForCustomerAndTenant(req.getProjectId(), req.getCustomerId(), tenantId) : null;
        Engineer engineer = req.getEngineerId() != null
                ? tenantOwnershipResolver.selectEngineer(tenantId, req.getEngineerId()) : null;
        SysUser ownerUser = req.getOwnerUserId() != null ? sysUserMapper.selectByIdAndTenant(req.getOwnerUserId(), tenantId) : null;
        SysUser creatorUser = req.getCreatedBy() != null ? sysUserMapper.selectByIdAndTenant(req.getCreatedBy(), tenantId) : null;

        return ServiceRequestDto.builder()
                .id(req.getId())
                .requestNo(req.getRequestNo())
                .customerId(req.getCustomerId())
                .customerName(customer != null ? customer.getCompanyName() : null)
                .contactId(req.getContactId())
                .contactName(contact != null ? contact.getName() : null)
                .contractId(req.getContractId())
                .contractNo(contract != null ? contract.getContractNo() : null)
                .projectId(req.getProjectId())
                .projectName(project != null ? project.getProjectName() : null)
                .engineerId(req.getEngineerId())
                .engineerName(engineer != null ? engineer.getFullName() : null)
                .category(req.getCategory())
                .priority(req.getPriority())
                .channel(req.getChannel())
                .subject(req.getSubject())
                .description(req.getDescription())
                .ownerUserId(req.getOwnerUserId())
                .ownerUserName(ownerUser != null ? ownerUser.getRealName() : null)
                .status(req.getStatus())
                .firstResponseAt(req.getFirstResponseAt())
                .resolvedAt(req.getResolvedAt())
                .closedAt(req.getClosedAt())
                .reopenedAt(req.getReopenedAt())
                .reopenCount(req.getReopenCount())
                .portalUserId(req.getPortalUserId())
                // 内部画面で「顧客公開対象／社内限定」を示す。portal経路と同じpolicyで判定する（W2 r2 P3-5）。
                .portalVisible(isPortalVisible(req))
                .createdBy(req.getCreatedBy())
                .createdByName(creatorUser != null ? creatorUser.getRealName() : null)
                .version(req.getVersion())
                .createdAt(req.getCreatedAt())
                .updatedAt(req.getUpdatedAt())
                .slaClock(clockDto)
                .comments(commentDtos)
                .stateEvents(stateEventDtos)
                .csatScore(csat != null ? csat.getScore() : null)
                .csatComment(csat != null ? csat.getFeedbackComment() : null)
                .build();
    }

    private PortalServiceRequestDto convertToPortalDto(ServiceRequest req, boolean includeAttachments) {
        List<ServiceComment> comments = commentMapper.selectList(
                new LambdaQueryWrapper<ServiceComment>()
                        .eq(ServiceComment::getServiceRequestId, req.getId())
                        .eq(ServiceComment::getVisibility, "PORTAL_VISIBLE")
                        .orderByAsc(ServiceComment::getCreatedAt)
        );

        List<PortalServiceCommentDto> commentDtos = comments.stream()
                .map(c -> PortalServiceCommentDto.builder()
                        .id(c.getId())
                        .serviceRequestId(c.getServiceRequestId())
                        .authorType(c.getAuthorType())
                        .authorName("INTERNAL_USER".equals(c.getAuthorType()) ? "サポート担当" : c.getAuthorName())
                        .commentText(c.getCommentText())
                        .createdAt(c.getCreatedAt())
                        .build())
                .collect(Collectors.toList());

        CustomerCsat csat = csatMapper.selectOne(
                new LambdaQueryWrapper<CustomerCsat>().eq(CustomerCsat::getServiceRequestId, req.getId())
        );

        boolean isClosedOrResolved = "RESOLVED".equals(req.getStatus()) || "CLOSED".equals(req.getStatus());
        boolean answerable = isClosedOrResolved && csat == null;

        return PortalServiceRequestDto.builder()
                .id(req.getId())
                .requestNo(req.getRequestNo())
                .category(req.getCategory())
                .priority(req.getPriority())
                .subject(req.getSubject())
                .description(req.getDescription())
                .status(req.getStatus())
                .firstResponseAt(req.getFirstResponseAt())
                .resolvedAt(req.getResolvedAt())
                .closedAt(req.getClosedAt())
                .reopenCount(req.getReopenCount())
                .createdAt(req.getCreatedAt())
                .comments(commentDtos)
                .attachments(includeAttachments ? portalAttachments(req) : null)
                .csatScore(csat != null ? csat.getScore() : null)
                .csatComment(csat != null ? csat.getFeedbackComment() : null)
                .csatAnswerable(answerable)
                .build();
    }

    /**
     * portal詳細へ出す添付一覧。自tenant・当該問い合わせ・PORTAL_VISIBLE の3条件で絞り、
     * 社内限定添付や他問い合わせの添付を出さない。返すのは公開可能な表示項目だけ。
     */
    private List<PortalAttachmentResponse> portalAttachments(ServiceRequest req) {
        if (attachmentLinkMapper == null) {
            return List.of();
        }
        return attachmentLinkMapper.selectList(
                        new LambdaQueryWrapper<com.ses.entity.ServiceAttachmentLink>()
                                .eq(com.ses.entity.ServiceAttachmentLink::getTenantId, currentTenant())
                                .eq(com.ses.entity.ServiceAttachmentLink::getServiceRequestId, req.getId())
                                .eq(com.ses.entity.ServiceAttachmentLink::getVisibility, "PORTAL_VISIBLE")
                                .orderByAsc(com.ses.entity.ServiceAttachmentLink::getCreatedAt)
                                .orderByAsc(com.ses.entity.ServiceAttachmentLink::getId))
                .stream().map(PortalAttachmentResponse::from).collect(Collectors.toList());
    }

    /** breach時刻は最初の検知時だけ設定し、完了roundの履歴を上書きしない。 */
    private void markResponseBreach(ServiceSlaClock clockRow, LocalDateTime breachedAt) {
        clockRow.setResponseBreached(true);
        if (clockRow.getResponseBreachedAt() == null) {
            clockRow.setResponseBreachedAt(breachedAt);
        }
    }

    /** breach時刻は最初の検知時だけ設定し、完了roundの履歴を上書きしない。 */
    private void markResolveBreach(ServiceSlaClock clockRow, LocalDateTime breachedAt) {
        clockRow.setResolveBreached(true);
        if (clockRow.getResolveBreachedAt() == null) {
            clockRow.setResolveBreachedAt(breachedAt);
        }
    }

    private String resolveUserName(Long userId) {
        if (userId == null) return "SYSTEM";
        SysUser u = sysUserMapper.selectByIdAndTenant(userId, currentTenant());
        return u != null && u.getRealName() != null ? u.getRealName() : "ユーザー#" + userId;
    }

    /** portal経路で扱ってよい問い合わせか（portal起票、または公開開始時刻以降の作成）。 */
    private boolean isPortalVisible(ServiceRequest request) {
        return portalVisibility().isVisible(request, com.ses.service.accounting.AccountingTenantContextHolder.getZoneId());
    }

    private com.ses.service.servicedesk.PortalServiceRequestVisibilityPolicy portalVisibility() {
        return portalVisibilityPolicy != null ? portalVisibilityPolicy
                : com.ses.service.servicedesk.PortalServiceRequestVisibilityPolicy.PORTAL_ORIGINATED_ONLY;
    }

    private String resolvePortalUserName(Long portalUserId) {
        if (portalUserId == null) return "ポータル利用者";
        PortalUser pu = portalUserMapper.selectById(portalUserId);
        return pu != null && pu.getDisplayName() != null ? pu.getDisplayName() : "ポータル利用者";
    }
}
