package com.ses.service.impl;

import com.lowagie.text.pdf.PdfReader;
import com.ses.config.PdfProperties;
import com.ses.dto.InvoiceDetailDto;
import com.ses.entity.Contract;
import com.ses.entity.Customer;
import com.ses.entity.Engineer;
import com.ses.entity.InvoiceItem;
import com.ses.entity.Project;
import com.ses.entity.Quotation;
import com.ses.entity.SalesOrder;
import com.ses.entity.WorkRecord;
import com.ses.service.SystemConfigService;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * zh/ko 帳票でシステム生成の区切りコロンが全角になることの回帰（自review P1）。
 *
 * <p>ASCII コロンのままだと同梱 Noto Sans CJK サブセットの CFF 埋め込みが壊れ、
 * 帳票全体が □ になる。文字列（buildModel）と実際の描画（PDFテキスト抽出）の
 * 両方で確かめる。利用者入力の値（契約形態・備考等）は原文のまま。</p>
 */
class PdfZhKoLabelSeparatorTest {

    private static final Locale ZH = Locale.forLanguageTag("zh-CN");
    private static final Locale KO = Locale.KOREAN;

    private static InvoicePdfServiceImpl.Labels invoiceLabelsZh() {
        return new InvoicePdfServiceImpl.Labels(
                "发票", "返还发票", "应收金额（含税）", "返还金额（含税）", "付款期限：",
                "特此向贵方请款如下。", "特此返还如下金额。", "汇款账户： ", "备注： ",
                "No", "品目、内容", "数量", "单位", "单价", "金额", "税率",
                "摘要", "合计（含税）", "原发票号码： ", "原交易日期： ",
                "结算范围", "实际", "应税小计", "消费税", "不征税", "非课税", "优惠税率",
                "项目", "期间", "上限", "下限", "项");
    }

    private static InvoiceDetailDto invoiceDetail() {
        InvoiceDetailDto detail = new InvoiceDetailDto();
        detail.setInvoiceNo("INV-202612-0001");
        detail.setBillingMonth("2026-12");
        detail.setIssuedDate(LocalDate.of(2026, 12, 31));
        detail.setSubtotal(new BigDecimal("1000000"));
        detail.setTax(new BigDecimal("100000"));
        detail.setTotal(new BigDecimal("1100000"));
        detail.setTaxable10(new BigDecimal("900000"));
        detail.setTax10(new BigDecimal("90000"));
        detail.setTaxable8(new BigDecimal("80000"));
        detail.setTax8(new BigDecimal("6400"));
        detail.setExemptAmount(new BigDecimal("20000"));
        Customer customer = new Customer();
        customer.setCompanyName("株式会社テスト商事");
        detail.setCustomer(customer);
        InvoiceItem item = new InvoiceItem();
        item.setLineNo(1);
        item.setLineType("BASE");
        item.setItemName("SES业务委托费（基本）");
        item.setDetailText("案件: 基幹刷新");
        item.setQuantity(BigDecimal.ONE);
        item.setUnit("式");
        item.setUnitPrice(new BigDecimal("900000"));
        item.setAmount(new BigDecimal("900000"));
        item.setTaxCategory("10");
        detail.setItems(List.of(item));
        return detail;
    }

    @Test
    void invoice_zhの明細補足と税行と合計の区切りは全角コロン() {
        var model = InvoicePdfServiceImpl.buildModel(invoiceDetail(), null, null, null,
                invoiceLabelsZh(), ZH);

        String content = model.rows().get(0).content();
        assertTrue(content.contains("项目：基幹刷新"), content);
        assertFalse(content.contains("项目: "), content);
        String totals = String.join("\n", model.totalLines());
        assertTrue(totals.contains("10% 应税小计：JPY 900,000"), totals);
        assertTrue(totals.contains("消费税（消費税）：JPY 90,000"), totals);
        assertTrue(totals.contains("不征税（対象外）：JPY 20,000"), totals);
        assertTrue(totals.contains("合计（含税）：JPY 1,100,000"), totals);
        assertFalse(totals.contains(": "), totals);
        assertFalse(totals.contains(";"), totals);
    }

    @Test
    void invoice_koの区切りも全角で税率括弧の後も全角() {
        InvoiceDetailDto detail = invoiceDetail();
        // 税区分サマリが無い経路（税率括弧付きの行）も通す
        detail.setTaxable10(null);
        detail.setTaxable8(null);
        detail.setExemptAmount(null);
        var labels = new InvoicePdfServiceImpl.Labels(
                "청구서", "반환 청구서", "청구 금액(세금 포함)", "반환 금액(세금 포함)", "지급 기한：",
                "아래와 같이 청구합니다.", "아래와 같이 반환합니다.", "송금처： ", "비고： ",
                "No", "품목/내용", "수량", "단위", "단가", "금액", "세율",
                "적요", "합계(세금 포함)", "원본 청구서 번호： ", "원거래일： ",
                "정산 범위", "실적", "과세 소계", "소비세", "대상 외", "비과세", "경감",
                "프로젝트", "기간", "상한", "하한", "건");
        var model = InvoicePdfServiceImpl.buildModel(detail, null, null, null, labels, KO);

        String totals = String.join("\n", model.totalLines());
        assertTrue(totals.contains("10% 과세 소계：JPY 1,000,000"), totals);
        assertTrue(totals.contains("소비세（消費税）(10%)：JPY 100,000"), totals);
        assertTrue(totals.contains("합계(세금 포함)：JPY 1,100,000"), totals);
        assertFalse(totals.contains(": "), totals);
        assertTrue(model.rows().get(0).content().contains("프로젝트：基幹刷新"),
                model.rows().get(0).content());
    }

