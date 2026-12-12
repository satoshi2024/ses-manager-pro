package com.ses.mapper;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.dto.analytics.ContractDateRangeDto;
import com.ses.dto.analytics.EngineerCreatedAtDto;
import com.ses.dto.contract.ContractListDto;
import com.ses.entity.Contract;
import com.ses.entity.Engineer;
import com.ses.entity.Project;
import com.ses.mapper.ProjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Analytics集計用の軽量プロジェクションSQLをH2上で検証する（P8フォローアップ・提案9）。
 * 稼動率推移の集計が全カラムロードではなく専用SQLで正しく絞り込まれることを確認する。
 */
@SpringBootTest
@ActiveProfiles("test")
@Sql(scripts = "/sql/engineer-schema-h2.sql")
@Transactional
class AnalyticsProjectionMapperIntegrationTest {

    @BeforeEach
    void bindTenant() {
        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId("default");
        jdbcTemplate.update("INSERT INTO m_customer (id, tenant_id, company_name, deleted_flag, version) "
                + "VALUES (1, 'default', '分析テスト顧客', 0, 0)");
    }

    @AfterEach
    void clearTenant() {
        com.ses.service.accounting.AccountingTenantContextHolder.clear();
    }

    @Autowired
    private EngineerMapper engineerMapper;

    @Autowired
    private ContractMapper contractMapper;

    @Autowired
    private ProjectMapper projectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void selectCreatedAtOnly_論理削除フラグ付きで全件返す() {
        // 本プロジェクションは論理削除行も deleted_flag 付きで返す（絞り込みは呼び出し側=
        // AnalyticsServiceImpl が担当し、対象期間に稼動していた削除済み要員を残すため）。
        Engineer active = new Engineer();
        active.setFullName("稼働太郎");
        active.setEmploymentType("正社員");
        active.setStatus("稼動中");
        engineerMapper.insert(active);

        Engineer deleted = new Engineer();
        deleted.setFullName("削除済み");
        deleted.setEmploymentType("正社員");
        deleted.setStatus("Bench");
        engineerMapper.insert(deleted);
        engineerMapper.deleteById(deleted.getId());

        // 他tenantの要員は母集団に入らない（ダッシュボードと揃える）。
        Engineer otherTenant = new Engineer();
        otherTenant.setTenantId("other-tenant");
        otherTenant.setFullName("他tenant要員");
        otherTenant.setEmploymentType("正社員");
        otherTenant.setStatus("稼動中");
        engineerMapper.insert(otherTenant);

        List<EngineerCreatedAtDto> result = engineerMapper.selectCreatedAtOnly("default");
        assertTrue(result.stream().noneMatch(e -> e.getId().equals(otherTenant.getId())));

        // 稼動中は deleted_flag=0 で返る。
        assertTrue(result.stream().anyMatch(e -> e.getId().equals(active.getId())
                && (e.getDeletedFlag() == null || e.getDeletedFlag() == 0)));
        // 論理削除済みも返るが deleted_flag=1 が付き、呼び出し側で除外できる。
        assertTrue(result.stream().anyMatch(e -> e.getId().equals(deleted.getId())
                && e.getDeletedFlag() != null && e.getDeletedFlag() == 1));
    }

