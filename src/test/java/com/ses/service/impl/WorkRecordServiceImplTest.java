package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.dto.WorkRecordGridDto;
import com.ses.entity.BpPayment;
import com.ses.entity.Contract;
import com.ses.entity.WorkRecord;
import com.ses.entity.Engineer;
import com.ses.entity.WorkRecordDaily;
import com.ses.mapper.BpPaymentMapper;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.InvoiceItemMapper;
import com.ses.mapper.WorkRecordMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;
import org.mockito.ArgumentMatchers;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class WorkRecordServiceImplTest {

    @Mock
    private WorkRecordMapper workRecordMapper;

    @Mock
    private ContractMapper contractMapper;

    @Mock
    private BpPaymentMapper bpPaymentMapper;

    @Mock
    private InvoiceItemMapper invoiceItemMapper;

    @Mock
    private com.ses.service.NotificationService notificationService;

    @Mock
    private com.ses.mapper.WorkRecordDailyMapper workRecordDailyMapper;

    @Mock
    private com.ses.service.MonthlyClosingService monthlyClosingService;

    @Mock
    private com.ses.mapper.EngineerAccountLinkMapper engineerAccountLinkMapper;

    @Mock
    private com.ses.mapper.EngineerMapper engineerMapper;

    @Mock
    private com.ses.mapper.UserOrganizationMapper userOrganizationMapper;

    @Mock
    private com.ses.mapper.EngineerAccountingHistoryMapper engineerAccountingHistoryMapper;

    @Mock
    private com.ses.service.security.OrganizationScopeService organizationScopeService;

    @Mock
    private com.ses.service.security.DataScopeService dataScopeService;

    @Mock
    private com.ses.service.AuditLogService auditLogService;

    @InjectMocks
    private WorkRecordServiceImpl workRecordService;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        // ServiceImpl の baseMapper フィールドを手動で注入
        ReflectionTestUtils.setField(workRecordService, "baseMapper", workRecordMapper);
        // InjectMocksはコンストラクタ注入を選ぶため、任意依存のfieldへはmockが入らない。
        // 確定解除（#1111）は監査必須で auditLogService が無いとfail-closedになるため明示注入する。
        ReflectionTestUtils.setField(workRecordService, "auditLogService", auditLogService);

        // tenant-aware SQLへ移行したサービスの既存fixtureを、旧モックの期待値から明示tenant付きへ橋渡しする。
        // 実際のMapper実装では各default委譲ではなく、tenant条件付きSQLが実行される。
        lenient().doAnswer(inv -> workRecordMapper.selectById(inv.getArgument(0)))
                .when(workRecordMapper).selectByIdForTenant(anyLong(), eq("default"));
        lenient().doAnswer(inv -> workRecordMapper.selectByIdForUpdate(inv.getArgument(0)))
                .when(workRecordMapper).selectByIdForUpdateForTenant(anyLong(), eq("default"));
        lenient().doAnswer(inv -> workRecordMapper.selectByContractIdAndMonthForUpdate(
                        inv.getArgument(0), inv.getArgument(1)))
                .when(workRecordMapper).selectByContractIdAndMonthForUpdateForTenant(
                        anyLong(), anyString(), eq("default"));
        lenient().doAnswer(inv -> workRecordMapper.selectWorkMonthById(inv.getArgument(0)))
                .when(workRecordMapper).selectWorkMonthByIdForTenant(anyLong(), eq("default"));
        lenient().doAnswer(inv -> workRecordMapper.selectByIdScoped(
                        inv.getArgument(0), inv.getArgument(1), inv.getArgument(2), inv.getArgument(3),
                        inv.getArgument(4), inv.getArgument(5)))
                .when(workRecordMapper).selectByIdScoped(anyLong(), any(LocalDate.class), anyBoolean(),
                        anyList(), anyList(), any(), eq("default"));
        lenient().doAnswer(inv -> workRecordMapper.selectMonthlyGrid(inv.getArgument(0), inv.getArgument(1)))
                .when(workRecordMapper).selectMonthlyGrid(anyString(), anyString(), eq("default"));
        lenient().doAnswer(inv -> workRecordMapper.selectMonthlyGridPage(
                        inv.getArgument(0), inv.getArgument(1), inv.getArgument(2), inv.getArgument(3), inv.getArgument(4)))
                .when(workRecordMapper).selectMonthlyGridPage(any(), anyString(), anyString(), any(), any(), eq("default"));
        lenient().doAnswer(inv -> workRecordMapper.selectMonthlyGridScoped(
                        inv.getArgument(0), inv.getArgument(1), inv.getArgument(2), inv.getArgument(3),
                        inv.getArgument(4), inv.getArgument(5), inv.getArgument(6)))
                .when(workRecordMapper).selectMonthlyGridScoped(anyString(), anyString(), any(LocalDate.class),
                        anyBoolean(), anyList(), anyList(), any(), eq("default"));
        lenient().doAnswer(inv -> workRecordMapper.selectMonthlyGridScopedPage(
                        inv.getArgument(0), inv.getArgument(1), inv.getArgument(2), inv.getArgument(3),
                        inv.getArgument(4), inv.getArgument(5), inv.getArgument(6), inv.getArgument(7), inv.getArgument(8),
                        inv.getArgument(9)))
                .when(workRecordMapper).selectMonthlyGridScopedPage(any(), anyString(), anyString(), any(LocalDate.class),
                        anyBoolean(), anyList(), anyList(), any(), any(), any(), eq("default"));
        lenient().doAnswer(inv -> workRecordMapper.selectPendingApprovalPage(
                        inv.getArgument(0), inv.getArgument(1), inv.getArgument(2)))
                .when(workRecordMapper).selectPendingApprovalPage(any(), anyString(), anyString(), eq("default"));
        lenient().doAnswer(inv -> workRecordMapper.selectOldestPendingUpdatedAt(
                        inv.getArgument(0), inv.getArgument(1)))
                .when(workRecordMapper).selectOldestPendingUpdatedAt(anyString(), anyString(), eq("default"));
        lenient().doAnswer(inv -> workRecordMapper.selectList(new QueryWrapper<WorkRecord>()))
                .when(workRecordMapper).selectByWorkMonthAndStatusesForTenant(anyString(), anyList(), eq("default"));
        lenient().doAnswer(inv -> workRecordMapper.selectEmploymentTypeByContractId(inv.getArgument(0)))
                .when(workRecordMapper).selectEmploymentTypeByContractIdForTenant(anyLong(), eq("default"));
        lenient().doAnswer(inv -> workRecordMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<WorkRecord>()))
                .when(workRecordMapper).updateToSubmittedForTenant(anyLong(),
                        org.mockito.ArgumentMatchers.<Integer>nullable(Integer.class), eq("default"));
        lenient().doAnswer(inv -> {
            com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<WorkRecord> wrapper =
                    new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<>();
            wrapper.set("status", "確定")
                    .set("organization_id", inv.getArgument(2))
                    .set("cost_center_id", inv.getArgument(3))
                    .set("accounting_dimension_frozen", 1);
            return workRecordMapper.update(null, wrapper);
        }).when(workRecordMapper).updateToConfirmedForTenant(anyLong(),
                org.mockito.ArgumentMatchers.<Integer>nullable(Integer.class),
                org.mockito.ArgumentMatchers.<Long>nullable(Long.class),
                org.mockito.ArgumentMatchers.<Long>nullable(Long.class), eq("default"));
        lenient().doAnswer(inv -> workRecordMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<WorkRecord>()))
                .when(workRecordMapper).updateToRejectedForTenant(anyLong(),
                        org.mockito.ArgumentMatchers.<Integer>nullable(Integer.class), any(), eq("default"));
        lenient().doAnswer(inv -> workRecordMapper.updateById((WorkRecord) inv.getArgument(0)))
                .when(workRecordMapper).updateByIdForTenant(any(WorkRecord.class), any(), eq("default"));
        lenient().doAnswer(inv -> workRecordMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<WorkRecord>()))
                .when(workRecordMapper).updateToInputForTenant(anyLong(),
                        org.mockito.ArgumentMatchers.<Integer>nullable(Integer.class), eq("default"));

        lenient().doAnswer(inv -> contractMapper.selectByIdForUpdate(inv.getArgument(0)))
                .when(contractMapper).selectByIdForUpdateForTenant(anyLong(), eq("default"));
        lenient().doAnswer(inv -> contractMapper.selectById(inv.getArgument(0)))
                .when(contractMapper).selectByIdForTenant(anyLong(), eq("default"));
        lenient().doAnswer(inv -> contractMapper.selectOrganizationIdsByContractIds(inv.getArgument(0)))
                .when(contractMapper).selectOrganizationIdsByContractIds(anyList(), eq("default"));
        lenient().doAnswer(inv -> engineerMapper.selectById(inv.getArgument(0)))
                .when(engineerMapper).selectByIdForTenant(anyLong(), eq("default"));
        lenient().doAnswer(inv -> userOrganizationMapper.selectPrimaryOrganizationId(
                        inv.getArgument(1), inv.getArgument(2)))
                .when(userOrganizationMapper).selectPrimaryOrganizationIdByTenant(
                        eq("default"), anyLong(), any(LocalDate.class));
        lenient().doAnswer(inv -> engineerAccountLinkMapper.selectByEngineerId(inv.getArgument(0)))
                .when(engineerAccountLinkMapper).selectByEngineerIdAndTenant(anyLong(), eq("default"));
    }

    @org.junit.jupiter.api.AfterEach
    void clearTenantContext() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void approve_組織と原価部門がNULLでも凍結フラグを保存する() {
        WorkRecord record = new WorkRecord();
        record.setId(77L);
        record.setContractId(88L);
        record.setWorkMonth("2026-06");
        record.setStatus("提出済");
        Contract contract = new Contract();
        contract.setId(88L);
        contract.setEngineerId(99L);

        ReflectionTestUtils.setField(workRecordService, "engineerMapper", engineerMapper);
        when(workRecordMapper.selectById(77L)).thenReturn(record);
        when(workRecordMapper.selectByIdForUpdate(77L)).thenReturn(record);
        when(contractMapper.selectByIdForUpdate(88L)).thenReturn(contract);
        when(engineerMapper.selectById(99L)).thenReturn(null);
        when(workRecordMapper.update(isNull(), any())).thenReturn(1);
        when(workRecordMapper.selectEmploymentTypeByContractId(88L)).thenReturn(null);

        workRecordService.approve(77L);

        assertThat(record.getAccountingDimensionFrozen()).isEqualTo(1);
        assertThat(record.getOrganizationId()).isNull();
        assertThat(record.getCostCenterId()).isNull();
        assertThat(record.getStatus()).isEqualTo("確定");
        verify(workRecordMapper).update(isNull(), argThat(wrapper -> wrapper.getSqlSet().contains("accounting_dimension_frozen")));
    }

    @Test
    void 過去月の遅延承認は要員異動後も履歴所属を凍結する() {
        WorkRecord record = new WorkRecord();
        record.setId(78L);
        record.setContractId(89L);
        record.setWorkMonth(java.time.YearMonth.now().minusMonths(1).toString());
        record.setStatus("提出済");
        Contract contract = new Contract();
        contract.setId(89L);
        contract.setEngineerId(99L);
        com.ses.entity.Engineer movedEngineer = new com.ses.entity.Engineer();
        movedEngineer.setId(99L);
        movedEngineer.setOrganizationId(2002L);
        com.ses.entity.EngineerAccountLink link = new com.ses.entity.EngineerAccountLink();
        link.setEngineerId(99L);
        link.setSysUserId(199L);

        ReflectionTestUtils.setField(workRecordService, "engineerMapper", engineerMapper);
        ReflectionTestUtils.setField(workRecordService, "userOrganizationMapper", userOrganizationMapper);
        when(workRecordMapper.selectById(78L)).thenReturn(record);
        when(workRecordMapper.selectByIdForUpdate(78L)).thenReturn(record);
        when(contractMapper.selectByIdForUpdate(89L)).thenReturn(contract);
        when(engineerMapper.selectById(99L)).thenReturn(movedEngineer);
        when(engineerAccountLinkMapper.selectByEngineerId(99L)).thenReturn(link);
        when(userOrganizationMapper.selectPrimaryOrganizationId(eq(199L), any(LocalDate.class))).thenReturn(1001L);
        when(workRecordMapper.update(isNull(), any())).thenReturn(1);
        when(workRecordMapper.selectEmploymentTypeByContractId(89L)).thenReturn(null);

        workRecordService.approve(78L);

        assertThat(record.getOrganizationId()).isEqualTo(1001L);
        assertThat(record.getOrganizationId()).isNotEqualTo(2002L);
        assertThat(record.getAccountingDimensionFrozen()).isEqualTo(1);
    }

    @Test
    void 連携の無い要員の過去月は要員会計履歴の帰属で凍結する() {
        // #681: 以前はアカウント連携しか見ず、連携の無い要員がNULLで凍結された
        WorkRecord record = new WorkRecord();
        record.setId(79L);
        record.setContractId(90L);
        record.setWorkMonth(java.time.YearMonth.now().minusMonths(2).toString());
        record.setStatus("提出済");
        Contract contract = new Contract();
        contract.setId(90L);
        contract.setEngineerId(99L);
        com.ses.entity.Engineer engineer = new com.ses.entity.Engineer();
        engineer.setId(99L);
        engineer.setOrganizationId(2002L); // 現在の所属（過去月へ使わない）
        com.ses.entity.EngineerAccountingHistory history = new com.ses.entity.EngineerAccountingHistory();
        history.setEngineerId(99L);
        history.setOrganizationId(1001L);
        history.setOrganizationHistoryStatus("KNOWN");
        history.setCostCenterId(55L);

        ReflectionTestUtils.setField(workRecordService, "engineerMapper", engineerMapper);
        ReflectionTestUtils.setField(workRecordService, "engineerAccountingHistoryMapper",
                engineerAccountingHistoryMapper);
        when(workRecordMapper.selectById(79L)).thenReturn(record);
        when(workRecordMapper.selectByIdForUpdate(79L)).thenReturn(record);
        when(contractMapper.selectByIdForUpdate(90L)).thenReturn(contract);
        when(engineerMapper.selectById(99L)).thenReturn(engineer);
        when(engineerAccountingHistoryMapper.selectAtOrInitial(eq(99L), any(LocalDate.class))).thenReturn(history);
        when(workRecordMapper.update(isNull(), any())).thenReturn(1);
        when(workRecordMapper.selectEmploymentTypeByContractId(90L)).thenReturn(null);

        workRecordService.approve(79L);

        assertThat(record.getOrganizationId()).isEqualTo(1001L);
        assertThat(record.getCostCenterId()).isEqualTo(55L);
        assertThat(record.getAccountingDimensionFrozen()).isEqualTo(1);
    }

    @Test
    void 当月の原価部門は履歴があっても契約を優先し無ければ要員履歴の順で補う() {
        // PR #693 review: 履歴行があるだけで契約単位の原価部門を要員の原価部門やNULLへ
        // 置き換えない。組織は#681どおり対象月の履歴を正とし、現在の所属へ広げない。
        WorkRecord contractWins = approveCurrentMonth(80L, 91L, 100L, 77L, 66L, 55L);
        assertThat(contractWins.getOrganizationId()).isEqualTo(1001L);
        assertThat(contractWins.getCostCenterId()).isEqualTo(77L);

        WorkRecord engineerNext = approveCurrentMonth(81L, 92L, 101L, null, 66L, 55L);
        assertThat(engineerNext.getOrganizationId()).isEqualTo(1001L);
        assertThat(engineerNext.getCostCenterId()).isEqualTo(66L);

        WorkRecord historyFills = approveCurrentMonth(82L, 93L, 102L, null, null, 55L);
        assertThat(historyFills.getOrganizationId()).isEqualTo(1001L);
        assertThat(historyFills.getCostCenterId()).isEqualTo(55L);
    }

    private WorkRecord approveCurrentMonth(Long recordId, Long contractId, Long engineerId,
                                           Long contractCost, Long engineerCost, Long historyCost) {
        WorkRecord record = new WorkRecord();
        record.setId(recordId);
        record.setContractId(contractId);
        record.setWorkMonth(java.time.YearMonth.now().toString());
        record.setStatus("提出済");
        Contract contract = new Contract();
        contract.setId(contractId);
        contract.setEngineerId(engineerId);
        contract.setCostCenterId(contractCost);
        com.ses.entity.Engineer engineer = new com.ses.entity.Engineer();
        engineer.setId(engineerId);
        engineer.setOrganizationId(2002L);
        engineer.setCostCenterId(engineerCost);
        com.ses.entity.EngineerAccountingHistory history = new com.ses.entity.EngineerAccountingHistory();
        history.setEngineerId(engineerId);
        history.setOrganizationId(1001L);
        history.setOrganizationHistoryStatus("KNOWN");
        history.setCostCenterId(historyCost);

        ReflectionTestUtils.setField(workRecordService, "engineerMapper", engineerMapper);
        ReflectionTestUtils.setField(workRecordService, "engineerAccountingHistoryMapper",
                engineerAccountingHistoryMapper);
        when(workRecordMapper.selectById(recordId)).thenReturn(record);
        when(workRecordMapper.selectByIdForUpdate(recordId)).thenReturn(record);
        when(contractMapper.selectByIdForUpdate(contractId)).thenReturn(contract);
        when(engineerMapper.selectById(engineerId)).thenReturn(engineer);
        when(engineerAccountingHistoryMapper.selectAtOrInitial(eq(engineerId), any(LocalDate.class))).thenReturn(history);
        when(workRecordMapper.update(isNull(), any())).thenReturn(1);
        when(workRecordMapper.selectEmploymentTypeByContractId(contractId)).thenReturn(null);

        workRecordService.approve(recordId);
        return record;
    }

    /**
     * 精算計算が正しく行われること
     */
    @Test
    void testSaveHours_正常に保存できる() {
        Long contractId = 1L;
        String workMonth = "2026-07";

        // まだ実績なし
        when(workRecordMapper.selectByContractIdAndMonthForUpdate(any(), anyString())).thenReturn(null);

        // 契約データを準備
        Contract contract = new Contract();
        contract.setId(contractId);
        contract.setSellingPrice(new BigDecimal("800000"));
        contract.setCostPrice(new BigDecimal("600000"));
        contract.setSettlementHoursMin(new BigDecimal("140"));
        contract.setSettlementHoursMax(new BigDecimal("180"));
        contract.setStartDate(LocalDate.of(2026, 7, 1));
        contract.setStatus("稼動中");
        when(contractMapper.selectByIdForUpdate(contractId)).thenReturn(contract);
        when(workRecordMapper.insert(any(WorkRecord.class))).thenReturn(1);

        // 実績150時間（範囲内）→ 基本料金のみ
        WorkRecord record = workRecordService.saveHours(contractId, workMonth, new BigDecimal("150"), "テスト");

        assertThat(record).isNotNull();
        assertThat(record.getBillingAmount()).isEqualByComparingTo("800000");
        assertThat(record.getPaymentAmount()).isEqualByComparingTo("600000");
        assertThat(record.getStatus()).isEqualTo("入力中");
    }

    @Test
    void assertAllowed_組織scope外の勤怠IDは拒否する() {
        when(workRecordMapper.selectWorkMonthById(99L)).thenReturn("2026-07");
        ReflectionTestUtils.setField(workRecordService, "organizationScopeService", organizationScopeService);
        when(organizationScopeService.hasFullAccess()).thenReturn(false);
        when(organizationScopeService.allowedOrganizationIds(any(LocalDate.class))).thenReturn(java.util.Set.of(20L));
        when(organizationScopeService.allowedDirectUserIds(any(LocalDate.class))).thenReturn(java.util.Set.of());
        when(workRecordMapper.selectByIdScoped(eq(99L), any(LocalDate.class), eq(false), anyList(), anyList(), isNull()))
                .thenReturn(null);

        assertThatThrownBy(() -> workRecordService.assertAllowed(99L))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void monthlyGrid_過去月は現在のDataScopeで二重絞り込みしない() {
        LocalDate asOf = LocalDate.of(2026, 1, 1);
        ReflectionTestUtils.setField(workRecordService, "organizationScopeService", organizationScopeService);
        ReflectionTestUtils.setField(workRecordService, "dataScopeService", dataScopeService);
        when(organizationScopeService.hasFullAccess()).thenReturn(false);
        when(organizationScopeService.allowedOrganizationIds(asOf)).thenReturn(java.util.Set.of(200L));
        when(organizationScopeService.allowedDirectUserIds(asOf)).thenReturn(java.util.Set.of());
        when(dataScopeService.isScoped()).thenReturn(true);
        when(dataScopeService.isSalesDataScoped()).thenReturn(false);
        when(workRecordMapper.selectMonthlyGridScoped("2026-01", "2026-01-31", asOf, false,
                java.util.List.of(200L), java.util.List.of(), null)).thenReturn(Collections.emptyList());

        assertThat(workRecordService.monthlyGrid("2026-01")).isEmpty();

        verify(dataScopeService, never()).allowedContractIds();
        verify(workRecordMapper).selectMonthlyGridScoped("2026-01", "2026-01-31", asOf, false,
                java.util.List.of(200L), java.util.List.of(), null);
    }

    @Test
    void assertAllowed_凍結済み過去月は現在DataScopeを二重適用しない() {
        LocalDate asOf = LocalDate.of(2026, 1, 1);
        when(workRecordMapper.selectWorkMonthById(99L)).thenReturn("2026-01");
        ReflectionTestUtils.setField(workRecordService, "organizationScopeService", organizationScopeService);
        ReflectionTestUtils.setField(workRecordService, "dataScopeService", dataScopeService);
        when(organizationScopeService.hasFullAccess()).thenReturn(false);
        when(organizationScopeService.allowedOrganizationIds(asOf)).thenReturn(java.util.Set.of(200L));
        when(organizationScopeService.allowedDirectUserIds(asOf)).thenReturn(java.util.Set.of());
        when(dataScopeService.isScoped()).thenReturn(true);
        when(dataScopeService.isSalesDataScoped()).thenReturn(false);
        when(workRecordMapper.selectByIdScoped(99L, asOf, false, java.util.List.of(200L), java.util.List.of(), null))
                .thenReturn(new WorkRecord());

        org.assertj.core.api.Assertions.assertThatCode(() -> workRecordService.assertAllowed(99L))
                .doesNotThrowAnyException();

        verify(dataScopeService, never()).allowedContractIds();
    }

    @Test
    void assertContractScope_過去月は現在の直属組織をフォールバックしない() {
        ReflectionTestUtils.setField(workRecordService, "organizationScopeService", organizationScopeService);
        ReflectionTestUtils.setField(workRecordService, "engineerMapper", engineerMapper);
        Contract contract = new Contract();
        contract.setId(1L);
        contract.setEngineerId(7L);

        when(organizationScopeService.hasFullAccess()).thenReturn(false);
        when(organizationScopeService.allowedOrganizationIds(LocalDate.of(2026, 7, 1)))
                .thenReturn(java.util.Set.of(20L));

        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                ReflectionTestUtils.invokeMethod(workRecordService, "assertContractScope", contract, "2026-07"))
                .isInstanceOf(BusinessException.class);
        verify(engineerMapper, never()).selectById(any());
    }

    @Test
    void assertContractScope_直属組織がscope外なら通常のaccountLinkへフォールバックしない() {
        ReflectionTestUtils.setField(workRecordService, "organizationScopeService", organizationScopeService);
        ReflectionTestUtils.setField(workRecordService, "engineerMapper", engineerMapper);
        ReflectionTestUtils.setField(workRecordService, "engineerAccountLinkMapper", engineerAccountLinkMapper);
        Contract contract = new Contract();
        contract.setId(1L);
        contract.setEngineerId(7L);
        Engineer engineer = new Engineer();
        engineer.setId(7L);
        engineer.setOrganizationId(30L);
        com.ses.entity.EngineerAccountLink link = new com.ses.entity.EngineerAccountLink();
        link.setEngineerId(7L);
        link.setSysUserId(77L);

        when(organizationScopeService.hasFullAccess()).thenReturn(false);
        when(organizationScopeService.allowedOrganizationIds(LocalDate.of(2026, 7, 1)))
                .thenReturn(java.util.Set.of(20L));
        when(organizationScopeService.allowedDirectUserIds(LocalDate.of(2026, 7, 1)))
                .thenReturn(java.util.Set.of());
        when(engineerMapper.selectById(7L)).thenReturn(engineer);
        when(engineerAccountLinkMapper.selectByEngineerId(7L)).thenReturn(link);
        when(organizationScopeService.isAllowedUser(77L, LocalDate.of(2026, 7, 1))).thenReturn(true);

        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                ReflectionTestUtils.invokeMethod(workRecordService, "assertContractScope", contract, "2026-07"))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void saveHours_凍結組織Bの過去月を現在組織AのManagerは更新できない() {
        WorkRecord record = configureFrozenWorkRecordScope(100L);
        Engineer currentEngineer = new Engineer();
        currentEngineer.setId(7L);
        currentEngineer.setOrganizationId(100L);
        when(engineerMapper.selectById(7L)).thenReturn(currentEngineer);

        assertThatThrownBy(() -> workRecordService.saveHours(
                1L, "2026-06", new BigDecimal("150"), "越権更新"))
                .isInstanceOf(BusinessException.class);

        assertThat(record.getActualHours()).isNull();
        verify(engineerMapper, never()).selectById(7L);
        verify(workRecordMapper, never()).updateById(any(WorkRecord.class));
        verify(workRecordMapper, never()).insert(any(WorkRecord.class));
    }

    @Test
    void saveHours_凍結組織Bの過去月を組織BのManagerは更新できる() {
        WorkRecord record = configureFrozenWorkRecordScope(200L);
        when(invoiceItemMapper.selectActiveInvoiceNosByWorkRecordIds(anyList()))
                .thenReturn(Collections.emptyList());
        when(bpPaymentMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(workRecordMapper.selectEmploymentTypeByContractId(1L)).thenReturn(null);
        when(workRecordMapper.updateById(any(WorkRecord.class))).thenReturn(1);

        WorkRecord result = workRecordService.saveHours(
                1L, "2026-06", new BigDecimal("150"), "正当な更新", 0);

        assertThat(result).isSameAs(record);
        assertThat(record.getActualHours()).isEqualByComparingTo("150");
        verify(engineerMapper, never()).selectById(7L);
        verify(workRecordMapper).updateById(record);
    }

    @Test
    void saveDaily_凍結組織Bの過去月を現在組織AのManagerは更新できない() {
        configureFrozenWorkRecordScope(100L);
        Engineer currentEngineer = new Engineer();
        currentEngineer.setId(7L);
        currentEngineer.setOrganizationId(100L);
        when(engineerMapper.selectById(7L)).thenReturn(currentEngineer);
        WorkRecordDaily daily = validDaily("2026-06-15");

        assertThatThrownBy(() -> workRecordService.saveDaily(1L, "2026-06", daily))
                .isInstanceOf(BusinessException.class);

        verify(workRecordDailyMapper, never()).insert(any(WorkRecordDaily.class));
        verify(workRecordDailyMapper, never()).updateById(any(WorkRecordDaily.class));
        verify(engineerMapper, never()).selectById(7L);
        verify(workRecordMapper, never()).updateById(any(WorkRecord.class));
    }

    @Test
    void saveDaily_凍結組織Bの過去月を組織BのManagerは更新できる() {
        WorkRecord record = configureFrozenWorkRecordScope(200L);
        WorkRecordDaily daily = validDaily("2026-06-15");
        when(invoiceItemMapper.selectActiveInvoiceNosByWorkRecordIds(anyList()))
                .thenReturn(Collections.emptyList());
        when(bpPaymentMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(workRecordMapper.selectEmploymentTypeByContractId(1L)).thenReturn(null);
        when(workRecordMapper.selectWorkMonthById(10L)).thenReturn("2026-06");
        when(workRecordMapper.selectByIdScoped(eq(10L), eq(LocalDate.of(2026, 6, 1)), eq(false),
                anyList(), anyList(), isNull())).thenReturn(record);
        when(workRecordDailyMapper.selectOne(any())).thenReturn(null);
        when(workRecordDailyMapper.selectList(any())).thenReturn(Collections.singletonList(daily));
        when(workRecordMapper.updateById(any(WorkRecord.class))).thenReturn(1);

        WorkRecord result = workRecordService.saveDaily(1L, "2026-06", daily);

        assertThat(result).isSameAs(record);
        assertThat(daily.getWorkedHours()).isEqualByComparingTo("8");
        verify(engineerMapper, never()).selectById(7L);
        verify(workRecordDailyMapper).insert(daily);
        verify(workRecordMapper, atLeastOnce()).updateById(record);
    }

    @Test
    void saveHours_非凍結でも対象月履歴BをaccountLinkのAで上書きして更新できない() {
        WorkRecord record = configureHistoricalWorkRecordScope(100L);
        stubWorkRecordWriteDependencies();

        assertThatThrownBy(() -> workRecordService.saveHours(
                1L, "2026-06", new BigDecimal("150"), "越権更新"))
                .isInstanceOf(BusinessException.class);

        assertThat(record.getActualHours()).isNull();
        verify(organizationScopeService, never()).isAllowedUser(77L, LocalDate.of(2026, 6, 1));
        verify(workRecordMapper, never()).updateById(any(WorkRecord.class));
    }

    @Test
    void saveHours_非凍結の対象月履歴Bを組織BのManagerは更新できる() {
        WorkRecord record = configureHistoricalWorkRecordScope(200L);
        stubWorkRecordWriteDependencies();

        WorkRecord result = workRecordService.saveHours(
                1L, "2026-06", new BigDecimal("150"), "正当な更新", 0);

        assertThat(result).isSameAs(record);
        verify(workRecordMapper).updateById(record);
    }

    @Test
    void saveDaily_非凍結でも対象月履歴BをaccountLinkのAで上書きして更新できない() {
        configureHistoricalWorkRecordScope(100L);
        stubWorkRecordWriteDependencies();

        assertThatThrownBy(() -> workRecordService.saveDaily(1L, "2026-06", validDaily("2026-06-15")))
                .isInstanceOf(BusinessException.class);

        verify(organizationScopeService, never()).isAllowedUser(77L, LocalDate.of(2026, 6, 1));
        verify(workRecordDailyMapper, never()).insert(any(WorkRecordDaily.class));
        verify(workRecordMapper, never()).updateById(any(WorkRecord.class));
    }

    @Test
    void saveDaily_非凍結の対象月履歴Bを組織BのManagerは更新できる() {
        WorkRecord record = configureHistoricalWorkRecordScope(200L);
        WorkRecordDaily daily = validDaily("2026-06-15");
        stubWorkRecordWriteDependencies();
        when(workRecordMapper.selectWorkMonthById(10L)).thenReturn("2026-06");
        when(workRecordMapper.selectByIdScoped(eq(10L), eq(LocalDate.of(2026, 6, 1)), eq(false),
                anyList(), anyList(), isNull())).thenReturn(record);
        when(workRecordDailyMapper.selectOne(any())).thenReturn(null);
        when(workRecordDailyMapper.selectList(any())).thenReturn(Collections.singletonList(daily));

        WorkRecord result = workRecordService.saveDaily(1L, "2026-06", daily);

        assertThat(result).isSameAs(record);
        verify(workRecordDailyMapper).insert(daily);
        verify(workRecordMapper, atLeastOnce()).updateById(record);
    }

    private WorkRecord configureFrozenWorkRecordScope(Long allowedOrganizationId) {
        ReflectionTestUtils.setField(workRecordService, "organizationScopeService", organizationScopeService);
        ReflectionTestUtils.setField(workRecordService, "dataScopeService", dataScopeService);
        ReflectionTestUtils.setField(workRecordService, "engineerMapper", engineerMapper);
        ReflectionTestUtils.setField(workRecordService, "engineerAccountingHistoryMapper", engineerAccountingHistoryMapper);
        when(dataScopeService.isSalesDataScoped()).thenReturn(false);
        when(organizationScopeService.hasFullAccess()).thenReturn(false);
        when(organizationScopeService.allowedOrganizationIds(LocalDate.of(2026, 6, 1)))
                .thenReturn(java.util.Set.of(allowedOrganizationId));
        when(organizationScopeService.allowedDirectUserIds(LocalDate.of(2026, 6, 1)))
                .thenReturn(java.util.Set.of());

        Contract contract = new Contract();
        contract.setId(1L);
        contract.setEngineerId(7L);
        contract.setSellingPrice(new BigDecimal("800000"));
        contract.setCostPrice(new BigDecimal("600000"));
        contract.setSettlementHoursMin(new BigDecimal("140"));
        contract.setSettlementHoursMax(new BigDecimal("180"));
        contract.setStartDate(LocalDate.of(2026, 1, 1));
        contract.setStatus("稼動中");
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(contract);

        WorkRecord record = new WorkRecord();
        record.setId(10L);
        record.setContractId(1L);
        record.setWorkMonth("2026-06");
        record.setStatus("入力中");
        record.setOrganizationId(200L);
        record.setAccountingDimensionFrozen(1);
        record.setVersion(0);
        when(workRecordMapper.selectByContractIdAndMonthForUpdate(1L, "2026-06"))
                .thenReturn(record);
        return record;
    }

    private WorkRecord configureHistoricalWorkRecordScope(Long allowedOrganizationId) {
        WorkRecord record = configureFrozenWorkRecordScope(allowedOrganizationId);
        record.setOrganizationId(null);
        record.setAccountingDimensionFrozen(0);

        com.ses.entity.EngineerAccountingHistory history = new com.ses.entity.EngineerAccountingHistory();
        history.setEngineerId(7L);
        history.setOrganizationId(200L);
        history.setOrganizationHistoryStatus("KNOWN");
        when(engineerAccountingHistoryMapper.selectAtOrInitial(7L, LocalDate.of(2026, 6, 1))).thenReturn(history);

        com.ses.entity.EngineerAccountLink link = new com.ses.entity.EngineerAccountLink();
        link.setEngineerId(7L);
        link.setSysUserId(77L);
        when(engineerAccountLinkMapper.selectByEngineerId(7L)).thenReturn(link);
        when(organizationScopeService.isAllowedUser(77L, LocalDate.of(2026, 6, 1))).thenReturn(true);
        return record;
    }

    private void stubWorkRecordWriteDependencies() {
        when(invoiceItemMapper.selectActiveInvoiceNosByWorkRecordIds(anyList()))
                .thenReturn(Collections.emptyList());
        when(bpPaymentMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(workRecordMapper.selectEmploymentTypeByContractId(1L)).thenReturn(null);
        when(workRecordMapper.updateById(any(WorkRecord.class))).thenReturn(1);
    }

    private WorkRecordDaily validDaily(String date) {
        WorkRecordDaily daily = new WorkRecordDaily();
        daily.setWorkDate(LocalDate.parse(date));
        daily.setStartTime(java.time.LocalTime.of(9, 0));
        daily.setEndTime(java.time.LocalTime.of(18, 0));
        daily.setBreakMinutes(60);
        return daily;
    }

    /**
     * error.workRecord.confirmedEditの月は編集できないこと
     */
    @Test
    void testSaveHours_confirmedRecordThrowsException() {
        Long contractId = 1L;
        String workMonth = "2026-07";
        Contract contract = new Contract(); contract.setId(contractId);
        when(contractMapper.selectByIdForUpdate(contractId)).thenReturn(contract);

        // すでにerror.workRecord.confirmedEditの実績が存在
        WorkRecord existingRecord = new WorkRecord();
        existingRecord.setId(10L);
        existingRecord.setStatus("確定");
        when(workRecordMapper.selectByContractIdAndMonthForUpdate(any(), anyString())).thenReturn(existingRecord);

        assertThatThrownBy(() -> workRecordService.saveHours(contractId, workMonth, new BigDecimal("160"), "再入力"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.workRecord.confirmedEdit");
    }

    /**
     * BP契約の確定時に t_bp_payment レコードを生成すること
     */
    @Test
    void testConfirmMonth_BP契約の支払が生成される() {
        String workMonth = "2026-07";

        // 確定対象の実績
        WorkRecord record = new WorkRecord();
        record.setId(1L);
        record.setContractId(10L);
        record.setWorkMonth(workMonth);
        record.setStatus("入力中");
        record.setPaymentAmount(new BigDecimal("600000"));

        when(workRecordMapper.selectList(any())).thenReturn(Collections.singletonList(record));
        // ロック後の current read (selectByIdForUpdate) スタブ
        when(workRecordMapper.selectByIdForUpdate(1L)).thenReturn(record);
        // baseMapper.updateById を使うため Mapper にスタブ
        when(workRecordMapper.update(isNull(), any())).thenReturn(1);
        // Contract ロック取得
        Contract contract = new Contract();
        contract.setId(10L);
        contract.setEngineerId(20L);
        when(contractMapper.selectByIdForUpdate(10L)).thenReturn(contract);
        when(contractMapper.selectById(10L)).thenReturn(contract);

        // グリッドDTOでBPを返す
        WorkRecordGridDto dto = new WorkRecordGridDto();
        dto.setWorkRecordId(1L);
        dto.setEmploymentType("BP");
        when(workRecordMapper.selectMonthlyGrid(eq(workMonth), any())).thenReturn(Collections.singletonList(dto));
        when(workRecordMapper.selectEmploymentTypeByContractId(any())).thenReturn("BP");

        // BP支払未存在 + 所属BP解決
        when(bpPaymentMapper.selectCount(any())).thenReturn(0L);
        when(bpPaymentMapper.insert(any(BpPayment.class))).thenReturn(1);
        com.ses.service.EngineerBpAffiliationService affiliationService =
                mock(com.ses.service.EngineerBpAffiliationService.class);
        com.ses.mapper.BpCompanyMapper bpCompanyMapper = mock(com.ses.mapper.BpCompanyMapper.class);
        ReflectionTestUtils.setField(workRecordService, "engineerBpAffiliationService", affiliationService);
        ReflectionTestUtils.setField(workRecordService, "bpCompanyMapper", bpCompanyMapper);
        com.ses.entity.EngineerBpAffiliation affiliation = new com.ses.entity.EngineerBpAffiliation();
        affiliation.setBpCompanyId(30L);
        when(affiliationService.getActiveAffiliationAsOf(eq(20L), any())).thenReturn(affiliation);
        com.ses.entity.BpCompany company = new com.ses.entity.BpCompany();
        company.setId(30L);
        company.setLegalName("株式会社テストBP");
        when(bpCompanyMapper.selectById(30L)).thenReturn(company);

        workRecordService.confirmMonth(workMonth);

        verify(bpPaymentMapper, times(1)).insert((BpPayment) ArgumentMatchers.<BpPayment>argThat(bp ->
                bp.getBpCompanyId() != null
                        && bp.getBpCompanyId().equals(30L)
                        && "株式会社テストBP".equals(bp.getBpCompanyNameSnapshot())));
    }

    /**
     * #1659: 所属の開始日が対象月より後だと月次確定が止まる。その際は「未設定」ではなく
     * 対象月と所属期間の確認を案内する。
     */
    @Test
    void testConfirmMonth_所属開始日が対象月より後なら対象月を案内する() {
        String workMonth = "2026-09";
        WorkRecord record = new WorkRecord();
        record.setId(1L);
        record.setContractId(10L);
        record.setWorkMonth(workMonth);
        record.setStatus("入力中");
        record.setPaymentAmount(new BigDecimal("600000"));
        when(workRecordMapper.selectList(any())).thenReturn(Collections.singletonList(record));
        when(workRecordMapper.selectByIdForUpdate(1L)).thenReturn(record);
        when(workRecordMapper.update(isNull(), any())).thenReturn(1);
        Contract contract = new Contract();
        contract.setId(10L);
        contract.setEngineerId(20L);
        when(contractMapper.selectByIdForUpdate(10L)).thenReturn(contract);
        when(contractMapper.selectById(10L)).thenReturn(contract);
        lenient().when(contractMapper.selectByIdForTenant(10L, "default")).thenReturn(contract);
        WorkRecordGridDto dto = new WorkRecordGridDto();
        dto.setWorkRecordId(1L);
        dto.setEmploymentType("BP");
        when(workRecordMapper.selectMonthlyGrid(eq(workMonth), any())).thenReturn(Collections.singletonList(dto));
        when(workRecordMapper.selectEmploymentTypeByContractId(any())).thenReturn("BP");
        when(bpPaymentMapper.selectCount(any())).thenReturn(0L);

        com.ses.service.EngineerBpAffiliationService affiliationService =
                mock(com.ses.service.EngineerBpAffiliationService.class);
        com.ses.mapper.BpCompanyMapper bpCompanyMapper = mock(com.ses.mapper.BpCompanyMapper.class);
        ReflectionTestUtils.setField(workRecordService, "engineerBpAffiliationService", affiliationService);
        ReflectionTestUtils.setField(workRecordService, "bpCompanyMapper", bpCompanyMapper);
        // 2026-09 時点では所属なし（開始日は2026-10-01）。
        when(affiliationService.getActiveAffiliationAsOf(eq(20L), any())).thenReturn(null);
        com.ses.entity.EngineerBpAffiliation future = new com.ses.entity.EngineerBpAffiliation();
        future.setBpCompanyId(30L);
        future.setValidFrom(java.time.LocalDate.of(2026, 10, 1));
        when(affiliationService.getAffiliationHistory(20L)).thenReturn(Collections.singletonList(future));
        com.ses.entity.Engineer engineer = new com.ses.entity.Engineer();
        engineer.setId(20L);
        engineer.setFullName("対象 要員");
        lenient().when(engineerMapper.selectByIdForTenant(20L, "default")).thenReturn(engineer);

        assertThatThrownBy(() -> workRecordService.confirmMonth(workMonth))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> {
                    BusinessException be = (BusinessException) e;
                    org.junit.jupiter.api.Assertions.assertEquals(
                            "error.bpPayment.noBpAffiliationForMonth", be.getMessageKey());
                    org.junit.jupiter.api.Assertions.assertEquals(
                            "2026-09", String.valueOf(be.getArgs()[1]));
                });
    }

    @Test
    void testReopenMonth_支払済BP支払ありで例外() {
        String workMonth = "2026-07";
        WorkRecord r1 = new WorkRecord(); r1.setId(1L); r1.setVersion(0); r1.setStatus("確定"); r1.setContractId(1L);
        Contract contract = new Contract(); contract.setId(1L);
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(contract);
        when(contractMapper.selectById(1L)).thenReturn(contract);
        when(workRecordMapper.selectByIdForUpdate(1L)).thenReturn(r1);
        when(contractMapper.selectByIdForUpdateForTenant(1L, "default")).thenReturn(contract);
        when(workRecordMapper.selectByIdForUpdateForTenant(1L, "default")).thenReturn(r1);

        WorkRecordServiceImpl spyService = spy(workRecordService);
        doReturn(Collections.singletonList(r1)).when(spyService).list(org.mockito.ArgumentMatchers.<com.baomidou.mybatisplus.core.conditions.Wrapper<WorkRecord>>any());
        doReturn(Collections.singletonList(r1)).when(workRecordMapper)
                .selectByWorkMonthAndStatusesForTenant(eq(workMonth), anyList(), eq("default"));
        
        when(invoiceItemMapper.selectActiveInvoiceNosByWorkRecordIds(any())).thenReturn(Collections.emptyList());
        when(bpPaymentMapper.selectCount(any())).thenReturn(1L);

        assertThatThrownBy(() -> spyService.reopenMonth(workMonth, "工数の修正"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.workRecord.paidBpDelete");
                
        verify(spyService, never()).updateBatchById(any());
    }

    @Test
    void testReopenMonth_未払のみ成功() {
        String workMonth = "2026-07";
        WorkRecord r1 = new WorkRecord(); r1.setId(1L); r1.setVersion(0); r1.setStatus("確定"); r1.setContractId(1L);
        Contract contract = new Contract(); contract.setId(1L);
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(contract);
        when(contractMapper.selectById(1L)).thenReturn(contract);
        when(workRecordMapper.selectByIdForUpdate(1L)).thenReturn(r1);
        when(contractMapper.selectByIdForUpdateForTenant(1L, "default")).thenReturn(contract);
        when(workRecordMapper.selectByIdForUpdateForTenant(1L, "default")).thenReturn(r1);

        WorkRecordServiceImpl spyService = spy(workRecordService);
        doReturn(Collections.singletonList(r1)).when(spyService).list(org.mockito.ArgumentMatchers.<com.baomidou.mybatisplus.core.conditions.Wrapper<WorkRecord>>any());
        doReturn(Collections.singletonList(r1)).when(workRecordMapper)
                .selectByWorkMonthAndStatusesForTenant(eq(workMonth), anyList(), eq("default"));
        doAnswer(inv -> {
            assertThat((Integer) inv.getArgument(1)).isEqualTo(0);
            return 1;
        }).when(workRecordMapper).updateToInputForTenant(eq(1L), any(), eq("default"));
        doReturn(true).when(spyService).updateBatchById(any());
        
        when(invoiceItemMapper.selectActiveInvoiceNosByWorkRecordIds(any())).thenReturn(Collections.emptyList());
        when(bpPaymentMapper.selectCount(any())).thenReturn(0L);

        spyService.reopenMonth(workMonth, "工数の修正");

        assertThat(r1.getStatus()).isEqualTo("入力中");
        verify(workRecordMapper, times(1)).updateToInputForTenant(eq(1L), eq(0), eq("default"));
        verify(bpPaymentMapper, times(1)).delete(any());
        // #1111: 月次解除も理由付きで必須監査に残る（1件解除と違い referenceId は持たない）。
        org.mockito.ArgumentCaptor<com.ses.entity.AuditLog> captor =
                org.mockito.ArgumentCaptor.forClass(com.ses.entity.AuditLog.class);
        verify(auditLogService, times(1)).recordDomainEventRequired(captor.capture());
        assertThat(captor.getValue().getApplicationCode()).isEqualTo("WORK_RECORD_REOPEN");
        assertThat(captor.getValue().getReferenceId()).isNull();
        assertThat(captor.getValue().getAfterState()).contains("工数の修正");
    }

    @Test
    void testReopenMonth_有効請求書の明細ありで例外() {
        String workMonth = "2026-07";
        WorkRecord r1 = new WorkRecord(); r1.setId(1L); r1.setVersion(0); r1.setStatus("確定"); r1.setContractId(1L);
        Contract contract = new Contract(); contract.setId(1L);
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(contract);
        when(contractMapper.selectById(1L)).thenReturn(contract);
        when(workRecordMapper.selectByIdForUpdate(1L)).thenReturn(r1);
        when(contractMapper.selectByIdForUpdateForTenant(1L, "default")).thenReturn(contract);
        when(workRecordMapper.selectByIdForUpdateForTenant(1L, "default")).thenReturn(r1);

        WorkRecordServiceImpl spyService = spy(workRecordService);
        doReturn(Collections.singletonList(r1)).when(spyService).list(org.mockito.ArgumentMatchers.<com.baomidou.mybatisplus.core.conditions.Wrapper<WorkRecord>>any());
        doReturn(Collections.singletonList(r1)).when(workRecordMapper)
                .selectByWorkMonthAndStatusesForTenant(eq(workMonth), anyList(), eq("default"));
        
        when(invoiceItemMapper.selectActiveInvoiceNosByWorkRecordIds(any())).thenReturn(Collections.singletonList("INV-202607-0001"));

        assertThatThrownBy(() -> spyService.reopenMonth(workMonth, "工数の修正"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.workRecord.invoicedDelete2");
    }

    @Test
    void testReopenMonth_取消済み請求書のみで成功() {
        String workMonth = "2026-07";
        WorkRecord r1 = new WorkRecord(); r1.setId(1L); r1.setVersion(0); r1.setStatus("確定"); r1.setContractId(1L);
        Contract contract = new Contract(); contract.setId(1L);
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(contract);
        when(contractMapper.selectById(1L)).thenReturn(contract);
        when(workRecordMapper.selectByIdForUpdate(1L)).thenReturn(r1);
        when(contractMapper.selectByIdForUpdateForTenant(1L, "default")).thenReturn(contract);
        when(workRecordMapper.selectByIdForUpdateForTenant(1L, "default")).thenReturn(r1);

        WorkRecordServiceImpl spyService = spy(workRecordService);
        doReturn(Collections.singletonList(r1)).when(spyService).list(org.mockito.ArgumentMatchers.<com.baomidou.mybatisplus.core.conditions.Wrapper<WorkRecord>>any());
        doReturn(Collections.singletonList(r1)).when(workRecordMapper)
                .selectByWorkMonthAndStatusesForTenant(eq(workMonth), anyList(), eq("default"));
        doAnswer(inv -> {
            assertThat((Integer) inv.getArgument(1)).isEqualTo(0);
            return 1;
        }).when(workRecordMapper).updateToInputForTenant(eq(1L), any(), eq("default"));
        doReturn(true).when(spyService).updateBatchById(any());
        
        when(invoiceItemMapper.selectActiveInvoiceNosByWorkRecordIds(any())).thenReturn(Collections.emptyList());
        when(bpPaymentMapper.selectCount(any())).thenReturn(0L);

        spyService.reopenMonth(workMonth, "工数の修正");

        assertThat(r1.getStatus()).isEqualTo("入力中");
        verify(workRecordMapper, times(1)).updateToInputForTenant(eq(1L), eq(0), eq("default"));
    }

    // ===== R4: 手動BP階層の保護 / confirm 金額同期 =====

    @Test
    void testReopenMonth_手動BP階層ありで拒否() {
        String workMonth = "2026-07";
        WorkRecord r1 = new WorkRecord(); r1.setId(1L); r1.setVersion(0); r1.setStatus("確定"); r1.setContractId(1L);
        Contract contract = new Contract(); contract.setId(1L);
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(contract);
        when(contractMapper.selectById(1L)).thenReturn(contract);
        when(workRecordMapper.selectByIdForUpdate(1L)).thenReturn(r1);
        when(contractMapper.selectByIdForUpdateForTenant(1L, "default")).thenReturn(contract);
        when(workRecordMapper.selectByIdForUpdateForTenant(1L, "default")).thenReturn(r1);
        doReturn(Collections.singletonList(r1)).when(workRecordMapper)
                .selectByWorkMonthAndStatusesForTenant(eq(workMonth), anyList(), eq("default"));

        WorkRecordServiceImpl spyService = spy(workRecordService);
        doReturn(Collections.singletonList(r1)).when(spyService).list(org.mockito.ArgumentMatchers.<com.baomidou.mybatisplus.core.conditions.Wrapper<WorkRecord>>any());

        when(invoiceItemMapper.selectActiveInvoiceNosByWorkRecordIds(any())).thenReturn(Collections.emptyList());
        // 支払済はなし
        when(bpPaymentMapper.selectCount(any())).thenReturn(0L);
        // 未払の2階層目(手動登録)が存在
        BpPayment tier2 = new BpPayment();
        tier2.setId(5L); tier2.setLayerOrder(2); tier2.setStatus("未払");
        when(bpPaymentMapper.selectList(any())).thenReturn(Collections.singletonList(tier2));

        assertThatThrownBy(() -> spyService.reopenMonth(workMonth, "工数の修正"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.workRecord.manualBpDelete");

        verify(workRecordMapper, never()).updateToInputForTenant(anyLong(), any(), eq("default"));
        verify(bpPaymentMapper, never()).delete(any());
    }

    @Test
    void testConfirmMonth_既存未払BP1階層目の金額を追従更新する() {
        String workMonth = "2026-07";

        WorkRecord record = new WorkRecord();
        record.setId(1L);
        record.setContractId(10L);
        record.setStatus("入力中");
        record.setPaymentAmount(new BigDecimal("650000"));

        when(workRecordMapper.selectList(any())).thenReturn(Collections.singletonList(record));
        when(workRecordMapper.selectByIdForUpdate(1L)).thenReturn(record);
        when(workRecordMapper.update(isNull(), any())).thenReturn(1);
        when(contractMapper.selectByIdForUpdate(10L)).thenReturn(new Contract());

        WorkRecordGridDto dto = new WorkRecordGridDto();
        dto.setWorkRecordId(1L);
        dto.setEmploymentType("BP");
        when(workRecordMapper.selectMonthlyGrid(eq(workMonth), any())).thenReturn(Collections.singletonList(dto));
        when(workRecordMapper.selectEmploymentTypeByContractId(any())).thenReturn("BP");

        // 既存BP支払あり(手動登録などで入力中に生成済み)
        when(bpPaymentMapper.selectCount(any())).thenReturn(1L);
        BpPayment root = new BpPayment();
        root.setId(9L);
        root.setStatus("未払");
        root.setParentPaymentId(null);
        root.setAmount(new BigDecimal("600000")); // 旧金額(payment_amount と不一致)
        when(bpPaymentMapper.selectList(any())).thenReturn(Collections.singletonList(root));
        when(bpPaymentMapper.update(any(), any())).thenReturn(1);

        workRecordService.confirmMonth(workMonth);

        // 新規insertはせず、未払1階層目の金額を追従更新する
        verify(bpPaymentMapper, never()).insert(any(BpPayment.class));
        verify(bpPaymentMapper, times(1)).update(isNull(), any());
    }

    @Test
    void testConfirmMonth_支払済BP1階層目の不一致は更新せず通知する() {
        String workMonth = "2026-07";

        WorkRecord record = new WorkRecord();
        record.setId(1L);
        record.setContractId(10L); record.setWorkMonth(workMonth);
        record.setStatus("入力中");
        record.setPaymentAmount(new BigDecimal("650000"));

        when(workRecordMapper.selectList(any())).thenReturn(Collections.singletonList(record));
        when(workRecordMapper.selectByIdForUpdate(1L)).thenReturn(record);
        when(workRecordMapper.update(isNull(), any())).thenReturn(1);
        when(contractMapper.selectByIdForUpdate(10L)).thenReturn(new Contract());

        WorkRecordGridDto dto = new WorkRecordGridDto();
        dto.setWorkRecordId(1L);
        dto.setEmploymentType("BP");
        when(workRecordMapper.selectMonthlyGrid(eq(workMonth), any())).thenReturn(Collections.singletonList(dto));
        when(workRecordMapper.selectEmploymentTypeByContractId(any())).thenReturn("BP");

        when(bpPaymentMapper.selectCount(any())).thenReturn(1L);
        BpPayment root = new BpPayment();
        root.setId(9L);
        root.setStatus("支払済");
        root.setParentPaymentId(null);
        root.setAmount(new BigDecimal("600000"));
        when(bpPaymentMapper.selectList(any())).thenReturn(Collections.singletonList(root));
        when(contractMapper.selectOrganizationIdsByContractIds(anyList()))
                .thenReturn(Collections.singletonList(1L));

        workRecordService.confirmMonth(workMonth);

        // 支払済は更新せず通知に留める。リンク先は /invoice(存在するページ)であること。
        verify(bpPaymentMapper, never()).update(any(), any());
        verify(notificationService, times(1)).publishToOrganization(
                eq(1L), eq("BP_AMOUNT_MISMATCH"), any(), any(),
                eq("/invoice?tab=bp-payment&month=2026-07&bpPaymentId=9"), any());
    }

    @Test
    void testConfirmMonth_invalidMonthFormatThrows400() {
        assertThatThrownBy(() -> workRecordService.confirmMonth("2026-99"))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getCode()).isEqualTo(400));
    }

    @Test
    void testConfirmMonth_金額同期は自動生成1階層目_layerOrder1_のみを対象にする() {
        String workMonth = "2026-07";

        WorkRecord record = new WorkRecord();
        record.setId(1L);
        record.setContractId(10L);
        record.setStatus("入力中");
        record.setPaymentAmount(new BigDecimal("650000"));

        when(workRecordMapper.selectList(any())).thenReturn(Collections.singletonList(record));
        when(workRecordMapper.selectByIdForUpdate(1L)).thenReturn(record);
        when(workRecordMapper.update(isNull(), any())).thenReturn(1);
        when(contractMapper.selectByIdForUpdate(10L)).thenReturn(new Contract());

        WorkRecordGridDto dto = new WorkRecordGridDto();
        dto.setWorkRecordId(1L);
        dto.setEmploymentType("BP");
        when(workRecordMapper.selectMonthlyGrid(eq(workMonth), any())).thenReturn(Collections.singletonList(dto));
        when(workRecordMapper.selectEmploymentTypeByContractId(any())).thenReturn("BP");

        when(bpPaymentMapper.selectCount(any())).thenReturn(1L);
        org.mockito.ArgumentCaptor<QueryWrapper<BpPayment>> captor = org.mockito.ArgumentCaptor.captor();
        when(bpPaymentMapper.selectList(captor.capture())).thenReturn(Collections.emptyList());

        workRecordService.confirmMonth(workMonth);

        // 1階層目ルックアップの条件に layer_order = 1 が含まれること(design R4 準拠。親なし手動階層を除外)
        assertThat(captor.getValue().getTargetSql()).contains("layer_order");
        // 対象行が無ければ金額更新は行わない
        verify(bpPaymentMapper, never()).update(any(), any());
    }

    @Test
    void testReopenMonth_invalidMonthFormatThrows400() {
        assertThatThrownBy(() -> workRecordService.reopenMonth("invalid-month", "工数の修正"))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getCode()).isEqualTo(400));
    }

    // ===== #1111: 確定解除の理由必須・監査・1件解除 =====

    @Test
    void testReopen_理由が空なら400で解除しない() {
        for (String reason : new String[]{null, "", "   "}) {
            assertThatThrownBy(() -> workRecordService.reopenMonth("2026-07", reason))
                    .isInstanceOf(BusinessException.class)
                    .satisfies(e -> {
                        assertThat(((BusinessException) e).getCode()).isEqualTo(400);
                        assertThat(((BusinessException) e).getMessageKey())
                                .isEqualTo("error.workRecord.reopenReasonRequired");
                    });
            assertThatThrownBy(() -> workRecordService.reopenOne(1L, "2026-07", reason))
                    .isInstanceOf(BusinessException.class)
                    .satisfies(e -> assertThat(((BusinessException) e).getCode()).isEqualTo(400));
        }
        verify(workRecordMapper, never()).updateToInputForTenant(anyLong(), any(), eq("default"));
        verify(auditLogService, never()).recordDomainEventRequired(any());
    }

    @Test
    void testReopen_理由が200文字超なら400() {
        assertThatThrownBy(() -> workRecordService.reopenMonth("2026-07", "あ".repeat(201)))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> {
                    assertThat(((BusinessException) e).getCode()).isEqualTo(400);
                    assertThat(((BusinessException) e).getMessageKey())
                            .isEqualTo("error.workRecord.reopenReasonTooLong");
                });
    }

    @Test
    void testReopenMonth_確定行が無ければ409() {
        when(workRecordMapper.selectByWorkMonthAndStatusesForTenant(eq("2026-07"), anyList(), eq("default")))
                .thenReturn(Collections.emptyList());
        assertThatThrownBy(() -> workRecordService.reopenMonth("2026-07", "工数の修正"))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> {
                    assertThat(((BusinessException) e).getCode()).isEqualTo(409);
                    assertThat(((BusinessException) e).getMessageKey())
                            .isEqualTo("error.workRecord.reopenNotConfirmed");
                });
        verify(auditLogService, never()).recordDomainEventRequired(any());
    }

    @Test
    void testReopenOne_1件だけ解除し理由を監査に残す() {
        WorkRecord r1 = new WorkRecord();
        r1.setId(1L); r1.setVersion(0); r1.setStatus("確定"); r1.setContractId(1L); r1.setWorkMonth("2026-07");
        Contract contract = new Contract(); contract.setId(1L);
        when(workRecordMapper.selectById(1L)).thenReturn(r1);
        when(contractMapper.selectByIdForUpdateForTenant(1L, "default")).thenReturn(contract);
        when(workRecordMapper.selectByIdForUpdateForTenant(1L, "default")).thenReturn(r1);
        when(workRecordMapper.updateToInputForTenant(eq(1L), eq(0), eq("default"))).thenReturn(1);
        when(invoiceItemMapper.selectActiveInvoiceNosByWorkRecordIds(any())).thenReturn(Collections.emptyList());
        when(bpPaymentMapper.selectCount(any())).thenReturn(0L);
        when(bpPaymentMapper.selectList(any())).thenReturn(Collections.emptyList());

        workRecordService.reopenOne(1L, "2026-07", "  工数の入力誤り  ");

        assertThat(r1.getStatus()).isEqualTo("入力中");
        verify(workRecordMapper, times(1)).updateToInputForTenant(eq(1L), eq(0), eq("default"));
        org.mockito.ArgumentCaptor<com.ses.entity.AuditLog> captor =
                org.mockito.ArgumentCaptor.forClass(com.ses.entity.AuditLog.class);
        verify(auditLogService, times(1)).recordDomainEventRequired(captor.capture());
        com.ses.entity.AuditLog entry = captor.getValue();
        assertThat(entry.getApplicationCode()).isEqualTo("WORK_RECORD_REOPEN");
        assertThat(entry.getReferenceType()).isEqualTo("WORK_RECORD");
        assertThat(entry.getReferenceId()).isEqualTo(1L);
        assertThat(entry.getBeforeState()).contains("2026-07");
        // 理由はtrimされて全文が監査に残る（after_state 255文字以内）。
        assertThat(entry.getAfterState()).contains("工数の入力誤り");
        assertThat(entry.getAfterState().length()).isLessThanOrEqualTo(255);
    }

    @Test
    void testReopenOne_確定でなければ409で監査も残さない() {
        WorkRecord r1 = new WorkRecord();
        r1.setId(1L); r1.setVersion(0); r1.setStatus("入力中"); r1.setContractId(1L); r1.setWorkMonth("2026-07");
        Contract contract = new Contract(); contract.setId(1L);
        when(workRecordMapper.selectById(1L)).thenReturn(r1);
        when(contractMapper.selectByIdForUpdateForTenant(1L, "default")).thenReturn(contract);
        when(workRecordMapper.selectByIdForUpdateForTenant(1L, "default")).thenReturn(r1);

        assertThatThrownBy(() -> workRecordService.reopenOne(1L, "2026-07", "工数の修正"))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getCode()).isEqualTo(409));
        verify(workRecordMapper, never()).updateToInputForTenant(anyLong(), any(), eq("default"));
        verify(auditLogService, never()).recordDomainEventRequired(any());
    }

    @Test
    void testReopenOne_表示月と違う月の行は404() {
        WorkRecord r1 = new WorkRecord();
        r1.setId(1L); r1.setStatus("確定"); r1.setContractId(1L); r1.setWorkMonth("2026-06");
        when(workRecordMapper.selectById(1L)).thenReturn(r1);

        assertThatThrownBy(() -> workRecordService.reopenOne(1L, "2026-07", "工数の修正"))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getCode()).isEqualTo(404));
        verify(auditLogService, never()).recordDomainEventRequired(any());
    }

    @Test
    void testSaveHours_請求済み実績は編集不可() {
        Long contractId = 1L;
        String workMonth = "2026-07";

        WorkRecord existingRecord = new WorkRecord();
        existingRecord.setId(10L);
        existingRecord.setStatus("入力中");
        Contract contract = new Contract();
        contract.setId(contractId);
        when(contractMapper.selectByIdForUpdate(contractId)).thenReturn(contract);
        when(workRecordMapper.selectByContractIdAndMonthForUpdate(any(), anyString())).thenReturn(existingRecord);
        when(invoiceItemMapper.selectActiveInvoiceNosByWorkRecordIds(any())).thenReturn(Collections.singletonList("INV-202607-0001"));

        assertThatThrownBy(() -> workRecordService.saveHours(contractId, workMonth, new BigDecimal("160"), "再入力"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.workRecord.invoicedEdit2");
    }

    // ===== S7: 工数入力の契約期間・状態検証（縦深防御） =====

    private Contract billableContract(Long id, LocalDate start, LocalDate end, String status) {
        Contract c = new Contract();
        c.setId(id);
        c.setSellingPrice(new BigDecimal("800000"));
        c.setSettlementHoursMin(new BigDecimal("140"));
        c.setSettlementHoursMax(new BigDecimal("180"));
        c.setStartDate(start);
        c.setEndDate(end);
        c.setStatus(status);
        return c;
    }

    @Test
    void testSaveHours_契約期間外の月は拒否() {
        Long contractId = 1L;
        when(workRecordMapper.selectByContractIdAndMonthForUpdate(any(), anyString())).thenReturn(null);
        // 契約期間 2026-08〜2026-09。対象月 2026-07 は期間前。
        when(contractMapper.selectByIdForUpdate(contractId))
                .thenReturn(billableContract(contractId, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 9, 30), "稼動中"));

        assertThatThrownBy(() -> workRecordService.saveHours(contractId, "2026-07", new BigDecimal("150"), "x"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.workRecord.contractNotBillable");
    }

    @Test
    void testSaveHours_準備中契約は拒否() {
        Long contractId = 1L;
        when(workRecordMapper.selectByContractIdAndMonthForUpdate(any(), anyString())).thenReturn(null);
        when(contractMapper.selectByIdForUpdate(contractId))
                .thenReturn(billableContract(contractId, LocalDate.of(2026, 7, 1), null, "準備中"));

        assertThatThrownBy(() -> workRecordService.saveHours(contractId, "2026-07", new BigDecimal("150"), "x"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.workRecord.contractNotBillable");
    }

    @Test
    void testSaveHours_終了契約_期間内は登録できる() {
        Long contractId = 1L;
        when(workRecordMapper.selectByContractIdAndMonthForUpdate(any(), anyString())).thenReturn(null);
        when(contractMapper.selectByIdForUpdate(contractId))
                .thenReturn(billableContract(contractId, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31), "終了"));
        when(workRecordMapper.insert(any(WorkRecord.class))).thenReturn(1);

        WorkRecord record = workRecordService.saveHours(contractId, "2026-07", new BigDecimal("150"), "x");

        assertThat(record).isNotNull();
        assertThat(record.getStatus()).isEqualTo("入力中");
    }

    @Test
    void testSaveHours_解約で期間短縮された契約でも既存レコードは更新できる() {
        // G2: 既存レコードの更新はガード免除（解約で end_date 短縮→編集不可の三すくみを防ぐ）。
        Long contractId = 1L;
        WorkRecord existing = new WorkRecord();
        existing.setId(10L);
        existing.setStatus("入力中");
        existing.setVersion(0);
        when(workRecordMapper.selectByContractIdAndMonthForUpdate(any(), anyString())).thenReturn(existing);
        when(invoiceItemMapper.selectActiveInvoiceNosByWorkRecordIds(any())).thenReturn(Collections.emptyList());
        // 解約で 2026-03 まで短縮された契約。対象月 2026-07 は期間外＋状態も解約。
        when(contractMapper.selectByIdForUpdate(contractId))
                .thenReturn(billableContract(contractId, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 3, 31), "解約"));
        when(workRecordMapper.updateById(any(WorkRecord.class))).thenReturn(1);

        WorkRecord result = workRecordService.saveHours(
                contractId, "2026-07", new BigDecimal("150"), "修正", 0);

        assertThat(result).isNotNull();
        assertThat(result.getId()).isEqualTo(10L);
    }

    @Test
    void testSaveHours_解約済み契約でも解約日までの月は新規作成できる() {
        // #629: 解約日（書き換え済み end_date）までの稼動は入力・確定・請求できなければ
        // ならない。状態だけで弾くと解約日より前の月の実績が作れなくなる。
        Long contractId = 1L;
        when(workRecordMapper.selectByContractIdAndMonthForUpdate(any(), anyString())).thenReturn(null); // 新規
        when(contractMapper.selectByIdForUpdate(contractId))
                .thenReturn(billableContract(contractId, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31), "解約"));
        when(workRecordMapper.insert(any(WorkRecord.class))).thenReturn(1);

        WorkRecord record = workRecordService.saveHours(contractId, "2026-07", new BigDecimal("150"), "x");

        assertThat(record).isNotNull();
        assertThat(record.getStatus()).isEqualTo("入力中");
    }

    @Test
    void testSaveHours_解約済み契約の解約日より後の月は拒否() {
        Long contractId = 1L;
        when(workRecordMapper.selectByContractIdAndMonthForUpdate(any(), anyString())).thenReturn(null); // 新規
        // 対象月は未来月ガード（#1124）に先に当たらない過去月で、解約日（2026-06-30）より後にする。
        when(contractMapper.selectByIdForUpdate(contractId))
                .thenReturn(billableContract(contractId, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 6, 30), "解約"));

        assertThatThrownBy(() -> workRecordService.saveHours(contractId, "2026-07", new BigDecimal("150"), "x"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.workRecord.contractNotBillable");
    }

    @Test
    void testSaveHours_月形式不正は拒否() {
        Long contractId = 1L;
        when(workRecordMapper.selectByContractIdAndMonthForUpdate(any(), anyString())).thenReturn(null);
        when(contractMapper.selectByIdForUpdate(contractId))
                .thenReturn(billableContract(contractId, LocalDate.of(2026, 7, 1), null, "稼動中"));

        // R3R-15: 不正な年月形式は400のBusinessExceptionで拒否される（500にしない）。
        assertThatThrownBy(() -> workRecordService.saveHours(contractId, "2026/07", new BigDecimal("150"), "x"))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getCode()).isEqualTo(400));
    }

    @Test
    void testSaveHours_UK衝突時にBusinessException() {
        Long contractId = 1L;
        String workMonth = "2026-07";

        when(workRecordMapper.selectByContractIdAndMonthForUpdate(any(), anyString())).thenReturn(null);

        Contract contract = new Contract();
        contract.setId(contractId);
        contract.setSellingPrice(new BigDecimal("800000"));
        contract.setSettlementHoursMin(new BigDecimal("140"));
        contract.setSettlementHoursMax(new BigDecimal("180"));
        contract.setStartDate(LocalDate.of(2026, 7, 1));
        contract.setStatus("稼動中");
        when(contractMapper.selectByIdForUpdate(contractId)).thenReturn(contract);

        WorkRecordServiceImpl spyService = spy(workRecordService);
        doThrow(new org.springframework.dao.DuplicateKeyException("Duplicate entry")).when(spyService).save(any(WorkRecord.class));

        assertThatThrownBy(() -> spyService.saveHours(contractId, workMonth, new BigDecimal("150"), "テスト"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.workRecord.userNotFound2");
    }

    // ===== 要員セルフサービス勤怠（engineer-self-service-timesheet / P1） =====

    @Test
    void saveHours_dailyManagedMonthRejectsManualTotal() {
        Contract contract = new Contract(); contract.setId(1L);
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(contract);
        WorkRecord existing = new WorkRecord();
        existing.setId(10L);
        existing.setStatus("入力中");
        when(workRecordMapper.selectByContractIdAndMonthForUpdate(any(), anyString())).thenReturn(existing);
        when(workRecordDailyMapper.selectCount(any())).thenReturn(1L);

        assertThatThrownBy(() -> workRecordService.saveHours(1L, "2026-07", new BigDecimal("160"), "手動"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.workRecord.dailyManaged");
    }

    @Test
    void submit_入力中から提出済で通知() {
        WorkRecord r = new WorkRecord();
        r.setId(5L);
        r.setStatus("入力中");
        r.setWorkMonth("2026-07");
        r.setContractId(1L);
        when(workRecordMapper.selectById(5L)).thenReturn(r);
        Contract contract = new Contract(); contract.setId(1L);
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(contract);
        when(contractMapper.selectById(1L)).thenReturn(contract);
        when(contractMapper.selectOrganizationIdsByContractIds(anyList())).thenReturn(java.util.List.of(1L));
        // R3R-10: 条件付きUPDATE(CAS)へ変更。update件数1で後続処理。
        when(workRecordMapper.update(isNull(), any())).thenReturn(1);

        workRecordService.submit(5L);

        verify(workRecordMapper).update(isNull(), any());
        verify(notificationService).publishToOrganization(
                eq(1L), eq("TIMESHEET_SUBMITTED"), any(), any(), any(),
                org.mockito.ArgumentMatchers.startsWith("timesheet-submitted-5-"));
    }

    @Test
    void submit_確定からは不正遷移() {
        WorkRecord r = new WorkRecord();
        r.setId(5L);
        r.setStatus("確定");
        r.setContractId(1L);
        when(workRecordMapper.selectById(5L)).thenReturn(r);
        Contract contract = new Contract(); contract.setId(1L);
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(contract);
        when(contractMapper.selectById(1L)).thenReturn(contract);
        assertThatThrownBy(() -> workRecordService.submit(5L))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.workRecord.statusTransitionInvalid");
    }

    @Test
    void 代理提出はログイン紐付けの無い要員だけ可能で紐付けありは拒否する() {
        // #733: 紐付けなし要員（BP・正社員とも）は管理側で代理提出できる
        WorkRecord r = new WorkRecord();
        r.setId(5L);
        r.setStatus("入力中");
        r.setWorkMonth("2026-07");
        r.setContractId(1L);
        when(workRecordMapper.selectById(5L)).thenReturn(r);
        Contract contract = new Contract();
        contract.setId(1L);
        contract.setEngineerId(20L);
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(contract);
        when(contractMapper.selectOrganizationIdsByContractIds(anyList())).thenReturn(java.util.List.of(1L));
        when(workRecordMapper.update(isNull(), any())).thenReturn(1);
        when(engineerAccountLinkMapper.selectByEngineerId(20L)).thenReturn(null);

        workRecordService.submitOnBehalf(5L);

        verify(workRecordMapper).update(isNull(), any());
        verify(notificationService).publishToOrganization(
                eq(1L), eq("TIMESHEET_SUBMITTED"), any(), any(), any(),
                org.mockito.ArgumentMatchers.startsWith("timesheet-submitted-5-"));

        // 紐付けのある要員は本人が提出するため代理提出を拒否する
        com.ses.entity.EngineerAccountLink link = new com.ses.entity.EngineerAccountLink();
        link.setEngineerId(20L);
        link.setSysUserId(99L);
        when(engineerAccountLinkMapper.selectByEngineerId(20L)).thenReturn(link);
        assertThatThrownBy(() -> workRecordService.submitOnBehalf(5L))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.workRecord.proxySubmitLinked");
    }

    @Test
    void approve_提出済から確定しBP生成() {
        WorkRecord r = new WorkRecord();
        r.setId(5L);
        r.setStatus("提出済");
        r.setWorkMonth("2026-07");
        r.setPaymentAmount(new BigDecimal("600000"));
        r.setContractId(1L);
        when(workRecordMapper.selectById(5L)).thenReturn(r);
        when(workRecordMapper.selectByIdForUpdate(5L)).thenReturn(r);
        Contract c = new Contract();
        c.setId(1L);
        c.setEngineerId(20L);
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(c);
        when(contractMapper.selectById(1L)).thenReturn(c);
        // R3R-10: 条件付きUPDATE(CAS)。
        when(workRecordMapper.update(isNull(), any())).thenReturn(1);
        when(workRecordMapper.selectEmploymentTypeByContractId(any())).thenReturn("BP");
        when(bpPaymentMapper.selectCount(any())).thenReturn(0L);
        when(bpPaymentMapper.insert(any(BpPayment.class))).thenReturn(1);

        com.ses.service.EngineerBpAffiliationService affiliationService =
                mock(com.ses.service.EngineerBpAffiliationService.class);
        com.ses.mapper.BpCompanyMapper bpCompanyMapper = mock(com.ses.mapper.BpCompanyMapper.class);
        ReflectionTestUtils.setField(workRecordService, "engineerBpAffiliationService", affiliationService);
        ReflectionTestUtils.setField(workRecordService, "bpCompanyMapper", bpCompanyMapper);
        com.ses.entity.EngineerBpAffiliation affiliation = new com.ses.entity.EngineerBpAffiliation();
        affiliation.setBpCompanyId(30L);
        when(affiliationService.getActiveAffiliationAsOf(eq(20L), any())).thenReturn(affiliation);
        com.ses.entity.BpCompany company = new com.ses.entity.BpCompany();
        company.setId(30L);
        company.setLegalName("株式会社テストBP");
        when(bpCompanyMapper.selectById(30L)).thenReturn(company);

        workRecordService.approve(5L);

        assertThat(r.getStatus()).isEqualTo("確定");
        verify(bpPaymentMapper, times(1)).insert((BpPayment) ArgumentMatchers.<BpPayment>argThat(bp ->
                Long.valueOf(30L).equals(bp.getBpCompanyId())
                        && "株式会社テストBP".equals(bp.getBpCompanyNameSnapshot())));
    }

    @Test
    void approve_入力中からは不正遷移() {
        WorkRecord r = new WorkRecord();
        r.setId(5L);
        r.setStatus("入力中");
        r.setContractId(1L);
        r.setWorkMonth("2026-01"); // 実データは常に対象月を持つ（#621の未来月検査が解析する）
        when(workRecordMapper.selectById(5L)).thenReturn(r);
        when(workRecordMapper.selectByIdForUpdate(5L)).thenReturn(r);
        Contract contract = new Contract(); contract.setId(1L);
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(contract);
        when(contractMapper.selectById(1L)).thenReturn(contract);
        Contract c = new Contract();
        c.setId(1L);
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(c);
        when(contractMapper.selectById(1L)).thenReturn(c);
        assertThatThrownBy(() -> workRecordService.approve(5L))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.workRecord.statusTransitionInvalid");
    }

    @Test
    void reject_提出済から差戻しで通知() {
        WorkRecord r = new WorkRecord();
        r.setId(5L);
        r.setStatus("提出済");
        r.setContractId(7L);
        r.setRemarks("既存の備考");
        when(workRecordMapper.selectById(5L)).thenReturn(r);
        when(workRecordMapper.selectByIdForUpdate(5L)).thenReturn(r);
        // R3R-10/12: CASでコメント保存。R3R-11: 対象要員本人へ配信。
        when(workRecordMapper.update(isNull(), any())).thenReturn(1);
        Contract c = new Contract();
        c.setId(7L);
        c.setEngineerId(3L);
        when(contractMapper.selectByIdForUpdate(7L)).thenReturn(c);
        when(contractMapper.selectById(7L)).thenReturn(c);
        com.ses.entity.EngineerAccountLink link = new com.ses.entity.EngineerAccountLink();
        link.setSysUserId(99L);
        when(engineerAccountLinkMapper.selectByEngineerId(3L)).thenReturn(link);

        workRecordService.reject(5L, "工数が誤っています");

        // 業務備考は差戻しコメントで上書きしない（R3R-12）。
        assertThat(r.getRemarks()).isEqualTo("既存の備考");
        verify(notificationService).publishToUser(
                eq(99L), eq("TIMESHEET_REJECTED"), any(), any(), any(),
                org.mockito.ArgumentMatchers.startsWith("timesheet-rejected-5-"),
                eq("my-timesheet"));
    }

    @Test
    void saveDaily_不正な時刻は拒否() {
        WorkRecord existing = new WorkRecord();
        existing.setId(10L);
        existing.setStatus("入力中");
        when(workRecordMapper.selectByContractIdAndMonthForUpdate(any(), anyString())).thenReturn(existing);
        
        com.ses.entity.Contract mockContract = new com.ses.entity.Contract();
        mockContract.setId(1L);
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(mockContract);
        com.ses.entity.WorkRecordDaily daily = new com.ses.entity.WorkRecordDaily();
        daily.setWorkDate(LocalDate.of(2026, 7, 1));
        daily.setStartTime(java.time.LocalTime.of(9, 0));
        daily.setEndTime(java.time.LocalTime.of(10, 0));
        daily.setBreakMinutes(120);

        assertThatThrownBy(() -> workRecordService.saveDaily(1L, "2026-07", daily))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.workRecord.dailyInvalidTime");
    }

    @Test
    void saveDaily_休憩時間の負数と上限超過は項目別400() {
        WorkRecord existing = new WorkRecord();
        existing.setId(10L);
        existing.setStatus("入力中");
        when(workRecordMapper.selectByContractIdAndMonthForUpdate(any(), anyString())).thenReturn(existing);
        com.ses.entity.Contract mockContract = new com.ses.entity.Contract();
        mockContract.setId(1L);
        when(contractMapper.selectByIdForUpdate(1L)).thenReturn(mockContract);

        for (int breakMinutes : new int[]{-60, 1441}) {
            com.ses.entity.WorkRecordDaily daily = new com.ses.entity.WorkRecordDaily();
            daily.setWorkDate(LocalDate.of(2026, 7, 1));
            daily.setStartTime(java.time.LocalTime.of(9, 0));
            daily.setEndTime(java.time.LocalTime.of(18, 0));
            daily.setBreakMinutes(breakMinutes);
            assertThatThrownBy(() -> workRecordService.saveDaily(1L, "2026-07", daily))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("error.workRecord.dailyBreakMinutesRange")
                    .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(400);
        }
    }

    @Test
    void saveDaily_必須欠落は500でなく項目別400() {
        com.ses.entity.WorkRecordDaily daily = new com.ses.entity.WorkRecordDaily();
        assertThatThrownBy(() -> workRecordService.saveDaily(null, "2026-07", daily))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.workRecord.dailyContractRequired")
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(400);
        assertThatThrownBy(() -> workRecordService.saveDaily(1L, " ", daily))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.workRecord.dailyWorkMonthRequired")
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(400);
        assertThatThrownBy(() -> workRecordService.saveDaily(1L, "2026-07", daily))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.workRecord.dailyWorkDateRequired")
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(400);
    }

    @Test
    void saveDaily_備考201文字は500でなく400の入力エラー() {
        com.ses.entity.WorkRecordDaily daily = new com.ses.entity.WorkRecordDaily();
        daily.setWorkDate(LocalDate.of(2026, 7, 1));
        daily.setStartTime(java.time.LocalTime.of(9, 0));
        daily.setEndTime(java.time.LocalTime.of(18, 0));
        daily.setBreakMinutes(60);
        daily.setRemarks("あ".repeat(201));

        assertThatThrownBy(() -> workRecordService.saveDaily(1L, "2026-07", daily))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.workRecord.dailyRemarksTooLong")
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(400);
    }
}
