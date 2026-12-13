package com.ses.controller.api;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.result.ApiResult;
import com.ses.common.util.PageUtils;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.servicedesk.ServiceCommentCreateRequest;
import com.ses.dto.servicedesk.ServiceCommentDto;
import com.ses.dto.servicedesk.ServiceRequestCreateRequest;
import com.ses.dto.servicedesk.ServiceRequestDto;
import com.ses.dto.servicedesk.ServiceRequestStatusChangeRequest;
import com.ses.dto.servicedesk.ServiceRequestUpdateRequest;
import com.ses.entity.ServiceRequest;
import com.ses.entity.ServiceSlaPolicy;
import com.ses.mapper.ServiceSlaPolicyMapper;
import com.ses.service.servicedesk.ServiceRequestExportService;
import com.ses.service.servicedesk.ServiceRequestService;
import com.ses.service.servicedesk.ServiceDeskExecutionContext;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.accounting.AccountingTimezoneResolver;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.http.MediaType;

import java.io.IOException;
import java.time.LocalDate;
import java.time.Clock;
import java.time.Instant;
import java.util.List;

/**
 * 内部サービスデスク管理API (/api/service-desk/requests)
 */
@RestController
@RequestMapping("/api/service-desk/requests")
@RequiredArgsConstructor
public class ServiceRequestApiController {

    private final ServiceRequestService serviceRequestService;
    private final ServiceSlaPolicyMapper slaPolicyMapper;
    private final ServiceRequestExportService exportService;
    private final AccountingTimezoneResolver timezoneResolver;
    private final Clock clock;
    private final com.ses.service.servicedesk.ServiceRequestAttachmentService attachmentService;
    private final com.ses.mapper.SysUserMapper sysUserMapper;

