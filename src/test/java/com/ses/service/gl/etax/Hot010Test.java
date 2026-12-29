package com.ses.service.gl.etax;

import com.ses.dto.gl.GlYearEndDtos.BalanceSheetView;
import com.ses.dto.gl.GlYearEndDtos.EquityChangeRow;
import com.ses.dto.gl.GlYearEndDtos.EquityChangesView;
import com.ses.dto.gl.GlYearEndDtos.EquityColumn;
import com.ses.dto.gl.GlYearEndDtos.IncomeStatementView;
import com.ses.dto.gl.GlYearEndDtos.StatementLine;
import com.ses.dto.gl.GlYearEndDtos.StatementNotesView;
import com.ses.dto.gl.GlYearEndDtos.StatementValidationView;
import com.ses.dto.gl.GlYearEndDtos.StatementsBundleView;
import com.ses.entity.gl.GlEtaxCode;
import com.ses.service.gl.GlDefaultAccounts;
import com.ses.service.gl.etax.EtaxIssue.Code;
import com.ses.service.gl.etax.Hot010.Type;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/** 財務諸表CSV（HOT010 Ver.3.0）の作成と、国税庁のレイアウトの決まり（#1577）。数字は全て架空。 */
class Hot010Test {

    private static final EtaxCodeTable TABLE = EtaxTestCodes.table();

    // ---- コード表と初期値 ----

    @Test
    void コード表は公表された件数で初期科目の対応は全て表にあり種類も合う() {
        List<GlEtaxCode> rows = EtaxTestCodes.rows();
        assertThat(rows.stream().collect(Collectors.groupingBy(GlEtaxCode::getStatementType, Collectors.counting())))
                .isEqualTo(Map.of("BS", 586L, "PL", 827L, "SS", 210L, "NT", 178L));

        Set<String> used = new HashSet<>();
        for (GlDefaultAccounts.AccountDef def : GlDefaultAccounts.DEFAULTS) {
            String code = GlEtaxDefaults.ACCOUNT_CODES.get(def.code());
            assertThat(code).as(def.name()).isNotNull();
            assertThat(used.add(code)).as("重なり: " + def.name()).isTrue();
            boolean pl = List.of("REVENUE", "EXPENSE").contains(def.category());
            EtaxCodeTable.Parsed parsed = EtaxCodeTable.parse(code);
            GlEtaxCode row = TABLE.find(pl ? "PL" : "BS", parsed.base());
            assertThat(row).as(def.name()).isNotNull();
            assertThat(row.title()).as(def.name() + " 見出しは枝番だけ").isEqualTo(row.title() && parsed.branch() != null);
        }
        assertThat(GlEtaxDefaults.ACCOUNT_CODES).hasSize(GlDefaultAccounts.DEFAULTS.size());
        assertThat(GlEtaxStatementService.DETAIL_TYPES).containsAll(GlEtaxDefaults.DETAIL_TYPES.values());
    }

    // ---- 作る ----

    @Test
    void 全ての初期科目に額がある決算書を決まりどおりに作り読み直した数字が全部一致する() {
        StatementsBundleView b = fullBundle("COST_OF_SALES");
        byte[] file = create(b, defaults());

        Hot010Reader.Parsed parsed = Hot010Reader.read(file, TABLE);
        assertThat(parsed.issues()).isEmpty();
        assertThat(Hot010Reader.compare(parsed, b)).isEmpty();
        assertThat(parsed.statements()).extracting(s -> s.type()).containsExactly(Type.BS, Type.PL, Type.SS, Type.NT);
        assertThat(parsed.companyName()).isEqualTo("架空システム株式会社");

        List<String> lines = lines(file);
        assertThat(lines.subList(0, 7)).containsExactly("A,BS,,,", "B,架空システム株式会社,,,", "C1,2026-04-01,,,",
                "C2,2027-03-31,,,", "貸借対照表,,,,", "資産の部,,T,2,10A000010", "流動資産,,T,3,10A100010");
        // 現金と普通預金は、合計の行（現金及び預金）の下に枝番で置く
        assertThat(lines).containsSubsequence("現金及び預金," + (value("1110") + value("1120")) + ",1,4,10A100020",
                "現金," + value("1110") + ",1,5,10A100020-1", "普通預金," + value("1120") + ",1,5,10A100020-2");
        // 表に無い仮払消費税等は流動資産の枝番、減価償却累計額はマイナス
        assertThat(lines).contains("仮払消費税等," + value("1170") + ",1,4,10A100010-1",
                "工具器具備品減価償却累計額,-" + value("1219") + ",1,5,10A210420");
        // 2つ目の書類は「A」と書類の名前だけ
        int pl = lines.indexOf("A,PL,,,");
        assertThat(lines.get(pl + 1)).isEqualTo("損益計算書,,,,");
        assertThat(lines.get(pl + 2)).isEqualTo("売上高," + value("4110") + ",1,2,10D100030");
        assertThat(lines).contains("外注費," + value("5110") + ",1,3,10E100020-1", "労務費," + value("5120") + ",1,3,10E100020-2");
        assertThat(lines.stream().filter(l -> l.startsWith("B,"))).hasSize(1);
    }

