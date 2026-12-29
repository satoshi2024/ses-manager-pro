package com.ses.service.gl.etax;

import com.ses.dto.gl.GlYearEndDtos.BalanceSheetView;
import com.ses.dto.gl.GlYearEndDtos.EquityChangeRow;
import com.ses.dto.gl.GlYearEndDtos.EquityChangesView;
import com.ses.dto.gl.GlYearEndDtos.EquityColumn;
import com.ses.dto.gl.GlYearEndDtos.IncomeStatementView;
import com.ses.dto.gl.GlYearEndDtos.StatementLine;
import com.ses.dto.gl.GlYearEndDtos.StatementNotesView;
import com.ses.dto.gl.GlYearEndDtos.StatementsBundleView;
import com.ses.entity.gl.GlEtaxCode;
import com.ses.service.gl.GlDefaultAccounts;
import com.ses.service.gl.etax.EtaxIssue.Code;
import com.ses.service.gl.etax.Hot010.Row;
import com.ses.service.gl.etax.Hot010.Statement;
import com.ses.service.gl.etax.Hot010.Type;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * 保存した決算書の版から、財務諸表CSV（HOT010）の行を作る（AC-13 #1577）。
 *
 * <p>科目の行は決算書と同じ順に置き、見出しと合計の行はコード表の科目で足す。コード表に無い科目は、上にある見出し
 * または合計の科目のコードに枝番を付ける。枝番は、対応の入力値の数字ではなく、並んだ順に1から振る。</p>
 */
public final class Hot010Builder {

    /** 外注費を売上原価に出すときの枝番の親と、販管費に出すときのコード。 */
    static final String OUTSOURCING_COST_CODE = "10E100020-1";
    static final String OUTSOURCING_SGA_CODE = "10E200660";

    /** 作った行と、直す所。issues が空のときだけfileにできる。 */
    public record Result(String companyName, List<Statement> statements, List<EtaxIssue> issues) {
    }

    /** 見出し・合計のコードと、この見出しの下に置ける科目コードの頭5文字。 */
    private record Section(String title, String total, String prefix) {
    }

    /** 株主資本等変動計算書の、1つの科目のコードの組。null の欄は、表にコードが無いので枝番にする。 */
    private record EquityBlock(String group, String title, String opening, String change, String issue, String dividend,
                               String netIncome, String total, String ending) {

        static EquityBlock of(String no, boolean issue, String dividend, boolean netIncome) {
            String p = "SS" + no;
            return new EquityBlock(p, p + "00", p + "01", p + "02", issue ? p + "03" : null,
                    dividend == null ? null : p + dividend, netIncome ? p + "06" : null, p + "98", p + "99");
        }
    }

    private static final Section CURRENT_ASSETS = new Section("10A100010", "10A101160", "10A10");
    private static final Section TANGIBLE = new Section("10A210010", "10A210950", "10A21");
    private static final Section INTANGIBLE = new Section("10A220010", "10A220330", "10A22");
    private static final Section INVESTMENTS = new Section("10A230010", "10A230880", "10A23");
    private static final Section DEFERRED = new Section("10A300010", "10A300080", "10A30");
    private static final Section CURRENT_LIABILITIES = new Section("10B100010", "10B101070", "10B10");
    private static final Section FIXED_LIABILITIES = new Section("10B200010", "10B200670", "10B20");
    private static final Section SALES = new Section("10D100020", "10D100030", "10D10");
    private static final Section COST = new Section("10E100020", "10E100030", "10E10");
    private static final Section SGA = new Section("10E200010", "10E201330", "10E20");
    private static final Section NON_OP_INCOME = new Section("10D200010", "10D200740", "10D20");
    private static final Section NON_OP_EXPENSE = new Section("10E300010", "10E300910", "10E30");
    private static final Section EX_INCOME = new Section("10D300010", "10D300670", "10D30");
    private static final Section EX_EXPENSE = new Section("10E400010", "10E401090", "10E40");

    private static final String CAPITAL = "10C110010";
    private static final String CAPITAL_RESERVE = "10C120020";
    private static final String OTHER_CAPITAL_SURPLUS = "10C120030";
    private static final String LEGAL_RETAINED = "10C130020";
    private static final String RETAINED = "10C130370";
    private static final String TREASURY = "10C100020";

