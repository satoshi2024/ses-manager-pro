package com.ses.expense;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.BaseIntegrationTest;
import com.ses.config.LoginUser;
import com.ses.entity.ApprovalAction;
import com.ses.entity.ApprovalDelegation;
import com.ses.entity.ApprovalRequest;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerAccountLink;
import com.ses.entity.ExpenseRequest;
import com.ses.entity.SysUser;
import com.ses.mapper.ApprovalActionMapper;
import com.ses.mapper.ApprovalDelegationMapper;
import com.ses.mapper.ApprovalRequestMapper;
import com.ses.mapper.EngineerAccountLinkMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ExpenseRequestMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.MenuCacheService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.approval.ApprovalViewService;
import com.ses.service.approval.RouteSnapshot;
import com.ses.service.approval.RouteStepGroup;
import com.ses.service.expense.ExpenseRequestService;
import com.ses.service.security.OrganizationScopeService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;

/**
 * #1506: 経費管理の approvalViewable（承認詳細へのリンクを出すか）が、承認詳細APIを実際に開けるかと
 * 一致することを、実際のメニュー・権限で確かめる。
 */
@Sql("/sql/engineer-schema-h2.sql")
class ExpenseApprovalViewableIntegrationTest extends BaseIntegrationTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private MenuCacheService menuCacheService;
    @Autowired
    private ApprovalViewService approvalViewService;
    @Autowired
    private ExpenseRequestService expenseRequestService;
    @Autowired
    private ApprovalRequestMapper approvalRequestMapper;
    @Autowired
    private ApprovalActionMapper approvalActionMapper;
    @Autowired
    private ApprovalDelegationMapper approvalDelegationMapper;
    @Autowired
    private ExpenseRequestMapper expenseRequestMapper;
    @Autowired
    private EngineerMapper engineerMapper;
    @Autowired
    private EngineerAccountLinkMapper engineerAccountLinkMapper;
    @Autowired
    private SysUserMapper sysUserMapper;
    @MockitoBean
    private OrganizationScopeService organizationScopeService;

    private Long applicant;
    private Long approver;
    private Long engineerId;
    private Long requestId;
    private Long expenseId;

    @BeforeEach
    void setUp() throws Exception {
        menu("approval", "/approval", "/api/approval", "管理者", "マネージャー");
        menu("expenseManagement", "/expenses", "/api/expense-requests", "管理者", "マネージャー");
        menuCacheService.invalidate();
        when(organizationScopeService.hasFullAccess()).thenReturn(true);
        when(organizationScopeService.allowedEngineerIds(any())).thenReturn(Set.of());

        applicant = user("マネージャー");
        approver = user("マネージャー");
        Engineer engineer = Engineer.builder().tenantId("default").fullName("経費確認要員")
                .employmentType("正社員").status("Bench").build();
        engineerMapper.insert(engineer);
        engineerId = engineer.getId();
        EngineerAccountLink link = new EngineerAccountLink();
        link.setEngineerId(engineerId);
        link.setSysUserId(applicant);
        link.setTenantId("default");
        engineerAccountLinkMapper.insert(link);
        requestId = approvalRequest("in_review");
        expenseId = expense(requestId);
    }

    @AfterEach
    void clear() {
        menuCacheService.invalidate();
        SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.clear();
    }

    @Test
    void 管理者と申請者と承認者と代理にはリンクが出て無関係のマネージャーには出ない() throws Exception {
        Long delegate = user("マネージャー");
        delegation(approver, delegate, "expense.request");
        Long otherTypeDelegate = user("マネージャー");
        delegation(approver, otherTypeDelegate, "contract.change");

        assertViewable(user("管理者"), "管理者", true);
        assertViewable(applicant, "マネージャー", true);
        assertViewable(approver, "マネージャー", true);
        assertViewable(delegate, "マネージャー", true);
        assertViewable(otherTypeDelegate, "マネージャー", false);
        assertViewable(user("マネージャー"), "マネージャー", false);
    }

    @Test
    void 承認のメニューが無いロールは承認者でもリンクが出ない() throws Exception {
        menu("approval", "/approval", "/api/approval", "管理者");
        menuCacheService.invalidate();
        JsonNode detail = get("/api/expense-requests/" + expenseId, approver, "マネージャー", 200).get("data");
        assertThat(detail.get("approvalViewable").asBoolean()).isFalse();
        get("/api/approval/requests/" + requestId, approver, "マネージャー", 403);
    }

    @Test
    void リンクが出ない人にも状態と差戻しの理由は見える() throws Exception {
        jdbcTemplate.update("UPDATE t_approval_request SET status = 'returned' WHERE id = ?", requestId);
        ApprovalAction action = new ApprovalAction();
        action.setTenantId("default");
        action.setRequestId(requestId);
        action.setRoundNo(1);
        action.setStepNo(1);
        action.setSlotIndex(0);
        action.setApproverUserId(approver);
        action.setApproverSlotUserId(approver);
        action.setAction("RETURN");
        action.setComment("金額を確認");
        action.setActedAt(java.time.LocalDateTime.now());
        approvalActionMapper.insert(action);
        JsonNode detail = get("/api/expense-requests/" + expenseId, user("マネージャー"), "マネージャー", 200).get("data");
        assertThat(detail.get("approvalViewable").asBoolean()).isFalse();
        assertThat(detail.get("approvalStatus").asText()).isEqualTo("returned");
        assertThat(detail.get("approvalComment").asText()).isEqualTo("金額を確認");
    }

    @Test
    void 経費管理を開けないロールと本人画面の応答() throws Exception {
        for (String role : List.of("営業", "HR", "要員")) {
            get("/api/expense-requests/" + expenseId, user(role), role, 403);
        }
        // 本人画面はリンクを出さないため、申請者本人でも判定しない
        Authentication principal = principal(applicant, "要員");
        SecurityContextHolder.getContext().setAuthentication(principal);
        AccountingTenantContextHolder.setTenantId("default");
        assertThat(expenseRequestService.pageForEngineer(engineerId, null, 1, 10).getRecords())
                .isNotEmpty().allSatisfy(row -> assertThat(row.approvalViewable()).isFalse());
    }

    @Test
    void 一括判定は見つからない申請と別tenantの申請と主体不明を含めない() throws Exception {
        Long otherTenant = approvalRequest("in_review");
        jdbcTemplate.update("UPDATE t_approval_request SET tenant_id = 'tenant-b' WHERE id = ?", otherTenant);
        AccountingTenantContextHolder.setTenantId("default");
        assertThat(approvalViewService.visibleRequestIds(List.of(requestId, otherTenant, 99999999L), approver, "管理者"))
                .containsExactly(requestId);
        assertThat(approvalViewService.visibleRequestIds(List.of(requestId), null, "管理者")).isEmpty();
        assertThat(approvalViewService.visibleRequestIds(List.of(requestId), approver, null)).isEmpty();
        assertThat(approvalViewService.visibleRequestIds(List.of(), approver, "管理者")).isEmpty();
    }

    /** 一覧・詳細の判定が同じで、真なら承認詳細が200、偽なら404になる。 */
    private void assertViewable(Long userId, String role, boolean expected) throws Exception {
        JsonNode rows = get("/api/expense-requests?size=100", userId, role, 200).at("/data/records");
        Boolean listed = null;
        for (JsonNode row : rows) {
            if (row.get("id").asLong() == expenseId) {
                listed = row.get("approvalViewable").asBoolean();
            }
        }
        assertThat(listed).as("一覧").isEqualTo(expected);
        assertThat(get("/api/expense-requests/" + expenseId, userId, role, 200).at("/data/approvalViewable").asBoolean())
                .as("詳細").isEqualTo(expected);
        get("/api/approval/requests/" + requestId, userId, role, expected ? 200 : 404);
    }

    private JsonNode get(String url, Long userId, String role, int status) throws Exception {
        SecurityContextHolder.clearContext();
        var response = mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(url)
                .with(authentication(principal(userId, role)))).andReturn().getResponse();
        assertThat(response.getStatus()).as(role + " " + url).isEqualTo(status);
        return objectMapper.readTree(response.getContentAsString(StandardCharsets.UTF_8));
    }

    private Long approvalRequest(String status) throws Exception {
        ApprovalRequest request = new ApprovalRequest();
        request.setTenantId("default");
        request.setRequestNo("AR-" + System.nanoTime());
        request.setRequestType("expense.request");
        request.setTargetType("EXPENSE_REQUEST");
        request.setTargetId(1L);
        request.setTargetVersion(0L);
        request.setApplicantId(applicant);
        request.setPayloadJson("{}");
        request.setDiffJson("{}");
        request.setRouteSnapshotJson(objectMapper.writeValueAsString(new RouteSnapshot(1L, 1, null,
                List.of(new RouteStepGroup(1, null, List.of(approver))))));
        request.setStatus(status);
        request.setCurrentStep(1);
        request.setRoundNo(1);
        request.setIdempotencyKey("issue1506-" + System.nanoTime());
        request.setRequestedAt(java.time.LocalDateTime.now());
        request.setVersion(0);
        approvalRequestMapper.insert(request);
        return request.getId();
    }

    private Long expense(Long approvalRequestId) {
        ExpenseRequest expense = new ExpenseRequest();
        expense.setEngineerId(engineerId);
        expense.setExpenseNo("EX-" + System.nanoTime());
        expense.setExpenseDate(LocalDate.of(2026, 8, 1));
        expense.setCategory("交通費");
        expense.setAmount(new BigDecimal("1200"));
        expense.setDescription("確認");
        expense.setStatus("申請中");
        expense.setApprovalRequestId(approvalRequestId);
        expense.setVersion(0);
        expenseRequestMapper.insert(expense);
        return expense.getId();
    }

    private void delegation(Long from, Long to, String requestType) {
        ApprovalDelegation delegation = new ApprovalDelegation();
        delegation.setTenantId("default");
        delegation.setFromUserId(from);
        delegation.setToUserId(to);
        delegation.setValidFrom(LocalDate.now().minusDays(1));
        delegation.setReason("確認");
        delegation.setCreatedBy(from);
        approvalDelegationMapper.insert(delegation);
        jdbcTemplate.update("INSERT INTO t_approval_delegation_type (tenant_id, delegation_id, request_type) "
                + "VALUES ('default', ?, ?)", delegation.getId(), requestType);
    }

    private Long user(String role) {
        SysUser user = SysUser.builder().username("issue1506-" + System.nanoTime()).password("x")
                .realName("経費確認").role(role).tenantId("default").status(1).build();
        sysUserMapper.insert(user);
        return user.getId();
    }

    private Authentication principal(Long userId, String role) {
        SysUser user = sysUserMapper.selectById(userId);
        user.setRole(role);
        List<SimpleGrantedAuthority> authorities = List.of(new SimpleGrantedAuthority("ROLE_" + role));
        return new UsernamePasswordAuthenticationToken(new LoginUser(user, authorities, "default"), null, authorities);
    }

    private void menu(String key, String path, String api, String... roles) {
        jdbcTemplate.update("DELETE FROM t_role_menu WHERE menu_id IN (SELECT id FROM m_menu WHERE menu_key = ?)", key);
        jdbcTemplate.update("DELETE FROM m_menu WHERE menu_key = ?", key);
        jdbcTemplate.update("INSERT INTO m_menu (menu_key, menu_name, path_prefix, api_prefix, sort_order) "
                + "VALUES (?, ?, ?, ?, 90)", key, key, path, api);
        for (String role : roles) {
            jdbcTemplate.update("INSERT INTO t_role_menu (role, menu_id) SELECT ?, id FROM m_menu WHERE menu_key = ?",
                    role, key);
        }
    }
}
