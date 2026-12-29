package com.ses.service.billing;

import com.ses.dto.billing.CashFlowForecastDto;
import com.ses.dto.invoice.BpPaymentListDto;
import com.ses.dto.payroll.PayrollStatementDto;
import com.ses.entity.Contract;
import com.ses.entity.Invoice;
import com.ses.entity.InvoicePayment;
import com.ses.entity.WorkRecord;
import com.ses.mapper.BpPaymentMapper;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.InvoiceMapper;
import com.ses.mapper.InvoicePaymentMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.WorkRecordMapper;
import com.ses.service.FreeeIntegrationService;
import com.ses.service.NotificationService;
import com.ses.service.SystemConfigService;
import com.ses.service.impl.CashFlowForecastServiceImpl;
import com.ses.service.impl.MonthlyRevenueCalcServiceImpl;
import com.ses.test.EnableDefaultTenantTestContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.never;

@ExtendWith(MockitoExtension.class)
@EnableDefaultTenantTestContext
class CashFlowForecastServiceTest {

    @Mock
    private InvoiceMapper invoiceMapper;
    @Mock
    private InvoicePaymentMapper invoicePaymentMapper;
    @Mock
    private BpPaymentMapper bpPaymentMapper;
    @Mock
    private SysUserMapper sysUserMapper;
    @Mock
    private FreeeIntegrationService freeeIntegrationService;
    @Mock
    private NotificationService notificationService;
    @Mock
    private SystemConfigService systemConfigService;
    @Mock
    private ContractMapper contractMapper;
    @Mock
    private WorkRecordMapper workRecordMapper;

    /**
     * 集計基準の突合の検証が目的なので、モックのエコーではなく全社KPIの実ロジックを注入する。
     * 純粋ロジック（単価リゾルバは任意依存）のため no-arg 生成できる。
     */
    @Spy
    private MonthlyRevenueCalcService monthlyRevenueCalcService = new MonthlyRevenueCalcServiceImpl();

    @InjectMocks
    private CashFlowForecastServiceImpl service;

