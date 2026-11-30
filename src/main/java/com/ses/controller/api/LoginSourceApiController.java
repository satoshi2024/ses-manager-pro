package com.ses.controller.api;

import com.ses.common.result.ApiResult;
import com.ses.dto.security.OperationReasonRequest;
import com.ses.service.security.AdministratorOperationService;
import com.ses.service.security.LoginThrottle;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 送信元の合計によるログインの停止の解除（管理者。ENT-AUTH-E3 P3-7）。同じ NAT の1人の誤りで、端末の cookie を持たない全員が入れない時に使う。
 * 送信元は hash でしか持たないため、止まっている送信元を全て解除する。
 */
@RestController
@RequestMapping("/api/users/login-sources")
@RequiredArgsConstructor
@PreAuthorize("hasRole('管理者')")
public class LoginSourceApiController {

    private final AdministratorOperationService operations;
    private final LoginThrottle loginThrottle;

    @PostMapping("/release")
    public ApiResult<Boolean> release(@Valid @RequestBody OperationReasonRequest body, Authentication authentication,
                                      HttpServletRequest request) {
        operations.runUnbound("ACCOUNT_LOGIN_SOURCES_RELEASED", body.reason(), authentication, request, loginThrottle::releaseSources);
        return ApiResult.success(true);
    }
}
