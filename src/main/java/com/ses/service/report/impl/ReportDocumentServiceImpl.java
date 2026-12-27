package com.ses.service.report.impl;

import com.ses.common.exception.BusinessException;
import com.ses.common.audit.ExecutionActorContext;
import com.ses.common.util.PdfFontUtils;
import com.ses.dto.document.DocumentRegisterRequest;
import com.ses.dto.report.ReportDocumentArtifact;
import com.ses.entity.Document;
import com.ses.entity.DocumentVersion;
import com.ses.entity.ReportRun;
import com.ses.entity.ReportSectionSnapshot;
import com.ses.mapper.DocumentVersionMapper;
import com.ses.service.DocumentService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.report.ReportDocumentService;
import com.ses.service.report.ReportSnapshotService;
import com.lowagie.text.Chunk;
import com.lowagie.text.Font;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.PdfWriter;
import lombok.RequiredArgsConstructor;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

/**
 * rendererはReportSectionSnapshot.valueJsonだけを読み、正本DBを再集計しない。
 * CSV/XLSXの文字列セルはformula injectionを防止し、PDFは既存の日本語font utilityを利用する。
 */
@Service
@RequiredArgsConstructor
public class ReportDocumentServiceImpl implements ReportDocumentService {

    private static final int MAX_ARTIFACT_BYTES = 25 * 1024 * 1024;
    private final ReportSnapshotService snapshotService;
    private final DocumentService documentService;
    private final DocumentVersionMapper documentVersionMapper;
    private final PdfFontUtils pdfFontUtils;
    private final org.springframework.context.MessageSource messageSource;
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper;

    @Override
    public byte[] render(Long runId, String format) {
        // 直接ダウンロードだけ閲覧者の表示言語に合わせる（PR #693 review）。
        return render(runId, format, exportLocale());
    }

    private byte[] render(Long runId, String format, java.util.Locale locale) {
        ReportRun run = snapshotService.findRun(runId);
        if (!"SUCCEEDED".equals(run.getStatus())) {
            throw BusinessException.of(400, "error.managementReport.documentRunNotReady");
        }
        List<ReportSectionSnapshot> sections = snapshotService.listSections(runId);
        if (sections.stream().anyMatch(section -> !"SUCCEEDED".equals(section.getSectionStatus()))) {
            throw BusinessException.of(400, "error.managementReport.documentSectionFailed");
        }
        byte[] bytes = switch (normalizeFormat(format)) {
            case "PDF" -> renderPdf(run, sections, locale);
            case "XLSX" -> renderXlsx(run, sections, locale);
            case "CSV" -> renderCsv(run, sections, locale);
            default -> throw BusinessException.of(400, "error.managementReport.formatInvalid");
        };
        if (bytes.length == 0 || bytes.length > MAX_ARTIFACT_BYTES) {
            throw BusinessException.of(400, "error.managementReport.documentTooLarge");
        }
        return bytes;
    }

