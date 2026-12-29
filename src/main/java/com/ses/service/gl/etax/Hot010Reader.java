package com.ses.service.gl.etax;

import com.ses.dto.gl.GlYearEndDtos.StatementLine;
import com.ses.dto.gl.GlYearEndDtos.StatementsBundleView;
import com.ses.entity.gl.GlEtaxCode;
import com.ses.service.gl.etax.EtaxIssue.Code;
import com.ses.service.gl.etax.Hot010.Row;
import com.ses.service.gl.etax.Hot010.Statement;
import com.ses.service.gl.etax.Hot010.Type;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 出来た財務諸表CSVを読み直し、国税庁のレイアウト（HOT010 Ver.3.0）の決まりと、決算書の数字に合うかを確かめる。
 * 作る側（{@link Hot010Builder}）の途中の値は使わず、fileのbyteだけから判断する。
 */
public final class Hot010Reader {

    /** 読み直した中身。issues が空なら決まりどおり。 */
    public record Parsed(String companyName, String startDate, String endDate, List<Statement> statements,
                         List<EtaxIssue> issues) {

        public Statement statement(Type type) {
            return statements.stream().filter(s -> s.type() == type).findFirst().orElse(null);
        }
    }

    private static final Pattern AMOUNT = Pattern.compile("0|-?[1-9][0-9]*");

    private final EtaxCodeTable table;
    private final List<EtaxIssue> issues = new ArrayList<>();

    private Hot010Reader(EtaxCodeTable table) {
        this.table = table;
    }

    public static Parsed read(byte[] file, EtaxCodeTable table) {
        return new Hot010Reader(table).parse(file);
    }

