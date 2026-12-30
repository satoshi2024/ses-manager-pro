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

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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
        mockMvc.perform(get("/api/general-ledger/etax/assets?legalEntityId=1&year=2027")
                        .with(SecurityMockMvcRequestPostProcessors.user(principal)))
                .andExpect(status().isNotFound());
    }
}
