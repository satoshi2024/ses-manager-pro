package com.ses.service.impl;

import com.lowagie.text.pdf.PdfReader;
import com.ses.config.PdfProperties;
import com.ses.entity.Contract;
import com.ses.entity.Customer;
import com.ses.entity.Engineer;
import com.ses.entity.Project;
import com.ses.entity.WorkRecord;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.mapper.WorkRecordDailyMapper;
import com.ses.mapper.WorkRecordMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.beans.factory.ObjectProvider;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/**
 * 作業報告書PDF（#823）: 共通レイアウトと文書台帳の検索3項目
 * （amount=billingAmount・transactionDate=対象月末・counterparty=顧客）。
 * 支払額・BP名が客先提出物に出ないことも確かめる。
 */
class TimesheetPdfServiceImplTest {

    @BeforeEach
    void bindTenant() {
        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId("default");
    }

    @AfterEach
    void clearTenant() {
        com.ses.service.accounting.AccountingTenantContextHolder.clear();
    }

    @Test
    void generate_台帳3項目が入り支払額やBP名が出ないこと() throws Exception {
        WorkRecord record = new WorkRecord();
        record.setId(5L);
        record.setContractId(9L);
        record.setWorkMonth("2026-11");
        record.setActualHours(new BigDecimal("160.25"));
        record.setBillingAmount(new BigDecimal("900000"));
        record.setPaymentAmount(new BigDecimal("777777"));
        record.setUpdatedAt(java.time.LocalDateTime.of(2026, 12, 20, 10, 0));

        Contract contract = new Contract();
        contract.setId(9L);
        contract.setEngineerId(2L);
        contract.setProjectId(3L);
        contract.setCustomerId(1L);
        contract.setLegalEntityId(500L);
        contract.setCostPrice(new BigDecimal("666666"));

        Engineer engineer = new Engineer();
        engineer.setFullName("山田太郎");
        Project project = new Project();
        project.setProjectName("金融システム開発");
        Customer customer = new Customer();
        customer.setCompanyName("株式会社テスト商事");

        WorkRecordMapper workRecordMapper = Mockito.mock(WorkRecordMapper.class);
        when(workRecordMapper.selectByIdForTenant(eq(5L), any())).thenReturn(record);
        ContractMapper contractMapper = Mockito.mock(ContractMapper.class);
        when(contractMapper.selectByIdForTenant(eq(9L), any())).thenReturn(contract);
        EngineerMapper engineerMapper = Mockito.mock(EngineerMapper.class);
        when(engineerMapper.selectByIdForTenant(eq(2L), any())).thenReturn(engineer);
        ProjectMapper projectMapper = Mockito.mock(ProjectMapper.class);
        when(projectMapper.selectByIdForTenant(eq(3L), any())).thenReturn(project);
        CustomerMapper customerMapper = Mockito.mock(CustomerMapper.class);
        when(customerMapper.selectByIdForTenant(eq(1L), any())).thenReturn(customer);
        WorkRecordDailyMapper dailyMapper = Mockito.mock(WorkRecordDailyMapper.class);
        when(dailyMapper.selectList(any())).thenReturn(List.of());

        ObjectProvider<com.ses.service.DocumentService> provider = Mockito.mock(ObjectProvider.class);
        com.ses.service.DocumentService docService = Mockito.mock(com.ses.service.DocumentService.class);
        when(provider.getIfAvailable()).thenReturn(docService);

        TimesheetPdfServiceImpl service = new TimesheetPdfServiceImpl(
                workRecordMapper, dailyMapper, contractMapper, engineerMapper, projectMapper,
                customerMapper, new com.ses.common.util.PdfFontUtils(new PdfProperties()), provider);

        byte[] bytes = service.generate(5L);
        PdfReader reader = new PdfReader(bytes);
        try {
            String text = new com.lowagie.text.pdf.parser.PdfTextExtractor(reader).getTextFromPage(1);
            assertTrue(text.contains("作業報告書"), text);
            assertTrue(text.contains("株式会社テスト商事"), text);
            assertTrue(text.contains("160.25h"), text);
            assertFalse(text.contains("777,777"), "支払額が出ないこと: " + text);
            assertFalse(text.contains("666,666"), "原価が出ないこと: " + text);
            assertFalse(text.contains("BP"), text);
        } finally {
            reader.close();
        }

        ArgumentCaptor<com.ses.dto.document.DocumentRegisterRequest> captor =
                ArgumentCaptor.forClass(com.ses.dto.document.DocumentRegisterRequest.class);
        Mockito.verify(docService).registerGenerated(captor.capture(), any());
        assertEquals(new BigDecimal("900000"), captor.getValue().getAmount());
        assertEquals(LocalDate.of(2026, 11, 30), captor.getValue().getTransactionDate());
        assertEquals(1L, captor.getValue().getCounterpartyId());
        assertEquals("株式会社テスト商事", captor.getValue().getCounterpartyNameSnapshot());
    }

