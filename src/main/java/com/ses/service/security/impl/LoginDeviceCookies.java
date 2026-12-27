package com.ses.service.security.impl;

import com.ses.config.LocalPasswordLoginPolicy;
import com.ses.config.MfaSecurityProperties;
import com.ses.config.OidcSecurityProperties;
import com.ses.entity.SysUser;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserMfaMapper;
import com.ses.service.security.LoginThrottle;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;

/**
 * 両方の要素を済ませた browser の署名 cookie（ENT-AUTH-E2 P1-2）。{@code /login} だけへ送られ、使い道は2つある。
 *
 * <ol>
 *   <li>回数制限の枠: 持っている browser の試行は、送信元（社内の NAT）の合計とは別の枠で数え、他人が起こした停止に巻き込まれない。</li>
 *   <li>確認コードの省略（#1527）: 本人が確認コードの画面で選んだ時だけ、最後に6桁を確かめた日時を入れる。その日時があり、期限の内なら、
 *       次のログインはパスワードだけで済む（誰に・何日許すかは {@code RememberedDevicePolicy}）。日時の無い cookie と、前の形式
 *       （{@code d1}）の cookie は、省略には使わない。パスワードの代わりには、どの cookie もならない。</li>
 * </ol>
 *
 * <ul>
 *   <li>利用者・版（{@code t_user_mfa.device_generation}）・発行日時・6桁を確かめた日時・乱数に、MFA の鍵から導出した鍵の HMAC を付ける。
 *       形式の版も HMAC に入れる。DB には置かない（端末ごとの一覧と解除は無い。取り消しは全ての端末をまとめて行う）。</li>
 *   <li>90日で切れる（省略の期限は別で、もっと短い）。パスワードとロールの変更・認証アプリの登録し直しと解除・停止・他の端末のログアウトで版が進み、それまでの cookie は全て
 *       効かなくなる。鍵の版を外しても効かなくなる。</li>
 *   <li>緊急の口座と初期管理者には出さず、以前に出した cookie も認めない（送信元の合計を見ないため要らない）。</li>
 *   <li>同じ名前の cookie が複数あれば順に確かめる（兄弟の subdomain が同じ名前の cookie を置いて、本人の枠を失わせられないように）。</li>
 * </ul>
 */
@Component
public class LoginDeviceCookies {

    public static final String COOKIE = "SES_DEVICE";
    public static final Duration LIFETIME = Duration.ofDays(90);
    /** 確かめる cookie の数の上限（1つの要求で計算させる量を限る）。 */
    private static final int MAX_COOKIES = 10;
    /** 前の形式。回数制限の枠にだけ使う（同意も、6桁を確かめた日時も持たない）。 */
    private static final String FORMAT_1 = "d1";
    private static final String FORMAT = "d2";
    private static final int RANDOM_BYTES = 16;
    private static final int PAYLOAD_1_BYTES = Long.BYTES + Integer.BYTES + Long.BYTES + RANDOM_BYTES;
    private static final int PAYLOAD_BYTES = PAYLOAD_1_BYTES + Long.BYTES;
    /** 省略を選んでいない cookie の「6桁を確かめた日時」。 */
    private static final long NOT_REMEMBERED = 0;
    private static final String REQUEST_ATTRIBUTE = LoginDeviceCookies.class.getName() + ".TRUSTED";

    /**
     * 確かめた端末（この利用者の cookie を持つ browser）。
     *
     * @param generation   cookie に入っている版（確かめた時点で今の版と同じ）
     * @param rememberedAt 本人が省略を選んで、最後に6桁を確かめた日時（選んでいない・前の形式なら null）
     */
    public record Device(Long userId, String id, int generation, Instant rememberedAt) {
    }

    private final UserMfaMapper userMfaMapper;
    private final SysUserMapper sysUserMapper;
    private final OidcSecurityProperties oidcProperties;
    private final Clock clock;
    private final MfaKeyMaterial keyMaterial;
    private final SecureRandom secureRandom = new SecureRandom();

    public LoginDeviceCookies(UserMfaMapper userMfaMapper, SysUserMapper sysUserMapper, MfaSecurityProperties mfaProperties,
                              OidcSecurityProperties oidcProperties, Clock clock) {
        this.userMfaMapper = userMfaMapper;
        this.sysUserMapper = sysUserMapper;
        this.oidcProperties = oidcProperties;
        this.clock = clock;
        this.keyMaterial = new MfaKeyMaterial(mfaProperties);
    }

    /** この browser が、入力された名前の利用者として両方の要素を済ませているか（そうでなければ null）。結果は要求の間だけ覚える。 */
    public Device trusted(String username, HttpServletRequest request) {
        Object known = request.getAttribute(REQUEST_ATTRIBUTE);
        if (known != null) {
            return known instanceof Device device ? device : null;
        }
        Device device = verify(username, request);
        request.setAttribute(REQUEST_ATTRIBUTE, device == null ? Boolean.FALSE : device);
        return device;
    }

    /** この要求で確かめた端末が、この利用者のものか（{@link #trusted} の後だけ）。 */
    public static boolean isTrusted(Long userId, HttpServletRequest request) {
        return trustedDevice(userId, request) != null;
    }

    /** この要求で確かめた、この利用者の端末（{@link #trusted} の後だけ。無ければ null）。 */
    public static Device trustedDevice(Long userId, HttpServletRequest request) {
        return userId != null && request != null && request.getAttribute(REQUEST_ATTRIBUTE) instanceof Device device
                && userId.equals(device.userId()) ? device : null;
    }

