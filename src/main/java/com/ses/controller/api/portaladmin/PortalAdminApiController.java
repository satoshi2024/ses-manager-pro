package com.ses.controller.api.portaladmin;

import com.ses.common.result.ApiResult;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.portal.PortalInvitationAdminDto;
import com.ses.dto.portal.PortalSessionAdminDto;
import com.ses.dto.portal.PortalUserAdminDto;
import com.ses.dto.portal.PortalUserEngineerLinkDto;
import com.ses.entity.PortalInvitation;
import com.ses.entity.PortalOrganization;
import com.ses.entity.PortalUser;
import com.ses.service.portal.PortalAdminService;
import com.ses.service.portal.PortalEngineerLinkService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * portal管理API（/api/portal-admin/**。B1）。
 * menu portal-admin（管理者・営業）配下。管理者は全件、営業は自担当顧客のportal組織のみ（DataScope。
 * design §6.2）。BP組織の管理・組織作成・MFA reset・規約発行は管理者のみ。HR/要員はメニュー権限で到達不可。
 */
@RestController
@RequestMapping("/api/portal-admin")
@RequiredArgsConstructor
public class PortalAdminApiController {

    private final PortalAdminService adminService;
    private final com.ses.service.security.DataScopeService dataScopeService;
    private final PortalEngineerLinkService engineerLinkService;

    private boolean isAdmin() {
        return "管理者".equals(SecurityUtils.currentRole());
    }

    private boolean isSales() {
        return "営業".equals(SecurityUtils.currentRole());
    }

    /** 営業の可視顧客ID集合（DataScope未発動なら全顧客=null）。 */
    private Set<Long> salesCustomerIds() {
        if (dataScopeService.isSalesDataScoped()) {
            Set<Long> ids = dataScopeService.allowedCustomerIds();
            return ids == null ? Set.of() : ids;
        }
        return null; // 全顧客
    }

    /** 営業の可視portal組織ID集合（null=全件（管理者）、空集合=0件）。一覧のSQL境界に使う。 */
    private Set<Long> salesOrgIds() {
        if (isAdmin()) {
            return null;
        }
        Set<Long> customerIds = salesCustomerIds();
        // 可視判定にはIDだけが必要。名称・ユーザー数の一括解決を伴うorgs()は使わない。
        return adminService.orgIds(customerIds, false);
    }

    // ===== 組織 =====

    @GetMapping("/orgs")
    public ApiResult<com.baomidou.mybatisplus.extension.plugins.pagination.Page<com.ses.dto.portal.PortalOrganizationAdminDto>> orgs(
            @RequestParam(defaultValue = "1") long current,
            @RequestParam(defaultValue = "20") long size) {
        boolean admin = isAdmin();
        return ApiResult.success(adminService.orgs(current, size,
                admin ? null : salesCustomerIds(), admin));
    }

    @PostMapping("/orgs")
    public ApiResult<PortalOrganization> createOrg(@RequestBody Map<String, Object> body) {
        requireAdmin();
        return ApiResult.success(adminService.createOrg(
                (String) body.get("type"),
                longOrNull(body.get("customerId")),
                longOrNull(body.get("bpCompanyId"))));
    }

    @PutMapping("/orgs/{id}/status")
    public ApiResult<Void> setOrgStatus(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        requireAdmin();
        adminService.setOrgStatus(id, (String) body.get("status"));
        return ApiResult.success(null);
    }

    // ===== user（停止/再開・org-adminは管理者のみ。営業は参照のみ: design §6.2） =====

    @GetMapping("/orgs/{orgId}/users")
    public ApiResult<com.baomidou.mybatisplus.extension.plugins.pagination.Page<PortalUserAdminDto>> users(
            @PathVariable Long orgId,
            @RequestParam(defaultValue = "1") long current,
            @RequestParam(defaultValue = "20") long size) {
        assertOrgVisible(orgId);
        var page = adminService.users(current, size, orgId);
        var dtoPage = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<PortalUserAdminDto>(
                page.getCurrent(), page.getSize(), page.getTotal());
        dtoPage.setRecords(page.getRecords().stream().map(PortalUserAdminDto::from).toList());
        return ApiResult.success(dtoPage);
    }