    /**
     * 問い合わせ一覧検索（ページネーション・DataScope適用）
     */
    @GetMapping
    public ApiResult<Page<ServiceRequestDto>> list(
            @RequestParam(defaultValue = "1") int current,
            @RequestParam(defaultValue = "10") int size,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String priority,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) Long customerId) {
        // 一覧は1行ごとに複数のqueryを発行するため、全体上限より小さい一覧専用の上限へ丸める（P3-N2-3）。
        Page<ServiceRequestDto> paging = PageUtils.safePage(current, size, PageUtils.DEFAULT_PAGE_SIZE,
                ServiceRequestService.LIST_MAX_PAGE_SIZE);
        Page<ServiceRequestDto> result = serviceRequestService.searchInternalRequests((int) paging.getCurrent(),
                (int) paging.getSize(), keyword, status, priority, category, customerId);
        return ApiResult.success(result);
    }

    /**
     * 問い合わせ詳細取得（内部メモ含む）
     */
    @GetMapping("/{id}")
    public ApiResult<ServiceRequestDto> get(@PathVariable Long id) {
        ServiceRequestDto dto = serviceRequestService.getInternalDetail(id);
        return ApiResult.success(dto);
    }

    /**
     * 担当者候補（#333）。担当に設定できるのは自tenantの有効な管理者・営業・マネージャーだけ
     * （{@code validateOwnerUser} と同じ条件）なので、候補もその範囲に限る。
     * 組織scopeで絞る汎用の候補APIでは、設定可能な担当者が候補に出ないことがあるため専用にする。
     */
    @GetMapping("/owner-options")
    public ApiResult<List<com.ses.dto.organization.AssignableUserDto>> ownerOptions() {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        List<com.ses.dto.organization.AssignableUserDto> options = new java.util.ArrayList<>();
        for (String role : List.of("管理者", "営業", "マネージャー")) {
            sysUserMapper.selectActiveByRoleAndTenant(role, tenantId).forEach(user ->
                    options.add(new com.ses.dto.organization.AssignableUserDto(
                            user.getId(), user.getUsername(), user.getRealName(), user.getRole())));
        }
        options.sort(java.util.Comparator.comparing(
                com.ses.dto.organization.AssignableUserDto::realName,
                java.util.Comparator.nullsLast(String::compareTo)));
        return ApiResult.success(options);
    }

    /**
     * 新規問い合わせ起票
     */
    @PostMapping
    public ApiResult<ServiceRequest> create(@Valid @RequestBody ServiceRequestCreateRequest req) {
        Long userId = SecurityUtils.currentUserId();
        ServiceDeskExecutionContext ctx = serviceRequestService.bindCalendarScope(
                executionContext(userId, "INTERNAL_USER", usernameOrDefault(), "INTERNAL_REQUEST", null, null),
                req.getCustomerId(), req.getContractId());
        ServiceRequest created = serviceRequestService.createRequest(req, false, null, ctx);
        return ApiResult.success(created);
    }

    /**
     * 問い合わせ属性更新
     */
    @PutMapping("/{id}")
    public ApiResult<Void> update(@PathVariable Long id, @RequestBody ServiceRequestUpdateRequest req) {
        serviceRequestService.updateRequest(id, req);
        return ApiResult.success(null);
    }

    /**
     * ステータス変更
     */
    @PostMapping("/{id}/status")
    public ApiResult<Void> changeStatus(@PathVariable Long id, @Valid @RequestBody ServiceRequestStatusChangeRequest req) {
        Long userId = SecurityUtils.currentUserId();
        String username = SecurityUtils.currentUsername();
        ServiceRequestDto detail = serviceRequestService.getInternalDetail(id);
        ServiceDeskExecutionContext ctx = serviceRequestService.bindCalendarScope(
                executionContext(userId, "INTERNAL_USER", username != null ? username : "内部管理者",
                        "INTERNAL_STATUS", null, null),
                detail.getCustomerId(), detail.getContractId());
        serviceRequestService.changeStatus(id, req, ctx);
        return ApiResult.success(null);
    }

    /**
     * コメント・内部メモ投稿
     */
    @PostMapping("/{id}/comments")
    public ApiResult<ServiceCommentDto> addComment(@PathVariable Long id, @Valid @RequestBody ServiceCommentCreateRequest req) {
        Long userId = SecurityUtils.currentUserId();
        String username = SecurityUtils.currentUsername();
        ServiceRequestDto detail = serviceRequestService.getInternalDetail(id);
        ServiceDeskExecutionContext ctx = serviceRequestService.bindCalendarScope(
                executionContext(userId, "INTERNAL_USER", username != null ? username : "内部ユーザー",
                        "INTERNAL_COMMENT", null, null),
                detail.getCustomerId(), detail.getContractId());
        ServiceCommentDto commentDto = serviceRequestService.addComment(id, req, false, ctx);
        return ApiResult.success(commentDto);
    }

    @PostMapping(value = "/{id}/attachments", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResult<com.ses.entity.ServiceAttachmentLink> uploadAttachment(
            @PathVariable Long id, @RequestPart("file") MultipartFile file,
            @RequestParam(required = false) Long commentId,
            @RequestParam(defaultValue = "INTERNAL") String visibility) {
        return ApiResult.success(attachmentService.uploadInternal(id, commentId, file, visibility,
                SecurityUtils.currentUserId()));
    }

    /**
     * SLAポリシー一覧取得
     */
    @GetMapping("/policies")
    public ApiResult<List<ServiceSlaPolicy>> policies() {
        List<ServiceSlaPolicy> list = slaPolicyMapper.selectList(
                new LambdaQueryWrapper<ServiceSlaPolicy>().eq(ServiceSlaPolicy::getStatus, "ACTIVE")
        );
        return ApiResult.success(list);
    }

    /**
     * サービスデスク一覧 CSV エクスポート
     */
    @GetMapping("/export")
    public void exportCsv(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String priority,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) Long customerId,
            HttpServletResponse response) throws IOException {
        response.setContentType("text/csv; charset=UTF-8");
        String filename = "service_requests_" + LocalDate.now() + ".csv";
        response.setHeader("Content-Disposition", "attachment; filename=\"" + filename + "\"");
        exportService.exportRequestsToCsv(response.getOutputStream(), keyword, status, priority, category, customerId);
    }

    private String usernameOrDefault() {
        String username = SecurityUtils.currentUsername();
        return username != null ? username : "内部管理者";
    }

    private ServiceDeskExecutionContext executionContext(Long actorId, String actorType, String actorName,
                                                         String source, Long organizationId, Long legalEntityId) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        return new ServiceDeskExecutionContext(tenantId, timezoneResolver.resolve(tenantId),
                Instant.now(clock), organizationId, legalEntityId, actorId, actorType, actorName, source);
    }
}
