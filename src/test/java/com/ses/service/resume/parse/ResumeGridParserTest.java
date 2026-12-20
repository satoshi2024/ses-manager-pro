package com.ses.service.resume.parse;

import com.ses.dto.resume.ParsedResumeDto;
import com.ses.dto.resume.ParsedResumeDto.CareerPart;
import com.ses.dto.resume.ParsedResumeDto.SkillPart;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 合成したスキルシート（実在の人物・案件ではない）で規則解析を確かめる。
 * 実際のスキルシートでの正解率はこのテストでは測れない。
 */
class ResumeGridParserTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 1);

    private ResumeGridParser parser;
    private final SkillNameNormalizer skills = SkillNameNormalizer.defaultInstance();

    @BeforeEach
    void setUp() {
        parser = new ResumeGridParser(new StationDictionary());
        parser.setClock(Clock.fixed(TODAY.atStartOfDay(ZoneId.of("Asia/Tokyo")).toInstant(), ZoneId.of("Asia/Tokyo")));
    }

    /** 見出しが上にあるスキル表・No 付きの業務経歴・縦書きの工程見出し。 */
    private SheetFixture headerAboveSheet() {
        SheetFixture f = new SheetFixture();
        f.row(0, "スキルシート");
        f.row(1, "氏名", "山田 太郎", "フリガナ", "ヤマダ タロウ");
        f.row(2, "性別", "男", "生年月日", LocalDate.of(1990, 5, 10));
        f.row(3, "最寄駅", "東西線 西葛西駅", "経験年数", "10年3ヶ月");
        f.row(4, "日本語", "JLPT N1", "希望単価", "65万円");
        f.row(5, "稼働可能日", "即日");
        f.row(7, "【凡例】◎：指導できる　○：独力で作業できる　△：指導を受けながら作業できる");
        f.row(8, "言語", "Java", "Python", "Strtus2", "JavaScript");
        f.row(9, "レベル", "◎", "△", "〇", "×");
        f.row(10, "経験", "8年", "1年", "3年");
        f.row(12, "No", "期間", "業務内容", "使用技術", "役割", "人数", "要\n件\n定\n義", "基\n本\n設\n計", "製\n造", "テ\nス\nト");
        f.row(13, 1, "2025/3～現在", "■証券会社向け取引システム更改\n顧客管理機能の設計・開発", "Java, Spring Boot, Oracle", "PL", "8名",
                "○", "○");
        f.row(14, 2, "2020年4月～", "【物流管理システム】\n倉庫在庫の画面開発", "Java\nVUE\nMｙSQL", "PG", "5",
                null, null, "○", "○");
        f.row(15, null, "2021年3月");
        f.row(16, "自己PR");
        f.row(17, "Javaを中心に10年の開発経験があります。現在はKotlinを勉強中です。Rustにも関心があります。");
        f.merge(14, 0, 15, 0).merge(14, 2, 15, 2).merge(14, 3, 15, 3);
        return f;
    }

    @Test
    void 基本情報をラベルから読む() throws Exception {
        ParsedResumeDto dto = parser.parse(headerAboveSheet().grid(), skills);
        ParsedResumeDto.EngineerPart e = dto.getEngineer();

        assertThat(e.getFullName()).isEqualTo("山田 太郎");
        assertThat(e.getFullNameKana()).isEqualTo("ヤマダ タロウ");
        assertThat(e.getGender()).isEqualTo("男性");
        assertThat(e.getBirthDate()).isEqualTo(LocalDate.of(1990, 5, 10));
        assertThat(e.getNearestStation()).isEqualTo("西葛西");
        assertThat(e.getPrefecture()).isEqualTo("東京都");
        assertThat(e.getRailwayCompany()).contains("東西線");
        assertThat(e.getExperienceYears()).isEqualTo(10);
        assertThat(e.getJapaneseLevel()).isEqualTo("ビジネスレベル");
        assertThat(e.getExpectedUnitPrice()).isEqualByComparingTo(new BigDecimal("650000"));
        assertThat(e.getAvailableDate()).isEqualTo(TODAY);
        assertThat(e.getResumeSummary()).startsWith("Javaを中心に");
    }

    @Test
    void 凡例に従い記号の付いたセルだけをスキルにする() throws Exception {
        ParsedResumeDto dto = parser.parse(headerAboveSheet().grid(), skills);
        Map<String, SkillPart> byName = byName(dto.getSkills());

        assertThat(byName.get("Java").getProficiency()).isEqualTo("上級");
        assertThat(byName.get("Java").getExperienceYears()).isEqualTo(8);
        assertThat(byName.get("Python").getProficiency()).isEqualTo("初級");
        assertThat(byName.get("Struts").getProficiency()).isEqualTo("中級");
        assertThat(byName).doesNotContainKey("JavaScript");
        assertThat(dto.getWarnings()).anyMatch(w -> w.contains("Strtus2") && w.contains("Struts"));
        // 経歴の使用技術から補う・自己PR の学習中は初級
        assertThat(byName).containsKeys("Spring Boot", "Oracle", "Vue.js", "MySQL");
        assertThat(byName.get("Kotlin").getProficiency()).isEqualTo("初級");
        assertThat(byName).doesNotContainKey("Rust");
        assertThat(dto.getWarnings()).anyMatch(w -> w.contains("自己PR") && w.contains("Rust"));
    }

    @Test
    void 業務経歴をNoで区切り工程と期間を読む() throws Exception {
        List<CareerPart> careers = parser.parse(headerAboveSheet().grid(), skills).getCareers();

        assertThat(careers).hasSize(2);
        CareerPart first = careers.get(0);
        assertThat(first.getPeriodFrom()).isEqualTo(LocalDate.of(2025, 3, 1));
        assertThat(first.getPeriodTo()).isNull();
        assertThat(first.getProjectName()).isEqualTo("証券会社向け取引システム更改");
        assertThat(first.getDescription()).startsWith("【担当工程】要件定義、基本設計");
        // 工程列は構造化コードでも持つ（#830）
        assertThat(first.getPhases()).isEqualTo("REQUIREMENT,BASIC_DESIGN");
        assertThat(first.getTechStack()).isEqualTo("Java, Spring Boot, Oracle");
        assertThat(first.getRole()).isEqualTo("PL");
        assertThat(first.getTeamSize()).isEqualTo(8);

        CareerPart second = careers.get(1);
        assertThat(second.getPeriodFrom()).isEqualTo(LocalDate.of(2020, 4, 1));
        assertThat(second.getPeriodTo()).isEqualTo(LocalDate.of(2021, 3, 31));
        assertThat(second.getProjectName()).isEqualTo("物流管理システム");
        assertThat(second.getDescription()).startsWith("【担当工程】製造、テスト");
        assertThat(second.getPhases()).isEqualTo("DEVELOPMENT,TEST");
        assertThat(second.getTechStack()).isEqualTo("Java, VUE, MySQL");
        assertThat(second.getTeamSize()).isEqualTo(5);
    }

    /** ラベルが左にあるスキル表・英字の凡例（A が初級）・No の無い業務経歴・2 行に分かれた期間。 */
    private SheetFixture labelLeftSheet() {
        SheetFixture f = new SheetFixture();
        f.row(0, "氏名：S.T");
        f.row(1, "最寄り駅：船堀");
        f.row(2, "スキルレベル　A：指導を受けながら作業可能　B：独力で作業可能　C：指導・リードが可能");
        f.row(3, "分類", "スキル", "レベル", "経験年数");
        f.row(4, "言語", "C", "B", "5年");
        f.row(5, null, "PLSQL", "C", "3年");
        f.row(6, "FW", "SpringMBoot", "A", "1年");
        f.row(7, "DB", "SQLSERVER", "B");
        f.row(8, "OS", "社内独自OS", "A");
        f.row(10, "期間", "案件概要", "開発環境", "担当工程");
        f.row(11, "2020.9-", "【通販サイト構築】ECサイトのバックエンド開発", "Java/Spring Boot/AWS", "詳細設計～テスト");
        f.row(12, "2021.1");
        f.row(13, "2024.7～現在", "保険会社向け基幹システム保守", "COBOL, JCL", "保守");
        f.row(14, "2019年4月～2019年8月", "語学学校に留学");
        return f;
    }

    @Test
    void ラベルが左の表と英字の凡例を読む() throws Exception {
        ParsedResumeDto dto = parser.parse(labelLeftSheet().grid(), skills);
        Map<String, SkillPart> byName = byName(dto.getSkills());

        assertThat(byName.get("C").getProficiency()).isEqualTo("中級");
        assertThat(byName.get("C").getExperienceYears()).isEqualTo(5);
        assertThat(byName.get("PL/SQL").getProficiency()).isEqualTo("上級");
        assertThat(byName.get("Spring Boot").getProficiency()).isEqualTo("初級");
        assertThat(byName.get("SQL Server").getProficiency()).isEqualTo("中級");
        assertThat(byName.get("社内独自OS").getProficiency()).isEqualTo("初級");
        assertThat(dto.getWarnings()).anyMatch(w -> w.contains("辞書に無いスキル名") && w.contains("社内独自OS"));

        ParsedResumeDto.EngineerPart e = dto.getEngineer();
        assertThat(e.getFullName()).isEqualTo("S.T");
        assertThat(dto.getWarnings()).anyMatch(w -> w.contains("イニシャル"));
        assertThat(e.getNearestStation()).isEqualTo("船堀");
        assertThat(e.getPrefecture()).isEqualTo("東京都");
        // スキル表の「経験年数」見出しの下の値を経験年数として読まない。経歴の期間から計算する
        assertThat(e.getExperienceYears()).isEqualTo(3);
        assertThat(dto.getWarnings()).anyMatch(w -> w.contains("業務経歴の期間から計算"));
    }

    @Test
    void 行をまたぐ期間とIT以外の経歴を読む() throws Exception {
        ParsedResumeDto dto = parser.parse(labelLeftSheet().grid(), skills);
        List<CareerPart> careers = dto.getCareers();

        assertThat(careers).hasSize(3);
        assertThat(careers.get(0).getPeriodFrom()).isEqualTo(LocalDate.of(2020, 9, 1));
        assertThat(careers.get(0).getPeriodTo()).isEqualTo(LocalDate.of(2021, 1, 31));
        assertThat(careers.get(0).getProjectName()).isEqualTo("通販サイト構築");
        assertThat(careers.get(0).getTechStack()).isEqualTo("Java, Spring Boot, AWS");
        assertThat(careers.get(0).getDescription()).startsWith("【担当工程】詳細設計~テスト");
        // 範囲表記は間の工程も含める
        assertThat(careers.get(0).getPhases()).isEqualTo("DETAIL_DESIGN,DEVELOPMENT,TEST");
        assertThat(careers.get(1).getPhases()).isEqualTo("OPERATION");
        assertThat(careers.get(1).getPeriodFrom()).isEqualTo(LocalDate.of(2024, 7, 1));
        assertThat(careers.get(1).getPeriodTo()).isNull();
        // IT 以外の経歴も残し、確認画面で判断できるよう注意を出す
        assertThat(careers.get(2).getProjectName()).isEqualTo("語学学校に留学");
        assertThat(dto.getWarnings()).anyMatch(w -> w.contains("業務経歴 3 件目") && w.contains("IT 以外"));
    }

    @Test
    void 開始と終了が別の列の経歴と隠し行を読む() throws Exception {
        SheetFixture f = new SheetFixture();
        f.row(0, "名前", "テスト 花子");
        f.row(2, "参画期間", null, "プロジェクト名", "言語", "DB");
        f.row(3, "開始", "終了");
        f.row(4, LocalDate.of(2018, 4, 1), LocalDate.of(2019, 9, 30), "人事システム", "C#", "SQL Server");
        f.row(5, "2019/10", "2019/12", "削除済みの行", "Java", "Oracle");
        f.row(6, "令和2年1月", "令和3年6月", "会計パッケージ導入", "Java", "PostgreSQL");
        f.merge(2, 0, 2, 1);
        f.sheet().getRow(5).setZeroHeight(true);

        ParsedResumeDto dto = parser.parse(f.grid(), skills);

        assertThat(dto.getCareers()).extracting(CareerPart::getProjectName)
                .containsExactly("人事システム", "会計パッケージ導入");
        assertThat(dto.getCareers().get(0).getPeriodFrom()).isEqualTo(LocalDate.of(2018, 4, 1));
        assertThat(dto.getCareers().get(0).getPeriodTo()).isEqualTo(LocalDate.of(2019, 9, 30));
        assertThat(dto.getCareers().get(1).getPeriodFrom()).isEqualTo(LocalDate.of(2020, 1, 1));
        assertThat(dto.getCareers().get(1).getPeriodTo()).isEqualTo(LocalDate.of(2021, 6, 30));
        assertThat(dto.getCareers().get(1).getTechStack()).isEqualTo("Java, PostgreSQL");
        assertThat(byName(dto.getSkills())).doesNotContainKey("Oracle");
    }

    @Test
    void 氏名が無いときは仮の名前を入れず注意を出す() throws Exception {
        SheetFixture f = new SheetFixture();
        f.row(0, "◎：指導可能", "○：独力で可能", "△：経験あり");
        f.row(1, "Java", "○");

        ParsedResumeDto dto = parser.parse(f.grid(), skills);

        assertThat(dto.getEngineer().getFullName()).isNull();
        assertThat(dto.getWarnings()).anyMatch(w -> w.contains("氏名を読み取れませんでした"));
        assertThat(byName(dto.getSkills()).get("Java").getProficiency()).isEqualTo("中級");
    }

    @Test
    void 列の見出しが習熟度の表を読む() throws Exception {
        SheetFixture f = new SheetFixture();
        f.row(0, "スキル", "上級", "中級", "初級");
        f.row(1, "Java", null, "●");
        f.row(2, "Python", null, null, "●");
        f.row(3, "AWS", "●");

        Map<String, SkillPart> byName = byName(parser.parse(f.grid(), skills).getSkills());

        assertThat(byName.get("Java").getProficiency()).isEqualTo("中級");
        assertThat(byName.get("Python").getProficiency()).isEqualTo("初級");
        assertThat(byName.get("AWS").getProficiency()).isEqualTo("上級");
    }

    @Test
    void レベル欄が語の表では各行のレベルを読む() throws Exception {
        SheetFixture f = new SheetFixture();
        f.row(0, "氏名", "山田 架空");
        f.row(1, "経験年数", "8年");
        f.row(3, "スキル", "レベル", "経験年数");
        f.row(4, "Java", "上級", "6年");
        f.row(5, "Spring Boot", "中級", "4年");
        f.row(6, "MySQL", "初級", "5年");

        Map<String, SkillPart> byName = byName(parser.parse(f.grid(), skills).getSkills());

        assertThat(byName.get("Java").getProficiency()).isEqualTo("上級");
        assertThat(byName.get("Spring Boot").getProficiency()).isEqualTo("中級");
        assertThat(byName.get("MySQL").getProficiency()).isEqualTo("初級");
        assertThat(byName.get("Java").getExperienceYears()).isEqualTo(6);
        assertThat(byName.get("Spring Boot").getExperienceYears()).isEqualTo(4);
        assertThat(byName.get("MySQL").getExperienceYears()).isEqualTo(5);
    }

    @Test
    void テキストからも同じ規則で読む() {
        String text = String.join("\n",
                "氏名\t佐藤 花子",
                "性別\t女性",
                "◎：指導できる ○：独力で可能 △：経験あり",
                "Java\t○\t3年",
                "Python\t◎",
                "期間\t業務内容\t使用技術",
                "2019年4月～2020年3月\t在庫管理システム開発\tJava, Oracle");

        ParsedResumeDto dto = parser.parse(TextGridBuilder.build(text), skills);

        assertThat(dto.getEngineer().getFullName()).isEqualTo("佐藤 花子");
        assertThat(dto.getEngineer().getGender()).isEqualTo("女性");
        assertThat(byName(dto.getSkills()).get("Java").getProficiency()).isEqualTo("中級");
        assertThat(byName(dto.getSkills()).get("Java").getExperienceYears()).isEqualTo(3);
        assertThat(byName(dto.getSkills()).get("Python").getProficiency()).isEqualTo("上級");
        assertThat(dto.getCareers()).hasSize(1);
        assertThat(dto.getEngineer().getExperienceYears()).isEqualTo(1);
    }

    private static Map<String, SkillPart> byName(List<SkillPart> skills) {
        return skills.stream().collect(Collectors.toMap(SkillPart::getName, Function.identity()));
    }
}
