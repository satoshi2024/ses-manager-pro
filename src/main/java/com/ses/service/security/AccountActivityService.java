package com.ses.service.security;

import com.ses.config.OidcSecurityProperties;
import com.ses.dto.security.AccountActivityResponse;
import com.ses.dto.security.AccountActivityResponse.Event;
import com.ses.dto.security.AccountActivityResponse.Kind;
import com.ses.entity.SysUser;
import com.ses.mapper.AccountSecurityEventMapper;
import com.ses.mapper.AuditLogMapper;
import com.ses.mapper.SysUserMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * 本人の最近のログイン・失敗・停止と、管理者が本人の口座を変えた出来事（ENT-AUTH-E E3）。監査から、本人の口座の安全に関わる種類だけを読み、
 * code・URI・送信元は返さない。確認コード・回復コードの誤りも監査（{@code MFA_CONFIRMATION_CODE_FAILED} 等）から専用の行として出す（#888）。
 */
@Service
@RequiredArgsConstructor
public class AccountActivityService {

    /** 監査の code → 画面の種類。緊急の口座と bootstrap の login は、第二要素の検証の監査を「ログイン」とする。 */
    static final Map<String, Kind> KINDS = Map.ofEntries(
            Map.entry("LOGIN_SUCCESS", Kind.SIGNED_IN),
            Map.entry("LOGIN_SUCCESS_REMEMBERED_DEVICE", Kind.SIGNED_IN_REMEMBERED_DEVICE),
            Map.entry("MFA_DEVICE_REMEMBERED", Kind.DEVICE_REMEMBERED),
            Map.entry("BREAK_GLASS_MFA_VERIFIED", Kind.SIGNED_IN),
            Map.entry("BOOTSTRAP_MFA_VERIFIED", Kind.SIGNED_IN),
            Map.entry("LOGIN_FIRST_FACTOR", Kind.PASSWORD_CONFIRMED),
            Map.entry("BREAK_GLASS_LOGIN_SUCCESS", Kind.PASSWORD_CONFIRMED),
            Map.entry("BOOTSTRAP_LOGIN_SUCCESS", Kind.PASSWORD_CONFIRMED),
            Map.entry("LOGIN_FAILURE", Kind.FAILED),
            Map.entry("BOOTSTRAP_LOGIN_FAILURE", Kind.FAILED),
            Map.entry("LOGIN_LOCKED", Kind.STOPPED),
            Map.entry("BOOTSTRAP_LOGIN_LOCKED", Kind.STOPPED),
            Map.entry("MFA_CONFIRMATION_CODE_FAILED", Kind.CONFIRMATION_CODE_FAILED),
            Map.entry("BREAK_GLASS_MFA_CONFIRMATION_CODE_FAILED", Kind.CONFIRMATION_CODE_FAILED),
            Map.entry("BOOTSTRAP_MFA_CONFIRMATION_CODE_FAILED", Kind.CONFIRMATION_CODE_FAILED),
            Map.entry("MFA_RECOVERY_CODE_FAILED", Kind.RECOVERY_CODE_FAILED),
            Map.entry("BREAK_GLASS_MFA_RECOVERY_CODE_FAILED", Kind.RECOVERY_CODE_FAILED),
            Map.entry("BOOTSTRAP_MFA_RECOVERY_CODE_FAILED", Kind.RECOVERY_CODE_FAILED),
            Map.entry("MFA_RECOVERY_CODE_USED", Kind.RECOVERY_CODE_USED),
            Map.entry("MFA_RECOVERY_CODES_REISSUED", Kind.RECOVERY_CODES_REISSUED),
            Map.entry("MFA_ENABLED", Kind.AUTHENTICATOR_REGISTERED),
            Map.entry("BREAK_GLASS_MFA_ENABLED", Kind.AUTHENTICATOR_REGISTERED),
            Map.entry("BOOTSTRAP_MFA_ENABLED", Kind.AUTHENTICATOR_REGISTERED),
            Map.entry("MFA_REENROLLED", Kind.AUTHENTICATOR_REGISTERED),
            Map.entry("ACCOUNT_ACTIVATION_USED", Kind.ACTIVATED));
    private static final int LIMIT = 20;
    private static final int DAYS = 90;

    private final AuditLogMapper auditLogMapper;
    private final AccountSecurityEventMapper eventMapper;
    private final SysUserMapper sysUserMapper;
    private final PersistentSessionService persistentSessionService;
    private final OidcSecurityProperties oidcProperties;
    private final Clock clock;

    public AccountActivityResponse activity(Long userId) {
        String tenantId = StringUtils.hasText(oidcProperties.getTenantId()) ? oidcProperties.getTenantId() : "default";
        SysUser user = sysUserMapper.selectByIdAndTenant(userId, tenantId);
        if (user == null) {
            return new AccountActivityResponse(0, List.of());
        }
        LocalDateTime since = LocalDateTime.now(clock).minusDays(DAYS);
        // 監査は名前で引くため、この人がこの名前になる前（作成・名前の変更の前）の記録は、前にその名前だった人のもの
        LocalDateTime named = later(user.getCreatedAt(), eventMapper.selectLatestAt(tenantId, userId,
                AccountSecurityEventType.USERNAME_CHANGED.name()));
        Stream<Event> own = auditLogMapper.selectAccountActivity(user.getUsername(), later(since, named), KINDS.keySet(), LIMIT).stream()
                .map(row -> new Event(KINDS.get(row.code()), row.occurredAt()));
        Stream<Event> byAdministrators = eventMapper.selectRecent(tenantId, userId, since, LIMIT).stream()
                // 設定コードの使用は、本人の監査（ACTIVATED）で出す
                .filter(row -> !AccountSecurityEventType.ACTIVATION_COMPLETED.name().equals(row.code()))
                .map(row -> new Event(AccountSecurityEventType.LOGIN_STOP_RELEASED.name().equals(row.code())
                        ? Kind.RELEASED_BY_ADMINISTRATOR : Kind.CHANGED_BY_ADMINISTRATOR, row.occurredAt()));
        List<Event> events = Stream.concat(own, byAdministrators).filter(event -> event.kind() != null && event.at() != null)
                .sorted(Comparator.comparing(Event::at).reversed()).limit(LIMIT).toList();
        return new AccountActivityResponse(persistentSessionService.countPendingLogins(userId), events);
    }

    private static LocalDateTime later(LocalDateTime left, LocalDateTime right) {
        return left == null || right != null && right.isAfter(left) ? right : left;
    }
}
