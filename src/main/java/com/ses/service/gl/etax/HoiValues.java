package com.ses.service.gl.etax;

import com.ses.entity.gl.EtaxFormColumn;
import com.ses.service.gl.etax.EtaxIssue.Code;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.List;
import java.util.function.BiConsumer;

/** 勘定科目内訳明細書の1つの値の書き方と検査。値を勝手に切ることはしない。 */
final class HoiValues {

    private static final List<String[]> SHORT_FORMS = List.of(
            new String[]{"株式会社", "（株）"}, new String[]{"有限会社", "（有）"}, new String[]{"合同会社", "（同）"},
            new String[]{"合資会社", "（資）"}, new String[]{"合名会社", "（名）"}, new String[]{"信用金庫", "（信）"},
            new String[]{"信用組合", "（信組）"}, new String[]{"協同組合", "（協）"}, new String[]{"普通預金", "普通"},
            new String[]{"　", ""});

    private HoiValues() {
    }

    /** CSVに書く形へそろえる。形の違いは {@link #check} が見つける。 */
    static String normalize(EtaxFormColumn column, String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        if ("ZENKAKU".equals(column.getDataType())) {
            return EtaxText.fullWidth(raw);
        }
        String s = Normalizer.normalize(raw.strip(), Normalizer.Form.NFKC).replace("\u2212", "-").replace("\u30FC", "-");
        return switch (column.getDataType()) {
            case "AMOUNT" -> amount(s);
            case "REG_NO" -> s.replaceFirst("^[Tt]", "").replace("-", "");
            case "CORP_NO" -> s.replace("-", "");
            case "RATE" -> s.replace("%", "").strip();
            default -> s;
        };
    }

    private static String amount(String s) {
        String plain = s.replace(",", "").replace("¥", "").strip();
        return plainNumber(plain) ? new BigDecimal(plain).stripTrailingZeros().toPlainString() : plain;
    }

    /** 数字・符号・小数点だけの値か。指数の形（1e999999999 など）は、桁を展開するとmemoryを使い切るため数として扱わない。 */
    static boolean plainNumber(String value) {
        return value.matches("[+-]?[0-9]+(\\.[0-9]+)?");
    }

    /** 値の形の間違いを知らせる。args は、直す所の文言の3番目より後（項目名・値など）。 */
    static void check(EtaxFormColumn column, String value, BiConsumer<Code, List<Object>> issue) {
        if (value.isEmpty()) {
            return;
        }
        int length = EtaxText.length(value);
        int max = column.getMaxLength();
        if ("ZENKAKU".equals(column.getDataType())) {
            EtaxText.unusable(value).forEach(ch -> issue.accept(Code.DETAIL_CHAR,
                    List.of(column.getColumnName(), value, ch)));
            if (length > max) {
                issue.accept(Code.DETAIL_TOO_LONG, List.of(column.getColumnName(), value, length, max,
                        shorten(value, max)));
            }
            return;
        }
        if (!shape(column, value) || length > max) {
            issue.accept(Code.DETAIL_FORMAT, List.of(column.getColumnName(), value));
        }
    }

    static boolean shape(EtaxFormColumn column, String value) {
        return switch (column.getDataType()) {
            case "AMOUNT" -> value.matches("0|-?[1-9][0-9]*");
            case "ACCOUNT_NO" -> value.matches("[0-9]{1,13}|[0-9]+-[0-9]+");
            case "REG_NO", "CORP_NO" -> value.matches("[0-9]{13}");
            case "RATE" -> value.matches("[0-9]{1,4}(\\.[0-9]{1,3})?");
            case "ERA", "CODE" -> column.getAllowedValues() != null
                    && ("," + column.getAllowedValues()).contains("," + value + ":");
            case "YEAR" -> value.matches("[0-9]{1,2}") && Integer.parseInt(value) >= 1;
            case "MONTH" -> value.matches("[0-9]{1,2}") && Integer.parseInt(value) >= 1 && Integer.parseInt(value) <= 12;
            case "DAY" -> value.matches("[0-9]{1,2}") && Integer.parseInt(value) >= 1 && Integer.parseInt(value) <= 31;
            default -> true;
        };
    }

    /** 元号・年・月（・日）がそろい、実在する日付か。全部空なら true。 */
    static boolean dateOk(List<String> parts) {
        if (parts.stream().allMatch(String::isEmpty)) {
            return true;
        }
        if (parts.stream().anyMatch(String::isEmpty)) {
            return false;
        }
        try {
            int year = Integer.parseInt(parts.get(1)) + ("4".equals(parts.get(0)) ? 1988 : 2018);
            LocalDate date = LocalDate.of(year, Integer.parseInt(parts.get(2)),
                    parts.size() > 3 ? Integer.parseInt(parts.get(3)) : 1);
            LocalDate reiwa = LocalDate.of(2019, 5, 1);
            return "4".equals(parts.get(0)) ? date.isBefore(reiwa) || parts.size() == 3 && !date.isAfter(reiwa)
                    : !date.isBefore(reiwa);
        } catch (NumberFormatException | DateTimeException e) {
            return false;
        }
    }

    /** 西暦の日付を、元号・年・月・日にする。 */
    static List<String> era(LocalDate date) {
        boolean reiwa = !date.isBefore(LocalDate.of(2019, 5, 1));
        return List.of(reiwa ? "5" : "4", String.valueOf(date.getYear() - (reiwa ? 2018 : 1988)),
                String.valueOf(date.getMonthValue()), String.valueOf(date.getDayOfMonth()));
    }

    /** 長すぎる名前の、短くした案。決めるのは人で、自動では使わない。 */
    static String shorten(String value, int max) {
        String s = value;
        for (String[] form : SHORT_FORMS) {
            if (EtaxText.length(s) <= max) {
                return s;
            }
            s = s.replace(form[0], form[1]);
        }
        return EtaxText.length(s) <= max ? s : s.substring(0, s.offsetByCodePoints(0, max));
    }
}
