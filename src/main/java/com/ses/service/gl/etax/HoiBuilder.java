package com.ses.service.gl.etax;

import com.ses.entity.gl.EtaxFormColumn;
import com.ses.service.gl.etax.EtaxIssue.Code;
import com.ses.service.gl.etax.HoiRules.Rule;
import com.ses.service.gl.etax.HoiRules.SectionRule;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 勘定科目内訳明細書の1様式を、帳簿の相手先ごとの残高と、人が入れた値から作る（AC-14 #1578）。
 *
 * <p>帳簿から作る行の額は常に帳簿の額で、人は変えられない。人が入れられるのは、相手先の名前・所在地などの額でない列と、
 * 帳簿に無い内訳（役員給与・源泉所得税の月ごとなど）の行だけ。明細の合計が決算書の科目の額と1円でも違えば出さない。</p>
 */
public final class HoiBuilder {

    /**
     * 帳簿の、科目と相手先ごとの残高（科目の本来の側を正にする）。text は {@link HoiRules} の列名ごとの初期値。
     *
     * @param refund 摘要に「還付」がある仕訳を含む。短くする前の全部の摘要で決める
     * @param droppedMemo 長い・使えない文字があるため、初期値に入れなかった摘要。無ければ空
     */
    public record Balance(String accountCode, String key, Map<String, String> text, BigDecimal amount, boolean refund,
                          String droppedMemo) {

        public Balance(String accountCode, String key, Map<String, String> text, BigDecimal amount) {
            this(accountCode, key, text, amount, false, "");
        }
    }

    /** 対象の科目。ledger は帳簿から集めた額、statement は決算書の額。 */
    public record Account(String code, String name, String detailType, BigDecimal ledger, BigDecimal statement) {
    }

    /** 人が入れた値。sourceKey が null なら人が足した行。values は項番ごと。 */
    public record Input(Long id, Integer version, String section, String sourceKey, Map<Integer, String> values,
                        boolean always, String route) {
    }

    public enum Status {
        /** 1行ずつ書く。 */
        LISTED,
        /** 一括の行に入れる。 */
        GROUPED,
        /** 人が足した行で内訳にする。 */
        ROUTED,
        /** 金額が小さく、書かなくてよい。 */
        OMITTED,
        /** 一括の行。 */
        REST,
        /** 合計の行。 */
        TOTAL,
        /** 当たる帳簿の行が無くなった、または残高が0になった、人が入れた補い。fileには書かない。 */
        UNUSED
    }

    public record Row(Status status, Long id, Integer version, String sourceKey, List<String> values,
                      BigDecimal amount, boolean always, String route) {

        /** fileに書く行か。 */
        public boolean written() {
            return status == Status.LISTED || status == Status.REST || status == Status.TOTAL;
        }
    }

    public record SectionResult(HoiForm.Section section, List<Row> rows) {
    }