    @Test
    void testForecast() {
        // Setup SystemConfig
        when(systemConfigService.getDecimal("cashflow.opening-balance", BigDecimal.ZERO)).thenReturn(new BigDecimal("1000000"));
        when(systemConfigService.getDecimal("cashflow.fixed-cost", BigDecimal.ZERO)).thenReturn(new BigDecimal("200000"));
        when(systemConfigService.getDecimal("cashflow.alert-threshold", BigDecimal.ZERO)).thenReturn(new BigDecimal("500000"));
        when(systemConfigService.getInt("cashflow.bp-payment-site-months", 1)).thenReturn(1);

        // Setup Freee
        when(freeeIntegrationService.connected()).thenReturn(true);
        when(systemConfigService.getDecimal("cashflow.payroll-employer-burden-rate", BigDecimal.ZERO)).thenReturn(BigDecimal.ZERO);
        PayrollStatementDto payroll = new PayrollStatementDto();
        payroll.setGrossAmount(new BigDecimal("300000"));
        when(freeeIntegrationService.statements(anyInt(), anyInt(), eq("salary"))).thenReturn(List.of(payroll));

        // Setup Invoices
        Invoice inv1 = new Invoice();
        inv1.setId(1L);
        inv1.setTotal(new BigDecimal("800000"));
        inv1.setDueDate(LocalDate.of(2026, 8, 31));
        inv1.setStatus("送付済"); // Not 入金済

        Invoice inv2 = new Invoice();
        inv2.setId(2L);
        inv2.setTotal(new BigDecimal("500000"));
        inv2.setDueDate(LocalDate.of(2026, 9, 30));
        inv2.setStatus("未送付");

        Invoice invOverdue = new Invoice();
        invOverdue.setId(3L);
        invOverdue.setTotal(new BigDecimal("200000"));
        invOverdue.setDueDate(LocalDate.of(2026, 7, 31)); // Overdue (before fromMonth=8)
        invOverdue.setStatus("未送付");

        when(invoiceMapper.selectList(any())).thenReturn(List.of(inv1, inv2, invOverdue));

        // Setup InvoicePayments
        InvoicePayment payment = new InvoicePayment();
        payment.setInvoiceId(1L);
        payment.setAmount(new BigDecimal("100000"));
        payment.setFee(new BigDecimal("500"));
        when(invoicePaymentMapper.selectList(any())).thenReturn(List.of(payment));

        // Setup BpPayments
        BpPaymentListDto bp1 = new BpPaymentListDto();
        bp1.setId(1L);
        bp1.setWorkMonth("2026-07"); // site = 1 => payment month is 2026-08
        bp1.setAmount(new BigDecimal("150000"));

        BpPaymentListDto bpOverdue = new BpPaymentListDto();
        bpOverdue.setId(2L);
        bpOverdue.setWorkMonth("2026-06"); // site = 1 => payment month is 2026-07, should be merged into 2026-08 (first month)
        bpOverdue.setAmount(new BigDecimal("100000"));

        when(bpPaymentMapper.selectListWithDetails(isNull(), eq("未払"))).thenReturn(List.of(bp1, bpOverdue));

        // Run
        YearMonth from = YearMonth.of(2026, 8);
        CashFlowForecastDto result = service.forecast(from, 2, null);

        // Verify Months
        assertEquals(2, result.getMonths().size());
        
        CashFlowForecastDto.CashFlowMonthDto m1 = result.getMonths().get(0);
        assertEquals("2026-08", m1.getMonth());
        // Inflow: 800000 (inv1) - 100500 (paid) + 200000 (overdue) = 899500
        assertEquals(new BigDecimal("899500"), m1.getInflow());
        // Outflow: BPは税込 165000 + 110000 (#1565) + 300000 (Payroll) + 200000 (Fixed) = 775000
        assertEquals(new BigDecimal("775000"), m1.getOutflow());
        // Net: 899500 - 775000 = 124500
        assertEquals(new BigDecimal("124500"), m1.getNet());
        // Balance: 1000000 + 124500 = 1124500
        assertEquals(new BigDecimal("1124500"), m1.getBalance());

        CashFlowForecastDto.CashFlowMonthDto m2 = result.getMonths().get(1);
        assertEquals("2026-09", m2.getMonth());
        // Inflow: 500000 (inv2)
        assertEquals(new BigDecimal("500000"), m2.getInflow());
        // Outflow: 0 (BP) + 300000 (Payroll) + 200000 (Fixed) = 500000
        assertEquals(new BigDecimal("500000"), m2.getOutflow());
        // Net: 0
        assertEquals(new BigDecimal("0"), m2.getNet());
        // Balance: 1124500 - 0 = 1124500
        assertEquals(new BigDecimal("1124500"), m2.getBalance());
        
        verifyNoInteractions(notificationService);
    }

    @Test
    void scopedForecastDoesNotReadCompanyWideCashflowSettings() {
        when(freeeIntegrationService.connected()).thenReturn(false);
        when(invoiceMapper.selectList(any())).thenReturn(List.of());
        when(bpPaymentMapper.selectListWithDetailsScoped(any(), any(), any(), any(), any(), any()))
                .thenReturn(List.of());

        CashFlowForecastScope scope = new CashFlowForecastScope(false,
                List.of(10L), List.of(20L), List.of(30L), List.of(40L), List.of(50L),
                LocalDate.of(2026, 8, 28));
        CashFlowForecastDto result = service.forecast(YearMonth.of(2026, 8), 1,
                new BigDecimal("999999"), scope);

        assertEquals(BigDecimal.ZERO, result.getMonths().get(0).getBalance());
        assertEquals(BigDecimal.ZERO, result.getMonths().get(0).getFixedCost());
        assertEquals(BigDecimal.ZERO, result.getAlertThreshold());
        verify(systemConfigService, never()).getDecimal(anyString(), any());
        verify(systemConfigService, never()).getInt(anyString(), anyInt());
    }

    /**
     * 残高が警戒ラインを割っても forecast は通知を発行しない（参照は副作用を持たない）。
     * 資金ショート警告の発行は NotificationGenerateService.cashflowAlert() の日次バッチが担う。
     */
    @Test
    void 残高が閾値を割ってもforecastは通知しない() {
        when(systemConfigService.getDecimal("cashflow.opening-balance", BigDecimal.ZERO)).thenReturn(new BigDecimal("100000"));
        when(systemConfigService.getDecimal("cashflow.fixed-cost", BigDecimal.ZERO)).thenReturn(new BigDecimal("500000"));
        when(systemConfigService.getDecimal("cashflow.alert-threshold", BigDecimal.ZERO)).thenReturn(new BigDecimal("0"));
        when(systemConfigService.getInt("cashflow.bp-payment-site-months", 1)).thenReturn(1);
        when(systemConfigService.getDecimal("cashflow.payroll-estimate", BigDecimal.ZERO)).thenReturn(BigDecimal.ZERO);

        when(freeeIntegrationService.connected()).thenReturn(false);
        when(invoiceMapper.selectList(any())).thenReturn(List.of());
        when(bpPaymentMapper.selectListWithDetails(any(), any())).thenReturn(List.of());

        YearMonth from = YearMonth.of(2026, 8);
        CashFlowForecastDto result = service.forecast(from, 1, null);

        // Balance will be 100000 - 500000 = -400000 < 0
        assertEquals(new BigDecimal("-400000"), result.getMonths().get(0).getBalance());

        verifyNoInteractions(notificationService);
        verifyNoInteractions(sysUserMapper);
    }
    
