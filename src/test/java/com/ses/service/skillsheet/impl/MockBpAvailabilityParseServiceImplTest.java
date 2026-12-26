package com.ses.service.skillsheet.impl;

import com.ses.dto.bpavailability.ParsedBpAvailabilityDto;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MockBpAvailabilityParseServiceImplTest {

    private final MockBpAvailabilityParseServiceImpl parser = new MockBpAvailabilityParseServiceImpl();

    @Test
    void parse_extractsSkills() {
        String text = "JavaとSpring Bootの経験があります。";
        ParsedBpAvailabilityDto dto = parser.parse(text);

        assertNotNull(dto);
        assertNotNull(dto.getAvailability());
        assertTrue(dto.getAvailability().getSkills().contains("Java"));
        assertTrue(dto.getAvailability().getSkills().contains("Spring Boot"));
    }

    /** #1190: AI 無効時に作り物の値（M.M・モックBP株式会社・70万円・5年）を入れない。 */
    @Test
    void parse_原文の値だけを入れて作り物を入れない() {
        ParsedBpAvailabilityDto dto = parser.parse(
                "イニシャル K.S、Java 6年・Spring 4年、580,000円/月、2027年1月10日から稼働可");

        assertEquals("K.S", dto.getAvailability().getInitialName());
        assertNull(dto.getAvailability().getBpCompany());
        assertEquals(580_000L, dto.getAvailability().getUnitPrice());
        assertEquals(6, dto.getAvailability().getExperienceYears());
        assertEquals("2027-01-10", dto.getAvailability().getAvailableFrom());
        assertNull(dto.getAvailability().getRemarks());
        assertTrue(dto.getWarnings().stream().anyMatch(w -> w.contains("自動解析なし（手入力）")));
    }

    @Test
    void parse_読み取れない項目は空欄にする() {
        ParsedBpAvailabilityDto dto = parser.parse("空き状況のお知らせです。よろしくお願いいたします。");

        assertNull(dto.getAvailability().getInitialName());
        assertNull(dto.getAvailability().getBpCompany());
        assertNull(dto.getAvailability().getUnitPrice());
        assertNull(dto.getAvailability().getExperienceYears());
        assertNull(dto.getAvailability().getAvailableFrom());
        assertTrue(dto.getAvailability().getSkills().isEmpty());
    }

    @Test
    void parse_即日は日付を作らず空欄と警告にする() {
        ParsedBpAvailabilityDto dto = parser.parse("H.N：COBOL 12年、600,000円/月、即日");

        assertEquals("H.N", dto.getAvailability().getInitialName());
        assertEquals(600_000L, dto.getAvailability().getUnitPrice());
        assertEquals(12, dto.getAvailability().getExperienceYears());
        assertNull(dto.getAvailability().getAvailableFrom());
        assertTrue(dto.getAvailability().getSkills().contains("COBOL"));
        assertTrue(dto.getWarnings().stream().anyMatch(w -> w.contains("即日")));
    }

    /** #1186: 複数名メールは人数分に分け、各候補に他人の値が混ざらない。 */
    @Test
    void splitPersons_複数名を人数分に分ける() {
        String text = "①M.T：AWS 5年、720,000円/月、2027年2月1日から\n"
                + "②H.N：COBOL 12年、600,000円/月、即日";
        List<String> segments = BpAvailabilityTextSupport.splitPersons(text);

        assertEquals(2, segments.size());
        ParsedBpAvailabilityDto first = parser.parse(segments.get(0));
        assertEquals("M.T", first.getAvailability().getInitialName());
        assertEquals(720_000L, first.getAvailability().getUnitPrice());
        assertEquals("2027-02-01", first.getAvailability().getAvailableFrom());
        assertTrue(first.getAvailability().getSkills().contains("AWS"));
        assertFalse(first.getAvailability().getSkills().contains("COBOL"));

        ParsedBpAvailabilityDto second = parser.parse(segments.get(1));
        assertEquals("H.N", second.getAvailability().getInitialName());
        assertEquals(600_000L, second.getAvailability().getUnitPrice());
        assertTrue(second.getAvailability().getSkills().contains("COBOL"));
        assertFalse(second.getAvailability().getSkills().contains("AWS"));
    }

    @Test
    void splitPersons_1人分は分けない() {
        assertTrue(BpAvailabilityTextSupport.splitPersons(
                "イニシャル K.S、Java 6年、580,000円/月、2027年1月10日から稼働可").isEmpty());
    }

    /** #1186: 警告文の内部用語を日本語にし、原文に無いイニシャルへの言及は落とす。 */
    @Test
    void sanitizeWarnings_内部用語を除去する() {
        List<String> sanitized = BpAvailabilityTextSupport.sanitizeWarnings(List.of(
                "複数名の要員が含まれています。スキーマは単一のavailabilityを想定しているため、1人分に統合できません。",
                "単価は複数人分あり、単一のunitPriceに統合できません。",
                "HP.Nのイニシャルは確認できません。"),
                "①M.T：AWS 5年\n②H.N：COBOL 12年");

        assertEquals(2, sanitized.size());
        assertTrue(sanitized.stream().noneMatch(w -> w.contains("availability")
                || w.contains("unitPrice") || w.contains("スキーマ") || w.contains("HP.N")));
        assertTrue(BpAvailabilityTextSupport.indicatesMultiplePersons(sanitized));
    }

    /** #1447: 【要員N】イニシャル：形式のブロックも人数分に分け、1人目が前置きに混ざらない。 */
    @Test
    void splitPersons_見出し付きラベルブロックを人数分に分ける() {
        String text = "お世話になっております。\n"
                + "【要員1】イニシャル：A.Z\nJava 5年、単価70万円、即日\n"
                + "【要員2】イニシャル：B.Y\nCOBOL 9年、単価60万円、即日\n"
                + "【要員3】イニシャル：C.X\nAWS 3年、単価80万円、即日";
        List<String> segments = BpAvailabilityTextSupport.splitPersons(text);

        assertEquals(3, segments.size());
        assertEquals("A.Z", parser.parse(segments.get(0)).getAvailability().getInitialName());
        assertEquals("B.Y", parser.parse(segments.get(1)).getAvailability().getInitialName());
        assertEquals("C.X", parser.parse(segments.get(2)).getAvailability().getInitialName());
        assertFalse(segments.get(1).contains("A.Z"));
    }

    /** #1447: 番号付きでコロンの無いイニシャル見出しも分ける。 */
    @Test
    void splitPersons_番号付きイニシャル見出しを分ける() {
        List<String> segments = BpAvailabilityTextSupport.splitPersons(
                "1. A.Z Java 5年、70万円、即日\n2. B.Y COBOL 9年、60万円、即日");
        assertEquals(2, segments.size());
    }

    /** #1447: 1人分のイニシャル行＋氏名行は2人に分けない。担当者氏名も区切りにしない。 */
    @Test
    void splitPersons_1人分のラベル行は分けない() {
        assertTrue(BpAvailabilityTextSupport.splitPersons(
                "担当者氏名：営業 太郎\nイニシャル：K.S\n氏名：K.S\nJava 6年、単価58万円、即日").isEmpty());
    }

    /** 同じイニシャルの見出しが再掲されても同じ人として扱い、2人に分けない。 */
    @Test
    void splitPersons_同じイニシャルの再掲は分けない() {
        assertTrue(BpAvailabilityTextSupport.splitPersons(
                "氏名：A.B\nJava 5年、単価70万円、即日稼働可\n"
                        + "■名前：A.B\nAWS 3年、単価75万円、即日").isEmpty());
    }

    /** 署名の区切り線より後の氏名・稼働時間を要員の見出しにしない。 */
    @Test
    void splitPersons_署名は分けない() {
        assertTrue(BpAvailabilityTextSupport.splitPersons(
                "イニシャル：K.S\nJava 6年、単価58万円、即日稼働可\n"
                        + "よろしくお願いいたします。\n"
                        + "------------------------------\n"
                        + "株式会社サンプル\n氏名：山田太郎\n稼働時間：9:00～18:00").isEmpty());
        // 締めの挨拶や会社名が無く、区切り線だけの場合も署名として扱う。
        assertTrue(BpAvailabilityTextSupport.splitPersons(
                "氏名：K.S\nJava 6年、単価58万円、即日\n"
                        + "------------------------------\n"
                        + "氏名：山田太郎\n稼働時間：9:00～18:00").isEmpty());
    }

    /** 番号付きの経歴一覧は人の見出しとして分割しない。 */
    @Test
    void splitPersons_番号付き経歴は分けない() {
        assertTrue(BpAvailabilityTextSupport.splitPersons(
                "イニシャル：K.T\nJava 5年、単価70万円、即日稼働可\n経歴：\n"
                        + "1. K.T Java案件 稼働中\n"
                        + "2. K.T COBOL案件 稼働中\n"
                        + "3. K.T AWS案件 稼働中").isEmpty());
        assertTrue(BpAvailabilityTextSupport.splitPersons(
                "1. K.T Java案件 稼働中\n2. K.T COBOL案件 稼働中\n3. K.T AWS案件 稼働中")
                .isEmpty());
    }

    /** 区切り線で人を分ける形式と、単価が次行にある番号付き見出しは従来どおり分ける。 */
    @Test
    void splitPersons_区切り線で分けた複数名は分ける() {
        assertEquals(2, BpAvailabilityTextSupport.splitPersons(
                "イニシャル：A.Z\nJava 5年、単価70万円、即日\n"
                        + "------------------------------\n"
                        + "イニシャル：B.Y\nCOBOL 9年、単価60万円、即日").size());
        assertEquals(2, BpAvailabilityTextSupport.splitPersons(
                "1. A.Z Java案件対応可\n単価70万円、即日\n"
                        + "2. B.Y COBOL案件対応可\n単価60万円、即日").size());
    }

    /** 同じイニシャルでも、丸数字の番号が違い単価が続けば別の人として分ける。 */
    @Test
    void splitPersons_丸数字で同じイニシャルの別人を分ける() {
        List<String> segments = BpAvailabilityTextSupport.splitPersons(
                "①A.B：Java 5年、単価60万円、即日\n"
                        + "②C.D：AWS 3年、単価55万円、即日\n"
                        + "③A.B：COBOL 9年、単価70万円、即日");
        assertEquals(3, segments.size());
        assertFalse(segments.get(1).contains("COBOL"));
        assertFalse(segments.get(1).contains("70万円"));
        ParsedBpAvailabilityDto third = parser.parse(segments.get(2));
        assertEquals("A.B", third.getAvailability().getInitialName());
        assertEquals(700_000L, third.getAvailability().getUnitPrice());
        assertTrue(third.getAvailability().getSkills().contains("COBOL"));
    }

    /** 同じイニシャルでも、番号付き見出しで番号が違い単価が続けば分ける。 */
    @Test
    void splitPersons_番号付きで同じイニシャルの別人を分ける() {
        List<String> segments = BpAvailabilityTextSupport.splitPersons(
                "1. T.K Java 5年、単価60万円、即日\n"
                        + "2. T.K COBOL 9年、単価70万円、即日");
        assertEquals(2, segments.size());
        assertEquals(600_000L, parser.parse(segments.get(0)).getAvailability().getUnitPrice());
        assertEquals(700_000L, parser.parse(segments.get(1)).getAvailability().getUnitPrice());
        assertTrue(BpAvailabilityTextSupport.looksLikeMultiplePersons(
                "1. T.K Java 5年、単価60万円、即日\n2. T.K COBOL 9年、単価70万円、即日"));
    }

    /** 同じイニシャルでも、【要員N】の番号が違い単価が続けば分ける。 */
    @Test
    void splitPersons_要員番号で同じイニシャルの別人を分ける() {
        List<String> segments = BpAvailabilityTextSupport.splitPersons(
                "【要員1】イニシャル：T.K\nJava 5年、単価60万円、即日\n"
                        + "【要員2】イニシャル：T.K\nCOBOL 9年、単価70万円、即日");
        assertEquals(2, segments.size());
        assertFalse(segments.get(0).contains("COBOL"));
        assertEquals(700_000L, parser.parse(segments.get(1)).getAvailability().getUnitPrice());
    }

    /**
     * 区切り線の後の氏名＋単価は署名と区別できないため分割はしないが、
     * 1人目だけ黙って残さないよう複数名と推定して警告側に回す。
     */
    @Test
    void splitPersons_区切り線後の氏名は分割せず複数名と推定する() {
        String text = "氏名：田中太郎\nJava 5年、単価60万円、即日\n"
                + "------------------------------\n"
                + "氏名：佐藤花子\nCOBOL 9年、単価70万円、即日";
        assertTrue(BpAvailabilityTextSupport.splitPersons(text).isEmpty());
        assertTrue(BpAvailabilityTextSupport.looksLikeMultiplePersons(text));
        // 署名の氏名（単価・即日が続かない）や資本金の金額では警告しない。
        assertFalse(BpAvailabilityTextSupport.looksLikeMultiplePersons(
                "氏名：K.S\nJava 6年、単価58万円、即日\n"
                        + "------------------------------\n"
                        + "氏名：山田太郎\n稼働時間：9:00～18:00"));
        assertFalse(BpAvailabilityTextSupport.looksLikeMultiplePersons(
                "氏名：K.S\nJava 6年、単価58万円、即日\n"
                        + "------------------------------\n"
                        + "氏名：山田太郎\n資本金：1,000万円"));
    }

    /** 同じ列挙番号の再掲と、単価・即日の無い列挙見出しは別の人にしない。 */
    @Test
    void splitPersons_同じ番号の再掲は分けない() {
        assertTrue(BpAvailabilityTextSupport.splitPersons(
                "【要員1】イニシャル：A.B\nJava 5年、単価60万円、即日\n"
                        + "【要員1】名前：A.B\nAWS 3年、単価75万円、即日").isEmpty());
        assertTrue(BpAvailabilityTextSupport.splitPersons(
                "1. T.K Java 5年、単価60万円、即日\n"
                        + "2. T.K COBOL 9年").isEmpty());
        assertFalse(BpAvailabilityTextSupport.looksLikeMultiplePersons(
                "1. T.K Java 5年、単価60万円、即日\n2. T.K COBOL 9年"));
    }

    /**
     * 項目に番号を付けた1人分のメールは人の見出しとして分けない。
     * 「2. 年齢：30」「④単価：60万円」は項目行であり、別の人ではない。
     */
    @Test
    void splitPersons_番号付き項目の1人分は分けない() {
        assertTrue(BpAvailabilityTextSupport.splitPersons(
                "1. 氏名：T.K\n2. 年齢：30\n3. 単価：60万円\n4. 開始時期：即日").isEmpty());
        assertTrue(BpAvailabilityTextSupport.splitPersons(
                "1. 氏名：T.K\n2. 年齢：30\n3. スキル：Java\n4. 単価：60万円\n5. 開始時期：即日")
                .isEmpty());
        assertTrue(BpAvailabilityTextSupport.splitPersons(
                "①氏名：T.K\n②年齢：30歳\n③スキル：Java\n④単価：60万円\n⑤開始時期：4月")
                .isEmpty());
        assertFalse(BpAvailabilityTextSupport.looksLikeMultiplePersons(
                "1. 氏名：T.K\n2. 年齢：30\n3. スキル：Java\n4. 単価：60万円\n5. 開始時期：即日"));
        // 項目名が一覧に無い書き方（単金・稼動・入場可能日など）でも、
        // 氏名ラベルで始まる1人分の番号付き項目は分けない（#1447）。
        assertTrue(BpAvailabilityTextSupport.splitPersons(
                "1. 氏名：T.K\n2. 年齢：30\n3. スキル：Java\n4. 単金：60万円\n5. 稼動：即日")
                .isEmpty());
        assertTrue(BpAvailabilityTextSupport.splitPersons(
                "1. 氏名：T.K\n2. 年齢：30\n3. 性別：男性\n4. スキル：Java\n5. 単金：60万円\n"
                        + "6. 稼動開始：4月\n7. 最寄駅：新宿")
                .isEmpty());
        assertTrue(BpAvailabilityTextSupport.splitPersons(
                "1. 氏名：T.K\n2. 年齢：30\n3. スキル：Java\n4. 単価：60万円\n5. 入場可能日：即日")
                .isEmpty());
        assertFalse(BpAvailabilityTextSupport.looksLikeMultiplePersons(
                "1. 氏名：T.K\n2. 年齢：30\n3. スキル：Java\n4. 単金：60万円\n5. 稼動：即日"));
        // 1人ごとに「1. 氏名：」から始まる2人分は、項目行の扱いに巻き込まず分ける。
        assertEquals(2, BpAvailabilityTextSupport.splitPersons(
                "1. 氏名：T.K\n2. 単金：60万円\n3. 稼動：即日\n"
                        + "1. 氏名：S.A\n2. 単金：70万円\n3. 稼動：即日").size());
        // 「N人目の単価：」も項目行であり、人の見出しではない。
        assertTrue(BpAvailabilityTextSupport.splitPersons(
                "1人目の単価：60万円\n2人目の単価：70万円").isEmpty());
    }

    /**
     * 最初の見出しのラベルが氏名ラベルとして読めない書き方でも、本文に
     * 「2. 年齢：」のような番号＋項目名＋コロンの行があれば番号は項目に
     * 付いているとみなし、項目名が一覧に無い「単金」「稼動」の行で
     * 1人分を分けない（第8回レビュー低1）。
     */
    @Test
    void splitPersons_ラベルの書き方が違っても番号付き項目の1人分は分けない() {
        String items = "\n2. 年齢：30\n3. スキル：Java\n4. 単金：60万円\n5. 稼動：即日";
        assertTrue(BpAvailabilityTextSupport.splitPersons(
                "1. 氏名（イニシャル）：T.K" + items).isEmpty());
        assertTrue(BpAvailabilityTextSupport.splitPersons(
                "1. 要員名：T.K" + items).isEmpty());
        assertTrue(BpAvailabilityTextSupport.splitPersons(
                "1. 技術者：T.K" + items).isEmpty());
        assertTrue(BpAvailabilityTextSupport.splitPersons(
                "1. 氏名（年齢）：T.K" + items).isEmpty());
        // コロンの無い「氏名 T.K」でも分けない。
        assertTrue(BpAvailabilityTextSupport.splitPersons(
                "1. 氏名 T.K" + items).isEmpty());
        assertFalse(BpAvailabilityTextSupport.looksLikeMultiplePersons(
                "1. 氏名（イニシャル）：T.K" + items));
        // 1人ごとに同じ書き方で始まる2人分は、項目行の扱いに巻き込まず分ける。
        assertEquals(2, BpAvailabilityTextSupport.splitPersons(
                "1. 氏名（イニシャル）：T.K" + items
                        + "\n1. 氏名（イニシャル）：S.A"
                        + "\n2. 年齢：28\n3. スキル：AWS\n4. 単金：70万円\n5. 稼動：即日")
                .size());
    }

    /**
     * 1人目だけ氏名ラベルがある一覧では、その行と最初の見出しの行の
     * 両方に金額がある番号付きの行は項目行とみなさず、人数分に分ける
     * （第8回レビュー低2）。
     */
    @Test
    void splitPersons_1人目だけ氏名ラベルがある一覧は人数分に分ける() {
        List<String> segments = BpAvailabilityTextSupport.splitPersons(
                "①氏名：田中太郎 Java 60万円\n"
                        + "②佐藤：AWS 55万円\n"
                        + "③鈴木：PHP 50万円");
        assertEquals(3, segments.size());
        assertTrue(segments.get(0).contains("田中太郎"));
        assertTrue(segments.get(1).contains("佐藤"));
        assertFalse(segments.get(1).contains("鈴木"));
        assertTrue(segments.get(2).contains("鈴木"));
        // 金額が片方だけの番号付きの行は、従来どおり項目行として扱う。
        assertTrue(BpAvailabilityTextSupport.splitPersons(
                "①氏名：田中太郎 Java 60万円\n②稼動：即日").isEmpty());
    }

    /**
     * 区切り線の後の署名で「単価」という語だけがあっても複数名にしない。
     * 金額そのものがある場合だけ複数名と推定する（真の複数名の例は
     * {@link #splitPersons_区切り線後の氏名は分割せず複数名と推定する}）。
     */
    @Test
    void looksLikeMultiplePersons_署名の単価の語だけでは複数名にしない() {
        assertFalse(BpAvailabilityTextSupport.looksLikeMultiplePersons(
                "氏名：田中太郎\nJava 5年、単価60万円、即日\n"
                        + "------------------------------\n"
                        + "氏名：山田太郎\n単価のご相談はお気軽にご連絡ください"));
        assertFalse(BpAvailabilityTextSupport.looksLikeMultiplePersons(
                "氏名：田中太郎\nJava 5年、単価60万円、即日\n"
                        + "------------------------------\n"
                        + "氏名：山田太郎\n単価：70"));
    }

    /** 【要員①】【1人目】【要員A】の番号でも、同じイニシャルの別人を分ける。 */
    @Test
    void splitPersons_括弧内の番号で同じイニシャルの別人を分ける() {
        assertEquals(2, BpAvailabilityTextSupport.splitPersons(
                "【要員①】イニシャル：T.K\nJava 5年、単価60万円、即日\n"
                        + "【要員②】イニシャル：T.K\nCOBOL 9年、単価70万円、即日").size());
        assertEquals(2, BpAvailabilityTextSupport.splitPersons(
                "【1人目】氏名：田中太郎、単価60万円、即日\n"
                        + "【2人目】氏名：田中太郎、単価70万円、即日").size());
        assertEquals(2, BpAvailabilityTextSupport.splitPersons(
                "【要員A】T.K：Java 5年、単価60万円、即日\n"
                        + "【要員B】T.K：COBOL 9年、単価70万円、即日").size());
    }

    /** 単価も即日も無くても、開始月がそれぞれにあれば列挙された別人を分ける。 */
    @Test
    void splitPersons_開始月だけでも同じイニシャルの別人を分ける() {
        String text = "①T.K：Java、4月から\n②T.K：COBOL、5月から";
        assertEquals(2, BpAvailabilityTextSupport.splitPersons(text).size());
        assertTrue(BpAvailabilityTextSupport.looksLikeMultiplePersons(text));
        // 番号付き見出しでも、開始月（4月から・5月から）だけの別人は2人に分ける。
        String numbered = "1. T.K Java、4月から\n2. T.K COBOL、5月から";
        assertEquals(2, BpAvailabilityTextSupport.splitPersons(numbered).size());
        assertTrue(BpAvailabilityTextSupport.looksLikeMultiplePersons(numbered));
    }

    /**
     * 経歴の年月（2020年4月・2020/4月）は開始月の裏付けにしない。
     * 本人のイニシャル付き経歴が番号で並ぶ1人分を複数名にしない。
     */
    @Test
    void splitPersons_経歴の年月は開始月の裏付けにしない() {
        String text = "1. T.K 2020年4月 Java開発\n2. T.K 2021年5月 AWS構築";
        assertTrue(BpAvailabilityTextSupport.splitPersons(text).isEmpty());
        assertFalse(BpAvailabilityTextSupport.looksLikeMultiplePersons(text));
        assertTrue(BpAvailabilityTextSupport.splitPersons(
                "1. T.K 2020/4月 Java開発\n2. T.K 2021/5月 AWS構築").isEmpty());
        assertFalse(BpAvailabilityTextSupport.looksLikeMultiplePersons(
                "1. T.K 2020/4月 Java開発\n2. T.K 2021/5月 AWS構築"));
        // 2桁月・全角数字でも、年の後の月だけが一致することはない。
        assertTrue(BpAvailabilityTextSupport.splitPersons(
                "1. T.K 2020年12月 Java開発\n2. T.K 2021年11月 AWS構築").isEmpty());
        assertTrue(BpAvailabilityTextSupport.splitPersons(
                "1. T.K ２０２０年４月 Java開発\n2. T.K ２０２１年５月 AWS構築").isEmpty());
    }

    /**
     * 単価も時期も無い一覧でも、イニシャルの違う人は1人にまとめない（#1447）。
     * 近い見出しの合併判定が、開始時期の書き方によらず別人を見落とさないこと。
     */
    @Test
    void splitPersons_単価も時期も無い一覧でイニシャルの違う人を分ける() {
        assertEquals(3, BpAvailabilityTextSupport.splitPersons(
                "①T.K：Java 5年\n②M.S：COBOL 9年\n③A.B：PHP 3年").size());
        assertEquals(2, BpAvailabilityTextSupport.splitPersons(
                "①T.K：Java、4/1から\n②M.S：COBOL、5/1から").size());
        assertEquals(2, BpAvailabilityTextSupport.splitPersons(
                "①T.K：Java、2027年4月から\n②M.S：COBOL、2027年5月から").size());
    }

    /**
     * 年付きの開始月でも、直後に「から・より・開始・以降」が続けば
     * 開始時期の裏付けとし、同じイニシャルの別人を分ける
     * （第8回レビュー低2。経歴の年月は上のテストのとおり裏付けにしない）。
     */
    @Test
    void splitPersons_年付き開始月でも同じイニシャルの別人を分ける() {
        String text = "①T.K：Java、2027年4月から\n②T.K：COBOL、2027年5月から";
        assertEquals(2, BpAvailabilityTextSupport.splitPersons(text).size());
        assertTrue(BpAvailabilityTextSupport.looksLikeMultiplePersons(text));
        assertEquals(2, BpAvailabilityTextSupport.splitPersons(
                "①T.K：Java、2027年4月より\n②T.K：COBOL、2027年5月より").size());
        assertEquals(2, BpAvailabilityTextSupport.splitPersons(
                "①T.K：Java、2027年4月開始\n②T.K：COBOL、2027年5月開始").size());
        assertEquals(2, BpAvailabilityTextSupport.splitPersons(
                "①T.K：Java、2027年4月以降\n②T.K：COBOL、2027年5月以降").size());
        // 全角数字の年月でも同じ。
        assertEquals(2, BpAvailabilityTextSupport.splitPersons(
                "①T.K：Java、２０２７年４月から\n②T.K：COBOL、２０２７年５月から").size());
    }

    /**
     * 裏付けの走査上限（見出しから200行）の境界。同じイニシャルの別人は、
     * 単価が見出しの近くにあれば分け、200行より後にある場合は分けない
     * （病的な長文で解析が二乗にならないための上限）。
     */
    @Test
    void splitPersons_裏付け走査の上限境界() {
        String filler100 = "スキル詳細の説明行です\n".repeat(100);
        assertEquals(2, BpAvailabilityTextSupport.splitPersons(
                "①T.K：Java 5年、単価60万円、即日\n②T.K：COBOL 9年\n"
                        + filler100 + "単価70万円、即日").size());
        String filler205 = "スキル詳細の説明行です\n".repeat(205);
        assertTrue(BpAvailabilityTextSupport.splitPersons(
                "①T.K：Java 5年、単価60万円、即日\n②T.K：COBOL 9年\n"
                        + filler205 + "単価70万円、即日").isEmpty());
    }

    /** #1447: 区切れない複数名の推定。1人分（相手のイニシャル言及のみ）は複数名にしない。 */
    @Test
    void looksLikeMultiplePersons_推定の境界() {
        assertTrue(BpAvailabilityTextSupport.looksLikeMultiplePersons(
                "イニシャル：A.Z、単価70万円、イニシャル：B.Y、単価60万円"));
        assertFalse(BpAvailabilityTextSupport.looksLikeMultiplePersons(
                "イニシャル：K.S、Java 6年、単価58万円。M.T様宛のご提案です。"));
        assertFalse(BpAvailabilityTextSupport.looksLikeMultiplePersons(
                "イニシャル：K.S、Java 6年、単価58万円、即日"));
    }
}
