package com.ses.controller.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.entity.Contract;
import com.ses.service.ContractRenewalService;
import com.ses.service.ContractService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.test.context.TestSecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.ArgumentMatchers.argThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.dto.contract.ContractListDto;
import com.ses.mapper.ContractMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;

/**
 * 契約APIのテスト（P8 Task9）: 登録・必須項目バリデーション。
 */
@WebMvcTest(ContractApiController.class)
class ContractApiControllerTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @MockitoBean
    private ContractService contractService;
    @MockitoBean
    private ContractRenewalService contractRenewalService;
    @MockitoBean
    private com.ses.service.RenewalCalendarService renewalCalendarService;
    @MockitoBean
    private ContractMapper contractMapper;
    @MockitoBean
    private com.ses.service.security.DataScopeService dataScopeService;
    @MockitoBean
    private com.ses.service.security.OrganizationScopeService organizationScopeService;
    @MockitoBean
    private com.ses.service.security.AuthorizationService authorizationService;
    @MockitoBean
    private com.ses.service.security.MfaService mfaService;
    @MockitoBean
    private com.ses.service.security.PersistentSessionService persistentSessionService;
    @MockitoBean
    private com.ses.service.approval.ApprovalTargetAdapterRegistry approvalTargetAdapterRegistry;
    @MockitoBean
    private com.ses.mapper.BpOrderMapper bpOrderMapper;
    @MockitoBean
    private com.ses.mapper.EngineerMapper engineerMapper;

    /** @WebMvcTestはmapperを走査しない。他の試験の実行順に頼らず、LambdaQueryWrapperの列情報を自分で用意する。 */
    @org.junit.jupiter.api.BeforeAll
    static void initializeLambdaMetadata() {
        if (com.baomidou.mybatisplus.core.metadata.TableInfoHelper.getTableInfo(com.ses.entity.BpOrder.class) == null) {
            com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                    new org.apache.ibatis.builder.MapperBuilderAssistant(
                            new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""), com.ses.entity.BpOrder.class);
        }
    }

    @BeforeEach
    void allowFullScopeForExistingControllerCases() {
        AccountingTenantContextHolder.setTenantId("tenant-a");
        com.ses.entity.SysUser user = new com.ses.entity.SysUser();
        user.setId(1L);
        user.setUsername("contract-test");
        user.setPassword("password");
        user.setRole("管理者");
        user.setStatus(1);
        user.setTenantId("tenant-a");
        com.ses.config.LoginUser principal = new com.ses.config.LoginUser(user,
                List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_管理者")));
        SecurityContext securityContext = SecurityContextHolder.createEmptyContext();
        securityContext.setAuthentication(new UsernamePasswordAuthenticationToken(principal, null,
                principal.getAuthorities()));
        TestSecurityContextHolder.setContext(securityContext);
        when(organizationScopeService.hasFullAccess()).thenReturn(true);
        when(authorizationService.isAllowed(any(), any())).thenReturn(true);
        when(persistentSessionService.validateAndTouch(any(), any())).thenReturn(true);
        when(contractMapper.selectByIdForTenant(any(), eq("tenant-a"))).thenReturn(new Contract());
    }

    @AfterEach
    void clearTenantContext() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void page_原価閲覧権限がない場合はcostPriceをmaskする() throws Exception {
        ContractListDto row = new ContractListDto();
        row.setId(1L);
        row.setCostPrice(new BigDecimal("600000"));
        Page<ContractListDto> result = new Page<>(1, 100);
        result.setRecords(List.of(row));
        result.setTotal(1);
        when(contractMapper.selectPageWithNames(any(), any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), any(), any())).thenReturn(result);
        when(authorizationService.isAllowed(any(), eq("contract.cost.view"))).thenReturn(false);

        mockMvc.perform(get("/api/contracts"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records[0].costPrice").doesNotExist());
    }

    @Test
    void create_必須が揃えば200() throws Exception {
        Contract c = new Contract();
        c.setEngineerId(1L);
        c.setProjectId(2L);
        c.setCustomerId(3L);
        c.setStartDate(LocalDate.of(2026, 7, 1));
        c.setSellingPrice(new BigDecimal("80"));
        c.setCostPrice(new BigDecimal("60"));
        mockMvc.perform(post("/api/contracts").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(c)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    @Test
    void update_version未指定は400でサービスを呼ばない() throws Exception {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("engineerId", 1);
        body.put("projectId", 2);
        body.put("customerId", 3);
        body.put("startDate", "2026-07-01");
        body.put("sellingPrice", 80);
        body.put("costPrice", 60);

        mockMvc.perform(put("/api/contracts/10").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));

        verify(contractService, never()).updateWithBusinessRules(any(Contract.class), any());
    }

    @Test
    void create_要員ID欠落は400() throws Exception {
        // engineerId を欠落させる
        Map<String, Object> body = Map.of(
                "projectId", 2, "customerId", 3,
                "startDate", "2026-07-01", "sellingPrice", 80, "costPrice", 60);
        mockMvc.perform(post("/api/contracts").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    void page_パラメータなしで全件取得() throws Exception {
        Page<ContractListDto> mockPage = new Page<>(1, 100);
        when(contractMapper.selectPageWithNames(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(mockPage);

        mockMvc.perform(get("/api/contracts"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    @Test
    void page_組織scopeを契約Mapperのページング条件へ渡す() throws Exception {
        when(organizationScopeService.hasFullAccess()).thenReturn(false);
        when(organizationScopeService.allowedContractIds(any(LocalDate.class))).thenReturn(java.util.Set.of(10L));
        when(contractMapper.selectPageWithNames(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(),
                argThat(ids -> ids != null && ids.equals(List.of(10L))), any())).thenReturn(new Page<>(1, 10, 1));

        mockMvc.perform(get("/api/contracts"))
                .andExpect(status().isOk());
    }

    @Test
    void detail_組織scope外の契約IDはサービス取得前に404() throws Exception {
        when(organizationScopeService.hasFullAccess()).thenReturn(false);
        when(organizationScopeService.allowedContractIds(any(LocalDate.class))).thenReturn(java.util.Set.of(10L));

        mockMvc.perform(get("/api/contracts/99"))
                .andExpect(status().isNotFound());
        verify(contractService, org.mockito.Mockito.never()).getById(99L);
    }

    @Test
    void page_検索パラメータ複合で絞れる_contractNo部分一致() throws Exception {
        Page<ContractListDto> mockPage = new Page<>(1, 100);
        when(contractMapper.selectPageWithNames(any(), eq("稼動中"), eq(10L), any(), any(), eq("C-001"), any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(mockPage);

        mockMvc.perform(get("/api/contracts?status=稼動中&customerId=10&contractNo=C-001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    @Test
    void page_engineerNameが解決される() throws Exception {
        Page<ContractListDto> mockPage = new Page<>(1, 100);
        ContractListDto dto = new ContractListDto();
        dto.setEngineerName("テスト 太郎");
        mockPage.setRecords(List.of(dto));
        
        when(contractMapper.selectPageWithNames(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(mockPage);

        mockMvc.perform(get("/api/contracts"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records[0].engineerName").value("テスト 太郎"));
    }

    @Test
    void page_削除済み要員の契約はengineerNameがnullで返る() throws Exception {
        Page<ContractListDto> mockPage = new Page<>(1, 100);
        ContractListDto dto = new ContractListDto();
        dto.setEngineerName(null);
        mockPage.setRecords(List.of(dto));
        
        when(contractMapper.selectPageWithNames(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(mockPage);

        mockMvc.perform(get("/api/contracts"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records[0].engineerName").isEmpty());
    }

    @Test
    void update_状態項目は専用API以外では無視する() throws Exception {
        Contract c = new Contract();
        c.setEngineerId(1L);
        c.setProjectId(2L);
        c.setCustomerId(3L);
        c.setStartDate(LocalDate.of(2026, 7, 1));
        c.setSellingPrice(new BigDecimal("80"));
        c.setCostPrice(new BigDecimal("60"));
        c.setVersion(0);
        c.setStatus("稼動中");

        mockMvc.perform(put("/api/contracts/10").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(c)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        verify(contractService).updateWithBusinessRules(argThat(updated -> updated.getId().equals(10L)
                && updated.getStatus() == null
                && updated.getVersion().equals(0)), any());
    }

    /**
     * CON-01: salesUserId / commission* / endDate を JSON から省略すると presentAlwaysFields に入らず、
     * サービス側で old から補完される（ALWAYS の NULL 上書きを防ぐ）。
     */
    @Test
    void update_省略したALWAYSキーはpresentに含めない() throws Exception {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("engineerId", 1);
        body.put("projectId", 2);
        body.put("customerId", 3);
        body.put("startDate", "2026-07-01");
        body.put("sellingPrice", 80);
        body.put("costPrice", 60);
        body.put("version", 0);
        // salesUserId / commissionBaseType / commissionRate / endDate は意図的に省略

        mockMvc.perform(put("/api/contracts/10").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        verify(contractService).updateWithBusinessRules(
                argThat(updated -> updated.getId().equals(10L)
                        && updated.getSalesUserId() == null
                        && updated.getCommissionBaseType() == null
                        && updated.getCommissionRate() == null
                        && updated.getEndDate() == null),
                argThat(present -> present != null
                        && !present.contains("salesUserId")
                        && !present.contains("commissionBaseType")
                        && !present.contains("commissionRate")
                        && !present.contains("endDate")
                        && !present.contains("positionId")
                        && !present.contains("renewalDecision")));
    }

    /**
     * CON-01: JSON で "salesUserId": null と明示した場合のみ present に入り、クリアが許可される。
     */
    @Test
    void update_明示nullの担当営業はpresentに含める() throws Exception {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("engineerId", 1);
        body.put("projectId", 2);
        body.put("customerId", 3);
        body.put("startDate", "2026-07-01");
        body.put("sellingPrice", 80);
        body.put("costPrice", 60);
        body.put("version", 0);
        body.put("salesUserId", null);

        mockMvc.perform(put("/api/contracts/10").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        verify(contractService).updateWithBusinessRules(
                argThat(updated -> updated.getId().equals(10L) && updated.getSalesUserId() == null),
                argThat(present -> present != null && present.contains("salesUserId")
                        && !present.contains("positionId")
                        && !present.contains("renewalDecision")));
    }

    @Test
    void getById_契約詳細を返す() throws Exception {
        Contract c = new Contract();
        c.setId(10L);
        c.setContractNo("C-202607-0001");
        c.setEngineerId(1L);
        when(contractMapper.selectByIdForTenant(10L, "tenant-a")).thenReturn(c);

        mockMvc.perform(get("/api/contracts/10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.contractNo").value("C-202607-0001"));
    }

    // #1236: 退社済み要員の契約でも、編集画面が現在の要員を選択肢に保てるよう
    // 詳細応答に要員名と退社済み印を含める（選択肢APIは退社済みを外す）。
    @Test
    void getById_退社済み要員の名前と退社済み印を返す() throws Exception {
        Contract c = new Contract();
        c.setId(10L);
        c.setEngineerId(7L);
        when(contractMapper.selectByIdForTenant(10L, "tenant-a")).thenReturn(c);
        com.ses.entity.Engineer engineer = new com.ses.entity.Engineer();
        engineer.setId(7L);
        engineer.setFullName("架空 退社要員");
        engineer.setResignedAt(java.time.LocalDate.of(2026, 12, 1));
        when(engineerMapper.selectByIdForTenant(7L, "tenant-a")).thenReturn(engineer);

        mockMvc.perform(get("/api/contracts/10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.engineerId").value(7))
                .andExpect(jsonPath("$.data.engineerName").value("架空 退社要員"))
                .andExpect(jsonPath("$.data.engineerResigned").value(true));
    }

    // #827: 契約詳細にBP注文書（最新版）の番号・受領日時を含める。未発行なら出ない。
    @Test
    void getById_BP注文書の最新版番号と受領日時を返す() throws Exception {
        Contract c = new Contract();
        c.setId(10L);
        when(contractMapper.selectByIdForTenant(10L, "tenant-a")).thenReturn(c);
        // 最新1件だけを必要列で読む（全版 snapshot parse をしない）
        com.ses.entity.BpOrder latest = new com.ses.entity.BpOrder();
        latest.setOrderNo("PO-2026-0001");
        latest.setAcknowledgedAt(java.time.LocalDateTime.of(2026, 12, 20, 10, 30));
        when(bpOrderMapper.selectOne(any())).thenReturn(latest);

        mockMvc.perform(get("/api/contracts/10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.bpOrderNo").value("PO-2026-0001"))
                .andExpect(jsonPath("$.data.bpOrderAcknowledgedAt").exists());
    }

    // #283: 編集モーダルが再表示する端数処理ルール・原価部門・見積IDを詳細応答に含める
    // （欠けると空欄表示→次保存で fractionRule が明示null送信され消える）
    @Test
    void getById_端数処理ルールと原価部門と見積IDを返す() throws Exception {
        Contract c = new Contract();
        c.setId(10L);
        c.setContractNo("C-202701-0106");
        c.setFractionRule("QA4端数メモ");
        c.setCostCenterId(3L);
        c.setQuotationId(55L);
        when(contractMapper.selectByIdForTenant(10L, "tenant-a")).thenReturn(c);

        mockMvc.perform(get("/api/contracts/10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.fractionRule").value("QA4端数メモ"))
                .andExpect(jsonPath("$.data.costCenterId").value(3))
                .andExpect(jsonPath("$.data.quotationId").value(55));
    }

    // PR #663 review: 編集画面は原価欄の表示を原価の有無ではなく権限で決める。
    // 権限があっても原価が未登録の契約では costPrice が返らないため、canViewCost が要る
    // （無いと欄が隠れたまま更新が error.contract.costPriceRequired の400になる）。
    @Test
    void getById_原価が未登録でも閲覧権限を返す() throws Exception {
        Contract c = new Contract();
        c.setId(10L);
        c.setCostPrice(null);
        when(contractMapper.selectByIdForTenant(10L, "tenant-a")).thenReturn(c);

        mockMvc.perform(get("/api/contracts/10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.canViewCost").value(true))
                .andExpect(jsonPath("$.data.costPrice").doesNotExist());
    }

    @Test
    void getById_原価閲覧権限が無ければ権限も原価も返さない() throws Exception {
        Contract c = new Contract();
        c.setId(10L);
        c.setCostPrice(new BigDecimal("600000"));
        when(contractMapper.selectByIdForTenant(10L, "tenant-a")).thenReturn(c);
        when(authorizationService.isAllowed(any(), eq("contract.cost.view"))).thenReturn(false);

        mockMvc.perform(get("/api/contracts/10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.canViewCost").value(false))
                .andExpect(jsonPath("$.data.costPrice").doesNotExist());
    }

    @Test
    void changeStatus_解約日を渡すとサービスへ引き継がれる() throws Exception {
        Map<String, Object> body = Map.of("status", "解約", "cancelDate", "2026-07-15");

        mockMvc.perform(put("/api/contracts/10/status").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        verify(approvalTargetAdapterRegistry).request(eq("contract.status"), eq("CONTRACT"), eq(10L),
                argThat(command -> "解約".equals(command.get("status"))
                        && "2026-07-15".equals(command.get("cancelDate"))));
    }

    @Test
    void bpCompliancePrecheck_HRでも403にならずERRORだけ返る() throws Exception {
        // #1532/#1512 review 低1: BP会社権限ではなく契約閲覧範囲で確認できる。
        com.ses.entity.SysUser hr = new com.ses.entity.SysUser();
        hr.setId(2L);
        hr.setUsername("hr-test");
        hr.setPassword("password");
        hr.setRole("HR");
        hr.setStatus(1);
        hr.setTenantId("tenant-a");
        com.ses.config.LoginUser principal = new com.ses.config.LoginUser(hr,
                List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_HR")));
        SecurityContext securityContext = SecurityContextHolder.createEmptyContext();
        securityContext.setAuthentication(new UsernamePasswordAuthenticationToken(principal, null,
                principal.getAuthorities()));
        TestSecurityContextHolder.setContext(securityContext);
        var finding = new com.ses.dto.compliance.ProcurementComplianceFinding();
        finding.setCode("BP_ORDER_MISSING");
        finding.setSeverity("ERROR");
        when(contractService.bpCompliancePrecheck(any())).thenReturn(List.of(finding));

        mockMvc.perform(get("/api/contracts/10/bp-compliance-precheck"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].severity").value("ERROR"))
                .andExpect(jsonPath("$.data[0].code").value("BP_ORDER_MISSING"));
    }

    @Test
    void bpCompliancePrecheck_閲覧範囲外と他tenantは404() throws Exception {
        when(organizationScopeService.hasFullAccess()).thenReturn(false);
        when(organizationScopeService.allowedContractIds(any(LocalDate.class)))
                .thenReturn(java.util.Set.of(10L));
        mockMvc.perform(get("/api/contracts/99/bp-compliance-precheck"))
                .andExpect(status().isNotFound());

        when(organizationScopeService.hasFullAccess()).thenReturn(true);
        when(contractMapper.selectByIdForTenant(eq(98L), eq("tenant-a"))).thenReturn(null);
        mockMvc.perform(get("/api/contracts/98/bp-compliance-precheck"))
                .andExpect(status().isNotFound());
        verify(contractService, never()).bpCompliancePrecheck(any());
    }

    @Test
    void 期間が逆転した契約一覧取得は400になる() throws Exception {
        mockMvc.perform(get("/api/contracts")
                        .param("periodFrom", "2027-03-01")
                        .param("periodTo", "2026-12-01"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/contracts")
                        .param("endDateFrom", "2027-03-01")
                        .param("endDateTo", "2026-12-01"))
                .andExpect(status().isBadRequest());
    }
}
