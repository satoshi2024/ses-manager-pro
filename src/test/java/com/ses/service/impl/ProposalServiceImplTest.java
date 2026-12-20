package com.ses.service.impl;

import com.ses.entity.Proposal;
import com.ses.entity.ProposalHistory;
import com.ses.entity.Project;
import com.ses.entity.Contract;
import com.ses.common.exception.BusinessException;
import com.ses.mapper.ProposalMapper;
import com.ses.mapper.ProposalHistoryMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.mapper.ContractMapper;
import com.ses.service.EngineerStatusService;
import com.ses.common.util.SecurityUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
@org.springframework.test.context.jdbc.Sql(scripts = "/sql/engineer-schema-h2.sql")
@com.ses.test.EnableDefaultTenantTestContext
public class ProposalServiceImplTest {

    @Autowired
    private ProposalServiceImpl proposalService;

    @Autowired
    private ProposalMapper proposalMapper;

    @Autowired
    private ProposalHistoryMapper proposalHistoryMapper;

    @Autowired
    private ProjectMapper projectMapper;

    @Autowired
    private ContractMapper contractMapper;

    @Autowired
    private com.ses.mapper.EngineerMapper engineerMapper;

    @Autowired
    private com.ses.mapper.CustomerMapper customerMapper;

    @MockitoBean
    private EngineerStatusService engineerStatusService;

    @MockitoBean
    private com.ses.service.security.DataScopeService dataScopeService;

    private Long seedEngineer(Long engineerId) {
        if (engineerMapper.selectById(engineerId) == null) {
            com.ses.entity.Engineer e = new com.ses.entity.Engineer();
            e.setId(engineerId);
            e.setFullName("テスト要員" + engineerId);
            e.setTenantId("default");
            e.setLegalEntityId(1L);
            engineerMapper.insert(e);
        }
        return engineerId;
    }

    private Long seedProject(Long customerId) {
        if (customerMapper.selectById(customerId) == null) {
            com.ses.entity.Customer c = new com.ses.entity.Customer();
            c.setId(customerId);
            c.setCompanyName("テスト顧客" + customerId);
            c.setTenantId("default");
            c.setLegalEntityId(1L);
            customerMapper.insert(c);
        }
        Project prj = new Project();
        prj.setProjectName("テスト案件");
        prj.setCustomerId(customerId);
        prj.setLegalEntityId(1L);
        projectMapper.insert(prj);
        return prj.getId();
    }

    private MockedStatic<SecurityUtils> mockedSecurityUtils;

    @BeforeEach
    public void setUp() {
        mockedSecurityUtils = Mockito.mockStatic(SecurityUtils.class);
        mockedSecurityUtils.when(SecurityUtils::currentUserId).thenReturn(1L);
        mockedSecurityUtils.when(SecurityUtils::currentTenantId).thenReturn("default");
        mockedSecurityUtils.when(SecurityUtils::currentRole).thenReturn("管理者");
    }

    @AfterEach
    public void tearDown() {
        if (mockedSecurityUtils != null && !mockedSecurityUtils.isClosed()) {
            mockedSecurityUtils.close();
        }
    }

