package com.ses.service.resume.parse;

import com.ses.dto.resume.ParsedResumeDto;
import com.ses.dto.resume.ParsedResumeDto.CareerPart;
import com.ses.dto.resume.ParsedResumeDto.SkillPart;
import org.junit.jupiter.api.BeforeEach;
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
 * 実際のスキルシートで見つかった版式を、架空の人物・案件で再現したテスト。
 * 値はすべて合成で、実在の氏名・生年月日・案件は含まない。
 */
class ResumeLayoutVariantsTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 1);

    private ResumeGridParser parser;
    private final SkillNameNormalizer skills = SkillNameNormalizer.defaultInstance();

    @BeforeEach
    void setUp() {
        parser = new ResumeGridParser(new StationDictionary());
        parser.setClock(Clock.fixed(TODAY.atStartOfDay(ZoneId.of("Asia/Tokyo")).toInstant(), ZoneId.of("Asia/Tokyo")));
    }

    @Test
    void ラベルが上の行で値が下の行にある基本情報を読む() throws Exception {
        SheetFixture f = new SheetFixture();
        f.row(0, "技術者経歴書");
        f.row(1, "フリガナ", "ヤマダ タロウ", "性別", "出生年月", "年齢", "国籍", "在日年数", "実務年数");
        f.row(2, "氏名", "山田 太郎", "男", LocalDate.of(1992, 3, 15), "34 歳", "中国", "3.5 年", "7 年");
        f.row(3, "最寄駅", "西葛西");
        f.row(4, "日本語", null, "日本語能力試験1級");
        f.row(5, "稼動可能日", null, null, null, null, null, null, null, null, null, null, LocalDate.of(2027, 1, 1));

        ParsedResumeDto.EngineerPart e = parser.parse(f.grid(), skills).getEngineer();

        assertThat(e.getFullName()).isEqualTo("山田 太郎");
        assertThat(e.getFullNameKana()).isEqualTo("ヤマダ タロウ");
        assertThat(e.getGender()).isEqualTo("男性");
        assertThat(e.getBirthDate()).isEqualTo(LocalDate.of(1992, 3, 15));
        assertThat(e.getNationality()).isEqualTo("中国");
        // 隣の「在日年数」ではなく「実務年数」の値
        assertThat(e.getExperienceYears()).isEqualTo(7);
        assertThat(e.getNearestStation()).isEqualTo("西葛西");
        assertThat(e.getJapaneseLevel()).isEqualTo("ビジネスレベル");
        // 値がラベルから離れた列にある
        assertThat(e.getAvailableDate()).isEqualTo(LocalDate.of(2027, 1, 1));
    }

    @Test
    void 表の下の英字の凡例と語学表を見分ける() throws Exception {
        SheetFixture f = new SheetFixture();
        f.row(0, "語学能力", null, "日本語", "英語");
        f.row(1, "読み", null, "B", "C");
        f.row(2, "スキルレベル", "A", "ネイティブ", "B", "ビジネス", "C", "業務上可", "D", "やや難し");
        f.row(3, "OS", null, "DB", null, "言語");
        f.row(4, "Windows", "B", "Oracle", "A", "C", "D");
        f.row(5, "Linux", null, "MySQL", "B", "Java", "A");
        f.row(6, "スキルレベル", "A", "熟練", "B", "経験がある", "C", "実践出来る", "D", "基本知識のみ");

        Map<String, SkillPart> byName = byName(parser.parse(f.grid(), skills).getSkills());

        assertThat(byName.get("Java").getProficiency()).isEqualTo("上級");
        assertThat(byName.get("Oracle").getProficiency()).isEqualTo("上級");
        assertThat(byName.get("Windows").getProficiency()).isEqualTo("中級");
        // 「C | D」の C は言語名、D は習熟度
        assertThat(byName.get("C").getProficiency()).isEqualTo("初級");
        assertThat(byName).doesNotContainKeys("Linux", "日本語", "英語");
    }

    @Test
    void 読点区切りの凡例を読む() throws Exception {
        SheetFixture f = new SheetFixture();
        f.row(0, "A、精通している　B、実務経験あり　C、基礎知識あり");
        f.row(1, "言語", "Python", "A", "Ruby", "C");

        Map<String, SkillPart> byName = byName(parser.parse(f.grid(), skills).getSkills());

        assertThat(byName.get("Python").getProficiency()).isEqualTo("上級");
        assertThat(byName.get("Ruby").getProficiency()).isEqualTo("初級");
    }

    @Test
    void 名前の行と記号の行が交互に並ぶ表で左の分類名を名前にしない() throws Exception {
        SheetFixture f = new SheetFixture();
        f.row(0, "◎：業務経験1年以上　○：業務経験あり　△：知識あり");
        f.row(1, null, "Windows", "Linux", "Unix");
        f.row(2, "OS", "◎", null, "○");
        f.row(3, null, "Spring", "Django");
        f.row(4, "フレームワーク", "○", "△");

        Map<String, SkillPart> byName = byName(parser.parse(f.grid(), skills).getSkills());

        assertThat(byName.get("Windows").getProficiency()).isEqualTo("中級");
        assertThat(byName.get("Unix").getProficiency()).isEqualTo("初級");
        assertThat(byName.get("Spring").getProficiency()).isEqualTo("初級");
        assertThat(byName).containsKey("Django");
        assertThat(byName).doesNotContainKeys("Linux", "OS", "フレームワーク");
    }

    @Test
    void 見出しの無い列にまたがる期間とラベル付きの案件名を読む() throws Exception {
        SheetFixture f = new SheetFixture();
        f.row(0, "No", "期間", null, null, "プロジェクト名その他", null, null, null, "役割", "単体試験", "結合試験");
        f.row(1, 1, "2024/12/1", "-", "2025/7/31", "システム名", "受発注システム", "業種", "卸売業", "PG", "○", "○");
        f.row(2, null, null, null, null, "·規模　6人\n画面の製造と単体試験を担当");
        f.row(3, 2, "2023/5～2023/12", null, null, "職務", "社内ヘルプデスク", "業種", "製造業", "OP");
        f.row(4, null, null, null, null, "アカウント管理");
        f.merge(1, 0, 2, 0).merge(3, 0, 4, 0);

        List<CareerPart> careers = parser.parse(f.grid(), skills).getCareers();

        assertThat(careers).hasSize(2);
        CareerPart first = careers.get(0);
        assertThat(first.getPeriodFrom()).isEqualTo(LocalDate.of(2024, 12, 1));
        assertThat(first.getPeriodTo()).isEqualTo(LocalDate.of(2025, 7, 31));
        assertThat(first.getProjectName()).isEqualTo("受発注システム");
        assertThat(first.getClientIndustry()).isEqualTo("卸売業");
        assertThat(first.getTeamSize()).isEqualTo(6);
        assertThat(first.getRole()).isEqualTo("PG");
        assertThat(careers.get(1).getProjectName()).isEqualTo("社内ヘルプデスク");
    }

    private static Map<String, SkillPart> byName(List<SkillPart> skills) {
        return skills.stream().collect(Collectors.toMap(SkillPart::getName, Function.identity()));
    }
}