    @Test
    void quotation_zhの取引条件の区切りは全角コロン() {
        Quotation q = new Quotation();
        q.setQuotationNo("Q-202612-0001");
        q.setTitle("基幹刷新");
        q.setStatus("提出済");
        q.setUnitPrice(new BigDecimal("900000"));
        q.setContractType("准委任合同");
        q.setWorkPeriodFrom(LocalDate.of(2027, 1, 1));
        q.setWorkPeriodTo(LocalDate.of(2027, 3, 31));
        q.setWorkLocation("东京");
        q.setSettlementUnitMinutes(15);
        q.setPaymentTerms("月末结账 次月末付款");
        var labels = new QuotationPdfServiceImpl.Labels(
                "报价单", "报价金额（月额·含税）", "有效期限：", "备注：", "月额单价为不含税价。",
                "作业者", "作业内容", "月额单价（不含税）", "精算条件",
                "No", "小计（不含税）", "消费税", "合计（含税）", "期间总额（含税）",
                "交易条件", "合同形态", "作业期间", "作业场所", "精算单位", "支付条件",
                "（{0}个月）");

        var model = QuotationPdfServiceImpl.buildModel(q, null, null, null, labels, ZH);

        String terms = String.join("\n", model.terms());
        assertTrue(terms.contains("合同形态：准委任合同"), terms);
        assertTrue(terms.contains("作业期间：2027年1月1日 〜 2027年3月31日"), terms);
        assertTrue(terms.contains("作业场所：东京"), terms);
        assertTrue(terms.contains("精算单位：15分钟单位"), terms);
        assertTrue(terms.contains("支付条件：月末结账 次月末付款"), terms);
        assertFalse(terms.contains(": "), terms);
    }

    @Test
    void salesOrder_koの取引条件の区切りは全角コロン() {
        SalesOrder order = new SalesOrder();
        order.setOrderNo("SO-202612-0001");
        order.setWorkLocation("도쿄");
        order.setContractType("준위임계약");
        order.setSettlementUnitMinutes(15);
        order.setPaymentTermsSnapshot("월말 마감 익월 말 지급");
        // 支払条件ラベルは bundle どおり全角コロン付き。付け直しても二重にならないこと
        var labels = new SalesOrderPdfServiceImpl.Labels(
                "주문 확인서", "주문 금액(월액·세금 포함)", "귀사 발주서 번호：", "기간：",
                "합계(세금 포함)：", "지급 조건：", "위와 같이 주문을 수락합니다.",
                "No", "작업자", "안건·작업 내용", "월액 단가(세전)", "금액",
                "기간", "정산 조건", "월액 소계(세전)", "소비세",
                "작업 장소", "계약 형태", "정산 단위", "비고",
                "귀사 발주서 No. {0}({1}자)에 따라 아래 업무를 수주합니다.",
                "귀사 발주서 No. {0}에 따라 아래 업무를 수주합니다.",
                "귀사 발주서({0}자)에 따라 아래 업무를 수주합니다.",
                "아래 업무를 수주합니다.",
                "본 확인서는 귀사와의 {0}({1}자)에 근거합니다.",
                "본 확인서는 귀사와의 {0}에 근거합니다.");

        var model = SalesOrderPdfServiceImpl.buildModel(order, null, List.of(),
                new BigDecimal("900000"), null, labels, KO);

        String terms = String.join("\n", model.terms());
        assertTrue(terms.contains("작업 장소：도쿄"), terms);
        assertTrue(terms.contains("계약 형태：준위임계약"), terms);
        assertTrue(terms.contains("정산 단위：15분 단위"), terms);
        assertTrue(terms.contains("지급 조건：월말 마감 익월 말 지급"), terms);
        assertFalse(terms.contains("：："), terms);
        assertFalse(terms.contains(": "), terms);
    }