    /** 今の版（登録済みでなければ null）。 */
    public Integer currentGeneration(Long userId) {
        return userId == null ? null : userMfaMapper.selectDeviceGeneration(tenantId(), userId);
    }

    /** 両方の要素を済ませた browser へ出す（確認コードの省略は選んでいない。前に選んでいても、この cookie に替わって終わる）。 */
    public void issue(Long userId, HttpServletRequest request, HttpServletResponse response) {
        Integer generation = currentGeneration(userId);
        if (generation != null && response != null) {
            issue(userId, generation, NOT_REMEMBERED, request, response);
        }
    }

    /**
     * 本人が確認コードの省略を選んだ browser へ出す。
     *
     * @param generation 第二要素の完了の<b>前</b>に読んだ版。完了の後に取り消し（版を進める）が終わっていれば、この cookie は初めから効かない
     * @param provedAt   6桁を確かめた日時
     */
    public void issueRemembered(Long userId, int generation, Instant provedAt, HttpServletRequest request,
                                HttpServletResponse response) {
        issue(userId, generation, provedAt.getEpochSecond(), request, response);
    }

    private void issue(Long userId, int generation, long rememberedAt, HttpServletRequest request, HttpServletResponse response) {
        byte[] random = new byte[RANDOM_BYTES];
        secureRandom.nextBytes(random);
        byte[] payload = ByteBuffer.allocate(PAYLOAD_BYTES).putLong(userId).putInt(generation)
                .putLong(Instant.now(clock).getEpochSecond()).putLong(rememberedAt).put(random).array();
        String keyVersion = keyMaterial.currentKeyVersion();
        Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
        Cookie cookie = new Cookie(COOKIE, FORMAT + "." + keyVersion + "." + encoder.encodeToString(payload) + "."
                + encoder.encodeToString(keyMaterial.deviceCookieMac(FORMAT, keyVersion, tenantId(), payload)));
        cookie.setHttpOnly(true);
        cookie.setSecure(true);
        cookie.setPath(request.getContextPath() + "/login");
        cookie.setMaxAge((int) LIFETIME.toSeconds());
        cookie.setAttribute("SameSite", "Lax");
        response.addCookie(cookie);
    }

    /** それまでに出した cookie を全て効かなくする。 */
    public void revokeAll(Long userId) {
        userMfaMapper.advanceDeviceGeneration(tenantId(), userId);
    }

    private Device verify(String username, HttpServletRequest request) {
        if (!StringUtils.hasText(username) || request.getCookies() == null) {
            return null;
        }
        return java.util.Arrays.stream(request.getCookies())
                .filter(cookie -> COOKIE.equals(cookie.getName()) && cookie.getValue() != null && cookie.getValue().length() <= 512)
                .limit(MAX_COOKIES).map(cookie -> verify(username, cookie.getValue())).filter(java.util.Objects::nonNull)
                .findFirst().orElse(null);
    }

    private Device verify(String username, String value) {
        byte[] payload = signedPayload(value);
        if (payload == null) {
            return null;
        }
        ByteBuffer buffer = ByteBuffer.wrap(payload);
        long userId = buffer.getLong();
        int generation = buffer.getInt();
        Instant issuedAt = Instant.ofEpochSecond(buffer.getLong());
        long rememberedAt = payload.length == PAYLOAD_BYTES ? buffer.getLong() : NOT_REMEMBERED;
        Instant now = Instant.now(clock);
        if (issuedAt.isAfter(now.plusSeconds(60)) || !issuedAt.plus(LIFETIME).isAfter(now)) {
            return null;
        }
        // 署名が正しい cookie の時だけ DB を見る（cookie の無い要求・偽の cookie では、口座の有無に依らず同じ処理になる）
        SysUser user = sysUserMapper.selectByUsername(username.trim());
        if (user == null || user.getId() == null || user.getId() != userId
                || !LoginThrottle.sameAccountName(username, user.getUsername())
                || LocalPasswordLoginPolicy.isReservedAccount(oidcProperties, user.getUsername())) {
            return null;
        }
        Integer current = userMfaMapper.selectDeviceGeneration(tenantId(), userId);
        if (current == null || current != generation) {
            return null;
        }
        byte[] random = new byte[RANDOM_BYTES];
        buffer.get(random);
        return new Device(userId, Base64.getUrlEncoder().withoutPadding().encodeToString(random), generation,
                rememberedAt == NOT_REMEMBERED ? null : Instant.ofEpochSecond(rememberedAt));
    }

    /** 署名を確かめた payload（形・鍵の版・署名のどれかが合わなければ null）。長さは形式ごとに決まる。 */
    private byte[] signedPayload(String value) {
        String[] parts = value.split("\\.", -1);
        boolean previous = FORMAT_1.equals(parts[0]);
        if (parts.length != 4 || !previous && !FORMAT.equals(parts[0]) || !keyMaterial.hasKey(parts[1])) {
            return null;
        }
        try {
            byte[] payload = Base64.getUrlDecoder().decode(parts[2]);
            byte[] mac = Base64.getUrlDecoder().decode(parts[3]);
            byte[] expected = previous ? keyMaterial.deviceCookieMac(parts[1], tenantId(), payload)
                    : keyMaterial.deviceCookieMac(FORMAT, parts[1], tenantId(), payload);
            return payload.length == (previous ? PAYLOAD_1_BYTES : PAYLOAD_BYTES) && MessageDigest.isEqual(mac, expected)
                    ? payload : null;
        } catch (IllegalArgumentException malformed) {
            return null;
        }
    }

    private String tenantId() {
        return StringUtils.hasText(oidcProperties.getTenantId()) ? oidcProperties.getTenantId() : "default";
    }
}