    @Test
    void testSimulationSuppressesAlerts() {
        when(systemConfigService.getDecimal("cashflow.fixed-cost", BigDecimal.ZERO)).thenReturn(new BigDecimal("500000"));
        when(systemConfigService.getDecimal("cashflow.alert-threshold", BigDecimal.ZERO)).thenReturn(new BigDecimal("0"));
        when(systemConfigService.getInt("cashflow.bp-payment-site-months", 1)).thenReturn(1);
        when(systemConfigService.getDecimal("cashflow.payroll-estimate", BigDecimal.ZERO)).thenReturn(BigDecimal.ZERO);
        
        when(freeeIntegrationService.connected()).thenReturn(false);
        when(invoiceMapper.selectList(any())).thenReturn(List.of());
        when(bpPaymentMapper.selectListWithDetails(any(), any())).thenReturn(List.of());

        // Do not mock sysUserMapper because it should not be called

        YearMonth from = YearMonth.of(2026, 8);
        // Simulation mode with custom opening balance
        CashFlowForecastDto result = service.forecast(from, 1, new BigDecimal("100000"));

        // Balance will be 100000 - 500000 = -400000 < 0
        assertEquals(new BigDecimal("-400000"), result.getMonths().get(0).getBalance());
        
        // Ensure NO notification
        verify(notificationService, times(0)).publishToUser(any(), anyString(), anyString(), anyString(), anyString(), anyString());
    }

    /**
     * 多重下請けのBP支払は、子レイヤの金額が親の内訳（親 amount − Σ子 amount = マージン）に過ぎない。
     * 自社の実キャッシュアウトはルート行のみなので、子レイヤを二重計上しないこと。
     */
    @Test
    void testMultiLayerBpPaymentOnlyCountsRootLayer() {
        when(systemConfigService.getDecimal("cashflow.opening-balance", BigDecimal.ZERO)).thenReturn(BigDecimal.ZERO);
        when(systemConfigService.getDecimal("cashflow.fixed-cost", BigDecimal.ZERO)).thenReturn(BigDecimal.ZERO);
        when(systemConfigService.getDecimal("cashflow.alert-threshold", BigDecimal.ZERO)).thenReturn(new BigDecimal("-99999999"));
        when(systemConfigService.getInt("cashflow.bp-payment-site-months", 1)).thenReturn(1);
        when(systemConfigService.getDecimal("cashflow.payroll-estimate", BigDecimal.ZERO)).thenReturn(BigDecimal.ZERO);
        when(freeeIntegrationService.connected()).thenReturn(false);
        when(invoiceMapper.selectList(any())).thenReturn(List.of());

        // 1次請(ルート)への支払 500,000。これが自社の実支出。
        BpPaymentListDto root = new BpPaymentListDto();
        root.setId(1L);
        root.setWorkMonth("2026-07");
        root.setAmount(new BigDecimal("500000"));
        root.setLayerOrder(1);

        // 2次請への支払 400,000。1次請が払うものなので自社のCFには乗らない。
        BpPaymentListDto child = new BpPaymentListDto();
        child.setId(2L);
        child.setWorkMonth("2026-07");
        child.setAmount(new BigDecimal("400000"));
        child.setLayerOrder(2);
        child.setParentPaymentId(1L);

        when(bpPaymentMapper.selectListWithDetails(isNull(), eq("未払"))).thenReturn(List.of(root, child));

        CashFlowForecastDto result = service.forecast(YearMonth.of(2026, 8), 1, null);

        // 900,000 ではなくルートのみ。実キャッシュアウトは税込550,000円（#1565）
        assertEquals(new BigDecimal("550000"), result.getMonths().get(0).getBpPaymentTotal());
        assertEquals(new BigDecimal("550000"), result.getMonths().get(0).getOutflow());
    }

