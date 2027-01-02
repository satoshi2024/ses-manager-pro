package com.ses.web;

import com.ses.dto.notification.NotificationDto;
import com.ses.mapper.NotificationMapper;
import com.ses.test.TenantTestSecurity;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** #1838・#1848: 締めの申請の権限と、通知の並び。データは架空。 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class Issue1826To1852H2Test {

    private static final long USER = 91838L;

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private NotificationMapper notificationMapper;

    /** #1848: 締めの申請は、画面と同じく管理者・マネージャーだけ。 */
    @Test
    void 締めの申請はHRと営業では403になり申請も作られない() throws Exception {
        Integer before = jdbc.queryForObject("SELECT COUNT(*) FROM t_approval_request", Integer.class);
        for (String role : List.of("HR", "営業")) {
            for (String path : List.of("confirm", "reopen")) {
                mockMvc.perform(post("/api/monthly-closing/" + path)
                                .with(SecurityMockMvcRequestPostProcessors.authentication(
                                        TenantTestSecurity.authentication(USER, "closing-" + role, "default", role)))
                                .with(csrf()).contentType(MediaType.APPLICATION_JSON)
                                .content("{\"month\":\"2023-12\",\"reason\":\"架空の理由\"}"))
                        .andExpect(status().isForbidden());
            }
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_approval_request", Integer.class)).isEqualTo(before);
    }

    /** #1838: 同じ時刻の通知が並んでも、2ページ目に1ページ目の行が出ない。 */
    @Test
    void 通知履歴は同じ時刻でもページをまたいで重複しない() {
        jdbc.update("INSERT INTO sys_user (id, username, password, real_name, role, status, tenant_id, deleted_flag) "
                + "VALUES (?, 'issue1838', 'pass', '通知テスト', '管理者', 1, 'default', 0)", USER);
        for (int i = 0; i < 11; i++) {
            jdbc.update("INSERT INTO t_notification (tenant_id, type, title, message, recipient_user_id, dedupe_key, created_at) "
                    + "VALUES ('default', 'SYSTEM', ?, '架空', ?, ?, '2027-01-02 09:00:00')", "通知" + i, USER, "issue1838-" + i);
        }
        List<Long> ids = new ArrayList<>();
        for (int offset : new int[] {0, 10}) {
            notificationMapper.selectPageForUserByTenant("default", USER, "SYSTEM", null, 10, offset)
                    .stream().filter(n -> n.getTitle().startsWith("通知")).map(NotificationDto::getId).forEach(ids::add);
        }
        assertThat(new HashSet<>(ids)).hasSameSizeAs(ids);
        assertThat(ids).isSortedAccordingTo(java.util.Comparator.reverseOrder());
    }
}
