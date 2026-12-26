package com.ses.web;

import com.ses.service.RoleMenuService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 開けない画面へのリンクをテンプレートが出さず、画面JSへ開けるメニューを渡すこと（#1508）。 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@WithMockUser(username = "sales", roles = "営業")
@Transactional
class MenuLinkPageRenderTest {
    @Autowired MockMvc mockMvc;
    @MockitoBean RoleMenuService roleMenuService;

    @Test
    void 開けるメニューをbody属性で画面JSへ渡す() throws Exception {
        String html = render("/dashboard", "dashboard", "engineer");
        String body = html.substring(html.indexOf("<body"), html.indexOf("<body") + 120);
        assertTrue(body.contains("data-allowed-menus=\"dashboard,engineer\""), body);
    }

    private String render(String path, String... menus) throws Exception {
        when(roleMenuService.getAllMenuKeys()).thenReturn(List.of("dashboard", "engineer", "contract", "candidate",
                "interview", "lifecycle", "acceptance"));
        when(roleMenuService.getMenuKeysByRole(any())).thenReturn(List.of(menus));
        return mockMvc.perform(get(path)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }
}