    private static final Map<String, EquityBlock> EQUITY_BLOCKS = Map.of(
            CAPITAL, EquityBlock.of("02", true, null, false),
            CAPITAL_RESERVE, EquityBlock.of("04", true, null, false),
            OTHER_CAPITAL_SURPLUS, EquityBlock.of("05", false, "04", false),
            LEGAL_RETAINED, EquityBlock.of("08", false, "05", false),
            RETAINED, EquityBlock.of("20", false, "05", true),
            TREASURY, EquityBlock.of("22", false, null, false));
    private static final EquityBlock CAPITAL_SURPLUS_TOTAL = EquityBlock.of("06", true, "04", false);
    private static final EquityBlock RETAINED_TOTAL = EquityBlock.of("21", false, "05", true);
    private static final EquityBlock SHAREHOLDERS_TOTAL = EquityBlock.of("23", true, "05", true);
    private static final EquityBlock NET_ASSETS_TOTAL = EquityBlock.of("31", true, "05", true);

    private final EtaxCodeTable table;
    private final Map<String, String> mapping;
    private final StatementsBundleView bundle;
    private final List<EtaxIssue> issues = new ArrayList<>();
    private List<Row> rows = new ArrayList<>();
    private Type type;

    private Hot010Builder(EtaxCodeTable table, Map<String, String> mapping, StatementsBundleView bundle) {
        this.table = table;
        this.mapping = mapping;
        this.bundle = bundle;
    }

    /** @param mapping 科目コード → 国税庁の勘定科目コード */
    public static Result build(EtaxCodeTable table, String companyName, Map<String, String> mapping,
                               StatementsBundleView bundle) {
        return new Hot010Builder(table, mapping, bundle).run(companyName);
    }

    private Result run(String companyName) {
        String name = company(companyName);
        if (bundle.getStartDate() == null || bundle.getEndDate() == null) {
            issues.add(EtaxIssue.of(Code.PERIOD_MISSING));
        }
        if (bundle.getValidation() == null || !bundle.getValidation().isAllValid()) {
            issues.add(EtaxIssue.of(Code.STATEMENT_INVALID));
        }
        List<Statement> statements = new ArrayList<>();
        for (Type t : Type.values()) {
            type = t;
            rows = new ArrayList<>();
            switch (t) {
                case BS -> balanceSheet(bundle.getBalanceSheet());
                case PL -> incomeStatement(bundle.getIncomeStatement());
                case SS -> equityChanges(bundle.getEquityChanges());
                case NT -> notes(bundle.getNotes());
            }
            if (t == Type.NT && rows.isEmpty()) {
                issues.add(EtaxIssue.of(Code.NOTES_EMPTY));
            }
            statements.add(new Statement(t, rows));
        }
        return new Result(name, statements, issues.stream().distinct().toList());
    }

    private String company(String raw) {
        String name = EtaxText.fullWidth(raw);
        if (name.isBlank()) {
            issues.add(EtaxIssue.of(Code.COMPANY_NAME_MISSING));
        }
        if (EtaxText.length(name) > Hot010.COMPANY_NAME_MAX) {
            issues.add(EtaxIssue.of(Code.COMPANY_NAME_TOO_LONG, name, EtaxText.length(name), Hot010.COMPANY_NAME_MAX));
        }
        EtaxText.unusable(name).forEach(ch -> issues.add(EtaxIssue.of(Code.COMPANY_NAME_CHAR, name, ch)));
        return name;
    }