    @Test
    void generate_langZhでも見出しが中国語になり法定文言は日本語併記されること() throws Exception {
        // #997: ?lang=zh（地域なし）では messages_zh_CN が候補に入らず、
        // 題名・列名などが日本語のままだった
        WorkRecord record = new WorkRecord();
        record.setId(5L);
        record.setContractId(9L);
        record.setWorkMonth("2026-11");
        record.setActualHours(new BigDecimal("160.25"));
        record.setUpdatedAt(java.time.LocalDateTime.of(2026, 12, 20, 10, 0));
        Contract contract = new Contract();
        contract.setId(9L);
        contract.setEngineerId(2L);
        contract.setProjectId(3L);
        contract.setCustomerId(1L);
        Engineer engineer = new Engineer();
        engineer.setFullName("山田太郎");
        Project project = new Project();
        project.setProjectName("金融システム開発");
        Customer customer = new Customer();
        customer.setCompanyName("株式会社テスト商事");

        WorkRecordMapper workRecordMapper = Mockito.mock(WorkRecordMapper.class);
        when(workRecordMapper.selectByIdForTenant(eq(5L), any())).thenReturn(record);
        ContractMapper contractMapper = Mockito.mock(ContractMapper.class);
        when(contractMapper.selectByIdForTenant(eq(9L), any())).thenReturn(contract);
        EngineerMapper engineerMapper = Mockito.mock(EngineerMapper.class);
        when(engineerMapper.selectByIdForTenant(eq(2L), any())).thenReturn(engineer);
        ProjectMapper projectMapper = Mockito.mock(ProjectMapper.class);
        when(projectMapper.selectByIdForTenant(eq(3L), any())).thenReturn(project);
        CustomerMapper customerMapper = Mockito.mock(CustomerMapper.class);
        when(customerMapper.selectByIdForTenant(eq(1L), any())).thenReturn(customer);
        WorkRecordDailyMapper dailyMapper = Mockito.mock(WorkRecordDailyMapper.class);
        when(dailyMapper.selectList(any())).thenReturn(List.of());
        ObjectProvider<com.ses.service.DocumentService> provider = Mockito.mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(Mockito.mock(com.ses.service.DocumentService.class));

        TimesheetPdfServiceImpl service = new TimesheetPdfServiceImpl(
                workRecordMapper, dailyMapper, contractMapper, engineerMapper, projectMapper,
                customerMapper, new com.ses.common.util.PdfFontUtils(new PdfProperties()), provider);
        org.springframework.context.support.ReloadableResourceBundleMessageSource messageSource =
                new org.springframework.context.support.ReloadableResourceBundleMessageSource();
        messageSource.setBasename("classpath:messages");
        messageSource.setDefaultEncoding("UTF-8");
        messageSource.setFallbackToSystemLocale(false);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "messageSource", messageSource);

