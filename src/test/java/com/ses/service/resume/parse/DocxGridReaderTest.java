package com.ses.service.resume.parse;

import com.ses.dto.resume.ParsedResumeDto;
import com.ses.dto.resume.ParsedResumeDto.CareerPart;
import com.ses.dto.resume.ParsedResumeDto.SkillPart;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Word（docx）の職務経歴書を格子にして読むテスト。
 * 実際の職務経歴書の版式を架空の人物・案件で再現したもので、実在の氏名・案件は含まない。
 */
class DocxGridReaderTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 1);

    @Test
    void 段落と表を順に積み横と縦の結合を結合セルにする() throws Exception {
        DocxFixture f = new DocxFixture();
        f.paragraph("職務経歴書");
        f.paragraph("");
        f.paragraph("");
        f.paragraph("氏名\t佐藤 花子");
        XWPFTable table = f.table(4);
        XWPFTableRow header = DocxFixture.row(table, "種類", "使用期間", "レベル");
        DocxFixture.span(header.getCell(0), 2);
        XWPFTableRow first = DocxFixture.row(table, "OS", "Linux", "4年0カ月", "環境構築が可能");
        DocxFixture.vMergeStart(first.getCell(0));
        XWPFTableRow second = DocxFixture.row(table, null, "Windows", "2年6カ月", "基本的な操作が可能\n手順書の作成");
        DocxFixture.vMergeContinue(second.getCell(0));
        f.paragraph("以上");

        SheetGrid sheet = f.grid().sheets().get(0);

        assertThat(sheet.text(0, 0)).isEqualTo("職務経歴書");
        // 続く空の段落は 1 行にまとめる
        assertThat(sheet.isRowBlank(1)).isTrue();
        assertThat(sheet.text(2, 0)).isEqualTo("氏名");
        assertThat(sheet.text(2, 1)).isEqualTo("佐藤 花子");
        // 横の結合
        assertThat(sheet.text(3, 0)).isEqualTo("種類");
        assertThat(sheet.lastCol(3, 0)).isEqualTo(1);
        assertThat(sheet.text(3, 2)).isEqualTo("使用期間");
        // 縦の結合
        assertThat(sheet.text(4, 0)).isEqualTo("OS");
        assertThat(sheet.ownerRow(5, 0)).isEqualTo(4);
        assertThat(sheet.text(5, 1)).isEqualTo("Windows");
        // セルの中の段落は改行でつなぐ
        assertThat(sheet.text(5, 3)).isEqualTo("基本的な操作が可能\n手順書の作成");
        // 表の後ろは空行で区切る
        assertThat(sheet.isRowBlank(6)).isTrue();
        assertThat(sheet.text(7, 0)).isEqualTo("以上");
    }

    @Test
    void 案件ごとの見出し行と使用期間のスキル一覧を読む() throws Exception {
        DocxFixture f = new DocxFixture();
        f.paragraph("職 務 経 歴 書");
        f.paragraph("氏名　佐藤　花子");
        f.paragraph("■職務経歴");
        XWPFTable projects = f.table(3);
        DocxFixture.row(projects, "2019年4月～2020年3月　／　在庫管理システム開発", "開発環境", "規模・役割");
        DocxFixture.row(projects,
                "【プロジェクト概要】\n倉庫の在庫を管理する社内システムの開発。\n【担当フェーズ】\n要件定義、基本設計、製造\n【業務内容】\n・入出庫画面の開発",
                "【言語】\nJava Python\n【OS】\nLinux\n【DB】\nPostgreSQL",
                "全12名\nPL");
        DocxFixture.row(projects, "2021年1月～現在　／　予約サイト改修", "開発環境", "規模");
        // 列を分けず、内容の欄に使用技術も書いた案件
        DocxFixture.row(projects,
                "【プロジェクト概要】 予約サイトの機能追加。 【担当フェーズ】 詳細設計、テスト 【言語】 TypeScript 【DB】 MySQL",
                "",
                "全5名 PG");
        f.paragraph("■テクニカルスキル");
        XWPFTable skillTable = f.table(4);
        XWPFTableRow header = DocxFixture.row(skillTable, "種類", "使用期間", "レベル");
        DocxFixture.span(header.getCell(0), 2);
        XWPFTableRow os = DocxFixture.row(skillTable, "OS", "Linux", "4年0カ月", "環境設計・構築が可能");
        DocxFixture.vMergeStart(os.getCell(0));
        DocxFixture.vMergeContinue(DocxFixture.row(skillTable, null, "Windows", "2年6カ月", "基本的な操作が可能").getCell(0));
        XWPFTableRow lang = DocxFixture.row(skillTable, "言語", "Java", "6年0カ月", "最適なコード記述と、指示が可能");
        DocxFixture.vMergeStart(lang.getCell(0));
        DocxFixture.vMergeContinue(DocxFixture.row(skillTable, null, "Python", "1年0カ月", "実装・改修が可能").getCell(0));
        f.paragraph("■自己PR");
        f.paragraph("設計から運用まで一貫して担当してきました。");
        f.paragraph("");
        f.paragraph("今後は設計の比重を高めたいと考えています。");
        f.paragraph("以上");

        ResumeGridParser parser = new ResumeGridParser(new StationDictionary());
        parser.setClock(Clock.fixed(TODAY.atStartOfDay(ZoneId.of("Asia/Tokyo")).toInstant(), ZoneId.of("Asia/Tokyo")));
        ParsedResumeDto dto = parser.parse(f.grid(), SkillNameNormalizer.defaultInstance());

        assertThat(dto.getEngineer().getFullName()).isEqualTo("佐藤 花子");
        // 2019/4〜2020/3 の 12 か月と 2021/1〜2026/12 の 72 か月
        assertThat(dto.getEngineer().getExperienceYears()).isEqualTo(7);
        assertThat(dto.getEngineer().getResumeSummary())
                .contains("一貫して担当してきました", "比重を高めたい").doesNotContain("以上");

        List<CareerPart> careers = dto.getCareers();
        assertThat(careers).hasSize(2);
        CareerPart a = careers.get(0);
        assertThat(a.getPeriodFrom()).isEqualTo(LocalDate.of(2019, 4, 1));
        assertThat(a.getPeriodTo()).isEqualTo(LocalDate.of(2020, 3, 31));
        assertThat(a.getProjectName()).isEqualTo("在庫管理システム開発");
        assertThat(a.getTeamSize()).isEqualTo(12);
        assertThat(a.getRole()).isEqualTo("PL");
        assertThat(a.getTechStack()).isEqualTo("Java, Python, Linux, PostgreSQL");
        assertThat(a.getDescription()).startsWith("【担当工程】要件定義、基本設計、製造\n").contains("入出庫画面");
        CareerPart b = careers.get(1);
        assertThat(b.getPeriodFrom()).isEqualTo(LocalDate.of(2021, 1, 1));
        assertThat(b.getPeriodTo()).isNull();
        assertThat(b.getProjectName()).isEqualTo("予約サイト改修");
        assertThat(b.getTeamSize()).isEqualTo(5);
        assertThat(b.getRole()).isEqualTo("PG");
        assertThat(b.getTechStack()).isEqualTo("TypeScript, MySQL");
        assertThat(b.getDescription()).startsWith("【担当工程】詳細設計、テスト\n").doesNotContain("【言語】");

        Map<String, SkillPart> skills = dto.getSkills().stream()
                .collect(Collectors.toMap(SkillPart::getName, Function.identity()));
        assertThat(skills.get("Linux").getProficiency()).isEqualTo("上級");
        assertThat(skills.get("Linux").getExperienceYears()).isEqualTo(4);
        assertThat(skills.get("Windows").getProficiency()).isEqualTo("初級");
        assertThat(skills.get("Windows").getExperienceYears()).isEqualTo(2);
        assertThat(skills.get("Java").getProficiency()).isEqualTo("上級");
        assertThat(skills.get("Java").getExperienceYears()).isEqualTo(6);
        assertThat(skills.get("Python").getProficiency()).isEqualTo("中級");
        // 分類の「OS」「言語」はスキルにしない
        assertThat(skills).doesNotContainKeys("OS", "言語");
        assertThat(dto.getWarnings()).anyMatch(w -> w.startsWith("スキルのレベルは説明文から推定しました") && w.contains("Java（上級）"));
    }

    @Test
    void レベル欄の文章から習熟度を推定する() {
        assertThat(SkillListExtractor.level("上級")).isEqualTo("上級");
        assertThat(SkillListExtractor.level("◎")).isEqualTo("上級");
        assertThat(SkillListExtractor.level("基本的な環境構築が可能")).isEqualTo("初級");
        assertThat(SkillListExtractor.level("指示を受けて実装が可能")).isEqualTo("初級");
        assertThat(SkillListExtractor.level("最適なコード記述と、指示、改修が可能")).isEqualTo("上級");
        assertThat(SkillListExtractor.level("環境設計が可能")).isEqualTo("上級");
        assertThat(SkillListExtractor.level("一人で実装できる")).isEqualTo("中級");
        assertThat(SkillListExtractor.level("改修が可能")).isEqualTo("中級");
        assertThat(SkillListExtractor.level("経験なし")).isEqualTo(SkillMatrixExtractor.NONE);
        assertThat(SkillListExtractor.level("")).isNull();
    }
}
