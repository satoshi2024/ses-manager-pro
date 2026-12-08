package com.ses.controller.api;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.ses.common.result.ApiResult;
import com.ses.dto.security.ExternalIdentityCandidateDto;
import com.ses.dto.security.ExternalIdentityLinkDto;
import com.ses.dto.security.ExternalIdentityProvisionRequest;
import com.ses.dto.security.OperationReasonRequest;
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
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 管理者承認済みのOIDC外部identity link API。更新系のためCSRF/監査対象となる。
 *
 * <p>登記した人は、その外部 ID で本人として入れる。対象が管理者の時は、設定コードの発行等と同じく、直前の確認・理由・記録・通知・冷却を
 * 通す（ENT-AUTH-E2 P1-1。隔離・解除の入口を足す時も同じ）。既に承認済みの同じ登記は何も変えないので、記録も通知も冷却もしない（繰り返して
 * 他の管理者の確認を止める手段にしない。E3 P3-2）。</p>
 *
 * <p>一覧・登録先の候補・解除（ENT-AUTH-F2）は、利用者管理の画面の「シングルサインオン」の tab が使う。解除は対象が管理者かに関わらず
 * 理由を求め、口座の記録に残す（管理者なら、直前の確認も求めて全ての管理者へ知らせる）。本人の登録は解除できない。</p>
 */
@RestController
@RequestMapping("/api/identity-providers/{providerId}/external-identities")
@RequiredArgsConstructor
@PreAuthorize("hasRole('管理者')")
public class ExternalIdentityApiController {

    private final ExternalIdentityProvisioningService provisioningService;
    private final ObjectProvider<AdministratorOperationService> administratorOperations;

    /** 登録の一覧（設定の tenant の登録だけ。userId で絞れる）。 */
    @GetMapping
    public ApiResult<IPage<ExternalIdentityLinkDto>> list(@PathVariable Long providerId,
                                                          @RequestParam(required = false) Long userId,
                                                          @RequestParam(defaultValue = "1") long current,
                                                          @RequestParam(defaultValue = "20") long size) {
        return ApiResult.success(provisioningService.page(providerId, userId, current, size));
    }

    /** 登録先に選べる利用者（有効な利用者だけ。利用者名・氏名で検索）。 */
    @GetMapping("/candidates")
    public ApiResult<List<ExternalIdentityCandidateDto>> candidates(@PathVariable Long providerId,
                                                                    @RequestParam(required = false) String keyword) {
        return ApiResult.success(provisioningService.candidates(providerId, keyword));
    }

    /** 登録の解除。以後その外部 ID ではログインできない。承認済みの登録の解除なら、利用者の session も全て失効する。 */
    @PostMapping("/{id}/revoke")
    public ApiResult<UserExternalIdentity> revoke(@PathVariable Long providerId, @PathVariable Long id,
                                                  @Valid @RequestBody OperationReasonRequest request,
                                                  Authentication authentication, HttpServletRequest httpRequest) {
        AdministratorOperationService operations = administratorOperations.getObject();
        Long userId = provisioningService.revocationTarget(providerId, id);
        return ApiResult.success(operations.run(AccountSecurityEventType.EXTERNAL_IDENTITY_REVOKED, userId,
                operations.isAdministrator(userId), request.reason(), authentication, httpRequest,
                () -> provisioningService.revoke(providerId, id, userId),
                ExternalIdentityProvisioningService.Revoked::changed).link());
    }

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
