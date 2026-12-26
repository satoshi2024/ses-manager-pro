package com.ses.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.BaseIntegrationTest;
import com.ses.config.LoginUser;
import com.ses.dto.search.GlobalSearchResultDTO;
import com.ses.entity.Customer;
import com.ses.entity.Project;
import com.ses.entity.SysUser;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.service.SystemConfigService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.search.provider.ProjectSearchProvider;
import com.ses.service.security.OrganizationScopeService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * #1505: 案件を社内で共有する。一覧・詳細・要求スキル・ポジション・検索・補完・CSVの範囲が、ロールごとに
 * 全て一致し、他tenantの案件はどこにも出ないことを確かめる。
 */
@Sql("/sql/engineer-schema-h2.sql")
class ProjectSharingIntegrationTest extends BaseIntegrationTest {

    private static final long USER_ID = 1505L;

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private CustomerMapper customerMapper;
    @Autowired
    private ProjectMapper projectMapper;
    @Autowired
    private ProjectSearchProvider projectSearchProvider;
    @Autowired
    private ObjectMapper objectMapper;
    @MockitoBean
    private OrganizationScopeService organizationScopeService;
    @MockitoSpyBean
    private SystemConfigService systemConfigService;

    private Long sharedProjectId;
    private Long ownProjectId;
    private Long otherTenantProjectId;

    @BeforeEach
    void setUp() {
        SecurityContextHolder.clearContext();
        sharedProjectId = project("default", "共有案件（契約なし）", 77L);
        ownProjectId = project("default", "自分が登録した共有案件", USER_ID);
        otherTenantProjectId = project("tenant-b", "他tenantの共有案件", 77L);
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.clear();
    }

    @ParameterizedTest
    @ValueSource(strings = {"管理者", "営業", "HR", "マネージャー"})
    void 社内のロールは契約の無い案件も一覧の全行を開ける(String role) throws Exception {
        restrictOrganization(role);
        assertSamePopulationEverywhere(role, sharedProjectId, ownProjectId);
    }

    @Test
    void 担当データだけの営業は担当と自分が登録した案件だけで全ての入口が一致する() throws Exception {
        when(organizationScopeService.hasFullAccess()).thenReturn(true);
        doReturn("true").when(systemConfigService).getString(eq("scope.sales-own-data-only"), any());
        assertSamePopulationEverywhere("営業", ownProjectId);
        assertThat(statusOf("/api/projects/" + sharedProjectId, "営業")).isEqualTo(404);
        assertThat(statusOf("/api/projects/" + sharedProjectId + "/board", "営業")).isEqualTo(404);
    }

    @Test
    void 要員は案件を開けない() throws Exception {
        when(organizationScopeService.hasFullAccess()).thenReturn(true);
        assertThat(statusOf("/api/projects", "要員")).isEqualTo(403);
        assertThat(statusOf("/api/projects/" + sharedProjectId, "要員")).isEqualTo(403);
    }

    private void assertSamePopulationEverywhere(String role, Long... expected) throws Exception {
        List<Long> listed = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (JsonNode row : json("/api/projects?size=100&projectName=共有案件", role).at("/data/records")) {
            listed.add(row.get("id").asLong());
            names.add(row.get("projectName").asText());
            for (String path : List.of("", "/skills", "/positions", "/board")) {
                assertThat(statusOf("/api/projects/" + row.get("id").asLong() + path, role)).as(role + path).isEqualTo(200);
            }
        }
        assertThat(listed).as(role).containsExactlyInAnyOrder(expected);

        String csv = body("/api/projects/export-csv?projectName=共有案件", role);
        assertThat(csv.lines().filter(line -> line.contains("共有案件")).count()).as(csv).isEqualTo(listed.size());
        assertThat(csv).contains(names).doesNotContain("他tenant");

        List<String> suggested = new ArrayList<>();
        json("/api/autocomplete/projects", role).get("data").forEach(node -> suggested.add(node.asText()));
        assertThat(suggested).containsAll(names).doesNotContain("他tenantの共有案件");

        AccountingTenantContextHolder.setTenantId("default");
        SecurityContextHolder.getContext().setAuthentication(user(role));
        assertThat(projectSearchProvider.search("共有案件", 50)).extracting(GlobalSearchResultDTO::getId)
                .containsExactlyInAnyOrder(expected);
        SecurityContextHolder.clearContext();

        for (String path : List.of("", "/skills", "/positions", "/board")) {
            assertThat(statusOf("/api/projects/" + otherTenantProjectId + path, role)).as(role + path).isEqualTo(404);
        }
    }

    /** マネージャーだけは、案件・顧客が1件も自分の組織に入らない部門責任者にする。 */
    private void restrictOrganization(String role) {
        boolean manager = "マネージャー".equals(role);
        when(organizationScopeService.hasFullAccess()).thenReturn(!manager);
        when(organizationScopeService.allowedProjectIds(any())).thenReturn(Set.of());
        when(organizationScopeService.allowedCustomerIds(any())).thenReturn(Set.of());
        when(organizationScopeService.allowedEngineerIds(any())).thenReturn(Set.of());
    }

    private int statusOf(String url, String role) throws Exception {
        return mockMvc.perform(get(url).with(authentication(user(role)))).andReturn().getResponse().getStatus();
    }

    private String body(String url, String role) throws Exception {
        return mockMvc.perform(get(url).with(authentication(user(role))))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private JsonNode json(String url, String role) throws Exception {
        return objectMapper.readTree(body(url, role));
    }

    private Long project(String tenantId, String name, Long createdBy) {
        Customer customer = new Customer();
        customer.setTenantId(tenantId);
        customer.setCompanyName(name + "の顧客");
        customerMapper.insert(customer);
        Project project = new Project();
        project.setCustomerId(customer.getId());
        project.setProjectName(name);
        project.setStatus("募集中");
        project.setCreatedBy(createdBy);
        projectMapper.insert(project);
        return project.getId();
    }

    private static Authentication user(String role) {
        SysUser user = new SysUser();
        user.setId(USER_ID);
        user.setUsername("issue1505");
        user.setRole(role);
        user.setStatus(1);
        user.setTenantId("default");
        List<SimpleGrantedAuthority> authorities = List.of(new SimpleGrantedAuthority("ROLE_" + role));
        return new UsernamePasswordAuthenticationToken(new LoginUser(user, authorities, "default"), null, authorities);
    }
}