    private Parsed parse(byte[] file) {
        String text;
        try {
            text = EtaxText.CSV_CHARSET.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(file)).toString();
        } catch (CharacterCodingException e) {
            issues.add(EtaxIssue.of(Code.FILE_CHAR, 0, ""));
            return new Parsed("", "", "", List.of(), issues);
        }
        List<String[]> lines = new ArrayList<>();
        for (String line : text.split("\r\n")) {
            int no = lines.size() + 1;
            String[] cells = line.split(",", -1);
            if (cells.length != Hot010.COLUMNS) {
                issues.add(EtaxIssue.of(Code.FILE_COLUMN_COUNT, no, cells.length, Hot010.COLUMNS));
                cells = java.util.Arrays.copyOf(cells, Hot010.COLUMNS);
                for (int i = 0; i < cells.length; i++) {
                    cells[i] = cells[i] == null ? "" : cells[i];
                }
            }
            EtaxText.unusable(line).forEach(ch -> issues.add(EtaxIssue.of(Code.FILE_CHAR, no, ch)));
            lines.add(cells);
        }
        String company = header(lines, 1, "B");
        String start = header(lines, 2, "C1");
        String end = header(lines, 3, "C2");
        if (company.isBlank() || EtaxText.length(company) > Hot010.COMPANY_NAME_MAX
                || !company.equals(EtaxText.fullWidth(company))) {
            issues.add(EtaxIssue.of(Code.FILE_HEADER, 2));
        }
        LocalDate from = date(start, 3);
        LocalDate to = date(end, 4);
        if (from != null && to != null && to.isBefore(from)) {
            issues.add(EtaxIssue.of(Code.FILE_HEADER, 4));
        }
        List<Statement> statements = new ArrayList<>();
        Set<Type> seen = EnumSet.noneOf(Type.class);
        int i = 0;
        while (i < lines.size()) {
            Type type = "A".equals(lines.get(i)[0]) ? typeOf(lines.get(i)[1]) : null;
            if (type == null || !seen.add(type)) {
                issues.add(EtaxIssue.of(Code.FILE_HEADER, i + 1));
                break;
            }
            int title = statements.isEmpty() ? i + 4 : i + 1;
            if (title >= lines.size() || !type.title.equals(lines.get(title)[0]) || !blank(lines.get(title), 1)) {
                issues.add(EtaxIssue.of(Code.FILE_HEADER, title + 1));
                break;
            }
            int next = title + 1;
            List<Row> rows = new ArrayList<>();
            while (next < lines.size() && !"A".equals(lines.get(next)[0])) {
                rows.add(row(lines.get(next), next + 1));
                next++;
            }
            if (rows.isEmpty()) {
                issues.add(EtaxIssue.of(Code.FILE_HEADER, title + 1));
            }
            checkRows(type, rows, title + 2);
            statements.add(new Statement(type, rows));
            i = next;
        }
        return new Parsed(company, start, end, statements, issues);
    }

    private String header(List<String[]> lines, int index, String key) {
        if (index >= lines.size() || !key.equals(lines.get(index)[0]) || !blank(lines.get(index), 2)) {
            issues.add(EtaxIssue.of(Code.FILE_HEADER, index + 1));
            return "";
        }
        return lines.get(index)[1];
    }

    private LocalDate date(String value, int lineNo) {
        try {
            if (value.length() == 10) {
                return LocalDate.parse(value);
            }
        } catch (DateTimeParseException e) {
            // 下で直す所に入れる
        }
        issues.add(EtaxIssue.of(Code.FILE_HEADER, lineNo));
        return null;
    }

    private static Type typeOf(String value) {
        for (Type t : Type.values()) {
            if (t.name().equals(value)) {
                return t;
            }
        }
        return null;
    }

    private static boolean blank(String[] cells, int from) {
        for (int i = from; i < cells.length; i++) {
            if (!cells[i].isEmpty()) {
                return false;
            }
        }
        return true;
    }

    private Row row(String[] cells, int lineNo) {
        int level = cells[3].matches("[1-9][0-9]{0,3}") ? Integer.parseInt(cells[3]) : 0;
        if (cells[0].isBlank()) {
            issues.add(EtaxIssue.of(Code.FILE_COLUMN_COUNT, lineNo, 0, Hot010.COLUMNS));
        }
        return new Row(cells[0], cells[1], cells[2], level, cells[4]);
    }

    private void checkRows(Type type, List<Row> rows, int firstLineNo) {
        int previous = 1;
        Set<String> above = new HashSet<>();
        for (int i = 0; i < rows.size(); i++) {
            Row r = rows.get(i);
            int no = firstLineNo + i;
            if (r.level() < 2 || r.level() > previous + 1) {
                issues.add(EtaxIssue.of(Code.FILE_LEVEL, no, r.name(), r.level(), previous));
            }
            previous = Math.max(r.level(), 1);
            GlEtaxCode code = checkCode(type, r, no, above);
            checkValue(r, no, code);
            boolean repeatable = code != null && code.getRepeatKind() != null;
            if (!above.add(r.code()) && !repeatable) {
                issues.add(EtaxIssue.of(Code.FILE_DUPLICATE, no, r.name(), r.code()));
            }
        }
        checkRepeats(type, rows, firstLineNo);
    }

    /** 表のコードならその行、枝番なら null。枝番は、上の行にある見出しか合計の科目に付いていること。 */
    private GlEtaxCode checkCode(Type type, Row r, int no, Set<String> above) {
        EtaxCodeTable.Parsed parsed = EtaxCodeTable.parse(r.code());
        GlEtaxCode base = parsed == null ? null : table.find(type.name(), parsed.base());
        if (base == null || r.code().length() > Hot010.CODE_MAX
                || (parsed.branch() != null && !above.contains(parsed.base()))) {
            issues.add(EtaxIssue.of(Code.FILE_CODE, no, r.name(), r.code()));
            return null;
        }
        return parsed.branch() == null ? base : null;
    }

    private void checkValue(Row r, int no, GlEtaxCode code) {
        boolean title = code != null && code.title();
        boolean kindOk = switch (r.kind()) {
            case "T" -> r.value().isEmpty() && (title || code == null);
            case "1", "2" -> !r.value().isEmpty() && !title;
            default -> false;
        };
        if (!kindOk) {
            issues.add(EtaxIssue.of(Code.FILE_ROW_KIND, no, r.name(), r.kind()));
        }
        if ("1".equals(r.kind())
                && (!AMOUNT.matcher(r.value()).matches() || r.value().length() > Hot010.AMOUNT_MAX)) {
            issues.add(EtaxIssue.of(Code.FILE_AMOUNT, no, r.name(), r.value()));
        }
    }

    /** 繰り返せるコードは、上位のコードの下に、表の順番で、1組の中に1回ずつ置く。 */
    private void checkRepeats(Type type, List<Row> rows, int firstLineNo) {
        GlEtaxCode upper = null;
        int last = 0;
        for (int i = 0; i < rows.size(); i++) {
            GlEtaxCode code = table.find(type.name(), rows.get(i).code());
            String kind = code == null ? null : code.getRepeatKind();
            if (kind == null) {
                upper = null;
            } else if (GlEtaxCode.REPEAT_UPPER.equals(kind)) {
                upper = code;
                last = code.getSortNo();
            } else {
                if (upper == null || code.getSortNo() <= last || !sameSet(type, upper, code)) {
                    issues.add(EtaxIssue.of(Code.FILE_REPEAT, firstLineNo + i, rows.get(i).name(), rows.get(i).code()));
                }
                last = code.getSortNo();
            }
        }
    }

    /** 上位のコードと下のコードの間に、別の組や1回だけのコードが無いこと（コードは表の順に続く番号）。 */
    private boolean sameSet(Type type, GlEtaxCode upper, GlEtaxCode code) {
        for (int n = number(upper) + 1; n < number(code); n++) {
            GlEtaxCode between = table.find(type.name(), type.name() + String.format("%04d", n));
            if (between == null || between.getRepeatKind() == null
                    || GlEtaxCode.REPEAT_UPPER.equals(between.getRepeatKind())) {
                return false;
            }
        }
        return code.getSortNo() > upper.getSortNo();
    }

    private static int number(GlEtaxCode code) {
        return Integer.parseInt(code.getCode().substring(2));
    }

    /** fileの数字を、決算書の全ての科目の額・合計・利益と比べる。違えば直す所として返す。 */
    public static List<EtaxIssue> compare(Parsed file, StatementsBundleView b) {
        List<EtaxIssue> result = new ArrayList<>();
        if (file.statement(Type.BS) != null) {
            var bs = b.getBalanceSheet();
            Comparison c = new Comparison(file.statement(Type.BS), result);
            c.accounts(bs.getCurrentAssets(), bs.getFixedAssets(), bs.getDeferredAssets(), bs.getCurrentLiabilities(),
                    bs.getFixedLiabilities(), bs.getEquityRows());
            c.code("10A000020", bs.getTotalAssets());
            c.code("10B000020", bs.getTotalLiabilities());
            c.code("10C000030", bs.getTotalEquity());
            c.code("10C000040", bs.getTotalLiabilitiesAndEquity());
            c.code("10A000020", bs.getTotalLiabilitiesAndEquity());
        }
        if (file.statement(Type.PL) != null) {
            var pl = b.getIncomeStatement();
            Comparison c = new Comparison(file.statement(Type.PL), result);
            c.accounts(pl.getRevenueRows(), pl.getCostOfSalesRows(), pl.getSgaRows(), pl.getNonOperatingIncomeRows(),
                    pl.getNonOperatingExpenseRows(), pl.getExtraordinaryIncomeRows(),
                    pl.getExtraordinaryExpenseRows(), pl.getIncomeTaxRows());
            c.code("10F000010", pl.getGrossProfit());
            c.code("10F000110", pl.getOperatingIncome());
            c.code("10F000130", pl.getOrdinaryIncome());
            c.code("10F000150", pl.getIncomeBeforeTax());
            c.code("10F000160", pl.getNetIncome());
        }
        if (file.statement(Type.SS) != null) {
            var ss = b.getEquityChanges();
            Comparison c = new Comparison(file.statement(Type.SS), result);
            c.code("SS3199", ss.getEndingTotal());
            c.code("SS3199", b.getBalanceSheet().getTotalEquity());
            if (ss.getNetIncome().signum() != 0) {
                c.code("SS3106", b.getIncomeStatement().getNetIncome());
            }
        }
        return result;
    }

    private static final class Comparison {
        private final Type type;
        private final Map<String, BigDecimal> byCode = new HashMap<>();
        private final List<String> remaining = new ArrayList<>();
        private final List<EtaxIssue> issues;

        Comparison(Statement s, List<EtaxIssue> issues) {
            this.type = s.type();
            this.issues = issues;
            for (Row r : s.rows()) {
                if ("1".equals(r.kind()) && AMOUNT.matcher(r.value()).matches()) {
                    byCode.put(r.code(), new BigDecimal(r.value()));
                    remaining.add(r.name() + "\t" + r.value());
                }
            }
        }

        void code(String code, BigDecimal expected) {
            BigDecimal actual = byCode.get(code);
            if (actual == null || expected == null || actual.compareTo(expected) != 0) {
                add(code, actual, expected);
            }
        }

        /** 決算書の科目の行が、名前と額のまま1回ずつあること。 */
        @SafeVarargs
        final void accounts(List<StatementLine>... sections) {
            for (List<StatementLine> lines : sections) {
                for (StatementLine line : lines) {
                    String value = line.getAmount().stripTrailingZeros().toPlainString();
                    if (!remaining.remove(EtaxText.cell(line.getAccountName()) + "\t" + value)) {
                        add(line.getAccountName(), null, line.getAmount());
                    }
                }
            }
        }

        private void add(String name, BigDecimal actual, BigDecimal expected) {
            issues.add(EtaxIssue.of(Code.COMPARE_MISMATCH, type.title, name,
                    actual == null ? "-" : actual.toPlainString(), expected == null ? "-" : expected.toPlainString()));
        }
    }
}
