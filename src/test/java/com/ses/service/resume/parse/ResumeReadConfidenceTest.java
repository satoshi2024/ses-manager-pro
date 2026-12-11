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
                .extracting(FieldNote::getStatus).isEqualTo(FieldNote.INFERRED);
        assertThat(e.getExperienceYears()).isEqualTo(11);
        assertThat(note(e.getNotes(), "experienceYears")).get()
                .extracting(FieldNote::getStatus).isEqualTo(FieldNote.INFERRED);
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
                });
        // 凡例が無いので ○/△ の意味は一般的な読み方で推定している
        assertThat(note(struts.getNotes(), "proficiency")).get()
                .extracting(FieldNote::getStatus).isEqualTo(FieldNote.INFERRED);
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
}