    @PutMapping("/users/{id}/status")
    public ApiResult<Void> setUserStatus(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        requireAdmin();
        assertUserVisible(id);
        adminService.setUserStatus(id, (String) body.get("status"));
        return ApiResult.success(null);
    }

    @PostMapping("/users/{id}/mfa-reset")
    public ApiResult<Void> resetUserMfa(@PathVariable Long id) {
        requireAdmin();
        adminService.resetUserMfa(id);
        return ApiResult.success(null);
    }

    /** パスワード再設定リンクの送信（#1202。管理者のみ）。 */
    @PostMapping("/users/{id}/password-reset")
    public ApiResult<Void> sendPasswordResetLink(@PathVariable Long id) {
        requireAdmin();
        assertUserVisible(id);
        adminService.sendPasswordResetLink(id);
        return ApiResult.success(null);
    }

    @PutMapping("/users/{id}/org-admin")
    public ApiResult<Void> setOrgAdmin(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        requireAdmin();
        assertUserVisible(id);
        adminService.setUserOrgAdmin(id, Boolean.TRUE.equals(body.get("orgAdmin")));
        return ApiResult.success(null);
    }

    // ===== 要員との紐付け（NF01 退社自動処理の対象特定。管理者のみ: 決定 Q-10） =====
    // SecurityConfigでも /api/portal-admin/users/*/engineer-links と /api/portal-admin/engineer-links/** を
    // 管理者に静的限定する。tenant・対象の存在・監査はserviceが判定・記録する。

    @GetMapping("/users/{id}/engineer-links")
    public ApiResult<List<PortalUserEngineerLinkDto>> engineerLinks(@PathVariable Long id) {
        requireAdmin();
        return ApiResult.success(engineerLinkService.listForPortalUser(id));
    }

    @PostMapping("/users/{id}/engineer-links")
    public ApiResult<PortalUserEngineerLinkDto> registerEngineerLink(@PathVariable Long id,
                                                                     @RequestBody(required = false) Map<String, Object> body) {
        requireAdmin();
        Long engineerId = body == null ? null : longOrNull(body.get("engineerId"));
        return ApiResult.success(engineerLinkService.register(id, engineerId));
    }

    @PostMapping("/engineer-links/{linkId}/release")
    public ApiResult<PortalUserEngineerLinkDto> releaseEngineerLink(@PathVariable Long linkId) {
        requireAdmin();
        return ApiResult.success(engineerLinkService.release(linkId));
    }

    // ===== 招待（発行は管理者のみ。営業は自担当顧客の一覧参照のみ: design §6.2） =====

    @PostMapping("/orgs/{orgId}/invitations")
    public ApiResult<PortalInvitationAdminDto> createInvitation(@PathVariable Long orgId,
                                                                @RequestBody Map<String, Object> body,
                                                                HttpServletRequest request) {
        requireAdmin();
        assertOrgVisible(orgId);
        return ApiResult.success(adminService.invitationDto(adminService.createInvitation(orgId,
                (String) body.get("email"), (String) body.get("role"), request)));
    }

    @GetMapping("/invitations")
    public ApiResult<com.baomidou.mybatisplus.extension.plugins.pagination.Page<PortalInvitationAdminDto>> invitations(
            @RequestParam(defaultValue = "1") long current,
            @RequestParam(defaultValue = "20") long size,
            @RequestParam(required = false) Long orgId) {
        if (orgId != null) {
            assertOrgVisible(orgId);
        }
        return ApiResult.success(adminService.invitations(current, size, orgId, salesOrgIds()));
    }

    /** 招待の取消（#1200。管理者のみ）。 */
    @PostMapping("/invitations/{id}/cancel")
    public ApiResult<PortalInvitationAdminDto> cancelInvitation(@PathVariable Long id) {
        requireAdmin();
        assertInvitationVisible(id);
        return ApiResult.success(adminService.cancelInvitation(id));
    }

    /** 招待の送り直し（#1200。管理者のみ。旧リンクは無効になる）。 */
    @PostMapping("/invitations/{id}/resend")
    public ApiResult<PortalInvitationAdminDto> resendInvitation(@PathVariable Long id) {
        requireAdmin();
        assertInvitationVisible(id);
        return ApiResult.success(adminService.resendInvitation(id));
    }

