package com.ses.controller.api;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.result.ApiResult;
import com.ses.common.util.CsvUtils;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.asset.ExternalAccountReferenceDto;
import com.ses.entity.ExternalAccountReference;
import com.ses.entity.ExternalAccountSystem;
import com.ses.entity.SysUser;
import com.ses.mapper.SysUserMapper;
import com.ses.service.ExternalAccountService;
import com.ses.service.AssetScopeService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.util.List;

@Slf4j
@RestController
@RequestMapping("/api/external-accounts")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('管理者', 'HR', 'マネージャー', '営業')")
public class ExternalAccountApiController {

    private final ExternalAccountService externalAccountService;
    private final AssetScopeService assetScopeService;
    private final SysUserMapper sysUserMapper;
    private final com.ses.service.impl.AssetAssigneeNameResolver assigneeNameResolver;

    /** CSV見出し・状態表示名を表示言語で出す（#1009）。未配線sliceでは画面の日本語表示名。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.context.MessageSource messageSource;

    @GetMapping("/pending-revocations")
    @PreAuthorize("hasAnyRole('管理者', 'HR')")
    public ApiResult<List<ExternalAccountReferenceDto>> pendingRevocations() {
        java.util.List<ExternalAccountReferenceDto> dtos = externalAccountService.pendingRevocations().stream()
                .map(ExternalAccountReferenceDto::forPendingRevocation).toList();
        populateAssigneeNames(dtos);
        return ApiResult.success(dtos);
    }

    @PostMapping("/{id}/re-request-revoke")
    @PreAuthorize("hasRole('管理者')")
    public ApiResult<ExternalAccountReferenceDto> reRequestRevoke(@PathVariable Long id) {
        return ApiResult.success(withAssigneeName(ExternalAccountReferenceDto.forPendingRevocation(
                externalAccountService.reRequestUnknownRevoke(id, SecurityUtils.currentUserId()))));
    }

    @GetMapping
    public ApiResult<IPage<ExternalAccountReferenceDto>> search(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int size,
            @RequestParam(required = false) Long systemId,
            @RequestParam(required = false) String assigneeType,
            @RequestParam(required = false) Long assigneeId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String keyword) {
        IPage<ExternalAccountReference> result = externalAccountService.searchAccountsByKeyword(keyword, page, size, systemId,
                assigneeType, assigneeId, status,
                assetScopeService.getAccessibleEngineerIds(SecurityUtils.currentRole(), SecurityUtils.currentUserId()));
        return ApiResult.success(toDtoPage(result));
    }

    @PostMapping
    @PreAuthorize("hasAnyRole('管理者', 'HR')")
    public ApiResult<ExternalAccountReferenceDto> register(@RequestBody AccountRegisterRequest req) {
        Long currentUserId = SecurityUtils.currentUserId();
        ExternalAccountReference registered = externalAccountService.registerAccountReference(
                req.getSystemId(),
                req.getAccountIdentifier(),
                req.getAssigneeType(),
                req.getAssigneeId(),
                req.getPermissionLevel(),
                currentUserId
        );
        return ApiResult.success(withAssigneeName(ExternalAccountReferenceDto.from(registered)));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAnyRole('管理者', 'HR')")
    public ApiResult<ExternalAccountReferenceDto> update(@PathVariable Long id, @RequestBody AccountRegisterRequest req) {
        Long currentUserId = SecurityUtils.currentUserId();
        ExternalAccountReference updated = externalAccountService.updateAccountReference(
                id,
                req.getAccountIdentifier(),
                req.getPermissionLevel(),
                currentUserId
        );
        return ApiResult.success(withAssigneeName(ExternalAccountReferenceDto.from(updated)));
    }

    @PostMapping("/{id}/confirm-revoke")
    @PreAuthorize("hasAnyRole('管理者', 'HR')")
    public ApiResult<ExternalAccountReferenceDto> confirmRevoke(
            @PathVariable Long id,
            @RequestHeader(value = "X-Correlation-ID", required = false) String correlationId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        // principalの文字列/外部subjectをユーザーIDとして扱わず、必ずsys_userの実体へ解決する。
        String username = SecurityUtils.currentUsername();
        Long currentUserId = null;
        if (username != null && !username.isBlank()) {
            SysUser principalUser = sysUserMapper.selectByUsernameAndTenant(
                    username, AccountingTenantContextHolder.requireTenantContext());
            currentUserId = principalUser != null ? principalUser.getId() : null;
        }
        // principalをsys_user.idへ解決できない場合はサービス側で拒否する。SYSTEMへの降格は禁止。
        ExternalAccountReference confirmed = externalAccountService.confirmRevokeManually(
                id, currentUserId, correlationId, idempotencyKey);
        return ApiResult.success(withAssigneeName(ExternalAccountReferenceDto.from(confirmed)));
    }

    @GetMapping(value = "/export.csv", produces = "text/csv;charset=UTF-8")
    public ResponseEntity<byte[]> export(
            @RequestParam(required = false) Long systemId,
            @RequestParam(required = false) String assigneeType,
            @RequestParam(required = false) Long assigneeId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String keyword) {
        IPage<ExternalAccountReference> result = externalAccountService.searchAccountsByKeyword(keyword, 1, 10000, systemId,
                assigneeType, assigneeId, status,
                assetScopeService.getAccessibleEngineerIds(SecurityUtils.currentRole(), SecurityUtils.currentUserId()));
        StringBuilder csv = new StringBuilder(CsvUtils.UTF8_BOM);
        // 列構成は従来どおり、見出しと状態・確認主体・確認チャネルは画面と同じ表示名で出す（#1009）。
        CsvUtils.appendLine(csv, message("common.id", "ID"),
                message("asset.accounts.csv.systemId", "システムID"),
                message("asset.accounts.col.accountIdentifier", "アカウント識別子"),
                message("common.status", "ステータス"),
                message("asset.accounts.col.revokeRequestedBy", "要求起票者"),
                message("asset.accounts.col.actorType", "確認主体"),
                message("asset.accounts.col.confirmationSource", "確認チャネル"),
                message("asset.accounts.csv.actorTypeDisplay", "確認主体（表示名）"),
                message("asset.accounts.csv.confirmationSourceDisplay", "確認チャネル（表示名）"),
                message("asset.accounts.csv.humanUserId", "確認者ユーザーID"));
        for (ExternalAccountReference reference : result.getRecords()) {
            ExternalAccountReferenceDto dto = ExternalAccountReferenceDto.from(reference);
            String actorType = actorTypeLabel(dto.getActorType());
            String confirmationSource = confirmationSourceLabel(dto.getConfirmationSource());
            CsvUtils.appendLine(csv,
                    String.valueOf(dto.getId()), String.valueOf(dto.getSystemId()), dto.getAccountIdentifier(),
                    statusLabel(dto.getStatus()),
                    dto.getRevokeRequestedBy() == null ? "" : String.valueOf(dto.getRevokeRequestedBy()),
                    actorType, confirmationSource, actorType, confirmationSource,
                    dto.getHumanUserId() == null ? "" : String.valueOf(dto.getHumanUserId()));
        }
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=external-account-references.csv")
                .contentType(MediaType.parseMediaType("text/csv;charset=UTF-8"))
                .body(csv.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private String message(String key, String japaneseDefault) {
        return messageSource == null ? japaneseDefault
                : messageSource.getMessage(key, null, japaneseDefault,
                        org.springframework.context.i18n.LocaleContextHolder.getLocale());
    }

    /** 画面（asset-accounts.js）と同じ表示名。未知コードは画面同様そのまま出す。 */
    private String statusLabel(String status) {
        if (status == null || status.isBlank()) return "";
        return switch (status) {
            case "ACTIVE" -> message("asset.accounts.status.ACTIVE", "有効");
            case "PENDING_CONFIRMATION" -> message("asset.accounts.status.PENDING_CONFIRMATION", "確認待ち");
            case "UNKNOWN" -> message("asset.accounts.status.UNKNOWN", "要確認");
            case "EXCEPTION_HOLD" -> message("asset.accounts.status.EXCEPTION_HOLD", "保留");
            case "SUSPENDED" -> message("asset.accounts.status.SUSPENDED", "停止中");
            case "REVOKED" -> message("asset.accounts.status.REVOKED", "失効済");
            default -> status;
        };
    }