    @Test
    void 外注費を販管費に出す設定では販管費の外注費のコードになる() {
        StatementsBundleView b = fullBundle("SGA");
        List<String> lines = lines(create(b, defaults()));
        assertThat(lines).contains("外注費," + value("5110") + ",1,3,10E200660", "労務費," + value("5120") + ",1,3,10E100020-1");
        // 逆に、販管費のコードを選んでいて売上原価に出すとき
        Map<String, String> mapping = defaults();
        mapping.put("5110", "10E200660");
        assertThat(lines(create(fullBundle("COST_OF_SALES"), mapping))).contains("外注費," + value("5110") + ",1,3,10E100020-1");
    }

    @Test
    void 赤字の期は当期純損失と繰越利益剰余金がマイナスになり桁区切りも小数点も無い() {
        StatementsBundleView b = bundle("COST_OF_SALES", List.of(line("1120", "700000")), List.of(),
                List.of(line("3110", "1000000"), line("3130", "-300000")),
                List.of(line("6200", "300000")), "-300000");
        byte[] file = create(b, defaults());
        assertThat(Hot010Reader.compare(Hot010Reader.read(file, TABLE), b)).isEmpty();
        List<String> lines = lines(file);
        assertThat(lines).contains("当期純損失,-300000,1,2,10F000160", "営業損失,-300000,1,2,10F000110",
                "繰越利益剰余金,-300000,1,6,10C130370", "利益剰余金合計,-300000,1,5,10C130390",
                "当期純損失,-300000,1,7,SS2006", "当期純損失,-300000,1,4,SS3106", "純資産合計,700000,1,3,10C000030");
        // 全ての行が5列（＝値の中に区切りの「,」が無い）で、金額は整数
        assertThat(lines).allSatisfy(l -> assertThat(l.split(",", -1)).hasSize(5));
        assertThat(lines.stream().map(l -> l.split(",", -1)).filter(c -> "1".equals(c[2])).map(c -> c[1]))
                .allMatch(v -> v.matches("-?\\d+"));
    }

    @Test
    void 科目が1つも無い期でも決まりどおりに作れる() {
        StatementsBundleView b = bundle("COST_OF_SALES", List.of(), List.of(), List.of(line("3130", "0")), List.of(), "0");
        byte[] file = create(b, defaults());
        Hot010Reader.Parsed parsed = Hot010Reader.read(file, TABLE);
        assertThat(parsed.issues()).isEmpty();
        assertThat(Hot010Reader.compare(parsed, b)).isEmpty();
        assertThat(lines(file)).contains("資産合計,0,1,3,10A000020", "当期純利益,0,1,2,10F000160");
    }

    @Test
    void 注記の改行と半角のカンマを直しその他の注記は繰り返しの組で出す() {
        StatementsBundleView b = fullBundle("COST_OF_SALES");
        b.getNotes().setOtherNotes("1行目\r\n2行目,\"続き\" ｶﾞｲﾁｭｳ");
        List<String> lines = lines(create(b, defaults()));
        assertThat(lines).containsSubsequence("その他の注記,,T,2,NT1201", "項目名,その他,2,3,NT1202",
                "内容,1行目　2行目，”続き” ガイチュウ,2,3,NT1203");
        b.getNotes().setOtherNotes(" ");
        assertThat(lines(create(b, defaults()))).noneMatch(l -> l.contains("NT1201"));
    }