    /**
     * 要件1.4: 起点月の売上の集計基準が全社KPI（MonthlyRevenueCalcService）と突合すること。
     * 請求書は確定実績の billing_amount から生成されるため、当月請求分の税抜合計と
     * KPI売上（確定実績優先・準備中除外）は一致し、差分0になる。
     */
    @Test
    void testReconciliationMatchesDashboardKpi() {
        when(systemConfigService.getDecimal("cashflow.opening-balance", BigDecimal.ZERO)).thenReturn(BigDecimal.ZERO);
        when(systemConfigService.getDecimal("cashflow.fixed-cost", BigDecimal.ZERO)).thenReturn(BigDecimal.ZERO);
        when(systemConfigService.getDecimal("cashflow.alert-threshold", BigDecimal.ZERO)).thenReturn(new BigDecimal("-99999999"));
        when(systemConfigService.getInt("cashflow.bp-payment-site-months", 1)).thenReturn(1);
        when(systemConfigService.getDecimal("cashflow.payroll-estimate", BigDecimal.ZERO)).thenReturn(BigDecimal.ZERO);
        when(freeeIntegrationService.connected()).thenReturn(false);
        when(bpPaymentMapper.selectListWithDetails(any(), any())).thenReturn(List.of());

        YearMonth from = YearMonth.of(2026, 8);

        // 稼動中契約 + 当月の確定実績（billing_amount 800,000）→ KPI売上 800,000
        Contract contract = new Contract();
        contract.setId(10L);
        contract.setStatus("稼動中");
        contract.setStartDate(LocalDate.of(2026, 1, 1));
        contract.setSellingPrice(new BigDecimal("700000")); // 確定実績があるので使われない
        when(contractMapper.selectListForTenant(any(), any())).thenReturn(List.of(contract));

        WorkRecord confirmed = new WorkRecord();
        confirmed.setContractId(10L);
        confirmed.setWorkMonth("2026-08");
        confirmed.setStatus("確定");
        confirmed.setBillingAmount(new BigDecimal("800000"));
        confirmed.setPaymentAmount(new BigDecimal("600000"));
        when(workRecordMapper.selectConfirmedByWorkMonthsForTenant(any(), any())).thenReturn(List.of(confirmed));

        // 上記実績から生成された請求書（税抜 800,000 / 税込 880,000、支払期限は翌月末）
        Invoice invoice = new Invoice();
        invoice.setId(1L);
        invoice.setBillingMonth("2026-08");
        invoice.setSubtotal(new BigDecimal("800000"));
        invoice.setTotal(new BigDecimal("880000"));
        invoice.setDueDate(LocalDate.of(2026, 9, 30));
        invoice.setStatus("送付済");
        when(invoiceMapper.selectList(any())).thenReturn(List.of(invoice));

        CashFlowForecastDto result = service.forecast(from, 2, null);

        CashFlowForecastDto.ReconciliationDto rec = result.getReconciliation();
        assertEquals("2026-08", rec.getMonth());
        assertEquals(new BigDecimal("800000"), rec.getKpiSales());
        assertEquals(new BigDecimal("800000"), rec.getInvoicedSubtotal());
        assertEquals(0, rec.getDifference().signum(), "全社KPI売上と当月請求(税抜)は一致すべき");

        // 発生は8月でも入金予定は支払期限の9月（税込）に立つ、という時間差がCFの本質。
        assertEquals(0, result.getMonths().get(0).getInflow().signum());
        assertEquals(new BigDecimal("880000"), result.getMonths().get(1).getInflow());
    }