    @Override
    public ReportDocumentArtifact register(Long runId, String format) {
        String normalized = normalizeFormat(format);
        ReportRun run = snapshotService.findRun(runId);
        // businessKeyで冪等な共有文書なので、最初に登録した人（配布する管理者や
        // 最初の受信者）の表示言語で全員分を固定しない。tenant既定言語の仕組みは
        // 無く、WebConfigの既定も日本語のため、登録文書は常に日本語にする。
        byte[] bytes = render(runId, normalized, java.util.Locale.JAPANESE);
        String hash = sha256(bytes);
        String extension = normalized.toLowerCase(java.util.Locale.ROOT);
        String contentType = switch (normalized) {
            case "PDF" -> "application/pdf";
            case "XLSX" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
            default -> "text/csv; charset=UTF-8";
        };
        DocumentRegisterRequest request = DocumentRegisterRequest.builder()
                .documentType("MANAGEMENT_REPORT")
                .title("月次管理レポート " + run.getPeriodFrom().toString().substring(0, 7) + " (" + normalized + ")")
                .transactionDate(run.getPeriodTo())
                .direction("INTERNAL")
                .sourceType("GENERATED")
                .businessKey("MANAGEMENT_REPORT:" + runId + ":" + normalized)
                .versionDiscriminator(run.getSourcePolicyHash() + ":" + normalized)
                .originalName("management-report-" + run.getPeriodFrom().toString().substring(0, 7) + "." + extension)
                .contentType(contentType)
                .actorType(ExecutionActorContext.resolve().actorType())
                .confirmationSource(ExecutionActorContext.resolve().confirmationSource())
                .humanUserId(ExecutionActorContext.resolve().humanUserId())
                .correlationId(ExecutionActorContext.resolve().correlationId())
                .idempotencyKey(ExecutionActorContext.resolve().idempotencyKey())
                .createdBy(ExecutionActorContext.resolve().humanUserId())
                .build();
        Document document = documentService.registerGenerated(request, new java.io.ByteArrayInputStream(bytes));
        if (document != null && "DRAFT".equals(document.getStatus())) {
            documentService.confirm(document.getId());
        }
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        if (document.getTenantId() == null || !tenantId.equals(document.getTenantId())) {
            throw BusinessException.of(403, "error.tenant.contextMismatch");
        }
        // 文書・版は registerGenerated が別transactionでcommitする。配布の外枠transactionでは通常のSELECTだと
        // snapshot開始後の版が見えず初回の配布だけ403になるため、current readで読む（#550。confirm と同じ扱い）。
        DocumentVersion version = documentVersionMapper.findLatestByTenantAndDocumentIdForUpdate(tenantId, document.getId());
        return new ReportDocumentArtifact(runId, normalized, hash, document, version);
    }

    /**
     * 直接ダウンロードの言語（#673）。表示言語（cookieが {@code LocaleContextHolder} へ入る）に
     * 合わせ、要求の文脈が無ければ日本語にする（サーバーOSのロケールで変えない）。
     * 共有される登録文書（{@link #register}）には使わない。
     */
    private java.util.Locale exportLocale() {
        org.springframework.context.i18n.LocaleContext context =
                org.springframework.context.i18n.LocaleContextHolder.getLocaleContext();
        java.util.Locale locale = context == null ? null : context.getLocale();
        return locale == null ? java.util.Locale.JAPANESE : locale;
    }

    private String label(String key, String japaneseDefault, java.util.Locale locale) {
        return messageSource.getMessage(key, null, japaneseDefault, locale);
    }

    /** 画面（management-reports.js）と同じ表示名key。未知のコードはデータを落とさず値そのものを出す。 */
    private String codeLabel(String prefix, String code, java.util.Locale locale) {
        if (code == null || code.isBlank()) {
            return "";
        }
        return messageSource.getMessage(prefix + code, null, code, locale);
    }

    private String cutoffLabel(ReportRun run, java.util.Locale locale) {
        return codeLabel("managementReport.cutoff.", run.getCutoffKind(), locale);
    }

    private String sectionLabel(ReportSectionSnapshot section, java.util.Locale locale) {
        return codeLabel("managementReport.section.", section.getSectionKey(), locale);
    }

    private String statusLabel(ReportSectionSnapshot section, java.util.Locale locale) {
        return codeLabel("managementReport.status.", section.getSectionStatus(), locale);
    }

    /** 分類はDB値が日本語のため、画面と同じく表示言語へ写す（未知の値はそのまま）。 */
    private String factTypeLabel(ReportSectionSnapshot section, java.util.Locale locale) {
        String code = java.util.Map.of("実績", "ACTUAL", "予測", "FORECAST", "未提供", "UNAVAILABLE")
                .get(section.getFactType() == null ? "" : section.getFactType());
        return code == null ? nullToEmpty(section.getFactType())
                : codeLabel("managementReport.factType.", code, locale);
    }

