package com.ses.service.security;

import com.ses.common.exception.BusinessException;
import com.ses.test.TenantTestSecurity;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * ENT-UI-B P2-8・P3-13: 管理者専用の権限の行（許可の {@code '*'}、{@code user.*} など）を持つ group を、role が管理者でない利用者へ新しく
 * 割り当てない。group の key ではなく行の action で判定する（自分で作った group も対象）。既に割り当てられている行を外す・そのまま残す
 * 変更は拒まない。監査には変更の前後の group を残す。
 */
@SpringBootTest
@ActiveProfiles("test")
@Sql(scripts = "/sql/permission-group-seed-h2.sql")
@Transactional
class PermissionGroupRoleBoundaryH2Test {

    @Autowired
    private PermissionGroupManagementService service;
    @Autowired
    private JdbcTemplate jdbc;

    private Authentication authentication;
    private long custom;

    @BeforeEach
    void setUp() {
        long admin = user("管理者");
        TenantTestSecurity.bindAs(admin, "entuib-admin", "default", "管理者");
        authentication = TenantTestSecurity.authentication(admin, "entuib-admin", "default", "管理者");
        jdbc.update("INSERT INTO m_permission_group (tenant_id, group_key, group_name, enabled, deleted_flag) "
                + "VALUES ('default', 'entuib-custom', '独自の group', 1, 0)");
        custom = jdbc.queryForObject("SELECT id FROM m_permission_group WHERE group_key = 'entuib-custom'", Long.class);
    }

    @AfterEach
    void tearDown() {
        TenantTestSecurity.clear();
    }

    @Test
    void 管理者の標準のgroupは管理者以外の全ての役割へ割り当てられない() {
        for (String role : List.of("営業", "HR", "マネージャー", "要員")) {
            long target = user(role);
            assign(target, defaultGroup(role));
            refused(() -> service.replaceAssignments(target, Set.of(1L), authentication));
            refused(() -> service.replaceAssignments(target, Set.of(1L, defaultGroup(role)), Set.of(defaultGroup(role)),
                    authentication));
            assertThat(service.assignedGroupIds(target)).as(role).containsExactly(defaultGroup(role));
        }
        long administrator = user("管理者");
        service.replaceAssignments(administrator, Set.of(1L), authentication);
        assertThat(service.assignedGroupIds(administrator)).containsExactly(1L);
    }

    @Test
    void 管理者専用の許可の行を1つでも持つ独自のgroupは管理者以外へ割り当てられない() {
        long target = user("HR");
        assign(target, 3L);
        for (String action : List.of("*", "user.*", "user.view", "user.update", "permission.manage", "permission.*",
                "identity-provider.*", "identity-provider.view", "system-config.*", "system-config.update",
                "file-quarantine.*", "file-quarantine.view", "organization.legal-entity.*",
                "organization.legal-entity.assign", "import.metadata.manage", "import.*", "privacy.*", "privacy.dsar.view",
                "USER.*", "feature-enablement.*", "work-calendar.create", "audit.security.view", "file.scan.retry", "mfa.reset")) {
            action(custom, action, 0);
            refused(() -> service.replaceAssignments(target, Set.of(3L, custom), authentication));
            refused(() -> service.replaceAssignments(target, Set.of(3L, custom), Set.of(3L), authentication));
            jdbc.update("DELETE FROM t_permission_group_action WHERE group_id = ?", custom);
        }
        assertThat(service.assignedGroupIds(target)).containsExactly(3L);
    }

    @Test
    void 業務の許可と拒否の行だけの独自のgroupは割り当てられる() {
        long target = user("HR");
        assign(target, 3L);
        // work-calendar.* は HR の参照のための resource の行（V210）。登録・変更は action の側で管理者以外を拒む
        for (String action : List.of("engineer.*", "work-calendar.*", "work-calendar.view", "organization.*", "file.*",
                "import.view", "userx.view")) {
            action(custom, action, 0);
        }
        action(custom, "*", 1);
        action(custom, "user.*", 1);
        jdbc.update("UPDATE t_permission_group_action SET deleted_flag = 1 WHERE group_id = ? AND action_key = '*'", custom);
        action(custom, "system-config.*", 0);
        jdbc.update("UPDATE t_permission_group_action SET deleted_flag = 1 WHERE group_id = ? AND action_key = 'system-config.*'",
                custom);

        service.replaceAssignments(target, Set.of(3L, custom), authentication);

        assertThat(service.assignedGroupIds(target)).containsExactlyInAnyOrder(3L, custom);
    }