    @Test
    void selectActiveDateRanges_共通基準の対象ステータスだけを判定列付きで返す() {
        Engineer engineer1 = tenantEngineer("分析要員1");
        Engineer engineer2 = tenantEngineer("分析要員2");
        Long projectId = tenantProject();
        Contract activeContract = new Contract();
        activeContract.setTenantId("default");
        activeContract.setEngineerId(engineer1.getId());
        activeContract.setProjectId(projectId);
        activeContract.setCustomerId(1L);
        activeContract.setStatus("稼動中");
        activeContract.setAutoRenew(1);
        activeContract.setRenewalDecision("RENEW");
        activeContract.setStartDate(LocalDate.of(2026, 1, 1));
        activeContract.setSellingPrice(java.math.BigDecimal.valueOf(80));
        activeContract.setCostPrice(java.math.BigDecimal.valueOf(60));
        contractMapper.insert(activeContract);

        Contract preparingContract = new Contract();
        preparingContract.setTenantId("default");
        preparingContract.setEngineerId(engineer2.getId());
        preparingContract.setProjectId(projectId);
        preparingContract.setCustomerId(1L);
        preparingContract.setStatus("準備中");
        preparingContract.setStartDate(LocalDate.of(2026, 1, 1));
        preparingContract.setSellingPrice(java.math.BigDecimal.valueOf(80));
        preparingContract.setCostPrice(java.math.BigDecimal.valueOf(60));
        contractMapper.insert(preparingContract);

        Contract cancelledContract = new Contract();
        cancelledContract.setTenantId("default");
        cancelledContract.setEngineerId(engineer2.getId());
        cancelledContract.setProjectId(projectId);
        cancelledContract.setCustomerId(1L);
        cancelledContract.setStatus("解約");
        cancelledContract.setStartDate(LocalDate.of(2026, 1, 1));
        cancelledContract.setSellingPrice(java.math.BigDecimal.valueOf(80));
        cancelledContract.setCostPrice(java.math.BigDecimal.valueOf(60));
        contractMapper.insert(cancelledContract);

        List<ContractDateRangeDto> result = contractMapper.selectActiveDateRanges();

        // #247: UtilizationCalcService の対象（稼動中/準備中/終了）に合わせ、準備中も返す。
        // 解約は対象外。稼働判定に必要な status/auto_renew/renewal_decision も射影する。
        assertEquals(2, result.size());
        ContractDateRangeDto active = result.stream()
                .filter(r -> engineer1.getId().equals(r.getEngineerId())).findFirst().orElseThrow();
        assertEquals("稼動中", active.getStatus());
        assertEquals(1, active.getAutoRenew());
        assertEquals("RENEW", active.getRenewalDecision());
        assertTrue(result.stream().anyMatch(r -> engineer2.getId().equals(r.getEngineerId())
                && "準備中".equals(r.getStatus())));
    }

    /**
     * 契約一覧の担当営業join(sys_user)が実DBで実行できることを検証する。
     * sys_user の氏名カラムは real_name であり、full_name を参照すると
     * 「Unknown column」でランタイムエラーになる。単体テストは本SQLをモックするため
     * 素のSQLで結合先カラム名の誤りを検出できるのはH2実行の本テストのみ。
     */
    @Test
    void selectPageWithNames_担当営業joinが実行でき営業名を取得できる() {
        Engineer engineer = tenantEngineer("営業join要員");
        Long projectId = tenantProject();
        Contract contract = new Contract();
        contract.setTenantId("default");
        contract.setEngineerId(engineer.getId());
        contract.setProjectId(projectId);
        contract.setCustomerId(1L);
        contract.setSalesUserId(1L); // engineer-schema-h2.sql が seed する admin(id=1)
        contract.setStatus("稼動中");
        contract.setStartDate(LocalDate.of(2026, 1, 1));
        contract.setSellingPrice(java.math.BigDecimal.valueOf(80));
        contract.setCostPrice(java.math.BigDecimal.valueOf(60));
        contractMapper.insert(contract);

        Page<ContractListDto> page = contractMapper.selectPageWithNames(
                new Page<>(1, 10), null, null, null, null, null, null, null, null, null, null, null, null);

        assertTrue(page.getRecords().stream().anyMatch(r -> r.getId().equals(contract.getId())));
        ContractListDto row = page.getRecords().stream()
                .filter(r -> r.getId().equals(contract.getId())).findFirst().orElseThrow();
        assertEquals(1L, row.getSalesUserId());
        assertNotNull(row.getSalesUserName(), "担当営業名が取得できること");

        // salesUserId 絞り込みが機能すること
        Page<ContractListDto> filtered = contractMapper.selectPageWithNames(
                new Page<>(1, 10), null, null, null, null, null, null, null, 1L, null, null, null, null);
        assertTrue(filtered.getRecords().stream().allMatch(r -> Long.valueOf(1L).equals(r.getSalesUserId())));
    }

    private Engineer tenantEngineer(String name) {
        Engineer engineer = new Engineer();
        engineer.setTenantId("default");
        engineer.setFullName(name);
        engineer.setEmploymentType("正社員");
        engineer.setStatus("稼動中");
        engineerMapper.insert(engineer);
        return engineer;
    }