    @Test
    void 注記が全て空なら見出しの間違いではなく注記を入れるよう知らせる() {
        StatementsBundleView b = fullBundle("COST_OF_SALES");
        b.setNotes(new StatementNotesView());
        assertThat(Hot010Builder.build(TABLE, "架空システム株式会社", defaults(), b).issues())
                .containsExactly(EtaxIssue.of(Code.NOTES_EMPTY));
    }

    @Test
    void 会社名に半角のアポストロフィがあっても決まりどおりのfileになる() {
        StatementsBundleView b = fullBundle("COST_OF_SALES");
        Hot010Builder.Result r = Hot010Builder.build(TABLE, "Let's Tech株式会社", defaults(), b);
        assertThat(r.issues()).isEmpty();
        byte[] file = Hot010.write(r.companyName(), b.getStartDate().toString(), b.getEndDate().toString(), r.statements());
        assertThat(lines(file)).anyMatch(l -> l.contains("Ｌｅｔ’ｓ　Ｔｅｃｈ株式会社"));
    }

    @Test
    void 名前がある各書類だけのfileはその種類のfile名になる() {
        assertThat(Hot010.fileName(List.of(Type.BS))).isEqualTo("HOT010_3.0_BS.csv");
        assertThat(Hot010.fileName(List.of(Type.values()))).isEqualTo("HOT010_3.0.csv");
        Hot010Builder.Result r = Hot010Builder.build(TABLE, "架空", defaults(), fullBundle("SGA"));
        for (Type type : Type.values()) {
            byte[] file = Hot010.write("架空", "2026-04-01", "2027-03-31",
                    r.statements().stream().filter(s -> s.type() == type).toList());
            assertThat(Hot010Reader.read(file, TABLE).issues()).as(type.name()).isEmpty();
        }
    }

    // ---- 作る前の検査 ----

    @Test
    void 対応の間違いは種類ごとにどの科目かが出る() {
        assertMapping("1130", null, Code.ACCOUNT_CODE_MISSING);
        assertMapping("1130", "10A999999", Code.ACCOUNT_CODE_UNKNOWN);
        assertMapping("1130", "10D100030", Code.ACCOUNT_CODE_UNKNOWN);
        assertMapping("1130", "10A100010", Code.ACCOUNT_CODE_TITLE);
        assertMapping("1130", "10A101160", Code.ACCOUNT_CODE_TOTAL);
        assertMapping("1130", "10A210410", Code.ACCOUNT_CODE_SECTION);
        assertMapping("1210", "10A100090", Code.ACCOUNT_CODE_SECTION);
        assertMapping("1130", "10A100540", Code.ACCOUNT_CODE_DUPLICATE);
        assertMapping("1110", "10A100020", Code.ACCOUNT_CODE_DUPLICATE);
        assertMapping("3110", "10C200020", Code.EQUITY_CODE_UNSUPPORTED);
        assertMapping("8110", "10F100060", Code.ACCOUNT_CODE_SECTION);
    }

    @Test
    void 同じ枝番の科目が2つあれば次の枝番を示して止める() {
        Map<String, String> mapping = defaults();
        mapping.put("1130", "10A100010-1");
        assertThat(Hot010Builder.build(TABLE, "架空", mapping, fullBundle("COST_OF_SALES")).issues())
                .containsExactly(EtaxIssue.of(Code.ACCOUNT_CODE_DUPLICATE, "1170", "仮払消費税等", "10A100010-1",
                        "10A100010-2"));
        mapping.put("1170", "10A100010-7");
        assertThat(lines(create(fullBundle("COST_OF_SALES"), mapping))).contains(
                "売掛金," + value("1130") + ",1,4,10A100010-1", "仮払消費税等," + value("1170") + ",1,4,10A100010-2");
    }

    private static void assertMapping(String account, String code, Code expected) {
        Map<String, String> mapping = defaults();
        mapping.put(account, code);
        assertThat(Hot010Builder.build(TABLE, "架空", mapping, fullBundle("COST_OF_SALES")).issues())
                .as(account + " → " + code)
                .anySatisfy(i -> {
                    assertThat(i.code()).isEqualTo(expected);
                    assertThat(i.args()).contains(GlDefaultAccounts.DEFAULTS.stream()
                            .filter(d -> d.code().equals(account)).findFirst().orElseThrow().name());
                });
    }

