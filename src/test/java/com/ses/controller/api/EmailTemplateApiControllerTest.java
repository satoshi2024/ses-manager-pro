package com.ses.controller.api;

import com.ses.config.LoginUser;
import com.ses.entity.SysUser;
import com.ses.service.EmailTemplateService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Transactional;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** #323: テンプレート名・件名の長さ超過と空白のみは500でなく項目別の400になる。 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class EmailTemplateApiControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private EmailTemplateService emailTemplateService;

    private RequestPostProcessor admin() {
        SysUser user = SysUser.builder().username("email-template-admin").role("管理者")
                .status(1).tenantId("default").build();
        user.setId(1L);
        LoginUser principal = new LoginUser(user,
                java.util.List.of(new SimpleGrantedAuthority("ROLE_管理者")));
        return SecurityMockMvcRequestPostProcessors.authentication(
                new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
    }

    private String body(String name, String subject, String body, String type) {
        return "{\"templateName\":\"" + name + "\",\"subjectTemplate\":\"" + subject
                + "\",\"bodyTemplate\":\"" + body + "\",\"templateType\":\"" + type + "\"}";
    }

    @Test
    void テンプレート名101文字は400で保存されない() throws Exception {
        long before = emailTemplateService.count();
        mockMvc.perform(post("/api/email-templates").with(admin()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("あ".repeat(101), "件名", "本文", "提案")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message", containsString("テンプレート名は100文字以内")));
        assertEquals(before, emailTemplateService.count());
    }

    @Test
    void テンプレート名が空白のみは400で保存されない() throws Exception {
        long before = emailTemplateService.count();
        mockMvc.perform(post("/api/email-templates").with(admin()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("   ", "件名", "本文", "提案")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("テンプレート名は必須")));
        assertEquals(before, emailTemplateService.count());
    }

    @Test
    void 件名501文字と空白のみの本文と不正な種別は400になる() throws Exception {
        mockMvc.perform(post("/api/email-templates").with(admin()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("名前", "あ".repeat(501), "本文", "提案")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("件名は500文字以内")));
        mockMvc.perform(post("/api/email-templates").with(admin()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("名前", "件名", "  ", "提案")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("本文は必須")));
        mockMvc.perform(post("/api/email-templates").with(admin()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("名前", "件名", "本文", "存在しない種別")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("テンプレート種別が不正")));
    }

    @Test
    void 本文21846文字は400で上限ちょうどは登録できる() throws Exception {
        long before = emailTemplateService.count();
        mockMvc.perform(post("/api/email-templates").with(admin()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("名前", "件名", "あ".repeat(21846), "提案")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message", containsString("本文は21845文字以内")));
        assertEquals(before, emailTemplateService.count());

        mockMvc.perform(post("/api/email-templates").with(admin()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("名前", "件名", "あ".repeat(21845), "提案")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    @Test
    void 上限ちょうどの登録と更新は成功し更新時の空白名は400になる() throws Exception {
        mockMvc.perform(post("/api/email-templates").with(admin()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("あ".repeat(100), "い".repeat(500), "本文", "その他")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
        Long id = emailTemplateService.list().stream()
                .filter(t -> "あ".repeat(100).equals(t.getTemplateName()))
                .findFirst().orElseThrow().getId();

        mockMvc.perform(put("/api/email-templates/" + id).with(admin()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("   ", "件名", "本文", "提案")))
                .andExpect(status().isBadRequest());
        assertEquals("あ".repeat(100), emailTemplateService.getById(id).getTemplateName());

        mockMvc.perform(put("/api/email-templates/" + id).with(admin()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("更新後", "件名2", "本文2", "お礼").replace("}", ",\"version\":0}")))
                .andExpect(status().isOk());
        assertEquals("更新後", emailTemplateService.getById(id).getTemplateName());
    }

    @Test
    void 未知変数と閉じていない波括弧は400で保存されない_1172() throws Exception {
        mockMvc.perform(post("/api/email-templates").with(admin()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("未知変数", "件名", "{foo_bar}様", "提案")))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/email-templates").with(admin()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("未閉鎖", "件名", "{sender_name", "提案")))
                .andExpect(status().isBadRequest());
        // 既知変数は保存できる
        mockMvc.perform(post("/api/email-templates").with(admin()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("既知変数", "{engineer_initial}様", "{sender_name} / {interview_date_1}", "提案")))
                .andExpect(status().isOk());
    }
}