    /** 給与は総支給ベース＋事業主負担率の上乗せで計上すること。 */
    @Test
    void testPayrollUsesGrossPlusEmployerBurden() {
        when(systemConfigService.getDecimal("cashflow.opening-balance", BigDecimal.ZERO)).thenReturn(BigDecimal.ZERO);
        when(systemConfigService.getDecimal("cashflow.fixed-cost", BigDecimal.ZERO)).thenReturn(BigDecimal.ZERO);
        when(systemConfigService.getDecimal("cashflow.alert-threshold", BigDecimal.ZERO)).thenReturn(new BigDecimal("-99999999"));
        when(systemConfigService.getInt("cashflow.bp-payment-site-months", 1)).thenReturn(1);
        when(systemConfigService.getDecimal("cashflow.payroll-employer-burden-rate", BigDecimal.ZERO)).thenReturn(new BigDecimal("15"));
        when(invoiceMapper.selectList(any())).thenReturn(List.of());
        when(bpPaymentMapper.selectListWithDetails(any(), any())).thenReturn(List.of());

        when(freeeIntegrationService.connected()).thenReturn(true);
        PayrollStatementDto statement = new PayrollStatementDto();
        statement.setGrossAmount(new BigDecimal("1000000"));
        statement.setNetAmount(new BigDecimal("800000")); // 手取りではなく総支給を使うこと
        when(freeeIntegrationService.statements(anyInt(), anyInt(), eq("salary"))).thenReturn(List.of(statement));

        CashFlowForecastDto result = service.forecast(YearMonth.of(2026, 8), 1, null);

        // 1,000,000 + 15% = 1,150,000
        assertEquals(new BigDecimal("1150000"), result.getMonths().get(0).getPayrollTotal());
    }

    // ============ HFP-01-009: 給与推定の優先順位（design §14） ============

    private void setUpCashFlowBase() {
        when(systemConfigService.getDecimal("cashflow.opening-balance", BigDecimal.ZERO)).thenReturn(BigDecimal.ZERO);
        when(systemConfigService.getDecimal("cashflow.fixed-cost", BigDecimal.ZERO)).thenReturn(BigDecimal.ZERO);
        when(systemConfigService.getDecimal("cashflow.alert-threshold", BigDecimal.ZERO)).thenReturn(new BigDecimal("-99999999"));
        when(systemConfigService.getInt("cashflow.bp-payment-site-months", 1)).thenReturn(1);
        when(invoiceMapper.selectList(any())).thenReturn(List.of());
        when(bpPaymentMapper.selectListWithDetails(any(), any())).thenReturn(List.of());
        when(freeeIntegrationService.connected()).thenReturn(true);
    }

    private PayrollStatementDto statement(BigDecimal gross, BigDecimal employerShare) {
        PayrollStatementDto s = new PayrollStatementDto();
        s.setGrossAmount(gross);
        s.setEmployerShareAmount(employerShare);
        return s;
    }

    private YearMonth lastMonth() {
        return YearMonth.now().minusMonths(1);
    }

    /** 会社負担実額がその月全体で完全な場合だけ実額を使う（design §14-2）。 */
    @Test
    void 会社負担実額が全件揃う月は実額を使う() {
        setUpCashFlowBase();
        YearMonth ym = lastMonth();
        when(freeeIntegrationService.statements(eq(ym.getYear()), eq(ym.getMonthValue()), eq("salary")))
                .thenReturn(List.of(
                        statement(new BigDecimal("1000000"), new BigDecimal("80000")),
                        statement(new BigDecimal("2000000"), new BigDecimal("160000"))));

        CashFlowForecastDto result = service.forecast(YearMonth.of(2026, 8), 1, null);

        // 3,000,000 + 240,000 = 3,240,000（率15%は使われない）
        assertEquals(new BigDecimal("3240000"), result.getMonths().get(0).getPayrollTotal());
    }

    /** 会社負担実額が一部でも欠ける月は実額を使わず設定率で推定する（design §14-3）。 */
    @Test
    void 会社負担実額が不完全なら設定率で推定する() {
        setUpCashFlowBase();
        when(systemConfigService.getDecimal("cashflow.payroll-employer-burden-rate", BigDecimal.ZERO))
                .thenReturn(new BigDecimal("10"));
        YearMonth ym = lastMonth();
        when(freeeIntegrationService.statements(eq(ym.getYear()), eq(ym.getMonthValue()), eq("salary")))
                .thenReturn(List.of(
                        statement(new BigDecimal("1000000"), new BigDecimal("80000")),
                        statement(new BigDecimal("2000000"), null))); // 会社負担欠落

        CashFlowForecastDto result = service.forecast(YearMonth.of(2026, 8), 1, null);

        // 3,000,000 + 10% = 3,300,000
        assertEquals(new BigDecimal("3300000"), result.getMonths().get(0).getPayrollTotal());
    }