    private void balanceSheet(BalanceSheetView bs) {
        title("10A000010", 2);
        section(CURRENT_ASSETS, bs.getCurrentAssets(), bs.getTotalCurrentAssets(), 3);
        if (!bs.getFixedAssets().isEmpty()) {
            title("10A200010", 3);
            Map<String, List<StatementLine>> parts = byPrefix(bs.getFixedAssets(), TANGIBLE, INTANGIBLE, INVESTMENTS);
            for (Section s : List.of(TANGIBLE, INTANGIBLE, INVESTMENTS)) {
                section(s, parts.get(s.prefix()), sum(parts.get(s.prefix())), 4);
            }
            total("10A200020", "固定資産合計", bs.getTotalFixedAssets(), 4);
        }
        section(DEFERRED, bs.getDeferredAssets(), bs.getTotalDeferredAssets(), 3);
        total("10A000020", "資産合計", bs.getTotalAssets(), 3);
        title("10B000010", 2);
        section(CURRENT_LIABILITIES, bs.getCurrentLiabilities(), bs.getTotalCurrentLiabilities(), 3);
        section(FIXED_LIABILITIES, bs.getFixedLiabilities(), bs.getTotalFixedLiabilities(), 3);
        total("10B000020", "負債合計", bs.getTotalLiabilities(), 3);
        title("10C000010", 2);
        equity(bs);
        total("10C000030", "純資産合計", bs.getTotalEquity(), 3);
        total("10C000040", "負債純資産合計", bs.getTotalLiabilitiesAndEquity(), 2);
    }

    /** 固定資産を、対応するコードの区分ごとに分ける。どの区分でもない科目は、直す所として出す。 */
    private Map<String, List<StatementLine>> byPrefix(List<StatementLine> lines, Section... sections) {
        Map<String, List<StatementLine>> result = new LinkedHashMap<>();
        for (Section s : sections) {
            result.put(s.prefix(), new ArrayList<>());
        }
        for (StatementLine line : lines) {
            GlEtaxCode code = resolve(line);
            if (code == null) {
                continue;
            }
            List<StatementLine> target = result.get(code.getCode().substring(0, 5));
            if (target == null) {
                issues.add(EtaxIssue.of(Code.ACCOUNT_CODE_SECTION, line.getAccountCode(), line.getAccountName(),
                        codeOf(line), table.require("BS", "10A200010").getLabel()));
            } else {
                target.add(line);
            }
        }
        return result;
    }

    private void equity(BalanceSheetView bs) {
        Map<String, StatementLine> byCode = new LinkedHashMap<>();
        for (StatementLine line : bs.getEquityRows()) {
            String code = equityCode(line.getAccountCode(), line.getAccountName());
            if (code != null && byCode.putIfAbsent(code, line) != null) {
                issues.add(EtaxIssue.of(Code.ACCOUNT_CODE_DUPLICATE, line.getAccountCode(), line.getAccountName(), code,
                        code));
            }
        }
        title("10C100010", 3);
        equityRow(byCode, CAPITAL, 4);
        if (byCode.containsKey(CAPITAL_RESERVE) || byCode.containsKey(OTHER_CAPITAL_SURPLUS)) {
            title("10C120010", 4);
            equityRow(byCode, CAPITAL_RESERVE, 5);
            equityRow(byCode, OTHER_CAPITAL_SURPLUS, 5);
            total("10C120040", "資本剰余金合計", sumOf(byCode, CAPITAL_RESERVE, OTHER_CAPITAL_SURPLUS), 5);
        }
        if (byCode.containsKey(LEGAL_RETAINED) || byCode.containsKey(RETAINED)) {
            title("10C130010", 4);
            equityRow(byCode, LEGAL_RETAINED, 5);
            if (byCode.containsKey(RETAINED)) {
                title("10C130030", 5);
                equityRow(byCode, RETAINED, 6);
            }
            total("10C130390", "利益剰余金合計", sumOf(byCode, LEGAL_RETAINED, RETAINED), 5);
        }
        equityRow(byCode, TREASURY, 4);
        total("10C100040", "株主資本合計", sum(new ArrayList<>(byCode.values())), 4);
        if (byCode.size() == bs.getEquityRows().size()) {
            checkTotal("純資産", sum(bs.getEquityRows()), bs.getTotalEquity());
        }
    }

    private void equityRow(Map<String, StatementLine> byCode, String code, int level) {
        StatementLine line = byCode.get(code);
        if (line != null) {
            account(line, level, code);
        }
    }