    @Test
    void 既定のgroupはどの役割でも割り当てられる() {
        for (String role : List.of("管理者", "営業", "HR", "マネージャー", "要員")) {
            long target = user(role);
            service.replaceAssignments(target, Set.of(), authentication);
            assertThat(service.assignedGroupIds(target)).as(role).containsExactly(defaultGroup(role));
        }
    }

    @Test
    void 既に誤って割り当てられたgroupを外す変更とそのまま残す変更は拒まない() {
        long target = user("営業");
        assign(target, 1L);
        assign(target, 2L);
        action(custom, "*", 0);
        assign(target, custom);

        service.replaceAssignments(target, Set.of(1L, 2L), authentication);
        assertThat(service.assignedGroupIds(target)).as("2つの誤りの片方を外す").containsExactlyInAnyOrder(1L, 2L);
        refused(() -> service.replaceAssignments(target, Set.of(1L, 2L, custom), authentication));
        service.replaceAssignments(target, Set.of(2L), Set.of(1L, 2L), authentication);
        assertThat(service.assignedGroupIds(target)).containsExactly(2L);
        refused(() -> service.replaceAssignments(target, Set.of(1L, 2L), Set.of(2L), authentication));
    }

    /** P3-13: 普通の割当ての変更も、監査に前後の group を残す。 */
    @Test
    void 割当ての変更の監査に前後のgroupを残す() {
        long target = user("営業");
        assign(target, 2L);

        service.replaceAssignments(target, Set.of(2L, custom), Set.of(2L), authentication);

        List<Map<String, Object>> rows = jdbc.queryForList("SELECT before_state, after_state, reference_type, reference_id "
                + "FROM t_audit_log WHERE application_code = 'PERMISSION_GROUP_CHANGED' AND uri = ?",
                "/api/permission-groups/users/" + target);
        assertThat(rows).singleElement().satisfies(row -> {
            assertThat(row.get("before_state")).isEqualTo("groups=role-sales");
            assertThat(row.get("after_state")).isEqualTo("groups=entuib-custom,role-sales");
            assertThat(row.get("reference_type")).isEqualTo("SYS_USER");
            assertThat(((Number) row.get("reference_id")).longValue()).isEqualTo(target);
        });
    }

    /** P3-13: 空の要素を含む指定は 500 ではなく入力の誤りとして拒む。 */
    @Test
    void 空の要素を含む指定は入力の誤りとして拒む() {
        long target = user("営業");
        assign(target, 2L);
        Set<Long> withNull = new java.util.HashSet<>(Arrays.asList(2L, null));
        for (ThrowingCallable call : List.<ThrowingCallable>of(
                () -> service.replaceAssignments(target, Set.of(2L), withNull, authentication),
                () -> service.replaceAssignments(target, withNull, Set.of(2L), authentication),
                () -> service.replaceAssignments(target, withNull, authentication))) {
            assertThatThrownBy(call).isInstanceOfSatisfying(BusinessException.class, e -> {
                assertThat(e.getCode()).isEqualTo(400);
                assertThat(e.getMessageKey()).isEqualTo("error.permission.invalidGroup");
            });
        }
        assertThat(service.assignedGroupIds(target)).containsExactly(2L);
    }

    private static void refused(ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo(400));
    }

    private long user(String role) {
        String username = "entuib-" + System.nanoTime();
        jdbc.update("INSERT INTO sys_user (username, password, real_name, role, status, tenant_id, deleted_flag) "
                + "VALUES (?, 'x', ?, ?, 1, 'default', 0)", username, username, role);
        Long id = jdbc.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
        return id == null ? 0L : id;
    }

    private void assign(long userId, long groupId) {
        jdbc.update("INSERT INTO t_user_permission_group (tenant_id, user_id, group_id, assigned_at, deleted_flag) "
                + "VALUES ('default', ?, ?, CURRENT_TIMESTAMP, 0)", userId, groupId);
    }

    private void action(long groupId, String actionKey, int deny) {
        jdbc.update("INSERT INTO t_permission_group_action (tenant_id, group_id, action_key, deny_flag, deleted_flag) "
                + "VALUES ('default', ?, ?, ?, 0)", groupId, actionKey, deny);
    }

    private static long defaultGroup(String role) {
        return switch (role) {
            case "管理者" -> 1L;
            case "営業" -> 2L;
            case "HR" -> 3L;
            case "マネージャー" -> 4L;
            default -> 5L;
        };
    }
}
