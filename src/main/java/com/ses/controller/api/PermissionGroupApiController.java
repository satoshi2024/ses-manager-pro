package com.ses.controller.api;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.ses.common.exception.BusinessException;
import com.ses.common.result.ApiResult;
import com.ses.dto.user.PermissionAssignmentDto;
import com.ses.dto.user.PrivacyAdministratorCountDto;
import com.ses.entity.PermissionGroup;
import com.ses.service.security.PermissionGroupManagementService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Set;

/** 管理者向けpermission group割当API。 */
@RestController
@RequestMapping("/api/permission-groups")
@RequiredArgsConstructor
@org.springframework.security.access.prepost.PreAuthorize("hasRole('管理者')")
public class PermissionGroupApiController {

    private final PermissionGroupManagementService permissionGroupManagementService;
    private final org.springframework.beans.factory.ObjectProvider<com.ses.service.security.AdministratorOperationService>
            administratorOperations;

    @GetMapping
    public ApiResult<List<PermissionGroup>> list() {
        return ApiResult.success(permissionGroupManagementService.listGroups());
    }

    @GetMapping("/users/{userId}")
    public ApiResult<Set<Long>> assigned(@PathVariable Long userId) {
        return ApiResult.success(permissionGroupManagementService.assignedGroupIds(userId));
    }

    @PutMapping("/users/{userId}")
    public ApiResult<Boolean> replace(@PathVariable Long userId,
                                      @RequestBody AssignmentRequest request,
                                      Authentication authentication,
                                      jakarta.servlet.http.HttpServletRequest httpRequest) {
        // 編集の元の割当は必須（送らないと、他の管理者が先に変えた割当を見ないまま上書きできてしまう）。
        if (request == null || request.expectedGroupIds() == null) {
            throw BusinessException.of(400, "error.permission.expectedRequired");
        }
        if (request.expectedGroupIds().contains(null)
                || (request.groupIds() != null && request.groupIds().contains(null))) {
            throw BusinessException.of(400, "error.permission.invalidGroup");
        }
        Set<Long> groupIds = request.groupIds() == null ? Set.of() : request.groupIds();
        Set<Long> expectedGroupIds = request.expectedGroupIds();
        com.ses.service.security.AdministratorOperationService operations = administratorOperations.getIfAvailable();
        if (operations == null) {
            permissionGroupManagementService.replaceAssignments(userId, groupIds, expectedGroupIds, authentication,
                    confirmation(request));
            return ApiResult.success(true);
        }
        if (!operations.isAdministrator(userId)) {
            return ApiResult.success(operations.runOrdinary(userId, () -> {
                permissionGroupManagementService.replaceAssignments(userId, groupIds, expectedGroupIds, authentication,
                    confirmation(request));
                return true;
            }));
        }
        operations.run(com.ses.service.security.AccountSecurityEventType.PERMISSION_GROUP_CHANGED, userId, true,
                request.operationReason(), authentication, httpRequest, () -> {
                    permissionGroupManagementService.replaceAssignments(userId, groupIds, expectedGroupIds, authentication,
                    confirmation(request));
                    return true;
                });
        return ApiResult.success(true);
    }

    /** 利用者と割当の一覧（割当の画面）。 */
    @GetMapping("/assignments")
    public ApiResult<IPage<PermissionAssignmentDto>> assignments(
            @RequestParam(defaultValue = "1") long current,
            @RequestParam(defaultValue = "20") long size,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String role) {
        return ApiResult.success(permissionGroupManagementService.pageAssignments(current, size, keyword, role));
    }

    /** 個人情報の管理者の今の人数と、個人情報の機能を開くのに要る人数。 */
    @GetMapping("/privacy-administrators")
    public ApiResult<PrivacyAdministratorCountDto> privacyAdministrators() {
        return ApiResult.success(permissionGroupManagementService.privacyAdministratorCount());
    }

    /**
     * {@code expectedGroupIds} は編集の元の割当（必須。割当ての無い利用者は空の配列）。{@code operationReason} は対象が管理者の時の理由
     * （ENT-AUTH-E）。
     */
    public record AssignmentRequest(Set<Long> groupIds, Set<Long> expectedGroupIds, String operationReason,
                                    Boolean stressOperatorConfirmed, String stressOperatorReason) {
        public AssignmentRequest(Set<Long> groupIds, Set<Long> expectedGroupIds, String operationReason) {
            this(groupIds, expectedGroupIds, operationReason, null, null);
        }
    }

    private static com.ses.service.security.PermissionGroupManagementService.HealthAssignmentConfirmation
            confirmation(AssignmentRequest request) {
        if (request == null || request.stressOperatorConfirmed() == null
                && request.stressOperatorReason() == null) {
            return null;
        }
        return new com.ses.service.security.PermissionGroupManagementService.HealthAssignmentConfirmation(
                Boolean.TRUE.equals(request.stressOperatorConfirmed()), request.stressOperatorReason());
    }
}