    private String actorTypeLabel(String actorType) {
        if (actorType == null || actorType.isBlank() || "未確認".equals(actorType)) {
            return message("asset.accounts.unconfirmed", "未確認");
        }
        return switch (actorType) {
            case "HUMAN" -> message("lifecycle.event.actorType.HUMAN", "担当者");
            case "SYSTEM" -> message("lifecycle.event.actorType.SYSTEM", "システム");
            case "PROVIDER" -> message("lifecycle.event.actorType.PROVIDER", "外部連携");
            case "LEGACY_UNRESOLVED" -> message("lifecycle.event.actorType.LEGACY_UNRESOLVED", "記録者不明");
            default -> actorType;
        };
    }

    private String confirmationSourceLabel(String source) {
        if (source == null || source.isBlank() || "未確認".equals(source)) {
            return message("asset.accounts.unconfirmed", "未確認");
        }
        return switch (source) {
            case "MANUAL_API" -> message("asset.accounts.confirmationSource.MANUAL_API", "画面・API");
            case "SCHEDULER_POLL" -> message("asset.accounts.confirmationSource.SCHEDULER_POLL", "定期処理");
            case "PROVIDER_SYNC" -> message("asset.accounts.confirmationSource.PROVIDER_SYNC", "外部連携同期");
            case "PROVIDER_CALLBACK" -> message("asset.accounts.confirmationSource.PROVIDER_CALLBACK", "外部連携通知");
            case "LEGACY_UNRESOLVED" -> message("asset.accounts.confirmationSource.LEGACY_UNRESOLVED", "未記録");
            default -> source;
        };
    }

