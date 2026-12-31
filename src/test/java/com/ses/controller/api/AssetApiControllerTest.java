package com.ses.controller.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.BaseIntegrationTest;
import com.ses.config.LoginUser;
import com.ses.entity.Asset;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerSales;
import com.ses.entity.ExternalAccountSystem;
import com.ses.entity.LicensePlan;
import com.ses.entity.SysUser;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.EngineerSalesMapper;
import com.ses.mapper.ExternalAccountReferenceMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.AssetAssignmentService;
import com.ses.service.AssetService;
import com.ses.service.ExternalAccountService;
import com.ses.service.LicenseService;
import com.ses.test.EnableDefaultTenantTestContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@DisplayName("Asset / Inventory / Account / License API Integration Tests")
@EnableDefaultTenantTestContext
class AssetApiControllerTest extends BaseIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private AssetService assetService;

    @Autowired
    private AssetAssignmentService assetAssignmentService;

    @Autowired
    private EngineerMapper engineerMapper;

    @Autowired
    private EngineerSalesMapper engineerSalesMapper;

    @Autowired
    private SysUserMapper sysUserMapper;

    @Autowired
    private ExternalAccountService externalAccountService;

    @Autowired
    private ExternalAccountReferenceMapper externalAccountReferenceMapper;

    @Autowired
    private LicenseService licenseService;

    @Test
    @WithMockUser(username = "admin", roles = {"管理者"})
    @DisplayName("POST /api/assets -> GET /api/assets -> PUT /api/assets/{id}")
    void testAssetApiCrud() throws Exception {
        Asset asset = Asset.builder()
                .assetTag("AST-API-001")
                .assetName("MacBook Pro 14")
                .category("PC")
                .status("IN_STOCK")
                .purchasePrice(new BigDecimal("280000.00"))
                .build();

        // 1. 作成
        mockMvc.perform(post("/api/assets")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(asset)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.assetTag").value("AST-API-001"));

        // 2. 検索
        mockMvc.perform(get("/api/assets")
                        .param("keyword", "AST-API-001")
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.records[0].assetName").value("MacBook Pro 14"));
    }

    @Test
    @WithMockUser(username = "admin", roles = {"管理者"})
    @DisplayName("Asset Assignment & Return API Flow")
    void testAssignmentApiFlow() throws Exception {
        Asset asset = Asset.builder()
                .assetTag("AST-API-ASSIGN-01")
                .assetName("ThinkPad L15")
                .category("PC")
                .status("IN_STOCK")
                .build();
        assetService.createAsset(asset, 1L);
        // 貸与先の実在・tenant一致を検証する（#293）ため、実在する要員へ貸与する。
        Engineer assignee = createScopedEngineer("資産貸与API要員");

        // 1. 貸与 API
        String assignPayload = objectMapper.writeValueAsString(Map.of(
                "assetId", asset.getId(),
                "assigneeType", "ENGINEER",
                "assigneeId", assignee.getId(),
                "startDate", LocalDate.now().toString(),
                "note", "API貸与"
        ));

        String resStr = mockMvc.perform(post("/api/asset-assignments")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(assignPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andReturn().getResponse().getContentAsString();

        Map<?, ?> resMap = objectMapper.readValue(resStr, Map.class);
        Map<?, ?> dataMap = (Map<?, ?>) resMap.get("data");
        Number assignmentId = (Number) dataMap.get("id");

        // 2. 返却 API
        String returnPayload = objectMapper.writeValueAsString(Map.of(
                "actualReturnDate", LocalDate.now().toString(),
                "note", "API返却完了"
        ));

        mockMvc.perform(post("/api/asset-assignments/" + assignmentId + "/return")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(returnPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.status").value("RETURNED"));
    }

    @Test
    @WithMockUser(username = "admin", roles = {"管理者"})
    @DisplayName("External Account & License API Flow")
    void testAccountAndLicenseApiFlow() throws Exception {
        Engineer accountOwner = createScopedEngineer("外部アカウントAPI要員");
        ExternalAccountSystem system = ExternalAccountSystem.builder()
                .systemCode("MS365_TEST")
                .systemName("Microsoft 365")
                .systemType("SAAS_MAIL")
                .isActive(1)
                .build();
        externalAccountService.saveSystem(system);

        // 1. アカウント参照登録
        String accPayload = objectMapper.writeValueAsString(Map.of(
                "systemId", system.getId(),
                "accountIdentifier", "api.user@ses-test.jp",
                "assigneeType", "ENGINEER",
                "assigneeId", accountOwner.getId(),
                "permissionLevel", "DEVELOPER"
        ));

        String accRes = mockMvc.perform(post("/api/external-accounts")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(accPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.accountIdentifier").value("api.user@ses-test.jp"))
                .andReturn().getResponse().getContentAsString();

        Map<?, ?> accMap = objectMapper.readValue(accRes, Map.class);
        Map<?, ?> accData = (Map<?, ?>) accMap.get("data");
        Number accId = (Number) accData.get("id");

        // 2. 失効確認
        mockMvc.perform(post("/api/external-accounts/" + accId + "/confirm-revoke")
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.status").value("REVOKED"))
                .andExpect(jsonPath("$.data.actorType").value("HUMAN"))
                .andExpect(jsonPath("$.data.confirmationSource").value("MANUAL_API"))
                .andExpect(jsonPath("$.data.humanUserId").value(1));

        mockMvc.perform(get("/api/external-accounts/export.csv"))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                        .string(org.hamcrest.Matchers.allOf(
                                org.hamcrest.Matchers.containsString("確認主体"),
                                org.hamcrest.Matchers.containsString("api.user@ses-test.jp"),
                                org.hamcrest.Matchers.containsString("担当者"),
                                org.hamcrest.Matchers.containsString("画面・API"),
                                org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("actor_type")),
                                org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("MANUAL_API")))));
    }

    @Test
    @WithMockUser(username = "principal-does-not-exist", roles = {"管理者"})
    @DisplayName("Manual revoke confirmation rejects a principal that cannot resolve to sys_user")
    void testManualConfirmRejectsUnresolvedPrincipal() throws Exception {
        Engineer accountOwner = createScopedEngineer("未解決principal要員");
        ExternalAccountSystem system = ExternalAccountSystem.builder()
                .systemCode("UNRESOLVED_PRINCIPAL_" + System.nanoTime())
                .systemName("Unresolved principal test")
                .systemType("SAAS_MAIL")
                .isActive(1)
                .build();
        externalAccountService.saveSystem(system);
        var ref = externalAccountService.registerAccountReference(
                system.getId(), "unresolved@ses-test.jp", "ENGINEER", accountOwner.getId(), "MEMBER", 1L);

        mockMvc.perform(post("/api/external-accounts/" + ref.getId() + "/confirm-revoke")
                        .with(csrf()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(401));

        assertThat(externalAccountReferenceStatus(ref.getId())).isEqualTo("ACTIVE");
    }

    private String externalAccountReferenceStatus(Long id) {
        return externalAccountReferenceMapper.selectById(id).getStatus();
    }

    @Test
    @WithMockUser(username = "admin", roles = {"管理者"})
    @DisplayName("Lost incident API: report creates ledger and update tracks wipe, police, insurance and documents")
    void testLostIncidentApiFlow() throws Exception {
        Asset asset = Asset.builder()
                .assetTag("AST-API-LOST-" + System.nanoTime())
                .assetName("Lost API device")
                .category("PC")
                .build();
        assetService.createAsset(asset, 1L);

        mockMvc.perform(post("/api/assets/" + asset.getId() + "/report-lost")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", "API紛失報告"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.status").value("LOST"));

        mockMvc.perform(get("/api/assets/" + asset.getId() + "/lost-incident"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.remoteWipeStatus").value("NOT_REQUESTED"))
                .andExpect(jsonPath("$.data.incidentDetails").value("API紛失報告"));

        String updatePayload = objectMapper.writeValueAsString(Map.of(
                "version", 0,
                "remoteWipeStatus", "CONFIRMED",
                "policeReportNumber", "POLICE-API-0001",
                "insuranceClaimStatus", "APPLIED"));
        mockMvc.perform(put("/api/assets/" + asset.getId() + "/lost-incident")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(updatePayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.remoteWipeStatus").value("CONFIRMED"))
                .andExpect(jsonPath("$.data.policeReportNumber").value("POLICE-API-0001"))
                .andExpect(jsonPath("$.data.insuranceClaimStatus").value("APPLIED"));
    }

    @Test
    @DisplayName("#1004: HR can report a lost asset assigned to an engineer without login; blank details and disposed assets are rejected")
    void testHrReportsLostForAssignedAsset() throws Exception {
        String suffix = Long.toString(System.nanoTime());
        SysUser hr = SysUser.builder()
                .tenantId("default")
                .username("asset-1004-hr-" + suffix)
                .password("pass")
                .role("HR")
                .status(1)
                .build();
        sysUserMapper.insert(hr);
        Engineer bpEngineer = createScopedEngineer("ログイン無しBP要員");
        Asset asset = Asset.builder()
                .assetTag("AST-API-LOST-HR-" + suffix)
                .assetName("HR lost report device")
                .category("PC")
                .build();
        assetService.createAsset(asset, 1L);
        assetAssignmentService.createAssignment(
                asset.getId(), "ENGINEER", bpEngineer.getId(), LocalDate.now(), LocalDate.now().plusDays(30),
                null, "BP要員へ貸与", 1L);

        mockMvc.perform(post("/api/assets/" + asset.getId() + "/report-lost")
                        .with(tenantUser(hr, "HR"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", "   "))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
        assertThat(assetService.getById(asset.getId()).getStatus()).isEqualTo("ASSIGNED");

        mockMvc.perform(post("/api/assets/" + asset.getId() + "/report-lost")
                        .with(tenantUser(hr, "HR"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", "BP要員から紛失の連絡を受けた"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("LOST"));

        // 続けて紛失の対応を記録できる。
        mockMvc.perform(get("/api/assets/" + asset.getId() + "/lost-incident")
                        .with(tenantUser(hr, "HR")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.incidentDetails").value("BP要員から紛失の連絡を受けた"));

        Asset disposed = Asset.builder()
                .assetTag("AST-API-LOST-DISPOSED-" + suffix)
                .assetName("Disposed device")
                .category("PC")
                .build();
        assetService.createAsset(disposed, 1L);
        assetService.disposeAsset(disposed.getId(), "廃棄", 1L, null);
        mockMvc.perform(post("/api/assets/" + disposed.getId() + "/report-lost")
                        .with(tenantUser(hr, "HR"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", "廃棄後に紛失報告"))))
                .andExpect(status().isBadRequest());
        assertThat(assetService.getById(disposed.getId()).getStatus()).isEqualTo("DISPOSED");
    }

    @Test
    @DisplayName("Lost incident detail is not exposed to sales even for an assigned asset")
    void testSalesCannotReadLostIncidentDetails() throws Exception {
        String suffix = Long.toString(System.nanoTime());
        Engineer engineer = Engineer.builder()
                .tenantId("default")
                .legalEntityId(1L)
                .fullName("紛失scope要員-" + suffix)
                .employmentType("正社員")
                .status("稼動中")
                .build();
        engineerMapper.insert(engineer);
        SysUser sales = SysUser.builder()
                .tenantId("default")
                .username("asset-r10-sales-" + suffix)
                .password("pass")
                .role("営業")
                .status(1)
                .build();
        sysUserMapper.insert(sales);
        engineerSalesMapper.insert(EngineerSales.builder()
                .engineerId(engineer.getId())
                .salesUserId(sales.getId())
                .primaryFlag(1)
                .assignedAt(LocalDate.now())
                .build());

        Asset asset = Asset.builder()
                .assetTag("AST-API-LOST-SCOPE-" + suffix)
                .assetName("Lost scope device")
                .category("PC")
                .build();
        assetService.createAsset(asset, 1L);
        assetAssignmentService.createAssignment(
                asset.getId(), "ENGINEER", engineer.getId(), LocalDate.now(), LocalDate.now().plusDays(30),
                null, "紛失scope確認", 1L);
        assetService.reportLost(asset.getId(), "営業閲覧拒否確認", 1L, null);

        mockMvc.perform(get("/api/assets/" + asset.getId() + "/lost-incident")
                        .with(tenantUser(sales, "営業")))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(username = "admin", roles = {"管理者"})
    @DisplayName("#840: 資産一覧に現在の貸与先名が返り、scope外の営業には資産自体が見えない")
    void testAssetListShowsCurrentAssigneeName() throws Exception {
        String suffix = Long.toString(System.nanoTime());
        Engineer engineer = createScopedEngineer("貸与先表示要員");
        Asset asset = Asset.builder()
                .assetTag("AST-API-ASSIGNEE-" + suffix)
                .assetName("Assignee display device")
                .category("PC")
                .location("本社 倉庫")
                .build();
        assetService.createAsset(asset, 1L);
        assetAssignmentService.createAssignment(
                asset.getId(), "ENGINEER", engineer.getId(), LocalDate.now(), LocalDate.now().plusDays(30),
                null, "貸与先表示確認", 1L);

        mockMvc.perform(get("/api/assets").param("keyword", asset.getAssetTag()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records[0].status").value("ASSIGNED"))
                .andExpect(jsonPath("$.data.records[0].currentAssigneeType").value("ENGINEER"))
                .andExpect(jsonPath("$.data.records[0].currentAssigneeName").value(engineer.getFullName()));

        // 担当外の営業には貸与先名どころか資産自体が一覧に出ない。
        SysUser otherSales = SysUser.builder()
                .tenantId("default")
                .username("asset-840-sales-" + suffix)
                .password("pass")
                .role("営業")
                .status(1)
                .build();
        sysUserMapper.insert(otherSales);
        mockMvc.perform(get("/api/assets").param("keyword", asset.getAssetTag())
                        .with(tenantUser(otherSales, "営業")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records").isEmpty());
    }

    /** #1012: 資産CSVは画面の絞り込み（keyword/category/status）で出した行だけを返す。 */
    @Test
    @WithMockUser(username = "admin", roles = {"管理者"})
    @DisplayName("Asset CSV export applies keyword/category/status filters")
    void testAssetExportAppliesFilters() throws Exception {
        String suffix = String.valueOf(System.nanoTime());
        Asset lost = Asset.builder()
                .assetTag("AST-EXP-LOST-" + suffix)
                .assetName("Export lost device " + suffix)
                .category("PC")
                .status("IN_STOCK")
                .build();
        assetService.createAsset(lost, 1L);
        assetService.reportLost(lost.getId(), "CSV絞り込み確認のため紛失報告", 1L, null);
        Asset stocked = Asset.builder()
                .assetTag("AST-EXP-STOCK-" + suffix)
                .assetName("Export stocked device " + suffix)
                .category("PC")
                .status("IN_STOCK")
                .build();
        assetService.createAsset(stocked, 1L);

        String byStatus = mockMvc.perform(get("/api/assets/export")
                        .param("keyword", suffix)
                        .param("category", "PC")
                        .param("status", "LOST"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(byStatus).contains(lost.getAssetTag());
        assertThat(byStatus).doesNotContain(stocked.getAssetTag());

        String byCategory = mockMvc.perform(get("/api/assets/export")
                        .param("keyword", suffix)
                        .param("category", "MONITOR"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(byCategory).doesNotContain(lost.getAssetTag(), stocked.getAssetTag());
    }

    /** #1012同型: 外部アカウントCSVも画面の絞り込み（systemId/status）で出した行だけを返す。 */
    @Test
    @WithMockUser(username = "admin", roles = {"管理者"})
    @DisplayName("External account CSV export applies system/status filters")
    void testExternalAccountExportAppliesFilters() throws Exception {
        String suffix = String.valueOf(System.nanoTime());
        Engineer owner = createScopedEngineer("外部アカウントCSV要員");
        ExternalAccountSystem system = ExternalAccountSystem.builder()
                .systemCode("EXP_" + suffix)
                .systemName("Export filter system")
                .systemType("SAAS_MAIL")
                .isActive(1)
                .build();
        externalAccountService.saveSystem(system);
        externalAccountService.registerAccountReference(
                system.getId(), "export-active-" + suffix + "@ses-test.jp",
                "ENGINEER", owner.getId(), "MEMBER", 1L);

        String matched = mockMvc.perform(get("/api/external-accounts/export.csv")
                        .param("systemId", String.valueOf(system.getId()))
                        .param("status", "ACTIVE"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(matched).contains("export-active-" + suffix + "@ses-test.jp");

        String unmatchedStatus = mockMvc.perform(get("/api/external-accounts/export.csv")
                        .param("systemId", String.valueOf(system.getId()))
                        .param("status", "REVOKED"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(unmatchedStatus).doesNotContain("export-active-" + suffix + "@ses-test.jp");
    }

    private Engineer createScopedEngineer(String name) {
        Engineer engineer = Engineer.builder()
                .tenantId("default")
                .legalEntityId(1L)
                .fullName(name + "-" + System.nanoTime())
                .employmentType("正社員")
                .status("Bench")
                .build();
        engineerMapper.insert(engineer);
        return engineer;
    }

    private org.springframework.test.web.servlet.request.RequestPostProcessor tenantUser(
            SysUser user, String role) {
        user.setRole(role);
        LoginUser principal = new LoginUser(user,
                List.of(new SimpleGrantedAuthority("ROLE_" + role)), "default");
        return authentication(new UsernamePasswordAuthenticationToken(
                principal, null, principal.getAuthorities()));
    }
}
