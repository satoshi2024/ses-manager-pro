package com.ses.service.compliance;

import com.ses.dto.compliance.LimitationAssessmentDto;
import com.ses.entity.Contract;
import com.ses.entity.ContractComplianceProfile;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerDispatchEmployment;
import com.ses.entity.Workplace;
import com.ses.entity.WorkplaceLimitationNotice;
import com.ses.entity.WorkplaceUnit;
import com.ses.mapper.ContractComplianceProfileMapper;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.EngineerDispatchEmploymentMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.WorkplaceLimitationNoticeMapper;
import com.ses.mapper.WorkplaceMapper;
import com.ses.mapper.WorkplaceUnitMapper;
import com.ses.service.SystemConfigService;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;

/**
 * 抵触日の判定（#1025 HK-06）: 派遣先の通知・参考値・対象外・手入力との不一致。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LimitationDateServiceTest {

    @Mock
    private ContractMapper contractMapper;
    @Mock
    private ContractComplianceProfileMapper profileMapper;
    @Mock
    private WorkplaceMapper workplaceMapper;
    @Mock
    private WorkplaceUnitMapper workplaceUnitMapper;
    @Mock
    private WorkplaceLimitationNoticeMapper noticeMapper;
    @Mock
    private EngineerMapper engineerMapper;
    @Mock
    private EngineerDispatchEmploymentMapper dispatchEmploymentMapper;
    @Mock
    private SystemConfigService systemConfigService;
    @Mock
    private ComplianceTenantResolver tenantResolver;

    private LimitationDateService service;

    @BeforeAll
    static void initTableInfo() {
        for (Class<?> entity : List.of(Contract.class, ContractComplianceProfile.class,
                WorkplaceLimitationNotice.class, EngineerDispatchEmployment.class)) {
            if (com.baomidou.mybatisplus.core.metadata.TableInfoHelper.getTableInfo(entity) == null) {
                com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                        new org.apache.ibatis.builder.MapperBuilderAssistant(
                                new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""), entity);
            }
        }
    }

    @BeforeEach
    void setUp() {
        lenient().when(systemConfigService.getInt(anyString(), eq(36))).thenReturn(36);
        lenient().when(systemConfigService.getInt(anyString(), eq(3))).thenReturn(3);
        lenient().when(tenantResolver.currentTenantId()).thenReturn("default");
        lenient().when(noticeMapper.selectList(any())).thenReturn(List.of());
        lenient().when(dispatchEmploymentMapper.selectList(any())).thenReturn(List.of());
        service = new LimitationDateService(contractMapper, profileMapper, workplaceMapper,
                workplaceUnitMapper, noticeMapper, engineerMapper, dispatchEmploymentMapper,
                new LimitationDateCalculator(systemConfigService), tenantResolver);
    }

    private Contract contract(long id, long engineer, String type, String start, String end) {
        Contract contract = new Contract();
        contract.setId(id);
        contract.setEngineerId(engineer);
        contract.setCustomerId(1L);
        contract.setContractType(type);
        contract.setStatus("稼動中");
        contract.setStartDate(LocalDate.parse(start));
        contract.setEndDate(end == null ? null : LocalDate.parse(end));
        return contract;
    }

    private ContractComplianceProfile profile(long contractId, Long workplaceId, Long unitId) {
        ContractComplianceProfile profile = new ContractComplianceProfile();
        profile.setContractId(contractId);
        profile.setWorkplaceId(workplaceId);
        profile.setWorkplaceUnitId(unitId);
        return profile;
    }

    private void stubChain(List<Contract> contracts, List<ContractComplianceProfile> profiles) {
        lenient().when(contractMapper.selectListForTenant(any(), any())).thenReturn(contracts);
        lenient().when(profileMapper.selectList(any())).thenReturn(profiles);
        Workplace workplace = new Workplace();
        workplace.setId(100L);
        workplace.setCustomerId(1L);
        workplace.setOrganizationUnit("開発部");
        lenient().when(workplaceMapper.selectBatchIds(any())).thenReturn(List.of(workplace));
        lenient().when(workplaceMapper.selectById(100L)).thenReturn(workplace);
        WorkplaceUnit unit = new WorkplaceUnit();
        unit.setId(10L);
        unit.setWorkplaceId(100L);
        unit.setName("開発部");
        lenient().when(workplaceUnitMapper.selectBatchIds(any())).thenReturn(List.of(unit));
        lenient().when(workplaceUnitMapper.selectById(10L)).thenReturn(unit);
    }

    @Test
    void 通知が無ければ全要員からの参考値で通知があれば通知の日付で延長も反映する() {
        Contract a = contract(1, 100, "派遣", "2025-04-01", "2026-11-30");
        Contract b = contract(2, 200, "派遣", "2026-12-01", "2027-11-30");
        ContractComplianceProfile profileB = profile(2, 100L, 10L);
        stubChain(List.of(a, b), List.of(profile(1, 100L, 10L), profileB));

        // 受入れ基準: Bの事業所単位の参考値は2028-04-01
        LimitationAssessmentDto reference = service.assess(b, profileB);
        assertEquals(LocalDate.parse("2028-04-01"), reference.getWorkplaceDate());
        assertTrue(reference.isWorkplaceReference());
        assertEquals(LimitationDateService.SOURCE_REFERENCE, reference.getWorkplaceSource());
        assertEquals(LocalDate.parse("2029-12-01"), reference.getOrganizationDate());

        // 受入れ基準: 派遣先の通知が2028-10-01ならその日付が使われる
        WorkplaceLimitationNotice notice = new WorkplaceLimitationNotice();
        notice.setId(1L);
        notice.setWorkplaceId(100L);
        notice.setNoticeReceivedDate(LocalDate.parse("2026-12-01"));
        notice.setLimitationDate(LocalDate.parse("2028-10-01"));
        notice.setExtensionFlag(0);
        lenient().when(noticeMapper.selectList(any())).thenReturn(List.of(notice));
        LimitationAssessmentDto noticed = service.assess(b, profileB);
        assertEquals(LocalDate.parse("2028-10-01"), noticed.getWorkplaceDate());
        assertFalse(noticed.isWorkplaceReference());
        assertEquals(LimitationDateService.SOURCE_NOTICE, noticed.getWorkplaceSource());

        // 延長の通知を足すと延長後の日付になる
        WorkplaceLimitationNotice extension = new WorkplaceLimitationNotice();
        extension.setId(2L);
        extension.setWorkplaceId(100L);
        extension.setNoticeReceivedDate(LocalDate.parse("2028-09-01"));
        extension.setLimitationDate(LocalDate.parse("2029-10-01"));
        extension.setExtensionFlag(1);
        lenient().when(noticeMapper.selectList(any())).thenReturn(List.of(notice, extension));
        LimitationAssessmentDto extended = service.assess(b, profileB);
        assertEquals(LocalDate.parse("2029-10-01"), extended.getWorkplaceDate());
        assertTrue(extended.isWorkplaceNoticeExtension());
    }

    @Test
    void 無期雇用と60歳以上は自動で対象外になる() {
        Contract target = contract(2, 200, "派遣", "2026-12-01", "2027-11-30");
        ContractComplianceProfile profile = profile(2, 100L, 10L);
        stubChain(List.of(target), List.of(profile));

        EngineerDispatchEmployment indefinite = new EngineerDispatchEmployment();
        indefinite.setEngineerId(200L);
        indefinite.setEmploymentTermType(EngineerDispatchEmployment.TERM_INDEFINITE);
        indefinite.setValidFrom(LocalDate.parse("2026-04-01"));
        lenient().when(dispatchEmploymentMapper.selectList(any())).thenReturn(List.of(indefinite));
        LimitationAssessmentDto byIndefinite = service.assess(target, profile);
        assertTrue(byIndefinite.isExempt());
        assertEquals("INDEFINITE_EMPLOYMENT", byIndefinite.getExemptionType());
        assertEquals("無期雇用", byIndefinite.getExemptionLabel());

        lenient().when(dispatchEmploymentMapper.selectList(any())).thenReturn(List.of());
        Engineer engineer = new Engineer();
        engineer.setId(200L);
        engineer.setBirthDate(LocalDate.parse("1966-12-01"));
        lenient().when(engineerMapper.selectById(200L)).thenReturn(engineer);
        LimitationAssessmentDto byAge = service.assess(target, profile);
        assertTrue(byAge.isExempt(), "派遣開始日に60歳なら対象外");
        assertEquals("AGE_60_OR_OVER", byAge.getExemptionType());
    }

    @Test
    void 他の対象外は根拠が必須で手入力だけの無期は対象外にしない() {
        Contract target = contract(2, 200, "派遣", "2026-12-01", "2027-11-30");
        stubChain(List.of(target), List.of(profile(2, 100L, 10L)));

        ContractComplianceProfile noBasis = profile(2, 100L, 10L);
        noBasis.setLimitationExemptionType("FIXED_TERM_PROJECT");
        assertFalse(service.assess(target, noBasis).isExempt());

        ContractComplianceProfile withBasis = profile(2, 100L, 10L);
        withBasis.setLimitationExemptionType("FIXED_TERM_PROJECT");
        withBasis.setLimitationExemptionBasis("プロジェクト終了日を定めた契約書");
        LimitationAssessmentDto exempt = service.assess(target, withBasis);
        assertTrue(exempt.isExempt());
        assertEquals("期限の決まったプロジェクト", exempt.getExemptionLabel());

        ContractComplianceProfile manualIndefinite = profile(2, 100L, 10L);
        manualIndefinite.setLimitationExemptionType("INDEFINITE_EMPLOYMENT");
        manualIndefinite.setLimitationExemptionBasis("手入力");
        assertFalse(service.assess(target, manualIndefinite).isExempt(),
                "無期は雇用条件の登録から自動で決める");
    }

    @Test
    void 手入力が計算より遅ければ不一致で派遣終了が抵触日以後なら警告対象() {
        Contract target = contract(2, 200, "派遣", "2026-12-01", "2029-12-01");
        ContractComplianceProfile profile = profile(2, 100L, 10L);
        profile.setOrganizationLimitationDate(LocalDate.parse("2030-01-01"));
        profile.setWorkplaceLimitationDate(LocalDate.parse("2029-12-01"));
        stubChain(List.of(target), List.of(profile));

        LimitationAssessmentDto assessment = service.assess(target, profile);
        assertTrue(assessment.isOrganizationMismatch());
        assertFalse(assessment.isWorkplaceMismatch());
        assertTrue(assessment.isDispatchEndOnOrAfterLimitation(),
                "派遣終了2029-12-01は抵触日2029-12-01以後");

        profile.setOrganizationLimitationDate(LocalDate.parse("2029-12-01"));
        assertFalse(service.assess(target, profile).isOrganizationMismatch(),
                "計算した日付に直せば不一致は解消する");
    }

    @Test
    void profileの派遣期間を優先し準委任は数えない() {
        Contract quasi = contract(1, 200, "準委任", "2025-04-01", "2026-11-30");
        Contract target = contract(2, 200, "派遣", "2026-01-01", "2027-11-30");
        ContractComplianceProfile profile = profile(2, 100L, 10L);
        profile.setDispatchPeriodStart(LocalDate.parse("2026-12-01"));
        profile.setDispatchPeriodEnd(LocalDate.parse("2027-11-30"));
        stubChain(List.of(quasi, target), List.of(profile(1, 100L, 10L), profile));

        LimitationAssessmentDto assessment = service.assess(target, profile);
        assertEquals(LocalDate.parse("2029-12-01"), assessment.getOrganizationDate());
        assertEquals(List.of(2L), assessment.getOrganizationCountedContractIds());
    }
}
