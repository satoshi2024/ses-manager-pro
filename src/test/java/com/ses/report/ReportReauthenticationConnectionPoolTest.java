package com.ses.report;

import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.entity.SysUser;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.report.ReportDeliveryService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.transaction.AfterTransaction;
import org.springframework.test.context.transaction.BeforeTransaction;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * ENT-AUTH-A2（review P2-1）: レポート配信の再認証は、パスワードの照合と失敗の計数の間に DB の接続を持ち続けない。持ち続けると、誤りの
 * 記録に2本目の接続が要り、pool の大きさを超える並行の誤りで全ての接続が互いを待って詰まる（その間の失敗は記録されず、lock を避けられる）。
 *
 * <p>接続 pool を 3 にし、{@value #ATTEMPTS} の並行の誤りが照合の所へ同時に居ることを barrier で確かめる（接続を持ったまま照合する
 * 実装では、pool の数しか照合へ進めず barrier が成立しない）。全ての失敗が利用者ごとに数えられることも見る。
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:ent_auth_report_reauth_pool;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE;MODE=MySQL",
        "spring.datasource.hikari.maximum-pool-size=3",
        "spring.datasource.hikari.minimum-idle=1",
        "spring.datasource.hikari.connection-timeout=3000"
})
@ActiveProfiles("test")
@Transactional
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ReportReauthenticationConnectionPoolTest {

    private static final int ATTEMPTS = 24;
    private static final long FIRST_ID = 94_500L;
    private static final String RUN_KEY = "ent-auth-pool";

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ReportDeliveryService deliveryService;
    @MockitoBean
    private PasswordEncoder passwordEncoder;

    private final CyclicBarrier comparing = new CyclicBarrier(ATTEMPTS);

    @BeforeTransaction
    void insertFixture() {
        deleteRows();
        for (int i = 0; i < ATTEMPTS; i++) {
            jdbc.update("INSERT INTO sys_user (id, tenant_id, username, password, real_name, role, status, failed_count, "
                    + "deleted_flag) VALUES (?, 'default', ?, 'encoded', '再認証の並行', '管理者', 1, 0, 0)", FIRST_ID + i,
                    "ent-auth-pool-" + i);
            jdbc.update("""
                    INSERT INTO t_report_run (tenant_id, run_key, template_id, template_version_id, snapshot_version,
                        principal_type, principal_user_id, scope_owner_type, scope_owner_id, organization_scope_json,
                        scope_policy_version, scope_hash, period_from, period_to, cutoff_kind, as_of_at, timezone_id,
                        data_as_of_at, status, snapshot_schema_version, source_policy_hash, generated_at)
                    VALUES ('default', ?, 1, 1, 1, 'USER', ?, 'COMPANY', 1,
                        '{"companyWide":true,"organizationIds":[],"directUserIds":[]}', 'v1', 'run-scope',
                        '2026-08-01', '2026-08-31', '速報', CURRENT_TIMESTAMP, 'Asia/Tokyo', CURRENT_TIMESTAMP,
                        'SUCCEEDED', 'report-1.0', 'policy', CURRENT_TIMESTAMP)
                    """, RUN_KEY + "-" + i, FIRST_ID + i);
            Long runId = jdbc.queryForObject("SELECT id FROM t_report_run WHERE run_key = ?", Long.class, RUN_KEY + "-" + i);
            jdbc.update("""
                    INSERT INTO t_report_delivery (id, tenant_id, run_id, document_id, document_version_no,
                        recipient_user_id, recipient_scope_json, recipient_scope_hash, preview_status, scope_decision,
                        notification_dedupe_key, link_token_hash, link_expires_at, reauth_required)
                    VALUES (?, 'default', ?, 990001, 1, ?, '{"organizationIds":[]}', 'scope-a', 'ALLOWED', 'ALLOW',
                        ?, ?, ?, 1)
                    """, FIRST_ID + i, runId, FIRST_ID + i, RUN_KEY + "-" + i, String.format("%064d", i),
                    LocalDateTime.now().plusDays(1));
        }
    }

    @AfterTransaction
    void deleteFixture() {
        deleteRows();
    }

    @Test
    void 接続poolを超える並行の誤りでも詰まらず全て数える() throws Exception {
        when(passwordEncoder.matches(anyString(), anyString())).thenAnswer(invocation -> {
            // 全ての試行が同時に照合の所に居ることを確かめる（接続を持っていれば pool の数しか来られない）
            comparing.await(30, TimeUnit.SECONDS);
            return false;
        });
        ExecutorService executor = Executors.newFixedThreadPool(ATTEMPTS);
        List<Future<Integer>> attempts = new ArrayList<>();
        try {
            for (int i = 0; i < ATTEMPTS; i++) {
                long id = FIRST_ID + i;
                attempts.add(executor.submit(() -> wrongReauthentication(id)));
            }
            for (Future<Integer> attempt : attempts) {
                assertThat(attempt.get(60, TimeUnit.SECONDS)).as("詰まらずに誤りとして拒否する").isEqualTo(403);
            }
        } finally {
            executor.shutdownNow();
        }

        assertThat(comparing.isBroken()).isFalse();
        Integer counted = jdbc.queryForObject("SELECT COUNT(*) FROM sys_user WHERE id BETWEEN ? AND ? AND failed_count = 1",
                Integer.class, FIRST_ID, FIRST_ID + ATTEMPTS - 1);
        assertThat(counted).as("全ての失敗を数える").isEqualTo(ATTEMPTS);
    }

    private int wrongReauthentication(long id) {
        SysUser user = new SysUser();
        user.setId(id);
        user.setUsername("ent-auth-pool-" + (id - FIRST_ID));
        user.setRole("管理者");
        user.setStatus(1);
        user.setTenantId("default");
        var authorities = List.of(new SimpleGrantedAuthority("ROLE_管理者"));
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                new LoginUser(user, authorities, "default"), null, authorities));
        AccountingTenantContextHolder.setTenantId("default");
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/management-reports/deliveries");
        request.setSession(new MockHttpSession());
        try {
            deliveryService.reauthenticate(id, "wrong-password", request);
            return 200;
        } catch (BusinessException e) {
            return e.getCode();
        } catch (RuntimeException e) {
            return 500;
        } finally {
            SecurityContextHolder.clearContext();
            AccountingTenantContextHolder.clear();
        }
    }

    private void deleteRows() {
        jdbc.update("DELETE FROM t_report_delivery WHERE id BETWEEN ? AND ?", FIRST_ID, FIRST_ID + ATTEMPTS);
        jdbc.update("DELETE FROM t_report_run WHERE run_key LIKE ?", RUN_KEY + "-%");
        jdbc.update("DELETE FROM sys_user WHERE id BETWEEN ? AND ?", FIRST_ID, FIRST_ID + ATTEMPTS);
    }
}
