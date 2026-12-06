package com.ses.service.security;

import java.time.LocalDateTime;

/**
 * 払った試行で上限に達した時の、本人の確認を止める期限（照合が誤りだった時に知らせる）。
 *
 * @param until   止める期限
 * @param stopped 長い窓（24時間）の上限に達した（本人と全ての管理者へ知らせ、管理者が解除できる）か
 */
public record MfaAttemptLimit(LocalDateTime until, boolean stopped) {
}