    /** 純資産の科目のコード。決算書とSSの両方に置ける6つだけを受け付ける。 */
    private String equityCode(String accountCode, String accountName) {
        String code = mapping.get(accountCode);
        if (code == null || code.isBlank()) {
            issues.add(EtaxIssue.of(Code.ACCOUNT_CODE_MISSING, accountCode, accountName));
            return null;
        }
        if (!EQUITY_BLOCKS.containsKey(code.trim())) {
            issues.add(EtaxIssue.of(Code.EQUITY_CODE_UNSUPPORTED, accountCode, accountName, code));
            return null;
        }
        return code.trim();
    }

    private void incomeStatement(IncomeStatementView pl) {
        section(SALES, pl.getRevenueRows(), pl.getTotalRevenue(), 2);
        section(COST, pl.getCostOfSalesRows(), pl.getTotalCostOfSales(), 2);
        total("10F000010", profitName(pl.getGrossProfit(), "売上総利益", "売上総損失"), pl.getGrossProfit(), 2);
        section(SGA, pl.getSgaRows(), pl.getTotalSga(), 2);
        total("10F000110", profitName(pl.getOperatingIncome(), "営業利益", "営業損失"), pl.getOperatingIncome(), 2);
        section(NON_OP_INCOME, pl.getNonOperatingIncomeRows(), pl.getTotalNonOperatingIncome(), 2);
        section(NON_OP_EXPENSE, pl.getNonOperatingExpenseRows(), pl.getTotalNonOperatingExpense(), 2);
        total("10F000130", profitName(pl.getOrdinaryIncome(), "経常利益", "経常損失"), pl.getOrdinaryIncome(), 2);
        section(EX_INCOME, pl.getExtraordinaryIncomeRows(), pl.getTotalExtraordinaryIncome(), 2);
        section(EX_EXPENSE, pl.getExtraordinaryExpenseRows(), pl.getTotalExtraordinaryExpense(), 2);
        total("10F000150", profitName(pl.getIncomeBeforeTax(), "税引前当期純利益", "税引前当期純損失"),
                pl.getIncomeBeforeTax(), 2);
        incomeTax(pl);
        total("10F000160", profitName(pl.getNetIncome(), "当期純利益", "当期純損失"), pl.getNetIncome(), 2);
    }

    /** 法人税等には見出しのコードが無い。科目が1つならその行だけ、2つ以上なら合計の行を付ける。 */
    private void incomeTax(IncomeStatementView pl) {
        Map<String, StatementLine> used = new HashMap<>();
        for (StatementLine line : pl.getIncomeTaxRows()) {
            GlEtaxCode code = resolve(line);
            if (code == null) {
                continue;
            }
            EtaxCodeTable.Parsed parsed = EtaxCodeTable.parse(codeOf(line));
            if (!code.getCode().startsWith("10F10") || code.total() || parsed.branch() != null) {
                issues.add(EtaxIssue.of(Code.ACCOUNT_CODE_SECTION, line.getAccountCode(), line.getAccountName(),
                        codeOf(line), table.require("PL", "10F100060").getLabel()));
            } else if (used.putIfAbsent(code.getCode(), line) != null) {
                duplicate(line, code.getCode(), code.getCode());
            } else {
                account(line, 3, code.getCode());
            }
        }
        if (pl.getIncomeTaxRows().size() > 1) {
            total("10F100060", "法人税等合計", pl.getTotalIncomeTax(), 3);
        }
        checkTotal("法人税等", sum(pl.getIncomeTaxRows()), pl.getTotalIncomeTax());
    }

