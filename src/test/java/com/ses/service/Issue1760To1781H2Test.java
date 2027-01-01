package com.ses.service;

import com.ses.common.exception.BusinessException;
import com.ses.controller.api.CustomerApiController;
import com.ses.controller.api.ProjectApiController;
import com.ses.dto.crm.LeadSaveRequest;
import com.ses.config.LoginUser;
import com.ses.dto.lifecycle.CreateLifecycleCaseCommand;
import com.ses.dto.lifecycle.LifecycleCaseDto;
import com.ses.dto.lifecycle.LifecycleTaskDto;
import com.ses.dto.lifecycle.LifecycleTemplateDto;
import com.ses.dto.lifecycle.LifecycleTemplateTaskDto;
import com.ses.entity.Lead;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.approval.ApprovalAdministrationService;
import com.ses.service.lifecycle.LifecycleCaseService;
import com.ses.service.lifecycle.LifecycleTemplateService;
import com.ses.service.search.provider.ProposalSearchProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #1760〜#1774 の本番テスト指摘の回帰試験（実在データは使わない）。 */
@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:issue1760-test;DB_CLOSE_DELAY=0;DB_CLOSE_ON_EXIT=FALSE;MODE=MySQL")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Transactional
class Issue1760To1781H2Test {

    @Autowired JdbcTemplate jdbc;
    @Autowired ApprovalAdministrationService approvalAdministration;
    @Autowired LifecycleTemplateService templateService;
    @Autowired LifecycleCaseService caseService;
    @Autowired ProposalSearchProvider proposalSearch;
    @Autowired ProposalService proposalService;
    @Autowired LeadService leadService;
    @Autowired CustomerApiController customerController;
    @Autowired ProjectApiController projectController;

