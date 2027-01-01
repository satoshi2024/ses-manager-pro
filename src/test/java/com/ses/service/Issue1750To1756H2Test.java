package com.ses.service;

import com.ses.common.exception.BusinessException;
import com.ses.controller.api.ContractApiController;
import com.ses.dto.contract.ContractStatusChangeRequest;
import com.ses.dto.contract.ContractStatusRequestDto;
import com.ses.entity.BpAvailability;
import com.ses.entity.Opportunity;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.approval.ApprovalEngineService;
import com.ses.service.approval.ApprovalViewService;
import com.ses.service.interview.InterviewService;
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

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #1750〜#1756 の管理者テストで見つかった不具合の回帰試験（実在データは使わない）。 */
@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:issue1750-test;DB_CLOSE_DELAY=0;DB_CLOSE_ON_EXIT=FALSE;MODE=MySQL")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Transactional
class Issue1750To1756H2Test {

    @Autowired JdbcTemplate jdbc;
    @Autowired ContractApiController contractController;
    @Autowired ContractStatusRequestQuery statusRequestQuery;
    @Autowired ApprovalEngineService approvalEngine;
    @Autowired ApprovalViewService approvalView;
    @Autowired ProposalService proposalService;
    @Autowired OpportunityService opportunityService;
    @Autowired BpCompanyService bpCompanyService;
    @Autowired BpAvailabilityService bpAvailabilityService;
    @Autowired InterviewService interviewService;
    @Autowired com.ses.controller.api.AutocompleteApiController autocompleteController;

