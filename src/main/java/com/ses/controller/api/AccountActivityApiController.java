package com.ses.controller.api;

import com.ses.common.exception.BusinessException;
import com.ses.common.result.ApiResult;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.security.AccountActivityResponse;
import com.ses.service.security.AccountActivityService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 「自分の安全の設定」の、本人の最近のログイン・失敗・停止。本人以外の指定を受けない。 */
@RestController
@RequestMapping("/api/security/activity")
@RequiredArgsConstructor
public class AccountActivityApiController {

    private final AccountActivityService accountActivityService;

    @GetMapping
    public ApiResult<AccountActivityResponse> activity() {
        Long userId = SecurityUtils.currentUserId();
        if (userId == null) {
            throw BusinessException.of(401, "error.unauthorized");
        }
        return ApiResult.success(accountActivityService.activity(userId));
    }
}
