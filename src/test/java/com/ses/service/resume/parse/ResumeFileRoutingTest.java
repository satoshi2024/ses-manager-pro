package com.ses.service.resume.parse;

import com.ses.config.UploadProperties;
import com.ses.dto.resume.ParsedResumeDto;
import com.ses.dto.resume.ParsedResumeDto.SkillPart;
import com.ses.service.ai.ResumeParseService;
import com.ses.service.ai.impl.RuleBasedResumeParseServiceImpl;
import com.ses.service.impl.DocumentTextExtractorImpl;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * ファイルを実際にディスクへ置き、取込と同じ順（表の構造で解析 → 無理ならテキスト抽出して解析）で形式ごとの振り分けを確かめる。
 * 値はすべて架空。
 */
class ResumeFileRoutingTest {

    @TempDir
    Path dir;

    private DocumentTextExtractorImpl extractor;
    private RuleBasedResumeParseServiceImpl service;

    @BeforeEach
    void setUp() {
        UploadProperties upload = mock(UploadProperties.class);
        when(upload.getBasePath()).thenReturn(dir.toString());
        extractor = new DocumentTextExtractorImpl(upload);
        SkillVocabularyProvider vocabulary = mock(SkillVocabularyProvider.class);
        when(vocabulary.current()).thenReturn(SkillNameNormalizer.defaultInstance());
        service = new RuleBasedResumeParseServiceImpl(extractor, new ResumeGridParser(new StationDictionary()), vocabulary);
    }

