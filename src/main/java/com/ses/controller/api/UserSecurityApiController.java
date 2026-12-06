package com.ses.controller.api;

import com.ses.common.exception.BusinessException;
import com.ses.common.result.ApiResult;
import com.ses.common.util.SecurityUtils;
import com.ses.config.OidcSecurityProperties;
import com.ses.dto.security.ActivationIssueRequest;
import com.ses.dto.security.ActivationIssuedResponse;
import com.ses.dto.security.OperationReasonRequest;
import com.ses.dto.security.UserSecurityStateResponse;
import com.ses.entity.SysUser;
import com.ses.mapper.SysUserMapper;
import com.ses.service.security.AccountLockService;
import com.ses.service.security.AccountSecurityEventType;
import com.ses.service.security.AdministratorOperationService;
import com.ses.service.security.LocalAccountPolicy;
import com.ses.service.security.LoginThrottle;
import com.ses.service.security.MfaAttemptService;
import com.ses.service.security.MfaService;
import com.ses.service.security.UserActivationPurpose;
import com.ses.service.security.UserActivationService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.LocalDateTime;

/**
 * 利用者の口座の発行・再設定・停止の解除（管理者。ENT-AUTH-E A2・B2）。設定コードは発行の応答だけに載せ、URL の path・query・log に
 * 出さない。
 */
@RestController
@RequestMapping("/api/users/{id}/security")
@RequiredArgsConstructor
@PreAuthorize("hasRole('管理者')")
public class UserSecurityApiController {

    private final UserActivationService activationService;
    private final AdministratorOperationService operations;
    private final LocalAccountPolicy localAccountPolicy;
    private final MfaService mfaService;
    private final MfaAttemptService mfaAttemptService;
    private final AccountLockService accountLockService;
    private final LoginThrottle loginThrottle;
    private final SysUserMapper sysUserMapper;
    private final OidcSecurityProperties oidcProperties;
    private final Clock clock;

    @GetMapping
    public ApiResult<UserSecurityStateResponse> state(@PathVariable Long id) {
        SysUser user = requireUser(id);
        LocalDateTime lockedUntil = user.getLockedUntil();
        return ApiResult.success(new UserSecurityStateResponse(localAccountPolicy.isManaged(user), mfaService.isConfigured(id),
                lockedUntil != null && lockedUntil.isAfter(LocalDateTime.now(clock)) ? lockedUntil : null,
                mfaAttemptService.lockedUntil(id), activationService.active(id)));
    }

    /** 設定コードを発行する（同じ目的の前のコードは使えなくなる）。 */
    @PostMapping("/activation")
    public ResponseEntity<ApiResult<ActivationIssuedResponse>> issue(@PathVariable Long id,
                                                                     @Valid @RequestBody ActivationIssueRequest body,
                                                                     Authentication authentication,
                                                                     HttpServletRequest request) {
        requireUser(id);
        requireNotSelf(id);
        UserActivationService.Issued issued = operations.run(AccountSecurityEventType.ACTIVATION_ISSUED, id,
                operations.isAdministrator(id), body.reason(), authentication, request,
                () -> activationService.issue(currentUserId(), authentication.getName(), id, body.purpose(),
                        operations.isInitialBootstrap(authentication, request)));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResult.success(new ActivationIssuedResponse(
                issued.code(), "/activate#" + issued.code(), issued.purpose(), issued.expiresAt())));
    }

    @DeleteMapping("/activation")
    public ApiResult<Boolean> revoke(@PathVariable Long id, @RequestParam UserActivationPurpose purpose,
                                     Authentication authentication, HttpServletRequest request) {
        requireUser(id);
        // 取消しは止める側の操作なので、対象が管理者でも確認を求めない
        return ApiResult.success(operations.run(AccountSecurityEventType.ACTIVATION_REVOKED, id, false, null, authentication, request,
                () -> activationService.revoke(currentUserId(), authentication.getName(), id, purpose)));
    }

    /** ログインの失敗・確認コードの誤りによる停止を解除する（理由が要る）。 */
    @PostMapping("/login-stop/release")
    public ApiResult<Boolean> release(@PathVariable Long id, @Valid @RequestBody OperationReasonRequest body,
                                      Authentication authentication, HttpServletRequest request) {
        SysUser user = requireUser(id);
        requireNotSelf(id);
        return ApiResult.success(operations.run(AccountSecurityEventType.LOGIN_STOP_RELEASED, id, operations.isAdministrator(id),
                body.reason(), authentication, request, () -> {
                    accountLockService.release(id);
                    mfaAttemptService.release(id);
                    loginThrottle.releaseAccount(id, user.getUsername());
                    return true;
                }));
    }

    private SysUser requireUser(Long id) {
        SysUser user = sysUserMapper.selectByIdAndTenant(id,
                StringUtils.hasText(oidcProperties.getTenantId()) ? oidcProperties.getTenantId() : "default");
        if (user == null) {
            throw BusinessException.of(404, "error.user.notFound");
        }
        return user;
    }

    /** 自分の口座は「自分の安全の設定」で変える（自分への発行・解除は、盗まれた session が本人の口座を作り替える道になる）。 */
    private static void requireNotSelf(Long id) {
        if (id.equals(currentUserId())) {
            throw BusinessException.of(403, "error.activation.self");
        }
    }

    private static Long currentUserId() {
        return SecurityUtils.currentUserId();
    }
}