    private String confirmationLabel(ReportSectionSnapshot section, java.util.Locale locale) {
        String code = java.util.Map.of("確定", "CONFIRMED", "速報", "PRELIMINARY")
                .get(section.getConfirmation() == null ? "" : section.getConfirmation());
        return code == null ? nullToEmpty(section.getConfirmation())
                : codeLabel("managementReport.confirmation.", code, locale);
    }

    private String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private String dateTimeLabel(java.time.LocalDateTime value) {
        return value == null ? ""
                : value.format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
    }

    private String[] sectionHeaders(java.util.Locale locale) {
        return new String[]{
                label("managementReport.section", "項目", locale),
                label("managementReport.status", "状態", locale),
                label("managementReport.factType", "実績・予測", locale),
                label("managementReport.confirmation", "確定・速報", locale),
                label("managementReport.dataAsOf", "データ基準日時", locale),
                label("managementReport.hash", "検証コード", locale),
                label("managementReport.value", "値", locale)};
    }

    private String[] sectionRow(ReportSectionSnapshot section, java.util.Locale locale) {
        return new String[]{sectionLabel(section, locale), statusLabel(section, locale),
                factTypeLabel(section, locale), confirmationLabel(section, locale),
                dateTimeLabel(section.getDataAsOfAt()), nullToEmpty(section.getSnapshotHash()),
                String.join("\n", valueLines(section.getValueJson(), locale))};
    }

    /**
     * 値を生のJSONで出さず、画面と同じく「項目名: 値」の行へ展開する（#673）。
     * 項目名は画面と共通の {@code managementReport.valueKey.*}、整数値の金額などは桁区切り、
     * 真偽は「はい／いいえ」、ISO日時は分まで。未知の項目名はデータを失わないよう項目名のまま出し
     * （画面と同じ）、JSONとして読めない値は従来どおりそのまま1行で出す。
     */
    private List<String> valueLines(String valueJson, java.util.Locale locale) {
        if (valueJson == null || valueJson.isBlank()) {
            return List.of();
        }
        com.fasterxml.jackson.databind.JsonNode parsed;
        try {
            parsed = objectMapper.readTree(valueJson);
        } catch (Exception ex) {
            return List.of(valueJson);
        }
        if (parsed == null || parsed.isNull()) {
            return List.of();
        }
        List<String> lines = new java.util.ArrayList<>();
        walkValue(parsed, "", lines, locale);
        return lines;
    }

    private void walkValue(com.fasterxml.jackson.databind.JsonNode node, String prefix,
                           List<String> lines, java.util.Locale locale) {
        if (node.isObject() || node.isArray()) {
            if (node.isEmpty()) {
                if (!prefix.isEmpty()) {
                    lines.add(prefix + com.ses.common.form.FormFormats.colonMark(locale));
                }
                return;
            }
            if (node.isArray()) {
                for (int i = 0; i < node.size(); i++) {
                    walkValue(node.get(i), joinPrefix(prefix, String.valueOf(i + 1)), lines, locale);
                }
            } else {
                node.fields().forEachRemaining(entry -> walkValue(entry.getValue(),
                        joinPrefix(prefix, codeLabel("managementReport.valueKey.", entry.getKey(), locale)),
                        lines, locale));
            }
            return;
        }
        String display = scalarLabel(node, locale);
        lines.add(prefix.isEmpty() ? display
                : prefix + com.ses.common.form.FormFormats.labelSeparator(locale) + display);
    }

    private String joinPrefix(String prefix, String label) {
        return prefix.isEmpty() ? label : prefix + " / " + label;
    }

