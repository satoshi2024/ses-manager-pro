package com.ses.service.compliance;

import com.ses.dto.compliance.ComplianceFinding;
import com.ses.dto.compliance.ContractComplianceDto;
import com.ses.dto.compliance.ContractTierDto;
import com.ses.entity.Contract;
import com.ses.entity.Engineer;
import com.ses.entity.Project;
import com.ses.mapper.BpPaymentMapper;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.service.SystemConfigService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LaborComplianceServiceImplTest {

    @Mock
    private ContractMapper contractMapper;
    @Mock
    private BpPaymentMapper bpPaymentMapper;
    @Mock
    private EngineerMapper engineerMapper;
    @Mock
    private ProjectMapper projectMapper;
    @Mock
    private SystemConfigService systemConfigService;
    @Mock
    private MessageSource messageSource;
    @Mock
    private com.ses.mapper.ComplianceFindingMapper complianceFindingMapper;

    @InjectMocks
    private LaborComplianceServiceImpl service;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        LocaleContextHolder.setLocale(Locale.JAPANESE);
        // ルールは既定で全て有効・段数上限は3
        lenient().when(systemConfigService.getString(anyString(), eq("true"))).thenReturn("true");
        lenient().when(systemConfigService.getInt(eq("compliance.max-tier"), eq(3))).thenReturn(3);
        lenient().when(messageSource.getMessage(any(), any(), anyString(), any(Locale.class)))
                .thenAnswer(inv -> inv.getArgument(2));
        lenient().when(complianceFindingMapper.selectList(any())).thenReturn(List.of());
    }

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
    }

    private Contract contract(Long id, String type) {
        Contract c = new Contract();
        c.setId(id);
        c.setContractType(type);
        return c;
    }

    @Test
    void check_段数超過なら該当する() {
        Contract c = contract(1L, "準委任");
        when(bpPaymentMapper.selectMaxLayerOrderByContractId(1L)).thenReturn(4);

        List<ComplianceFinding> findings = service.check(c);

        assertThat(findings).extracting(ComplianceFinding::getCode).contains("TIER_EXCEEDED");
    }

    @Test
    void check_段数が上限以内なら非該当() {
        Contract c = contract(1L, "準委任");
        when(bpPaymentMapper.selectMaxLayerOrderByContractId(1L)).thenReturn(3);

        List<ComplianceFinding> findings = service.check(c);

        assertThat(findings).extracting(ComplianceFinding::getCode).doesNotContain("TIER_EXCEEDED");
    }

    @Test
    void check_準委任で指揮命令フラグがtrueなら偽装請負兆候に該当する() {
        Contract c = contract(1L, "準委任");
        c.setDirectCommandFlag(true);
        when(bpPaymentMapper.selectMaxLayerOrderByContractId(1L)).thenReturn(0);

        List<ComplianceFinding> findings = service.check(c);

        assertThat(findings).extracting(ComplianceFinding::getCode).contains("DIRECT_COMMAND");
    }

    @Test
    void check_請負で指揮命令フラグがfalseなら非該当() {
        Contract c = contract(1L, "請負");
        c.setDirectCommandFlag(false);
        when(bpPaymentMapper.selectMaxLayerOrderByContractId(1L)).thenReturn(0);

        List<ComplianceFinding> findings = service.check(c);

        assertThat(findings).extracting(ComplianceFinding::getCode).doesNotContain("DIRECT_COMMAND");
    }

    @Test
    void check_派遣で階層が2以上なら二重派遣兆候に該当する() {
        Contract c = contract(1L, "派遣");
        when(bpPaymentMapper.selectMaxLayerOrderByContractId(1L)).thenReturn(2);

        List<ComplianceFinding> findings = service.check(c);

        assertThat(findings).extracting(ComplianceFinding::getCode).contains("DOUBLE_DISPATCH");
    }

    @Test
    void check_派遣で階層が1なら二重派遣は非該当() {
        Contract c = contract(1L, "派遣");
        when(bpPaymentMapper.selectMaxLayerOrderByContractId(1L)).thenReturn(1);

        List<ComplianceFinding> findings = service.check(c);

        assertThat(findings).extracting(ComplianceFinding::getCode).doesNotContain("DOUBLE_DISPATCH");
    }

    @Test
    void check_請負で精算時間が設定されていれば実態不整合に該当する() {
        Contract c = contract(1L, "請負");
        c.setSettlementHoursMin(new BigDecimal("140"));
        when(bpPaymentMapper.selectMaxLayerOrderByContractId(1L)).thenReturn(0);

        List<ComplianceFinding> findings = service.check(c);

        assertThat(findings).extracting(ComplianceFinding::getCode).contains("SETTLEMENT_MISMATCH");
    }

    @Test
    void check_ルールが設定で無効化されていれば該当しない() {
        Contract c = contract(1L, "準委任");
        when(bpPaymentMapper.selectMaxLayerOrderByContractId(1L)).thenReturn(4);
        when(systemConfigService.getString(eq("compliance.rule.tier-exceeded.enabled"), eq("true"))).thenReturn("false");

        List<ComplianceFinding> findings = service.check(c);

        assertThat(findings).extracting(ComplianceFinding::getCode).doesNotContain("TIER_EXCEEDED");
    }

    @Test
    void check_契約IDがnullなら空リストを返す() {
        Contract c = new Contract();

        List<ComplianceFinding> findings = service.check(c);

        assertThat(findings).isEmpty();
    }

    @Test
    void findCurrentRisks_該当契約のみ名前付きで返す() {
        Contract c1 = contract(1L, "派遣");
        c1.setContractNo("C-001");
        c1.setEngineerId(10L);
        c1.setProjectId(20L);
        Contract c2 = contract(2L, "準委任");
        c2.setContractNo("C-002");

        when(contractMapper.selectListForTenant(any(), any())).thenReturn(List.of(c1, c2));
        ContractTierDto tier1 = new ContractTierDto();
        tier1.setContractId(1L);
        tier1.setMaxLayer(2);
        when(bpPaymentMapper.selectMaxLayerOrderGroupedByContract()).thenReturn(List.of(tier1));

        Engineer engineer = new Engineer();
        engineer.setId(10L);
        engineer.setFullName("山田太郎");
        when(engineerMapper.selectBatchIds(List.of(10L))).thenReturn(List.of(engineer));

        Project project = new Project();
        project.setId(20L);
        project.setProjectName("案件A");
        when(projectMapper.selectBatchIds(List.of(20L))).thenReturn(List.of(project));

        List<ContractComplianceDto> risks = service.findCurrentRisks();

        assertThat(risks).hasSize(1);
        ContractComplianceDto dto = risks.get(0);
        assertThat(dto.getContractNo()).isEqualTo("C-001");
        assertThat(dto.getEngineerName()).isEqualTo("山田太郎");
        assertThat(dto.getProjectName()).isEqualTo("案件A");
        assertThat(dto.getFindings()).extracting(ComplianceFinding::getCode).contains("DOUBLE_DISPATCH");
    }

    /**
     * contract_type は NOT NULL ではないため、契約形態が未設定の契約が実在しうる。
     * List.of(...) は不変リストで contains(null) が NPE になるため、1件でも該当があると
     * 月次締めサマリ・リスク一覧・契約保存がまとめて500になっていた。
     */
    @Test
    void check_契約形態がnullでも例外にならない() {
        Contract c = contract(1L, null);
        c.setDirectCommandFlag(true);
        when(bpPaymentMapper.selectMaxLayerOrderByContractId(1L)).thenReturn(1);

        List<ComplianceFinding> findings = service.check(c);

        assertThat(findings).extracting(ComplianceFinding::getCode).doesNotContain("DIRECT_COMMAND");
    }

    @Test
    void findCurrentRisks_契約形態がnullの契約が混ざっても例外にならない() {
        // engineer_id / project_id は NOT NULL なので実データに合わせて必ず設定する
        Contract typed = contract(1L, "派遣");
        typed.setEngineerId(10L);
        typed.setProjectId(20L);
        Contract untyped = contract(2L, null);
        untyped.setEngineerId(11L);
        untyped.setProjectId(21L);
        untyped.setDirectCommandFlag(true);
        when(contractMapper.selectListForTenant(any(), any())).thenReturn(List.of(untyped, typed));
        ContractTierDto tier = new ContractTierDto();
        tier.setContractId(1L);
        tier.setMaxLayer(2);
        when(bpPaymentMapper.selectMaxLayerOrderGroupedByContract()).thenReturn(List.of(tier));
        Engineer e = new Engineer();
        e.setId(10L);
        e.setFullName("山田太郎");
        when(engineerMapper.selectBatchIds(any())).thenReturn(List.of(e));
        Project p = new Project();
        p.setId(20L);
        p.setProjectName("案件A");
        when(projectMapper.selectBatchIds(any())).thenReturn(List.of(p));

        List<ContractComplianceDto> risks = service.findCurrentRisks();

        // 契約形態nullの契約で落ちず、該当する派遣契約だけが返る
        assertThat(risks).hasSize(1);
        assertThat(risks.get(0).getContractId()).isEqualTo(1L);
    }

    /** #432: 英語表示では契約形態列も英語表示名になる（DB格納値「請負」をそのまま出さない）。 */
    @Test
    void findCurrentRisks_英語ロケールでは契約形態が英語表示名になる() {
        LocaleContextHolder.setLocale(Locale.ENGLISH);
        Contract c = contract(1L, "請負");
        c.setContractNo("C-001");
        c.setEngineerId(10L);
        c.setProjectId(20L);
        c.setSettlementHoursMin(new BigDecimal("140"));
        when(contractMapper.selectListForTenant(any(), any())).thenReturn(List.of(c));
        when(bpPaymentMapper.selectMaxLayerOrderGroupedByContract()).thenReturn(List.of());
        when(engineerMapper.selectBatchIds(any())).thenReturn(List.of());
        when(projectMapper.selectBatchIds(any())).thenReturn(List.of());
        when(messageSource.getMessage(eq("contract.contractType.contract"), any(), anyString(), eq(Locale.ENGLISH)))
                .thenReturn("Contract Work");

        List<ContractComplianceDto> risks = service.findCurrentRisks();

        assertThat(risks).hasSize(1);
        assertThat(risks.get(0).getContractType()).isEqualTo("Contract Work");
    }

    /** #432: 指摘メッセージの引数にも表示言語の契約形態表示名が渡る。 */
    @Test
    void check_英語ロケールでは指摘メッセージ引数が英語表示名になる() {
        LocaleContextHolder.setLocale(Locale.ENGLISH);
        Contract c = contract(1L, "請負");
        c.setDirectCommandFlag(true);
        when(bpPaymentMapper.selectMaxLayerOrderByContractId(1L)).thenReturn(0);
        when(messageSource.getMessage(eq("contract.contractType.contract"), any(), anyString(), eq(Locale.ENGLISH)))
                .thenReturn("Contract Work");
        org.mockito.ArgumentCaptor<Object[]> argsCaptor = org.mockito.ArgumentCaptor.forClass(Object[].class);
        when(messageSource.getMessage(eq("compliance.finding.directCommand"), argsCaptor.capture(),
                anyString(), eq(Locale.ENGLISH))).thenReturn("Contract type is Contract Work, but...");

        List<ComplianceFinding> findings = service.check(c);

        assertThat(findings).extracting(ComplianceFinding::getCode).contains("DIRECT_COMMAND");
        assertThat(argsCaptor.getValue()).containsExactly("Contract Work");
    }
    /** #431: 一覧の指摘に対応ステータスが付き、契約詳細（t_compliance_finding）と一致する。 */
    @Test
    void findCurrentRisks_永続化済みステータスを突き合わせる() {
        Contract c = contract(1L, "派遣");
        c.setContractNo("C-001");
        c.setEngineerId(10L);
        c.setProjectId(20L);
        when(contractMapper.selectListForTenant(any(), any())).thenReturn(List.of(c));
        ContractTierDto tier = new ContractTierDto();
        tier.setContractId(1L);
        tier.setMaxLayer(2);
        when(bpPaymentMapper.selectMaxLayerOrderGroupedByContract()).thenReturn(List.of(tier));
        when(engineerMapper.selectBatchIds(any())).thenReturn(List.of());
        when(projectMapper.selectBatchIds(any())).thenReturn(List.of());
        com.ses.entity.ComplianceFinding persisted = new com.ses.entity.ComplianceFinding();
        persisted.setContractId(1L);
        persisted.setCode("DOUBLE_DISPATCH");
        persisted.setConditionFingerprint("double-dispatch");
        persisted.setStatus("ACKNOWLEDGED");
        when(complianceFindingMapper.selectList(any())).thenReturn(List.of(persisted));

        List<ContractComplianceDto> risks = service.findCurrentRisks();

        assertThat(risks).hasSize(1);
        assertThat(risks.get(0).getFindings())
                .filteredOn(f -> "DOUBLE_DISPATCH".equals(f.getCode()))
                .extracting(ComplianceFinding::getStatus)
                .containsExactly("ACKNOWLEDGED");
    }

    /** #1079: 一覧は派遣の指摘（全rule）も出し、保存済みの対応ステータスを付ける。 */
    @Test
    void findCurrentRisks_派遣の指摘も一覧に出る() {
        Contract c = contract(1L, "派遣");
        c.setContractNo("C-001");
        c.setEngineerId(10L);
        c.setProjectId(20L);
        when(contractMapper.selectListForTenant(any(), any())).thenReturn(List.of(c));
        when(bpPaymentMapper.selectMaxLayerOrderGroupedByContract()).thenReturn(List.of());
        when(engineerMapper.selectBatchIds(any())).thenReturn(List.of());
        when(projectMapper.selectBatchIds(any())).thenReturn(List.of());

        ComplianceRuleEngine engine = org.mockito.Mockito.mock(ComplianceRuleEngine.class);
        ComplianceFinding dispatchFinding = new ComplianceFinding(
                "MISSING_WORKER_EMPLOYMENT", "WARNING", "派遣労働者の雇用条件が未登録です", 1L,
                "worker-employment", null);
        when(engine.evaluate(c)).thenReturn(List.of(dispatchFinding));
        org.springframework.test.util.ReflectionTestUtils.setField(service, "complianceRuleEngine", engine);

        com.ses.entity.ComplianceFinding persisted = new com.ses.entity.ComplianceFinding();
        persisted.setContractId(1L);
        persisted.setCode("MISSING_WORKER_EMPLOYMENT");
        persisted.setConditionFingerprint("worker-employment");
        persisted.setStatus("OPEN");
        when(complianceFindingMapper.selectList(any())).thenReturn(List.of(persisted));

        List<ContractComplianceDto> risks = service.findCurrentRisks();

        assertThat(risks).hasSize(1);
        assertThat(risks.get(0).getFindings())
                .extracting(ComplianceFinding::getCode)
                .containsExactly("MISSING_WORKER_EMPLOYMENT");
        assertThat(risks.get(0).getFindings().get(0).getStatus()).isEqualTo("OPEN");
        assertThat(risks.get(0).getFindings().get(0).getMessage()).isNotBlank();
    }

    @Test
    void findCurrentRisks_派遣先変更通知の項目名は管理者とHR以外へ伏せる() {
        Contract c = contract(1L, "派遣");
        c.setContractNo("C-001");
        c.setEngineerId(10L);
        c.setProjectId(20L);
        when(contractMapper.selectListForTenant(any(), any())).thenReturn(List.of(c));
        when(bpPaymentMapper.selectMaxLayerOrderGroupedByContract()).thenReturn(List.of());
        when(engineerMapper.selectBatchIds(any())).thenReturn(List.of());
        when(projectMapper.selectBatchIds(any())).thenReturn(List.of());

        ComplianceRuleEngine engine = org.mockito.Mockito.mock(ComplianceRuleEngine.class);
        when(engine.evaluate(c)).thenAnswer(inv -> List.of(new ComplianceFinding(
                ClientNoticeChangeRule.CODE, "warning",
                "派遣先へ通知した内容が変わりました（60歳以上の別）。派遣先通知書を作り直して交付してください",
                1L, "AGE_OVER_60", null)));
        org.springframework.test.util.ReflectionTestUtils.setField(service, "complianceRuleEngine", engine);

        com.ses.entity.ComplianceFinding persisted = new com.ses.entity.ComplianceFinding();
        persisted.setContractId(1L);
        persisted.setCode(ClientNoticeChangeRule.CODE);
        persisted.setConditionFingerprint("AGE_OVER_60");
        persisted.setStatus("OPEN");
        when(complianceFindingMapper.selectList(any())).thenReturn(List.of(persisted));

        try {
            com.ses.test.TenantTestSecurity.bindAs("default", "マネージャー");
            ComplianceFinding managerFinding = service.findCurrentRisks().get(0).getFindings().get(0);
            assertThat(managerFinding.getStatus()).isEqualTo("OPEN");
            assertThat(managerFinding.getConditionFingerprint()).isNull();
            assertThat(managerFinding.getMessage())
                    .isEqualTo("派遣先へ通知した内容が変わりました。派遣先通知書を作り直して交付してください")
                    .doesNotContain("60歳", "AGE_OVER_60");

            for (String role : List.of("管理者", "HR")) {
                com.ses.test.TenantTestSecurity.bindAs("default", role);
                ComplianceFinding fullFinding = service.findCurrentRisks().get(0).getFindings().get(0);
                assertThat(fullFinding.getStatus()).isEqualTo("OPEN");
                assertThat(fullFinding.getConditionFingerprint()).isEqualTo("AGE_OVER_60");
                assertThat(fullFinding.getMessage()).contains("60歳以上の別");
            }
        } finally {
            com.ses.test.TenantTestSecurity.clear();
        }
    }
}