    private IPage<ExternalAccountReferenceDto> toDtoPage(IPage<ExternalAccountReference> source) {
        Page<ExternalAccountReferenceDto> page = new Page<>(source.getCurrent(), source.getSize(), source.getTotal());
        java.util.List<ExternalAccountReferenceDto> dtos =
                source.getRecords().stream().map(ExternalAccountReferenceDto::from).toList();
        populateAssigneeNames(dtos);
        page.setRecords(dtos);
        return page;
    }

    /** 紐付け先の表示名を詰める（#297。他tenantの氏名は出さない）。 */
    private void populateAssigneeNames(java.util.List<ExternalAccountReferenceDto> dtos) {
        java.util.Set<com.ses.service.impl.AssetAssigneeNameResolver.AssigneeKey> keys = new java.util.HashSet<>();
        for (ExternalAccountReferenceDto dto : dtos) {
            keys.add(new com.ses.service.impl.AssetAssigneeNameResolver.AssigneeKey(
                    dto.getAssigneeType(), dto.getAssigneeId()));
        }
        java.util.Map<com.ses.service.impl.AssetAssigneeNameResolver.AssigneeKey, String> names =
                assigneeNameResolver.resolveAll(keys);
        for (ExternalAccountReferenceDto dto : dtos) {
            dto.setAssigneeName(names.get(new com.ses.service.impl.AssetAssigneeNameResolver.AssigneeKey(
                    dto.getAssigneeType(), dto.getAssigneeId())));
        }
    }

    private ExternalAccountReferenceDto withAssigneeName(ExternalAccountReferenceDto dto) {
        populateAssigneeNames(java.util.List.of(dto));
        return dto;
    }

    @GetMapping("/systems")
    public ApiResult<List<ExternalAccountSystem>> getSystems(
            @RequestParam(defaultValue = "false") boolean includeInactive) {
        return ApiResult.success(externalAccountService.getAllSystems(includeInactive));
    }

    @PostMapping("/systems")
    @PreAuthorize("hasAnyRole('管理者', 'HR')")
    public ApiResult<ExternalAccountSystem> saveSystem(@jakarta.validation.Valid @RequestBody ExternalAccountSystem system) {
        ExternalAccountSystem saved = externalAccountService.saveSystem(system);
        return ApiResult.success(saved);
    }

    @Data
    public static class AccountRegisterRequest {
        private Long systemId;
        private String accountIdentifier;
        private String assigneeType;
        private Long assigneeId;
        private String permissionLevel;
    }
}