    private String scalarLabel(com.fasterxml.jackson.databind.JsonNode node, java.util.Locale locale) {
        if (node == null || node.isNull()) {
            return "";
        }
        if (node.isBoolean()) {
            return node.booleanValue()
                    ? label("managementReport.yes", "はい", locale)
                    : label("managementReport.no", "いいえ", locale);
        }
        if (node.isIntegralNumber()) {
            return java.text.NumberFormat.getIntegerInstance(locale).format(node.bigIntegerValue());
        }
        if (node.isNumber()) {
            java.math.BigDecimal value = node.decimalValue().stripTrailingZeros();
            // 管理会計の金額は 1.95E+6 のような小数表記で保存されるため、整数値の数値は
            // 表記によらず桁区切りする（#747）。小数部を持つ稼働率などは従来どおり
            // そのまま出し、桁区切りや丸めで値を変えない。
            if (value.scale() <= 0) {
                return java.text.NumberFormat.getIntegerInstance(locale).format(value.toBigIntegerExact());
            }
            return value.toPlainString();
        }
        String text = node.asText("");
        java.util.regex.Matcher matched = java.util.regex.Pattern
                .compile("^(\\d{4}-\\d{2}-\\d{2})T(\\d{2}:\\d{2})").matcher(text);
        return matched.find() ? matched.group(1) + " " + matched.group(2) : text;
    }

