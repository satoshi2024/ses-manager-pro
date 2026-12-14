package com.ses.service.resume.parse;

import com.ses.dto.resume.ParsedResumeDto;
import com.ses.dto.resume.ParsedResumeDto.CareerPart;
import com.ses.dto.resume.ParsedResumeDto.EngineerPart;
import com.ses.dto.resume.ParsedResumeDto.FieldNote;
import com.ses.dto.resume.ParsedResumeDto.SkillPart;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 読み取りに自信が無い値を項目へ入れないこと、推定・補正した値に印を付けることを確かめる。
 * 合成したスキルシートのみを使う（実在の人物・案件ではない）。
 */
class ResumeReadConfidenceTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 1);

    private ResumeGridParser parser;
    private final SkillNameNormalizer skills = SkillNameNormalizer.defaultInstance();

    @BeforeEach
    void setUp() {
        parser = new ResumeGridParser(new StationDictionary());
        parser.setClock(Clock.fixed(TODAY.atStartOfDay(ZoneId.of("Asia/Tokyo")).toInstant(), ZoneId.of("Asia/Tokyo")));
    }

    private static Optional<FieldNote> note(List<FieldNote> notes, String field) {
        return notes == null ? Optional.empty() : notes.stream().filter(n -> field.equals(n.getField())).findFirst();
    }

    @Test
    void 読めない基本情報は空のまま原文と場所を残す() throws Exception {
        SheetFixture f = new SheetFixture();
        f.row(0, "氏名", "架空 一郎", "フリガナ", "架空一郎");
        f.row(1, "生年月日", "平成九十年", "最寄駅", "ほげほげ線 架空ヶ丘");
        f.row(2, "経験年数", "長年", "単価", "応相談の上決定");
        f.row(3, "稼働可能日", "来年頃");
        ParsedResumeDto dto = parser.parse(f.grid(), skills);
        EngineerPart e = dto.getEngineer();

        assertThat(e.getFullName()).isEqualTo("架空 一郎");
        // カナ欄に漢字 → 入れない
        assertThat(e.getFullNameKana()).isNull();
        assertThat(note(e.getNotes(), "fullNameKana")).get()
                .satisfies(n -> {
                    assertThat(n.getStatus()).isEqualTo(FieldNote.UNREAD);
                    assertThat(n.getRaw()).isEqualTo("架空一郎");
                    assertThat(n.getSource()).isEqualTo("スキルシート!D1");
                });
        // 生年月日に数字が無い → 入れない
        assertThat(e.getBirthDate()).isNull();
        // 辞書に無い駅 → 原文のまま入れず、確認に回す
        assertThat(e.getNearestStation()).isNull();
        assertThat(note(e.getNotes(), "nearestStation")).get()
                .satisfies(n -> {
                    assertThat(n.getStatus()).isEqualTo(FieldNote.UNREAD);
                    assertThat(n.getRaw()).contains("架空ヶ丘");
                    assertThat(n.getSource()).isEqualTo("スキルシート!D2");
                });
        assertThat(e.getExperienceYears()).isNull();
        assertThat(e.getAvailableDate()).isNull();
        assertThat(note(e.getNotes(), "availableDate")).get()
                .extracting(FieldNote::getRaw).isEqualTo("来年頃");
        assertThat(dto.getWarnings()).anyMatch(w -> w.contains("架空ヶ丘") && w.contains("スキルシート!D2"));
    }

    @Test
    void 単位の無い単価と経歴から数えた経験年数は推定の印を付ける() throws Exception {
        SheetFixture f = new SheetFixture();
        f.row(0, "氏名", "架空 花子");
        f.row(1, "希望単価", "60");
        f.row(3, "No", "期間", "業務内容", "使用技術");
        f.row(4, 1, "2015/4～2026/11", "受発注システム開発", "Java");
        EngineerPart e = parser.parse(f.grid(), skills).getEngineer();

        assertThat(note(e.getNotes(), "expectedUnitPrice")).get()
                .satisfies(n -> {
                    assertThat(n.getStatus()).isEqualTo(FieldNote.INFERRED);
                    assertThat(n.needsConfirmation()).isTrue();
                });
        assertThat(e.getExperienceYears()).isEqualTo(11);
        assertThat(note(e.getNotes(), "experienceYears")).get()
                .satisfies(n -> {
                    assertThat(n.getStatus()).isEqualTo(FieldNote.INFERRED);
                    assertThat(n.needsConfirmation()).isFalse();
                });
    }

    @Test
    void 補正したスキル名と凡例の無いレベルに印を付ける() throws Exception {
        SheetFixture f = new SheetFixture();
        f.row(0, "氏名", "架空 次郎");
        f.row(2, "言語", "Strtus2", "Python");
        f.row(3, "レベル", "○", "△");
        ParsedResumeDto dto = parser.parse(f.grid(), skills);
        SkillPart struts = dto.getSkills().stream().filter(s -> "Struts".equals(s.getName())).findFirst().orElseThrow();

        assertThat(note(struts.getNotes(), "name")).get()
                .satisfies(n -> {
                    assertThat(n.getStatus()).isEqualTo(FieldNote.CORRECTED);
                    assertThat(n.getRaw()).isEqualTo("Strtus2");
                    assertThat(n.needsConfirmation()).isTrue();
                });
        // 凡例が無いので ○/△ の意味は一般的な読み方で推定している（参考注記）
        assertThat(note(struts.getNotes(), "proficiency")).get()
                .satisfies(n -> {
                    assertThat(n.getStatus()).isEqualTo(FieldNote.INFERRED);
                    assertThat(n.needsConfirmation()).isFalse();
                });
    }

    @Test
    void 凡例どおりに読めたレベルには印を付けない() throws Exception {
        SheetFixture f = new SheetFixture();
        f.row(0, "氏名", "架空 三郎");
        f.row(1, "【凡例】◎：指導できる　○：独力で作業できる　△：指導を受けながら作業できる");
        f.row(2, "言語", "Java", "Python");
        f.row(3, "レベル", "◎", "△");
        ParsedResumeDto dto = parser.parse(f.grid(), skills);

        assertThat(dto.getSkills()).allSatisfy(s -> assertThat(note(s.getNotes(), "proficiency")).isEmpty());
    }

    @Test
    void 終了が開始より前の期間は終了を入れない() throws Exception {
        SheetFixture f = new SheetFixture();
        f.row(0, "氏名", "架空 四郎");
        f.row(2, "No", "期間", "業務内容", "使用技術");
        f.row(3, 1, "2022/10～2021/3", "【在庫管理システム】画面開発", "Java");
        f.row(4, 2, "2023年頃", "会計システム保守。Javaで改修", null);
        List<CareerPart> careers = parser.parse(f.grid(), skills).getCareers();

        CareerPart first = careers.get(0);
        assertThat(first.getPeriodFrom()).isEqualTo(LocalDate.of(2022, 10, 1));
        assertThat(first.getPeriodTo()).isNull();
        assertThat(note(first.getNotes(), "periodTo")).get()
                .satisfies(n -> {
                    assertThat(n.getStatus()).isEqualTo(FieldNote.UNREAD);
                    assertThat(n.getRaw()).contains("2021/3");
                });

        CareerPart second = careers.get(1);
        // 案件名の欄が無く、業務内容の書き出しから取った
        assertThat(second.getProjectName()).isEqualTo("会計システム保守");
        assertThat(note(second.getNotes(), "projectName")).get()
                .extracting(FieldNote::getStatus).isEqualTo(FieldNote.INFERRED);
        // 使用技術の欄が空なので文中から拾った
        assertThat(second.getTechStack()).isEqualTo("Java");
        assertThat(note(second.getNotes(), "techStack")).isPresent();
    }

    @Test
    void 開始年月を経験年数と読まず単位の無い大きな数は月数として印を付ける() {
        List<String> warnings = new ArrayList<>();
        List<String> inferred = new ArrayList<>();
        // 「2015年4月～」の末尾を 15 年と読まない
        assertThat(ResumeGridParser.experienceYears("IT経験 2015年4月～", warnings, inferred::add)).isNull();
        assertThat(ResumeGridParser.experienceYears("10年3ヶ月", warnings, inferred::add)).isEqualTo(10);
        assertThat(inferred).isEmpty();
        // 単位の無い「60」は 60 ヶ月（5 年）とみなすが、推定として知らせる
        assertThat(ResumeGridParser.experienceYears("60", warnings, inferred::add)).isEqualTo(5);
        assertThat(inferred).anyMatch(m -> m.contains("月数"));
        // 単位の無い「24」は年数とみなすが、24 ヶ月の可能性を推定として知らせる
        inferred.clear();
        assertThat(ResumeGridParser.experienceYears("24", warnings, inferred::add)).isEqualTo(24);
        assertThat(inferred).anyMatch(m -> m.contains("年数") && m.contains("月数"));
        // 小さい数と小数は年数として無理が無いので印を付けない
        inferred.clear();
        assertThat(ResumeGridParser.experienceYears("5", warnings, inferred::add)).isEqualTo(5);
        assertThat(ResumeGridParser.experienceYears("13.5", warnings, inferred::add)).isEqualTo(13);
        assertThat(inferred).isEmpty();
    }

    @Test
    void 日付や版番号の形の数値で例外にならず読めなかった値になる() throws Exception {
        List<String> warnings = new ArrayList<>();
        assertThat(ResumeGridParser.experienceYears("2015.4.1", warnings, m -> { })).isNull();
        assertThat(ResumeGridParser.experienceYears("60.5.0", warnings, m -> { })).isNull();
        assertThat(ResumeGridParser.price("60.5.0万円", warnings)).isNull();
        assertThat(ResumeGridParser.price("600,000円", warnings)).isEqualByComparingTo("600000");
        assertThat(ResumeGridParser.price("60.5万円", warnings)).isEqualByComparingTo("605000");

        SheetFixture f = new SheetFixture();
        f.row(0, "氏名", "架空 五郎");
        f.row(1, "経験年数", "2015.4.1", "希望単価", "60.5.0万円");
        EngineerPart e = parser.parse(f.grid(), skills).getEngineer();
        assertThat(e.getExperienceYears()).isNull();
        assertThat(e.getExpectedUnitPrice()).isNull();
        assertThat(note(e.getNotes(), "experienceYears")).get()
                .extracting(FieldNote::getStatus).isEqualTo(FieldNote.UNREAD);
        assertThat(note(e.getNotes(), "expectedUnitPrice")).get()
                .extracting(FieldNote::getStatus).isEqualTo(FieldNote.UNREAD);
    }

    @Test
    void 日の無い生年月日と即日の稼働可能日に推定の印を付ける() throws Exception {
        SheetFixture f = new SheetFixture();
        f.row(0, "氏名", "架空 六郎");
        f.row(1, "生年月日", "1988年7月", "稼働可能日", "即日");
        EngineerPart e = parser.parse(f.grid(), skills).getEngineer();

        assertThat(e.getBirthDate()).isEqualTo(LocalDate.of(1988, 7, 1));
        assertThat(note(e.getNotes(), "birthDate")).get()
                .satisfies(n -> {
                    assertThat(n.getStatus()).isEqualTo(FieldNote.INFERRED);
                    assertThat(n.needsConfirmation()).isFalse();
                });
        assertThat(e.getAvailableDate()).isEqualTo(TODAY);
        assertThat(note(e.getNotes(), "availableDate")).get()
                .satisfies(n -> {
                    assertThat(n.getStatus()).isEqualTo(FieldNote.INFERRED);
                    assertThat(n.getRaw()).isEqualTo("即日");
                    assertThat(n.needsConfirmation()).isFalse();
                });
    }

    @Test
    void 別名と版番号で寄せたスキル名に印を付ける() throws Exception {
        SheetFixture f = new SheetFixture();
        f.row(0, "氏名", "架空 七郎");
        f.row(1, "【凡例】◎：指導できる　○：独力で作業できる　△：指導を受けながら作業できる");
        f.row(2, "言語", "Bash", "Java17", "JDK");
        f.row(3, "レベル", "○", "○", "○");
        List<SkillPart> parsed = parser.parse(f.grid(), skills).getSkills();

        SkillPart shell = parsed.stream().filter(x -> "Shell".equals(x.getName())).findFirst().orElseThrow();
        assertThat(note(shell.getNotes(), "name")).get()
                .satisfies(n -> {
                    assertThat(n.getStatus()).isEqualTo(FieldNote.CORRECTED);
                    assertThat(n.getRaw()).isEqualTo("Bash");
                });
        SkillPart java = parsed.stream().filter(x -> "Java".equals(x.getName())).findFirst().orElseThrow();
        assertThat(java.getNotes()).filteredOn(n -> "name".equals(n.getField()))
                .extracting(FieldNote::getRaw).containsExactlyInAnyOrder("Java17", "JDK");
    }

    @Test
    void 年月書式の生年月日セルは推定の印が付き経歴の終了月は月末になる() throws Exception {
        SheetFixture f = new SheetFixture();
        f.row(0, "氏名", "架空 七郎");
        // 表示は「1988年7月」。値の日（15 日）は表示されていないので黙って使わない
        f.row(1, "生年月日", LocalDate.of(1988, 7, 15));
        org.apache.poi.ss.usermodel.CellStyle ym = f.workbook().createCellStyle();
        ym.setDataFormat(f.workbook().getCreationHelper().createDataFormat()
                .getFormat("yyyy\"年\"m\"月\""));
        f.sheet().getRow(1).getCell(1).setCellStyle(ym);
        f.row(3, "参画期間", null, "プロジェクト名");
        f.row(4, "開始", "終了");
        f.row(5, LocalDate.of(2020, 4, 1), LocalDate.of(2021, 3, 15), "受発注システム開発");
        f.merge(3, 0, 3, 1);
        f.sheet().getRow(5).getCell(1).setCellStyle(ym);

        ParsedResumeDto dto = parser.parse(f.grid(), skills);
        EngineerPart e = dto.getEngineer();

        assertThat(e.getBirthDate()).isEqualTo(LocalDate.of(1988, 7, 1));
        assertThat(note(e.getNotes(), "birthDate")).get()
                .satisfies(n -> {
                    assertThat(n.getStatus()).isEqualTo(FieldNote.INFERRED);
                    assertThat(n.needsConfirmation()).isFalse();
                });
        assertThat(dto.getCareers()).hasSize(1);
        assertThat(dto.getCareers().get(0).getPeriodFrom()).isEqualTo(LocalDate.of(2020, 4, 1));
        // 終了は年月までしか書かれていないので月末（15 日でも 1 日でもない）
        assertThat(dto.getCareers().get(0).getPeriodTo()).isEqualTo(LocalDate.of(2021, 3, 31));
    }

    @Test
    void 年だけの書式の生年月日セルは月日を補わず未読取になる() throws Exception {
        SheetFixture f = new SheetFixture();
        f.row(0, "氏名", "架空 八郎");
        // 表示は「1988」。値の月日（7 月 15 日）は表示されていないので黙って使わない
        f.row(1, "生年月日", LocalDate.of(1988, 7, 15));
        org.apache.poi.ss.usermodel.CellStyle yearOnly = f.workbook().createCellStyle();
        yearOnly.setDataFormat(f.workbook().getCreationHelper().createDataFormat().getFormat("yyyy"));
        f.sheet().getRow(1).getCell(1).setCellStyle(yearOnly);

        ParsedResumeDto dto = parser.parse(f.grid(), skills);
        EngineerPart e = dto.getEngineer();

        assertThat(e.getBirthDate()).isNull();
        assertThat(note(e.getNotes(), "birthDate")).get()
                .satisfies(n -> assertThat(n.getStatus()).isEqualTo(FieldNote.UNREAD));
    }
}
