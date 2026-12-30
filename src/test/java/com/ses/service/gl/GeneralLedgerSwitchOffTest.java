package com.ses.service.gl;

import com.ses.config.LoginUser;
import com.ses.entity.SysUser;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 機能スイッチ OFF のとき、会計帳簿の全入口が 404 になることを検証する。 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "app.general-ledger.enabled=false")
@org.springframework.transaction.annotation.Transactional
class GeneralLedgerSwitchOffTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private com.ses.service.gl.eltax.GlEltaxAssetNotificationService notificationService;

    @Autowired
    private com.ses.scheduler.gl.GlEltaxAssetNotificationScheduler notificationScheduler;

    @Test
    void スイッチOFFでは画面もAPIも404になる() throws Exception {
        SysUser admin = new SysUser();
        admin.setId(1L);
        admin.setUsername("admin");
        admin.setPassword("dummy");
        admin.setRole("管理者");
        admin.setStatus(1);
        LoginUser principal = new LoginUser(admin,
                java.util.List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_管理者")),
                "default");

        mockMvc.perform(get("/general-ledger/entries")
                        .with(SecurityMockMvcRequestPostProcessors.user(principal)))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/general-ledger/fixed-assets")
                        .with(SecurityMockMvcRequestPostProcessors.user(principal)))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/general-ledger/year-end")
                        .with(SecurityMockMvcRequestPostProcessors.user(principal)))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/general-ledger/legal-entities")
                        .with(SecurityMockMvcRequestPostProcessors.user(principal)))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/general-ledger/fixed-assets")
                        .with(SecurityMockMvcRequestPostProcessors.user(principal)))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/general-ledger/year-end/checklist?legalEntityId=1&periodId=1")
                        .with(SecurityMockMvcRequestPostProcessors.user(principal)))
                .andExpect(status().isNotFound());
        // 段7（#1580）の全入口: 画面（12月通知の遷移先を含む）・一覧・CSV・
        // 台帳拡張の更新・入力用一覧とそのPDF
        mockMvc.perform(get("/general-ledger/eltax")
                        .with(SecurityMockMvcRequestPostProcessors.user(principal)))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/general-ledger/eltax/local-tax?legalEntityId=1&periodId=1")
                        .with(SecurityMockMvcRequestPostProcessors.user(principal)))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/general-ledger/eltax/local-tax/pdf?legalEntityId=1&periodId=1")
                        .with(SecurityMockMvcRequestPostProcessors.user(principal)))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/general-ledger/etax/assets?legalEntityId=1&year=2027")
                        .with(SecurityMockMvcRequestPostProcessors.user(principal)))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/general-ledger/etax/assets/export")
                        .with(SecurityMockMvcRequestPostProcessors.user(principal))
                        .with(SecurityMockMvcRequestPostProcessors.csrf())
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"legalEntityId\":1,\"year\":2027,\"groupCode\":\"12345\",\"officeCode\":\"678\"}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(put("/api/general-ledger/etax/mapping/1")
                        .with(SecurityMockMvcRequestPostProcessors.user(principal))
                        .with(SecurityMockMvcRequestPostProcessors.csrf())
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"version\":0}"))
                .andExpect(status().isNotFound());
        // 段8（#1574切り替え部分）の入口: 確認表の取得・チェック・切り替え・戻し
        mockMvc.perform(get("/api/general-ledger/switch?legalEntityId=1&periodId=1")
                        .with(SecurityMockMvcRequestPostProcessors.user(principal)))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/general-ledger/switch/checks")
                        .with(SecurityMockMvcRequestPostProcessors.user(principal))
                        .with(SecurityMockMvcRequestPostProcessors.csrf())
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"legalEntityId\":1,\"periodId\":1,\"itemKey\":\"ARCHIVE_JOURNAL\",\"done\":true}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/general-ledger/switch/execute")
                        .with(SecurityMockMvcRequestPostProcessors.user(principal))
                        .with(SecurityMockMvcRequestPostProcessors.csrf())
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"legalEntityId\":1,\"periodId\":1}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/general-ledger/switch/revert")
                        .with(SecurityMockMvcRequestPostProcessors.user(principal))
                        .with(SecurityMockMvcRequestPostProcessors.csrf())
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"legalEntityId\":1,\"periodId\":1,\"reason\":\"x\"}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(put("/api/general-ledger/etax/assets/1")
                        .with(SecurityMockMvcRequestPostProcessors.user(principal))
                        .with(SecurityMockMvcRequestPostProcessors.csrf())
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"eltQuantity\":1}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void スイッチOFFでは償却資産申告の通知も送らない() {
        assertThat(notificationService.notifyForTenant("default", 2026)).isZero();
        // scheduler 側も何もせず戻る（例外で止まらない）
        notificationScheduler.runDecemberNotification();
    }
}