    /** 直近月が全件計算中（gross null）なら2か月前の確定値を試す（design §14-4）。 */
    @Test
    void 直近月が計算中なら2か月前を試す() {
        setUpCashFlowBase();
        when(systemConfigService.getDecimal("cashflow.payroll-employer-burden-rate", BigDecimal.ZERO))
                .thenReturn(BigDecimal.ZERO);
        YearMonth ym1 = lastMonth();
        YearMonth ym2 = ym1.minusMonths(1);
        when(freeeIntegrationService.statements(eq(ym1.getYear()), eq(ym1.getMonthValue()), eq("salary")))
                .thenReturn(List.of(statement(null, null)));
        when(freeeIntegrationService.statements(eq(ym2.getYear()), eq(ym2.getMonthValue()), eq("salary")))
                .thenReturn(List.of(statement(new BigDecimal("500000"), null)));

        CashFlowForecastDto result = service.forecast(YearMonth.of(2026, 8), 1, null);

        assertEquals(new BigDecimal("500000"), result.getMonths().get(0).getPayrollTotal());
    }

    /** 直近月・2か月前とも計算中なら設定値へfallback（design §14-5）。 */
    @Test
    void 両月とも計算中なら設定値へfallbackする() {
        setUpCashFlowBase();
        when(systemConfigService.getDecimal("cashflow.payroll-estimate", BigDecimal.ZERO))
                .thenReturn(new BigDecimal("700000"));
        YearMonth ym1 = lastMonth();
        YearMonth ym2 = ym1.minusMonths(1);
        when(freeeIntegrationService.statements(eq(ym1.getYear()), eq(ym1.getMonthValue()), eq("salary")))
                .thenReturn(List.of(statement(null, null)));
        when(freeeIntegrationService.statements(eq(ym2.getYear()), eq(ym2.getMonthValue()), eq("salary")))
                .thenReturn(List.of(statement(null, null)));

        CashFlowForecastDto result = service.forecast(YearMonth.of(2026, 8), 1, null);

        assertEquals(new BigDecimal("700000"), result.getMonths().get(0).getPayrollTotal());
    }

    /** 直近月0件なら2か月前を試し、それも0件なら設定値（design §14-4/5）。 */
    @Test
    void 直近月0件なら2か月前を試し0件なら設定値() {
        setUpCashFlowBase();
        when(systemConfigService.getDecimal("cashflow.payroll-estimate", BigDecimal.ZERO))
                .thenReturn(new BigDecimal("800000"));
        YearMonth ym1 = lastMonth();
        YearMonth ym2 = ym1.minusMonths(1);
        when(freeeIntegrationService.statements(eq(ym1.getYear()), eq(ym1.getMonthValue()), eq("salary")))
                .thenReturn(List.of());
        when(freeeIntegrationService.statements(eq(ym2.getYear()), eq(ym2.getMonthValue()), eq("salary")))
                .thenReturn(List.of());

        CashFlowForecastDto result = service.forecast(YearMonth.of(2026, 8), 1, null);

        assertEquals(new BigDecimal("800000"), result.getMonths().get(0).getPayrollTotal());
    }

    /** 給与0円が正式値である月は0円のまま返し、設定値へfallbackしない。 */
    @Test
    void 給与0円は正式値として0円を返す() {
        setUpCashFlowBase();
        when(systemConfigService.getDecimal("cashflow.payroll-employer-burden-rate", BigDecimal.ZERO))
                .thenReturn(BigDecimal.ZERO);
        YearMonth ym = lastMonth();
        when(freeeIntegrationService.statements(eq(ym.getYear()), eq(ym.getMonthValue()), eq("salary")))
                .thenReturn(List.of(statement(BigDecimal.ZERO, null)));

        CashFlowForecastDto result = service.forecast(YearMonth.of(2026, 8), 1, null);

        assertEquals(BigDecimal.ZERO, result.getMonths().get(0).getPayrollTotal());
    }

    /** 外部障害はこれ以上試行せず設定値へfallbackし、前月→2か月前の順に試行が終わる。 */
    @Test
    void 外部障害は設定値へfallbackする() {
        setUpCashFlowBase();
        when(systemConfigService.getDecimal("cashflow.payroll-estimate", BigDecimal.ZERO))
                .thenReturn(new BigDecimal("650000"));
        YearMonth ym1 = lastMonth();
        when(freeeIntegrationService.statements(eq(ym1.getYear()), eq(ym1.getMonthValue()), eq("salary")))
                .thenThrow(new com.ses.common.exception.BusinessException(503, "error.payroll.providerUnavailable"));

        CashFlowForecastDto result = service.forecast(YearMonth.of(2026, 8), 1, null);

        assertEquals(new BigDecimal("650000"), result.getMonths().get(0).getPayrollTotal());
    }
}
