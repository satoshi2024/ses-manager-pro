package com.ses.dto.security;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * 緊急の口座の登録し直しの申請（ENT-BREAKGLASS-UI B2）。
 *
 * @param targetUserId  対象の緊急の口座
 * @param reason        理由（承認の理由・口座の記録にも使う）
 * @param correlationId 管理番号（社内の変更の記録の番号）
 */
public record BreakGlassAccountResetRequest(
        @NotNull(message = "{error.breakGlassReset.invalidRequest}") Long targetUserId,
        @NotBlank(message = "{error.breakGlassReset.invalidRequest}")
        @Size(max = 200, message = "{securitySettings.reset.reasonTooLong}") String reason,
        @NotBlank(message = "{error.breakGlassReset.invalidRequest}")
        @Size(max = 100, message = "{error.breakGlassReset.invalidRequest}") String correlationId) {
}