    private Long tenantProject() {
        Project project = new Project();
        project.setCustomerId(1L);
        project.setProjectName("分析案件-" + System.nanoTime());
        project.setStatus("募集中");
        projectMapper.insert(project);
        return project.getId();
    }

    /**
     * インセンティブ個別設定を NULL に更新すると「既定」に戻せることを検証する。
     * グローバルの update-strategy=not_null では NULL 更新が無視されるため、
     * Contract の該当3フィールドは updateStrategy=ALWAYS で上書きしている。
     * 本テストが無いと「既定に戻せない」不具合を検出できない。
     */
    @Test
    void 契約更新_インセンティブ個別設定をNULLで既定に戻せる() {
        Contract contract = new Contract();
        contract.setEngineerId(1L);
        contract.setProjectId(1L);
        contract.setCustomerId(1L);
        contract.setSalesUserId(1L);
        contract.setCommissionBaseType("売上");
        contract.setCommissionRate(new java.math.BigDecimal("8.00"));
        contract.setStatus("稼動中");
        contract.setStartDate(LocalDate.of(2026, 1, 1));
        contract.setSellingPrice(java.math.BigDecimal.valueOf(80));
        contract.setCostPrice(java.math.BigDecimal.valueOf(60));
        contractMapper.insert(contract);

        // 個別設定を「既定に戻す」= NULL 更新
        Contract update = new Contract();
        update.setId(contract.getId());
        update.setSalesUserId(null);
        update.setCommissionBaseType(null);
        update.setCommissionRate(null);
        contractMapper.updateById(update);

        Contract reloaded = contractMapper.selectById(contract.getId());
        org.junit.jupiter.api.Assertions.assertNull(reloaded.getCommissionBaseType(), "基準がNULLに戻ること");
        org.junit.jupiter.api.Assertions.assertNull(reloaded.getCommissionRate(), "率がNULLに戻ること");
        org.junit.jupiter.api.Assertions.assertNull(reloaded.getSalesUserId(), "担当営業がNULLに戻ること");
    }

    /**
     * F4: 編集で終了日・精算幅・端数ルールを NULL 更新できることを検証する。
     * これらは updateStrategy=ALWAYS のため、グローバル not_null 戦略を上書きして NULL を反映する
     * (特に終了日の「無期限に戻す」が可能であること)。
     */
    @Test
    void 契約更新_終了日と精算幅と端数ルールをNULLでクリアできる() {
        Contract contract = new Contract();
        contract.setEngineerId(1L);
        contract.setProjectId(1L);
        contract.setCustomerId(1L);
        contract.setStatus("稼動中");
        contract.setStartDate(LocalDate.of(2026, 1, 1));
        contract.setEndDate(LocalDate.of(2026, 12, 31));
        contract.setSettlementHoursMin(java.math.BigDecimal.valueOf(140));
        contract.setSettlementHoursMax(java.math.BigDecimal.valueOf(180));
        contract.setFractionRule("切り捨て");
        contract.setSellingPrice(java.math.BigDecimal.valueOf(80));
        contract.setCostPrice(java.math.BigDecimal.valueOf(60));
        contractMapper.insert(contract);

        Contract update = new Contract();
        update.setId(contract.getId());
        update.setEndDate(null);
        update.setSettlementHoursMin(null);
        update.setSettlementHoursMax(null);
        update.setFractionRule(null);
        contractMapper.updateById(update);

        Contract reloaded = contractMapper.selectById(contract.getId());
        org.junit.jupiter.api.Assertions.assertNull(reloaded.getEndDate(), "終了日がNULL(無期限)に戻ること");
        org.junit.jupiter.api.Assertions.assertNull(reloaded.getSettlementHoursMin(), "精算下限がNULLに戻ること");
        org.junit.jupiter.api.Assertions.assertNull(reloaded.getSettlementHoursMax(), "精算上限がNULLに戻ること");
        org.junit.jupiter.api.Assertions.assertNull(reloaded.getFractionRule(), "端数ルールがNULLに戻ること");
    }
}