    @Test
    public void testChangeStatusAllowed() {
        Proposal p = new Proposal();
        p.setProjectId(1L);
        p.setEngineerId(1L);
        p.setStatus("書類選考中");
        p.setProposedUnitPrice(new java.math.BigDecimal(500000));
        proposalMapper.insert(p);

        proposalService.changeStatus(p.getId(), "一次面接");

        Proposal updated = proposalMapper.selectById(p.getId());
        assertEquals("一次面接", updated.getStatus());
        assertNull(updated.getClosedAt());

        var histories = proposalHistoryMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<ProposalHistory>()
                        .eq(ProposalHistory::getProposalId, p.getId())
        );
        assertEquals(1, histories.size());
        assertEquals("書類選考中", histories.get(0).getFromStatus());
        assertEquals("一次面接", histories.get(0).getToStatus());
        assertEquals(1L, histories.get(0).getChangedBy());
    }

    @Test
    public void testChangeStatusNotAllowed() {
        Proposal p = new Proposal();
        p.setProjectId(1L);
        p.setEngineerId(1L);
        p.setStatus("書類選考中");
        proposalMapper.insert(p);

        BusinessException exception = assertThrows(BusinessException.class, () -> {
            proposalService.changeStatus(p.getId(), "結果待ち");
        });

        assertTrue(exception.getMessage().contains("error.proposal.statusTransitionInvalid"));
    }

    @Test
    public void testChangeStatusToWon() {
        Long projectId = seedProject(3L);
        seedEngineer(1L);
        Proposal p = new Proposal();
        p.setProjectId(projectId);
        p.setEngineerId(1L);
        p.setStatus("結果待ち");
        p.setProposedUnitPrice(new java.math.BigDecimal(700000));
        proposalMapper.insert(p);

        proposalService.changeStatus(p.getId(), "成約");

        Proposal updated = proposalMapper.selectById(p.getId());
        assertEquals("成約", updated.getStatus());
        assertNotNull(updated.getClosedAt());

        // 成約により契約ドラフト(準備中)が自動生成されること
        Contract draft = contractMapper.selectOne(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<Contract>()
                        .eq(Contract::getProposalId, p.getId()));
        assertNotNull(draft, "契約ドラフトが生成されていること");
        assertEquals("準備中", draft.getStatus());
        assertEquals(projectId, draft.getProjectId());
        assertEquals(3L, draft.getCustomerId());
        assertEquals(0, new java.math.BigDecimal(700000).compareTo(draft.getSellingPrice()));
        assertNotNull(draft.getContractNo());

        // Cannot transition from terminal state
        assertThrows(BusinessException.class, () -> {
            proposalService.changeStatus(p.getId(), "一次面接");
        });
    }

    @Test
    public void testChangeStatusToWon_failsWhenProjectMissing() {
        Proposal p = new Proposal();
        p.setProjectId(9999L); // 存在しない案件
        p.setEngineerId(1L);
        p.setStatus("結果待ち");
        proposalMapper.insert(p);

        // 案件が解決できなければ BusinessException。changeStatus は @Transactional(rollbackFor=Exception)
        // のため、実運用では成約遷移ごとロールバックされる(本テストはテスト側トランザクション内の
        // read-your-writes のためステータス反転は観測せず、契約が未生成であることを確認する)。
        assertThrows(BusinessException.class, () -> proposalService.changeStatus(p.getId(), "成約"));

        long count = contractMapper.selectCount(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<Contract>()
                        .eq(Contract::getProposalId, p.getId()));
        assertEquals(0, count);
    }

    @Test
    public void testSave_LinksEngineerStatusToProposing() {
        Proposal p = new Proposal();
        p.setProjectId(1L);
        p.setEngineerId(7L);
        p.setProposedBy(99L);
        p.setProposedAt(LocalDateTime.now().minusDays(1));

        proposalService.save(p);

        Proposal saved = proposalMapper.selectById(p.getId());
        assertEquals("書類選考中", saved.getStatus());
        assertEquals(1L, saved.getProposedBy());
        assertNotNull(saved.getProposedAt());
        assertTrue(saved.getProposedAt().isAfter(LocalDateTime.now().minusMinutes(1)));

        // 提案作成時にBench要員を「提案中」へ連動させる呼び出しが行われること
        verify(engineerStatusService, times(1)).onProposalCreated(7L);
    }

    /** #724 AI-02: 画面から aiMatchScore=99 を送っても保存値は規則スコアになる。更新も同じ。 */
    @Test
    public void testSaveAndUpdate_AiMatchScoreIsRuleScoreNotClientValue() {
        Long engineerId = seedEngineer(724001L);
        com.ses.entity.Engineer engineer = engineerMapper.selectById(engineerId);
        engineer.setExpectedUnitPrice(new java.math.BigDecimal(800000));
        engineerMapper.updateById(engineer);
        Long projectId = seedProject(724002L);
        Project project = projectMapper.selectById(projectId);
        project.setUnitPriceMin(new java.math.BigDecimal(700000));
        project.setUnitPriceMax(new java.math.BigDecimal(900000));
        projectMapper.updateById(project);

        Proposal p = new Proposal();
        p.setProjectId(projectId);
        p.setEngineerId(engineerId);
        p.setAiMatchScore(new java.math.BigDecimal(99));
        proposalService.save(p);

        // 必須50 + 尚可20（スキル登録なし） + 単価20（範囲内） + 稼働日5（未登録） = 95
        Proposal saved = proposalMapper.selectById(p.getId());
        assertEquals(0, new java.math.BigDecimal(95).compareTo(saved.getAiMatchScore()));

        saved.setAiMatchScore(new java.math.BigDecimal(99));
        proposalService.updateById(saved);
        Proposal updated = proposalMapper.selectById(p.getId());
        assertEquals(0, new java.math.BigDecimal(95).compareTo(updated.getAiMatchScore()));

        // 提案後に要員の希望単価が変わっても、組が同じ更新では提案時点のスコアを保つ
        engineer.setExpectedUnitPrice(new java.math.BigDecimal(2000000));
        engineerMapper.updateById(engineer);
        updated.setAiMatchScore(new java.math.BigDecimal(99));
        proposalService.updateById(updated);
        assertEquals(0, new java.math.BigDecimal(95)
                .compareTo(proposalMapper.selectById(p.getId()).getAiMatchScore()));
    }

    @Test
    public void testSave_RejectsNonInitialStatus() {
        Proposal p = new Proposal();
        p.setProjectId(1L);
        p.setEngineerId(8L);
        p.setStatus("成約");

        BusinessException ex = assertThrows(BusinessException.class, () -> proposalService.save(p));

        assertEquals("error.proposal.statusTransitionInvalid", ex.getMessage());
        assertNull(p.getId());
        verify(engineerStatusService, never()).onProposalCreated(8L);
    }

    @Test
    public void testChangeStatusToLost() {
        Proposal p = new Proposal();
        p.setProjectId(1L);
        p.setEngineerId(1L);
        p.setStatus("一次面接");
        proposalMapper.insert(p);

        proposalService.changeStatus(p.getId(), "見送り");

        Proposal updated = proposalMapper.selectById(p.getId());
        assertEquals("見送り", updated.getStatus());
        assertNotNull(updated.getClosedAt());
        
        verify(engineerStatusService, times(1)).releaseIfIdle(1L);
    }

    @Test
    public void testFindActiveDuplicates() {
        com.ses.entity.Customer c = new com.ses.entity.Customer();
        c.setCompanyName("Test Customer");
        customerMapper.insert(c);
        Long customerId = c.getId();

        Long projectId = seedProject(customerId);
        
        com.ses.entity.Engineer e = new com.ses.entity.Engineer();
        e.setFullName("Test Engineer");
        engineerMapper.insert(e);
        Long engineerId = e.getId();

        Proposal p1 = new Proposal();
        p1.setProjectId(projectId);
        p1.setEngineerId(engineerId);
        p1.setStatus("書類選考中");
        proposalMapper.insert(p1);

        // Same engineer and customer -> duplicate found
        var duplicates = proposalService.findActiveDuplicates(engineerId, customerId, null);
        assertEquals(1, duplicates.size());
        assertEquals(p1.getId(), duplicates.get(0).getId());

        // Same engineer and customer, but excluded -> no duplicate
        duplicates = proposalService.findActiveDuplicates(engineerId, customerId, p1.getId());
        assertEquals(0, duplicates.size());

        // Different customer -> no duplicate
        duplicates = proposalService.findActiveDuplicates(engineerId, customerId + 1, null);
        assertEquals(0, duplicates.size());

        // Non-active status -> no duplicate
        proposalService.changeStatus(p1.getId(), "見送り");
        duplicates = proposalService.findActiveDuplicates(engineerId, customerId, null);
        assertEquals(0, duplicates.size());

        // Scope exclusion
        when(dataScopeService.isScoped()).thenReturn(true);
        doThrow(com.ses.common.exception.BusinessException.of(404, "error.scope.notFound")).when(dataScopeService).assertAllowedCustomer(customerId);
        assertThrows(com.ses.common.exception.BusinessException.class, () -> proposalService.findActiveDuplicates(engineerId, customerId, null));
    }
}