    private byte[] renderPdf(ReportRun run, List<ReportSectionSnapshot> sections, java.util.Locale locale) {
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            com.lowagie.text.Document document = new com.lowagie.text.Document(PageSize.A4, 36, 36, 36, 36);
            PdfWriter.getInstance(document, output);
            // #1338: 表示言語のラベルを描くため言語別フォントを使う。日本語フォント
            // （ipaexg）は簡体字の一部とハングル全てを欠くため、zh/ko PDFで欠字になっていた。
            BaseFont baseFont = pdfFontUtils.resolveCjkFont(locale);
            Font font = new Font(baseFont, 9, Font.NORMAL);
            Font titleFont = new Font(baseFont, 15, Font.BOLD);
            document.open();
            document.add(new Paragraph(label("managementReport.export.title", "月次管理レポート", locale), titleFont));
            // #673: cutoff・dataAsOf・snapshot schema等の内部ラベル／内部版番号は出さず、画面の生成結果と同じ文言にする。
            document.add(new Paragraph(messageSource.getMessage("managementReport.resultSummary",
                    new Object[]{run.getPeriodFrom(), run.getPeriodTo(), cutoffLabel(run, locale),
                            nullToEmpty(run.getTimezoneId()), dateTimeLabel(run.getDataAsOfAt())},
                    "対象期間: {0}～{1} ／ 集計基準: {2} ／ タイムゾーン: {3} ／ データ基準日時: {4}", locale), font));
            for (ReportSectionSnapshot section : sections) {
                document.add(new Paragraph("", font));
                document.add(new Paragraph(sectionLabel(section, locale) + " [" + factTypeLabel(section, locale)
                        + "/" + confirmationLabel(section, locale) + "]", new Font(baseFont, 11, Font.BOLD)));
                String sep = com.ses.common.form.FormFormats.labelSeparator(locale);
                document.add(new Paragraph(label("managementReport.status", "状態", locale) + sep
                        + statusLabel(section, locale)
                        + " / " + label("managementReport.dataAsOf", "データ基準日時", locale) + sep
                        + dateTimeLabel(section.getDataAsOfAt())
                        + " / " + label("managementReport.hash", "検証コード", locale) + sep
                        + nullToEmpty(section.getSnapshotHash()), font));
                for (String line : valueLines(section.getValueJson(), locale)) {
                    Paragraph value = new Paragraph();
                    value.setFont(font);
                    value.add(PdfFontUtils.phrase(line, font));
                    document.add(value);
                }
            }
            document.close();
            return output.toByteArray();
        } catch (Exception ex) {
            throw BusinessException.of(500, "error.managementReport.pdfGenerationFailed");
        }
    }

    private byte[] renderXlsx(ReportRun run, List<ReportSectionSnapshot> sections, java.util.Locale locale) {
        try (SXSSFWorkbook workbook = new SXSSFWorkbook(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet(label("managementReport.export.title", "月次管理レポート", locale));
            Row metadata = sheet.createRow(0);
            metadata.createCell(0).setCellValue(label("managementReport.export.period", "対象期間", locale));
            metadata.createCell(1).setCellValue(run.getPeriodFrom() + " ～ " + run.getPeriodTo());
            Row cutoff = sheet.createRow(1);
            cutoff.createCell(0).setCellValue(label("managementReport.cutoff", "集計基準", locale)
                    + " / " + label("managementReport.dataAsOf", "データ基準日時", locale)
                    + " / " + label("managementReport.export.timezone", "タイムゾーン", locale));
            cutoff.createCell(1).setCellValue(cutoffLabel(run, locale) + " / " + dateTimeLabel(run.getDataAsOfAt())
                    + " / " + nullToEmpty(run.getTimezoneId()));
            writeXlsxRow(sheet.createRow(3), sectionHeaders(locale));
            int rowIndex = 4;
            for (ReportSectionSnapshot section : sections) {
                writeXlsxRow(sheet.createRow(rowIndex++), sectionRow(section, locale));
            }
            workbook.write(output);
            workbook.dispose();
            return output.toByteArray();
        } catch (IOException ex) {
            throw BusinessException.of(500, "error.managementReport.xlsxGenerationFailed");
        }
    }

    private byte[] renderCsv(ReportRun run, List<ReportSectionSnapshot> sections, java.util.Locale locale) {
        StringBuilder csv = new StringBuilder("\uFEFF");
        csv.append(csv(label("managementReport.export.period", "対象期間", locale))).append(',')
                .append(csv(run.getPeriodFrom() + " ～ " + run.getPeriodTo())).append("\r\n");
        csv.append(csv(label("managementReport.cutoff", "集計基準", locale))).append(',')
                .append(csv(label("managementReport.dataAsOf", "データ基準日時", locale))).append(',')
                .append(csv(label("managementReport.export.timezone", "タイムゾーン", locale))).append("\r\n");
        csv.append(csv(cutoffLabel(run, locale))).append(',').append(csv(dateTimeLabel(run.getDataAsOfAt())))
                .append(',').append(csv(run.getTimezoneId())).append("\r\n");
        csv.append(java.util.Arrays.stream(sectionHeaders(locale)).map(this::csv)
                .collect(java.util.stream.Collectors.joining(","))).append("\r\n");
        for (ReportSectionSnapshot section : sections) {
            csv.append(java.util.Arrays.stream(sectionRow(section, locale)).map(this::csv)
                    .collect(java.util.stream.Collectors.joining(","))).append("\r\n");
        }
        return csv.toString().getBytes(StandardCharsets.UTF_8);
    }

    private void writeXlsxRow(Row row, String[] values) {
        for (int i = 0; i < values.length; i++) {
            Cell cell = row.createCell(i);
            cell.setCellValue(sanitize(values[i]));
        }
    }

    private String csv(String value) {
        String safe = sanitize(value == null ? "" : value);
        return "\"" + safe.replace("\"", "\"\"") + "\"";
    }

    private String sanitize(String value) {
        if (value == null) return "";
        // 先頭の空白・制御文字の後に数式記号が続く形も数式として解釈され得るため対象にする。
        int index = 0;
        while (index < value.length() && (value.charAt(index) == ' ' || value.charAt(index) == '\t'
                || value.charAt(index) == '\r' || value.charAt(index) == '\n')) {
            index++;
        }
        if (index < value.length() && "=+-@|%".indexOf(value.charAt(index)) >= 0) {
            return "'" + value;
        }
        return value;
    }

    private String normalizeFormat(String format) {
        if (format == null) throw BusinessException.of(400, "error.managementReport.formatInvalid");
        String normalized = format.trim().toUpperCase(java.util.Locale.ROOT);
        if (!List.of("PDF", "XLSX", "CSV").contains(normalized)) {
            throw BusinessException.of(400, "error.managementReport.formatInvalid");
        }
        return normalized;
    }

    private String sha256(byte[] data) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
            StringBuilder result = new StringBuilder();
            for (byte b : digest) result.append(String.format("%02x", b));
            return result.toString();
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256を利用できません", ex);
        }
    }
}
