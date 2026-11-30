package com.ses.controller.api;

import com.ses.common.result.ApiResult;
import com.ses.entity.PermissionGroup;
import com.ses.service.security.PermissionGroupManagementService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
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
        Set<Long> groupIds = request == null ? Set.of() : request.groupIds();
        com.ses.service.security.AdministratorOperationService operations = administratorOperations.getIfAvailable();
        if (operations == null) {
            permissionGroupManagementService.replaceAssignments(userId, groupIds, authentication);
            return ApiResult.success(true);
        }
        if (!operations.isAdministrator(userId)) {
            return ApiResult.success(operations.runOrdinary(userId, () -> {
                permissionGroupManagementService.replaceAssignments(userId, groupIds, authentication);
                return true;
            }));
        }
        operations.run(com.ses.service.security.AccountSecurityEventType.PERMISSION_GROUP_CHANGED, userId, true,
                request == null ? null : request.operationReason(), authentication, httpRequest, () -> {
                    permissionGroupManagementService.replaceAssignments(userId, groupIds, authentication);
                    return true;
                });
        return ApiResult.success(true);
    }

    /** @param operationReason 対象が管理者の時の理由 */
    public record AssignmentRequest(Set<Long> groupIds, String operationReason) {
    }
}
