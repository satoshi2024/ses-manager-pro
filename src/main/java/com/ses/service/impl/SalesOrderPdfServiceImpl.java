package com.ses.service.impl;

import com.lowagie.text.Document;
import com.lowagie.text.DocumentException;
import com.lowagie.text.Element;
import com.lowagie.text.Paragraph;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.PdfPTable;
import com.ses.common.exception.BusinessException;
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
import com.ses.service.SystemConfigService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 注文請書PDF生成（#823 共通レイアウト）。発行者は issuer snapshot 優先
 * （受領確認での凍結は SalesOrderService 側）・無ければ profile、さらに無ければ
 * legal_entity_id から組織名＋設定キーの従来解決。global設定への fallback は禁止。
 * 下書きは DRAFT 透かし。要員名はイニシャル、金額は {@code ¥1,234,567} 書式。
 * 原価・支払額・BP名は出さない。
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

    /** 帳票ラベル（既存 salesOrder.pdf.* キー優先）。 */
    public record Labels(String title, String amountLabel, String poNo, String period,
                         String total, String paymentTerms, String ackNote,
                         String colNo, String colEngineer, String colProject,
                         String colUnitPrice, String colAmount) {
    }

    /** 明細1行の内容モデル（要員はイニシャル解決済み）。 */
    public record Row(String no, String engineerInitial, String projectName,
                      String unitPrice, String amount) {
    }

    /** 注文請書PDFの内容モデル。 */
    public record Model(FormLayout.Header header, Labels labels, List<Row> rows,
                        BigDecimal total, List<String> infoLines) {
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
        Locale targetLocale = locale == null ? Locale.JAPANESE : locale;
        Customer customer = order.getCustomerId() != null
                ? customerMapper.selectById(order.getCustomerId()) : null;
        List<SalesOrderLine> lines = lineMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<SalesOrderLine>()
                        .eq(SalesOrderLine::getOrderId, order.getId())
                        .orderByAsc(SalesOrderLine::getLineNo));
        IssuerSnapshot issuer = resolveIssuer(order);
        List<Row> rows = new ArrayList<>();
        for (SalesOrderLine line : lines) {
            com.ses.entity.Engineer engineer = line.getEngineerId() == null ? null
                    : engineerMapper.selectById(line.getEngineerId());
            com.ses.entity.Project project = line.getProjectId() == null ? null
                    : projectMapper.selectById(line.getProjectId());
            rows.add(new Row(String.valueOf(line.getLineNo()), initialOf(engineer),
                    project == null ? "-" : nz(project.getProjectName()),
                    FormFormats.yenPlain(line.getUnitPrice()),
                    FormFormats.yenPlain(line.getAmount())));
        }
        BigDecimal linesTotal = lines.stream()
                .map(l -> l.getAmount() == null ? BigDecimal.ZERO : l.getAmount())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        Model model = buildModel(order, customer, rows, linesTotal, issuer, labels(targetLocale), targetLocale);
        byte[][] issuerImages = IssuerImageLoader.load(documentServiceProvider, issuer);
        FormLayout.Header header = model.header().withImages(issuerImages[0], issuerImages[1]);

        BaseFont baseFont = pdfFontUtils.resolveCjkFont();
        Document document = FormLayout.newDocument();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try {
            FormLayout.attach(document, baos, header, baseFont);
            document.open();
            FormLayout.addHeader(document, header, baseFont);
            for (String info : model.infoLines()) {
                document.add(new Paragraph(info, FormLayout.normalFont(baseFont)));
            }
            document.add(new Paragraph(" ", FormLayout.smallFont(baseFont)));
            document.add(buildItemsTable(model, baseFont));
            document.add(new Paragraph(" ", FormLayout.smallFont(baseFont)));
            Paragraph totalPara = new Paragraph(model.labels().total() + " "
                    + FormFormats.yen(model.total(), targetLocale), FormLayout.boldFont(baseFont));
            totalPara.setAlignment(Element.ALIGN_RIGHT);
            document.add(totalPara);
            document.add(new Paragraph(" ", FormLayout.smallFont(baseFont)));
            if (StringUtils.hasText(order.getPaymentTermsSnapshot())) {
                document.add(new Paragraph(model.labels().paymentTerms() + " "
                        + order.getPaymentTermsSnapshot(), FormLayout.normalFont(baseFont)));
            }
            if (issuer != null && StringUtils.hasText(issuer.defaultRemarks())) {
                document.add(new Paragraph(issuer.defaultRemarks(), FormLayout.normalFont(baseFont)));
            }
            document.add(new Paragraph(model.labels().ackNote(), FormLayout.normalFont(baseFont)));
            document.close();
            byte[] pdfBytes = baos.toByteArray();
            Long documentId = registerToLedger(order, customer, model.total(), pdfBytes);
            return new GeneratedPdf(pdfBytes, documentId);
        } catch (DocumentException e) {
            log.error("注文請書PDF生成に失敗しました: orderNo={}", order.getOrderNo(), e);
            throw BusinessException.of("error.order.pdfGenerateFailed");
        }
    }

    /** 内容モデル組み立て（純粋関数）。 */
    public static Model buildModel(SalesOrder order, Customer customer, List<Row> rows,
                                   BigDecimal linesTotal, IssuerSnapshot issuer, Labels labels, Locale locale) {
        AddresseeSnapshot addressee = customer == null ? null
                : new AddresseeSnapshot(customer.getCompanyName(), null, null, null, customer.getAddress());
        // 合計は totalAmountSnapshot 優先、無ければ明細合計。
        BigDecimal total = order.getTotalAmountSnapshot() != null
                ? order.getTotalAmountSnapshot()
                : (linesTotal == null ? BigDecimal.ZERO : linesTotal);
        FormLayout.Header header = new FormLayout.Header(
                labels.title(), order.getOrderNo(), order.getOrderDate(), addressee, issuer,
                null, labels.amountLabel(), total,
                null, null, "下書き".equals(order.getStatus()), null, locale);
        List<String> info = new ArrayList<>();
        if (StringUtils.hasText(order.getCustomerPoNo())) {
            info.add(labels.poNo() + " " + order.getCustomerPoNo());
        }
        if (order.getStartDate() != null || order.getEndDate() != null) {
            info.add(labels.period() + " " + FormFormats.date(order.getStartDate(), locale)
                    + " 〜 " + FormFormats.date(order.getEndDate(), locale));
        }
        return new Model(header, labels, rows, total, info);
    }

    private PdfPTable buildItemsTable(Model model, BaseFont baseFont) throws DocumentException {
        PdfPTable table = FormLayout.styledTable(new float[]{1, 3, 3, 2, 2},
                new String[]{model.labels().colNo(), model.labels().colEngineer(),
                        model.labels().colProject(), model.labels().colUnitPrice(),
                        model.labels().colAmount()},
                FormLayout.headerFont(baseFont), FormLayout.normalFont(baseFont));
        for (Row row : model.rows()) {
            table.addCell(FormLayout.centerCell(row.no(), FormLayout.normalFont(baseFont)));
            table.addCell(FormLayout.textCell(row.engineerInitial(), FormLayout.normalFont(baseFont)));
            table.addCell(FormLayout.textCell(row.projectName(), FormLayout.normalFont(baseFont)));
            table.addCell(FormLayout.rightCell(row.unitPrice(), FormLayout.normalFont(baseFont)));
            table.addCell(FormLayout.rightCell(row.amount(), FormLayout.boldFont(baseFont)));
        }
        return table;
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

    /** 文書台帳へ登録し、登録したdocumentIdを返す（#239）。検索3項目を必ず入れる。 */
    private Long registerToLedger(SalesOrder order, Customer customer, BigDecimal total, byte[] pdfBytes) {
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
                    .transactionDate(order.getOrderDate())
                    .amount(order.getTotalAmountSnapshot() != null ? order.getTotalAmountSnapshot() : total)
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
                msg("salesOrder.pdf.amountLabel", locale, en ? "Order Amount" : "ご注文金額"),
                msg("salesOrder.pdf.poNo", locale, en ? "Customer PO No:" : "顧客PO番号:"),
                msg("salesOrder.pdf.period", locale, en ? "Period:" : "期間:"),
                msg("salesOrder.pdf.total", locale, en ? "Total:" : "合計:"),
                msg("salesOrder.pdf.paymentTerms", locale, en ? "Payment Terms:" : "支払条件:"),
                msg("salesOrder.pdf.ackNote", locale,
                        en ? "We accept this order as described above." : "上記のとおり注文を請け負います。"),
                msg("salesOrder.pdf.col.no", locale, "No"),
                msg("salesOrder.pdf.col.engineer", locale, en ? "Engineer" : "要員"),
                msg("salesOrder.pdf.col.project", locale, en ? "Project" : "案件"),
                msg("salesOrder.pdf.col.unitPrice", locale, en ? "Unit Price" : "単価"),
                msg("salesOrder.pdf.col.amount", locale, en ? "Amount" : "金額"));
    }

    /** 客先提出物のため要員名はイニシャル表記にする（見積書・請求書と統一）。 */
    static String initialOf(com.ses.entity.Engineer engineer) {
        if (engineer == null || !StringUtils.hasText(engineer.getInitialName())) {
            return "-";
        }
        return engineer.getInitialName().trim();
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
