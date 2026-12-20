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
import com.lowagie.text.pdf.PdfWriter;
import com.ses.common.constant.SkillSheetConstants;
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
             Document document = new Document(PageSize.A4.rotate(), 24, 24, 24, 24)) {

            PdfWriter.getInstance(document, baos);
            document.open();

            BaseFont baseFont = pdfFontUtils.resolveCjkFont();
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
                document.add(sectionTitle("■ 職務要約", headerFont));
                Paragraph summary = new Paragraph(dto.getCareerSummary(), normalFont);
                summary.setSpacingAfter(10);
                document.add(summary);
            }

            // 技術サマリ（カテゴリ別）
            document.add(sectionTitle("■ 技術サマリ", headerFont));
            if (dto.getTechnicalSummary() != null && !dto.getTechnicalSummary().isEmpty()) {
                PdfPTable skillTable = new PdfPTable(2);
                skillTable.setWidthPercentage(100);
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
            document.add(sectionTitle("■ 保有資格", headerFont));
            Paragraph certifications = new Paragraph(certificationText(dto), normalFont);
            certifications.setSpacingAfter(10);
            document.add(certifications);

            // 職務経歴（1行1案件の横表。見出し行は改ページで繰り返す）
            document.add(sectionTitle("■ 職務経歴", headerFont));
            if (dto.getCareers() != null && !dto.getCareers().isEmpty()) {
                List<String> headers = careerHeaders(options);
                PdfPTable careerTable = new PdfPTable(headers.size());
                careerTable.setWidthPercentage(100);
                careerTable.setSpacingAfter(10);
                careerTable.setWidths(careerWidths());
                careerTable.setHeaderRows(1);
                for (String header : headers) {
                    addCell(careerTable, header, smallHeaderFont, true);
                }
                int no = 1;
                for (SkillSheetCareerDto career : dto.getCareers()) {
                    for (String value : careerValues(career, no++, options)) {
                        addCell(careerTable, value, smallFont, false);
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
                document.add(sectionTitle("■ 自己PR", headerFont));
                Paragraph selfPr = new Paragraph(dto.getSelfPr(), normalFont);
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

        try (org.apache.poi.xssf.streaming.SXSSFWorkbook workbook = new org.apache.poi.xssf.streaming.SXSSFWorkbook()) {
            org.apache.poi.ss.usermodel.Sheet sheet = workbook.createSheet("スキルシート");
            // 印刷もA4横
            sheet.getPrintSetup().setLandscape(true);
            sheet.getPrintSetup().setPaperSize(org.apache.poi.ss.usermodel.PrintSetup.A4_PAPERSIZE);
            sheet.setFitToPage(true);
            sheet.getPrintSetup().setFitWidth((short) 1);
            sheet.getPrintSetup().setFitHeight((short) 0);

            org.apache.poi.ss.usermodel.Font headerFont = workbook.createFont();
            headerFont.setBold(true);
            org.apache.poi.ss.usermodel.CellStyle headerStyle = workbook.createCellStyle();
            headerStyle.setFont(headerFont);
            headerStyle.setFillForegroundColor(org.apache.poi.ss.usermodel.IndexedColors.GREY_25_PERCENT.getIndex());
            headerStyle.setFillPattern(org.apache.poi.ss.usermodel.FillPatternType.SOLID_FOREGROUND);
            org.apache.poi.ss.usermodel.CellStyle wrapStyle = workbook.createCellStyle();
            wrapStyle.setWrapText(true);
            wrapStyle.setVerticalAlignment(org.apache.poi.ss.usermodel.VerticalAlignment.TOP);

            int rowIndex = 0;
            org.apache.poi.ss.usermodel.Row titleRow = sheet.createRow(rowIndex++);
            titleRow.createCell(0).setCellValue("スキルシート");
            titleRow.getCell(0).setCellStyle(headerStyle);
            rowIndex++;

            // 基本情報（見出し行＋値行。項目はPDFと同じ並び・同じ増減）
            List<String[]> basic = basicRows(dto, options);
            org.apache.poi.ss.usermodel.Row basicHeaderRow = sheet.createRow(rowIndex++);
            org.apache.poi.ss.usermodel.Row basicDataRow = sheet.createRow(rowIndex++);
            for (int i = 0; i < basic.size(); i++) {
                basicHeaderRow.createCell(i).setCellValue(basic.get(i)[0]);
                basicHeaderRow.getCell(i).setCellStyle(headerStyle);
                basicDataRow.createCell(i).setCellValue(sanitize(basic.get(i)[1]));
            }
            rowIndex++;

            // 職務要約
            if (StringUtils.hasText(dto.getCareerSummary())) {
                rowIndex = sectionRow(sheet, rowIndex, "■ 職務要約", headerStyle);
                org.apache.poi.ss.usermodel.Row row = sheet.createRow(rowIndex++);
                row.createCell(0).setCellValue(sanitize(dto.getCareerSummary()));
                row.getCell(0).setCellStyle(wrapStyle);
                rowIndex++;
            }

            // 技術サマリ
            rowIndex = sectionRow(sheet, rowIndex, "■ 技術サマリ", headerStyle);
            if (dto.getTechnicalSummary() != null && !dto.getTechnicalSummary().isEmpty()) {
                for (SkillSheetSkillCategoryDto category : dto.getTechnicalSummary()) {
                    org.apache.poi.ss.usermodel.Row row = sheet.createRow(rowIndex++);
                    row.createCell(0).setCellValue(sanitize(category.getCategory()));
                    row.getCell(0).setCellStyle(headerStyle);
                    row.createCell(1).setCellValue(sanitize(skillText(category)));
                    row.getCell(1).setCellStyle(wrapStyle);
                }
            } else {
                sheet.createRow(rowIndex++).createCell(0).setCellValue("登録されているスキルはありません。");
            }
            rowIndex++;

            // 保有資格
            rowIndex = sectionRow(sheet, rowIndex, "■ 保有資格", headerStyle);
            org.apache.poi.ss.usermodel.Row certRow = sheet.createRow(rowIndex++);
            certRow.createCell(0).setCellValue(sanitize(certificationText(dto)));
            certRow.getCell(0).setCellStyle(wrapStyle);
            rowIndex++;

            // 職務経歴（PDFと同じ横表）
            rowIndex = sectionRow(sheet, rowIndex, "■ 職務経歴", headerStyle);
            List<String> headers = careerHeaders(options);
            org.apache.poi.ss.usermodel.Row careerHeaderRow = sheet.createRow(rowIndex++);
            for (int i = 0; i < headers.size(); i++) {
                careerHeaderRow.createCell(i).setCellValue(headers.get(i));
                careerHeaderRow.getCell(i).setCellStyle(headerStyle);
            }
            if (dto.getCareers() != null && !dto.getCareers().isEmpty()) {
                int no = 1;
                for (SkillSheetCareerDto career : dto.getCareers()) {
                    org.apache.poi.ss.usermodel.Row row = sheet.createRow(rowIndex++);
                    List<String> values = careerValues(career, no++, options);
                    for (int i = 0; i < values.size(); i++) {
                        row.createCell(i).setCellValue(sanitize(values.get(i)));
                        row.getCell(i).setCellStyle(wrapStyle);
                    }
                }
            } else {
                sheet.createRow(rowIndex++).createCell(0).setCellValue("登録されている職務経歴はありません。");
            }
            rowIndex++;

            // 自己PR
            if (StringUtils.hasText(dto.getSelfPr())) {
                rowIndex = sectionRow(sheet, rowIndex, "■ 自己PR", headerStyle);
                org.apache.poi.ss.usermodel.Row row = sheet.createRow(rowIndex++);
                row.createCell(0).setCellValue(sanitize(dto.getSelfPr()));
                row.getCell(0).setCellStyle(wrapStyle);
            }

            float[] widths = careerWidths();
            for (int i = 0; i < widths.length; i++) {
                sheet.setColumnWidth(i, (int) (widths[i] / 7f * 256));
            }
            // 基本情報・技術サマリの値列は広く取る（経歴表の列幅より優先しない範囲で2列目だけ広げる）
            sheet.setColumnWidth(1, 28 * 256);
            sheet.setColumnWidth(2, 52 * 256);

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

    private int sectionRow(org.apache.poi.ss.usermodel.Sheet sheet, int rowIndex, String title,
                           org.apache.poi.ss.usermodel.CellStyle headerStyle) {
        org.apache.poi.ss.usermodel.Row row = sheet.createRow(rowIndex);
        row.createCell(0).setCellValue(title);
        row.getCell(0).setCellStyle(headerStyle);
        return rowIndex + 1;
    }

    private Paragraph sectionTitle(String text, Font font) {
        Paragraph title = new Paragraph(text, font);
        title.setSpacingAfter(6);
        return title;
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

    /** 職務経歴表の列幅（A4横・余白24ptの本文幅に合わせた比率）。 */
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
        PdfPCell cell = new PdfPCell(new Phrase(text != null ? text : "", font));
        cell.setPadding(4);
        if (isHeader) {
            cell.setBackgroundColor(new Color(240, 240, 240));
        }
        table.addCell(cell);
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
            throw new IllegalArgumentException("指定されたエンジニアが見つかりません。 ID: " + engineerId);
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