    /** checkedTotal は明細の合計、accountTotal は決算書の額（比べる科目が無い様式は null）。 */
    public record Result(HoiForm form, List<Account> accounts, List<SectionResult> sections, List<EtaxIssue> issues,
                         List<EtaxIssue> notices, BigDecimal checkedTotal, BigDecimal accountTotal) {

        public boolean hasRows() {
            return sections.stream().anyMatch(s -> s.rows().stream().anyMatch(Row::written));
        }

        /** 書く行が無い様式は null（付けなくてよい）。 */
        public byte[] csv() {
            if (!hasRows()) {
                return null;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            sections.forEach(s -> s.rows().stream().filter(Row::written).forEach(r ->
                    out.writeBytes((String.join(",", r.values()) + "\r\n").getBytes(EtaxText.CSV_CHARSET))));
            return out.toByteArray();
        }
    }

    private final HoiForm form;
    private final List<Account> accounts;
    private final List<Balance> balances;
    private final List<Input> inputs;
    private final LocalDate start;
    private final LocalDate end;
    private final List<EtaxIssue> issues = new ArrayList<>();
    private final List<EtaxIssue> notices = new ArrayList<>();

    private HoiBuilder(HoiForm form, List<Account> accounts, List<Balance> balances, List<Input> inputs,
                       LocalDate start, LocalDate end) {
        this.form = form;
        this.accounts = accounts.stream()
                .filter(a -> a.detailType() != null && a.detailType().startsWith(form.code())).toList();
        this.balances = balances;
        this.inputs = inputs;
        this.start = start;
        this.end = end;
    }

    public static Result build(HoiForm form, List<Account> accounts, List<Balance> balances, List<Input> inputs,
                               LocalDate start, LocalDate end) {
        return new HoiBuilder(form, accounts, balances, inputs, start, end).build();
    }

    private Result build() {
        accounts.stream().filter(a -> a.ledger().compareTo(a.statement()) != 0).forEach(a ->
                issues.add(EtaxIssue.of(Code.DETAIL_LEDGER_MISMATCH, form.code(), a.code(), a.name(),
                        a.ledger().toPlainString(), a.statement().toPlainString())));

        Map<String, List<Row>> automatic = new LinkedHashMap<>();
        Map<String, BigDecimal> routed = new HashMap<>();
        for (HoiForm.Section s : form.sections()) {
            SectionRule rule = HoiRules.of(form.code(), s.code());
            List<Row> rows = rule.detailType() == null ? List.of() : automatic(s, rule);
            rows.stream().filter(r -> r.status() == Status.ROUTED)
                    .forEach(r -> routed.merge(r.route(), r.amount(), BigDecimal::add));
            automatic.put(s.code(), rows);
        }

        List<SectionResult> sections = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        for (HoiForm.Section s : form.sections()) {
            SectionRule rule = HoiRules.of(form.code(), s.code());
            List<Row> rows = new ArrayList<>(automatic.get(s.code()));
            List<Row> manual = "14-3".equals(s.code()) ? payroll(s) : manual(s, rule);
            if (!rule.unchecked()) {
                BigDecimal expected = routed.getOrDefault(s.code(), BigDecimal.ZERO);
                BigDecimal actual = sum(manual);
                if (actual.compareTo(expected) != 0) {
                    issues.add(EtaxIssue.of(Code.DETAIL_ROUTE_MISMATCH, form.code(), s.code(), s.name(),
                            actual.toPlainString(), expected.toPlainString()));
                }
                total = total.add(actual).add(sum(rows.stream().filter(r -> r.written()
                        || r.status() == Status.OMITTED).toList()));
            }
            int rest = (int) rows.stream().filter(r -> r.status() == Status.LISTED).count();
            rows.addAll(rest, manual);
            if (s.hasTotalRow() && rows.stream().anyMatch(Row::written)) {
                rows.add(totalRow(s, rule, rows));
            }
            sections.add(new SectionResult(s, rows));
        }

        BigDecimal expected = accounts.stream().map(Account::statement).reduce(BigDecimal.ZERO, BigDecimal::add);
        if ("HOI141".equals(form.code())) {
            expected = statement("HOI141-1");
            total = officers(sections, expected);
        } else if (total.compareTo(expected) != 0) {
            issues.add(EtaxIssue.of(Code.DETAIL_TOTAL_MISMATCH, form.code(), total.toPlainString(),
                    expected.toPlainString()));
        }
        return new Result(form, accounts, sections, issues.stream().distinct().toList(),
                notices.stream().distinct().toList(), total, expected);
    }

    // ---- 帳簿から作る行 ----

    private List<Row> automatic(HoiForm.Section s, SectionRule rule) {
        List<Account> targets = accounts.stream().filter(a -> rule.detailType().equals(a.detailType())).toList();
        Map<String, Input> supplements = new HashMap<>();
        inputs.stream().filter(i -> i.sourceKey() != null && i.section().equals(s.code()))
                .forEach(i -> supplements.put(i.sourceKey(), i));

        List<Row> rows = new ArrayList<>();
        Map<String, Account> byKey = new HashMap<>();
        Map<String, Balance> sources = new HashMap<>();
        for (Account a : targets) {
            for (Balance b : balances) {
                if (b.accountCode().equals(a.code())) {
                    sources.put(b.key(), b);
                }
                Input input = supplements.get(b.key());
                boolean zero = b.amount().signum() == 0;
                if (!b.accountCode().equals(a.code()) || (zero && rule.interest() == null)) {
                    continue;
                }
                byKey.put(b.key(), a);
                rows.add(candidate(s, rule, a, b, input));
            }
        }
        List<Row> result = select(s, rule, rows, sources);
        result.stream().filter(r -> r.status() == Status.LISTED).forEach(r -> {
            check(s, rule, r);
            named(s, rule, r, byKey.get(r.sourceKey()));
            String dropped = sources.get(r.sourceKey()).droppedMemo();
            if (!dropped.isEmpty() && value(s, r, rule.memo()).isEmpty()) {
                notices.add(EtaxIssue.of(Code.DETAIL_MEMO_DROPPED, form.code(), label(s, rule, r), rule.memo(), dropped));
            }
        });
        result.sort(Comparator.comparingInt((Row r) -> r.status().ordinal())
                .thenComparingInt(r -> targets.indexOf(byKey.get(r.sourceKey())))
                .thenComparing(r -> r.amount().abs(), Comparator.reverseOrder()));

        List<Row> all = new ArrayList<>(result);
        int listed = (int) result.stream().filter(r -> r.status() == Status.LISTED).count();
        List<Row> rest = new ArrayList<>();
        // 科目の列がある様式は科目ごとに、無い様式はまとめて1行の「その他」にする
        Map<String, List<Row>> grouped = new LinkedHashMap<>();
        result.stream().filter(r -> r.status() == Status.GROUPED).forEach(r -> grouped.computeIfAbsent(
                value(s, r, rule.account()), k -> new ArrayList<>()).add(r));
        grouped.forEach((account, members) -> {
            Row row = restRow(s, rule, account, members);
            if (row != null) {
                rest.add(row);
            }
        });
        all.addAll(listed, rest);
        // 残高が0の相手は行を作らない（利息の列がある区分は作る）。その補いも、使われないことが分かるように出す（#1619）
        supplements.values().stream().filter(i -> !byKey.containsKey(i.sourceKey()))
                .sorted(Comparator.comparing(Input::sourceKey))
                .forEach(i -> all.add(unused(s, rule, i, sources.get(i.sourceKey()))));
        return all;
    }

    /**
     * 相手の番号や名前が変わったり、残高が0になったりすると、入れた補いの当たる行が無くなる。黙って捨てず、画面に出して
     * 消せるようにする。
     *
     * @param settled 残高が0になった相手。帳簿に相手そのものが無ければ null。精算が終わっただけの相手を毎期知らせると
     *                大事な知らせが埋もれるため、書き方を変える指定（金額によらず書く・足した行で内訳）がある時だけ知らせる
     */
    private Row unused(HoiForm.Section s, SectionRule rule, Input input, Balance settled) {
        String[] v = blank(s, "0");
        if (settled != null) {
            settled.text().forEach((column, value) -> put(s, v, column, value));
        }
        overlay(s, rule, v, input.values());
        Row row = new Row(Status.UNUSED, input.id(), input.version(), input.sourceKey(), finish(s, v), BigDecimal.ZERO,
                input.always(), input.route());
        // 鍵は「科目|N:名前」「科目|種類:番号」「科目|S:摘要のhash」
        String[] key = input.sourceKey().split("\\|", 2);
        String name = value(s, row, rule.name());
        if (name.isEmpty() && key.length == 2 && key[1].startsWith("N:")) {
            name = key[1].substring(2);
        }
        if (settled == null) {
            notices.add(EtaxIssue.of(Code.DETAIL_INPUT_UNUSED, form.code(), s.code(), key[0], name.isEmpty() ? "-" : name));
        } else if (input.always() || (input.route() != null && !input.route().isBlank())) {
            notices.add(EtaxIssue.of(Code.DETAIL_INPUT_SETTLED, form.code(), s.code(), key[0], name.isEmpty() ? "-" : name));
        }
        return row;
    }

    private Row candidate(HoiForm.Section s, SectionRule rule, Account a, Balance b, Input input) {
        String[] v = blank(s, "0");
        b.text().forEach((column, value) -> put(s, v, column, value));
        put(s, v, rule.account(), a.name());
        put(s, v, rule.amount(), b.amount().toPlainString());
        if ("15-1".equals(s.code())) {
            period(s, v);
        }
        if (input != null) {
            overlay(s, rule, v, input.values());
        }
        String route = input == null || input.route() == null || form.section(input.route()) == null ? null : input.route();
        return new Row(route == null ? Status.LISTED : Status.ROUTED, input == null ? null : input.id(),
                input == null ? null : input.version(), b.key(), finish(s, v), b.amount(),
                input != null && input.always(), route);
    }

    /** 書く行・一括にする行・書かなくてよい行に分ける。 */
    private List<Row> select(HoiForm.Section s, SectionRule rule, List<Row> rows, Map<String, Balance> sources) {
        List<Row> open = rows.stream().filter(r -> r.status() != Status.ROUTED).toList();
        Set<String> listed = new HashSet<>();
        for (Row r : open) {
            BigDecimal size = r.amount().abs();
            boolean list = r.always() || switch (rule.rule()) {
                case ALL -> r.amount().signum() != 0;
                case FIFTY, FIFTY_OR_TOP_FIVE -> size.compareTo(HoiRules.FIFTY) >= 0;
                case TEN_ONLY -> size.compareTo(HoiRules.TEN) >= 0 || sources.get(r.sourceKey()).refund()
                        || value(s, r, rule.memo()).contains(HoiRules.REFUND);
                case MANUAL -> false;
            };
            if (rule.interest() != null && number(value(s, r, rule.interest())).compareTo(HoiRules.INTEREST) >= 0
                    && r.amount().signum() == 0) {
                list = true;
            }
            if (list) {
                listed.add(r.sourceKey());
            }
        }
        if (rule.rule() == Rule.FIFTY_OR_TOP_FIVE && open.stream()
                .filter(r -> r.amount().abs().compareTo(HoiRules.FIFTY) >= 0).count() < HoiRules.TOP) {
            // 相手の名前が帳簿に無い少額の行は、名前を入れるまで一括に残す
            open.stream().filter(r -> r.amount().signum() != 0 && identified(s, rule, r))
                    .sorted(Comparator.comparing((Row r) -> r.amount().abs()).reversed())
                    .limit(HoiRules.TOP).forEach(r -> listed.add(r.sourceKey()));
        }
        Status other = rule.rule() == Rule.TEN_ONLY ? Status.OMITTED : Status.GROUPED;
        return new ArrayList<>(rows.stream().map(r -> r.status() == Status.ROUTED || listed.contains(r.sourceKey()) ? r
                : new Row(other, r.id(), r.version(), r.sourceKey(), r.values(), r.amount(), r.always(), null)).toList());
    }

    private Row restRow(HoiForm.Section s, SectionRule rule, String account, List<Row> members) {
        BigDecimal amount = sum(members);
        String[] v = blank(s, "0");
        put(s, v, rule.account(), account);
        put(s, v, rule.name(), "その他");
        put(s, v, rule.amount(), amount.toPlainString());
        BigDecimal interest = BigDecimal.ZERO;
        if (rule.interest() != null) {
            interest = members.stream().map(r -> number(value(s, r, rule.interest()))).reduce(BigDecimal.ZERO, BigDecimal::add);
            put(s, v, rule.interest(), interest.signum() == 0 ? "" : interest.toPlainString());
        }
        if (amount.signum() == 0 && interest.signum() == 0) {
            return null;
        }
        Row row = new Row(Status.REST, null, null, null, finish(s, v), amount, false, null);
        check(s, rule, row);
        return row;
    }

    private void named(HoiForm.Section s, SectionRule rule, Row r, Account a) {
        if (!identified(s, rule, r) && rule.rule() == Rule.TEN_ONLY && r.sourceKey().contains("|FIXED_ASSET:")) {
            // 固定資産の除却には相手がいない。売却には買主がいるため、止めずに知らせる
            notices.add(EtaxIssue.of(Code.DETAIL_BLANK, form.code(), value(s, r, rule.memo()).isEmpty() ? a.name()
                    : value(s, r, rule.memo()), rule.name()));
        } else if (!identified(s, rule, r)) {
            issues.add(EtaxIssue.of(Code.DETAIL_NAME_MISSING, form.code(), a.code(), a.name(), rule.name(),
                    r.amount().toPlainString()));
        }
        if ("15-1".equals(s.code()) || rule.interest() != null) {
            // 国税庁の決まりでは必須でないため、出力は止めずに知らせる
            List.of("地代・家賃の区分", "借地（借家）物件の用途", "所在地", "利率").stream()
                    .filter(c -> s.index(c) >= 0 && value(s, r, c).isEmpty())
                    .forEach(c -> notices.add(EtaxIssue.of(Code.DETAIL_BLANK, form.code(), label(s, rule, r), c)));
            if (rule.interest() != null && value(s, r, rule.interest()).isEmpty()) {
                notices.add(EtaxIssue.of(Code.DETAIL_BLANK, form.code(), label(s, rule, r), rule.interest()));
            }
        }
    }

    private static boolean identified(HoiForm.Section s, SectionRule rule, Row r) {
        return rule.name() == null || !value(s, r, rule.name()).isEmpty() || !value(s, r, HoiRules.REG_NO).isEmpty()
                || !value(s, r, HoiRules.CORP_NO).isEmpty();
    }

    // ---- 人が足した行 ----

    private List<Row> manual(HoiForm.Section s, SectionRule rule) {
        List<Row> rows = new ArrayList<>();
        for (Input input : inputs) {
            if (input.sourceKey() != null || !input.section().equals(s.code())) {
                continue;
            }
            String[] v = blank(s, "0");
            if ("15-1".equals(s.code())) {
                period(s, v);
            }
            for (int i = 2; i < v.length; i++) {
                String value = input.values().get(s.columns().get(i).getColumnNo());
                if (value != null) {
                    v[i] = value;
                }
            }
            List<String> values = finish(s, v);
            Row row = new Row(Status.LISTED, input.id(), input.version(), null, values,
                    number(values.get(s.index(rule.amount()))), false, null);
            if (values.get(s.index(rule.amount())).isEmpty()) {
                issues.add(EtaxIssue.of(Code.DETAIL_REQUIRED, form.code(), label(s, rule, row), rule.amount()));
            }
            if (!identified(s, rule, row)) {
                issues.add(EtaxIssue.of(Code.DETAIL_REQUIRED, form.code(), s.name(), rule.name()));
            }
            check(s, rule, row);
            rows.add(row);
        }
        return rows;
    }

    /** 14-3 人件費の内訳。総額は決算書の科目から、代表者及びその家族分は人が入れた値から作る。 */
    private List<Row> payroll(HoiForm.Section s) {
        BigDecimal officer = statement("HOI141-1");
        BigDecimal employee = statement("HOI141-2");
        BigDecimal labor = statement("HOI141-3");
        if (officer.signum() == 0 && employee.signum() == 0 && labor.signum() == 0) {
            return List.of();
        }
        Input input = inputs.stream().filter(i -> i.section().equals(s.code())).findFirst().orElse(null);
        Map<Integer, String> in = input == null ? Map.of() : input.values();
        String[] v = blank(s, "0");
        BigDecimal[] totals = {officer, employee, labor};
        BigDecimal family = BigDecimal.ZERO;
        for (int i = 0; i < totals.length; i++) {
            int col = 2 + i * 2;
            v[col] = totals[i].signum() == 0 ? "" : totals[i].toPlainString();
            String part = HoiValues.normalize(s.columns().get(col + 1), in.get(s.columns().get(col + 1).getColumnNo()));
            v[col + 1] = part;
            family = family.add(number(part));
            if (number(part).compareTo(totals[i]) > 0) {
                issues.add(EtaxIssue.of(Code.DETAIL_FAMILY_OVER, form.code(), s.columns().get(col + 1).getColumnName(),
                        part, totals[i].toPlainString()));
            }
        }
        BigDecimal all = officer.add(employee).add(labor);
        v[8] = all.toPlainString();
        v[9] = family.signum() == 0 ? "" : family.toPlainString();
        Row row = new Row(Status.LISTED, input == null ? null : input.id(), input == null ? null : input.version(),
                PAYROLL_KEY, finish(s, v), all, false, null);
        check(s, HoiRules.of(form.code(), s.code()), row);
        return List.of(row);
    }

    /** 14-3 の1行の鍵。 */
    public static final String PAYROLL_KEY = "PAYROLL";

    /** 役員給与の計が、役員報酬の科目と合うか。使用人職務分は、給料手当の科目に付けていることもある。 */
    private BigDecimal officers(List<SectionResult> sections, BigDecimal expected) {
        BigDecimal pay = BigDecimal.ZERO;
        BigDecimal employeePart = BigDecimal.ZERO;
        for (SectionResult r : sections) {
            HoiForm.Section s = r.section();
            if (s.index(HoiRules.OFFICER_PAY) < 0) {
                continue;
            }
            SectionRule rule = HoiRules.of(form.code(), s.code());
            for (Row row : r.rows()) {
                if (row.status() != Status.LISTED) {
                    continue;
                }
                pay = pay.add(row.amount());
                employeePart = employeePart.add(number(value(s, row, HoiRules.EMPLOYEE_PART)));
                BigDecimal parts = BigDecimal.ZERO;
                for (EtaxFormColumn c : s.columns()) {
                    if (c.getColumnName().startsWith("左の内訳")) {
                        parts = parts.add(number(value(s, row, c.getColumnName())));
                    }
                }
                if (parts.compareTo(row.amount()) != 0) {
                    issues.add(EtaxIssue.of(Code.DETAIL_PARTS_MISMATCH, form.code(), label(s, rule, row),
                            parts.toPlainString(), row.amount().toPlainString()));
                }
            }
        }
        if (pay.compareTo(expected) != 0 && pay.subtract(employeePart).compareTo(expected) != 0) {
            issues.add(EtaxIssue.of(Code.DETAIL_TOTAL_MISMATCH, form.code(), pay.toPlainString(),
                    expected.toPlainString()));
        }
        return pay;
    }

    private BigDecimal statement(String detailType) {
        return accounts.stream().filter(a -> detailType.equals(a.detailType())).map(Account::statement)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    // ---- 値 ----

    private Row totalRow(HoiForm.Section s, SectionRule rule, List<Row> rows) {
        String[] v = blank(s, "1");
        for (int i = 2; i < v.length; i++) {
            EtaxFormColumn c = s.columns().get(i);
            if (c.inTotalRow() && "AMOUNT".equals(c.getDataType())) {
                int col = i;
                List<String> filled = rows.stream().filter(Row::written).map(r -> r.values().get(col))
                        .filter(x -> !x.isEmpty()).toList();
                v[i] = filled.isEmpty() ? "" : filled.stream().map(HoiBuilder::number)
                        .reduce(BigDecimal.ZERO, BigDecimal::add).toPlainString();
            }
        }
        List<String> values = finish(s, v);
        Row row = new Row(Status.TOTAL, null, null, null, values, number(values.get(s.index(rule.amount()))), false, null);
        check(s, rule, row);
        return row;
    }

    private static String[] blank(HoiForm.Section s, String kind) {
        String[] v = new String[s.columns().size()];
        java.util.Arrays.fill(v, "");
        v[0] = s.code();
        v[1] = kind;
        return v;
    }

    private static void put(HoiForm.Section s, String[] v, String column, String value) {
        int i = column == null ? -1 : s.index(column);
        if (i >= 0 && value != null) {
            v[i] = value;
        }
    }

    /** 地代家賃の支払対象期間の初期値は、会計期間。 */
    private void period(HoiForm.Section s, String[] v) {
        int i = s.index("支払対象期間・開始・元号");
        List<String> from = HoiValues.era(start);
        List<String> to = HoiValues.era(end);
        for (int k = 0; k < 4; k++) {
            v[i + k] = from.get(k);
            v[i + 4 + k] = to.get(k);
        }
    }

    /** 帳簿から作る行で、人が変えられない列か。額と科目は帳簿の値をそのまま書く（#1620）。 */
    static boolean fromLedger(SectionRule rule, EtaxFormColumn c) {
        return c.getColumnName().equals(rule.amount()) || c.getColumnName().equals(rule.account());
    }

    /** 人が入れた値を重ねる。空の値は、初期値を消したもの。帳簿の額と科目の列は変えない。 */
    private static void overlay(HoiForm.Section s, SectionRule rule, String[] v, Map<Integer, String> values) {
        for (int i = 2; i < v.length; i++) {
            EtaxFormColumn c = s.columns().get(i);
            String value = values.get(c.getColumnNo());
            if (value != null && !fromLedger(rule, c)) {
                v[i] = value;
            }
        }
    }

    /** 書ける形にそろえる。登録番号と法人番号は、どちらか1つだけ書く。 */
    private static List<String> finish(HoiForm.Section s, String[] v) {
        List<String> result = new ArrayList<>();
        for (int i = 0; i < v.length; i++) {
            result.add(i < 2 ? v[i] : HoiValues.normalize(s.columns().get(i), v[i]));
        }
        int reg = s.index(HoiRules.REG_NO);
        int corp = s.index(HoiRules.CORP_NO);
        if (reg >= 0 && corp >= 0 && !result.get(reg).isEmpty()) {
            result.set(corp, "");
        }
        return result;
    }

    private void check(HoiForm.Section s, SectionRule rule, Row row) {
        String label = label(s, rule, row);
        List<String> date = new ArrayList<>();
        String dateName = "";
        for (int i = 2; i < row.values().size(); i++) {
            EtaxFormColumn c = s.columns().get(i);
            HoiValues.check(c, row.values().get(i), (code, args) -> {
                List<Object> all = new ArrayList<>(List.of(form.code(), label));
                all.addAll(args);
                issues.add(new EtaxIssue(code, all));
            });
            boolean part = List.of("YEAR", "MONTH", "DAY").contains(c.getDataType());
            if (!part && !date.isEmpty()) {
                checkDate(label, dateName, date);
            }
            if ("ERA".equals(c.getDataType())) {
                dateName = c.getColumnName().replaceFirst("・元号$", "");
            }
            if (part || "ERA".equals(c.getDataType())) {
                date.add(row.values().get(i));
            }
        }
        if (!date.isEmpty()) {
            checkDate(label, dateName, date);
        }
    }

    private void checkDate(String label, String name, List<String> date) {
        if (!HoiValues.dateOk(date)) {
            issues.add(EtaxIssue.of(Code.DETAIL_DATE, form.code(), label, name));
        }
        date.clear();
    }

    /** 直す所の文言に出す、行の呼び名。 */
    private static String label(HoiForm.Section s, SectionRule rule, Row r) {
        String name = rule.name() == null ? "" : value(s, r, rule.name());
        return name.isEmpty() ? s.name() : name;
    }

    private static String value(HoiForm.Section s, Row r, String column) {
        int i = column == null ? -1 : s.index(column);
        return i < 0 ? "" : r.values().get(i);
    }

    static BigDecimal number(String value) {
        return HoiValues.plainNumber(value) ? new BigDecimal(value) : BigDecimal.ZERO;
    }

    private static BigDecimal sum(List<Row> rows) {
        return rows.stream().map(Row::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
