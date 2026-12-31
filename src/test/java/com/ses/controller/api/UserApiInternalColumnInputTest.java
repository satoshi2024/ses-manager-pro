package com.ses.controller.api;

import com.ses.test.TenantTestSecurity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ENT-AUTH-A: 利用者APIの入力は {@code SysUser} をそのまま受けるため、内部の列（失敗回数・lock・初回変更要求・作成/更新日時・
 * 論理削除）を入力から書かせない。受けると、管理者が {@code PUT {"lockedUntil":"2099-…"}} で他の管理者を締め出せる（管理者の継続性
 * guardはlockを見ない）・失敗回数を0に戻してlockを避けられる。入力にあっても拒否はしない（既存UIの互換）。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
@Sql(scripts = "/sql/permission-group-seed-h2.sql")
class UserApiInternalColumnInputTest {

    private static final String INTERNAL_COLUMNS = "\"failedCount\":4,\"lockedUntil\":\"2099-01-01T00:00:00\","
            + "\"passwordChangeRequired\":1,\"deletedFlag\":1,\"createdAt\":\"2001-01-01T00:00:00\","
            + "\"updatedAt\":\"2001-01-01T00:00:00\",\"unknownColumn\":\"ignored\"";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;

    private final String suffix = UUID.randomUUID().toString().substring(0, 8);
    private RequestPostProcessor operator;

    @BeforeEach
    void setUp() {
        Long operatorId = insertAdministrator("incol-op-" + suffix);
        operator = authentication(TenantTestSecurity.authentication(operatorId, "incol-op-" + suffix, "default", "管理者"));
    }

    @Test
    void 更新の入力の内部列は書かれず他の項目だけが更新される() throws Exception {
        String username = "incol-target-" + suffix;
        Long targetId = insertAdministrator(username);
        jdbc.update("UPDATE sys_user SET failed_count = 2, created_at = TIMESTAMP '2026-11-01 09:00:00', "
                + "updated_at = TIMESTAMP '2026-11-01 09:00:00' WHERE id = ?", targetId);

        mockMvc.perform(put("/api/users/{id}", targetId).with(operator).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + username + "\",\"realName\":\"更新後\",\"role\":\"管理者\",\"version\":0,"
                                + INTERNAL_COLUMNS + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        Map<String, Object> row = row(targetId);
        assertThat(row.get("real_name")).as("通常の項目は更新される").isEqualTo("更新後");
        assertThat(((Number) row.get("failed_count")).intValue()).as("失敗回数は入力で動かない").isEqualTo(2);
        assertThat(row.get("locked_until")).as("他の管理者を入力でlockできない").isNull();
        assertThat(((Number) row.get("password_change_required")).intValue()).isZero();
        assertThat(((Number) row.get("deleted_flag")).intValue()).isZero();
        assertThat(row.get("created_at").toString()).startsWith("2026-11-01");
        assertThat(row.get("updated_at").toString()).as("更新日時は入力ではなく自動で入る").doesNotStartWith("2001-");
    }

    @Test
    void lock中の利用者のlockと失敗回数は更新の入力で解除できない() throws Exception {
        String username = "incol-locked-" + suffix;
        Long targetId = insertAdministrator(username);
        jdbc.update("UPDATE sys_user SET failed_count = 3, locked_until = TIMESTAMP '2098-01-01 00:00:00' WHERE id = ?",
                targetId);

        mockMvc.perform(put("/api/users/{id}", targetId).with(operator).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + username + "\",\"version\":0,\"failedCount\":0,"
                                + "\"lockedUntil\":\"2001-01-01T00:00:00\"}"))
                .andExpect(status().isOk());

        Map<String, Object> row = row(targetId);
        assertThat(((Number) row.get("failed_count")).intValue()).isEqualTo(3);
        assertThat(row.get("locked_until").toString()).startsWith("2098-01-01");
    }

    @Test
    void 作成の入力の内部列は書かれず列の既定値になる() throws Exception {
        String username = "incol-new-" + suffix;

        mockMvc.perform(post("/api/users").with(operator).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + username + "\",\"password\":\"Create2026x\",\"realName\":\"新規\","
                                + "\"role\":\"営業\"," + INTERNAL_COLUMNS + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        Long createdId = jdbc.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
        Map<String, Object> row = row(createdId);
        Object failedCount = row.get("failed_count");
        assertThat(failedCount == null ? 0 : ((Number) failedCount).intValue()).isZero();
        assertThat(row.get("locked_until")).isNull();
        assertThat(((Number) row.get("password_change_required")).intValue()).isZero();
        assertThat(((Number) row.get("deleted_flag")).intValue()).isZero();
        assertThat(row.get("created_at").toString()).doesNotStartWith("2001-");
    }

    private Map<String, Object> row(Long id) {
        return jdbc.queryForMap("SELECT real_name, failed_count, locked_until, password_change_required, deleted_flag, "
                + "created_at, updated_at FROM sys_user WHERE id = ?", id);
    }

    private Long insertAdministrator(String username) {
        jdbc.update("INSERT INTO sys_user (tenant_id, username, password, real_name, role, status, failed_count, "
                + "password_change_required, deleted_flag) VALUES ('default', ?, 'Initial2026x', ?, '管理者', 1, 0, 0, 0)",
                username, username);
        return jdbc.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
    }
}
