package com.ses.service.gl.etax;

import com.ses.entity.gl.EtaxFormColumn;
import com.ses.service.gl.etax.EtaxIssue.Code;
import com.ses.service.gl.etax.HoiBuilder.Account;
import com.ses.service.gl.etax.HoiBuilder.Balance;
import com.ses.service.gl.etax.HoiBuilder.Input;
import com.ses.service.gl.etax.HoiBuilder.Result;
import com.ses.service.gl.etax.HoiBuilder.Row;
import com.ses.service.gl.etax.HoiBuilder.Status;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/** 勘定科目内訳明細書の行の分け方・値の書き方・検査（#1578）。会社・人名・金額は全て架空。 */
class HoiBuilderTest {

    private static final LocalDate START = LocalDate.of(2026, 4, 1);
    private static final LocalDate END = LocalDate.of(2027, 3, 31);
    private static final Map<String, HoiForm> FORMS = forms();

    static Map<String, HoiForm> forms() {
        Pattern row = Pattern.compile("^\\('([^']*)', '([^']*)', '([^']*)', '([^']*)', '([^']*)', (\\d+), '([^']*)', "
                + "'([^']*)', (\\d+), (\\d), (\\d), (NULL|'[^']*')\\)[,;]$");
        try {
            List<EtaxFormColumn> list = new ArrayList<>();
            for (String line : Files.readAllLines(Path.of("src/main/resources/db/migration/V299__etax_form_seed.sql"))) {
                Matcher m = row.matcher(line);
                if (m.matches()) {
                    EtaxFormColumn c = new EtaxFormColumn();
                    c.setFormCode(m.group(1));
                    c.setFormVersion(m.group(2));
                    c.setEffectiveFrom(LocalDate.parse(m.group(3)));
                    c.setSectionCode(m.group(4));
                    c.setSectionName(m.group(5));
                    c.setColumnNo(Integer.valueOf(m.group(6)));
                    c.setColumnName(m.group(7));
                    c.setDataType(m.group(8));
                    c.setMaxLength(Integer.valueOf(m.group(9)));
                    c.setRequiredFlag(Integer.valueOf(m.group(10)));
                    c.setTotalRowFlag(Integer.valueOf(m.group(11)));
                    c.setAllowedValues("NULL".equals(m.group(12)) ? null : m.group(12).replace("'", ""));
                    list.add(c);
                } else if (line.startsWith("('")) {
                    throw new IllegalStateException("読めない行です: " + line);
                }
            }
            return HoiForm.of(list);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Test
    void 様式は9種で全ての区分に決まりがありレイアウトの版と名前を使う() {
        assertThat(FORMS.keySet()).containsExactly("HOI010", "HOI030", "HOI040", "HOI090", "HOI100", "HOI110", "HOI141",
                "HOI150", "HOI160");
        assertThat(FORMS.get("HOI090").fileName()).isEqualTo("HOI090_5.0.csv");
        FORMS.values().forEach(f -> f.sections().forEach(s -> {
            HoiRules.SectionRule rule = HoiRules.of(f.code(), s.code());
            assertThat(Arrays.asList(rule.account(), rule.name(), rule.address(), rule.amount(), rule.memo(), rule.interest()))
                    .allSatisfy(c -> assertThat(c == null || s.index(c) >= 0).as(f.code() + s.code() + c).isTrue());
            assertThat(s.columns()).extracting(EtaxFormColumn::getColumnNo)
                    .containsExactlyElementsOf(java.util.stream.IntStream.rangeClosed(1, s.columns().size()).boxed().toList());
        }));
    }

    @Test
    void 五十万円以上が5口あるときは499999円を一括にし500000円は1行で書く() {
        List<Balance> balances = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            balances.add(partner("1130", "架空顧客" + i, "500000"));
        }
        balances.add(partner("1130", "架空少額", "499999"));
        balances.add(partner("1130", "架空少額２", "1"));
        Result r = build("HOI030", balances, List.of(), account("1130", "売掛金", "HOI030"));
        assertThat(r.issues()).isEmpty();
        assertThat(statuses(r, 0)).containsExactly(Status.LISTED, Status.LISTED, Status.LISTED, Status.LISTED,
                Status.LISTED, Status.REST, Status.GROUPED, Status.GROUPED, Status.TOTAL);
        assertThat(csv(r)).endsWith("3,0,売掛金,,,その他,,500000,\r\n3,1,,,,,,3000000,\r\n");
        assertThat(HoiReader.verify(r.csv(), r.form(), new BigDecimal("3000000"))).isEmpty();
        assertThat(HoiReader.verify(r.csv(), r.form(), new BigDecimal("3000001")))
                .extracting(EtaxIssue::code).containsExactly(Code.DETAIL_TOTAL_MISMATCH);
    }

    @Test
    void 五十万円以上が5口に満たないときは多いほうから5口を書く() {
        List<Balance> balances = new ArrayList<>();
        for (int i = 1; i <= 7; i++) {
            balances.add(partner("2110", "架空支払先" + i, String.valueOf(i * 100000)));
        }
        Result r = build("HOI090", balances, List.of(), account("2110", "買掛金", "HOI090-1"));
        assertThat(r.issues()).isEmpty();
        List<Row> rows = r.sections().get(0).rows();
        assertThat(rows.stream().filter(x -> x.status() == Status.LISTED).map(x -> x.amount().intValue()))
                .containsExactly(700000, 600000, 500000, 400000, 300000);
        assertThat(rows.stream().filter(x -> x.status() == Status.REST).map(Row::amount))
                .containsExactly(new BigDecimal("300000"));
    }

    @Test
    void 仮払金は50万円未満を一括にし役員などは金額によらず1行で書く() {
        List<Balance> balances = List.of(partner("1160", "架空先Ａ", "500000"), partner("1160", "架空先Ｂ", "499999"),
                partner("1160", "架空役員", "1000"));
        Input always = new Input(1L, 0, "4-1", key("1160", "架空役員"), Map.of(8, "役員"), true, null);
        Result r = build("HOI040", balances, List.of(always), account("1160", "仮払金", "HOI040-1"));
        assertThat(r.issues()).isEmpty();
        assertThat(csv(r)).isEqualTo("4-1,0,仮払金,,,架空先Ａ,,,500000,\r\n4-1,0,仮払金,,,架空役員,,役員,1000,\r\n"
                + "4-1,0,仮払金,,,その他,,,499999,\r\n");
    }

    @Test
    void 借入金は残高が無くても期中の利息が3万円以上なら書き合計の行に利息も入れる() {
        List<Balance> balances = List.of(partner("2210", "架空銀行", "2000000"), partner("2210", "架空返済先", "0"),
                partner("2210", "架空少額先", "0"));
        List<Input> inputs = List.of(
                new Input(1L, 0, "11", key("2210", "架空銀行"), Map.of(7, "40,000", 8, "2.5%", 9, "担保なし"), false, null),
                new Input(2L, 0, "11", key("2210", "架空返済先"), Map.of(7, "30000", 8, "2"), false, null),
                new Input(3L, 0, "11", key("2210", "架空少額先"), Map.of(7, "29999", 8, "2"), false, null));
        Result r = build("HOI110", balances, inputs, account("2210", "長期借入金", "HOI110"));
        assertThat(r.issues()).isEmpty();
        assertThat(csv(r)).isEqualTo("11,0,架空銀行,,,2000000,40000,2.5,担保なし\r\n11,0,架空返済先,,,0,30000,2,\r\n"
                + "11,0,その他,,,0,29999,,\r\n11,1,,,,2000000,99999,,\r\n");
        assertThat(HoiReader.verify(r.csv(), r.form(), new BigDecimal("2000000"))).isEmpty();
    }

    @Test
    void 雑益は科目と相手ごとに10万円以上だけを書き税金の還付金は金額によらず書く() {
        List<Balance> balances = List.of(misc("架空先Ａ", "雑収入", "100000"), misc("架空先Ｂ", "雑収入", "99999"),
                misc("架空税務署", "消費税の還付金", "500"));
        Result r = build("HOI160", balances, List.of(), account("7130", "雑収入", "HOI160-1"));
        assertThat(r.issues()).isEmpty();
        assertThat(csv(r)).isEqualTo("16-1,0,雑収入,雑収入,,,架空先Ａ,,100000\r\n"
                + "16-1,0,雑収入,消費税の還付金,,,架空税務署,,500\r\n");
        assertThat(statuses(r, 0)).contains(Status.OMITTED);
        assertThat(r.checkedTotal()).isEqualTo(new BigDecimal("200499"));
    }

    @Test
    void 登録番号と法人番号は1つだけ書く() {
        Map<String, String> text = new HashMap<>(Map.of(HoiRules.PARTNER, "架空協力会社", HoiRules.REG_NO, "T1234567890123",
                HoiRules.CORP_NO, "9234567890123"));
        Result both = build("HOI090", List.of(new Balance("2110", "2110|ID:1", text, new BigDecimal("600000"))), List.of(),
                account("2110", "買掛金", "HOI090-1"));
        assertThat(csv(both)).startsWith("9-1,0,買掛金,1234567890123,,架空協力会社,,600000,\r\n");
        text.remove(HoiRules.REG_NO);
        Result corp = build("HOI090", List.of(new Balance("2110", "2110|ID:1", text, new BigDecimal("600000"))), List.of(),
                account("2110", "買掛金", "HOI090-1"));
        assertThat(csv(corp)).startsWith("9-1,0,買掛金,,9234567890123,架空協力会社,,600000,\r\n");
        // 両方が入ったfileは、読み直しで見つける
        byte[] broken = "9-1,0,買掛金,1234567890123,9234567890123,架空協力会社,,600000,\r\n9-1,1,,,,,,600000,\r\n"
                .getBytes(EtaxText.CSV_CHARSET);
        assertThat(HoiReader.verify(broken, both.form(), new BigDecimal("600000"))).extracting(EtaxIssue::code)
                .containsExactly(Code.DETAIL_FILE_ROW);
    }

    @Test
    void 長すぎる金融機関名は切らずに直す所と短い案を出す() {
        Result ok = bank("架空中央都市開発銀行本");
        assertThat(ok.issues()).isEmpty();
        Result r = bank("架空中央都市信用金庫本店");
        assertThat(r.issues()).hasSize(1);
        EtaxIssue issue = r.issues().get(0);
        assertThat(issue.code()).isEqualTo(Code.DETAIL_TOO_LONG);
        assertThat(issue.args()).containsExactly("HOI010", "架空中央都市信用金庫本店", "金融機関名", "架空中央都市信用金庫本店", 12, 11,
                "架空中央都市（信）本店");
        assertThat(r.sections().get(0).rows().get(0).values().get(2)).isEqualTo("架空中央都市信用金庫本店");
        assertThat(bank("髙橋銀行").issues()).extracting(EtaxIssue::code).containsExactly(Code.DETAIL_CHAR);
    }

    @Test
    void 源泉所得税の預り金は月ごとの行で内訳にし合計が違えば止める() {
        List<Balance> balances = List.of(partner("2160", "架空税務署", "30000"));
        Input route = new Input(1L, 0, "10-1", key("2160", "架空税務署"), Map.of(), false, "10-2");
        Input salary = new Input(2L, 0, "10-2", null, Map.of(3, "5", 4, "9", 5, "3", 6, "1", 7, "20000"), false, null);
        Input fee = new Input(3L, 0, "10-2", null, Map.of(3, "5", 4, "9", 5, "3", 6, "3", 7, "10000"), false, null);
        Account account = account("2160", "預り金", "HOI100-1");
        Result r = build("HOI100", balances, List.of(route, salary, fee), account);
        assertThat(r.issues()).isEmpty();
        assertThat(csv(r)).isEqualTo("10-2,0,5,9,3,1,20000\r\n10-2,0,5,9,3,3,10000\r\n");
        assertThat(HoiReader.verify(r.csv(), r.form(), new BigDecimal("30000"))).isEmpty();
        assertThat(build("HOI100", balances, List.of(route, salary), account).issues()).extracting(EtaxIssue::code)
                .contains(Code.DETAIL_ROUTE_MISMATCH, Code.DETAIL_TOTAL_MISMATCH);
        // 振り分けていないのに行だけ足すと、二重になるため止める
        assertThat(build("HOI100", balances, List.of(salary), account).issues()).extracting(EtaxIssue::code)
                .contains(Code.DETAIL_ROUTE_MISMATCH);
    }

    @Test
    void 役員給与は役員報酬の科目と内訳に合うときだけ出し人件費は科目から作る() {
        List<Account> accounts = List.of(new Account("6110", "役員報酬", "HOI141-1", yen(6000000), yen(6000000)),
                new Account("6120", "給料手当", "HOI141-2", yen(3000000), yen(3000000)));
        Input ceo = new Input(1L, 0, "14-1", null, officer("01", "架空太郎", "01", "6000000", "6000000"), false, null);
        Result r = HoiBuilder.build(FORMS.get("HOI141"), accounts, List.of(), List.of(ceo), START, END);
        assertThat(r.issues()).isEmpty();
        assertThat(csv(r)).isEqualTo("14-1,0,01,,架空太郎,01,,1,6000000,,6000000,,,,\r\n"
                + "14-3,0,6000000,,3000000,,,,9000000,\r\n");
        assertThat(HoiReader.verify(r.csv(), r.form(), r.checkedTotal())).isEmpty();

        Input wrong = new Input(1L, 0, "14-1", null, officer("01", "架空太郎", "01", "6000001", "6000000"), false, null);
        assertThat(HoiBuilder.build(FORMS.get("HOI141"), accounts, List.of(), List.of(wrong), START, END).issues())
                .extracting(EtaxIssue::code).contains(Code.DETAIL_PARTS_MISMATCH, Code.DETAIL_TOTAL_MISMATCH);

        // 使用人職務分を給料手当に付けている役員は、その分を除いて役員報酬と合えばよい
        Map<Integer, String> both = officer("04", "架空次郎", "11", "1500000", "1000000");
        both.put(10, "500000");
        Input ceo5 = new Input(1L, 0, "14-1", null, officer("01", "架空太郎", "01", "5000000", "5000000"), false, null);
        Input second = new Input(2L, 0, "14-2", null, both, false, null);
        Input family = new Input(3L, 0, "14-3", HoiBuilder.PAYROLL_KEY, Map.of(6, "3000001"), false, null);
        Result mixed = HoiBuilder.build(FORMS.get("HOI141"), accounts, List.of(), List.of(ceo5, second), START, END);
        assertThat(mixed.issues()).isEmpty();
        assertThat(csv(mixed)).contains("14-2,1,,,,,,,1500000,500000,1000000,,,,\r\n");
        assertThat(HoiBuilder.build(FORMS.get("HOI141"), accounts, List.of(), List.of(ceo5, second, family), START, END)
                .issues()).extracting(EtaxIssue::code).containsExactly(Code.DETAIL_FAMILY_OVER);
    }

    @Test
    void 地代家賃は支払対象期間の初期値が会計期間で実在しない日付は止める() {
        List<Balance> balances = List.of(new Balance("6210", "6210|N:架空不動産", Map.of("貸主の名称（氏名）", "架空不動産"),
                new BigDecimal("1200000")));
        Account account = account("6210", "地代家賃", "HOI150-1");
        Result r = build("HOI150", balances, List.of(), account);
        assertThat(r.issues()).isEmpty();
        assertThat(csv(r)).isEqualTo("15-1,0,,,,,,架空不動産,,5,8,4,1,5,9,3,31,1200000,\r\n");
        assertThat(r.notices()).extracting(EtaxIssue::code).containsOnly(Code.DETAIL_BLANK).hasSize(3);
        Input bad = new Input(1L, 0, "15-1", "6210|N:架空不動産", Map.of(16, "2", 17, "30"), false, null);
        assertThat(build("HOI150", balances, List.of(bad), account).issues()).extracting(EtaxIssue::code)
                .containsExactly(Code.DETAIL_DATE);
    }

    @Test
    void 帳簿と決算書が1円でも違えば止め相手の名前が無い残高は直す所に出す() {
        Account off = new Account("1130", "売掛金", "HOI030", yen(600000), yen(600001));
        Result r = HoiBuilder.build(FORMS.get("HOI030"), List.of(off), List.of(partner("1130", "", "600000")), List.of(),
                START, END);
        assertThat(r.issues()).extracting(EtaxIssue::code).containsExactlyInAnyOrder(Code.DETAIL_LEDGER_MISMATCH,
                Code.DETAIL_NAME_MISSING, Code.DETAIL_TOTAL_MISMATCH);
    }

    @ParameterizedTest
    @ValueSource(strings = {"HOI010", "HOI030", "HOI040", "HOI090", "HOI100", "HOI110", "HOI141", "HOI150", "HOI160"})
    void 残高も入力も無い様式はfileを作らず直す所も出さない(String code) {
        Result r = HoiBuilder.build(FORMS.get(code), List.of(), List.of(), List.of(), START, END);
        assertThat(r.hasRows()).isFalse();
        assertThat(r.csv()).isNull();
        assertThat(r.issues()).isEmpty();
    }

    /** 様式ごとに、全ての列を最大の長さまで入れたfileは通り、1文字でも超えると止まる。 */
    @ParameterizedTest
    @ValueSource(strings = {"HOI010", "HOI030", "HOI040", "HOI090", "HOI100", "HOI110", "HOI141", "HOI150", "HOI160"})
    void 全ての列の最大の長さは通り1文字超えると止まる(String code) {
        HoiForm form = FORMS.get(code);
        for (HoiForm.Section s : form.sections()) {
            for (EtaxFormColumn c : s.columns()) {
                if (c.getColumnNo() <= 2) {
                    continue;
                }
                assertThat(codes(c, longest(c, 0))).as(code + s.code() + c.getColumnName()).isEmpty();
                assertThat(codes(c, shortest(c))).as(code + s.code() + c.getColumnName()).isEmpty();
                assertThat(codes(c, longest(c, 1))).as(code + s.code() + c.getColumnName()).isNotEmpty();
            }
        }
    }

    @Test
    void 明細が無く合計だけのfileや順の違うfileは読み直しで見つける() {
        HoiForm form = FORMS.get("HOI030");
        assertThat(verify(form, "3,1,,,,,,600000,\r\n", 600000)).contains(Code.DETAIL_FILE_ROW);
        assertThat(verify(form, "3,0,売掛金,,,架空,,600000,\r\n", 600000)).containsExactly(Code.DETAIL_FILE_ROW);
        assertThat(verify(form, "3,1,,,,,,600000,\r\n3,0,売掛金,,,架空,,600000,\r\n", 600000)).contains(Code.DETAIL_FILE_ROW);
        assertThat(verify(form, "3,0,売掛金,,,架空,,600000\r\n3,1,,,,,,600000,\r\n", 600000)).contains(Code.DETAIL_FILE_ROW);
        assertThat(verify(form, "3,0,売掛金,,,架空,,\"600,000\",\r\n", 600000)).contains(Code.DETAIL_FILE_ROW);
        assertThat(verify(form, "3,0,売掛金,,,架空,,600000,\r\n3,1,,,,,,600000,\r\n", 600000)).isEmpty();
    }

    // ---- 部品 ----

    private static List<Code> verify(HoiForm form, String text, long expected) {
        return HoiReader.verify(text.getBytes(EtaxText.CSV_CHARSET), form, yen(expected)).stream().map(EtaxIssue::code).toList();
    }

    private static List<Code> codes(EtaxFormColumn c, String value) {
        List<Code> found = new ArrayList<>();
        HoiValues.check(c, HoiValues.normalize(c, value), (code, args) -> found.add(code));
        return found;
    }

    private static String longest(EtaxFormColumn c, int over) {
        int n = c.getMaxLength() + over;
        return switch (c.getDataType()) {
            case "ZENKAKU" -> "架".repeat(n);
            case "ACCOUNT_NO" -> over == 0 ? "1234567-123456" : "1".repeat(14);
            case "ERA", "CODE" -> over == 0 ? lastAllowed(c) : "98";
            case "YEAR" -> over == 0 ? "99" : "100";
            case "MONTH" -> over == 0 ? "12" : "13";
            case "DAY" -> over == 0 ? "31" : "32";
            case "RATE" -> over == 0 ? "1234.123" : "12345.1234";
            default -> "9".repeat(n);
        };
    }

    private static String shortest(EtaxFormColumn c) {
        return switch (c.getDataType()) {
            case "ZENKAKU" -> "架";
            case "REG_NO", "CORP_NO" -> "1".repeat(13);
            case "ERA", "CODE" -> lastAllowed(c);
            case "AMOUNT" -> "-1";
            default -> "1";
        };
    }

    private static String lastAllowed(EtaxFormColumn c) {
        String[] all = c.getAllowedValues().split(",");
        return all[all.length - 1].split(":")[0];
    }

    @Test
    void 還付金は摘要が長くて内容の列が空でも金額によらず書き空にしたことを知らせる() {
        String memo = "令和７年度　消費税及び地方消費税の確定申告に係る中間納付分の還付金";
        Balance refund = new Balance("7130", key("7130", "架空税務署"), Map.of(HoiRules.PARTNER, "架空税務署"),
                new BigDecimal("80000"), true, memo);
        Balance small = new Balance("7130", key("7130", "架空商店"), Map.of(HoiRules.PARTNER, "架空商店"),
                new BigDecimal("80000"), false, "とても長い摘要");
        Result r = build("HOI160", List.of(refund, small), List.of(), account("7130", "雑収入", "HOI160-1"));
        assertThat(statuses(r, 0)).containsExactly(Status.LISTED, Status.OMITTED);
        assertThat(r.sections().get(0).rows().get(0).amount()).isEqualByComparingTo("80000");
        assertThat(r.notices()).singleElement().satisfies(n -> {
            assertThat(n.code()).isEqualTo(Code.DETAIL_MEMO_DROPPED);
            assertThat(n.args()).contains("架空税務署", memo);
        });
        // 内容を入れれば、知らせは消える
        int no = FORMS.get("HOI160").sections().get(0).index("取引の内容") + 1;
        Result filled = build("HOI160", List.of(refund), List.of(new Input(1L, 0, "16-1", refund.key(),
                Map.of(no, "消費税の還付金"), false, null)), account("7130", "雑収入", "HOI160-1"));
        assertThat(filled.notices()).isEmpty();
    }

    @Test
    void 当たる帳簿の行が無くなった補いは書かずに画面へ出して知らせる() {
        Balance now = new Balance("1160", "1160|ID:7", Map.of(HoiRules.PARTNER, "架空役員"), new BigDecimal("300000"));
        Input old = new Input(5L, 2, "4-1", key("1160", "架空役員"), Map.of(), true, null);
        Result r = build("HOI040", List.of(now), List.of(old), account("1160", "仮払金", "HOI040-1"));
        assertThat(r.issues()).isEmpty();
        assertThat(r.notices()).containsExactly(EtaxIssue.of(Code.DETAIL_INPUT_UNUSED, "HOI040", "4-1", "1160", "架空役員"));
        Row unused = r.sections().get(0).rows().stream().filter(x -> x.status() == Status.UNUSED).findFirst().orElseThrow();
        assertThat(unused.id()).isEqualTo(5L);
        assertThat(unused.version()).isEqualTo(2);
        assertThat(unused.written()).isFalse();
        assertThat(csv(r)).doesNotContain("架空役員");
        assertThat(HoiReader.verify(r.csv(), r.form(), new BigDecimal("300000"))).isEmpty();
    }

    @Test
    void 残高が0になった相手の補いは画面に出し書き方の指定がある物だけ知らせる() {
        List<Balance> balances = List.of(partner("1160", "架空役員", "0"), partner("1160", "架空役員（新）", "300000"),
                partner("1160", "架空精算済", "0"), partner("1160", "架空未入力", "0"));
        Input always = new Input(5L, 2, "4-1", key("1160", "架空役員"), Map.of(), true, null);
        Input plain = new Input(6L, 0, "4-1", key("1160", "架空精算済"), Map.of(8, "取引先"), false, null);
        Result r = build("HOI040", balances, List.of(always, plain), account("1160", "仮払金", "HOI040-1"));
        assertThat(r.issues()).isEmpty();
        assertThat(r.sections().get(0).rows().stream().filter(x -> x.status() == Status.UNUSED).map(Row::id))
                .containsExactlyInAnyOrder(5L, 6L);
        assertThat(r.notices()).containsExactly(EtaxIssue.of(Code.DETAIL_INPUT_SETTLED, "HOI040", "4-1", "1160", "架空役員"));
        // fileは、補いが無い時と1文字も変わらない
        assertThat(csv(r)).isEqualTo(csv(build("HOI040", balances, List.of(), account("1160", "仮払金", "HOI040-1"))));

        // 足した行で内訳にする指定も知らせる
        Result routed = build("HOI100", List.of(partner("1000", "x", "0"), new Balance("2150", key("2150", "架空税務署"),
                        Map.of(HoiRules.PARTNER, "架空税務署"), BigDecimal.ZERO)),
                List.of(new Input(7L, 0, "10-1", key("2150", "架空税務署"), Map.of(), false, "10-2")),
                account("2150", "預り金", "HOI100-1"));
        assertThat(routed.notices()).extracting(EtaxIssue::code).containsExactly(Code.DETAIL_INPUT_SETTLED);
        assertThat(routed.issues()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "別の科目"})
    void 帳簿から作る行の科目は人が入れた値で変わらない(String value) {
        Input input = new Input(1L, 0, "3", key("1130", "架空顧客"), Map.of(3, value, 7, "架空の所在地"), false, null);
        Input small = new Input(2L, 0, "3", key("1130", "架空少額６"), Map.of(3, value), false, null);
        List<Balance> balances = new ArrayList<>(List.of(partner("1130", "架空顧客", "600000")));
        for (int i = 1; i <= 6; i++) {
            balances.add(partner("1130", "架空少額" + i, "1000"));
        }
        balances.set(6, partner("1130", "架空少額６", "1"));
        Result r = build("HOI030", balances, List.of(input, small), account("1130", "売掛金", "HOI030"));
        assertThat(FORMS.get("HOI030").sections().get(0).columns().get(2).getColumnName()).isEqualTo("科目");
        assertThat(r.sections().get(0).rows().stream().filter(x -> x.status() != Status.TOTAL).map(x -> x.values().get(2)))
                .containsOnly("売掛金");
        assertThat(r.sections().get(0).rows().stream().filter(x -> x.status() == Status.REST)).hasSize(1);
        assertThat(csv(r)).contains("架空の所在地");
    }

    @ParameterizedTest
    @ValueSource(strings = {"1e999999999", "1E9", "-1e-999999999", "１ｅ９９９９９９９９９", "."})
    void 指数の形の額は展開せずに形の間違いとして知らせる(String raw) {
        Result r = build("HOI141", List.of(), List.of(new Input(1L, 0, "14-1", null,
                officer("01", "架空太郎", "01", raw, raw), false, null)), account("6110", "役員報酬", "HOI141-1"));
        assertThat(r.issues()).extracting(EtaxIssue::code).contains(Code.DETAIL_FORMAT);
    }

    private static Map<Integer, String> officer(String title, String name, String relation, String pay, String fixed) {
        return new HashMap<>(Map.of(3, title, 5, name, 6, relation, 8, "1", 9, pay, 11, fixed));
    }

    private static Result bank(String name) {
        return build("HOI010", List.of(new Balance("1120", "1120|ID:1", Map.of("金融機関名", name, "支店名", "本店", "種類", "普通預金",
                "口座番号", "0000001"), new BigDecimal("500000"))), List.of(), account("1120", "普通預金", "HOI010"));
    }

    private static Balance partner(String code, String name, String amount) {
        String column = "2210".equals(code) ? "借入先・名称（氏名）" : HoiRules.PARTNER;
        return new Balance(code, key(code, name), Map.of(column, name), new BigDecimal(amount));
    }

    private static Balance misc(String name, String content, String amount) {
        return new Balance("7130", key("7130", name), Map.of(HoiRules.PARTNER, name, "取引の内容", content), new BigDecimal(amount));
    }

    private static String key(String code, String name) {
        return code + "|N:" + name;
    }

    private static Account account(String code, String name, String type) {
        return new Account(code, name, type, null, null);
    }

    /** 帳簿と決算書の額は、残高の合計にする。 */
    private static Result build(String form, List<Balance> balances, List<Input> inputs, Account account) {
        BigDecimal total = balances.stream().map(Balance::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        return HoiBuilder.build(FORMS.get(form),
                List.of(new Account(account.code(), account.name(), account.detailType(), total, total)), balances, inputs,
                START, END);
    }

    private static List<Status> statuses(Result r, int section) {
        return r.sections().get(section).rows().stream().map(Row::status).toList();
    }

    private static String csv(Result r) {
        return new String(r.csv(), EtaxText.CSV_CHARSET);
    }

    private static BigDecimal yen(long value) {
        return BigDecimal.valueOf(value);
    }
}