    // ===== session（失効は管理者のみ） =====

    @GetMapping("/users/{id}/sessions")
    public ApiResult<List<PortalSessionAdminDto>> sessions(@PathVariable Long id) {
        assertUserVisible(id);
        return ApiResult.success(adminService.sessions(id).stream()
                .map(PortalSessionAdminDto::from)
                .toList());
    }

    @PostMapping("/users/{id}/sessions/revoke")
    public ApiResult<Void> revokeSession(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        requireAdmin();
        assertUserVisible(id);
        adminService.revokeSession(longOrNull(body.get("sessionId")), id);
        return ApiResult.success(null);
    }

    // ===== access log =====

    @GetMapping("/access-logs")
    public ApiResult<com.baomidou.mybatisplus.extension.plugins.pagination.Page<com.ses.dto.portal.PortalAccessLogAdminDto>> accessLogs(
            @RequestParam(defaultValue = "1") long current,
            @RequestParam(defaultValue = "20") long size,
            @RequestParam(required = false) Long orgId,
            @RequestParam(required = false) String action) {
        if (orgId != null) {
            assertOrgVisible(orgId);
        }
        return ApiResult.success(adminService.accessLogs(current, size, orgId, action, salesOrgIds()));
    }

    // ===== 利用規約 =====

    @GetMapping("/terms")
    public ApiResult<com.ses.dto.portal.PortalTermsAdminDto> terms() {
        return ApiResult.success(adminService.currentTerms());
    }

    @PutMapping("/terms")
    public ApiResult<com.ses.dto.portal.PortalTermsAdminDto> publishTerms(@RequestBody Map<String, Object> body) {
        requireAdmin();
        adminService.publishTerms((String) body.get("version"), (String) body.get("body"));
        return ApiResult.success(adminService.currentTerms());
    }

    // ===== ヘルパー =====

    private void requireAdmin() {
        if (!isAdmin()) {
            throw com.ses.common.exception.BusinessException.of(403, "error.forbidden");
        }
    }

    /** 組織の可視性: 管理者は全件。営業は自担当顧客のCUSTOMER組織のみ（BP組織は404秘匿）。 */
    private void assertOrgVisible(Long orgId) {
        if (isAdmin()) {
            return;
        }
        if (!isSales()) {
            throw com.ses.common.exception.BusinessException.of(403, "error.forbidden");
        }
        PortalOrganization org = adminService.orgById(orgId);
        if (org == null || !"CUSTOMER".equals(org.getType())) {
            throw com.ses.common.exception.BusinessException.of(404, "error.scope.notFound");
        }
        Set<Long> customerIds = salesCustomerIds();
        if (customerIds != null && !customerIds.contains(org.getCustomerId())) {
            throw com.ses.common.exception.BusinessException.of(404, "error.scope.notFound");
        }
    }

    /** 招待の可視性: 管理者は全件。営業は自担当顧客の組織の招待のみ（取消・再送は管理者のみのため通常は全件）。 */
    private void assertInvitationVisible(Long invitationId) {
        if (isAdmin()) {
            return;
        }
        PortalInvitation invitation = adminService.invitationById(invitationId);
        if (invitation == null) {
            throw com.ses.common.exception.BusinessException.of(404, "error.scope.notFound");
        }
        assertOrgVisible(invitation.getPortalOrgId());
    }

    /** userの可視性: 管理者は全件。営業は自担当顧客の組織のuserのみ。 */
    private void assertUserVisible(Long userId) {
        if (isAdmin()) {
            return;
        }
        if (!isSales()) {
            throw com.ses.common.exception.BusinessException.of(403, "error.forbidden");
        }
        PortalUser user = adminService.userById(userId);
        if (user == null) {
            throw com.ses.common.exception.BusinessException.of(404, "error.scope.notFound");
        }
        assertOrgVisible(user.getPortalOrgId());
    }

    private Long longOrNull(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number n) {
            return n.longValue();
        }
        try {
            return Long.valueOf(String.valueOf(value));
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
