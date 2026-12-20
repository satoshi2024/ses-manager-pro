package com.ses.service.impl;

import com.lowagie.text.Document;
import com.lowagie.text.DocumentException;
import com.lowagie.text.Paragraph;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.PdfPTable;
import com.ses.common.exception.BusinessException;
import com.ses.common.form.FormFormats;
import com.ses.common.form.FormLayout;
import com.ses.dto.form.AddresseeSnapshot;
import com.ses.dto.form.IssuerSnapshot;
import com.ses.entity.Customer;
import com.ses.entity.Engineer;
import com.ses.entity.Quotation;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.service.IssuerProfileService;
import com.ses.service.QuotationPdfService;
import com.ses.service.SystemConfigService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.ByteArrayOutputStream;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 見積書PDF生成（#823 共通レイアウト）。発行者は issuer snapshot 優先
 * （提出済遷移での凍結は QuotationService 側）・無ければ profile／legacy設定。
 * 下書き（status=下書き）は DRAFT 透かし。要員名はイニシャルのみで、原価・BP名は出さない。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class QuotationPdfServiceImpl implements QuotationPdfService {

    private final SystemConfigService systemConfigService;
    private final CustomerMapper customerMapper;
    private final EngineerMapper engineerMapper;
    private final com.ses.common.util.PdfFontUtils pdfFontUtils;
    private final ObjectProvider<com.ses.service.DocumentService> documentServiceProvider;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.context.MessageSource messageSource;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ObjectProvider<IssuerProfileService> issuerProfileServiceProvider;

    /** 帳票ラベル（既存 quotation.pdf.* キー優先、無いものはロケール既定）。 */
    public record Labels(String title, String amountLabel, String dueLabel, String remarksLabel,
                         String taxNote, String colEngineer, String colTitle,
                         String colUnitPrice, String colSettlementRange) {
    }

    /** 見積書PDFの内容モデル。 */
    public record Model(FormLayout.Header header, Labels labels, String engineerInitial,
                        String itemTitle, String unitPrice, String settlementRange, String remarks) {
    }

    private String msg(String key, Locale locale, String defaultText) {
        if (messageSource == null) {
            return defaultText;
        }
        return messageSource.getMessage(key, null, defaultText,
                locale == null ? Locale.JAPANESE : locale);
    }

    @Override
    public byte[] generate(Quotation q) {
        return generate(q, Locale.JAPANESE);
    }

    @Override
    public byte[] generate(Quotation q, Locale locale) {
        if (q == null) {
            throw BusinessException.of("error.quotation.notFound");
        }
        Locale targetLocale = locale == null ? Locale.JAPANESE : locale;
        Customer customer = q.getCustomerId() != null ? customerMapper.selectById(q.getCustomerId()) : null;
        Engineer engineer = q.getEngineerId() != null ? engineerMapper.selectById(q.getEngineerId()) : null;
        IssuerSnapshot issuer = resolveIssuer(q, customer);
        Model model = buildModel(q, customer, engineer, issuer, labels(targetLocale), targetLocale);
        byte[][] issuerImages = IssuerImageLoader.load(documentServiceProvider, issuer);
        FormLayout.Header header = model.header().withImages(issuerImages[0], issuerImages[1]);

        BaseFont baseFont = pdfFontUtils.resolveCjkFont();
        Document document = FormLayout.newDocument();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try {
            FormLayout.attach(document, baos, header, baseFont);
            document.open();
            FormLayout.addHeader(document, header, baseFont);
            document.add(new Paragraph(" ", FormLayout.smallFont(baseFont)));
            document.add(buildItemsTable(model, baseFont));
            document.add(new Paragraph(" ", FormLayout.smallFont(baseFont)));
            if (StringUtils.hasText(model.remarks())) {
                document.add(new Paragraph(model.labels().remarksLabel() + model.remarks(),
                        FormLayout.normalFont(baseFont)));
            }
            document.add(new Paragraph(model.labels().taxNote(), FormLayout.normalFont(baseFont)));
            document.close();
            byte[] pdfBytes = baos.toByteArray();
            registerQuotationToLedger(q, customer, pdfBytes);
            return pdfBytes;
        } catch (DocumentException e) {
            log.error("見積書PDF生成に失敗しました: quotationNo={}", q.getQuotationNo(), e);
            throw BusinessException.of("error.quotation.pdfGenerateFailed");
        }
    }

    /** 内容モデル組み立て（純粋関数）。 */
    public static Model buildModel(Quotation q, Customer customer, Engineer engineer,
                                   IssuerSnapshot issuer, Labels labels, Locale locale) {
        AddresseeSnapshot addressee = customer == null ? null
                : new AddresseeSnapshot(customer.getCompanyName(), null, null, null, customer.getAddress());
        LocalDate issueDate = q.getCreatedAt() != null ? q.getCreatedAt().toLocalDate() : null;
        FormLayout.Header header = new FormLayout.Header(
                labels.title(), q.getQuotationNo(), issueDate, addressee, issuer,
                q.getTitle(), labels.amountLabel(), q.getUnitPrice(),
                labels.dueLabel(), q.getValidUntil(),
                "下書き".equals(q.getStatus()), null, locale);
        String remarks = joinRemarks(issuer == null ? null : issuer.defaultRemarks(), q.getRemarks());
        return new Model(header, labels, initialOf(engineer), nz(q.getTitle()),
                FormFormats.yenPlain(q.getUnitPrice()), settlementRange(q), remarks);
    }

    private PdfPTable buildItemsTable(Model model, BaseFont baseFont) throws DocumentException {
        PdfPTable table = FormLayout.styledTable(new float[]{2, 3, 2, 2},
                new String[]{model.labels().colEngineer(), model.labels().colTitle(),
                        model.labels().colUnitPrice(), model.labels().colSettlementRange()},
                FormLayout.headerFont(baseFont), FormLayout.normalFont(baseFont));
        table.addCell(FormLayout.textCell(model.engineerInitial(), FormLayout.normalFont(baseFont)));
        table.addCell(FormLayout.textCell(model.itemTitle(), FormLayout.normalFont(baseFont)));
        table.addCell(FormLayout.rightCell(model.unitPrice(), FormLayout.boldFont(baseFont)));
        table.addCell(FormLayout.textCell(model.settlementRange(), FormLayout.normalFont(baseFont)));
        return table;
    }

    private IssuerSnapshot resolveIssuer(Quotation q, Customer customer) {
        Long legalEntityId = customer == null ? null : customer.getLegalEntityId();
        IssuerProfileService svc = issuerProfileServiceProvider == null
                ? null : issuerProfileServiceProvider.getIfAvailable();
        if (svc != null) {
            IssuerSnapshot resolved = svc.resolveForDocument(
                    q.getIssuerSnapshotJson(), legalEntityId, "QUOTATION");
            if (resolved != null) {
                return resolved;
            }
        }
        return new IssuerSnapshot(legalEntityId,
                systemConfigService.getString("company.name", "SES Manager Pro"), null,
                systemConfigService.getString("company.address", ""), null,
                null, null, null, null,
                systemConfigService.getString("company.invoice-registration-number", ""),
                null, null, null, null, null,
                systemConfigService.getString("company.bank-info", ""), null, null, null, null);
    }

    /** 文書台帳（検索3項目: 取引年月日=発行日・取引金額=単価・取引先=顧客）。 */
    private void registerQuotationToLedger(Quotation q, Customer customer, byte[] pdfBytes) {
        com.ses.service.DocumentService docService = documentServiceProvider.getIfAvailable();
        if (docService == null || q == null || pdfBytes == null || pdfBytes.length == 0) {
            return;
        }
        try {
            com.ses.dto.document.DocumentRegisterRequest req = com.ses.dto.document.DocumentRegisterRequest.builder()
                    .documentType("QUOTATION")
                    .title("見積書 PDF: " + (q.getQuotationNo() != null ? q.getQuotationNo() : "ID:" + q.getId()))
                    .documentNo(q.getQuotationNo())
                    .counterpartyType("CUSTOMER")
                    .counterpartyId(q.getCustomerId())
                    .counterpartyNameSnapshot(customer == null ? null : customer.getCompanyName())
                    .legalEntityId(customer == null ? null : customer.getLegalEntityId())
                    .transactionDate(q.getCreatedAt() != null ? q.getCreatedAt().toLocalDate() : LocalDate.now())
                    .amount(q.getUnitPrice())
                    .direction("OUTGOING")
                    .originalName("quotation_" + (q.getQuotationNo() != null ? q.getQuotationNo() : q.getId()) + ".pdf")
                    .contentType("application/pdf")
                    .sourceType("GENERATED")
                    .businessKey("QUOTATION:" + q.getId())
                    .versionDiscriminator(q.getId() != null ? "quo-" + q.getId() : "v1")
                    .targetType("QUOTATION")
                    .targetId(q.getId())
                    .build();
            try (java.io.InputStream is = new java.io.ByteArrayInputStream(pdfBytes)) {
                docService.registerGenerated(req, is);
            }
        } catch (Exception e) {
            log.warn("[帳票連携] 見積書PDFの法定文書台帳登録失敗: quotationId={} error={}", q.getId(), e.getMessage());
        }
    }

    private Labels labels(Locale locale) {
        boolean en = "en".equals(locale.getLanguage());
        return new Labels(
                msg("quotation.pdf.title", locale, en ? "Quotation" : "見積書"),
                msg("quotation.pdf.amountLabel", locale, en ? "Quoted Amount (excl. tax)" : "お見積金額（税抜）"),
                msg("quotation.pdf.validUntil", locale, en ? "Valid Until:" : "有効期限:"),
                msg("quotation.pdf.remarks", locale, en ? "Remarks: " : "備考: "),
                msg("quotation.pdf.taxNote", locale,
                        en ? "Prices exclude consumption tax." : "本見積は税抜表記です。消費税は請求時の税率を適用します。"),
                msg("quotation.pdf.col.engineer", locale, en ? "Engineer" : "要員"),
                msg("quotation.pdf.col.title", locale, en ? "Subject" : "件名"),
                msg("quotation.pdf.col.unitPrice", locale, en ? "Unit Price (JPY/mo)" : "単価(円/月)"),
                msg("quotation.pdf.col.settlementRange", locale, en ? "Hours Range (h)" : "精算幅(h)"));
    }

    /** 客先提出物のため要員名はイニシャル表記にする。 */
    static String initialOf(Engineer engineer) {
        if (engineer == null || !StringUtils.hasText(engineer.getInitialName())) {
            return "-";
        }
        String init = engineer.getInitialName().trim();
        return init.isEmpty() ? "-" : init;
    }

    private static String settlementRange(Quotation q) {
        if (q.getSettlementHoursMin() == null && q.getSettlementHoursMax() == null) {
            return "-";
        }
        return FormFormats.quantity(q.getSettlementHoursMin())
                + "〜" + FormFormats.quantity(q.getSettlementHoursMax());
    }

    private static String joinRemarks(String defaultRemarks, String remarks) {
        List<String> parts = new ArrayList<>();
        if (StringUtils.hasText(defaultRemarks)) {
            parts.add(defaultRemarks.trim());
        }
        if (StringUtils.hasText(remarks)) {
            parts.add(remarks.trim());
        }
        return parts.isEmpty() ? null : String.join("\n", parts);
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
