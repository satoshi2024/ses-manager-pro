package com.ses.controller.api;

import com.ses.common.exception.BusinessException;
import com.ses.common.result.ApiResult;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.security.ActivationIssuedResponse;
import com.ses.dto.security.BreakGlassAccountResetRequest;
import com.ses.entity.BreakGlassIncident;
import com.ses.service.security.AccountSecurityEventType;
import com.ses.service.security.AdministratorOperationService;
import com.ses.service.security.BreakGlassAccountResetService;
import com.ses.service.security.UserActivationService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 緊急の口座の登録し直し（管理者。ENT-BREAKGLASS-UI B2）。申請と承認は緊急の手続の表に残り、一覧は
 * {@code GET /api/security/break-glass/incidents}、取消しは {@code POST /api/security/break-glass/incidents/{id}/close}。
 * 設定コードは承認の応答だけに載せ、URL の path・query・log に出さない。
 */
@RestController
@RequestMapping("/api/security/break-glass/account-resets")
@PreAuthorize("hasRole('管理者')")
@RequiredArgsConstructor
public class BreakGlassAccountResetApiController {

    private final BreakGlassAccountResetService resetService;
    private final AdministratorOperationService operations;

    /** 対象にできる緊急の口座と、この構成で受け付けるか。 */
    @GetMapping("/targets")
    public ApiResult<BreakGlassAccountResetService.Targets> targets() {
        return ApiResult.success(resetService.targets(actorId()));
    }

    @PostMapping
    public ApiResult<Long> request(@Valid @RequestBody BreakGlassAccountResetRequest body) {
        BreakGlassIncident incident = resetService.request(actorId(), body.targetUserId(), body.reason(), body.correlationId());
        return ApiResult.success(incident.getId());
    }

    /**
     * 起票者と別の管理者が承認し、設定コードを受け取る。対象が管理者の操作として、直前の確認と理由（申請の理由）を求め、口座の記録を残し、
     * 本人と全ての管理者へ知らせる（{@link AdministratorOperationService#run}）。
     */
    @PostMapping("/{id}/approve")
    public ResponseEntity<ApiResult<ActivationIssuedResponse>> approve(@PathVariable Long id, Authentication authentication,
                                                                       HttpServletRequest request) {
        Long actorId = actorId();
        BreakGlassAccountResetService.Pending pending = resetService.pending(id);
        UserActivationService.Issued issued = operations.run(AccountSecurityEventType.ACTIVATION_ISSUED, pending.targetUserId(),
                true, pending.reason(), authentication, request,
                () -> resetService.approve(actorId, authentication.getName(), id, pending.targetUserId()));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResult.success(new ActivationIssuedResponse(
                issued.code(), "/activate#" + issued.code(), issued.purpose(), issued.expiresAt())));
    }

    private static Long actorId() {
        Long id = SecurityUtils.currentUserId();
        if (id == null) {
            throw BusinessException.of(403, "error.accessDenied");
        }
        return id;
    }
}