    @Test
    void timesheet_zhの情報行と特記事項の区切りは全角コロン() {
        WorkRecord record = new WorkRecord();
        record.setId(5L);
        record.setWorkMonth("2026-11");
        record.setActualHours(new BigDecimal("160"));
        record.setRemarks("月末统一评审");
        Contract contract = new Contract();
        contract.setContractNo("C-2026-0102");
        contract.setStartDate(LocalDate.of(2026, 11, 1));
        contract.setEndDate(LocalDate.of(2026, 11, 30));
        contract.setWorkLocation("东京");
        contract.setSettlementHoursMin(new BigDecimal("140"));
        contract.setSettlementHoursMax(new BigDecimal("180"));
        Engineer engineer = new Engineer();
        engineer.setInitialName("Y.T");
        Project project = new Project();
        project.setProjectName("基幹刷新");
        var labels = new TimesheetPdfServiceImpl.Labels(
                "合同编号", "作业者", "项目名", "作业场所", "作业期间", "结算范围",
                "本公司员工", "合作公司", "工作天数 {0}天　合计 {1}　与结算范围的差 {2}",
                "超过", "不足", "范围内", "取整前 {0}", "特别事项");

        var model = TimesheetPdfServiceImpl.buildModel(record, contract, engineer, project, null,
                List.of(), null, Map.of(), null, LocalDate.of(2026, 12, 3), "作业报告书", labels, ZH);

        String info = String.join("\n", model.infoLines());
        assertTrue(info.contains("合同编号：C-2026-0102"), info);
        assertTrue(info.contains("作业者：Y.T"), info);
        assertTrue(info.contains("项目名：基幹刷新"), info);
        assertTrue(info.contains("作业场所：东京"), info);
        assertTrue(info.contains("作业期间："), info);
        assertTrue(info.contains("结算范围："), info);
        assertFalse(info.contains(": "), info);
        assertTrue(model.specialNotes().contains("特别事项：月末统一评审"), model.specialNotes());
    }

    /** 描画回帰: zh 請求書PDFの抽出テキストでも合計行の区切りが全角で、□化しない。 */
    @Test
    void invoice_zhのPDF描画でも合計行が全角コロンで抽出できる() throws Exception {
        SystemConfigService config = Mockito.mock(SystemConfigService.class);
        when(config.getString(anyString(), any())).thenAnswer(inv -> inv.getArgument(1));
        var pdfFontUtils = new com.ses.common.util.PdfFontUtils(new PdfProperties());
        @SuppressWarnings("unchecked")
        org.springframework.beans.factory.ObjectProvider<com.ses.service.DocumentService> provider =
                Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
        InvoicePdfServiceImpl service = new InvoicePdfServiceImpl(config, pdfFontUtils, provider);
        var messageSource =
                new org.springframework.context.support.ReloadableResourceBundleMessageSource();
        messageSource.setBasename("classpath:messages");
        messageSource.setDefaultEncoding("UTF-8");
        messageSource.setFallbackToSystemLocale(false);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "messageSource", messageSource);

        byte[] bytes = service.generate(invoiceDetail(), ZH);

        PdfReader reader = new PdfReader(bytes);
        try {
            String text = new com.lowagie.text.pdf.parser.PdfTextExtractor(reader).getTextFromPage(1);
            assertTrue(text.contains("合计（含税）："), text);
            assertFalse(text.contains("合计（含税）: "), text);
            assertTrue(text.contains("项目：基幹刷新"), text);
        } finally {
            reader.close();
        }
    }

    /** 描画回帰: zh 契約書署名欄の締結日・記名押印の区切りが全角コロン。 */
    @Test
    void contractTemplate_zhの署名欄の区切りは全角コロン() throws Exception {
        var fontUtils = new com.ses.common.util.PdfFontUtils(new PdfProperties());
        var labels = new ContractTemplatePdfRenderer.SignatureLabels(
                "签名栏", "甲方", "乙方", "记名·盖章", "以电子签名缔结", "缔结日");
        var renderer = new ContractTemplatePdfRenderer(
                fontUtils.resolveCjkFont(ZH), "C-202612-0001", labels, ZH);
        var signature = new ContractTemplatePdfRenderer.Signature(
                new ContractTemplatePdfRenderer.Party("株式会社顾客", "东京", null, "顾客太郎"),
                new ContractTemplatePdfRenderer.Party("株式会社当社", "东京", "代表", "当社花子"),
                true, LocalDate.of(2026, 12, 20));

        byte[] pdf = renderer.render("<h1>个别合同书</h1><p>正文。</p>", "A4", "个别合同书", signature);

        PdfReader reader = new PdfReader(pdf);
        try {
            String text = new com.lowagie.text.pdf.parser.PdfTextExtractor(reader).getTextFromPage(1);
            assertTrue(text.contains("（缔结日：2026年12月20日）"), text);
            assertFalse(text.contains("缔结日: "), text);
        } finally {
            reader.close();
        }

        // 電子署名でない場合は記名・押印欄のコロンも全角
        var paperSignature = new ContractTemplatePdfRenderer.Signature(
                signature.partyA(), signature.partyB(), false, null);
        byte[] paperPdf = renderer.render("<p>正文。</p>", "A4", "个别合同书", paperSignature);
        PdfReader paperReader = new PdfReader(paperPdf);
        try {
            String text = new com.lowagie.text.pdf.parser.PdfTextExtractor(paperReader)
                    .getTextFromPage(1);
            assertTrue(text.contains("记名·盖章："), text);
            assertFalse(text.contains("记名·盖章:"), text);
        } finally {
            paperReader.close();
        }
    }
}
