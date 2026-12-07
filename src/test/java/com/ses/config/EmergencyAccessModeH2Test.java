package com.ses.config;

import com.ses.mapper.BreakGlassIncidentMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserMfaMapper;
import com.ses.service.AuditLogService;
import com.ses.service.security.PersistentSessionService;
import com.ses.service.security.SecurityNotifier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * ENT-AUTH-F1b P2-1: 緊急の入口の ticket の長さと、実際の表（H2。{@code t_break_glass_incident.incident_key} は MySQL と同じ
 * {@code VARCHAR(64)}）。54 文字の ticket は incident を書けて開き、55 文字は DB に届く前に起動を拒む（以前は 64 文字まで受け、DB の
 * 長さの誤りで起動の最後に失敗した）。部品は試験の context の実物（mapper・監査・transaction）で、prod の判定だけを差し替える。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class EmergencyAccessModeH2Test {

    private static final String EMERGENCY = "f1b-h2-emergency";

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ApplicationContext context;

    @Test
    void ticketが54文字なら実際の表にincidentを書けて55文字は起動を拒む() {
        jdbc.update("INSERT INTO sys_user (tenant_id, username, password, real_name, role, status, failed_count, deleted_flag) "
                + "VALUES ('default', ?, 'not-a-hash', '緊急の口座', '管理者', 1, 0, 0)", EMERGENCY);
        Long id = jdbc.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, EMERGENCY);
        jdbc.update("INSERT INTO t_user_mfa (tenant_id, user_id, encrypted_totp_secret, secret_key_version, enabled_at, deleted_flag) "
                + "VALUES ('default', ?, 'v1:f1b-h2', 'v1', ?, 0)", id, LocalDateTime.of(2026, 11, 1, 10, 0));
        String longest = "F1b-" + "9".repeat(EmergencyAccessMode.MAX_TICKET_LENGTH - 4);

        EmergencyAccessMode mode = mode(longest);
        mode.validateAtStartup();
        mode.openWhenReady();

        String key = jdbc.queryForObject("SELECT incident_key FROM t_break_glass_incident WHERE requested_by = ? AND status = 'ACTIVE'",
                String.class, id);
        assertThat(key).isEqualTo(EmergencyAccessMode.INCIDENT_KEY_PREFIX + longest).hasSize(64);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_audit_log WHERE application_code = ? AND uri LIKE ?", Integer.class,
                EmergencyAccessMode.AUDIT_CODE, "%ticket=" + longest + "%")).isEqualTo(1);

        assertThatThrownBy(() -> mode(longest + "9").validateAtStartup()).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("3〜54");
    }

    private EmergencyAccessMode mode(String ticket) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("prod");
        Clock clock = Clock.system(ZoneId.of("Asia/Tokyo"));
        environment.setProperty(EmergencyAccessMode.TICKET_PROPERTY, ticket);
        environment.setProperty(EmergencyAccessMode.EXPIRES_AT_PROPERTY, OffsetDateTime.now(clock).withOffsetSameInstant(ZoneOffset.ofHours(9))
                .plus(Duration.ofHours(2)).withNano(0).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
        OidcSecurityProperties oidc = new OidcSecurityProperties();
        oidc.setTenantId("default");
        oidc.setBreakGlassUsernames(Set.of(EMERGENCY));
        return new EmergencyAccessMode(environment, clock, fixed(oidc), context.getBeanProvider(SysUserMapper.class),
                context.getBeanProvider(BreakGlassIncidentMapper.class), context.getBeanProvider(AuditLogService.class),
                fixed((SecurityNotifier) null), context.getBeanProvider(PlatformTransactionManager.class), fixed((ProductionBootstrapMode) null),
                context.getBeanProvider(UserMfaMapper.class), context.getBeanProvider(PersistentSessionService.class));
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> fixed(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        when(provider.getObject()).thenReturn(value);
        return provider;
    }
}
