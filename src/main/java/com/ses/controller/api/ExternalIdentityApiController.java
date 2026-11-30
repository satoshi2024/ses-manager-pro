package com.ses.controller.api;

import com.ses.common.result.ApiResult;
import com.ses.dto.security.ExternalIdentityProvisionRequest;
import com.ses.entity.UserExternalIdentity;
import com.ses.service.ExternalIdentityProvisioningService;
import com.ses.service.security.AccountSecurityEventType;
import com.ses.service.security.AdministratorOperationService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理者承認済みのOIDC外部identity link API。更新系のためCSRF/監査対象となる。
 *
 * <p>登記した人は、その外部 ID で本人として入れる。対象が管理者の時は、設定コードの発行等と同じく、直前の確認・理由・記録・通知・冷却を
 * 通す（ENT-AUTH-E2 P1-1。隔離・解除の入口を足す時も同じ）。既に承認済みの同じ登記は何も変えないので、記録も通知も冷却もしない（繰り返して
 * 他の管理者の確認を止める手段にしない。E3 P3-2）。</p>
 */
@RestController
@RequestMapping("/api/identity-providers/{providerId}/external-identities")
@RequiredArgsConstructor
@PreAuthorize("hasRole('管理者')")
public class ExternalIdentityApiController {

    private final ExternalIdentityProvisioningService provisioningService;
    private final ObjectProvider<AdministratorOperationService> administratorOperations;

    @PostMapping
    public ApiResult<UserExternalIdentity> provision(@PathVariable Long providerId,
                                                     @Valid @RequestBody ExternalIdentityProvisionRequest request,
                                                     Authentication authentication, HttpServletRequest httpRequest) {
        AdministratorOperationService operations = administratorOperations.getObject();
        Long userId = request.getUserId();
        if (!operations.isAdministrator(userId)) {
            return ApiResult.success(operations.runOrdinary(userId, () -> provisioningService.provision(providerId, request)));
        }
        return ApiResult.success(operations.run(AccountSecurityEventType.EXTERNAL_IDENTITY_LINKED, userId, true,
                request.getOperationReason(), authentication, httpRequest,
                () -> provisioningService.provisionReporting(providerId, request),
                ExternalIdentityProvisioningService.Provisioned::changed).link());
    }
}
