package com.ses.service.skillsheet;

import com.lowagie.text.Document;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfContentByte;
import com.lowagie.text.pdf.PdfPageEventHelper;
import com.lowagie.text.pdf.PdfTemplate;
import com.lowagie.text.pdf.PdfWriter;
import com.ses.common.constant.SkillSheetConstants;
import com.ses.common.util.PdfFontUtils;
import com.ses.dto.engineer.EngineerSkillDetailDto;
import com.ses.dto.skillsheet.CareerPhases;
import com.ses.dto.skillsheet.SkillSheetCareerDto;
import com.ses.dto.skillsheet.SkillSheetCertificationDto;
import com.ses.dto.skillsheet.SkillSheetDto;
import com.ses.dto.skillsheet.SkillSheetDtoMapper;
import com.ses.dto.skillsheet.SkillSheetOptions;
import com.ses.dto.skillsheet.SkillSheetSkillCategoryDto;
import com.ses.dto.skillsheet.SkillSheetSkillDto;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerCareer;
import com.ses.mapper.EngineerCertificationMapper;
import com.ses.service.EngineerCareerService;
import com.ses.service.EngineerService;
import com.ses.service.EngineerSkillService;
import com.ses.service.SystemConfigService;
import com.ses.common.exception.BusinessException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * スキルシート（PDF / Excel）生成（#830）。
 *
 * <p>SES提案で一般的な形: 基本情報（氏名・年齢/性別/最寄駅は出力時選択・所属）→
 * 職務要約 → 技術サマリ（カテゴリ別）→ 保有資格（有効なもの・取得年月つき）→
 * 職務経歴（新しい順、1行1案件の横表。担当工程は●列、環境はOS/DB/FW/技術の列）→ 自己PR。
 * PDFはA4横を既定とし、職務経歴表の見出し行は改ページ時に繰り返す。
 * Excelも同じ並び・同じ項目で出す（匿名化・選択項目の扱いも共通）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SkillSheetGenerator {

    private final EngineerService engineerService;
    private final EngineerSkillService engineerSkillService;
    private final EngineerCareerService engineerCareerService;
    private final EngineerCertificationMapper engineerCertificationMapper;
    private final com.ses.common.util.PdfFontUtils pdfFontUtils;
    private final SystemConfigService systemConfigService;
    private final ObjectMapper objectMapper;

    /** PDF四方余白（#870: 24pt=8.5mmでは印字不可領域に掛かるため36pt=12.7mm）。 */
    static final float PDF_MARGIN = 36f;
    /** Excel列幅（文字単位。A列が3.1しかなく本文が縦長に潰れていたため職務経歴表基準で確保）。 */
    static final int[] EXCEL_COLUMN_WIDTHS = {6, 16, 38, 6, 6, 6, 6, 6, 6, 14, 12, 12, 12, 18};
    /** 小節見出しの孤立防止: 残り高さがこれ未満なら見出しごと次ページへ送る。 */
    private static final float SECTION_MIN_REMAINING = 56f;
    /**
     * 小節見出し直後の表の前の余白（#1229）。見出し段落の spacingAfter(6) は
     * 直後の PdfPTable には効かないため、同じ6ptを表の spacingBefore で確保し、
     * 本文段落が続く見出しと間隔を揃える。
     */
    static final float SECTION_TABLE_SPACING_BEFORE = 6f;

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy/MM/dd");
    private static final DateTimeFormatter YEAR_MONTH = DateTimeFormatter.ofPattern("yyyy/MM");

    public byte[] generatePdf(Long engineerId) {
        return generatePdf(engineerId, new SkillSheetOptions());
    }

    public byte[] generatePdf(Long engineerId, SkillSheetOptions options) {
        if (options == null) options = new SkillSheetOptions();
        SkillSheetDto dto = fetchSkillSheetDto(engineerId, options);

        // A4横（landscape）を既定にする
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream();
             Document document = new Document(PageSize.A4.rotate(),
                     PDF_MARGIN, PDF_MARGIN, PDF_MARGIN, PDF_MARGIN)) {

            BaseFont baseFont = pdfFontUtils.resolveCjkFont();
            PdfWriter writer = PdfWriter.getInstance(document, baos);
            // ページ番号（n / 全体）と氏名（匿名化時はイニシャル）を全ページのフッタに出す
            writer.setPageEvent(new SkillSheetPageEvent(baseFont, dto.getFullName()));
            document.addTitle("スキルシート"
                    + (StringUtils.hasText(dto.getFullName()) ? "（" + dto.getFullName() + "）" : ""));
            // Authorに所属区分（「自社」等）は入れない。発行元はCreatorのみで示す。
            document.addSubject("スキルシート");
            document.addCreator("SES Manager Pro");
            document.open();
            Font titleFont = new Font(baseFont, 16, Font.BOLD);
            Font headerFont = new Font(baseFont, 10, Font.BOLD);
            Font normalFont = new Font(baseFont, 9, Font.NORMAL);
            Font smallFont = new Font(baseFont, 8, Font.NORMAL);
            Font smallHeaderFont = new Font(baseFont, 8, Font.BOLD);

            Paragraph title = new Paragraph("スキルシート", titleFont);
            title.setAlignment(Element.ALIGN_CENTER);
            title.setSpacingAfter(10);
            document.add(title);

            // 基本情報
            List<String[]> basic = basicRows(dto, options);
            PdfPTable basicTable = new PdfPTable(2);
            basicTable.setWidthPercentage(100);
            basicTable.setSpacingAfter(10);
            basicTable.setWidths(new float[]{2f, 8f});
            for (String[] row : basic) {
                addCell(basicTable, row[0], headerFont, true);
                addCell(basicTable, row[1], normalFont, false);
            }
            document.add(basicTable);

            // 職務要約
            if (StringUtils.hasText(dto.getCareerSummary())) {
                addSectionTitle(document, writer, "■ 職務要約", headerFont);
                Paragraph summary = PdfFontUtils.paragraph(dto.getCareerSummary(), normalFont);
                summary.setSpacingAfter(10);
                document.add(summary);
            }

            // 技術サマリ（カテゴリ別）
            addSectionTitle(document, writer, "■ 技術サマリ", headerFont);
            if (dto.getTechnicalSummary() != null && !dto.getTechnicalSummary().isEmpty()) {
                PdfPTable skillTable = new PdfPTable(2);
                skillTable.setWidthPercentage(100);
                // 見出し段落の spacingAfter は直後の表には効かず、表の上罫線が
                // 見出しの下部に重なっていた（#1229。#872/#995 と同型）。
                // 本文段落が続く見出し（保有資格等）の間隔に揃えて表側で空ける。
                skillTable.setSpacingBefore(SECTION_TABLE_SPACING_BEFORE);
                skillTable.setSpacingAfter(10);
                skillTable.setWidths(new float[]{2f, 8f});
                for (SkillSheetSkillCategoryDto category : dto.getTechnicalSummary()) {
                    addCell(skillTable, category.getCategory(), headerFont, true);
                    addCell(skillTable, skillText(category), normalFont, false);
                }
                document.add(skillTable);
            } else {
                Paragraph noSkill = new Paragraph("登録されているスキルはありません。", normalFont);
                noSkill.setSpacingAfter(10);
                document.add(noSkill);
            }

            // 保有資格
            addSectionTitle(document, writer, "■ 保有資格", headerFont);
            Paragraph certifications = PdfFontUtils.paragraph(certificationText(dto), normalFont);
            certifications.setSpacingAfter(10);
            document.add(certifications);

            // 職務経歴（1行1案件の横表。見出し行は改ページで繰り返す）
            addSectionTitle(document, writer, "■ 職務経歴", headerFont);
            if (dto.getCareers() != null && !dto.getCareers().isEmpty()) {
                List<String> headers = careerHeaders(options);
                PdfPTable careerTable = new PdfPTable(headers.size());
                careerTable.setWidthPercentage(100);
                // 技術サマリ表と同じく、見出し直後の表は spacingBefore で空ける（#1229）
                careerTable.setSpacingBefore(SECTION_TABLE_SPACING_BEFORE);
                careerTable.setSpacingAfter(10);
                careerTable.setWidths(careerWidths());
                careerTable.setHeaderRows(1);
                for (int i = 0; i < headers.size(); i++) {
                    addCell(careerTable, headers.get(i), smallHeaderFont, true,
                            isCenterColumn(i) ? Element.ALIGN_CENTER : Element.ALIGN_LEFT);
                }
                int no = 1;
                for (SkillSheetCareerDto career : dto.getCareers()) {
                    List<String> values = careerValues(career, no++, options);
                    for (int i = 0; i < values.size(); i++) {
                        // No・期間・担当工程●は中央揃え（左罫線への張り付き防止）
                        addCell(careerTable, values.get(i), smallFont, false,
                                isCenterColumn(i) ? Element.ALIGN_CENTER : Element.ALIGN_LEFT);
                    }
                }
                document.add(careerTable);
            } else {
                Paragraph noCareer = new Paragraph("登録されている職務経歴はありません。", normalFont);
                noCareer.setSpacingAfter(10);
                document.add(noCareer);
            }

            // 自己PR
            if (StringUtils.hasText(dto.getSelfPr())) {
                addSectionTitle(document, writer, "■ 自己PR", headerFont);
                Paragraph selfPr = PdfFontUtils.paragraph(dto.getSelfPr(), normalFont);
                selfPr.setSpacingAfter(10);
                document.add(selfPr);
            }

            document.close();
            return baos.toByteArray();
        } catch (Exception e) {
            log.error("Failed to generate PDF for engineerId: " + engineerId, e);
            throw new RuntimeException("PDFの生成に失敗しました", e);
        }
    }

    public byte[] generateExcel(Long engineerId) {
        return generateExcel(engineerId, new SkillSheetOptions());
    }

    public byte[] generateExcel(Long engineerId, SkillSheetOptions options) {
        if (options == null) options = new SkillSheetOptions();
        SkillSheetDto dto = fetchSkillSheetDto(engineerId, options);
        int lastCol = EXCEL_COLUMN_WIDTHS.length - 1;

        try (org.apache.poi.xssf.streaming.SXSSFWorkbook workbook = new org.apache.poi.xssf.streaming.SXSSFWorkbook()) {
            org.apache.poi.ss.usermodel.Sheet sheet = workbook.createSheet("スキルシート");
            // 印刷もA4横。余白・ページ番号フッタ・タイトル行の繰り返しを設定する（#870）。
            // 職務経歴ヘッダはシート中段にあるため繰り返し対象にすると1ページ目先頭にも
            // 出てしまう。繰り返すのはタイトル行だけにし、経歴ヘッダは自然位置で出す。
            sheet.getPrintSetup().setLandscape(true);
            sheet.getPrintSetup().setPaperSize(org.apache.poi.ss.usermodel.PrintSetup.A4_PAPERSIZE);
            sheet.setFitToPage(true);
            sheet.getPrintSetup().setFitWidth((short) 1);
            sheet.getPrintSetup().setFitHeight((short) 0);
            sheet.setMargin(org.apache.poi.ss.usermodel.PageMargin.LEFT, 0.4);
            sheet.setMargin(org.apache.poi.ss.usermodel.PageMargin.RIGHT, 0.4);
            sheet.setMargin(org.apache.poi.ss.usermodel.PageMargin.TOP, 0.5);
            sheet.setMargin(org.apache.poi.ss.usermodel.PageMargin.BOTTOM, 0.5);
            sheet.setMargin(org.apache.poi.ss.usermodel.PageMargin.FOOTER, 0.3);
            sheet.getFooter().setCenter("&P / &N");
            if (StringUtils.hasText(dto.getFullName())) {
                sheet.getFooter().setLeft(dto.getFullName().replace("&", "&&"));
            }
            sheet.setRepeatingRows(new org.apache.poi.ss.util.CellRangeAddress(0, 0, 0, lastCol));
            for (int i = 0; i < EXCEL_COLUMN_WIDTHS.length; i++) {
                sheet.setColumnWidth(i, EXCEL_COLUMN_WIDTHS[i] * 256);
            }

            org.apache.poi.ss.usermodel.Font headerFont = workbook.createFont();
            headerFont.setBold(true);
            org.apache.poi.ss.usermodel.Font titleFont = workbook.createFont();
            titleFont.setBold(true);
            titleFont.setFontHeightInPoints((short) 14);
            org.apache.poi.ss.usermodel.CellStyle titleStyle = workbook.createCellStyle();
            titleStyle.setFont(titleFont);
            org.apache.poi.ss.usermodel.CellStyle headerStyle = workbook.createCellStyle();
            headerStyle.setFont(headerFont);
            headerStyle.setFillForegroundColor(org.apache.poi.ss.usermodel.IndexedColors.GREY_25_PERCENT.getIndex());
            headerStyle.setFillPattern(org.apache.poi.ss.usermodel.FillPatternType.SOLID_FOREGROUND);
            headerStyle.setWrapText(true);
            headerStyle.setVerticalAlignment(org.apache.poi.ss.usermodel.VerticalAlignment.TOP);
            applyBorder(headerStyle);
            org.apache.poi.ss.usermodel.CellStyle wrapStyle = workbook.createCellStyle();
            wrapStyle.setWrapText(true);
            wrapStyle.setVerticalAlignment(org.apache.poi.ss.usermodel.VerticalAlignment.TOP);
            applyBorder(wrapStyle);
            org.apache.poi.ss.usermodel.CellStyle centerStyle = workbook.createCellStyle();
            centerStyle.setWrapText(true);
            centerStyle.setAlignment(org.apache.poi.ss.usermodel.HorizontalAlignment.CENTER);
            centerStyle.setVerticalAlignment(org.apache.poi.ss.usermodel.VerticalAlignment.TOP);
            applyBorder(centerStyle);

            int rowIndex = 0;
            org.apache.poi.ss.usermodel.Row titleRow = mergedRow(sheet, rowIndex++, 0, lastCol,
                    "スキルシート", titleStyle);
            titleRow.setHeightInPoints(22);
            rowIndex++;

            // 基本情報（見出し行＋値行。項目はPDFと同じ並び・同じ増減）
            List<String[]> basic = basicRows(dto, options);
            org.apache.poi.ss.usermodel.Row basicHeaderRow = sheet.createRow(rowIndex++);
            org.apache.poi.ss.usermodel.Row basicDataRow = sheet.createRow(rowIndex++);
            for (int i = 0; i < basic.size(); i++) {
                setCell(basicHeaderRow, i, basic.get(i)[0], headerStyle);
                setCell(basicDataRow, i, sanitize(basic.get(i)[1]), wrapStyle);
            }
            basicDataRow.setHeightInPoints(estimatedHeight(
                    basic.stream().map(r -> r[1]).toList(),
                    java.util.Arrays.stream(EXCEL_COLUMN_WIDTHS).limit(basic.size()).toArray()));
            rowIndex++;

            // 職務要約（本文は全列結合で横幅を確保する。A列単独だと縦長に潰れる）
            if (StringUtils.hasText(dto.getCareerSummary())) {
                rowIndex = sectionRow(sheet, rowIndex, "■ 職務要約", headerStyle, lastCol);
                rowIndex = bodyRow(sheet, rowIndex, sanitize(dto.getCareerSummary()), wrapStyle, lastCol);
                rowIndex++;
            }

            // 技術サマリ（カテゴリ列＋値の列結合）
            rowIndex = sectionRow(sheet, rowIndex, "■ 技術サマリ", headerStyle, lastCol);
            if (dto.getTechnicalSummary() != null && !dto.getTechnicalSummary().isEmpty()) {
                for (SkillSheetSkillCategoryDto category : dto.getTechnicalSummary()) {
                    String value = sanitize(skillText(category));
                    // 行高上限（409pt）を超える長い技術サマリは複数行に分けて切れを防ぐ。
                    for (String chunk : splitBodyText(value, sumWidths(1, lastCol))) {
                        org.apache.poi.ss.usermodel.Row row = sheet.createRow(rowIndex++);
                        setCell(row, 0, sanitize(category.getCategory()), headerStyle);
                        mergedCells(sheet, row, 1, lastCol, chunk, wrapStyle);
                        row.setHeightInPoints(Math.max(
                                estimatedHeight(List.of(nz(category.getCategory())),
                                        new int[]{EXCEL_COLUMN_WIDTHS[0]}),
                                estimatedHeight(List.of(chunk),
                                        new int[]{sumWidths(1, lastCol)})));
                    }
                }
            } else {
                rowIndex = bodyRow(sheet, rowIndex, "登録されているスキルはありません。", wrapStyle, lastCol);
            }
            rowIndex++;

            // 保有資格
            rowIndex = sectionRow(sheet, rowIndex, "■ 保有資格", headerStyle, lastCol);
            rowIndex = bodyRow(sheet, rowIndex, sanitize(certificationText(dto)), wrapStyle, lastCol);
            rowIndex++;

            // 職務経歴（PDFと同じ横表。No・工程●は中央揃え）
            rowIndex = sectionRow(sheet, rowIndex, "■ 職務経歴", headerStyle, lastCol);
            List<String> headers = careerHeaders(options);
            org.apache.poi.ss.usermodel.Row careerHeaderRow = sheet.createRow(rowIndex++);
            for (int i = 0; i < headers.size(); i++) {
                setCell(careerHeaderRow, i, headers.get(i), headerStyle);
            }
            if (dto.getCareers() != null && !dto.getCareers().isEmpty()) {
                int no = 1;
                for (SkillSheetCareerDto career : dto.getCareers()) {
                    org.apache.poi.ss.usermodel.Row row = sheet.createRow(rowIndex++);
                    List<String> values = careerValues(career, no++, options);
                    for (int i = 0; i < values.size(); i++) {
                        setCell(row, i, sanitize(values.get(i)),
                                isCenterColumn(i) ? centerStyle : wrapStyle);
                    }
                    row.setHeightInPoints(estimatedHeight(values, EXCEL_COLUMN_WIDTHS));
                }
            } else {
                rowIndex = bodyRow(sheet, rowIndex, "登録されている職務経歴はありません。", wrapStyle, lastCol);
            }
            rowIndex++;

            // 自己PR
            if (StringUtils.hasText(dto.getSelfPr())) {
                rowIndex = sectionRow(sheet, rowIndex, "■ 自己PR", headerStyle, lastCol);
                bodyRow(sheet, rowIndex, sanitize(dto.getSelfPr()), wrapStyle, lastCol);
            }

            try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
                workbook.write(baos);
                return baos.toByteArray();
            } finally {
                workbook.dispose();
            }
        } catch (Exception e) {
            log.error("Failed to generate Excel for engineerId: " + engineerId, e);
            throw new RuntimeException("Excelの生成に失敗しました", e);
        }
    }

    private static void applyBorder(org.apache.poi.ss.usermodel.CellStyle style) {
        org.apache.poi.ss.usermodel.BorderStyle thin = org.apache.poi.ss.usermodel.BorderStyle.THIN;
        style.setBorderTop(thin);
        style.setBorderBottom(thin);
        style.setBorderLeft(thin);
        style.setBorderRight(thin);
    }

    private static void setCell(org.apache.poi.ss.usermodel.Row row, int col, String value,
                                org.apache.poi.ss.usermodel.CellStyle style) {
        org.apache.poi.ss.usermodel.Cell cell = row.createCell(col);
        cell.setCellValue(value);
        cell.setCellStyle(style);
    }

    /** 結合範囲の全セルへスタイル（罫線）を付け、左端に値を入れる。 */
    private static void mergedCells(org.apache.poi.ss.usermodel.Sheet sheet,
                                    org.apache.poi.ss.usermodel.Row row, int firstCol, int lastCol,
                                    String value, org.apache.poi.ss.usermodel.CellStyle style) {
        for (int col = firstCol; col <= lastCol; col++) {
            setCell(row, col, col == firstCol ? value : "", style);
        }
        if (lastCol > firstCol) {
            sheet.addMergedRegion(new org.apache.poi.ss.util.CellRangeAddress(
                    row.getRowNum(), row.getRowNum(), firstCol, lastCol));
        }
    }

    private static org.apache.poi.ss.usermodel.Row mergedRow(
            org.apache.poi.ss.usermodel.Sheet sheet, int rowIndex, int firstCol, int lastCol,
            String value, org.apache.poi.ss.usermodel.CellStyle style) {
        org.apache.poi.ss.usermodel.Row row = sheet.createRow(rowIndex);
        mergedCells(sheet, row, firstCol, lastCol, value, style);
        return row;
    }

    private int sectionRow(org.apache.poi.ss.usermodel.Sheet sheet, int rowIndex, String title,
                           org.apache.poi.ss.usermodel.CellStyle headerStyle, int lastCol) {
        mergedRow(sheet, rowIndex, 0, lastCol, title, headerStyle);
        return rowIndex + 1;
    }

    /** 本文行（全列結合＋折返し行高の見積もり）。行高上限を超える長文は複数行に分ける。 */
    private int bodyRow(org.apache.poi.ss.usermodel.Sheet sheet, int rowIndex, String text,
                        org.apache.poi.ss.usermodel.CellStyle style, int lastCol) {
        for (String chunk : splitBodyText(text, sumWidths(0, lastCol))) {
            org.apache.poi.ss.usermodel.Row row = mergedRow(sheet, rowIndex++, 0, lastCol, chunk, style);
            row.setHeightInPoints(estimatedHeight(List.of(chunk), new int[]{sumWidths(0, lastCol)}));
        }
        return rowIndex;
    }

    private static int sumWidths(int firstCol, int lastCol) {
        int sum = 0;
        for (int i = firstCol; i <= lastCol; i++) {
            sum += EXCEL_COLUMN_WIDTHS[i];
        }
        return sum;
    }

    /** Excelの行高上限（409.5pt）を超えない範囲で許す最大行高。 */
    static final float MAX_ROW_HEIGHT_PT = 409f;
    private static final float LINE_HEIGHT_PT = 15f;
    /** 1行（Excel行）に収める推定行数の上限。 */
    static final int MAX_LINES_PER_ROW = (int) (MAX_ROW_HEIGHT_PT / LINE_HEIGHT_PT);

    /**
     * 折返し行高の見積もり（結合セルはExcelが自動調整しないため）。
     * 全角=2・半角=1として列幅（文字単位）で割り、1行15ptとする。
     * 上限はExcelの行高上限409pt（旧180ptでは長い職務要約・自己PRが切れた）。
     */
    static float estimatedHeight(List<String> texts, int[] widths) {
        int maxLines = 1;
        for (int i = 0; i < texts.size() && i < widths.length; i++) {
            maxLines = Math.max(maxLines, estimatedLines(texts.get(i), widths[i]));
        }
        return Math.min(MAX_ROW_HEIGHT_PT, maxLines * LINE_HEIGHT_PT);
    }

    /** 折返し後の推定行数（改行・全角半角を考慮）。 */
    static int estimatedLines(String text, int width) {
        String value = text == null ? "" : text;
        int lines = 0;
        for (String segment : value.split("\n", -1)) {
            lines += Math.max(1, (int) Math.ceil((double) displayUnits(segment) / Math.max(1, width)));
        }
        return Math.max(1, lines);
    }

    private static int displayUnits(String segment) {
        int units = 0;
        for (int j = 0; j < segment.length(); j++) {
            units += segment.charAt(j) > 0xFF ? 2 : 1;
        }
        return units;
    }

    /**
     * 本文を1Excel行の行高上限に収まる塊へ分ける（改行単位で詰め、
     * 1段落だけで上限を超える場合は文字単位で割る）。短文はそのまま1塊。
     */
    static List<String> splitBodyText(String text, int width) {
        String value = text == null ? "" : text;
        if (estimatedLines(value, width) <= MAX_LINES_PER_ROW) {
            return List.of(value);
        }
        List<String> chunks = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int currentLines = 0;
        for (String segment : value.split("\n", -1)) {
            for (String piece : splitLongSegment(segment, width)) {
                int pieceLines = estimatedLines(piece, width);
                if (currentLines > 0 && currentLines + pieceLines > MAX_LINES_PER_ROW) {
                    chunks.add(current.toString());
                    current.setLength(0);
                    currentLines = 0;
                }
                if (currentLines > 0) {
                    current.append("\n");
                }
                current.append(piece);
                currentLines += pieceLines;
            }
        }
        if (currentLines > 0 || chunks.isEmpty()) {
            chunks.add(current.toString());
        }
        return chunks;
    }

    /** 1段落が上限行数を超える場合に文字単位（表示幅）で割る。 */
    private static List<String> splitLongSegment(String segment, int width) {
        if (estimatedLines(segment, width) <= MAX_LINES_PER_ROW) {
            return List.of(segment);
        }
        int maxUnits = Math.max(1, width) * MAX_LINES_PER_ROW;
        List<String> pieces = new ArrayList<>();
        StringBuilder piece = new StringBuilder();
        int units = 0;
        for (int i = 0; i < segment.length(); i++) {
            char c = segment.charAt(i);
            int charUnits = c > 0xFF ? 2 : 1;
            if (units > 0 && units + charUnits > maxUnits) {
                pieces.add(piece.toString());
                piece.setLength(0);
                units = 0;
            }
            piece.append(c);
            units += charUnits;
        }
        if (piece.length() > 0 || pieces.isEmpty()) {
            pieces.add(piece.toString());
        }
        return pieces;
    }

    /** No（0）・期間（1）・担当工程●（3〜8）は中央揃えにする列。 */
    static boolean isCenterColumn(int col) {
        return col == 0 || col == 1 || (col >= 3 && col <= 8);
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    /**
     * 小節見出し。OpenPDFのParagraphにkeepWithNextが無いため、残り高さが
     * 見出し＋本文2行分に満たなければ見出しごと次ページへ送って孤立を防ぐ。
     */
    private void addSectionTitle(Document document, PdfWriter writer, String text, Font font)
            throws Exception {
        float remaining = writer.getVerticalPosition(true) - document.bottomMargin();
        if (remaining < SECTION_MIN_REMAINING) {
            document.newPage();
        }
        Paragraph title = new Paragraph(text, font);
        title.setSpacingAfter(6);
        title.setKeepTogether(true);
        document.add(title);
    }

    /**
     * 基本情報の項目（見出し・値）。年齢・性別・最寄駅はDTOに入っている場合だけ
     * （＝出力時に選択された場合だけ）欄を作る。所属は常に出す。
     */
    private List<String[]> basicRows(SkillSheetDto dto, SkillSheetOptions options) {
        List<String[]> rows = new ArrayList<>();
        rows.add(new String[]{"氏名", dto.getFullName() != null ? dto.getFullName() : ""});
        if (dto.getAge() != null) {
            rows.add(new String[]{"年齢", dto.getAge() + "歳"});
        }
        if (StringUtils.hasText(dto.getGender())) {
            rows.add(new String[]{"性別", dto.getGender()});
        }
        if (StringUtils.hasText(dto.getNearestStation())) {
            rows.add(new String[]{"最寄駅", dto.getNearestStation()});
        }
        rows.add(new String[]{"稼働可能日",
                dto.getAvailableDate() != null ? dto.getAvailableDate().format(DATE) : ""});
        rows.add(new String[]{"所属", dto.getAffiliation() != null ? dto.getAffiliation() : ""});
        if (showsRemarks(options)) {
            rows.add(new String[]{"備考", SkillSheetConstants.CLIENT_A_REMARKS});
        }
        return rows;
    }

    /** 技術サマリ1カテゴリ分の文字列（例: Java（8年・上級） / TypeScript（3年））。 */
    private String skillText(SkillSheetSkillCategoryDto category) {
        List<String> parts = new ArrayList<>();
        for (SkillSheetSkillDto skill : category.getSkills()) {
            StringBuilder sb = new StringBuilder(skill.getSkillName() != null ? skill.getSkillName() : "");
            List<String> notes = new ArrayList<>();
            if (skill.getExperienceYears() != null) {
                notes.add(skill.getExperienceYears() + "年");
            }
            if (StringUtils.hasText(skill.getProficiency())) {
                notes.add(skill.getProficiency());
            }
            if (!notes.isEmpty()) {
                sb.append("（").append(String.join("・", notes)).append("）");
            }
            parts.add(sb.toString());
        }
        return String.join(" / ", parts);
    }

    /** 保有資格の文字列（例: 基本情報技術者（2015/04） / AWS SAA（2023/06））。 */
    private String certificationText(SkillSheetDto dto) {
        if (dto.getCertifications() == null || dto.getCertifications().isEmpty()) {
            return "保有資格はありません。";
        }
        List<String> parts = new ArrayList<>();
        for (SkillSheetCertificationDto cert : dto.getCertifications()) {
            String name = cert.getName() != null ? cert.getName() : "";
            parts.add(cert.getAcquiredOn() != null
                    ? name + "（" + cert.getAcquiredOn().format(YEAR_MONTH) + "）" : name);
        }
        return String.join(" / ", parts);
    }

    private List<String> careerHeaders(SkillSheetOptions options) {
        List<String> headers = new ArrayList<>();
        headers.add("No");
        headers.add("期間");
        headers.add("業務内容");
        for (String code : CareerPhases.ORDER) {
            headers.add(CareerPhases.SHORT_LABELS.get(code));
        }
        headers.add(showsTeamSize(options) ? "役割/規模" : "役割");
        headers.add("OS");
        headers.add("DB");
        headers.add("FW");
        headers.add("技術");
        return headers;
    }

    /** 職務経歴表の列幅（A4横・余白36ptの本文幅に対する比率）。 */
    private float[] careerWidths() {
        return new float[]{22f, 78f, 210f, 26f, 26f, 26f, 26f, 26f, 26f, 64f, 58f, 58f, 66f, 82f};
    }

    private List<String> careerValues(SkillSheetCareerDto career, int no, SkillSheetOptions options) {
        List<String> values = new ArrayList<>();
        values.add(String.valueOf(no));
        String periodFrom = career.getPeriodFrom() != null ? career.getPeriodFrom().format(YEAR_MONTH) : "";
        String periodTo = career.getPeriodTo() != null ? career.getPeriodTo().format(YEAR_MONTH) : "現在";
        values.add(periodFrom + "〜" + periodTo);
        values.add(businessContent(career));
        for (String code : CareerPhases.ORDER) {
            values.add(career.getPhases() != null && career.getPhases().contains(code) ? "●" : "");
        }
        String role = career.getRole() != null ? career.getRole() : "";
        if (showsTeamSize(options) && career.getTeamSize() != null) {
            role = role.isEmpty() ? career.getTeamSize() + "名" : role + " / " + career.getTeamSize() + "名";
        }
        values.add(role);
        values.add(career.getOs() != null ? career.getOs() : "");
        values.add(career.getDb() != null ? career.getDb() : "");
        values.add(career.getFramework() != null ? career.getFramework() : "");
        values.add(career.getTechStack() != null ? career.getTechStack() : "");
        return values;
    }

    /** 業務内容欄（業界＋概要。案件名・顧客名は含めない）。 */
    private String businessContent(SkillSheetCareerDto career) {
        StringBuilder sb = new StringBuilder();
        if (StringUtils.hasText(career.getClientIndustry())) {
            sb.append("【").append(career.getClientIndustry()).append("】");
        }
        if (StringUtils.hasText(career.getDescription())) {
            if (sb.length() > 0) {
                sb.append("\n");
            }
            sb.append(career.getDescription());
        }
        return sb.toString();
    }

    private String sanitize(String value) {
        if (value == null) {
            return "";
        }
        String trimmed = value.trim();
        if (!trimmed.isEmpty() && "=+-@\t\r\n".indexOf(trimmed.charAt(0)) >= 0) {
            return "'" + value;
        }
        return value;
    }

    private void addCell(PdfPTable table, String text, Font font, boolean isHeader) {
        addCell(table, text, font, isHeader, Element.ALIGN_LEFT);
    }

    private void addCell(PdfPTable table, String text, Font font, boolean isHeader, int align) {
        PdfPCell cell = new PdfPCell(PdfFontUtils.phrase(text != null ? text : "", font));
        cell.setPadding(4);
        cell.setHorizontalAlignment(align);
        if (isHeader) {
            cell.setBackgroundColor(new Color(240, 240, 240));
        }
        table.addCell(cell);
    }

    /** フッタ: 左に氏名（匿名化時はイニシャル）、中央に n / 全体。 */
    private static final class SkillSheetPageEvent extends PdfPageEventHelper {
        private final BaseFont base;
        private final String displayName;
        private PdfTemplate totalTemplate;

        SkillSheetPageEvent(BaseFont base, String displayName) {
            this.base = base;
            this.displayName = displayName;
        }

        @Override
        public void onOpenDocument(PdfWriter writer, Document document) {
            totalTemplate = writer.getDirectContent().createTemplate(40, 14);
        }

        @Override
        public void onEndPage(PdfWriter writer, Document document) {
            PdfContentByte cb = writer.getDirectContent();
            float pageWidth = document.getPageSize().getWidth();
            cb.saveState();
            cb.setFontAndSize(base, 9);
            cb.setColorFill(Color.DARK_GRAY);
            if (StringUtils.hasText(displayName)) {
                com.lowagie.text.pdf.ColumnText.showTextAligned(cb, Element.ALIGN_LEFT,
                        PdfFontUtils.phrase(displayName, new Font(base, 9, Font.NORMAL, Color.DARK_GRAY)),
                        PDF_MARGIN, 20, 0);
            }
            String footer = writer.getPageNumber() + " / ";
            float footerWidth = base.getWidthPoint(footer, 9);
            // 総ページ数の桁数分の幅を見込んで中央に置く（固定オフセットの左偏り防止）
            float totalReserve = base.getWidthPoint("8", 9)
                    * String.valueOf(writer.getPageNumber()).length();
            float x = pageWidth / 2 - (footerWidth + totalReserve) / 2;
            cb.beginText();
            cb.setTextMatrix(x, 20);
            cb.showText(footer);
            cb.endText();
            cb.addTemplate(totalTemplate, x + footerWidth, 20);
            cb.restoreState();
        }

        @Override
        public void onCloseDocument(PdfWriter writer, Document document) {
            if (totalTemplate != null) {
                totalTemplate.beginText();
                totalTemplate.setFontAndSize(base, 9);
                totalTemplate.setColorFill(Color.DARK_GRAY);
                totalTemplate.setTextMatrix(0, 0);
                totalTemplate.showText(String.valueOf(writer.getPageNumber() - 1));
                totalTemplate.endText();
            }
        }
    }

    /** チーム規模を出力する様式か（簡易様式では省く） */
    private boolean showsTeamSize(SkillSheetOptions options) {
        return SkillSheetConstants.TEMPLATE_STANDARD.equals(options.getTemplate())
                || SkillSheetConstants.TEMPLATE_CLIENT_A.equals(options.getTemplate());
    }

    /** 備考欄を出力する様式か（客先A様式のみ） */
    private boolean showsRemarks(SkillSheetOptions options) {
        return SkillSheetConstants.TEMPLATE_CLIENT_A.equals(options.getTemplate());
    }

    private SkillSheetDto fetchSkillSheetDto(Long engineerId, SkillSheetOptions options) {
        String templatesJson = systemConfigService.getString(
                SkillSheetConstants.CONFIG_KEY_TEMPLATES, SkillSheetConstants.DEFAULT_TEMPLATES_JSON);
        boolean validTemplate = false;
        try {
            List<java.util.Map<String, String>> templates = objectMapper.readValue(templatesJson, new TypeReference<>() {});
            for (java.util.Map<String, String> t : templates) {
                if (options.getTemplate() != null && options.getTemplate().equals(t.get("id"))) {
                    validTemplate = true;
                    break;
                }
            }
        } catch (Exception e) {
            log.warn("Failed to parse skillsheet.templates", e);
            validTemplate = SkillSheetConstants.TEMPLATE_STANDARD.equals(options.getTemplate())
                    || SkillSheetConstants.TEMPLATE_SIMPLE.equals(options.getTemplate())
                    || SkillSheetConstants.TEMPLATE_CLIENT_A.equals(options.getTemplate());
        }
        if (!validTemplate) {
            throw BusinessException.of(400, "error.skillsheet.invalidTemplate", options.getTemplate());
        }

        Engineer engineer = engineerService.getById(engineerId);
        if (engineer == null) {
            // 無い要員は500ではなく404で返す（#1191）。
            throw BusinessException.of(404, "error.engineer.notFound");
        }

        List<EngineerSkillDetailDto> skills = engineerSkillService.listDetail(engineerId);

        List<EngineerCareer> careers = engineerCareerService.list(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<EngineerCareer>()
                        .eq(EngineerCareer::getEngineerId, engineerId)
                        .orderByDesc(EngineerCareer::getPeriodFrom)
        );

        String tenantId = StringUtils.hasText(engineer.getTenantId()) ? engineer.getTenantId()
                : com.ses.service.accounting.AccountingTenantContextHolder.getTenantId();
        List<SkillSheetCertificationDto> certifications = engineerCertificationMapper
                .selectValidForSkillSheet(tenantId, engineerId, LocalDate.now());

        return SkillSheetDtoMapper.toDto(engineer, skills, careers, certifications, options);
    }
}
