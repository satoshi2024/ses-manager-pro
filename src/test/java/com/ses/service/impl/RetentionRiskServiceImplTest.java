package com.ses.service.impl;

import com.ses.dto.engineerfollowup.RetentionRiskDto;
import com.ses.entity.Contract;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerFollowup;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.EngineerFollowupMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.service.RetentionRiskService;
import com.ses.service.SystemConfigService;
import com.ses.test.EnableDefaultTenantTestContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 定着リスクスコア（長期Bench・低満足度・フォロー間隔超過の合成）の検証
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
@Sql("/sql/engineer-schema-h2.sql")
@EnableDefaultTenantTestContext
class RetentionRiskServiceImplTest {

    @Autowired
    private RetentionRiskService retentionRiskService;

    @Autowired
    private EngineerMapper engineerMapper;

    @Autowired
    private ContractMapper contractMapper;

    @Autowired
    private com.ses.mapper.CustomerMapper customerMapper;

    @Autowired
    private com.ses.mapper.ProjectMapper projectMapper;

    @Autowired
    private EngineerFollowupMapper engineerFollowupMapper;

    @Autowired
    private SystemConfigService systemConfigService;

    private Long insertEngineer(String status, LocalDate createdAt) {
        Engineer e = Engineer.builder().tenantId("default").fullName("要員").status(status).build();
        engineerMapper.insert(e);
        if (createdAt != null) {
            e.setCreatedAt(createdAt.atStartOfDay());
            engineerMapper.updateById(e);
        }
        return e.getId();
    }

    /**
     * 契約取得はownership SQL（契約・顧客・要員のtenant一致と、顧客が一致する案件の存在）を
     * 経るため、顧客と案件も同じtenantで用意する。戻り値は {customerId, projectId}。
     */
    private Long[] insertCustomerAndProject() {
        com.ses.entity.Customer customer = new com.ses.entity.Customer();
        customer.setTenantId("default");
        customer.setCompanyName("定着リスク検証顧客");
        customerMapper.insert(customer);
        com.ses.entity.Project project = new com.ses.entity.Project();
        project.setCustomerId(customer.getId());
        project.setProjectName("定着リスク検証案件");
        projectMapper.insert(project);
        return new Long[]{customer.getId(), project.getId()};
    }

    private void insertContract(Long engineerId, LocalDate endDate) {
        Contract c = new Contract();
        Long[] customerAndProject = insertCustomerAndProject();
        c.setTenantId("default");
        c.setCustomerId(customerAndProject[0]);
        c.setProjectId(customerAndProject[1]);
        c.setEngineerId(engineerId);
        c.setEndDate(endDate);
        c.setStatus("終了");
        contractMapper.insert(c);
    }

    private void insertFollowup(Long engineerId, LocalDate followupDate, Integer satisfaction) {
        EngineerFollowup f = EngineerFollowup.builder()
                .engineerId(engineerId)
                .followupType("1on1")
                .followupDate(followupDate)
                .satisfaction(satisfaction)
                .build();
        engineerFollowupMapper.insert(f);
    }

    @Test
    void 稼働中でフォローも十分ならリスクは低い() {
        Long engineerId = insertEngineer("稼動中", LocalDate.now());
        insertFollowup(engineerId, LocalDate.now(), 5);

        RetentionRiskDto dto = retentionRiskService.score(engineerId);

        assertFalse(dto.isHighRisk());
        assertEquals(0, dto.getScore());
    }

    @Test
    void 長期Benchと低満足度が重なると高リスクになる() {
        int benchWarnDays = systemConfigService.getInt("retention.risk.bench-warn-days", 30);
        Long engineerId = insertEngineer("Bench", LocalDate.now().minusDays(200));
        // 直近契約終了日を基準日数の3倍前とし、長期Bench判定(閾値の2倍以上)を確実にする
        insertContract(engineerId, LocalDate.now().minusDays((long) benchWarnDays * 3));
        insertFollowup(engineerId, LocalDate.now().minusDays(5), 1);

        RetentionRiskDto dto = retentionRiskService.score(engineerId);

        assertTrue(dto.getScore() >= 60, "score=" + dto.getScore());
        assertTrue(dto.isHighRisk());
        assertEquals(1, dto.getLastSatisfaction());
        assertTrue(dto.getBenchDays() >= benchWarnDays * 2L);
    }