    private long admin;
    private long engineer;
    private long customer;
    private long project;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        admin = insertUser("issue1760-admin", "管理者");
        loginAs(admin, "管理者");
        jdbc.update("INSERT INTO m_organization_unit (legal_entity_id, code, name, type, valid_from, status, deleted_flag) "
                + "VALUES (1, 'ISSUE-1760', '試験本部', '事業部', '2020-01-01', '有効', 0)");
        jdbc.update("INSERT INTO t_user_organization (user_id, organization_id, primary_flag, valid_from, deleted_flag) "
                + "VALUES (?, (SELECT MAX(id) FROM m_organization_unit), 1, '2020-01-01', 0)", admin);
        jdbc.update("INSERT INTO t_engineer (tenant_id, legal_entity_id, full_name, initial_name, employment_type, status, deleted_flag) "
                + "VALUES ('default', 1, '検索 花子', 'K.H', '正社員', 'Bench', 0)");
        engineer = id("SELECT MAX(id) FROM t_engineer");
        jdbc.update("INSERT INTO m_customer (tenant_id, legal_entity_id, company_name, version, deleted_flag) VALUES ('default', 1, '検索商事', 0, 0)");
        customer = id("SELECT MAX(id) FROM m_customer");
        jdbc.update("INSERT INTO t_project (legal_entity_id, customer_id, project_name, status, deleted_flag) "
                + "VALUES (1, ?, '検索基盤案件', '募集中', 0)", customer);
        project = id("SELECT MAX(id) FROM t_project");
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.clear();
    }

    /** #1760: 同じ「ライフサイクル例外」が二重に並ばない。 */
    @Test
    void 申請種別の選択肢に旧い別名を出さない() {
        List<String> types = approvalAdministration.listRequestTypes();
        assertTrue(types.contains("LIFECYCLE_EXCEPTION"));
        assertFalse(types.contains("lifecycle.exception"));
        assertFalse(types.contains("lifecycle.waive"));
        assertTrue(types.containsAll(List.of("quotation.submit", "quotation.accept", "contract.activate", "contract.status")));
    }

    /** #1763: 選んだテンプレートの課題だけが作られ、無効にした版は選べない。 */
    @Test
    void 起票で選んだテンプレートの課題だけが作られる() {
        LifecycleTemplateDto older = template("旧い手続き", "OLD_ONLY");
        LifecycleTemplateDto newer = template("新しい手続き", "NEW_ONLY");

        assertEquals(List.of("OLD_ONLY"), taskCodes(open(older.getId())));
        assertEquals(List.of("NEW_ONLY"), taskCodes(open(newer.getId())));

        jdbc.update("UPDATE m_lifecycle_template SET status = 'INACTIVE' WHERE id = ?", older.getId());
        assertEquals("error.lifecycle.noActiveTemplate",
                assertThrows(BusinessException.class, () -> open(older.getId())).getMessageKey());
    }

    /** #1766: 備考が空の提案も、要員名・案件名・顧客名で見つかる。 */
    @Test
    void 提案を要員名と案件名と顧客名で検索できる() {
        long proposal = insertProposal();
        for (String keyword : List.of("花子", "基盤案件", "検索商事")) {
            assertEquals(List.of(proposal), proposalSearch.search(keyword, 5).stream().map(r -> r.getId()).toList(), keyword);
        }
        assertTrue(proposalSearch.search("%", 5).isEmpty(), "記号は文字として探す");
        jdbc.update("UPDATE t_proposal SET deleted_flag = 1 WHERE id = ?", proposal);
        assertTrue(proposalSearch.search("花子", 5).isEmpty());
    }

    /** #1771: 担当営業が商機へ引き継がれる。 */
    @Test
    void リードの担当営業が商機へ引き継がれる() {
        long sales = insertUser("issue1771-sales", "営業");
        LeadSaveRequest request = new LeadSaveRequest();
        request.setCompanyName("転換試験社");
        request.setOwnerUserId(sales);
        Lead lead = leadService.create(request);
        long opportunity = leadService.convert(lead.getId(), lead.getVersion()).getOpportunityId();
        assertEquals(sales, id("SELECT owner_user_id FROM t_opportunity WHERE id = " + opportunity));
    }

    /** #1773・#1774: 削除した案件・顧客と、その提案は、どの役割の一覧にも戻らない。 */
    @Test
    void 削除した案件と顧客はHRの一覧にも提案カンバンにも出ない() {
        insertProposal();
        long sales = insertUser("issue1774-sales", "営業");
        jdbc.update("INSERT INTO t_user_organization (user_id, organization_id, primary_flag, valid_from, deleted_flag) "
                + "VALUES (?, (SELECT MAX(id) FROM m_organization_unit), 1, '2020-01-01', 0)", sales);
        jdbc.update("UPDATE t_proposal SET proposed_by = ?", sales);
        loginAs(admin, "管理者");
        assertEquals(1, proposalService.getKanbanList().size());
        AccountingTenantContextHolder.setTenantId("default");
        projectController.delete(project);
        AccountingTenantContextHolder.setTenantId("default");
        customerController.delete(customer, 0);

        loginAs(insertUser("issue1774-hr", "HR"), "HR");
        assertEquals(0, customerController.page(1, 10, null, null, null).getData().getRecords().stream()
                .filter(c -> c.getId().equals(customer)).count());
        assertEquals(0, projectController.page(1, 10, null, null, null, null).getData().getRecords().stream()
                .filter(p -> p.getId().equals(project)).count());
        loginAs(admin, "管理者");
        assertTrue(proposalService.getKanbanList().isEmpty());
        assertTrue(projectController.getOptions(null, "viewable").getData().stream()
                .noneMatch(option -> option.getId().equals(project)));
    }

    private LifecycleTemplateDto template(String name, String code) {
        return templateService.createTemplate(LifecycleTemplateDto.builder()
                .templateType("TRANSFER").name(name).validFrom(LocalDate.now().minusDays(1))
                .tasks(List.of(LifecycleTemplateTaskDto.builder().taskCode(code).taskName(name)
                        .assigneeRule("APPLICANT").sortOrder(1).isMandatory(1).isBlocking(1).build()))
                .build(), admin);
    }

    private LifecycleCaseDto open(Long templateId) {
        jdbc.update("UPDATE t_lifecycle_case SET status = 'CANCELLED'");
        return caseService.createCase(admin, CreateLifecycleCaseCommand.builder().engineerId(engineer)
                .lifecycleType("TRANSFER").templateId(templateId).anchorDate(LocalDate.now()).build());
    }

    private static List<String> taskCodes(LifecycleCaseDto dto) {
        return dto.getTasks().stream().map(LifecycleTaskDto::getTaskCode).toList();
    }

    private long insertProposal() {
        jdbc.update("UPDATE t_proposal SET deleted_flag = 1"); // 初期データの提案を外す
        jdbc.update("INSERT INTO t_proposal (engineer_id, project_id, status, version, deleted_flag) VALUES (?, ?, '見送り', 0, 0)",
                engineer, project);
        return id("SELECT MAX(id) FROM t_proposal");
    }

    private long insertUser(String username, String role) {
        jdbc.update("INSERT INTO sys_user (tenant_id, username, password, real_name, role, status, deleted_flag) "
                + "VALUES ('default', ?, 'x', '試験 利用者', ?, 1, 0)", username, role);
        return id("SELECT MAX(id) FROM sys_user");
    }

    private static void loginAs(long userId, String role) {
        AccountingTenantContextHolder.setTenantId("default");
        com.ses.entity.SysUser user = com.ses.entity.SysUser.builder().tenantId("default").username("issue1760-" + userId)
                .password("x").realName("試験 利用者").role(role).status(1).build();
        user.setId(userId);
        List<SimpleGrantedAuthority> authorities = List.of(new SimpleGrantedAuthority("ROLE_" + role));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new LoginUser(user, authorities, "default"), "n/a", authorities));
    }

    private long id(String sql) {
        return jdbc.queryForObject(sql, Long.class);
    }
}
