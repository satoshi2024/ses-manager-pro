package com.ses.controller.api;

import com.ses.service.security.ActionPermissionResolver;
import com.ses.test.TenantTestSecurity;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ENT-UI-A 2: 休日の設定の権限。参照は管理者と HR、登録・変更は管理者だけ（静的制限・action・menu の3層）。CSRF の無い要求を拒む。
 * 画面は HR に操作を出さず、文言を key のまま出さない。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class WorkCalendarApiSecurityTest {

    private static final String CREATE = "{\"scopeType\":\"COMPANY\",\"name\":\"API\",\"validFrom\":\"2031-04-01\","
            + "\"validTo\":\"2031-04-30\",\"weekRules\":["
            + "{\"dayOfWeek\":1,\"dayType\":\"通常\",\"scheduledMinutes\":480},"
            + "{\"dayOfWeek\":2,\"dayType\":\"通常\",\"scheduledMinutes\":480},"
            + "{\"dayOfWeek\":3,\"dayType\":\"通常\",\"scheduledMinutes\":480},"
            + "{\"dayOfWeek\":4,\"dayType\":\"通常\",\"scheduledMinutes\":480},"
            + "{\"dayOfWeek\":5,\"dayType\":\"通常\",\"scheduledMinutes\":480},"
            + "{\"dayOfWeek\":6,\"dayType\":\"所定休日\"},{\"dayOfWeek\":7,\"dayType\":\"法定休日\"}]}";

    private static final Map<String, HttpMethod> WRITES = Map.of(
            "/api/work-calendars", HttpMethod.POST,
            "/api/work-calendars/1", HttpMethod.PUT,
            "/api/work-calendars/1/status", HttpMethod.PUT,
            "/api/work-calendars/1/days", HttpMethod.PUT,
            "/api/work-calendars/1/days/generate", HttpMethod.POST,
            "/api/work-calendars/1/holidays", HttpMethod.POST);

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void 参照は管理者とHRだけができる() throws Exception {
        for (String role : List.of("管理者", "HR")) {
            mockMvc.perform(get("/api/work-calendars").with(as(role)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200));
        }
        for (String role : List.of("営業", "マネージャー", "要員")) {
            mockMvc.perform(get("/api/work-calendars").with(as(role))).andExpect(status().isForbidden());
            mockMvc.perform(get("/work-calendar").with(as(role))).andExpect(status().isForbidden());
        }
        mockMvc.perform(get("/api/work-calendars")).andExpect(status().isUnauthorized());
    }

    @Test
    void 登録と変更は管理者以外を全て拒む() throws Exception {
        for (Map.Entry<String, HttpMethod> write : WRITES.entrySet()) {
            for (String role : List.of("HR", "営業", "マネージャー", "要員")) {
                mockMvc.perform(request(write.getValue(), write.getKey()).with(as(role)).with(csrf())
                                .contentType(MediaType.APPLICATION_JSON).content(CREATE))
                        .andExpect(status().isForbidden());
            }
            mockMvc.perform(request(write.getValue(), write.getKey()).with(as("管理者"))
                            .contentType(MediaType.APPLICATION_JSON).content(CREATE))
                    .andExpect(status().isForbidden());
            assertThat(ActionPermissionResolver.resolve(write.getValue().name(), write.getKey()))
                    .startsWith("work-calendar.").isNotEqualTo("work-calendar.view");
        }
        assertThat(ActionPermissionResolver.resolve("GET", "/api/work-calendars/1")).isEqualTo("work-calendar.view");
        assertThat(ActionPermissionResolver.resolve("GET", "/work-calendar")).isEqualTo("work-calendar.view");
    }

    @Test
    void 管理者は登録でき入力の誤りは業務の文で返る() throws Exception {
        mockMvc.perform(request(HttpMethod.POST, "/api/work-calendars").with(as("管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(CREATE))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.saved").value(true))
                .andExpect(jsonPath("$.data.changedDays").value(30));
        mockMvc.perform(request(HttpMethod.POST, "/api/work-calendars").with(as("管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(CREATE))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(
                        "同じ範囲で、期間の重なる有効な表があります。一覧で確かめ、期間を変えるか、先にその表を無効にしてください"));
    }

    @Test
    void menuは管理者とHRだけに付きHRのgroupは参照のactionを持つ() {
        assertThat(jdbc.queryForList("SELECT r.role FROM t_role_menu r JOIN m_menu m ON m.id = r.menu_id "
                + "WHERE m.menu_key = 'work-calendar' ORDER BY r.role", String.class)).containsExactlyInAnyOrder("HR", "管理者");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM m_menu WHERE sort_order = 264 AND menu_key <> 'work-calendar'",
                Integer.class)).as("sort_order は未使用の値").isZero();
        assertThat(ActionPermissionResolver.resolve("GET", jdbc.queryForObject(
                "SELECT api_prefix FROM m_menu WHERE menu_key = 'work-calendar'", String.class)))
                .as("menu の api_prefix が action に解決できる").isEqualTo("work-calendar.view");
    }

    @Test
    void 画面は管理者に操作を出しHRには出さず文言をkeyのまま出さない() throws Exception {
        String admin = page("管理者");
        assertThat(admin).contains("id=\"newWorkCalendarButton\"", "data-editable=\"true\"", "href=\"/work-calendar\"",
                "休日の設定", "/js/modules/work-calendar.js", "id=\"workCalendarDaysModal\"");
        assertThat(admin).containsPattern(
                "(?s)<div class=\"card bg-card border-dark shadow-sm mb-3\">\\s*<div class=\"card-body\">\\s*<form id=\"searchForm\"");
        assertThat(admin).doesNotContain("<datalist");
        String hr = page("HR");
        assertThat(hr).contains("data-editable=\"false\"").doesNotContain("id=\"newWorkCalendarButton\"");
        for (String html : List.of(admin, hr)) {
            Matcher raw = Pattern.compile("workCalendar\\.[A-Za-z0-9_.]+").matcher(
                    html.replace("/js/modules/work-calendar.js", ""));
            assertThat(raw.find() ? raw.group() : null).as("message key がそのまま出ている").isNull();
        }
    }

    private String page(String role) throws Exception {
        return mockMvc.perform(get("/work-calendar").with(as(role)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private static RequestPostProcessor as(String role) {
        return SecurityMockMvcRequestPostProcessors.authentication(
                TenantTestSecurity.authentication(1L, "entui-" + role, "default", role));
    }
}