    /** 見出し → 科目 → 合計。科目が無い区分は出さない。 */
    private void section(Section s, List<StatementLine> lines, BigDecimal expected, int level) {
        checkTotal(table.require(type.name(), s.title()).getLabel(), sum(lines), expected);
        if (lines.isEmpty()) {
            return;
        }
        GlEtaxCode total = table.require(type.name(), s.total());
        if (lines.size() == 1 && s.total().equals(codeOf(lines.get(0)))) {
            // 科目が1つだけなら、合計の科目のコードをその科目の行に使える（売上高など）。
            account(lines.get(0), level, s.total());
            return;
        }
        title(s.title(), level);
        Map<String, List<StatementLine>> groups = new LinkedHashMap<>();
        for (StatementLine line : lines) {
            GlEtaxCode code = resolve(line);
            if (code == null) {
                continue;
            }
            EtaxCodeTable.Parsed parsed = EtaxCodeTable.parse(codeOf(line));
            if (code.total()) {
                issues.add(EtaxIssue.of(Code.ACCOUNT_CODE_TOTAL, line.getAccountCode(), line.getAccountName(),
                        codeOf(line), s.title() + "-1"));
            } else if (!code.getCode().startsWith(s.prefix())) {
                issues.add(EtaxIssue.of(Code.ACCOUNT_CODE_SECTION, line.getAccountCode(), line.getAccountName(),
                        codeOf(line), table.require(type.name(), s.title()).getLabel()));
            } else if (code.title() && parsed.branch() == null) {
                issues.add(EtaxIssue.of(Code.ACCOUNT_CODE_TITLE, line.getAccountCode(), line.getAccountName(),
                        codeOf(line), s.title() + "-1"));
            } else if (code.title() && !code.getCode().equals(s.title())) {
                issues.add(EtaxIssue.of(Code.ACCOUNT_CODE_PARENT, line.getAccountCode(), line.getAccountName(),
                        codeOf(line), s.title() + "-1"));
            } else {
                groups.computeIfAbsent(code.getCode(), k -> new ArrayList<>()).add(line);
            }
        }
        groups.forEach((base, members) -> group(s, base, members, level + 1));
        total(s.total(), total.getLabel().endsWith("合計") ? total.getLabel() : total.getLabel() + "合計", expected,
                level + 1);
    }

    /** 同じ基のコードの科目。枝番があれば、見出しの直下か、合計の行の下に置く。 */
    private void group(Section s, String base, List<StatementLine> members, int level) {
        Map<String, StatementLine> used = new HashMap<>();
        boolean plain = members.stream().anyMatch(l -> EtaxCodeTable.parse(codeOf(l)).branch() == null);
        for (StatementLine line : members) {
            String code = codeOf(line);
            if (used.putIfAbsent(code, line) != null || (plain && members.size() > 1)) {
                duplicate(line, code, base + "-" + (members.indexOf(line) + 1));
                return;
            }
        }
        if (plain) {
            account(members.get(0), level, base);
            return;
        }
        int childLevel = level;
        if (!base.equals(s.title())) {
            total(base, table.require(type.name(), base).getLabel(), sum(members), level);
            childLevel = level + 1;
        }
        for (int i = 0; i < members.size(); i++) {
            account(members.get(i), childLevel, base + "-" + (i + 1));
        }
    }

    private void duplicate(StatementLine line, String code, String suggestion) {
        issues.add(EtaxIssue.of(Code.ACCOUNT_CODE_DUPLICATE, line.getAccountCode(), line.getAccountName(), code,
                suggestion));
    }

    private String codeOf(StatementLine line) {
        String code = mapping.get(line.getAccountCode());
        if (GlDefaultAccounts.CODE_OUTSOURCING.equals(line.getAccountCode()) && code != null) {
            // 外注費は、会計設定で売上原価と販管費のどちらに出すかを選べる。出す場所に合うコードへ替える。
            boolean sga = "SGA".equals(bundle.getOutsourcingDisplaySection());
            if (sga && code.startsWith(COST.prefix())) {
                return OUTSOURCING_SGA_CODE;
            }
            if (!sga && code.startsWith(SGA.prefix())) {
                return OUTSOURCING_COST_CODE;
            }
        }
        return code == null ? null : code.trim();
    }

    /** 対応するコードの、表の行。無い・違うときは直す所に入れて null。 */
    private GlEtaxCode resolve(StatementLine line) {
        String code = codeOf(line);
        if (code == null || code.isBlank()) {
            issues.add(EtaxIssue.of(Code.ACCOUNT_CODE_MISSING, line.getAccountCode(), line.getAccountName()));
            return null;
        }
        EtaxCodeTable.Parsed parsed = EtaxCodeTable.parse(code);
        GlEtaxCode row = parsed == null ? null : table.find(type.name(), parsed.base());
        if (row == null) {
            issues.add(EtaxIssue.of(Code.ACCOUNT_CODE_UNKNOWN, line.getAccountCode(), line.getAccountName(), code,
                    type.title));
        }
        return row;
    }

