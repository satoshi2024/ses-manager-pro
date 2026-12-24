package com.ses.service.skillsheet;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.ses.dto.engineer.EngineerSkillDetailDto;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerCareer;
import com.ses.service.EngineerCareerService;
import com.ses.service.EngineerService;
import com.ses.service.EngineerSkillService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import com.ses.common.util.PdfFontUtils;
import com.lowagie.text.pdf.BaseFont;

import java.time.LocalDate;
import java.util.Collections;
import java.util.List;
import com.ses.dto.skillsheet.SkillSheetOptions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SkillSheetGeneratorTest {

    @Mock
    private EngineerService engineerService;

    @Mock
    private EngineerSkillService engineerSkillService;

    @Mock
    private EngineerCareerService engineerCareerService;

    @Mock
    private com.ses.mapper.EngineerCertificationMapper engineerCertificationMapper;

    @Mock
    private PdfFontUtils pdfFontUtils;

    @Mock
    private com.ses.service.SystemConfigService systemConfigService;

    @InjectMocks
    private SkillSheetGenerator skillSheetGenerator;

    private Engineer mockEngineer;

    @BeforeEach
    void setUp() {
        mockEngineer = new Engineer();
        mockEngineer.setId(1L);
        mockEngineer.setFullName("テスト 太郎");
        mockEngineer.setNearestStation("品川");
        mockEngineer.setInitialName("T.T");
        mockEngineer.setAvailableDate(LocalDate.of(2024, 4, 1));
        
        // 様式の妥当性検証はエンジニア取得より前に走るため、不正様式のテストではこのスタブを使わない
        org.mockito.Mockito.lenient().when(engineerService.getById(1L)).thenReturn(mockEngineer);

        org.springframework.test.util.ReflectionTestUtils.setField(skillSheetGenerator, "objectMapper", new com.fasterxml.jackson.databind.ObjectMapper());
        org.mockito.Mockito.lenient().when(systemConfigService.getString(org.mockito.ArgumentMatchers.eq("skillsheet.templates"), org.mockito.ArgumentMatchers.anyString()))
                 .thenReturn("[{\"id\":\"STANDARD\",\"name\":\"自社標準\"},{\"id\":\"SIMPLE\",\"name\":\"簡易\"},{\"id\":\"CLIENT_A\",\"name\":\"客先A\"}]");
        org.mockito.Mockito.lenient().when(engineerCertificationMapper.selectValidForSkillSheet(
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.eq(1L),
                org.mockito.ArgumentMatchers.any())).thenReturn(Collections.emptyList());
    }

    @Test
    void testGeneratePdf_WithZeroCareers_ShouldGeneratePdfBytes() {
        // Arrange (経歴0件、スキル0件)
        try {
            when(pdfFontUtils.resolveCjkFont()).thenReturn(BaseFont.createFont(BaseFont.HELVETICA, BaseFont.WINANSI, BaseFont.NOT_EMBEDDED));
        } catch (Exception e) {}
        when(engineerSkillService.listDetail(1L)).thenReturn(Collections.emptyList());
        when(engineerCareerService.list(org.mockito.ArgumentMatchers.<Wrapper<EngineerCareer>>any())).thenReturn(Collections.emptyList());

        // Act
        SkillSheetOptions options = new SkillSheetOptions();
        options.setAnonymize(false);
        options.setTemplate("STANDARD");
        byte[] pdfBytes = skillSheetGenerator.generatePdf(1L, options);

        // Assert
        assertThat(pdfBytes).isNotNull();
        assertThat(pdfBytes.length).isGreaterThan(0);
        
        // PDFのシグネチャ "%PDF-" を確認
        String header = new String(pdfBytes, 0, 5);
        assertThat(header).isEqualTo("%PDF-");
    }

    @Test
    void testGeneratePdf_WithData_ShouldGeneratePdfBytes() {
        // Arrange
        try {
            when(pdfFontUtils.resolveCjkFont()).thenReturn(BaseFont.createFont(BaseFont.HELVETICA, BaseFont.WINANSI, BaseFont.NOT_EMBEDDED));
        } catch (Exception e) {}
        EngineerSkillDetailDto skill = new EngineerSkillDetailDto();
        skill.setSkillName("Java");
        skill.setProficiency("上級");
        skill.setExperienceYears(3);

        EngineerCareer career = new EngineerCareer();
        career.setPeriodFrom(LocalDate.of(2020, 1, 1));
        career.setPeriodTo(LocalDate.of(2022, 12, 31));
        career.setClientIndustry("IT");
        career.setRole("SE");

        when(engineerSkillService.listDetail(1L)).thenReturn(List.of(skill));
        when(engineerCareerService.list(org.mockito.ArgumentMatchers.<Wrapper<EngineerCareer>>any())).thenReturn(List.of(career));

        // Act
        SkillSheetOptions options = new SkillSheetOptions();
        options.setAnonymize(false);
        options.setTemplate("STANDARD");
        byte[] pdfBytes = skillSheetGenerator.generatePdf(1L, options);

        // Assert
        assertThat(pdfBytes).isNotNull();
        assertThat(pdfBytes.length).isGreaterThan(0);
        String header = new String(pdfBytes, 0, 5);
        assertThat(header).isEqualTo("%PDF-");
    }

    @Test
    void testGenerateExcel_ShouldGenerateValidExcelAndContainSkill() throws Exception {
        // Arrange
        EngineerSkillDetailDto skill = new EngineerSkillDetailDto();
        skill.setSkillName("Spring Boot");
        skill.setCategory("FW");
        skill.setProficiency("中級");
        skill.setExperienceYears(2);

        when(engineerSkillService.listDetail(1L)).thenReturn(List.of(skill));
        when(engineerCareerService.list(org.mockito.ArgumentMatchers.<Wrapper<EngineerCareer>>any())).thenReturn(Collections.emptyList());

        // Act
        SkillSheetOptions options = new SkillSheetOptions();
        options.setAnonymize(false);
        options.setTemplate("STANDARD");
        byte[] excelBytes = skillSheetGenerator.generateExcel(1L, options);

        // Assert
        assertThat(excelBytes).isNotNull();
        assertThat(excelBytes.length).isGreaterThan(0);

        // POIで再読み込みして検証
        try (java.io.ByteArrayInputStream bis = new java.io.ByteArrayInputStream(excelBytes);
             org.apache.poi.xssf.usermodel.XSSFWorkbook wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(bis)) {
            
            org.apache.poi.ss.usermodel.Sheet sheet = wb.getSheet("スキルシート");
            assertThat(sheet).isNotNull();
            
            // 技術サマリはカテゴリ行（FW | Spring Boot（2年・中級））で出る
            boolean foundSkill = false;
            for (org.apache.poi.ss.usermodel.Row row : sheet) {
                org.apache.poi.ss.usermodel.Cell cell = row.getCell(0);
                if (cell != null && "FW".equals(cell.getStringCellValue())) {
                    foundSkill = true;
                    assertThat(row.getCell(1).getStringCellValue()).isEqualTo("Spring Boot（2年・中級）");
                    break;
                }
            }
            assertThat(foundSkill).isTrue();
        }
    }

    @Test
    void testGeneratePdf_WithAnonymize_ShouldNotContainName() throws Exception {
        // Arrange
        try {
            when(pdfFontUtils.resolveCjkFont()).thenReturn(BaseFont.createFont(BaseFont.HELVETICA, BaseFont.WINANSI, BaseFont.NOT_EMBEDDED));
        } catch (Exception e) {}
        when(engineerSkillService.listDetail(1L)).thenReturn(Collections.emptyList());
        when(engineerCareerService.list(org.mockito.ArgumentMatchers.<Wrapper<EngineerCareer>>any())).thenReturn(Collections.emptyList());

        // Act
        SkillSheetOptions options = new SkillSheetOptions();
        options.setAnonymize(true);
        options.setTemplate("STANDARD");
        byte[] pdfBytes = skillSheetGenerator.generatePdf(1L, options);

        // Assert
        assertThat(pdfBytes).isNotNull();
        try (com.lowagie.text.pdf.PdfReader reader = new com.lowagie.text.pdf.PdfReader(pdfBytes)) {
            com.lowagie.text.pdf.parser.PdfTextExtractor extractor = new com.lowagie.text.pdf.parser.PdfTextExtractor(reader);
            String text = extractor.getTextFromPage(1);
            assertThat(text).doesNotContain("テスト 太郎");
            assertThat(text).contains("T.T");
        }
    }

    @Test
    void testGenerateExcel_WithAnonymize_ShouldMaskName() throws Exception {
        // Arrange
        when(engineerSkillService.listDetail(1L)).thenReturn(Collections.emptyList());
        when(engineerCareerService.list(org.mockito.ArgumentMatchers.<Wrapper<EngineerCareer>>any())).thenReturn(Collections.emptyList());

        // Act
        SkillSheetOptions options = new SkillSheetOptions();
        options.setAnonymize(true);
        options.setTemplate("STANDARD");
        byte[] excelBytes = skillSheetGenerator.generateExcel(1L, options);

        // Assert
        try (java.io.ByteArrayInputStream bis = new java.io.ByteArrayInputStream(excelBytes);
             org.apache.poi.xssf.usermodel.XSSFWorkbook wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(bis)) {
            
            org.apache.poi.ss.usermodel.Sheet sheet = wb.getSheet("スキルシート");
            assertThat(sheet).isNotNull();
            
            boolean foundMaskedInitial = false;
            boolean foundFullName = false;
            for (org.apache.poi.ss.usermodel.Row row : sheet) {
                for (org.apache.poi.ss.usermodel.Cell cell : row) {
                    if (cell.getCellType() == org.apache.poi.ss.usermodel.CellType.STRING) {
                        String val = cell.getStringCellValue();
                        if (val.contains("T.T")) {
                            foundMaskedInitial = true;
                        }
                        if (val.contains("テスト 太郎")) {
                            foundFullName = true;
                        }
                    }
                }
            }
            assertThat(foundFullName).isFalse();
            assertThat(foundMaskedInitial).isTrue();
        }
    }

    @Test
    void testGenerateExcel_StandardVsSimple_ShouldHaveDifferentColumns() throws Exception {
        when(engineerSkillService.listDetail(1L)).thenReturn(Collections.emptyList());
        when(engineerCareerService.list(org.mockito.ArgumentMatchers.<Wrapper<EngineerCareer>>any())).thenReturn(Collections.emptyList());

        SkillSheetOptions optionsStandard = new SkillSheetOptions();
        optionsStandard.setTemplate("STANDARD");
        byte[] standardBytes = skillSheetGenerator.generateExcel(1L, optionsStandard);

        SkillSheetOptions optionsSimple = new SkillSheetOptions();
        optionsSimple.setTemplate("SIMPLE");
        byte[] simpleBytes = skillSheetGenerator.generateExcel(1L, optionsSimple);

        try (java.io.ByteArrayInputStream bis = new java.io.ByteArrayInputStream(standardBytes);
             org.apache.poi.xssf.usermodel.XSSFWorkbook wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(bis)) {
            org.apache.poi.ss.usermodel.Sheet sheet = wb.getSheet("スキルシート");
            // Career header row is index 10 (or similar), just find "■ 職務経歴" then next row is header
            int headerRowIndex = -1;
            for (int i = 0; i <= sheet.getLastRowNum(); i++) {
                org.apache.poi.ss.usermodel.Row row = sheet.getRow(i);
                if (row != null && row.getCell(0) != null && "■ 職務経歴".equals(row.getCell(0).getStringCellValue())) {
                    headerRowIndex = i + 1;
                    break;
                }
            }
            assertThat(headerRowIndex).isGreaterThan(0);
            org.apache.poi.ss.usermodel.Row headerRow = sheet.getRow(headerRowIndex);
            // No/期間/業務内容/工程6列/役割・規模/OS/DB/FW/技術 = 14列
            assertThat(headerRow.getLastCellNum()).isEqualTo((short) 14);
            assertThat(headerRow.getCell(9).getStringCellValue()).isEqualTo("役割/規模");
        }

        try (java.io.ByteArrayInputStream bis = new java.io.ByteArrayInputStream(simpleBytes);
             org.apache.poi.xssf.usermodel.XSSFWorkbook wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(bis)) {
            org.apache.poi.ss.usermodel.Sheet sheet = wb.getSheet("スキルシート");
            int headerRowIndex = -1;
            for (int i = 0; i <= sheet.getLastRowNum(); i++) {
                org.apache.poi.ss.usermodel.Row row = sheet.getRow(i);
                if (row != null && row.getCell(0) != null && "■ 職務経歴".equals(row.getCell(0).getStringCellValue())) {
                    headerRowIndex = i + 1;
                    break;
                }
            }
            assertThat(headerRowIndex).isGreaterThan(0);
            org.apache.poi.ss.usermodel.Row headerRow = sheet.getRow(headerRowIndex);
            // 簡易様式も同じ14列で、規模だけを省く（見出しは「役割」）
            assertThat(headerRow.getLastCellNum()).isEqualTo((short) 14);
            assertThat(headerRow.getCell(9).getStringCellValue()).isEqualTo("役割");
        }
    }

    @Test
    void testGenerateExcel_ClientA_ShouldAddRemarksAndKeepTeamSize() throws Exception {
        when(engineerSkillService.listDetail(1L)).thenReturn(Collections.emptyList());
        when(engineerCareerService.list(org.mockito.ArgumentMatchers.<Wrapper<EngineerCareer>>any())).thenReturn(Collections.emptyList());

        SkillSheetOptions options = new SkillSheetOptions();
        options.setTemplate("CLIENT_A");
        byte[] bytes = skillSheetGenerator.generateExcel(1L, options);

        try (java.io.ByteArrayInputStream bis = new java.io.ByteArrayInputStream(bytes);
             org.apache.poi.xssf.usermodel.XSSFWorkbook wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(bis)) {
            org.apache.poi.ss.usermodel.Sheet sheet = wb.getSheet("スキルシート");

            // 基本情報: 客先A様式は「備考」列が増える
            org.apache.poi.ss.usermodel.Row basicHeaderRow = sheet.getRow(2);
            assertThat(basicHeaderRow.getLastCellNum()).isEqualTo((short) 4);
            assertThat(basicHeaderRow.getCell(3).getStringCellValue()).isEqualTo("備考");

            // 職務経歴: 自社標準と同じ横表(14列)
            int headerRowIndex = -1;
            for (int i = 0; i <= sheet.getLastRowNum(); i++) {
                org.apache.poi.ss.usermodel.Row row = sheet.getRow(i);
                if (row != null && row.getCell(0) != null && "■ 職務経歴".equals(row.getCell(0).getStringCellValue())) {
                    headerRowIndex = i + 1;
                    break;
                }
            }
            assertThat(headerRowIndex).isGreaterThan(0);
            assertThat(sheet.getRow(headerRowIndex).getLastCellNum()).isEqualTo((short) 14);
        }
    }

    /**
     * 匿名化すると最寄駅が落ちるが、客先A様式の「備考」列は残らなければならない
     * （列ごとに分岐していた頃は最寄駅と一緒に備考まで消え、PDFとExcelで内容が食い違っていた）。
     */
    @Test
    void testGenerateExcel_ClientA匿名化でも備考列が残る() throws Exception {
        when(engineerSkillService.listDetail(1L)).thenReturn(Collections.emptyList());
        when(engineerCareerService.list(org.mockito.ArgumentMatchers.<Wrapper<EngineerCareer>>any())).thenReturn(Collections.emptyList());

        SkillSheetOptions options = new SkillSheetOptions();
        options.setTemplate("CLIENT_A");
        options.setAnonymize(true);
        byte[] bytes = skillSheetGenerator.generateExcel(1L, options);

        try (java.io.ByteArrayInputStream bis = new java.io.ByteArrayInputStream(bytes);
             org.apache.poi.xssf.usermodel.XSSFWorkbook wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(bis)) {
            org.apache.poi.ss.usermodel.Row header = wb.getSheet("スキルシート").getRow(2);

            // 氏名・稼働可能日・所属・備考の4列（最寄駅は匿名化で出力しない）
            assertThat(header.getLastCellNum()).isEqualTo((short) 4);
            assertThat(header.getCell(0).getStringCellValue()).isEqualTo("氏名");
            assertThat(header.getCell(1).getStringCellValue()).isEqualTo("稼働可能日");
            assertThat(header.getCell(2).getStringCellValue()).isEqualTo("所属");
            assertThat(header.getCell(3).getStringCellValue()).isEqualTo("備考");
        }
    }

    @Test
    void testGenerateExcel_UnknownTemplate_ShouldThrowBusinessException() {
        SkillSheetOptions options = new SkillSheetOptions();
        options.setTemplate("NOT_EXIST");

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> skillSheetGenerator.generateExcel(1L, options))
                .isInstanceOf(com.ses.common.exception.BusinessException.class);
    }

    // ===== #830 受け入れ条件 =====

    private void useRealFont() {
        BaseFont font = new PdfFontUtils(new com.ses.config.PdfProperties()).resolveCjkFont();
        when(pdfFontUtils.resolveCjkFont()).thenReturn(font);
    }

    private String pdfText(byte[] pdfBytes, int page) throws Exception {
        try (com.lowagie.text.pdf.PdfReader reader = new com.lowagie.text.pdf.PdfReader(pdfBytes)) {
            return new com.lowagie.text.pdf.parser.PdfTextExtractor(reader).getTextFromPage(page);
        }
    }

    private EngineerCareer career(int yearsAgo, String description) {
        EngineerCareer career = new EngineerCareer();
        career.setPeriodFrom(LocalDate.of(2026 - yearsAgo, 4, 1));
        career.setPeriodTo(yearsAgo == 0 ? null : LocalDate.of(2027 - yearsAgo, 3, 31));
        career.setProjectName("株式会社秘密顧客 基幹刷新" + yearsAgo);
        career.setClientIndustry("金融");
        career.setRole("PL");
        career.setDescription(description);
        career.setTechStack("Java, Spring Boot");
        career.setTeamSize(10);
        career.setPhases("BASIC_DESIGN,DETAIL_DESIGN,DEVELOPMENT,TEST");
        career.setOs("Linux");
        career.setDb("Oracle");
        career.setFramework("Spring Boot");
        return career;
    }

    @Test
    void testGeneratePdf_案件10件でA4横2ページ_2ページ目にも表ヘッダ_工程と資格が出る() throws Exception {
        useRealFont();
        mockEngineer.setEmploymentType("正社員");
        mockEngineer.setCareerSummary("Javaを中心に基幹システム開発へ従事。直近はPLとして基本設計から試験まで担当し、"
                + "顧客折衝と後進育成も担っている。要件定義の経験もあり、上流から下流まで一貫して対応できる。");
        mockEngineer.setSelfPr("顧客折衝と後進育成が得意です。");
        EngineerSkillDetailDto java = new EngineerSkillDetailDto();
        java.setSkillName("Java");
        java.setCategory("言語");
        java.setProficiency("上級");
        java.setExperienceYears(8);
        when(engineerSkillService.listDetail(1L)).thenReturn(List.of(java));
        String description = "基幹システム刷新において顧客管理機能の基本設計・詳細設計・製造・試験を担当。"
                + "既存バッチの移行方式を検討し、性能試験の計画策定と結果分析、障害対応の一次切り分けまで行った。";
        java.util.List<EngineerCareer> careers = new java.util.ArrayList<>();
        for (int i = 0; i < 10; i++) {
            careers.add(career(i, description));
        }
        when(engineerCareerService.list(org.mockito.ArgumentMatchers.<Wrapper<EngineerCareer>>any()))
                .thenReturn(careers);
        when(engineerCertificationMapper.selectValidForSkillSheet(
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.eq(1L),
                org.mockito.ArgumentMatchers.any()))
                .thenReturn(List.of(
                        new com.ses.dto.skillsheet.SkillSheetCertificationDto(
                                "基本情報技術者", LocalDate.of(2015, 4, 1)),
                        new com.ses.dto.skillsheet.SkillSheetCertificationDto(
                                "AWS SAA", LocalDate.of(2023, 6, 1))));

        byte[] pdfBytes = skillSheetGenerator.generatePdf(1L, new SkillSheetOptions());

        try (com.lowagie.text.pdf.PdfReader reader = new com.lowagie.text.pdf.PdfReader(pdfBytes)) {
            assertThat(reader.getNumberOfPages()).isEqualTo(2);
            // A4横
            assertThat(reader.getPageSizeWithRotation(1).getWidth())
                    .isGreaterThan(reader.getPageSizeWithRotation(1).getHeight());
        }
        String page1 = pdfText(pdfBytes, 1);
        String page2 = pdfText(pdfBytes, 2);
        assertThat(page1).contains("職務要約").contains("技術サマリ").contains("Java（8年・上級）")
                .contains("保有資格").contains("基本情報技術者（2015/04）").contains("AWS SAA（2023/06）")
                .contains("当社正社員").contains("●").contains("Linux").contains("Oracle");
        // 2ページ目にも職務経歴表のヘッダが繰り返される
        assertThat(page2).contains("業務内容").contains("要件").contains("基本").contains("詳細")
                .contains("製造").contains("試験").contains("運用").contains("自己PR");
    }

    /**
     * #1229: 「■ 技術サマリ」見出しの下部に直下の表の上罫線が重なって
     * 切れていた。見出し段落の spacingAfter は直後の表に効かないため、
     * 表の spacingBefore で本文段落が続く見出しと同じ間隔を確保する。
     * テキスト抽出では重なりが見えないため、描画画素で罫線の位置を
     * 見出しベースラインと比較して固定する（職務経歴表も同型）。
     */
    @Test
    void testGeneratePdf_技術サマリと職務経歴の見出しに表の罫線が重ならない() throws Exception {
        useRealFont();
        mockEngineer.setEmploymentType("正社員");
        mockEngineer.setCareerSummary("Javaを中心に基幹システム開発へ従事。");
        EngineerSkillDetailDto java = new EngineerSkillDetailDto();
        java.setSkillName("Java");
        java.setCategory("言語");
        java.setProficiency("上級");
        java.setExperienceYears(8);
        when(engineerSkillService.listDetail(1L)).thenReturn(List.of(java));
        when(engineerCareerService.list(org.mockito.ArgumentMatchers.<Wrapper<EngineerCareer>>any()))
                .thenReturn(List.of(career(0, "基幹システム刷新の詳細設計を担当。")));

        byte[] pdfBytes = skillSheetGenerator.generatePdf(1L, new SkillSheetOptions());

        for (String heading : new String[]{"技術サマリ", "職務経歴"}) {
            float baseline = headingBaseline(pdfBytes, heading);
            float rule = firstTableRuleNear(pdfBytes, baseline);
            assertThat(rule)
                    .as("%s 見出し直下の表の上罫線が見つかること", heading)
                    .isGreaterThan(0);
            // 罫線が見出し文字の下端（ベースライン付近）より下にあり、
            // 間隔が開き過ぎてもいないこと（他見出しの spacingAfter=6 相当）
            assertThat(rule)
                    .as("%s 見出しに表の罫線が重ならないこと: baseline=%f rule=%f",
                            heading, baseline, rule)
                    .isGreaterThan(baseline + 1);
            assertThat(rule)
                    .as("%s 見出しと表の間隔が開き過ぎないこと: baseline=%f rule=%f",
                            heading, baseline, rule)
                    .isLessThan(baseline + 16);
        }
    }

    /** 見出し文字列のベースライン（ページ上端からのpt）。 */
    private float headingBaseline(byte[] pdfBytes, String heading) throws Exception {
        java.util.List<String> glyphs = new java.util.ArrayList<>();
        java.util.List<Float> baselines = new java.util.ArrayList<>();
        try (org.apache.pdfbox.pdmodel.PDDocument pdf =
                     org.apache.pdfbox.Loader.loadPDF(pdfBytes)) {
            org.apache.pdfbox.text.PDFTextStripper stripper =
                    new org.apache.pdfbox.text.PDFTextStripper() {
                        @Override
                        protected void processTextPosition(
                                org.apache.pdfbox.text.TextPosition text) {
                            glyphs.add(text.getUnicode());
                            baselines.add(text.getYDirAdj());
                        }
                    };
            stripper.setSortByPosition(false);
            stripper.setStartPage(1);
            stripper.setEndPage(1);
            stripper.getText(pdf);
        }
        String joined = String.join("", glyphs);
        int index = joined.indexOf(heading);
        assertThat(index).as("見出し %s が見つかること: %s", heading, joined)
                .isGreaterThanOrEqualTo(0);
        return baselines.get(index);
    }

    /**
     * 見出し付近（ベースライン-10pt〜+16pt）で最初に現れる、ページ幅の
     * 半分以上に渡る水平罫線の位置（ページ上端からのpt）。無ければ-1。
     */
    private float firstTableRuleNear(byte[] pdfBytes, float baselinePt) throws Exception {
        try (org.apache.pdfbox.pdmodel.PDDocument pdf =
                     org.apache.pdfbox.Loader.loadPDF(pdfBytes)) {
            java.awt.image.BufferedImage image =
                    new org.apache.pdfbox.rendering.PDFRenderer(pdf)
                            .renderImageWithDPI(0, 150);
            double scale = 150.0 / 72.0;
            int yFrom = Math.max(0, (int) ((baselinePt - 10) * scale));
            int yTo = Math.min(image.getHeight(), (int) ((baselinePt + 16) * scale));
            for (int y = yFrom; y < yTo; y++) {
                int dark = 0;
                for (int x = 0; x < image.getWidth(); x++) {
                    if ((image.getRGB(x, y) & 0xFFFFFF) < 0xA0A0A0) {
                        dark++;
                    }
                }
                if (dark > image.getWidth() / 2) {
                    return (float) (y / scale);
                }
            }
        }
        return -1;
    }

    @Test
    void testGeneratePdfExcel_匿名化で氏名と顧客名が出ない() throws Exception {
        useRealFont();
        mockEngineer.setEmploymentType("BP");
        mockEngineer.setCareerSummary("テスト 太郎は基幹刷新を担当");
        when(engineerSkillService.listDetail(1L)).thenReturn(Collections.emptyList());
        when(engineerCareerService.list(org.mockito.ArgumentMatchers.<Wrapper<EngineerCareer>>any()))
                .thenReturn(List.of(career(0, "テスト太郎が詳細設計を担当")));

        SkillSheetOptions options = new SkillSheetOptions();
        options.setAnonymize(true);
        options.setIncludeNearestStation(true);

        String pdf = pdfText(skillSheetGenerator.generatePdf(1L, options), 1);
        assertThat(pdf).doesNotContain("テスト 太郎").doesNotContain("テスト太郎")
                .doesNotContain("秘密顧客").doesNotContain("品川");
        assertThat(pdf).contains("T.T").contains("大手金融業").contains("協力会社");

        byte[] excelBytes = skillSheetGenerator.generateExcel(1L, options);
        try (java.io.ByteArrayInputStream bis = new java.io.ByteArrayInputStream(excelBytes);
             org.apache.poi.xssf.usermodel.XSSFWorkbook wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(bis)) {
            StringBuilder all = new StringBuilder();
            boolean foundPhaseMark = false;
            for (org.apache.poi.ss.usermodel.Row row : wb.getSheet("スキルシート")) {
                for (org.apache.poi.ss.usermodel.Cell cell : row) {
                    if (cell.getCellType() == org.apache.poi.ss.usermodel.CellType.STRING) {
                        all.append(cell.getStringCellValue()).append('\n');
                        if ("●".equals(cell.getStringCellValue())) {
                            foundPhaseMark = true;
                        }
                    }
                }
            }
            assertThat(all.toString()).doesNotContain("テスト 太郎").doesNotContain("テスト太郎")
                    .doesNotContain("秘密顧客").doesNotContain("品川");
            assertThat(all.toString()).contains("T.T").contains("大手金融業").contains("協力会社")
                    .contains("Linux").contains("Oracle").contains("Spring Boot");
            assertThat(foundPhaseMark).isTrue();
        }
    }

    @Test
    void testGeneratePdf_年齢性別最寄駅は既定で出ず選択時だけ出る() throws Exception {
        useRealFont();
        mockEngineer.setGender("男性");
        mockEngineer.setBirthDate(LocalDate.now().minusYears(32));
        when(engineerSkillService.listDetail(1L)).thenReturn(Collections.emptyList());
        when(engineerCareerService.list(org.mockito.ArgumentMatchers.<Wrapper<EngineerCareer>>any()))
                .thenReturn(Collections.emptyList());

        String defaults = pdfText(skillSheetGenerator.generatePdf(1L, new SkillSheetOptions()), 1);
        assertThat(defaults).doesNotContain("年齢").doesNotContain("性別").doesNotContain("最寄駅")
                .doesNotContain("32歳").doesNotContain("男性").doesNotContain("品川");

        SkillSheetOptions options = new SkillSheetOptions();
        options.setIncludeAge(true);
        options.setIncludeGender(true);
        options.setIncludeNearestStation(true);
        String optedIn = pdfText(skillSheetGenerator.generatePdf(1L, options), 1);
        assertThat(optedIn).contains("年齢").contains("32歳").contains("性別").contains("男性")
                .contains("最寄駅").contains("品川");
    }

    @Test
    void testGeneratePdf_ページ番号フッタとメタデータが出る() throws Exception {
        useRealFont();
        mockEngineer.setEmploymentType("正社員");
        mockEngineer.setCareerSummary("要約".repeat(60));
        when(engineerSkillService.listDetail(1L)).thenReturn(Collections.emptyList());
        java.util.List<EngineerCareer> careers = new java.util.ArrayList<>();
        for (int i = 0; i < 10; i++) {
            careers.add(career(i, "業務内容の説明文です。".repeat(6)));
        }
        when(engineerCareerService.list(org.mockito.ArgumentMatchers.<Wrapper<EngineerCareer>>any()))
                .thenReturn(careers);

        byte[] pdfBytes = skillSheetGenerator.generatePdf(1L, new SkillSheetOptions());

        try (com.lowagie.text.pdf.PdfReader reader = new com.lowagie.text.pdf.PdfReader(pdfBytes)) {
            int pages = reader.getNumberOfPages();
            assertThat(pages).isGreaterThanOrEqualTo(2);
            assertThat(reader.getInfo().get("Title")).contains("スキルシート");
            // 低3: Authorに所属区分（当社正社員等）は入れない
            assertThat(reader.getInfo().get("Author")).isNullOrEmpty();
            assertThat(reader.getInfo().get("Creator")).isEqualTo("SES Manager Pro");
            // 総ページ数はテンプレート後埋めのため抽出時に改行が入ることがある
            String page1 = pdfText(pdfBytes, 1).replaceAll("\\s+", " ");
            String page2 = pdfText(pdfBytes, 2).replaceAll("\\s+", " ");
            assertThat(page1).contains("1 / " + pages);
            assertThat(page2).contains("2 / " + pages);
            // 2ページ目以降もフッタの氏名で識別できる
            assertThat(page2).contains("テスト 太郎");
        }
        assertThat(SkillSheetGenerator.PDF_MARGIN).isGreaterThanOrEqualTo(36f);
        assertThat(SkillSheetGenerator.isCenterColumn(0)).isTrue();
        assertThat(SkillSheetGenerator.isCenterColumn(3)).isTrue();
        assertThat(SkillSheetGenerator.isCenterColumn(8)).isTrue();
        assertThat(SkillSheetGenerator.isCenterColumn(2)).isFalse();
    }

    @Test
    void testGenerateExcel_本文列結合と罫線と印刷設定() throws Exception {
        mockEngineer.setCareerSummary("職務要約の本文です。".repeat(10));
        mockEngineer.setSelfPr("自己PRの本文です。".repeat(10));
        EngineerSkillDetailDto skill = new EngineerSkillDetailDto();
        skill.setSkillName("Java");
        skill.setCategory("言語");
        skill.setProficiency("上級");
        skill.setExperienceYears(8);
        when(engineerSkillService.listDetail(1L)).thenReturn(List.of(skill));
        when(engineerCareerService.list(org.mockito.ArgumentMatchers.<Wrapper<EngineerCareer>>any()))
                .thenReturn(List.of(career(0, "業務内容")));

        byte[] excelBytes = skillSheetGenerator.generateExcel(1L, new SkillSheetOptions());

        try (java.io.ByteArrayInputStream bis = new java.io.ByteArrayInputStream(excelBytes);
             org.apache.poi.xssf.usermodel.XSSFWorkbook wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(bis)) {
            org.apache.poi.ss.usermodel.Sheet sheet = wb.getSheet("スキルシート");
            // A列幅が確保されている（旧: 3.1文字）
            assertThat(sheet.getColumnWidth(0)).isGreaterThanOrEqualTo(6 * 256);
            // 本文が全列（A〜N）結合されている
            boolean summaryMerged = sheet.getMergedRegions().stream().anyMatch(r ->
                    r.getFirstColumn() == 0 && r.getLastColumn() == 13
                            && sheet.getRow(r.getFirstRow()) != null
                            && sheet.getRow(r.getFirstRow()).getCell(0) != null
                            && sheet.getRow(r.getFirstRow()).getCell(0).getStringCellValue()
                                    .contains("職務要約の本文です。"));
            assertThat(summaryMerged).isTrue();
            // 技術サマリの値はB〜N結合
            boolean skillMerged = sheet.getMergedRegions().stream().anyMatch(r ->
                    r.getFirstColumn() == 1 && r.getLastColumn() == 13);
            assertThat(skillMerged).isTrue();
            // 罫線がある（基本情報ヘッダ行=2行目）
            org.apache.poi.ss.usermodel.Cell headerCell = sheet.getRow(2).getCell(0);
            assertThat(headerCell.getCellStyle().getBorderTop())
                    .isEqualTo(org.apache.poi.ss.usermodel.BorderStyle.THIN);
            // ページ番号フッタとタイトル行の繰り返し
            assertThat(sheet.getFooter().getCenter()).contains("&P / &N");
            assertThat(sheet.getRepeatingRows()).isNotNull();
            assertThat(sheet.getRepeatingRows().getFirstRow()).isEqualTo(0);
        }
    }

    /** 中2: 行高上限は409ptで、長い本文は複数行に分けて全文が残る。 */
    @Test
    void testExcel_長い職務要約と自己PRが切れずに全行へ出る() throws Exception {
        String summary = "職務要約の長い本文です。".repeat(200);
        String selfPr = "自己PRの長い本文です。\n".repeat(60);
        mockEngineer.setCareerSummary(summary);
        mockEngineer.setSelfPr(selfPr);
        when(engineerSkillService.listDetail(1L)).thenReturn(Collections.emptyList());
        when(engineerCareerService.list(org.mockito.ArgumentMatchers.<Wrapper<EngineerCareer>>any()))
                .thenReturn(Collections.emptyList());

        byte[] excelBytes = skillSheetGenerator.generateExcel(1L, new SkillSheetOptions());

        try (java.io.ByteArrayInputStream bis = new java.io.ByteArrayInputStream(excelBytes);
             org.apache.poi.xssf.usermodel.XSSFWorkbook wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(bis)) {
            org.apache.poi.ss.usermodel.Sheet sheet = wb.getSheet("スキルシート");
            StringBuilder all = new StringBuilder();
            float maxHeight = 0;
            for (int r = 0; r <= sheet.getLastRowNum(); r++) {
                org.apache.poi.ss.usermodel.Row row = sheet.getRow(r);
                if (row == null) continue;
                maxHeight = Math.max(maxHeight, row.getHeightInPoints());
                org.apache.poi.ss.usermodel.Cell cell = row.getCell(0);
                if (cell != null && cell.getCellType() == org.apache.poi.ss.usermodel.CellType.STRING) {
                    all.append(cell.getStringCellValue());
                }
            }
            // 全文が残る（旧180pt打ち切りでは後半が切れた）
            assertThat(all.toString()).contains(summary);
            assertThat(all.toString().replace("\n", "")).contains(selfPr.replace("\n", ""));
            assertThat(maxHeight).isLessThanOrEqualTo(409f);
            assertThat(maxHeight).isGreaterThan(180f);
        }
        // 推定・分割の単体確認
        assertThat(SkillSheetGenerator.estimatedHeight(List.of(summary), new int[]{164}))
                .isEqualTo(409f);
        java.util.List<String> chunks = SkillSheetGenerator.splitBodyText(summary, 164);
        assertThat(chunks.size()).isGreaterThan(1);
        assertThat(String.join("", chunks)).isEqualTo(summary);
        for (String chunk : chunks) {
            assertThat(SkillSheetGenerator.estimatedLines(chunk, 164))
                    .isLessThanOrEqualTo(SkillSheetGenerator.MAX_LINES_PER_ROW);
        }
        assertThat(SkillSheetGenerator.splitBodyText("短い本文", 164)).containsExactly("短い本文");
    }
}
