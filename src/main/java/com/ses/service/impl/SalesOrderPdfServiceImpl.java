package com.ses.service.impl;

import com.lowagie.text.Document;
import com.lowagie.text.DocumentException;
import com.lowagie.text.Element;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.PdfPTable;
import com.ses.common.exception.BusinessException;
import com.ses.common.form.EngineerDisplayNames;
import com.ses.common.form.FormFormats;
import com.ses.common.form.FormLayout;
import com.ses.dto.form.AddresseeSnapshot;
import com.ses.dto.form.IssuerSnapshot;
import com.ses.entity.Customer;
import com.ses.entity.SalesOrder;
import com.ses.entity.SalesOrderLine;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.mapper.SalesOrderLineMapper;
import com.ses.service.IssuerProfileService;
import com.ses.service.SalesOrderPdfService;
import com.ses.service.billing.SettlementCalculator;
import com.ses.service.SystemConfigService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 注文請書PDF生成（#823 共通レイアウト＋#826 顧客注文書との対応・行ごとの期間と精算条件・税）。
 * 発行者は issuer snapshot 優先（受領確認での凍結は SalesOrderService 側）・無ければ profile、
 * さらに無ければ legal_entity_id から組織名＋設定キーの従来解決。global設定への fallback は禁止。
 * 宛名は受領確認時点の snapshot 優先、無ければ contact／会社名+御中。
 * 金額枠は月額・税込（税抜合計 totalAmountSnapshot へ billing.tax-rate を1回、端数は請求と同じ
 * billing.tax-rounding-mode）。請書日は acknowledgedDate、無ければ注文日。
 * 下書きは DRAFT 透かし。要員名はイニシャル、金額は {@code ¥1,234,567} 書式。
 * 原価・支払額・BP名・フルネームは出さない。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SalesOrderPdfServiceImpl implements SalesOrderPdfService {

    private final SystemConfigService systemConfigService;
    private final CustomerMapper customerMapper;
    private final EngineerMapper engineerMapper;
    private final ProjectMapper projectMapper;
    private final SalesOrderLineMapper lineMapper;
    private final com.ses.common.util.PdfFontUtils pdfFontUtils;
    private final ObjectProvider<com.ses.service.DocumentService> documentServiceProvider;
    private final ObjectProvider<com.ses.service.security.OrganizationScopeService> organizationScopeServiceProvider;
    private final MessageSource messageSource;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ObjectProvider<IssuerProfileService> issuerProfileServiceProvider;
    /** 宛名担当者（#826）。無い場合は会社名+御中で描く。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.CustomerContactMapper customerContactMapper;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ObjectProvider<FormIssueHistoryService> formIssueHistoryProvider;

    /** 帳票ラベル（既存 salesOrder.pdf.* キー優先、無いものはロケール既定）。 */
    public record Labels(String title, String amountLabel, String poNo, String period,
                         String total, String paymentTerms, String ackNote,
                         String colNo, String colEngineer, String colProject,
                         String colUnitPrice, String colAmount,
                         String colPeriod, String colSettlement,
                         String subtotal, String tax,
                         String workLocation, String contractType, String settlementUnit,
                         String remarks, String poIntro, String poIntroNoDate,
                         String poIntroDateOnly, String intro,
                         String basicContractNote, String basicContractNoteNoDate) {

        /** #826 以前の12項目コンストラクタ（既存テスト・呼出互換）。 */
        public Labels(String title, String amountLabel, String poNo, String period,
                      String total, String paymentTerms, String ackNote,
                      String colNo, String colEngineer, String colProject,
                      String colUnitPrice, String colAmount) {
            this(title, amountLabel, poNo, period, total, paymentTerms, ackNote,
                    colNo, colEngineer, colProject, colUnitPrice, colAmount,
                    "期間", "精算条件", "月額小計（税抜）", "消費税",
                    "作業場所", "契約形態", "精算単位", "備考",
                    "貴社ご注文書 No. {0}（{1}付）のとおり、下記の業務をお請けいたします。",
                    "貴社ご注文書 No. {0} のとおり、下記の業務をお請けいたします。",
                    "貴社ご注文書（{0}付）のとおり、下記の業務をお請けいたします。",
                    "下記の業務をお請けいたします。",
                    "本請書は貴社との{0}（{1}付）に基づきます。",
                    "本請書は貴社との{0}に基づきます。");
        }
    }

    /** 明細1行の内容モデル（要員はイニシャル解決済み。projectName は案件・作業内容）。 */
    public record Row(String no, String engineerInitial, String projectName,
                      String unitPrice, String amount, String period, String settlementText) {

        /** #826 以前の5項目コンストラクタ（既存テスト・呼出互換）。 */
        public Row(String no, String engineerInitial, String projectName,
                   String unitPrice, String amount) {
            this(no, engineerInitial, projectName, unitPrice, amount, "-", "-");
        }
    }

    /**
     * 注文請書PDFの内容モデル。total は月額・税込合計（金額枠）。
     * subtotal は税抜月額合計（totalAmountSnapshot 優先）、taxAmount は消費税。
     */
    public record Model(FormLayout.Header header, Labels labels, List<Row> rows,
                        BigDecimal total, List<String> infoLines,
                        BigDecimal subtotal, BigDecimal taxAmount, BigDecimal totalInclTax,
                        BigDecimal taxRate, List<String> terms, String basicContractNote) {

        /** #826 以前のコンストラクタ（既存テスト互換）。 */
        public Model(FormLayout.Header header, Labels labels, List<Row> rows,
                     BigDecimal total, List<String> infoLines) {
            this(header, labels, rows, total, infoLines,
                    total == null ? BigDecimal.ZERO : total, BigDecimal.ZERO,
                    total == null ? BigDecimal.ZERO : total, null, List.of(), null);
        }
    }

    /** 基本契約名・締結日だけを snapshot 値へ差し替えた顧客の複製（マスタ行は変えない）。 */
    private static Customer copyWithBasicContract(Customer customer, String name,
                                                  java.time.LocalDate date) {
        Customer copy = new Customer();
        org.springframework.beans.BeanUtils.copyProperties(customer, copy);
        copy.setBasicContractName(name);
        copy.setBasicContractDate(date);
        return copy;
    }

    private String msg(String key, Locale locale, String defaultText) {
        return messageSource.getMessage(key, null, defaultText,
                locale == null ? Locale.JAPANESE : locale);
    }

    @Override
    public GeneratedPdf generate(SalesOrder order) {
        return generate(order, Locale.JAPANESE);
    }

    @Override
    public GeneratedPdf generate(SalesOrder order, Locale locale) {
        if (order == null) {
            throw BusinessException.of(404, "error.order.notFound");
        }
        Locale targetLocale = FormLayout.normalizeLocale(locale);
        Customer customer = order.getCustomerId() != null
                ? customerMapper.selectById(order.getCustomerId()) : null;
        List<SalesOrderLine> lines = lineMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<SalesOrderLine>()
                        .eq(SalesOrderLine::getOrderId, order.getId())
                        .orderByAsc(SalesOrderLine::getLineNo));
        IssuerSnapshot issuer = resolveIssuer(order);
        // 担当者名・基本契約備考は初回発行snapshotを優先する（#858項目5）。
        // 台帳正本方式のため通常は初回生成だけがここを通り、再発行は正本の写しへ印を重ねる。
        FormIssueHistoryService history = formIssueHistoryProvider == null ? null
                : formIssueHistoryProvider.getIfAvailable();
        FormIssueHistoryService.IssueState before = history == null || order.getId() == null ? null
                : history.peek(order.getTenantId(), FormIssueHistoryService.SALES_ORDER, order.getId(),
                        issuer == null ? null : issuer.staffName(),
                        customer == null ? null : customer.getBasicContractName(),
                        customer == null ? null : customer.getBasicContractDate());
        if (before != null && before.snapshotCaptured()) {
            if (issuer != null) {
                issuer = issuer.withStaffName(before.staffName());
            }
            if (customer != null) {
                customer = copyWithBasicContract(customer, before.basicContractName(),
                        before.basicContractDate());
            }
        }
        List<Row> rows = new ArrayList<>();
        for (SalesOrderLine line : lines) {
            com.ses.entity.Engineer engineer = line.getEngineerId() == null ? null
                    : engineerMapper.selectById(line.getEngineerId());
            com.ses.entity.Project project = line.getProjectId() == null ? null
                    : projectMapper.selectById(line.getProjectId());
            rows.add(new Row(String.valueOf(line.getLineNo()), initialOf(engineer),
                    projectAndWork(project, line),
                    FormFormats.yenPlain(line.getUnitPrice()),
                    FormFormats.yenPlain(line.getAmount()),
                    periodText(line, order),
                    settlementText(order, line, targetLocale)));
        }
        BigDecimal linesTotal = lines.stream()
                .map(l -> l.getAmount() == null ? BigDecimal.ZERO : l.getAmount())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal taxRate = systemConfigService.getDecimal("billing.tax-rate", new BigDecimal("0.10"));
        if (taxRate == null) {
            taxRate = new BigDecimal("0.10");
        }
        RoundingMode taxMode = SettlementCalculator.taxRoundingMode(
                systemConfigService.getString("billing.tax-rounding-mode", "DOWN"));
        Model model = buildModel(order, customer, rows, linesTotal, issuer, labels(targetLocale),
                targetLocale, resolveAddressee(order, customer), taxRate, taxMode);
        byte[][] issuerImages = IssuerImageLoader.load(documentServiceProvider, issuer);
        // 台帳正本には再発行印を焼き込まない。印は交付（ダウンロード）時に
        // 写しへ重ねる（PR #961 再review 中2。BP注文書の高2修正と統一）。
        FormLayout.Header header = model.header().withImages(issuerImages[0], issuerImages[1]);

        BaseFont baseFont = pdfFontUtils.resolveCjkFont(targetLocale);
        Document document = FormLayout.newDocument();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try {
            FormLayout.attach(document, baos, header, baseFont);
            document.open();
            FormLayout.addHeader(document, header, baseFont);
            for (String info : model.infoLines()) {
                document.add(FormLayout.paragraph(info, FormLayout.normalFont(baseFont)));
            }
            document.add(FormLayout.spacer(baseFont));
            document.add(buildItemsTable(model, baseFont));
            document.add(buildTotalsTable(model, targetLocale, baseFont));
            // 取引条件・備考・請負文は改ページで分断させない（#873）
            List<com.lowagie.text.Element> closing = new ArrayList<>();
            closing.add(FormLayout.spacer(baseFont));
            for (String term : model.terms()) {
                closing.add(FormLayout.paragraph(term, FormLayout.normalFont(baseFont)));
            }
            if (StringUtils.hasText(model.basicContractNote())) {
                closing.add(FormLayout.paragraph(model.labels().remarks()
                        + FormFormats.labelSeparator(targetLocale)
                        + model.basicContractNote(), FormLayout.normalFont(baseFont)));
            }
            if (issuer != null && StringUtils.hasText(issuer.defaultRemarks())) {
                closing.add(FormLayout.paragraph(issuer.defaultRemarks(), FormLayout.normalFont(baseFont)));
            }
            closing.add(FormLayout.paragraph(model.labels().ackNote(), FormLayout.normalFont(baseFont)));
            document.add(FormLayout.keepTogether(closing));
            document.close();
            byte[] pdfBytes = baos.toByteArray();
            Long documentId = registerToLedger(order, customer, model.totalInclTax(), pdfBytes);
            if (history != null && order.getId() != null && documentId != null) {
                // 生成では数えず snapshot だけを固定する。最初の交付
                // （社内・ポータルのダウンロード）を1回目とし、2回目以降に
                // 再発行印を付ける（PR #961 再review 中2。生成で数えると
                // ポータル初回取得が必ず再発行になる）。
                history.captureSnapshot(order.getTenantId(), FormIssueHistoryService.SALES_ORDER,
                        order.getId(), before.staffName(), before.basicContractName(),
                        before.basicContractDate());
            }
            return new GeneratedPdf(pdfBytes, documentId);
        } catch (DocumentException e) {
            log.error("注文請書PDF生成に失敗しました: orderNo={}", order.getOrderNo(), e);
            throw BusinessException.of("error.order.pdfGenerateFailed");
        }
    }

    /** 内容モデル組み立て（#826 以前のシグネチャ。税率10%・切捨て、宛名は会社名+御中）。 */
    public static Model buildModel(SalesOrder order, Customer customer, List<Row> rows,
                                   BigDecimal linesTotal, IssuerSnapshot issuer, Labels labels, Locale locale) {
        AddresseeSnapshot addressee = customer == null ? null
                : new AddresseeSnapshot(customer.getCompanyName(), null, null, null, customer.getAddress());
        return buildModel(order, customer, rows, linesTotal, issuer, labels, locale,
                addressee, new BigDecimal("0.10"), RoundingMode.DOWN);
    }

    /**
     * 内容モデル組み立て（純粋関数）。請書番号・請書日（acknowledgedDate、無ければ注文日）を
     * header へ、金額枠は月額・税込合計。税抜小計は totalAmountSnapshot（税抜のまま）優先、
     * 無ければ明細合計。消費税は税抜合計へ税率を1回だけ掛ける。
     */
    public static Model buildModel(SalesOrder order, Customer customer, List<Row> rows,
                                   BigDecimal linesTotal, IssuerSnapshot issuer, Labels labels, Locale locale,
                                   AddresseeSnapshot addressee, BigDecimal taxRate, RoundingMode taxMode) {
        Locale targetLocale = locale == null ? Locale.JAPANESE : locale;
        BigDecimal subtotal = order.getTotalAmountSnapshot() != null
                ? order.getTotalAmountSnapshot()
                : (linesTotal == null ? BigDecimal.ZERO : linesTotal);
        BigDecimal taxAmount = SettlementCalculator.taxAmount(subtotal, taxRate, taxMode);
        BigDecimal totalInclTax = subtotal.add(taxAmount);
        LocalDate ackDate = order.getAcknowledgedDate() != null
                ? order.getAcknowledgedDate() : order.getOrderDate();
        FormLayout.Header header = new FormLayout.Header(
                labels.title(), order.getOrderNo(), ackDate, addressee, issuer,
                null, labels.amountLabel(), totalInclTax,
                null, null, "下書き".equals(order.getStatus()), null, targetLocale);
        List<String> info = new ArrayList<>();
        info.add(introText(order, labels, targetLocale));
        if (order.getStartDate() != null || order.getEndDate() != null) {
            info.add(labels.period() + " " + FormFormats.date(order.getStartDate(), targetLocale)
                    + " 〜 " + FormFormats.date(order.getEndDate(), targetLocale));
        }
        return new Model(header, labels, rows, totalInclTax, info,
                subtotal, taxAmount, totalInclTax, taxRate,
                terms(order, labels, targetLocale), basicContractNote(customer, labels, targetLocale));
    }

    /** 本文書き出し（顧客PO番号・顧客注文書日との対応。#826）。 */
    private static String introText(SalesOrder order, Labels labels, Locale locale) {
        boolean hasPo = StringUtils.hasText(order.getCustomerPoNo());
        boolean hasPoDate = order.getCustomerPoDate() != null;
        if (hasPo && hasPoDate) {
            return labels.poIntro()
                    .replace("{0}", order.getCustomerPoNo().trim())
                    .replace("{1}", FormFormats.date(order.getCustomerPoDate(), locale));
        }
        if (hasPo) {
            return labels.poIntroNoDate().replace("{0}", order.getCustomerPoNo().trim());
        }
        if (hasPoDate) {
            return labels.poIntroDateOnly()
                    .replace("{0}", FormFormats.date(order.getCustomerPoDate(), locale));
        }
        return labels.intro();
    }

    /** 取引条件の行（作業場所／契約形態／精算単位／支払条件）。 */
    private static List<String> terms(SalesOrder order, Labels labels, Locale locale) {
        List<String> terms = new ArrayList<>();
        String sep = FormFormats.labelSeparator(locale);
        if (StringUtils.hasText(order.getWorkLocation())) {
            terms.add(labels.workLocation() + sep + order.getWorkLocation().trim());
        }
        if (StringUtils.hasText(order.getContractType())) {
            terms.add(labels.contractType() + sep + order.getContractType().trim());
        }
        if (order.getSettlementUnitMinutes() != null) {
            terms.add(labels.settlementUnit() + sep + order.getSettlementUnitMinutes()
                    + switch (locale.getLanguage()) { case "en" -> " min units, fractions truncated"; case "ko" -> "분 단위, 엔 미만 절사"; case "zh" -> "分钟单位，不足1日元舍去"; default -> "分単位・円未満切捨て"; });
        }
        if (StringUtils.hasText(order.getPaymentTermsSnapshot())) {
            String label = labels.paymentTerms();
            // ラベル末尾のコロン（半角・全角どちらでも）は外し、ロケール書式で付け直す
            String base = label.endsWith(":") || label.endsWith("：")
                    ? label.substring(0, label.length() - 1) : label;
            terms.add(base + sep + order.getPaymentTermsSnapshot().trim());
        }
        return List.copyOf(terms);
    }

    /** 基本契約備考の既定文（顧客に基本契約名がある場合だけ。#826）。 */
    private static String basicContractNote(Customer customer, Labels labels, Locale locale) {
        if (customer == null || !StringUtils.hasText(customer.getBasicContractName())) {
            return null;
        }
        String name = customer.getBasicContractName().trim();
        if (customer.getBasicContractDate() != null) {
            return labels.basicContractNote()
                    .replace("{0}", name)
                    .replace("{1}", FormFormats.date(customer.getBasicContractDate(), locale));
        }
        return labels.basicContractNoteNoDate().replace("{0}", name);
    }

    /** 案件・作業内容（両方あり異なる場合は2行）。 */
    private static String projectAndWork(com.ses.entity.Project project, SalesOrderLine line) {
        String projectName = project == null ? null : nz(project.getProjectName()).trim();
        String work = StringUtils.hasText(line.getWorkDescription())
                ? line.getWorkDescription().trim() : null;
        if (StringUtils.hasText(projectName) && work != null && !work.equals(projectName)) {
            return projectName + "\n" + work;
        }
        if (StringUtils.hasText(projectName)) {
            return projectName;
        }
        return work != null ? work : "-";
    }

    /** 行の期間（行 period 優先、無ければ注文期間）。 */
    private static String periodText(SalesOrderLine line, SalesOrder order) {
        LocalDate from = line.getPeriodFrom() != null ? line.getPeriodFrom() : order.getStartDate();
        LocalDate to = line.getPeriodTo() != null ? line.getPeriodTo() : order.getEndDate();
        if (from == null && to == null) {
            return "-";
        }
        return compactDate(from) + "〜" + compactDate(to);
    }

    private static String compactDate(LocalDate date) {
        return date == null ? "-" : date.toString().replace('-', '/');
    }

    /** 精算条件（幅・精算方式・超過/控除単価。#858）。単価は保存値優先、無ければ方式で算出する。 */
    private static String settlementText(SalesOrder order, SalesOrderLine line, Locale locale) {
        if (line.getSettlementMin() == null && line.getSettlementMax() == null) {
            return "-";
        }
        String range = (line.getSettlementMin() == null
                        ? "" : FormFormats.quantity(line.getSettlementMin()) + "h")
                + "〜"
                + (line.getSettlementMax() == null
                        ? "" : FormFormats.quantity(line.getSettlementMax()) + "h");
        com.ses.service.billing.SettlementMethod method =
                com.ses.service.billing.SettlementMethod.parseOrUpDown(
                        order == null ? null : order.getSettlementMethod());
        StringBuilder text = new StringBuilder(range)
                .append(" / ").append(method.label(locale));
        BigDecimal over = line.getOverUnitPrice() != null ? line.getOverUnitPrice()
                : SettlementCalculator.overUnitPriceYen(line.getUnitPrice(),
                        line.getSettlementMin(), line.getSettlementMax(), method, null);
        BigDecimal under = line.getUnderUnitPrice() != null ? line.getUnderUnitPrice()
                : SettlementCalculator.underUnitPriceYen(line.getUnitPrice(),
                        line.getSettlementMin(), line.getSettlementMax(), method, null);
        List<String> unitPrices = new ArrayList<>();
        if (over != null) {
            unitPrices.add(switch (locale.getLanguage()) { case "en" -> "Over "; case "ko" -> "초과 "; case "zh" -> "超过 "; default -> "超過 "; } + FormFormats.yenPlain(over)
                    + switch (locale.getLanguage()) { case "en" -> " JPY/h"; case "ko" -> "엔/h"; case "zh" -> "日元/h"; default -> "円/h"; });
        }
        if (under != null) {
            unitPrices.add(switch (locale.getLanguage()) { case "en" -> "Under "; case "ko" -> "공제 "; case "zh" -> "扣除 "; default -> "控除 "; } + FormFormats.yenPlain(under)
                    + switch (locale.getLanguage()) { case "en" -> " JPY/h"; case "ko" -> "엔/h"; case "zh" -> "日元/h"; default -> "円/h"; });
        }
        if (!unitPrices.isEmpty()) {
            text.append("\n").append(String.join("ja".equals(locale.getLanguage()) ? "・" : " / ", unitPrices));
        }
        return text.toString();
    }

    /** 宛名: 受領確認時点snapshot優先、無ければcontact、無ければ会社名+御中（#826）。 */
    private AddresseeSnapshot resolveAddressee(SalesOrder order, Customer customer) {
        AddresseeSnapshot snapshot = parseAddressee(order.getCustomerContactSnapshotJson());
        if (snapshot != null) {
            return snapshot;
        }
        if (customer == null) {
            return null;
        }
        if (order.getContactId() != null && customerContactMapper != null) {
            com.ses.entity.CustomerContact contact = customerContactMapper.selectById(order.getContactId());
            if (contact != null && order.getCustomerId() != null
                    && order.getCustomerId().equals(contact.getCustomerId())
                    && StringUtils.hasText(contact.getName())) {
                return new AddresseeSnapshot(customer.getCompanyName(), contact.getDepartment(),
                        contact.getName(), null, customer.getAddress());
            }
        }
        return new AddresseeSnapshot(customer.getCompanyName(), null, null, null, customer.getAddress());
    }

    private static AddresseeSnapshot parseAddressee(String json) {
        if (!StringUtils.hasText(json)) {
            return null;
        }
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper()
                    .readValue(json, AddresseeSnapshot.class);
        } catch (Exception e) {
            return null;
        }
    }

    private PdfPTable buildItemsTable(Model model, BaseFont baseFont) throws DocumentException {
        PdfPTable table = FormLayout.styledTable(new float[]{0.6f, 1.4f, 2.9f, 1.8f, 1.9f, 2.4f},
                new String[]{model.labels().colNo(), model.labels().colEngineer(),
                        model.labels().colProject(), model.labels().colPeriod(),
                        model.labels().colUnitPrice(), model.labels().colSettlement()},
                FormLayout.headerFont(baseFont), FormLayout.normalFont(baseFont));
        for (Row row : model.rows()) {
            table.addCell(FormLayout.centerCell(row.no(), FormLayout.normalFont(baseFont)));
            table.addCell(FormLayout.textCell(row.engineerInitial(), FormLayout.normalFont(baseFont)));
            table.addCell(FormLayout.textCell(row.projectName(), FormLayout.normalFont(baseFont)));
            table.addCell(FormLayout.centerCell(row.period(), FormLayout.normalFont(baseFont)));
            table.addCell(FormLayout.rightCell(row.unitPrice(), FormLayout.boldFont(baseFont)));
            table.addCell(FormLayout.textCell(row.settlementText(), FormLayout.normalFont(baseFont)));
        }
        return table;
    }

    /** 月額小計（税抜）・消費税・税込合計の表。 */
    private PdfPTable buildTotalsTable(Model model, Locale locale, BaseFont baseFont)
            throws DocumentException {
        PdfPTable table = new PdfPTable(2);
        table.setWidthPercentage(45);
        table.setHorizontalAlignment(Element.ALIGN_RIGHT);
        table.setWidths(new float[]{1.6f, 1f});
        table.setKeepTogether(true);
        addTotalRow(table, model.labels().subtotal(),
                FormFormats.yen(model.subtotal(), locale), baseFont, false);
        String taxLabel = model.labels().tax();
        if (model.taxRate() != null) {
            boolean en = locale != null && "en".equals(locale.getLanguage());
            taxLabel += (en ? " (" : "（") + model.taxRate().multiply(new BigDecimal("100"))
                    .stripTrailingZeros().toPlainString() + (en ? "%)" : "%）");
        }
        addTotalRow(table, taxLabel, FormFormats.yen(model.taxAmount(), locale), baseFont, false);
        String totalLabel = model.labels().total();
        if (totalLabel.endsWith(":") || totalLabel.endsWith("：")) {
            totalLabel = totalLabel.substring(0, totalLabel.length() - 1);
        }
        addTotalRow(table, totalLabel,
                FormFormats.yen(model.totalInclTax(), locale), baseFont, true);
        return table;
    }

    private void addTotalRow(PdfPTable table, String label, String amount, BaseFont baseFont,
                             boolean bold) {
        com.lowagie.text.Font font = bold
                ? FormLayout.boldFont(baseFont) : FormLayout.normalFont(baseFont);
        table.addCell(FormLayout.textCell(label, font));
        table.addCell(FormLayout.rightCell(amount, font));
    }

    /**
     * legal_entity_idを唯一のキーとして発行法人を解決する。snapshot優先→profile→
     * 従来の組織名＋legal_entity.{id}.*設定。global設定へのfallbackは禁止する。
     */
    private IssuerSnapshot resolveIssuer(SalesOrder order) {
        if (order.getLegalEntityId() == null) {
            throw BusinessException.of(400, "error.order.legalEntityRequired");
        }
        IssuerProfileService svc = issuerProfileServiceProvider == null
                ? null : issuerProfileServiceProvider.getIfAvailable();
        if (svc != null) {
            IssuerSnapshot resolved = svc.resolveForDocument(
                    order.getIssuerSnapshotJson(), order.getLegalEntityId(), "SALES_ORDER");
            if (resolved != null && StringUtils.hasText(resolved.legalName())) {
                return resolved;
            }
        }
        com.ses.service.security.OrganizationScopeService resolver = organizationScopeServiceProvider.getIfAvailable();
        if (resolver == null) {
            throw BusinessException.of(500, "error.order.legalEntityResolverUnavailable");
        }
        java.time.LocalDate effectiveDate = order.getOrderDate() != null
                ? order.getOrderDate() : java.time.LocalDate.now();
        com.ses.entity.OrganizationUnit legalEntity = resolver
                .listVisibleOrganizations(order.getLegalEntityId(), effectiveDate)
                .stream()
                .sorted(java.util.Comparator
                        .comparing((com.ses.entity.OrganizationUnit unit) -> unit.getParentId() != null)
                        .thenComparing(com.ses.entity.OrganizationUnit::getId))
                .findFirst()
                .orElse(null);
        if (legalEntity == null || !StringUtils.hasText(legalEntity.getName())) {
            throw BusinessException.of(400, "error.order.legalEntityNotFound");
        }
        return new IssuerSnapshot(order.getLegalEntityId(), legalEntity.getName(), null,
                systemConfigService.getString("legal_entity." + order.getLegalEntityId() + ".address", ""),
                null, null, null, null, null,
                systemConfigService.getString(
                        "legal_entity." + order.getLegalEntityId() + ".invoice-registration-number", ""),
                null, null, null, null, null, null, null, null, null, null);
    }

    /**
     * 文書台帳へ登録し、登録したdocumentIdを返す（#239）。検索3項目を必ず入れる。
     * 台帳金額は月額・税込合計、取引日は請書日（acknowledgedDate）優先・無ければ注文日（#826）。
     * totalAmountSnapshot 自体は税抜のまま変えない。
     */
    private Long registerToLedger(SalesOrder order, Customer customer, BigDecimal totalInclTax, byte[] pdfBytes) {
        com.ses.service.DocumentService docService = documentServiceProvider.getIfAvailable();
        if (docService == null) {
            throw BusinessException.of(500, "error.order.documentServiceUnavailable");
        }
        if (order == null || pdfBytes == null || pdfBytes.length == 0) {
            throw BusinessException.of(400, "error.order.pdfDataInvalid");
        }
        try {
            com.ses.dto.document.DocumentRegisterRequest req = com.ses.dto.document.DocumentRegisterRequest.builder()
                    .documentType("ORDER_ACKNOWLEDGEMENT")
                    .title("注文請書 PDF: " + (order.getOrderNo() != null ? order.getOrderNo() : "ID:" + order.getId()))
                    .documentNo(order.getOrderNo())
                    .counterpartyType("CUSTOMER")
                    .counterpartyId(order.getCustomerId())
                    .counterpartyNameSnapshot(customer == null ? null : customer.getCompanyName())
                    .legalEntityId(order.getLegalEntityId())
                    .transactionDate(order.getAcknowledgedDate() != null
                            ? order.getAcknowledgedDate() : order.getOrderDate())
                    .amount(totalInclTax)
                    .direction("OUTGOING")
                    .originalName("order_ack_" + (order.getOrderNo() != null ? order.getOrderNo() : order.getId()) + ".pdf")
                    .contentType("application/pdf")
                    .sourceType("GENERATED")
                    .businessKey("ORDER_ACKNOWLEDGEMENT:" + order.getId())
                    .versionDiscriminator("1")
                    .targetType("SALES_ORDER")
                    .targetId(order.getId())
                    .build();
            try (java.io.InputStream is = new java.io.ByteArrayInputStream(pdfBytes)) {
                com.ses.entity.Document doc = docService.registerGenerated(req, is);
                if (doc == null || doc.getId() == null) {
                    throw BusinessException.of(500, "error.order.acknowledgementArchiveFailed");
                }
                // 注文請書も下書きのまま残さず確定し、保存期限を付ける（#1470同型）。
                docService.confirmIfDraft(doc.getId());
                return doc.getId();
            }
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            log.error("[帳票連携] 注文請書PDFの文書台帳登録失敗: orderId={}", order.getId(), e);
            throw BusinessException.of(500, "error.order.acknowledgementArchiveFailed");
        }
    }

    private Labels labels(Locale locale) {
        boolean en = "en".equals(locale.getLanguage());
        return new Labels(
                msg("salesOrder.pdf.title", locale, en ? "Order Acknowledgment" : "注文請書"),
                msg("salesOrder.pdf.amountLabel", locale,
                        en ? "Order Amount (monthly, incl. tax)" : "ご注文金額（月額・税込）"),
                msg("salesOrder.pdf.poNo", locale, en ? "Customer PO No:" : "顧客PO番号:"),
                msg("salesOrder.pdf.period", locale, en ? "Period:" : "期間:"),
                msg("salesOrder.pdf.total", locale, en ? "Total (incl. tax):" : "合計（税込）:"),
                msg("salesOrder.pdf.paymentTerms", locale, en ? "Payment Terms:" : "支払条件:"),
                msg("salesOrder.pdf.ackNote", locale,
                        en ? "We accept this order as described above." : "上記のとおり注文を請け負います。"),
                msg("salesOrder.pdf.col.no", locale, "No"),
                msg("salesOrder.pdf.col.engineer", locale, en ? "Engineer" : "作業者"),
                msg("salesOrder.pdf.col.project", locale,
                        en ? "Project / Work Description" : "案件・作業内容"),
                msg("salesOrder.pdf.col.unitPrice", locale,
                        en ? "Monthly Unit Price (excl. tax)" : "月額単価（税抜）"),
                msg("salesOrder.pdf.col.amount", locale, en ? "Amount" : "金額"),
                msg("salesOrder.pdf.col.period", locale, en ? "Period" : "期間"),
                msg("salesOrder.pdf.col.settlement", locale,
                        en ? "Settlement Terms" : "精算条件"),
                msg("salesOrder.pdf.subtotal", locale,
                        en ? "Monthly Subtotal (excl. tax)" : "月額小計（税抜）"),
                msg("salesOrder.pdf.tax", locale, en ? "Consumption Tax" : "消費税"),
                msg("salesOrder.pdf.workLocation", locale, en ? "Work Location" : "作業場所"),
                msg("salesOrder.pdf.contractType", locale, en ? "Contract Type" : "契約形態"),
                msg("salesOrder.pdf.settlementUnit", locale,
                        en ? "Settlement Unit" : "精算単位"),
                msg("salesOrder.pdf.remarks", locale, en ? "Remarks" : "備考"),
                msg("salesOrder.pdf.poIntro", locale, en
                        ? "We accept the work below in accordance with your purchase order No. {0} dated {1}."
                        : "貴社ご注文書 No. {0}（{1}付）のとおり、下記の業務をお請けいたします。"),
                msg("salesOrder.pdf.poIntroNoDate", locale, en
                        ? "We accept the work below in accordance with your purchase order No. {0}."
                        : "貴社ご注文書 No. {0} のとおり、下記の業務をお請けいたします。"),
                msg("salesOrder.pdf.poIntroDateOnly", locale, en
                        ? "We accept the work below in accordance with your purchase order dated {0}."
                        : "貴社ご注文書（{0}付）のとおり、下記の業務をお請けいたします。"),
                msg("salesOrder.pdf.intro", locale, en
                        ? "We accept the work described below."
                        : "下記の業務をお請けいたします。"),
                msg("salesOrder.pdf.basicContractNote", locale, en
                        ? "This acknowledgment is based on the {0} with your company dated {1}."
                        : "本請書は貴社との{0}（{1}付）に基づきます。"),
                msg("salesOrder.pdf.basicContractNoteNoDate", locale, en
                        ? "This acknowledgment is based on the {0} with your company."
                        : "本請書は貴社との{0}に基づきます。"));
    }

    /** 客先提出物のため要員名はイニシャル表記にする（未設定時はカナ／氏名1文字。#864）。 */
    static String initialOf(com.ses.entity.Engineer engineer) {
        String display = engineer == null ? null : EngineerDisplayNames.of(
                engineer.getInitialName(), engineer.getFullNameKana(), engineer.getFullName());
        return display != null ? display : "-";
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