    private long admin;
    private long engineer;
    private long customer;
    private long project;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        jdbc.update("INSERT INTO sys_user (tenant_id, username, password, real_name, role, status, deleted_flag) "
                + "VALUES ('default', 'issue1750-admin', 'x', '管理 太郎', '管理者', 1, 0)");
        admin = id("SELECT id FROM sys_user WHERE username = 'issue1750-admin'");
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                String.valueOf(admin), "n/a",
                List.of(new SimpleGrantedAuthority("ROLE_管理者"))));
        jdbc.update("INSERT INTO m_organization_unit (legal_entity_id, code, name, type, valid_from, status, deleted_flag) "
                + "VALUES (1, 'ISSUE-1750', '試験本部', '事業部', '2020-01-01', '有効', 0)");
        jdbc.update("INSERT INTO t_user_organization (user_id, organization_id, primary_flag, valid_from, deleted_flag) "
                + "VALUES (?, (SELECT MAX(id) FROM m_organization_unit), 1, '2020-01-01', 0)", admin);
        jdbc.update("INSERT INTO t_engineer (tenant_id, legal_entity_id, full_name, initial_name, employment_type, status, deleted_flag) "
                + "VALUES ('default', 1, '試験 花子', 'S.H', '正社員', 'Bench', 0)");
        engineer = id("SELECT MAX(id) FROM t_engineer");
        jdbc.update("INSERT INTO m_customer (tenant_id, legal_entity_id, company_name, deleted_flag) VALUES ('default', 1, '試験商事', 0)");
        customer = id("SELECT MAX(id) FROM m_customer");
        jdbc.update("INSERT INTO t_project (legal_entity_id, customer_id, project_name, status, deleted_flag) "
                + "VALUES (1, ?, '試験案件', '募集中', 0)", customer);
        project = id("SELECT MAX(id) FROM t_project");
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.clear();
    }

    // ------------------------------------------------------------ #1751

    @Test
    void 稼動開始の申請は受信箱の全体に出て契約にも承認待ちが出る() {
        insertRoute();
        long contract = insertContract("C-1751-1");

        contractController.changeStatus(contract, activate());

        List<?> all = approvalView.list("inbox-all", null, 1, 20, admin, "管理者",
                SecurityContextHolder.getContext().getAuthentication()).records();
        assertEquals(1, all.size(), "申請した1件が全体の受信箱に出る");
        ContractStatusRequestDto note = statusRequestQuery.latest(List.of(contract), "default").get(contract);
        assertEquals("in_review", note.approvalStatus());
        assertEquals("稼動中", note.requestedStatus());
        assertNotNull(note.requestId());
        assertEquals("AR-" + note.requestId(), note.requestNo());
    }

    @Test
    void 承認経路が無い時は受け付けずに理由を返す() {
        long contract = insertContract("C-1751-2");
        BusinessException error = assertThrows(BusinessException.class,
                () -> contractController.changeStatus(contract, activate()));
        assertEquals("error.approval.noRouteMatch", error.getMessageKey());
        assertTrue(statusRequestQuery.latest(List.of(contract), "default").isEmpty());
    }

    @Test
    void 契約を削除すると承認待ちの申請も取り下げる() {
        insertRoute();
        long contract = insertContract("C-1751-5");
        contractController.changeStatus(contract, activate());
        long request = statusRequestQuery.latest(List.of(contract), "default").get(contract).requestId();

        contractController.delete(contract);

        assertEquals("withdrawn", jdbc.queryForObject("SELECT status FROM t_approval_request WHERE id = ?", String.class, request));
        assertEquals(1, id("SELECT COUNT(*) FROM t_approval_action WHERE action = 'WITHDRAW' AND request_id = " + request));
        assertTrue(approvalView.list("inbox-all", null, 1, 20, admin, "管理者",
                SecurityContextHolder.getContext().getAuthentication()).records().isEmpty());
    }

    /** 管理者が1人だけの時は、申請者本人しか候補が居らず承認者が決まらない。 */
    @Test
    void 承認者が申請者本人しか居ない時も受け付けない() {
        insertRoute();
        jdbc.update("UPDATE sys_user SET status = 0 WHERE role = '管理者' AND id <> ?", admin);
        long contract = insertContract("C-1751-4");
        assertEquals("error.approval.approverUnresolved", assertThrows(BusinessException.class,
                () -> contractController.changeStatus(contract, activate())).getMessageKey());
        assertTrue(statusRequestQuery.latest(List.of(contract), "default").isEmpty());
    }

    @Test
    void 差し戻された申請が残る間は受け付けたことにしない() {
        insertRoute();
        long contract = insertContract("C-1751-3");
        contractController.changeStatus(contract, activate());
        long request = statusRequestQuery.latest(List.of(contract), "default").get(contract).requestId();
        jdbc.update("UPDATE t_approval_request SET status = 'returned' WHERE id = ?", request);

        BusinessException error = assertThrows(BusinessException.class,
                () -> contractController.changeStatus(contract, activate()));
        assertEquals(409, error.getCode());
        assertEquals("error.contract.requestReturned", error.getMessageKey());
    }

    // ------------------------------------------------------------ #1752

    @Test
    void 見込の商機を理由つきで失注にできる() {
        jdbc.update("INSERT INTO t_opportunity (legal_entity_id, customer_id, title, stage, version, deleted_flag) "
                + "VALUES (1, ?, '試験商機', '見込', 1, 0)", customer);
        long opportunity = id("SELECT MAX(id) FROM t_opportunity");
        assertEquals("error.opportunity.lostReasonRequired", assertThrows(BusinessException.class,
                () -> opportunityService.changeStage(opportunity, "失注", " ", 1)).getMessageKey());
        opportunityService.changeStage(opportunity, "失注", "予算の見送り", 1);
        Opportunity lost = opportunityService.getById(opportunity);
        assertEquals("失注", lost.getStage());
        assertEquals("予算の見送り", lost.getLostReason());
    }

    // ------------------------------------------------------------ #1753

    @Test
    void 見送りの提案だけを削除でき契約や面談が残る時は理由を返す() {
        long proposal = insertProposal("一次面接");
        assertProposalDeleteRefused(proposal, "error.proposal.deleteNotRejected");
        jdbc.update("UPDATE t_proposal SET status = '見送り' WHERE id = ?", proposal);

        long contract = insertContract("C-1753");
        jdbc.update("UPDATE t_contract SET proposal_id = ? WHERE id = ?", proposal, contract);
        assertProposalDeleteRefused(proposal, "error.proposal.deleteHasContracts");
        jdbc.update("UPDATE t_contract SET proposal_id = NULL WHERE id = ?", contract);

        long interview = insertInterview(proposal, "CANCELLED");
        assertProposalDeleteRefused(proposal, "error.proposal.deleteHasInterviews");
        interviewService.delete(interview, 0);

        proposalService.deleteClosed(proposal);
        assertNull(proposalService.getById(proposal));
        assertEquals(1, id("SELECT COUNT(*) FROM t_proposal WHERE id = " + proposal), "行は論理削除で残す");
    }

    @Test
    void 面談は取消済みだけを削除でき外部カレンダーの取消待ちの間は待つ() {
        long proposal = insertProposal("書類選考中");
        long confirmed = insertInterview(proposal, "CONFIRMED");
        assertEquals("error.interview.deleteNotCancelled", assertThrows(BusinessException.class,
                () -> interviewService.delete(confirmed, 0)).getMessageKey());

        long cancelled = insertInterview(proposal, "CANCELLED");
        jdbc.update("INSERT INTO t_calendar_sync_job (tenant_id, schedule_id, connection_id, calendar_sequence, action, status) "
                + "VALUES ('default', ?, 1, 1, 'CANCEL', 'PENDING')", cancelled);
        assertEquals("error.interview.deleteSyncPending", assertThrows(BusinessException.class,
                () -> interviewService.delete(cancelled, 0)).getMessageKey());
        jdbc.update("UPDATE t_calendar_sync_job SET status = 'DONE' WHERE schedule_id = ?", cancelled);
        assertEquals(409, assertThrows(BusinessException.class,
                () -> interviewService.delete(cancelled, 5)).getCode(), "古い画面からは消せない");

        interviewService.delete(cancelled, 0);
        assertEquals(404, assertThrows(BusinessException.class, () -> interviewService.detail(cancelled)).getCode());
        assertEquals(1, id("SELECT COUNT(*) FROM t_interview_history WHERE action = 'DELETED' AND schedule_id = " + cancelled));
    }

    @Test
    void BP会社は取引の記録が無い時だけ削除でき同じ名前で登録し直せる() {
        long company = insertBpCompany();
        jdbc.update("INSERT INTO t_bp_availability (tenant_id, legal_entity_id, initial_name, bp_company_id, status, deleted_flag) "
                + "VALUES ('default', 1, 'K.T', ?, '提案可能', 0)", company);
        BusinessException refused = assertThrows(BusinessException.class, () -> bpCompanyService.deleteUnreferenced(company));
        assertEquals("error.bpCompany.deleteHasReferences", refused.getMessageKey());
        assertEquals("外部要員在庫 1 件", refused.getArgs()[0]);

        jdbc.update("UPDATE t_bp_availability SET deleted_flag = 1 WHERE bp_company_id = ?", company);
        bpCompanyService.deleteUnreferenced(company);
        assertNull(bpCompanyService.getById(company));
        assertTrue(insertBpCompany() > company, "名称の一意制約に当たらない");
    }

    // ------------------------------------------------------------ #1754

    @Test
    void 進めすぎた提案を前の段階へ戻せるが成約へは飛ばせない() {
        long proposal = insertProposal("一次面接");
        proposalService.changeStatus(proposal, "書類選考中");
        assertEquals("書類選考中", proposalService.getById(proposal).getStatus());
        assertEquals("error.proposal.statusTransitionInvalid", assertThrows(BusinessException.class,
                () -> proposalService.changeStatus(proposal, "成約")).getMessageKey());
        assertEquals(1, id("SELECT COUNT(*) FROM t_proposal_history WHERE to_status = '書類選考中' AND proposal_id = " + proposal));
    }

    // ------------------------------------------------------------ #1755

    @Test
    void 外部要員を手で登録でき状態や法人は画面の値を使わない() {
        long company = insertBpCompany();
        BpAvailability input = new BpAvailability();
        input.setInitialName(" T.K ");
        input.setSkillsJson("[\"Java\"]");
        input.setUnitPrice(600000L);
        input.setBpCompanyId(company);
        input.setStatus("要員化済");
        input.setPromotedEngineerId(engineer);
        input.setLegalEntityId(999L);

        BpAvailability saved = bpAvailabilityService.getForCurrentTenant(
                bpAvailabilityService.createForCurrentTenant(input).getId());
        assertEquals("T.K", saved.getInitialName());
        assertEquals("提案可能", saved.getStatus());
        assertEquals("試験BP", saved.getBpCompany());
        assertEquals(1L, saved.getLegalEntityId());
        assertNull(saved.getPromotedEngineerId());

        input.setInitialName(" ");
        assertEquals("error.bpAvailability.nameRequired", assertThrows(BusinessException.class,
                () -> bpAvailabilityService.createForCurrentTenant(input)).getMessageKey());
        input.setInitialName("T.K");
        input.setBpCompanyId(999999L);
        assertEquals(404, assertThrows(BusinessException.class,
                () -> bpAvailabilityService.createForCurrentTenant(input)).getCode());
    }

    // ------------------------------------------------------------ #1756

    @Test
    void 法人の選択肢は発行法人プロフィールの正式名称を出す() {
        jdbc.update("INSERT INTO m_organization_unit (legal_entity_id, code, name, type, valid_from, status, deleted_flag) "
                + "VALUES (1756, 'ISSUE-1756', '本社', '法人', '2020-01-01', '有効', 0)");
        assertEquals("本社", legalEntityName());
        jdbc.update("INSERT INTO t_issuer_profile (legal_entity_id, legal_name) VALUES (1756, '株式会社試験')");
        assertEquals("株式会社試験", legalEntityName());
    }

    private String legalEntityName() {
        return autocompleteController.getLegalEntities().getData().stream()
                .filter(option -> Long.valueOf(1756L).equals(option.getId()))
                .map(com.ses.dto.common.OptionDto::getName).findFirst().orElse(null);
    }

    private void assertProposalDeleteRefused(long proposal, String key) {
        assertEquals(key, assertThrows(BusinessException.class,
                () -> proposalService.deleteClosed(proposal)).getMessageKey());
        assertFalse(proposalService.getById(proposal) == null);
    }

    private static ContractStatusChangeRequest activate() {
        ContractStatusChangeRequest request = new ContractStatusChangeRequest();
        request.setStatus("稼動中");
        return request;
    }

    private void insertRoute() {
        jdbc.update("INSERT INTO m_approval_route (tenant_id, request_type, valid_from) VALUES ('default', 'contract.activate', '2020-01-01')");
        jdbc.update("INSERT INTO m_approval_route_step (route_id, step_no, parallel_group, approver_type, approver_value) "
                + "VALUES ((SELECT MAX(id) FROM m_approval_route), 1, 1, 'ROLE', '管理者')");
        // 申請者本人は承認者にならないため、別の管理者を置く。
        jdbc.update("INSERT INTO sys_user (tenant_id, username, password, real_name, role, status, deleted_flag) "
                + "VALUES ('default', 'issue1750-approver', 'x', '承認 次郎', '管理者', 1, 0)");
    }

    private long insertContract(String no) {
        jdbc.update("INSERT INTO t_contract (tenant_id, legal_entity_id, contract_no, engineer_id, customer_id, project_id, contract_type, "
                + "start_date, end_date, selling_price, cost_price, status, version, deleted_flag) "
                + "VALUES ('default', 1, ?, ?, ?, ?, '準委任', '2026-12-01', '2027-11-30', 700000, 500000, '準備中', 0, 0)",
                no, engineer, customer, project);
        return id("SELECT MAX(id) FROM t_contract");
    }

    private long insertProposal(String status) {
        jdbc.update("INSERT INTO t_proposal (engineer_id, project_id, status, version, deleted_flag) VALUES (?, ?, ?, 0, 0)",
                engineer, project, status);
        return id("SELECT MAX(id) FROM t_proposal");
    }

    private long insertInterview(long proposal, String status) {
        jdbc.update("INSERT INTO t_interview_schedule (tenant_id, subject_type, subject_id, kind, round_no, start_at, end_at, "
                + "location_type, status, calendar_uid, calendar_sequence, version, deleted_flag) VALUES ('default', 'PROPOSAL', ?, "
                + "'CLIENT_MEETING', 1, '2027-02-01 10:00:00', '2027-02-01 11:00:00', 'ONSITE', ?, ?, 1, 0, 0)",
                proposal, status, "uid-" + System.nanoTime());
        return id("SELECT MAX(id) FROM t_interview_schedule");
    }

    private long insertBpCompany() {
        jdbc.update("INSERT INTO m_bp_company (tenant_id, legal_name, normalized_name, entity_type, status, version, deleted_flag) "
                + "VALUES (1, '試験BP', '試験bp', 'PROVISIONAL', 'ACTIVE', 1, 0)");
        return id("SELECT MAX(id) FROM m_bp_company");
    }

    private long id(String sql) {
        return jdbc.queryForObject(sql, Long.class);
    }
}