    @Test
    void フォロー間隔超過のみでは閾値未満の加点にとどまる() {
        int intervalDays = systemConfigService.getInt("retention.risk.followup-interval-days", 30);
        Long engineerId = insertEngineer("稼動中", LocalDate.now().minusDays((long) intervalDays * 3));

        RetentionRiskDto dto = retentionRiskService.score(engineerId);

        // フォロー記録が無いため要員登録日を最終フォロー日として扱う→間隔超過分(30点)のみ加点
        assertEquals(30, dto.getScore());
        assertFalse(dto.isHighRisk());
    }

    @Test
    void 存在しない要員IDは例外になる() {
        assertTrue(org.junit.jupiter.api.Assertions.assertThrows(
                com.ses.common.exception.BusinessException.class,
                () -> retentionRiskService.score(999999L)).getMessage() != null);
    }

    /**
     * 要員一覧はページ内全要員のスコアを必要とするため一括算出を使う。
     * 1件ずつの {@code score()} と同じ結果になることを保証する（集計基準が分かれると一覧と詳細で値がずれる）。
     */
    @Test
    void scoreBatchは個別算出と同じスコアを返す() {
        int benchWarnDays = systemConfigService.getInt("retention.risk.bench-warn-days", 30);
        Long highRiskId = insertEngineer("Bench", LocalDate.now().minusDays(200));
        insertContract(highRiskId, LocalDate.now().minusDays((long) benchWarnDays * 3));
        insertFollowup(highRiskId, LocalDate.now().minusDays(5), 1);

        Long lowRiskId = insertEngineer("稼動中", LocalDate.now());
        insertFollowup(lowRiskId, LocalDate.now(), 5);

        java.util.Map<Long, RetentionRiskDto> batch =
                retentionRiskService.scoreBatch(java.util.List.of(highRiskId, lowRiskId));

        assertEquals(2, batch.size());
        assertEquals(retentionRiskService.score(highRiskId).getScore(), batch.get(highRiskId).getScore());
        assertEquals(retentionRiskService.score(lowRiskId).getScore(), batch.get(lowRiskId).getScore());
        assertTrue(batch.get(highRiskId).isHighRisk());
        assertFalse(batch.get(lowRiskId).isHighRisk());
        assertEquals(retentionRiskService.score(highRiskId).getBenchDays(), batch.get(highRiskId).getBenchDays());
    }

    @Test
    void scoreBatchは空入力と存在しないIDを安全に扱う() {
        assertTrue(retentionRiskService.scoreBatch(java.util.List.of()).isEmpty());
        assertTrue(retentionRiskService.scoreBatch(null).isEmpty());
        assertTrue(retentionRiskService.scoreBatch(java.util.List.of(999999L)).isEmpty());
    }

    /** #1156: 準備中の先の契約で待機日数がマイナスにならず、加点理由も返る。未来日のフォローは無視する。 */
    @Test
    void 準備中契約は待機日数の基準にせず加点理由を返す() {
        Long engineerId = insertEngineer("Bench", LocalDate.now().minusDays(200));
        // 実際に働いた契約は90日前に終了。準備中の契約は終了日が2年先。
        insertContract(engineerId, LocalDate.now().minusDays(90));
        Contract preparing = new Contract();
        Long[] customerAndProject = insertCustomerAndProject();
        preparing.setTenantId("default");
        preparing.setCustomerId(customerAndProject[0]);
        preparing.setProjectId(customerAndProject[1]);
        preparing.setEngineerId(engineerId);
        preparing.setStartDate(LocalDate.now().plusDays(30));
        preparing.setEndDate(LocalDate.now().plusYears(2));
        preparing.setStatus("準備中");
        contractMapper.insert(preparing);
        insertFollowup(engineerId, LocalDate.now().minusDays(84), 1);
        // 未来日のフォロー（既存の不正データ）は満足度・最終フォロー日に使わない。
        insertFollowup(engineerId, LocalDate.now().plusYears(1), 5);

        RetentionRiskDto dto = retentionRiskService.score(engineerId);

        assertEquals(90L, dto.getBenchDays());
        assertEquals(1, dto.getLastSatisfaction());
        assertEquals(84L, dto.getDaysSinceLastFollowup());
        assertTrue(dto.isHighRisk(), "score=" + dto.getScore());
        assertTrue(dto.getReasons().stream().anyMatch(r -> "BENCH".equals(r.code()) && r.value() == 90L),
                "待機の加点理由: " + dto.getReasons());
        assertTrue(dto.getReasons().stream().anyMatch(r -> "SATISFACTION".equals(r.code()) && r.value() == 1L),
                "満足度の加点理由: " + dto.getReasons());
        assertTrue(dto.getReasons().stream().anyMatch(r -> "FOLLOWUP_GAP".equals(r.code()) && r.value() == 84L),
                "フォロー間隔の加点理由: " + dto.getReasons());
    }
}