    @Test
    void 会社名と科目名の使えない文字と長さはどこを直すかが出る() {
        StatementsBundleView b = fullBundle("COST_OF_SALES");
        b.getBalanceSheet().getCurrentAssets().get(0).setAccountName("現金①");
        b.getNotes().setOtherNotes("髙田");
        assertThat(Hot010Builder.build(TABLE, "髙橋①株式会社", defaults(), b).issues()).contains(
                EtaxIssue.of(Code.COMPANY_NAME_CHAR, "髙橋①株式会社", "髙"),
                EtaxIssue.of(Code.COMPANY_NAME_CHAR, "髙橋①株式会社", "①"),
                EtaxIssue.of(Code.ACCOUNT_NAME_CHAR, "1110", "現金①", "①"),
                EtaxIssue.of(Code.NOTE_CHAR, "内容", "髙"));

        StatementsBundleView ok = fullBundle("COST_OF_SALES");
        assertThat(Hot010Builder.build(TABLE, "あ".repeat(50), defaults(), ok).issues()).isEmpty();
        assertThat(Hot010Builder.build(TABLE, "あ".repeat(51), defaults(), ok).issues()).extracting(EtaxIssue::code)
                .containsExactly(Code.COMPANY_NAME_TOO_LONG);
        assertThat(Hot010Builder.build(TABLE, " ", defaults(), ok).issues()).extracting(EtaxIssue::code)
                .containsExactly(Code.COMPANY_NAME_MISSING);
        // 半角の英数は全角にする
        assertThat(Hot010Builder.build(TABLE, "ABC ｼｽﾃﾑ(株)", defaults(), ok).companyName()).isEqualTo("ＡＢＣ　システム（株）");
    }

    @Test
    void 金額の文字数と円未満と合計の式を確かめる() {
        assertThat(issuesFor("999999999999999")).isEmpty();
        assertThat(issuesFor("9999999999999999")).isEmpty();
        assertThat(issuesFor("99999999999999999")).contains(Code.AMOUNT_TOO_LONG);
        assertThat(issuesFor("1.5")).contains(Code.AMOUNT_NOT_INTEGER);

        StatementsBundleView b = fullBundle("COST_OF_SALES");
        b.getBalanceSheet().setTotalCurrentAssets(b.getBalanceSheet().getTotalCurrentAssets().add(BigDecimal.ONE));
        assertThat(Hot010Builder.build(TABLE, "架空", defaults(), b).issues()).extracting(EtaxIssue::code)
                .contains(Code.STATEMENT_TOTAL_MISMATCH);
        StatementsBundleView invalid = fullBundle("COST_OF_SALES");
        invalid.getValidation().setAllValid(false);
        assertThat(Hot010Builder.build(TABLE, "架空", defaults(), invalid).issues()).extracting(EtaxIssue::code)
                .containsExactly(Code.STATEMENT_INVALID);
    }

    private static List<Code> issuesFor(String amount) {
        StatementsBundleView b = bundle("COST_OF_SALES", List.of(line("1120", amount)), List.of(),
                List.of(line("3110", amount), line("3130", "0")), List.of(), "0");
        return Hot010Builder.build(TABLE, "架空", defaults(), b).issues().stream().map(EtaxIssue::code).toList();
    }

    @Test
    void 出来たfileの額が決算書と1円でも違えば見つかる() {
        StatementsBundleView b = fullBundle("COST_OF_SALES");
        byte[] file = create(b, defaults());
        String text = new String(file, EtaxText.CSV_CHARSET);
        String cash = "普通預金," + value("1120") + ",";
        assertThat(text).contains(cash);
        byte[] changed = text.replace(cash, "普通預金," + (value("1120") + 1) + ",").getBytes(EtaxText.CSV_CHARSET);
        assertThat(Hot010Reader.compare(Hot010Reader.read(changed, TABLE), b)).extracting(EtaxIssue::code)
                .containsExactly(Code.COMPARE_MISMATCH);
    }

