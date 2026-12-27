package com.ses.controller.api;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.dto.billing.CashFlowForecastDto;
import com.ses.dto.export.ContractExportDto;
import com.ses.dto.invoice.AgingReportDto;
import com.ses.entity.Asset;
import com.ses.entity.Engineer;
import com.ses.entity.Project;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.mapper.WorkRecordMapper;
import com.ses.service.AssetAssignmentService;
import com.ses.service.AssetEventService;
import com.ses.service.AssetLostIncidentService;
import com.ses.service.AssetScopeService;
import com.ses.service.AssetService;
import com.ses.service.EngineerService;
import com.ses.service.ProjectService;
import com.ses.service.RetentionRiskService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.billing.CashFlowForecastService;
import com.ses.service.billing.MonthlyRevenueCalcService;
import com.ses.service.csv.EngineerCsvService;
import com.ses.service.csv.impl.EngineerCsvServiceImpl;
import com.ses.service.export.ExcelExportService;
import com.ses.service.security.AuthorizationService;
import com.ses.service.security.DataScopeService;
import com.ses.service.security.LegalEntityContextService;
import com.ses.service.security.OrganizationScopeService;
import com.ses.service.security.TenantOwnershipResolver;
import jakarta.validation.Validation;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #1031: 要員・契約・案件・資産・売掛エイジング・資金繰り・月次売上の出力は、画面の表示言語に依らず
 * 見出し・シート名・合計行・区分の表示名が日本語であること。同じ controller の画面向けの文言は表示言語に従うこと。
 */
class ExportJapaneseFixedIssue1031Test {

    private static final String ENGINEER_CSV_HEADER =
            "氏名,フリガナ,イニシャル,性別,雇用形態,稼働状態,希望単価,経験年数,最寄り駅,日本語レベル,備考,退社日";

    private final ResourceBundleMessageSource messageSource = messageSource();

    private static ResourceBundleMessageSource messageSource() {
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasename("messages");
        source.setDefaultEncoding(StandardCharsets.UTF_8.name());
        source.setFallbackToSystemLocale(false);
        return source;
    }