    private void equityChanges(EquityChangesView sce) {
        Map<String, EquityColumn> byCode = new LinkedHashMap<>();
        for (EquityColumn c : sce.getColumns()) {
            String code = mapping.get(c.getAccountCode());
            if (code != null && EQUITY_BLOCKS.containsKey(code.trim())) {
                byCode.putIfAbsent(code.trim(), c);
            }
        }
        // 対応の無い科目は、貸借対照表の純資産で直す所に出ている。
        title("SS0100", 2);
        block(sce, byCode, CAPITAL);
        if (byCode.containsKey(CAPITAL_RESERVE) || byCode.containsKey(OTHER_CAPITAL_SURPLUS)) {
            title("SS0300", 3);
            block(sce, byCode, CAPITAL_RESERVE);
            block(sce, byCode, OTHER_CAPITAL_SURPLUS);
            block(CAPITAL_SURPLUS_TOTAL, valuesOf(sce, byCode, CAPITAL_RESERVE, OTHER_CAPITAL_SURPLUS));
        }
        if (byCode.containsKey(LEGAL_RETAINED) || byCode.containsKey(RETAINED)) {
            title("SS0700", 3);
            block(sce, byCode, LEGAL_RETAINED);
            if (byCode.containsKey(RETAINED)) {
                title("SS0900", 4);
                block(sce, byCode, RETAINED);
            }
            block(RETAINED_TOTAL, valuesOf(sce, byCode, LEGAL_RETAINED, RETAINED));
        }
        block(sce, byCode, TREASURY);
        String[] all = byCode.keySet().toArray(String[]::new);
        block(SHAREHOLDERS_TOTAL, valuesOf(sce, byCode, all));
        block(NET_ASSETS_TOTAL, valuesOf(sce, byCode, all));
    }

    private void block(EquityChangesView sce, Map<String, EquityColumn> byCode, String code) {
        if (byCode.containsKey(code)) {
            block(EQUITY_BLOCKS.get(code), valuesOf(sce, byCode, code));
        }
    }

    /** 期首 → 変動（0の行は出さない）→ 変動額合計 → 期末。 */
    private void block(EquityBlock b, Function<String, BigDecimal> value) {
        int level = table.require("SS", b.title()).getLevelNo();
        title(b.title(), level);
        total(b.opening(), "当期首残高", value.apply("当期首残高"), level + 1);
        title(b.change(), level + 1);
        BigDecimal netIncome = value.apply("当期純利益");
        BigDecimal[] amounts = {value.apply("新株の発行（資本増加）"), value.apply("剰余金の配当"), netIncome,
                value.apply("その他増減")};
        String[] names = {"新株の発行", "剰余金の配当", profitName(netIncome, "当期純利益", "当期純損失"), "その他"};
        String[] codes = {b.issue(), b.dividend(), b.netIncome(), null};
        BigDecimal changes = BigDecimal.ZERO;
        int branch = 0;
        for (int i = 0; i < amounts.length; i++) {
            changes = changes.add(amounts[i]);
            if (amounts[i].signum() != 0) {
                total(codes[i] != null ? codes[i] : b.change() + "-" + (++branch), names[i], amounts[i], level + 2);
            }
        }
        BigDecimal totalChange = value.apply("当期変動額合計");
        total(b.total(), "当期変動額合計", totalChange, level + 2);
        BigDecimal ending = value.apply("当期末残高");
        total(b.ending(), "当期末残高", ending, level + 1);
        String name = table.require("SS", b.title()).getLabel();
        checkTotal(name, changes, totalChange);
        checkTotal(name, value.apply("当期首残高").add(totalChange), ending);
    }

    private static Function<String, BigDecimal> valuesOf(EquityChangesView sce, Map<String, EquityColumn> byCode,
                                                         String... codes) {
        return label -> {
            EquityChangeRow row = sce.getRows().stream().filter(r -> label.equals(r.getLabel())).findFirst()
                    .orElseThrow(() -> new IllegalStateException("株主資本等変動計算書に無い行です: " + label));
            BigDecimal total = BigDecimal.ZERO;
            for (String code : codes) {
                EquityColumn c = byCode.get(code);
                total = total.add(c == null ? BigDecimal.ZERO
                        : row.getValues().getOrDefault(c.getAccountCode(), BigDecimal.ZERO));
            }
            return total;
        };
    }

