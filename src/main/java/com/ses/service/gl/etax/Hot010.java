package com.ses.service.gl.etax;

import java.math.BigDecimal;
import java.util.List;
import java.util.stream.Collectors;

/** 財務諸表CSV（HOT010 Ver.3.0）の中身と書き方。1行は5列。 */
public final class Hot010 {

    public static final String FORMAT = "HOT010_3.0";
    public static final int COLUMNS = 5;
    public static final int COMPANY_NAME_MAX = 50;
    public static final int AMOUNT_MAX = 16;
    public static final int CODE_MAX = 20;

    public enum Type {
        BS("貸借対照表"), PL("損益計算書"), SS("株主資本等変動計算書"), NT("個別注記表");

        public final String title;

        Type(String title) {
            this.title = title;
        }
    }

    /** 6行目以降の1行。kind は 1=金額、2=文、T=見出し。 */
    public record Row(String name, String value, String kind, int level, String code) {

        static Row title(String name, int level, String code) {
            return new Row(name, "", "T", level, code);
        }

        static Row amount(String name, BigDecimal value, int level, String code) {
            return new Row(name, value.stripTrailingZeros().toPlainString(), "1", level, code);
        }

        static Row text(String name, String value, int level, String code) {
            return new Row(name, value, "2", level, code);
        }
    }

    public record Statement(Type type, List<Row> rows) {
    }

    private Hot010() {
    }

    /** 1つでも複数でも、1つのfileにする。2つ目からは「A」と書類の名前だけを繰り返す。 */
    public static byte[] write(String companyName, String startDate, String endDate, List<Statement> statements) {
        StringBuilder sb = new StringBuilder();
        boolean first = true;
        for (Statement s : statements) {
            line(sb, "A", s.type().name(), "", "", "");
            if (first) {
                line(sb, "B", companyName, "", "", "");
                line(sb, "C1", startDate, "", "", "");
                line(sb, "C2", endDate, "", "", "");
                first = false;
            }
            line(sb, s.type().title, "", "", "", "");
            for (Row r : s.rows()) {
                line(sb, r.name(), r.value(), r.kind(), String.valueOf(r.level()), r.code());
            }
        }
        return sb.toString().getBytes(EtaxText.CSV_CHARSET);
    }

    public static String fileName(List<Type> types) {
        return types.size() == 1 ? FORMAT + "_" + types.get(0).name() + ".csv" : FORMAT + ".csv";
    }

    private static void line(StringBuilder sb, String... cells) {
        sb.append(List.of(cells).stream().collect(Collectors.joining(","))).append("\r\n");
    }
}