    /** ResumeIngestionServiceImpl#parseAsync と同じ振り分け。テキストも空なら empty（取込は失敗になる）。 */
    private Optional<Routed> ingest(String name, String ext) {
        Optional<ResumeParseService.DocumentParse> structured = service.parseDocument(name, ext);
        if (structured.isPresent()) {
            return Optional.of(new Routed(true, structured.get().parsed()));
        }
        String text = extractor.extract(name, ext);
        if (text == null || text.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(new Routed(false, service.parse(text)));
    }

    private record Routed(boolean structured, ParsedResumeDto parsed) {
    }

    private SkillPart skill(ParsedResumeDto dto, String name) {
        return dto.getSkills().stream().filter(s -> s.getName().equals(name)).findFirst().orElse(null);
    }

    @Test
    void xlsとxlsxは非表示の行と結合と数式と日付を含めて表から読む() throws Exception {
        for (String ext : new String[]{"xlsx", "xls"}) {
            SheetFixture f = ext.equals("xls") ? new SheetFixture(new HSSFWorkbook()) : new SheetFixture();
            f.row(0, "氏名", "山田 太郎");
            f.sheet().addMergedRegion(new CellRangeAddress(0, 0, 1, 3));
            f.row(1, "生年月日", LocalDate.of(1990, 4, 1));
            f.row(2, "経験年数", null);
            f.sheet().getRow(2).createCell(1).setCellFormula("3+4");
            f.workbook().getCreationHelper().createFormulaEvaluator().evaluateAll();
            f.row(3, "スキル", "レベル");
            f.row(4, "Java", "◎");
            f.row(5, "COBOL", "◎");
            f.sheet().getRow(5).setZeroHeight(true);
            Files.write(dir.resolve("a." + ext), f.bytes());

            Routed r = ingest("a." + ext, ext).orElseThrow();

            assertThat(r.structured()).as(ext).isTrue();
            assertThat(r.parsed().getEngineer().getFullName()).as(ext).isEqualTo("山田 太郎");
            assertThat(r.parsed().getEngineer().getBirthDate()).as(ext).isEqualTo(LocalDate.of(1990, 4, 1));
            assertThat(r.parsed().getEngineer().getExperienceYears()).as(ext).isEqualTo(7);
            assertThat(skill(r.parsed(), "Java").getProficiency()).as(ext).isEqualTo("上級");
            // 非表示の行のスキルは取り込まない
            assertThat(skill(r.parsed(), "COBOL")).as(ext).isNull();
        }
    }

    @Test
    void docxは段落と表から読む() throws Exception {
        try (XWPFDocument doc = new XWPFDocument(); OutputStream out = Files.newOutputStream(dir.resolve("b.docx"))) {
            doc.createParagraph().createRun().setText("氏名　佐藤　花子");
            XWPFTable table = doc.createTable(2, 3);
            table.getRow(0).getCell(0).setText("種類");
            table.getRow(0).getCell(1).setText("使用期間");
            table.getRow(0).getCell(2).setText("レベル");
            table.getRow(1).getCell(0).setText("Python");
            table.getRow(1).getCell(1).setText("3年0カ月");
            table.getRow(1).getCell(2).setText("一人で実装が可能");
            doc.write(out);
        }

        Routed r = ingest("b.docx", "docx").orElseThrow();

        assertThat(r.structured()).isTrue();
        assertThat(r.parsed().getEngineer().getFullName()).isEqualTo("佐藤 花子");
        assertThat(skill(r.parsed(), "Python").getProficiency()).isEqualTo("中級");
        assertThat(skill(r.parsed(), "Python").getExperienceYears()).isEqualTo(3);
    }

    @Test
    void 罫線のあるPDFは表から罫線の無いPDFはテキストから読む() throws Exception {
        Files.write(dir.resolve("c.pdf"), pdf(true, true));
        Files.write(dir.resolve("d.pdf"), pdf(false, true));

        Routed ruled = ingest("c.pdf", "pdf").orElseThrow();
        Routed plain = ingest("d.pdf", "pdf").orElseThrow();

        assertThat(ruled.structured()).isTrue();
        assertThat(ruled.parsed().getEngineer().getFullName()).isEqualTo("Taro Yamada");
        assertThat(plain.structured()).isFalse();
        assertThat(plain.parsed().getEngineer().getFullName()).isEqualTo("Taro Yamada");
        assertThat(plain.parsed().getWarnings()).anyMatch(w -> w.contains("テキストから読み取りました"));
    }

    @Test
    void 文字の無いPDFと壊れたファイルは例外を出さずに取込失敗になる() throws Exception {
        Files.write(dir.resolve("e.pdf"), pdf(true, false));
        Files.write(dir.resolve("f.xlsx"), "not a workbook".getBytes());
        Files.write(dir.resolve("g.docx"), new byte[]{0x50, 0x4b, 0x03, 0x04, 0, 0});

        assertThat(ingest("e.pdf", "pdf")).isEmpty();
        assertThat(ingest("f.xlsx", "xlsx")).isEmpty();
        assertThat(ingest("g.docx", "docx")).isEmpty();
    }

    /** 「Name｜Taro Yamada」の 2 列の表。{@code ruled} で罫線、{@code withText} で文字を描く（文字の無いものは画像だけの PDF の代わり）。 */
    private static byte[] pdf(boolean ruled, boolean withText) throws IOException {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(new PDRectangle(400, 300));
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                if (ruled) {
                    float[] ys = {250, 230, 210, 190, 170};
                    for (float y : ys) {
                        cs.addRect(40, y, 300, 0.5f);
                    }
                    for (float x : new float[]{40, 120, 340}) {
                        cs.addRect(x, 170, 0.5f, 80);
                    }
                    cs.fill();
                }
                if (withText) {
                    PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
                    String[][] rows = ruled
                            ? new String[][]{{"Name", "Taro Yamada"}, {"Java", "Spring"}, {"Linux", "AWS"}, {"Go", "Rust"}}
                            : new String[][]{{"Name: Taro Yamada", ""}, {"Java 5 years", ""}, {"Linux", ""}};
                    float y = 236;
                    for (String[] row : rows) {
                        cs.beginText();
                        cs.setFont(font, 10);
                        cs.newLineAtOffset(45, y);
                        cs.showText(row[0]);
                        cs.endText();
                        if (!row[1].isEmpty()) {
                            cs.beginText();
                            cs.setFont(font, 10);
                            cs.newLineAtOffset(125, y);
                            cs.showText(row[1]);
                            cs.endText();
                        }
                        y -= 20;
                    }
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }
}