        byte[] bytes = service.generate(5L, java.util.Locale.forLanguageTag("zh"));
        PdfReader reader = new PdfReader(bytes);
        try {
            String text = new com.lowagie.text.pdf.parser.PdfTextExtractor(reader).getTextFromPage(1);
            assertTrue(text.contains("作业报告书（作業報告書）"), "題名は中国語＋法定日本語併記: " + text);
            assertTrue(text.contains("合同编号"), "情報見出しが中国語: " + text);
            assertTrue(text.contains("开始"), "列名が中国語: " + text);
            assertFalse(text.contains("契約番号"), "日本語見出しが残らない: " + text);
        } finally {
            reader.close();
        }
    }

    private static TimesheetPdfServiceImpl.Labels labels() {
        return new TimesheetPdfServiceImpl.Labels("契約番号", "作業者", "案件名", "作業場所",
                "作業期間", "精算幅", "当社社員", "協力会社",
                "稼働日数 {0}日　合計 {1}　精算幅との差 {2}", "超過", "不足", "範囲内",
                "丸める前 {0}", "特記事項");
    }

    @Test
    void buildModel_全日表示と休日名と精算幅超過と承認者() {
        WorkRecord record = new WorkRecord();
        record.setId(5L);
        record.setWorkMonth("2026-11");
        record.setActualHours(new BigDecimal("190"));
        record.setStatus("確定");
        record.setRemarks("月末に一括レビュー");
        record.setUpdatedAt(java.time.LocalDateTime.of(2026, 12, 1, 10, 0));

        Contract contract = new Contract();
        contract.setContractNo("C-2026-0102");
        contract.setStartDate(LocalDate.of(2026, 11, 1));
        contract.setEndDate(LocalDate.of(2026, 11, 30));
        contract.setWorkLocation("東京都千代田区");
        contract.setSettlementHoursMin(new BigDecimal("140"));
        contract.setSettlementHoursMax(new BigDecimal("180"));

        Engineer engineer = new Engineer();
        engineer.setFullName("山田太郎");
        engineer.setInitialName("Y.T");
        engineer.setEmploymentType("BP");
        Project project = new Project();
        project.setProjectName("基幹刷新");
        Customer customer = new Customer();
        customer.setCompanyName("株式会社テスト商事");

        com.ses.entity.WorkRecordDaily daily = new com.ses.entity.WorkRecordDaily();
        daily.setWorkDate(LocalDate.of(2026, 11, 4));
        daily.setStartTime(java.time.LocalTime.of(9, 0));
        daily.setEndTime(java.time.LocalTime.of(18, 0));
        daily.setBreakMinutes(60);
        daily.setWorkedHours(new BigDecimal("8.00"));
        daily.setRemarks("詳細設計レビュー");

        com.ses.entity.WorkCalendarDay holiday = new com.ses.entity.WorkCalendarDay();
        holiday.setCalendarDate(LocalDate.of(2026, 11, 3));
        holiday.setDayType("法定休日");
        holiday.setDayName("文化の日");

        com.ses.entity.Acceptance acceptance = new com.ses.entity.Acceptance();
        acceptance.setStatus("検収済");
        acceptance.setCustomerContactNameSnapshot("佐藤花子");
        acceptance.setAcceptedAt(java.time.LocalDateTime.of(2026, 12, 2, 9, 0));

        TimesheetPdfServiceImpl.Model model = TimesheetPdfServiceImpl.buildModel(
                record, contract, engineer, project, customer, List.of(daily), acceptance,
                java.util.Map.of(LocalDate.of(2026, 11, 3), holiday), null,
                LocalDate.of(2026, 12, 3), "作業報告書", labels(), java.util.Locale.JAPANESE);

        assertEquals(30, model.rows().size());
        assertEquals("日", model.rows().get(0).weekday());
        assertTrue(model.rows().get(0).holiday());
        assertEquals("文化の日", model.rows().get(2).workContent());
        assertTrue(model.rows().get(2).holiday());
        assertEquals("詳細設計レビュー", model.rows().get(3).workContent());
        assertTrue(model.summaryLine().contains("+10.00h（超過）"), model.summaryLine());
        assertTrue(model.infoLines().get(0).contains("Y.T（協力会社）"), model.infoLines().toString());
        assertFalse(model.infoLines().toString().contains("山田太郎"));
        assertEquals("佐藤花子", model.approval().customerApprover());
        assertTrue(model.approval().customerSystemApproved());
        assertTrue(model.approval().companySystemApproved());
        assertTrue(model.specialNotes().contains("月末に一括レビュー"));
    }

    @Test
    void buildModel_精算単位で丸めた合計と不足() {
        WorkRecord record = new WorkRecord();
        record.setId(6L);
        record.setWorkMonth("2026-11");
        record.setActualHours(new BigDecimal("139.90"));
        Contract contract = new Contract();
        contract.setSettlementHoursMin(new BigDecimal("140"));
        contract.setSettlementHoursMax(new BigDecimal("180"));
        contract.setSettlementUnitMinutes(15);
        TimesheetPdfServiceImpl.Model model = TimesheetPdfServiceImpl.buildModel(
                record, contract, null, null, null, List.of(), null, java.util.Map.of(), null,
                LocalDate.of(2026, 12, 3), "作業報告書", labels(), java.util.Locale.JAPANESE);
        // 139.90h は15分単位で140.00hへ丸まり、範囲内になる（請求の超過控除と一致）
        assertTrue(model.summaryLine().contains("140.00h"), model.summaryLine());
        assertTrue(model.summaryLine().contains("範囲内"), model.summaryLine());
        assertTrue(model.summaryLine().contains("丸める前 139.90h"), model.summaryLine());
    }

    @Test
    void generate_31日の月でもA4縦1枚に収まる() throws Exception {
        WorkRecord record = new WorkRecord();
        record.setId(7L);
        record.setContractId(9L);
        record.setWorkMonth("2026-10");
        record.setActualHours(new BigDecimal("190"));
        record.setBillingAmount(new BigDecimal("900000"));
        record.setStatus("確定");
        record.setUpdatedAt(java.time.LocalDateTime.of(2026, 11, 2, 10, 0));
        Contract contract = new Contract();
        contract.setId(9L);
        contract.setEngineerId(2L);
        contract.setProjectId(3L);
        contract.setCustomerId(1L);
        contract.setContractNo("C-2026-0102");
        contract.setStartDate(LocalDate.of(2026, 10, 1));
        contract.setSettlementHoursMin(new BigDecimal("140"));
        contract.setSettlementHoursMax(new BigDecimal("180"));
        Engineer engineer = new Engineer();
        engineer.setFullName("山田太郎");
        engineer.setInitialName("Y.T");
        Project project = new Project();
        project.setProjectName("基幹刷新");
        Customer customer = new Customer();
        customer.setCompanyName("株式会社テスト商事");
        java.util.List<com.ses.entity.WorkRecordDaily> dailies = new java.util.ArrayList<>();
        for (int day = 1; day <= 31; day++) {
            com.ses.entity.WorkRecordDaily d = new com.ses.entity.WorkRecordDaily();
            d.setWorkDate(LocalDate.of(2026, 10, day));
            d.setStartTime(java.time.LocalTime.of(9, 0));
            d.setEndTime(java.time.LocalTime.of(18, 0));
            d.setBreakMinutes(60);
            d.setWorkedHours(new BigDecimal("8.00"));
            d.setRemarks("開発作業");
            dailies.add(d);
        }
        WorkRecordMapper workRecordMapper = Mockito.mock(WorkRecordMapper.class);
        when(workRecordMapper.selectByIdForTenant(eq(7L), any())).thenReturn(record);
        ContractMapper contractMapper = Mockito.mock(ContractMapper.class);
        when(contractMapper.selectByIdForTenant(eq(9L), any())).thenReturn(contract);
        EngineerMapper engineerMapper = Mockito.mock(EngineerMapper.class);
        when(engineerMapper.selectByIdForTenant(eq(2L), any())).thenReturn(engineer);
        ProjectMapper projectMapper = Mockito.mock(ProjectMapper.class);
        when(projectMapper.selectByIdForTenant(eq(3L), any())).thenReturn(project);
        CustomerMapper customerMapper = Mockito.mock(CustomerMapper.class);
        when(customerMapper.selectByIdForTenant(eq(1L), any())).thenReturn(customer);
        WorkRecordDailyMapper dailyMapper = Mockito.mock(WorkRecordDailyMapper.class);
        when(dailyMapper.selectList(any())).thenReturn(dailies);
        ObjectProvider<com.ses.service.DocumentService> provider = Mockito.mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(null);
        TimesheetPdfServiceImpl service = new TimesheetPdfServiceImpl(
                workRecordMapper, dailyMapper, contractMapper, engineerMapper, projectMapper,
                customerMapper, new com.ses.common.util.PdfFontUtils(new PdfProperties()), provider);
        byte[] bytes = service.generate(7L);
        PdfReader reader = new PdfReader(bytes);
        try {
            assertEquals(1, reader.getNumberOfPages());
            String text = new com.lowagie.text.pdf.parser.PdfTextExtractor(reader).getTextFromPage(1);
            assertTrue(text.contains("+10.00h"), text);
            assertTrue(text.contains("Y.T"), text);
            assertFalse(text.contains("900,000"), "金額が出ないこと: " + text);
            assertFalse(text.contains("山田太郎"), text);
        } finally {
            reader.close();
        }
    }

    @Test
    void initialOf_イニシャル未設定はカナ1文字フォールバックになること() {
        // #864: 「-」表示にせず全帳票共通規則へ統一する。
        Engineer engineer = new Engineer();
        engineer.setFullName("小林 七海");
        engineer.setFullNameKana("コバヤシ ナナミ");
        assertEquals("コ.", TimesheetPdfServiceImpl.initialOf(engineer));
        assertEquals("-", TimesheetPdfServiceImpl.initialOf(null));
    }

    @Test
    void generate_31日フル入力とロゴ角印と長文備考でも1枚に収まる() throws Exception {
        WorkRecord record = new WorkRecord();
        record.setId(11L);
        record.setContractId(9L);
        record.setWorkMonth("2026-12");
        record.setActualHours(new BigDecimal("168.00"));
        record.setRemarks("特記事項として月末に一括レビューを実施し、翌月への申し送り事項も含めて確認をお願いいたします。");
        record.setUpdatedAt(java.time.LocalDateTime.of(2026, 12, 31, 10, 0));

        Contract contract = new Contract();
        contract.setId(9L);
        contract.setContractNo("C-2026-0102");
        contract.setEngineerId(2L);
        contract.setProjectId(3L);
        contract.setCustomerId(1L);
        contract.setLegalEntityId(500L);
        contract.setStartDate(LocalDate.of(2026, 12, 1));
        contract.setEndDate(LocalDate.of(2026, 12, 31));
        contract.setWorkLocation("東京都千代田区丸の内");
        contract.setSettlementHoursMin(new BigDecimal("140"));
        contract.setSettlementHoursMax(new BigDecimal("180"));
        contract.setSettlementUnitMinutes(30);

        Engineer engineer = new Engineer();
        engineer.setFullName("山田太郎");
        engineer.setInitialName("Y.T");
        Project project = new Project();
        project.setProjectName("基幹システム刷新プロジェクト");
        Customer customer = new Customer();
        customer.setCompanyName("株式会社テスト商事");
        customer.setAddress("東京都港区芝公園1-2-3");

        java.util.List<com.ses.entity.WorkRecordDaily> dailies = new java.util.ArrayList<>();
        for (int day = 1; day <= 31; day++) {
            com.ses.entity.WorkRecordDaily daily = new com.ses.entity.WorkRecordDaily();
            daily.setWorkDate(LocalDate.of(2026, 12, day));
            daily.setStartTime(java.time.LocalTime.of(9, 0));
            daily.setEndTime(java.time.LocalTime.of(18, 0));
            daily.setBreakMinutes(60);
            daily.setWorkedHours(new BigDecimal("8.00"));
            // 数日は2〜3行に折り返す長文の作業内容
            daily.setRemarks(day % 5 == 0
                    ? "詳細設計レビューと指摘対応、試験仕様の作成および関係者との調整を実施しました"
                    : "詳細設計・製造");
            dailies.add(daily);
        }

        WorkRecordMapper workRecordMapper = Mockito.mock(WorkRecordMapper.class);
        when(workRecordMapper.selectByIdForTenant(eq(11L), any())).thenReturn(record);
        ContractMapper contractMapper = Mockito.mock(ContractMapper.class);
        when(contractMapper.selectByIdForTenant(eq(9L), any())).thenReturn(contract);
        EngineerMapper engineerMapper = Mockito.mock(EngineerMapper.class);
        when(engineerMapper.selectByIdForTenant(eq(2L), any())).thenReturn(engineer);
        ProjectMapper projectMapper = Mockito.mock(ProjectMapper.class);
        when(projectMapper.selectByIdForTenant(eq(3L), any())).thenReturn(project);
        CustomerMapper customerMapper = Mockito.mock(CustomerMapper.class);
        when(customerMapper.selectByIdForTenant(eq(1L), any())).thenReturn(customer);
        WorkRecordDailyMapper dailyMapper = Mockito.mock(WorkRecordDailyMapper.class);
        when(dailyMapper.selectList(any())).thenReturn(dailies);

        ObjectProvider<com.ses.service.DocumentService> provider = Mockito.mock(ObjectProvider.class);
        com.ses.service.DocumentService docService = Mockito.mock(com.ses.service.DocumentService.class);
        when(provider.getIfAvailable()).thenReturn(docService);
        byte[] png = pngBytes();
        when(docService.downloadForForm(any(), any()))
                .thenAnswer(inv -> new java.io.ByteArrayInputStream(png));

        TimesheetPdfServiceImpl service = new TimesheetPdfServiceImpl(
                workRecordMapper, dailyMapper, contractMapper, engineerMapper, projectMapper,
                customerMapper, new com.ses.common.util.PdfFontUtils(new PdfProperties()), provider);

        // ロゴ・角印・既定備考（2行折返し）を持つ発行法人プロフィール
        com.ses.dto.form.IssuerSnapshot issuer = new com.ses.dto.form.IssuerSnapshot(
                500L, "株式会社発行者", "100-0001", "東京都千代田区丸の内1-1", "丸の内ビル5F",
                "03-0000-0000", null, null, null, "T1234567890123",
                null, null, null, null, null, null, 101L, 102L,
                "稼働実績の確認をお願いいたします。ご不明点がございましたら担当までご連絡ください。", "営業 太郎");
        com.ses.service.IssuerProfileService profileService =
                Mockito.mock(com.ses.service.IssuerProfileService.class);
        when(profileService.resolveForDocument(any(), eq(500L), eq("TIMESHEET"))).thenReturn(issuer);
        ObjectProvider<com.ses.service.IssuerProfileService> profileProvider =
                Mockito.mock(ObjectProvider.class);
        when(profileProvider.getIfAvailable()).thenReturn(profileService);
        org.springframework.test.util.ReflectionTestUtils.setField(
                service, "issuerProfileServiceProvider", profileProvider);

        byte[] bytes = service.generate(11L);
        PdfReader reader = new PdfReader(bytes);
        try {
            assertEquals(1, reader.getNumberOfPages(), "31日＋ロゴ・角印＋長文備考でもA4縦1枚");
            String text = new com.lowagie.text.pdf.parser.PdfTextExtractor(reader).getTextFromPage(1);
            assertTrue(text.contains("客先確認印"), text);
            assertTrue(text.contains("自社確認印"), text);
        } finally {
            reader.close();
        }
        // 表ヘッダ前余白と休日網掛けの数値検証
        assertTrue(TimesheetPdfServiceImpl.TABLE_SPACING_BEFORE >= 4f
                && TimesheetPdfServiceImpl.TABLE_SPACING_BEFORE <= 8f);
        assertTrue(TimesheetPdfServiceImpl.HOLIDAY_BG.getRed() < 220,
                "休日網掛けは旧RGB(233,236,239)より濃いこと");
    }

    private static byte[] pngBytes() throws Exception {
        java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(
                240, 120, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(image, "png", out);
        return out.toByteArray();
    }
}
