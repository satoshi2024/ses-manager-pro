package com.ses.service.security;

import jakarta.servlet.http.HttpSession;

import java.io.Serializable;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * 第一要素（パスワード）だけが済んだ login の期限（ENT-AUTH-D A4）。第二要素が必須の主体の login が置き、第二要素が済むと消える。
 *
 * <p>この印がある間、失敗回数は消さず、永続 session は「第二要素の前」として登録する（同時 session の上限に数えない）。期限を過ぎた、
 * または印の無い必須の主体の session は {@code MfaEnforcementFilter} が止める。</p>
 *
 * <p>印は login ごとに別の値（{@code loginId}）を持ち、同じ session で後から行われた login の印と取り違えない（同じ本人・同じ時刻でも
 * 等しくならない）。</p>
 *
 * @param userId   login した本人（{@code sys_user.id}）
 * @param deadline 第二要素を済ませる期限
 * @param loginId  この login の識別子
 * @param sessionHash 登録した行の handle（登録の後に入れる。登録へ渡す時は null）
 * @param trustedDevice 両方の要素を済ませた browser の枠で払った login か（済んだ時に、払った枠を戻す）
 */
public record SecondFactorPending(Long userId, Instant deadline, String loginId, String sessionHash, boolean trustedDevice)
        implements Serializable {

    public static final String SESSION_ATTRIBUTE = "SES_SECOND_FACTOR_PENDING";

    /** 第二要素の前の session の長さ。 */
    public static final Duration LIFETIME = Duration.ofMinutes(10);

    public SecondFactorPending {
        if (userId == null || deadline == null || loginId == null) {
            throw new IllegalArgumentException("第二要素の前のsessionには本人と期限が必要です");
        }
    }

    public SecondFactorPending(Long userId, Instant deadline) {
        this(userId, deadline, UUID.randomUUID().toString(), null, false);
    }

    /** 登録した行の handle を入れた、session へ置く印。 */
    public SecondFactorPending withSessionHash(String hash) {
        return new SecondFactorPending(userId, deadline, loginId, hash, trustedDevice);
    }

    public SecondFactorPending withTrustedDevice(boolean trusted) {
        return new SecondFactorPending(userId, deadline, loginId, sessionHash, trusted);
    }

    /** 指定の本人の印（無い・別の本人のなら null）。session が無効なら {@link IllegalStateException}。 */
    public static SecondFactorPending of(HttpSession session, Long userId) {
        if (session == null || userId == null) {
            return null;
        }
        return session.getAttribute(SESSION_ATTRIBUTE) instanceof SecondFactorPending pending
                && userId.equals(pending.userId()) ? pending : null;
    }

    public boolean isExpired(Instant now) {
        return !deadline.isAfter(now);
    }
}
