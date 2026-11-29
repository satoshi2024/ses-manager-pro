package com.ses.service.security;

import jakarta.servlet.http.HttpServletRequest;

import java.time.LocalDateTime;

public interface MfaAttemptService {
    void assertAllowed(Long userId, HttpServletRequest request);
    /** 失敗を数える。この失敗で本人の確認が（どの session・送信元からも）止まったなら、止めた期限を返す（それ以外は null）。 */
    LocalDateTime recordFailure(Long userId, HttpServletRequest request);
    void recordSuccess(Long userId, HttpServletRequest request);
}
