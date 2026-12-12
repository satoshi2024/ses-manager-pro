package com.ses.service.resume.parse;

import com.ses.dto.resume.ParsedResumeDto;
import com.ses.dto.resume.ParsedResumeDto.CareerPart;
import com.ses.dto.resume.ParsedResumeDto.EngineerPart;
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
 * 自作した合成スキルシート（よくある SES 向けの書き方を真似た 12 種類の版式）で見つかった読み違いの再発防止。
 * 実在の人物・案件・テンプレートの内容は含まない。
 */
class ResumeLayoutRobustnessTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 1);

    private ResumeGridParser parser;
    private final SkillNameNormalizer skills = SkillNameNormalizer.defaultInstance();

    @BeforeEach
    void setUp() {
        parser = new ResumeGridParser(new StationDictionary());
        parser.setClock(Clock.fixed(TODAY.atStartOfDay(ZoneId.of("Asia/Tokyo")).toInstant(), ZoneId.of("Asia/Tokyo")));
    }

    private static Map<String, SkillPart> byName(List<SkillPart> list) {
        return list.stream().collect(Collectors.toMap(SkillPart::getName, Function.identity()));
    }

    @Test
    void 項目名と値が交互に並ぶ行は見出し行と読まず右隣の値を取る() throws Exception {
        SheetFixture f = new SheetFixture();
        f.row(0, "フリガナ", "カクウ タロウ", "性別", "男", "生年月日", "1988年7月14日");
        f.row(1, "氏名", "架空 太郎", "最寄駅", "JR山手線 渋谷駅");
        f.row(2, "経験年数", "12年", "稼働可能日", "2027年1月1日");
        EngineerPart e = parser.parse(f.grid(), skills).getEngineer();

        assertThat(e.getFullNameKana()).isEqualTo("カクウ タロウ");
        assertThat(e.getBirthDate()).isEqualTo(LocalDate.of(1988, 7, 14));
        // 下の行の値（駅名）を生年月日として読まない
        assertThat(e.getNearestStation()).isEqualTo("渋谷");
        assertThat(e.getExperienceYears()).isEqualTo(12);
    }

    @Test
    void ひらがなの読み欄とローマ字の頭文字を含むカナを読む() throws Exception {
        SheetFixture f = new SheetFixture();
        f.row(0, "名前", "見本 八郎", "よみがな", "みほん はちろう");
        assertThat(parser.parse(f.grid(), skills).getEngineer().getFullNameKana()).isEqualTo("みほん はちろう");

        SheetFixture g = new SheetFixture();
        g.row(0, "氏名", "李 M", "フリガナ", "リ M");
        assertThat(parser.parse(g.grid(), skills).getEngineer().getFullNameKana()).isEqualTo("リ M");
    }

    @Test
    void 経験年数の欄が読めないときは経歴から数えた年数で埋めない() throws Exception {
        SheetFixture f = new SheetFixture();
        f.row(0, "氏名", "見本 一郎");
        f.row(1, "経験年数", "多数");
        f.row(3, "No", "期間", "業務内容", "使用技術");
        f.row(4, 1, "2015/4～2026/11", "受発注システム開発", "Java");
        EngineerPart e = parser.parse(f.grid(), skills).getEngineer();

        assertThat(e.getExperienceYears()).isNull();
    }

    @Test
    void 斜線を含む技術名を分けない() throws Exception {
        SheetFixture f = new SheetFixture();
        f.row(0, "氏名", "見本 二郎");
        f.row(2, "No", "期間", "業務内容", "使用技術");
        f.row(3, 1, "2015/04～2021/03", "【与信システム保守】夜間バッチの改修", "COBOL/PL/SQL");
        CareerPart c = parser.parse(f.grid(), skills).getCareers().get(0);

        assertThat(c.getTechStack()).isEqualTo("COBOL, PL/SQL");
    }

    @Test
    void 役割と人数が一つの欄にあれば両方を取る() throws Exception {
        SheetFixture f = new SheetFixture();
        f.row(0, "名前", "見本 三郎");
        f.row(2, "期間", "業種", "案件名", "作業内容", "環境", "役割・人数");
        f.row(3, "2021.04-2023.06", "製造業", "部品メーカー 受発注システム", "要件定義から導入まで担当", "Java, Oracle", "PM / 10名");
        CareerPart c = parser.parse(f.grid(), skills).getCareers().get(0);

        assertThat(c.getRole()).isEqualTo("PM");
        assertThat(c.getTeamSize()).isEqualTo(10);
    }

    @Test
    void 案件見出しに期間と案件名が並ぶブロックと体制の節を読む() throws Exception {
        SheetFixture f = new SheetFixture();
        f.row(0, "氏名", "見本 四郎");
        f.row(2, "■案件1　2022年1月～現在　EC事業者 注文基盤のマイクロサービス化");
        f.row(3, "【概要】\n注文処理をサービスごとに分割\n【担当工程】\n基本設計、製造\n【環境】\nGo, Kubernetes\n【体制】\n15名（PL）");
        f.row(5, "■案件2　2018年4月～2021年12月　旅行会社 予約サイト運用");
        f.row(6, "【概要】\n予約サイトの機能追加\n【環境】\nPHP, MySQL\n【体制】\n5名（SE）");
        List<CareerPart> careers = parser.parse(f.grid(), skills).getCareers();

        assertThat(careers).hasSize(2);
        assertThat(careers.get(0).getProjectName()).isEqualTo("EC事業者 注文基盤のマイクロサービス化");
        assertThat(careers.get(0).getPeriodFrom()).isEqualTo(LocalDate.of(2022, 1, 1));
        assertThat(careers.get(0).getRole()).isEqualTo("PL");
        assertThat(careers.get(0).getTeamSize()).isEqualTo(15);
        assertThat(careers.get(1).getPeriodTo()).isEqualTo(LocalDate.of(2021, 12, 31));
        assertThat(careers.get(1).getRole()).isEqualTo("SE");
    }

    @Test
    void 経験年数だけのスキル一覧は年数を取りレベルは入れない() throws Exception {
        SheetFixture f = new SheetFixture();
        f.row(0, "氏名", "見本 五郎");
        f.row(2, "スキル", "経験年数");
        f.row(3, "Go", "3年");
        f.row(4, "MySQL", "6年");
        Map<String, SkillPart> s = byName(parser.parse(f.grid(), skills).getSkills());

        assertThat(s).containsKeys("Go", "MySQL");
        assertThat(s.get("MySQL").getExperienceYears()).isEqualTo(6);
        assertThat(s.get("MySQL").getProficiency()).isNull();
    }

    @Test
    void 経歴表の下の別の表の行を経歴にしない() throws Exception {
        SheetFixture f = new SheetFixture();
        f.row(0, "氏名", "見本 六郎");
        f.row(2, "No", "期間", "業務内容", "使用技術");
        f.row(3, 1, "2019/10～2023/03", "【配送計画システム】バッチ開発", "Python");
        // 横に 2 ページへ分かれた PDF では、右側の列の見出しや基本情報の項目が No の欄に並ぶ
        f.row(4, "環境", "担当", "規模");
        f.row(5, "生年月日", "1988/07/14");
        List<CareerPart> careers = parser.parse(f.grid(), skills).getCareers();

        assertThat(careers).hasSize(1);
        assertThat(careers.get(0).getPeriodTo()).isEqualTo(LocalDate.of(2023, 3, 31));
    }

    @Test
    void 同じNoで年月の無い行は前の経歴の続きとし年月のある行は別の経歴とする() throws Exception {
        SheetFixture f = new SheetFixture();
        f.row(0, "氏名", "見本 七郎");
        f.row(2, "No", "期間", "業務内容", "使用技術");
        f.row(3, 1, "2023/12～2025/02", "【比較サイト開発】フォーム開発", "Java");
        f.row(4, 1, "2023/07～2023/11", "【データ移行】移行ツール作成", "Java");
        f.row(5, 2, "2014/04", "【融資稟議システム保守】画面改修", "Java");
        // ページ区切りで分かれた行の続き：No のセルだけ次のページにも描かれ、終了年月は次の行にある
        f.row(6, 2, null, null, null);
        f.row(7, null, "2019/09");
        List<CareerPart> careers = parser.parse(f.grid(), skills).getCareers();

        assertThat(careers).hasSize(3);
        assertThat(careers.get(1).getPeriodFrom()).isEqualTo(LocalDate.of(2023, 7, 1));
        assertThat(careers.get(2).getPeriodFrom()).isEqualTo(LocalDate.of(2014, 4, 1));
        assertThat(careers.get(2).getPeriodTo()).isEqualTo(LocalDate.of(2019, 9, 30));
    }

    @Test
    void ページ区切りで二重に描かれたセルの文字は一回分にする() {
        assertThat(PdfGridReader.dropPageRepeat("画面改修\n障害対応\n画面改修\n障害対応")).isEqualTo("画面改修\n障害対応");
        assertThat(PdfGridReader.dropPageRepeat("PG\nPG")).isEqualTo("PG");
        assertThat(PdfGridReader.dropPageRepeat("Java\nOracle")).isEqualTo("Java\nOracle");
        assertThat(PdfGridReader.dropPageRepeat("A\nB\nA")).isEqualTo("A\nB\nA");
    }
}