    // ---- 読み直しの検査: 決まりごとの違う例 ----

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            // 列の数・桁区切り
            "現金及び預金,1000,1,4,10A100020|現金及び預金,1,000,1,4,10A100020|FILE_COLUMN_COUNT",
            "現金及び預金,1000,1,4,10A100020|現金及び預金,1000,1,4|FILE_COLUMN_COUNT",
            // 金額の形
            "現金及び預金,1000,1,4,10A100020|現金及び預金,1000.5,1,4,10A100020|FILE_AMOUNT",
            "現金及び預金,1000,1,4,10A100020|現金及び預金,+1000,1,4,10A100020|FILE_AMOUNT",
            "現金及び預金,1000,1,4,10A100020|現金及び預金,１０００,1,4,10A100020|FILE_AMOUNT",
            "現金及び預金,1000,1,4,10A100020|現金及び預金,-1234567890123456,1,4,10A100020|FILE_AMOUNT",
            // 行区分
            "現金及び預金,1000,1,4,10A100020|現金及び預金,,1,4,10A100020|FILE_ROW_KIND",
            "現金及び預金,1000,1,4,10A100020|現金及び預金,,T,4,10A100020|FILE_ROW_KIND",
            "現金及び預金,1000,1,4,10A100020|現金及び預金,1000,3,4,10A100020|FILE_ROW_KIND",
            "流動資産,,T,3,10A100010|流動資産,1000,1,3,10A100010|FILE_ROW_KIND",
            // 階層: 1は使えない、2つ以上増やせない
            "資産の部,,T,2,10A000010|資産の部,,T,1,10A000010|FILE_LEVEL",
            "流動資産,,T,3,10A100010|流動資産,,T,4,10A100010|FILE_LEVEL",
            // コード
            "現金及び預金,1000,1,4,10A100020|現金及び預金,1000,1,4,10D100030|FILE_CODE",
            "現金及び預金,1000,1,4,10A100020|現金及び預金,1000,1,4,10A200010-1|FILE_CODE",
            "現金及び預金,1000,1,4,10A100020|現金及び預金,1000,1,4,10A100010-0|FILE_CODE",
            "売掛金,500,1,4,10A100090|売掛金,500,1,4,10A100020|FILE_DUPLICATE",
            // 文字
            "売掛金,500,1,4,10A100090|売掛金①,500,1,4,10A100090|FILE_CHAR",
            // 見出しの行
            "C1,2026-04-01,,,|C1,2026/04/01,,,|FILE_HEADER",
            "C2,2027-03-31,,,|C2,2025-03-31,,,|FILE_HEADER",
            "B,架空株式会社,,,|B,ABC,,,|FILE_HEADER",
            "貸借対照表,,,,|貸借対照表,1,,,|FILE_HEADER",
            "A,BS,,,|A,XX,,,|FILE_HEADER",
    })
    void 決まりに合わない行を見つける(String from, String to, Code expected) {
        String ok = String.join("\r\n", "A,BS,,,", "B,架空株式会社,,,", "C1,2026-04-01,,,", "C2,2027-03-31,,,",
                "貸借対照表,,,,", "資産の部,,T,2,10A000010", "流動資産,,T,3,10A100010",
                "現金及び預金,1000,1,4,10A100020", "売掛金,500,1,4,10A100090", "独自科目,1,1,4,10A100010-1", "");
        assertThat(Hot010Reader.read(ok.getBytes(EtaxText.CSV_CHARSET), TABLE).issues()).isEmpty();
        assertThat(ok).contains(from + "\r\n");
        assertThat(Hot010Reader.read(ok.replace(from + "\r\n", to + "\r\n").getBytes(EtaxText.CSV_CHARSET), TABLE)
                .issues()).extracting(EtaxIssue::code).contains(expected);
    }

    /** 国税庁のコード表にある、繰り返せるコードの正しい例と違う例。 */
    @Test
    void 繰り返せるコードの設定規則を確かめる() {
        assertThat(noteIssues("その他,,T,4,NT0210", "項目名,あ,2,5,NT0211", "その他,,T,4,NT0210", "項目名,い,2,5,NT0211",
                "内容,う,2,5,NT0212")).isEmpty();
        assertThat(noteIssues("その他,,T,4,NT0210", "項目名,あ,2,5,NT0211", "項目名,い,2,5,NT0211"))
                .containsExactly(Code.FILE_REPEAT);
        assertThat(noteIssues("その他,,T,4,NT0210", "内容,あ,2,5,NT0212", "項目名,い,2,5,NT0211"))
                .containsExactly(Code.FILE_REPEAT);
        assertThat(noteIssues("その他,,T,4,NT0210", "内容,あ,2,5,NT0333")).containsExactly(Code.FILE_REPEAT);
        assertThat(noteIssues("項目名,あ,2,4,NT0211")).containsExactly(Code.FILE_REPEAT);
    }

    private static List<Code> noteIssues(String... rows) {
        List<String> all = new ArrayList<>(List.of("A,NT,,,", "B,架空,,,", "C1,2026-04-01,,,", "C2,2027-03-31,,,",
                "個別注記表,,,,", "重要な会計方針に係る事項に関する注記,次のとおり,2,2,NT0201",
                "その他計算書類の作成のための基本となる重要な事項,次のとおり,2,3,NT0208"));
        all.addAll(Arrays.asList(rows));
        return Hot010Reader.read((String.join("\r\n", all) + "\r\n").getBytes(EtaxText.CSV_CHARSET), TABLE).issues()
                .stream().map(EtaxIssue::code).toList();
    }

    @Test
    void ShiftJISでないfileは読めない所として出る() {
        assertThat(Hot010Reader.read(new byte[]{(byte) 0x81}, TABLE).issues()).extracting(EtaxIssue::code)
                .containsExactly(Code.FILE_CHAR);
        assertThat(Hot010Reader.read("A,BS,,,\r\nB,架空\uFFFD".getBytes(StandardCharsets.UTF_8), TABLE).issues()).isNotEmpty();
    }

    // ---- 文字 ----

    @Test
    void JIS第1第2水準の境の文字を分ける() {
        // 第1水準の最初と最後（亜・腕）、第2水準の最初と最後（弌・熙）、記号・罫線
        assertThat(EtaxText.unusable("亜腕弌熙、。－～∥￥￡￠￢─╂◯ΩЯAz09-()")).isEmpty();
        // 13区（NEC特殊文字）、NEC選定IBM拡張・IBM拡張、第3水準、半角カナ、絵文字
        assertThat(EtaxText.unusable("①Ⅰ㈱㍻№髙﨑纊ⅰ𠮷ｱ😀")).containsExactly("①", "Ⅰ", "㈱", "㍻", "№", "髙", "﨑", "纊", "ⅰ",
                "𠮷", "ｱ", "😀");
        assertThat(EtaxText.unusable("①あ①")).containsExactly("①");
        // 別のcode pointで打たれた同じ字は、書けるほうへそろえる
        assertThat(EtaxText.unusable("〜−—")).isNotEmpty();
        assertThat(EtaxText.unusable(EtaxText.cell("〜−—\u00A5"))).isEmpty();
        assertThat(EtaxText.fullWidth("a-1 ｶﾞ,\"")).isEqualTo("ａ－１　ガ，”");
        // 半角の「'」は、全角にすると電子申告で使えない字になるため「’」にする
        assertThat(EtaxText.fullWidth("Let's＇")).isEqualTo("Ｌｅｔ’ｓ’");
        assertThat(EtaxText.unusable(EtaxText.fullWidth("Let's Tech株式会社"))).isEmpty();
        assertThat(EtaxText.unusable(EtaxText.cell("Let's＇"))).isEmpty();
    }

    @Test
    void 直す所の文言は4言語の全てにある() throws Exception {
        for (String bundle : List.of("messages", "messages_en", "messages_zh_CN", "messages_ko")) {
            java.util.Properties p = new java.util.Properties();
            try (var in = java.nio.file.Files.newBufferedReader(java.nio.file.Path.of("src/main/resources", bundle + ".properties"))) {
                p.load(in);
            }
            for (Code code : Code.values()) {
                assertThat(p.getProperty("gl.etax.issue." + code.name())).as(bundle + " " + code).isNotBlank();
            }
        }
    }

    // ---- 部品 ----

    private static byte[] create(StatementsBundleView b, Map<String, String> mapping) {
        Hot010Builder.Result r = Hot010Builder.build(TABLE, "架空システム株式会社", mapping, b);
        assertThat(r.issues()).isEmpty();
        return Hot010.write(r.companyName(), b.getStartDate().toString(), b.getEndDate().toString(), r.statements());
    }

    private static List<String> lines(byte[] file) {
        String text = new String(file, EtaxText.CSV_CHARSET);
        assertThat(text).endsWith("\r\n");
        return Arrays.asList(text.split("\r\n"));
    }

    private static Map<String, String> defaults() {
        return new HashMap<>(GlEtaxDefaults.ACCOUNT_CODES);
    }

    /** 科目ごとに違う架空の額。 */
    private static long value(String account) {
        return Long.parseLong(account) * 10 + 7;
    }

    private static StatementLine line(String account, String amount) {
        StatementLine l = new StatementLine();
        l.setAccountCode(account);
        l.setAccountName(GlDefaultAccounts.DEFAULTS.stream().filter(d -> d.code().equals(account)).findFirst()
                .orElseThrow().name());
        l.setAmount(new BigDecimal(amount));
        return l;
    }

    /** 全ての初期科目に額がある決算書。貸借は資本金で合わせる。 */
    private static StatementsBundleView fullBundle(String outsourcing) {
        List<StatementLine> assets = new ArrayList<>();
        List<StatementLine> liabilities = new ArrayList<>();
        List<StatementLine> pl = new ArrayList<>();
        BigDecimal netIncome = BigDecimal.ZERO;
        for (GlDefaultAccounts.AccountDef d : GlDefaultAccounts.DEFAULTS) {
            StatementLine l = line(d.code(), ("1219".equals(d.code()) ? "-" : "") + value(d.code()));
            switch (d.category()) {
                case "ASSET" -> assets.add(l);
                case "LIABILITY" -> liabilities.add(l);
                case "REVENUE" -> {
                    pl.add(l);
                    netIncome = netIncome.add(l.getAmount());
                }
                case "EXPENSE" -> {
                    pl.add(l);
                    netIncome = netIncome.subtract(l.getAmount());
                }
                default -> {
                }
            }
        }
        BigDecimal equity = sum(assets).subtract(sum(liabilities));
        BigDecimal reserve = BigDecimal.valueOf(value("3120"));
        BigDecimal capital = equity.subtract(reserve).subtract(netIncome);
        return bundle(outsourcing, assets, liabilities, List.of(line("3110", capital.toPlainString()),
                line("3120", reserve.toPlainString()), line("3130", netIncome.toPlainString())), pl, netIncome.toPlainString());
    }

    private static StatementsBundleView bundle(String outsourcing, List<StatementLine> assets,
                                               List<StatementLine> liabilities, List<StatementLine> equity,
                                               List<StatementLine> plLines, String netIncome) {
        StatementsBundleView b = new StatementsBundleView();
        b.setStartDate(LocalDate.of(2026, 4, 1));
        b.setEndDate(LocalDate.of(2027, 3, 31));
        b.setOutsourcingDisplaySection(outsourcing);

        BalanceSheetView bs = new BalanceSheetView();
        bs.setCurrentAssets(in(assets, "CURRENT_ASSET", outsourcing));
        bs.setFixedAssets(in(assets, "FIXED_ASSET", outsourcing));
        bs.setDeferredAssets(in(assets, "DEFERRED_ASSET", outsourcing));
        bs.setCurrentLiabilities(in(liabilities, "CURRENT_LIABILITY", outsourcing));
        bs.setFixedLiabilities(in(liabilities, "FIXED_LIABILITY", outsourcing));
        bs.setEquityRows(new ArrayList<>(equity));
        bs.setTotalCurrentAssets(sum(bs.getCurrentAssets()));
        bs.setTotalFixedAssets(sum(bs.getFixedAssets()));
        bs.setTotalDeferredAssets(sum(bs.getDeferredAssets()));
        bs.setTotalAssets(sum(assets));
        bs.setTotalCurrentLiabilities(sum(bs.getCurrentLiabilities()));
        bs.setTotalFixedLiabilities(sum(bs.getFixedLiabilities()));
        bs.setTotalLiabilities(sum(liabilities));
        bs.setTotalEquity(sum(equity));
        bs.setTotalLiabilitiesAndEquity(sum(liabilities).add(sum(equity)));
        b.setBalanceSheet(bs);

        IncomeStatementView pl = new IncomeStatementView();
        pl.setRevenueRows(in(plLines, "REVENUE", outsourcing));
        pl.setCostOfSalesRows(in(plLines, "COST_OF_SALES", outsourcing));
        pl.setSgaRows(in(plLines, "SGA", outsourcing));
        pl.setNonOperatingIncomeRows(in(plLines, "NON_OPERATING_INCOME", outsourcing));
        pl.setNonOperatingExpenseRows(in(plLines, "NON_OPERATING_EXPENSE", outsourcing));
        pl.setExtraordinaryIncomeRows(in(plLines, "EXTRAORDINARY_INCOME", outsourcing));
        pl.setExtraordinaryExpenseRows(in(plLines, "EXTRAORDINARY_EXPENSE", outsourcing));
        pl.setIncomeTaxRows(in(plLines, "INCOME_TAX", outsourcing));
        pl.setTotalRevenue(sum(pl.getRevenueRows()));
        pl.setTotalCostOfSales(sum(pl.getCostOfSalesRows()));
        pl.setGrossProfit(pl.getTotalRevenue().subtract(pl.getTotalCostOfSales()));
        pl.setTotalSga(sum(pl.getSgaRows()));
        pl.setOperatingIncome(pl.getGrossProfit().subtract(pl.getTotalSga()));
        pl.setTotalNonOperatingIncome(sum(pl.getNonOperatingIncomeRows()));
        pl.setTotalNonOperatingExpense(sum(pl.getNonOperatingExpenseRows()));
        pl.setOrdinaryIncome(pl.getOperatingIncome().add(pl.getTotalNonOperatingIncome())
                .subtract(pl.getTotalNonOperatingExpense()));
        pl.setTotalExtraordinaryIncome(sum(pl.getExtraordinaryIncomeRows()));
        pl.setTotalExtraordinaryExpense(sum(pl.getExtraordinaryExpenseRows()));
        pl.setIncomeBeforeTax(pl.getOrdinaryIncome().add(pl.getTotalExtraordinaryIncome())
                .subtract(pl.getTotalExtraordinaryExpense()));
        pl.setTotalIncomeTax(sum(pl.getIncomeTaxRows()));
        pl.setNetIncome(pl.getIncomeBeforeTax().subtract(pl.getTotalIncomeTax()));
        assertThat(pl.getNetIncome()).isEqualByComparingTo(netIncome);
        b.setIncomeStatement(pl);

        EquityChangesView ss = new EquityChangesView();
        ss.setColumns(new ArrayList<>());
        List<EquityChangeRow> rows = new ArrayList<>();
        for (String label : List.of("当期首残高", "新株の発行（資本増加）", "剰余金の配当", "当期純利益", "その他増減", "当期変動額合計", "当期末残高")) {
            EquityChangeRow row = new EquityChangeRow();
            row.setLabel(label);
            row.setValues(new LinkedHashMap<>());
            for (StatementLine e : equity) {
                BigDecimal net = "3130".equals(e.getAccountCode()) ? new BigDecimal(netIncome) : BigDecimal.ZERO;
                BigDecimal opening = "3130".equals(e.getAccountCode()) ? e.getAmount().subtract(net) : BigDecimal.ZERO;
                BigDecimal issued = "3130".equals(e.getAccountCode()) ? BigDecimal.ZERO : e.getAmount();
                row.getValues().put(e.getAccountCode(), switch (label) {
                    case "当期首残高" -> opening;
                    case "新株の発行（資本増加）" -> issued;
                    case "当期純利益" -> net;
                    case "当期変動額合計" -> issued.add(net);
                    case "当期末残高" -> e.getAmount();
                    default -> BigDecimal.ZERO;
                });
            }
            rows.add(row);
        }
        for (StatementLine e : equity) {
            EquityColumn c = new EquityColumn();
            c.setAccountCode(e.getAccountCode());
            c.setAccountName(e.getAccountName());
            ss.getColumns().add(c);
        }
        ss.setRows(rows);
        ss.setNetIncome(new BigDecimal(netIncome));
        ss.setEndingTotal(sum(equity));
        b.setEquityChanges(ss);

        StatementNotesView notes = new StatementNotesView();
        notes.setDepreciationPolicy("有形固定資産は200%定率法");
        notes.setDeferredAssetPolicy("5年以内で償却");
        notes.setConsumptionTaxPolicy("税抜方式");
        notes.setEquityChangesNote("別途のとおり");
        b.setNotes(notes);
        StatementValidationView validation = new StatementValidationView();
        validation.setAllValid(true);
        b.setValidation(validation);
        return b;
    }

    private static List<StatementLine> in(List<StatementLine> lines, String section, String outsourcing) {
        return lines.stream().filter(l -> {
            GlDefaultAccounts.AccountDef d = GlDefaultAccounts.DEFAULTS.stream()
                    .filter(x -> x.code().equals(l.getAccountCode())).findFirst().orElseThrow();
            return section.equals(GlDefaultAccounts.CODE_OUTSOURCING.equals(d.code()) ? outsourcing : d.displaySection());
        }).collect(Collectors.toCollection(ArrayList::new));
    }

    private static BigDecimal sum(List<StatementLine> lines) {
        return lines.stream().map(StatementLine::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