    @BeforeAll
    static void initTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(
                new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""), Project.class);
    }

    @BeforeEach
    void setTenant() {
        AccountingTenantContextHolder.setTenantId("default");
    }

    @AfterEach
    void reset() {
        LocaleContextHolder.resetLocaleContext();
        AccountingTenantContextHolder.clear();
    }

    private <T> T inject(T target) {
        ReflectionTestUtils.setField(target, "messageSource", messageSource);
        return target;
    }

    private static void screenLanguage(String tag) {
        LocaleContextHolder.setLocale(Locale.forLanguageTag(tag));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ja", "en", "zh-CN", "ko"})
    void 要員CSVは日本語で再取込できる(String tag) {
        EngineerService engineerService = mock(EngineerService.class);
        when(engineerService.save(any(Engineer.class))).thenReturn(true);
        LegalEntityContextService legal = mock(LegalEntityContextService.class);
        when(legal.requireCurrentLegalEntityId()).thenReturn(1L);
        EngineerCsvServiceImpl service = inject(new EngineerCsvServiceImpl(engineerService,
                Validation.buildDefaultValidatorFactory().getValidator()));
        ReflectionTestUtils.setField(service, "legalEntityContextService", legal);

        screenLanguage(tag);
        byte[] csv = service.exportCsv(engineers());

        assertThat(lines(csv)).containsExactly(ENGINEER_CSV_HEADER,
                "山田太郎,,,男性,正社員,稼働中,,,,,,",
                "鈴木花子,,,女性,契約社員,待機,,,,,,2026-12-01",
                "佐藤次郎,,,,BP,離任予定,,,,,,",
                "高橋三郎,,,,,提案中,,,,,,");

        assertThat(service.importCsv(new ByteArrayInputStream(csv)).getSuccessCount()).isEqualTo(4);
        ArgumentCaptor<Engineer> saved = ArgumentCaptor.forClass(Engineer.class);
        verify(engineerService, times(4)).save(saved.capture());
        assertThat(saved.getAllValues()).extracting(Engineer::getStatus)
                .containsExactly("稼動中", "Bench", "退場予定", "提案中");
        assertThat(saved.getAllValues()).extracting(Engineer::getEmploymentType)
                .containsExactly("正社員", "契約社員", "BP", null);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ja", "en", "zh-CN", "ko"})
    void 要員Excelは日本語(String tag) throws Exception {
        ExcelExportService service = inject(new ExcelExportService());
        ByteArrayOutputStream streamed = new ByteArrayOutputStream();

        screenLanguage(tag);
        service.streamEngineers(engineers(), streamed);

        for (byte[] xlsx : List.of(streamed.toByteArray(), service.exportEngineers(engineers()))) {
            assertThat(sheet(xlsx)).containsExactly("要員一覧",
                    "氏名|フリガナ|稼働状態|雇用形態|経験年数|希望単価|稼働可能日|退社日",
                    "山田太郎||稼働中|正社員||||",
                    "鈴木花子||待機|契約社員||||2026/12/01",
                    "佐藤次郎||離任予定|BP||||",
                    "高橋三郎||提案中|||||");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"ja", "en", "zh-CN", "ko"})
    void 契約Excelは日本語(String tag) throws Exception {
        ExcelExportService service = inject(new ExcelExportService());
        List<ContractExportDto> rows = List.of(
                contract("C-1", "準委任", "稼動中"), contract("C-2", "請負", "準備中"),
                contract("C-3", "派遣", "終了"), contract("C-4", "準委任", "解約"));
        ByteArrayOutputStream streamed = new ByteArrayOutputStream();

        screenLanguage(tag);
        service.streamContracts(rows, streamed);

        for (byte[] xlsx : List.of(streamed.toByteArray(), service.exportContracts(rows))) {
            assertThat(sheet(xlsx)).containsExactly("契約一覧",
                    "契約番号|要員名|案件名|顧客名|契約形態|契約開始日|契約終了日|売上単価|原価|ステータス",
                    "C-1||||準委任|||||稼働中",
                    "C-2||||請負|||||準備中",
                    "C-3||||派遣|||||終了",
                    "C-4||||準委任|||||解約");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"ja", "en", "zh-CN", "ko"})
    void 案件CSVは日本語で取込の誤りの文言は画面の言語(String tag) throws Exception {
        ProjectService projectService = mock(ProjectService.class);
        List<Project> rows = List.of(project(4L, "募集中", "通常"), project(3L, "選考中", "急募"),
                project(2L, "充足", "高利益"), project(1L, "クローズ", null));
        when(projectService.count(any())).thenReturn(4L);
        when(projectService.list(org.mockito.ArgumentMatchers.<Wrapper<Project>>any())).thenReturn(rows);
        OrganizationScopeService organizationScope = mock(OrganizationScopeService.class);
        when(organizationScope.hasFullAccess()).thenReturn(true);
        TenantOwnershipResolver ownership = mock(TenantOwnershipResolver.class);
        when(ownership.resolveCustomerIds("default")).thenReturn(Set.of(1L));
        com.ses.service.security.ProjectAccessService projectAccess =
                mock(com.ses.service.security.ProjectAccessService.class);
        when(projectAccess.viewableProjectIds()).thenReturn(null);
        CsvApiController controller = new CsvApiController(mock(EngineerService.class), projectService,
                mock(EngineerCsvService.class), mock(RetentionRiskService.class), mock(DataScopeService.class),
                organizationScope, ownership, projectAccess, messageSource);
        controller.initializeExportLimits();

        screenLanguage(tag);
        MockHttpServletResponse response = new MockHttpServletResponse();
        controller.exportProjects(null, null, null, null, response);

        assertThat(lines(response.getContentAsByteArray())).containsExactly(
                "案件名,商流,ステータス,優先度,単価下限,単価上限,勤務地,開始予定日,終了予定日",
                "案件4,,募集中,通常,,,,,", "案件3,,選考中,急募,,,,,",
                "案件2,,充足,高利益,,,,,", "案件1,,クローズ,,,,,,");

        // 画面に返す文言は、今までどおり画面の言語に従う。
        assertThat(controller.importEngineers(null).getMessage())
                .isEqualTo(messageSource.getMessage("error.csv.emptyFile", null, Locale.forLanguageTag(tag)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ja", "en", "zh-CN", "ko"})
    void 資産CSVは日本語(String tag) throws Exception {
        List<Asset> assets = new ArrayList<>();
        String[][] codes = {{"PC", "IN_STOCK"}, {"MONITOR", "ASSIGNED"}, {"SMARTPHONE", "UNDER_MAINTENANCE"},
                {"TABLET", "LOST"}, {"SECURITY_KEY", "DISPOSED"}, {"OTHER", "RESERVED"}, {"PC", "UNKNOWN_CODE"}};
        for (String[] code : codes) {
            Asset asset = new Asset();
            asset.setCategory(code[0]);
            asset.setStatus(code[1]);
            assets.add(asset);
        }
        Page<Asset> page = new Page<>(1, 10000, assets.size());
        page.setRecords(assets);
        AssetService assetService = mock(AssetService.class);
        when(assetService.searchAssetsScoped(anyInt(), anyInt(), any(), any(), any(), any(), any()))
                .thenReturn(page);
        AssetApiController controller = inject(new AssetApiController(assetService, mock(AssetEventService.class),
                mock(AssetAssignmentService.class), mock(AssetLostIncidentService.class),
                mock(AssetScopeService.class)));

        screenLanguage(tag);
        MockHttpServletResponse response = new MockHttpServletResponse();
        controller.exportCsv(null, null, null, null, response);

        List<String> lines = lines(response.getContentAsByteArray());
        assertThat(lines.get(0)).isEqualTo(
                "資産タグ,資産名称,区分,シリアルNo,ステータス,保管場所,取得日,取得価格,保証満了日,リース満了日,備考");
        assertThat(lines.subList(1, lines.size())).extracting(line -> line.replace("\"", "").split(",", -1))
                .extracting(columns -> columns[2] + "/" + columns[4])
                .containsExactly("PC/保管中 (貸出可)", "ディスプレイ/貸与中", "スマートフォン/修理/保守中",
                        "タブレット/紛失", "セキュリティキー/廃棄済", "その他/予約済", "PC/その他");
    }

    @ParameterizedTest
    @ValueSource(strings = {"ja", "en", "zh-CN", "ko"})
    void 売掛エイジングExcelは日本語(String tag) throws Exception {
        AgingReportDto.Row row = new AgingReportDto.Row();
        row.setCustomerName("顧客A");
        row.add("unsent", BigDecimal.TEN);
        AgingReportDto.Row total = new AgingReportDto.Row();
        total.add("unsent", BigDecimal.TEN);
        AgingReportDto report = new AgingReportDto();
        report.setRows(List.of(row));
        report.setTotal(total);

        screenLanguage(tag);
        List<String> sheet = sheet(inject(new ExcelExportService()).exportAging(report));

        assertThat(sheet).hasSize(4);
        assertThat(sheet.get(0)).isEqualTo("エイジングレポート");
        assertThat(sheet.get(1))
                .isEqualTo("顧客名|未送付|期限内|1-30日|31-60日|61-90日|91日以上|期限未設定|残高計");
        assertThat(sheet.get(2)).startsWith("顧客A|10|");
        assertThat(sheet.get(3)).startsWith("合計|10|");
    }

    @ParameterizedTest
    @ValueSource(strings = {"ja", "en", "zh-CN", "ko"})
    void 資金繰りCSVは日本語(String tag) throws Exception {
        for (boolean scoped : new boolean[]{false, true}) {
            CashFlowForecastDto.CashFlowMonthDto month = new CashFlowForecastDto.CashFlowMonthDto();
            month.setMonth("2026-04");
            month.setInflow(BigDecimal.TEN);
            month.setBpPaymentTotal(BigDecimal.ONE);
            month.setPayrollTotal(BigDecimal.ONE);
            month.setFixedCost(BigDecimal.ONE);
            month.setOutflow(BigDecimal.valueOf(3));
            month.setNet(BigDecimal.valueOf(7));
            month.setBalance(BigDecimal.valueOf(100));
            CashFlowForecastDto.ReconciliationDto reconciliation = new CashFlowForecastDto.ReconciliationDto();
            reconciliation.setMonth("2026-04");
            reconciliation.setKpiSales(BigDecimal.TEN);
            reconciliation.setInvoicedSubtotal(BigDecimal.TEN);
            reconciliation.setDifference(BigDecimal.ZERO);
            reconciliation.setScoped(scoped);
            CashFlowForecastDto dto = new CashFlowForecastDto();
            dto.setMonths(List.of(month));
            dto.setReconciliation(reconciliation);
            CashFlowForecastService forecastService = mock(CashFlowForecastService.class);
            when(forecastService.forecast(any(), anyInt(), any())).thenReturn(dto);

            screenLanguage(tag);
            MockHttpServletResponse response = new MockHttpServletResponse();
            inject(new CashFlowApiController(forecastService)).export(null, 6, null, response);

            assertThat(lines(response.getContentAsByteArray())).containsExactly(
                    "年月,入金予定,支払予定(BP),支払予定(給与),支払予定(固定費),支払予定(計),ネットキャッシュ,残高見込み",
                    "2026-04,10,1,1,1,3,7,100", "",
                    "集計基準突合(起点月)," + (scoped ? "閲覧範囲KPI売上(税抜)" : "全社KPI売上(税抜)")
                            + ",当月請求(税抜),差分",
                    "2026-04,10,10,0");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"ja", "en", "zh-CN", "ko"})
    void 月次売上Excelは対象月の値も日本語(String tag) throws Exception {
        MonthlyRevenueCalcService calc = mock(MonthlyRevenueCalcService.class);
        when(calc.calc(any(), any(), any()))
                .thenReturn(new MonthlyRevenueCalcService.MonthlyAmount(100L, 40L, true))
                .thenReturn(new MonthlyRevenueCalcService.MonthlyAmount(100L, 40L, false));
        OrganizationScopeService organizationScope = mock(OrganizationScopeService.class);
        when(organizationScope.hasFullAccess()).thenReturn(true);
        ExportApiController controller = inject(new ExportApiController(mock(EngineerService.class),
                mock(ContractMapper.class), mock(ProjectMapper.class), mock(CustomerMapper.class),
                mock(WorkRecordMapper.class), inject(new ExcelExportService()), mock(AuthorizationService.class),
                calc, mock(DataScopeService.class), organizationScope, mock(RetentionRiskService.class)));

        screenLanguage(tag);
        List<String> sheet = sheet(controller.exportMonthlyRevenue(2026).getBody());

        assertThat(sheet).hasSize(15);
        assertThat(sheet.get(0)).isEqualTo("2026年度 月次売上レポート");
        assertThat(sheet.get(1)).isEqualTo("対象月|売上|粗利|区分");
        assertThat(sheet.get(2)).startsWith("2026年4月|100|").endsWith("|実績");
        assertThat(sheet.get(3)).startsWith("2026年5月|100|").endsWith("|見込み");
        assertThat(sheet.get(14)).startsWith("合計|1,200");
    }

    private static List<Engineer> engineers() {
        List<Engineer> rows = List.of(engineer("山田太郎", "男性", "正社員", "稼動中"),
                engineer("鈴木花子", "女性", "契約社員", "Bench"),
                engineer("佐藤次郎", null, "BP", "退場予定"), engineer("高橋三郎", null, null, "提案中"));
        rows.get(1).setResignedAt(LocalDate.of(2026, 12, 1));
        return rows;
    }

    private static Engineer engineer(String name, String gender, String employmentType, String status) {
        Engineer engineer = new Engineer();
        engineer.setFullName(name);
        engineer.setGender(gender);
        engineer.setEmploymentType(employmentType);
        engineer.setStatus(status);
        return engineer;
    }

    private static ContractExportDto contract(String no, String type, String status) {
        return ContractExportDto.builder().contractNo(no).contractType(type).status(status).build();
    }

    private static Project project(Long id, String status, String priority) {
        Project project = new Project();
        project.setId(id);
        project.setProjectName("案件" + id);
        project.setStatus(status);
        project.setPriority(priority);
        return project;
    }

    /** BOM を除いた行の一覧。 */
    private static List<String> lines(byte[] csv) {
        return new String(csv, StandardCharsets.UTF_8).replace("\uFEFF", "").lines().toList();
    }

    /** 1要素目がシート名、以降は行ごとにセルを「|」で連結した文字列。 */
    private static List<String> sheet(byte[] xlsx) throws Exception {
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(xlsx))) {
            assertThat(workbook.getNumberOfSheets()).isEqualTo(1);
            Sheet sheet = workbook.getSheetAt(0);
            DataFormatter formatter = new DataFormatter(Locale.ROOT);
            int columns = sheet.getRow(0).getLastCellNum();
            List<String> result = new ArrayList<>(List.of(sheet.getSheetName()));
            for (Row row : sheet) {
                List<String> cells = new ArrayList<>();
                for (int i = 0; i < columns; i++) {
                    Cell cell = row.getCell(i);
                    cells.add(cell == null ? "" : formatter.formatCellValue(cell));
                }
                result.add(String.join("|", cells));
            }
            return result;
        }
    }
}
