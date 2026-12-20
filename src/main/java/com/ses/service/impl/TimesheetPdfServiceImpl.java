package com.ses.service.impl;

import com.lowagie.text.Document;
import com.lowagie.text.DocumentException;
import com.lowagie.text.Element;
import com.lowagie.text.Paragraph;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.ses.common.exception.BusinessException;
import com.ses.common.form.FormFormats;
import com.ses.common.form.FormLayout;
import com.ses.dto.form.AddresseeSnapshot;
import com.ses.dto.form.IssuerSnapshot;
import com.ses.entity.Contract;
import com.ses.entity.Customer;
import com.ses.entity.Engineer;
import com.ses.entity.Project;
import com.ses.entity.WorkRecord;
import com.ses.entity.WorkRecordDaily;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.mapper.WorkRecordDailyMapper;
import com.ses.mapper.WorkRecordMapper;
import com.ses.service.IssuerProfileService;
import com.ses.service.SystemConfigService;
import com.ses.service.TimesheetPdfService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.ByteArrayOutputStream;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 作業報告書（月報）PDF生成（#823 共通レイアウト）。発行者は契約の法人から
 * {@link IssuerProfileService#resolveForDocument}（snapshot列は無いため profile／legacy）。
 * 文書台帳の検索3項目は amount=billingAmount・transactionDate=対象月末・counterparty=顧客。
 * 支払額（paymentAmount）・原価・BP名は出さない。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TimesheetPdfServiceImpl implements TimesheetPdfService {

    private final WorkRecordMapper workRecordMapper;
    private final WorkRecordDailyMapper workRecordDailyMapper;
    private final ContractMapper contractMapper;
    private final EngineerMapper engineerMapper;
    private final ProjectMapper projectMapper;
    private final CustomerMapper customerMapper;
    private final com.ses.common.util.PdfFontUtils pdfFontUtils;
    private final ObjectProvider<com.ses.service.DocumentService> documentServiceProvider;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ObjectProvider<IssuerProfileService> issuerProfileServiceProvider;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private SystemConfigService systemConfigService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.context.MessageSource messageSource;

    /** 日次1行の内容モデル。 */
    public record Row(String date, String start, String end, String breakMinutes,
                      String workedHours, String remarks) {
    }

    /** 作業報告書PDFの内容モデル。 */
    public record Model(FormLayout.Header header, List<String> infoLines, List<Row> rows,
                        String totalHoursLine, String defaultRemarks) {
    }

    @Override
    public byte[] generate(Long workRecordId) {
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        WorkRecord record = workRecordMapper.selectByIdForTenant(workRecordId, tenantId);
        if (record == null) {
            throw BusinessException.of("error.workRecord.notFound2");
        }
        Contract contract = contractMapper.selectByIdForTenant(record.getContractId(), tenantId);
        Engineer engineer = contract != null && contract.getEngineerId() != null
                ? engineerMapper.selectByIdForTenant(contract.getEngineerId(), tenantId) : null;
        Project project = contract != null && contract.getProjectId() != null
                ? projectMapper.selectByIdForTenant(contract.getProjectId(), tenantId) : null;
        Customer customer = contract != null && contract.getCustomerId() != null
                ? customerMapper.selectByIdForTenant(contract.getCustomerId(), tenantId) : null;
        List<WorkRecordDaily> dailies = workRecordDailyMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<WorkRecordDaily>()
                        .eq("work_record_id", workRecordId).orderByAsc("work_date"));

        Locale locale = Locale.JAPANESE;
        IssuerSnapshot issuer = resolveIssuer(contract);
        Model model = buildModel(record, engineer, project, customer, dailies, issuer,
                LocalDate.now(), msg("timesheet.pdf.title", locale, "作業報告書"), locale);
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
            for (String info : model.infoLines()) {
                document.add(new Paragraph(info, FormLayout.normalFont(baseFont)));
            }
            document.add(new Paragraph(" ", FormLayout.smallFont(baseFont)));
            if (!model.rows().isEmpty()) {
                document.add(buildDailyTable(model, baseFont, locale));
            }
            document.add(new Paragraph(" ", FormLayout.smallFont(baseFont)));
            document.add(new Paragraph(model.totalHoursLine(), FormLayout.boldFont(baseFont)));
            if (StringUtils.hasText(model.defaultRemarks())) {
                document.add(new Paragraph(model.defaultRemarks(), FormLayout.normalFont(baseFont)));
            }
            document.add(new Paragraph(" ", FormLayout.smallFont(baseFont)));
            document.add(buildApprovalTable(baseFont, locale));
            document.close();
            byte[] pdfBytes = baos.toByteArray();
            registerTimesheetToLedger(record, contract, customer, pdfBytes);
            return pdfBytes;
        } catch (DocumentException e) {
            log.error("作業報告書PDF生成に失敗しました: workRecordId={}", workRecordId, e);
            throw BusinessException.of("error.workRecord.pdfGenerateFailed");
        }
    }

    /** 内容モデル組み立て（純粋関数）。 */
    public static Model buildModel(WorkRecord record, Engineer engineer, Project project,
                                   Customer customer, List<WorkRecordDaily> dailies,
                                   IssuerSnapshot issuer, LocalDate issueDate,
                                   String title, Locale locale) {
        AddresseeSnapshot addressee = customer == null ? null
                : new AddresseeSnapshot(customer.getCompanyName(), null, null, null, customer.getAddress());
        String subject = subjectOf(record.getWorkMonth(), locale);
        FormLayout.Header header = new FormLayout.Header(
                title, "WR-" + record.getId(), issueDate, addressee, issuer,
                subject, null, null, null, null, false, null, locale);
        List<String> info = new ArrayList<>();
        info.add("対象月: " + nz(record.getWorkMonth()));
        info.add("要員名: " + (engineer != null ? nz(engineer.getFullName()) : "-"));
        info.add("案件名: " + (project != null ? nz(project.getProjectName()) : "-"));
        info.add("客先名: " + (customer != null ? nz(customer.getCompanyName()) : "-"));
        List<Row> rows = new ArrayList<>();
        if (dailies != null) {
            for (WorkRecordDaily d : dailies) {
                rows.add(new Row(
                        FormFormats.date(d.getWorkDate(), locale),
                        d.getStartTime() != null ? d.getStartTime().toString() : "",
                        d.getEndTime() != null ? d.getEndTime().toString() : "",
                        d.getBreakMinutes() != null ? String.valueOf(d.getBreakMinutes()) : "0",
                        d.getWorkedHours() != null ? FormFormats.hours(d.getWorkedHours()) : "",
                        nz(d.getRemarks())));
            }
        }
        String total = "合計稼働時間: " + FormFormats.hours(
                record.getActualHours() == null ? java.math.BigDecimal.ZERO : record.getActualHours());
        return new Model(header, info, rows, total,
                issuer == null ? null : issuer.defaultRemarks());
    }

    private IssuerSnapshot resolveIssuer(Contract contract) {
        Long legalEntityId = contract == null ? null : contract.getLegalEntityId();
        IssuerProfileService svc = issuerProfileServiceProvider == null
                ? null : issuerProfileServiceProvider.getIfAvailable();
        if (svc != null) {
            IssuerSnapshot resolved = svc.resolveForDocument(null, legalEntityId, "TIMESHEET");
            if (resolved != null) {
                return resolved;
            }
        }
        if (systemConfigService == null) {
            return null;
        }
        return new IssuerSnapshot(legalEntityId,
                systemConfigService.getString("company.name", "SES Manager Pro"), null,
                systemConfigService.getString("company.address", ""), null,
                null, null, null, null,
                systemConfigService.getString("company.invoice-registration-number", ""),
                null, null, null, null, null, null, null, null, null, null);
    }

    /**
     * 文書台帳登録。検索3項目（#823）: amount=billingAmount、
     * transactionDate=対象月末、counterparty=顧客（ID＋名称snapshot）。
     */
    private void registerTimesheetToLedger(WorkRecord record, Contract contract,
                                           Customer customer, byte[] pdfBytes) {
        com.ses.service.DocumentService docService = documentServiceProvider.getIfAvailable();
        if (docService == null || record == null || pdfBytes == null || pdfBytes.length == 0) {
            return;
        }
        try {
            com.ses.dto.document.DocumentRegisterRequest req = com.ses.dto.document.DocumentRegisterRequest.builder()
                    .documentType("WORK_REPORT")
                    .title("作業報告書 PDF: " + record.getWorkMonth() + " ID:" + record.getId())
                    .documentNo("WR-" + record.getId())
                    .counterpartyType(contract != null && contract.getCustomerId() != null ? "CUSTOMER" : null)
                    .counterpartyId(contract != null ? contract.getCustomerId() : null)
                    .counterpartyNameSnapshot(customer == null ? null : customer.getCompanyName())
                    .legalEntityId(contract == null ? null : contract.getLegalEntityId())
                    .transactionDate(workMonthEnd(record))
                    .amount(record.getBillingAmount())
                    .direction("OUTGOING")
                    .originalName("timesheet_" + record.getWorkMonth() + "_" + record.getId() + ".pdf")
                    .contentType("application/pdf")
                    .sourceType("GENERATED")
                    .businessKey("WORK_RECORD:" + record.getId())
                    .versionDiscriminator("wr-" + record.getId())
                    .targetType("WORK_RECORD")
                    .targetId(record.getId())
                    .build();
            try (java.io.InputStream is = new java.io.ByteArrayInputStream(pdfBytes)) {
                docService.registerGenerated(req, is);
            }
        } catch (Exception e) {
            log.warn("[帳票連携] 作業報告書PDFの法定文書台帳登録失敗: workRecordId={} error={}", record.getId(), e.getMessage());
        }
    }

    /** 対象月（yyyy-MM）の月末。形式不正時は更新日時→当日に倒す。 */
    static LocalDate workMonthEnd(WorkRecord record) {
        if (record != null && StringUtils.hasText(record.getWorkMonth())) {
            try {
                return YearMonth.parse(record.getWorkMonth().trim()).atEndOfMonth();
            } catch (Exception ignored) {
                // 下のフォールバックへ
            }
        }
        if (record != null && record.getUpdatedAt() != null) {
            return record.getUpdatedAt().toLocalDate();
        }
        return LocalDate.now();
    }

    private PdfPTable buildDailyTable(Model model, BaseFont baseFont, Locale locale)
            throws DocumentException {
        PdfPTable table = FormLayout.styledTable(new float[]{2, 2, 2, 1.5f, 1.5f, 3},
                new String[]{msg("timesheet.pdf.col.date", locale, "日付"),
                        msg("timesheet.pdf.col.start", locale, "開始"),
                        msg("timesheet.pdf.col.end", locale, "終了"),
                        msg("timesheet.pdf.col.break", locale, "休憩(分)"),
                        msg("timesheet.pdf.col.hours", locale, "稼働(h)"),
                        msg("timesheet.pdf.col.remarks", locale, "備考")},
                FormLayout.headerFont(baseFont), FormLayout.normalFont(baseFont));
        for (Row row : model.rows()) {
            table.addCell(FormLayout.textCell(row.date(), FormLayout.normalFont(baseFont)));
            table.addCell(FormLayout.textCell(row.start(), FormLayout.normalFont(baseFont)));
            table.addCell(FormLayout.textCell(row.end(), FormLayout.normalFont(baseFont)));
            table.addCell(FormLayout.rightCell(row.breakMinutes(), FormLayout.normalFont(baseFont)));
            table.addCell(FormLayout.rightCell(row.workedHours(), FormLayout.normalFont(baseFont)));
            table.addCell(FormLayout.textCell(row.remarks(), FormLayout.normalFont(baseFont)));
        }
        return table;
    }

    private PdfPTable buildApprovalTable(BaseFont baseFont, Locale locale) throws DocumentException {
        PdfPTable table = FormLayout.styledTable(new float[]{1, 1},
                new String[]{msg("timesheet.pdf.customerSeal", locale, "客先確認印"),
                        msg("timesheet.pdf.companySeal", locale, "自社確認印")},
                FormLayout.headerFont(baseFont), FormLayout.normalFont(baseFont));
        table.setWidthPercentage(60);
        table.setHorizontalAlignment(Element.ALIGN_RIGHT);
        PdfPCell c1 = new PdfPCell(new com.lowagie.text.Phrase(" ", FormLayout.normalFont(baseFont)));
        c1.setFixedHeight(50);
        PdfPCell c2 = new PdfPCell(new com.lowagie.text.Phrase(" ", FormLayout.normalFont(baseFont)));
        c2.setFixedHeight(50);
        table.addCell(c1);
        table.addCell(c2);
        return table;
    }

    private String msg(String key, Locale locale, String defaultText) {
        if (messageSource == null) {
            return defaultText;
        }
        return messageSource.getMessage(key, null, defaultText, locale);
    }

    private static String subjectOf(String workMonth, Locale locale) {
        if (StringUtils.hasText(workMonth)) {
            try {
                YearMonth ym = YearMonth.parse(workMonth.trim());
                boolean en = locale != null && "en".equals(locale.getLanguage());
                return en ? ym + " Work Report"
                        : ym.getYear() + "年" + ym.getMonthValue() + "月分 作業報告書";
            } catch (Exception ignored) {
                // 下の既定へ
            }
        }
        return null;
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