    /** 注記。見出しではない上位の科目には、値を入れないと行区分の決まりに合わないため、文を入れる。 */
    private void notes(StatementNotesView n) {
        if (n == null) {
            return;
        }
        if (present(n.getDepreciationPolicy()) || present(n.getDeferredAssetPolicy())) {
            note("NT0201", 2, "次のとおりです。");
            note("NT0205", 3, n.getDepreciationPolicy());
            note("NT0208", 3, present(n.getDeferredAssetPolicy())
                    ? "繰延資産の処理方法　" + n.getDeferredAssetPolicy() : null);
        }
        if (present(n.getConsumptionTaxPolicy())) {
            note("NT0301", 2, "次のとおりです。");
            note("NT0330", 3, n.getConsumptionTaxPolicy());
        }
        note("NT0501", 2, n.getEquityChangesNote());
        if (present(n.getOtherNotes())) {
            title("NT1201", 2);
            note("NT1202", 3, "その他");
            note("NT1203", 3, n.getOtherNotes());
        }
    }

    private static boolean present(String s) {
        return s != null && !s.isBlank();
    }

    private void note(String code, int level, String text) {
        if (!present(text)) {
            return;
        }
        String label = table.require("NT", code).getLabel();
        String value = EtaxText.cell(text);
        EtaxText.unusable(value).forEach(ch -> issues.add(EtaxIssue.of(Code.NOTE_CHAR, label, ch)));
        rows.add(Row.text(label, value, level, code));
    }

    private void title(String code, int level) {
        rows.add(Row.title(table.require(type.name(), code).getLabel(), level, code));
    }

    private void total(String code, String name, BigDecimal amount, int level) {
        amountRow(name, amount, level, code, "", name);
    }

    private void account(StatementLine line, int level, String code) {
        String name = EtaxText.cell(line.getAccountName());
        EtaxText.unusable(name).forEach(ch -> issues.add(EtaxIssue.of(Code.ACCOUNT_NAME_CHAR, line.getAccountCode(),
                line.getAccountName(), ch)));
        amountRow(name, line.getAmount(), level, code, line.getAccountCode(), line.getAccountName());
    }

    private void amountRow(String name, BigDecimal amount, int level, String code, String accountCode, String label) {
        BigDecimal value = amount == null ? BigDecimal.ZERO : amount;
        if (value.stripTrailingZeros().scale() > 0) {
            issues.add(EtaxIssue.of(Code.AMOUNT_NOT_INTEGER, accountCode, label, value.toPlainString()));
        }
        Row row = Row.amount(name, value, level, code);
        if (row.value().length() > Hot010.AMOUNT_MAX) {
            issues.add(EtaxIssue.of(Code.AMOUNT_TOO_LONG, accountCode, label, row.value(), Hot010.AMOUNT_MAX));
        }
        rows.add(row);
    }

    private void checkTotal(String name, BigDecimal actual, BigDecimal expected) {
        BigDecimal e = expected == null ? BigDecimal.ZERO : expected;
        if (actual.compareTo(e) != 0) {
            issues.add(EtaxIssue.of(Code.STATEMENT_TOTAL_MISMATCH, type.title, name, actual.toPlainString(),
                    e.toPlainString()));
        }
    }

    private static String profitName(BigDecimal amount, String profit, String loss) {
        return amount != null && amount.signum() < 0 ? loss : profit;
    }

    private static BigDecimal sum(List<StatementLine> lines) {
        return lines.stream().map(l -> l.getAmount() == null ? BigDecimal.ZERO : l.getAmount())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static BigDecimal sumOf(Map<String, StatementLine> byCode, String... codes) {
        BigDecimal total = BigDecimal.ZERO;
        for (String code : codes) {
            StatementLine line = byCode.get(code);
            total = total.add(line == null || line.getAmount() == null ? BigDecimal.ZERO : line.getAmount());
        }
        return total;
    }
}
