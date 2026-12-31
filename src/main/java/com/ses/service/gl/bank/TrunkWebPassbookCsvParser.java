package com.ses.service.gl.bank;

import com.ses.entity.gl.BankStatementLine;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * 三井住友銀行 Trunk「普通預金ご利用明細（Web通帳）」CSVの読み取り（#1573）。
 *
 * <p>公式見本の形: UTF-8（BOMつき）、CRLF、見出し1行、23列。
 * 明細行に年が無いため対象日の範囲から年を決める。最初の明細行は
 * 月・日が空で残高だけの「始まりの残高」。金額は {@code ¥} と桁区切りつきで、
 * 空は0ではなく「無し」。取引番号は無く、相手は摘要の中に入る。</p>
 *
 * <p>表計算ソフトで保存し直した file（BOMなし・LF・{@code ¥} なし）も、
 * 見出しと残高のつながりが同じなら同じ結果にする。文字コード違い
 * （Shift-JIS等）や見出し違いは黙って読まず、知らない形式として拒む。</p>
 */
@Component
public class TrunkWebPassbookCsvParser implements BankStatementParser {

    public static final String FORMAT_CODE = "TRUNK_WEB_PASSBOOK_CSV";

    /** 公式見本の見出し23列（名前も順番も一致しなければ取り込まない）。 */
    static final List<String> EXPECTED_HEADER = List.of(
            "顧客名１", "顧客名２", "顧客名３", "顧客名４", "顧客名５",
            "店名", "店番号", "代表電話番号", "科目名", "口座番号",
            "対象日（自）_年", "対象日（自）_月", "対象日（自）_日",
            "対象日（至）_年", "対象日（至）_月", "対象日（至）_日",
            "月", "日", "ご入金", "ご出金", "金種内訳", "摘要", "残高");

    private static final int COLUMNS = 23;
    private static final int MAX_ROWS = 20_000;

    @Override
    public String formatCode() {
        return FORMAT_CODE;
    }

    @Override
    public boolean supports(byte[] content) {
        String text = decodeUtf8(content);
        if (text == null) {
            return false;
        }
        List<List<String>> rows = parseCsv(text);
        return !rows.isEmpty() && isExpectedHeader(rows.get(0));
    }

    @Override
    public ParsedStatement parse(byte[] content) {
        List<RowError> errors = new ArrayList<>();
        String text = decodeUtf8(content);
        if (text == null) {
            errors.add(new RowError(1, "ENCODING", "UTF-8として読めません（文字コード違いの可能性があります）"));
            throw new BankStatementParseException(errors);
        }
        List<List<String>> rows = parseCsv(text);
        if (rows.isEmpty()) {
            errors.add(new RowError(1, "EMPTY", "fileが空です"));
            throw new BankStatementParseException(errors);
        }
        if (!isExpectedHeader(rows.get(0))) {
            errors.add(new RowError(1, "UNKNOWN_FORMAT",
                    "見出しがWeb通帳CSVの23列と一致しません: " + String.join(",", rows.get(0))));
            throw new BankStatementParseException(errors);
        }
        if (rows.size() - 1 > MAX_ROWS) {
            errors.add(new RowError(1, "TOO_MANY_ROWS", "明細が多すぎます（上限" + MAX_ROWS + "行）"));
            throw new BankStatementParseException(errors);
        }
        if (rows.size() < 2) {
            errors.add(new RowError(2, "NO_OPENING_BALANCE", "始まりの残高の行がありません"));
            throw new BankStatementParseException(errors);
        }

        String branchName = null;
        String branchNumber = null;
        String accountType = null;
        String accountNumber = null;
        LocalDate periodFrom = null;
        LocalDate periodTo = null;
        BigDecimal openingBalance = null;
        BigDecimal previousBalance = null;
        List<ParsedLine> lines = new ArrayList<>();

        for (int i = 1; i < rows.size(); i++) {
            int fileRow = i + 1;
            List<String> row = rows.get(i);
            if (row.size() == 1 && row.get(0).isBlank()) {
                continue; // 末尾の空行だけ許す（途中の空行は列数違いで落ちる）
            }
            if (row.size() != COLUMNS) {
                errors.add(new RowError(fileRow, "COLUMN_COUNT",
                        "列数が23ではありません（" + row.size() + "列）。途中で切れたfileの可能性があります"));
                continue;
            }
            // 口座・対象日は全行で同じはず。行ごとに違えば書き換え・混在として拒む
            String rowBranchName = trimSpaces(row.get(5));
            String rowBranchNumber = trimSpaces(row.get(6));
            String rowAccountType = trimSpaces(row.get(8));
            String rowAccountNumber = trimSpaces(row.get(9));
            LocalDate rowFrom = parsePeriodDate(row, 10, fileRow, errors);
            LocalDate rowTo = parsePeriodDate(row, 13, fileRow, errors);
            if (i == 1 || branchNumber == null) {
                branchName = rowBranchName;
                branchNumber = rowBranchNumber;
                accountType = rowAccountType;
                accountNumber = rowAccountNumber;
                periodFrom = rowFrom;
                periodTo = rowTo;
            } else {
                if (!eq(branchNumber, rowBranchNumber) || !eq(accountNumber, rowAccountNumber)
                        || !eq(accountType, rowAccountType)) {
                    errors.add(new RowError(fileRow, "ACCOUNT_MIXED", "店番号・科目名・口座番号が先頭行と違います"));
                }
                if (periodFrom != null && rowFrom != null && !periodFrom.equals(rowFrom)
                        || periodTo != null && rowTo != null && !periodTo.equals(rowTo)) {
                    errors.add(new RowError(fileRow, "PERIOD_MIXED", "対象日が先頭行と違います"));
                }
            }

            String month = trimSpaces(row.get(16));
            String day = trimSpaces(row.get(17));
            BigDecimal deposit = parseAmount(row.get(18), fileRow, "ご入金", errors);
            BigDecimal withdrawal = parseAmount(row.get(19), fileRow, "ご出金", errors);
            String description = normalizeDescription(row.get(21));
            BigDecimal balance = parseAmount(row.get(22), fileRow, "残高", errors);
            if (balance == null && !hasErrorAt(errors, fileRow)) {
                errors.add(new RowError(fileRow, "BALANCE_MISSING", "残高が空です"));
            }

            boolean openingRow = month.isEmpty() && day.isEmpty();
            if (openingRow) {
                if (!lines.isEmpty() || openingBalance != null) {
                    errors.add(new RowError(fileRow, "OPENING_ROW_POSITION",
                            "月・日が空の行は最初の始まりの残高だけです"));
                    continue;
                }
                if (deposit != null || withdrawal != null) {
                    errors.add(new RowError(fileRow, "OPENING_ROW_AMOUNT",
                            "始まりの残高の行に入金・出金があります"));
                }
                openingBalance = balance;
                previousBalance = balance;
                continue;
            }
            if (openingBalance == null) {
                errors.add(new RowError(fileRow, "NO_OPENING_BALANCE",
                        "最初の行が始まりの残高ではありません"));
                // 以後の残高連続性も見られるよう、ここで打ち切らず続ける
                openingBalance = balance;
                previousBalance = balance;
                continue;
            }
            if (deposit != null && withdrawal != null) {
                errors.add(new RowError(fileRow, "BOTH_DIRECTIONS", "ご入金とご出金の両方に金額があります"));
                continue;
            }
            if (deposit == null && withdrawal == null) {
                errors.add(new RowError(fileRow, "AMOUNT_MISSING", "ご入金・ご出金のどちらも空です"));
                continue;
            }
            BigDecimal amount = deposit != null ? deposit : withdrawal;
            if (amount.signum() <= 0) {
                errors.add(new RowError(fileRow, "AMOUNT_NOT_POSITIVE", "金額が0以下です: " + amount));
                continue;
            }
            LocalDate txDate = resolveTxDate(month, day, periodFrom, periodTo, fileRow, errors);
            // 全部の行で「前の残高 + 入金 − 出金 = その行の残高」。抜けと書き換えをここで見つける
            if (previousBalance != null && balance != null) {
                BigDecimal expected = previousBalance
                        .add(deposit != null ? deposit : BigDecimal.ZERO)
                        .subtract(withdrawal != null ? withdrawal : BigDecimal.ZERO);
                if (expected.compareTo(balance) != 0) {
                    errors.add(new RowError(fileRow, "BALANCE_DISCONTINUITY",
                            "残高がつながりません（前残高" + previousBalance + " + 入金"
                                    + nz(deposit) + " − 出金" + nz(withdrawal) + " = " + expected
                                    + " のはずが残高は" + balance + "）"));
                }
            }
            previousBalance = balance;
            if (txDate != null) {
                lines.add(new ParsedLine(lines.size() + 1, txDate,
                        deposit != null ? BankStatementLine.DEPOSIT : BankStatementLine.WITHDRAWAL,
                        amount, balance, description, extractCounterparty(description)));
            }
        }

        if (periodFrom != null && periodTo != null && periodFrom.isAfter(periodTo)) {
            errors.add(new RowError(2, "PERIOD_INVALID", "対象日（自）が対象日（至）より後です"));
        }
        if (branchNumber == null || branchNumber.isBlank() || accountNumber == null || accountNumber.isBlank()) {
            errors.add(new RowError(2, "ACCOUNT_MISSING", "店番号または口座番号が空です"));
        }
        if (!"普通預金".equals(accountType)) {
            errors.add(new RowError(2, "ACCOUNT_TYPE", "科目名が普通預金ではありません: " + accountType));
        }
        if (openingBalance == null && errors.isEmpty()) {
            errors.add(new RowError(2, "NO_OPENING_BALANCE", "始まりの残高の行がありません"));
        }
        if (!errors.isEmpty()) {
            throw new BankStatementParseException(errors);
        }
        BigDecimal closing = lines.isEmpty() ? openingBalance : lines.get(lines.size() - 1).balanceAfter();
        return new ParsedStatement(FORMAT_CODE, branchName, branchNumber, accountType, accountNumber,
                periodFrom, periodTo, openingBalance, closing, List.copyOf(lines));
    }

    private boolean isExpectedHeader(List<String> header) {
        if (header.size() != COLUMNS) {
            return false;
        }
        for (int i = 0; i < COLUMNS; i++) {
            if (!EXPECTED_HEADER.get(i).equals(trimSpaces(header.get(i)))) {
                return false;
            }
        }
        return true;
    }

    /** BOMつき・なしの両方を受ける。UTF-8として壊れていれば null（Shift-JIS等を黙って読まない）。 */
    private String decodeUtf8(byte[] content) {
        if (content == null || content.length == 0) {
            return null;
        }
        int offset = content.length >= 3
                && (content[0] & 0xFF) == 0xEF && (content[1] & 0xFF) == 0xBB && (content[2] & 0xFF) == 0xBF
                ? 3 : 0;
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(content, offset, content.length - offset))
                    .toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    /** RFC4180相当のCSV読み取り（引用符・埋め込み改行・CRLF/LF）。 */
    static List<List<String>> parseCsv(String text) {
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        field.append('"');
                        i++;
                    } else {
                        inQuotes = false;
                    }
                } else {
                    field.append(c);
                }
            } else if (c == '"' && field.length() == 0) {
                inQuotes = true;
            } else if (c == ',') {
                row.add(field.toString());
                field.setLength(0);
            } else if (c == '\r' || c == '\n') {
                if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') {
                    i++;
                }
                row.add(field.toString());
                field.setLength(0);
                rows.add(row);
                row = new ArrayList<>();
            } else {
                field.append(c);
            }
        }
        if (field.length() > 0 || !row.isEmpty()) {
            row.add(field.toString());
            rows.add(row);
        }
        // 末尾の空行を取り除く
        while (!rows.isEmpty()) {
            List<String> last = rows.get(rows.size() - 1);
            if (last.size() == 1 && last.get(0).isBlank()) {
                rows.remove(rows.size() - 1);
            } else {
                break;
            }
        }
        return rows;
    }

    private LocalDate parsePeriodDate(List<String> row, int offset, int fileRow, List<RowError> errors) {
        try {
            int year = Integer.parseInt(trimSpaces(row.get(offset)));
            int month = Integer.parseInt(trimSpaces(row.get(offset + 1)));
            int day = Integer.parseInt(trimSpaces(row.get(offset + 2)));
            return LocalDate.of(year, month, day);
        } catch (RuntimeException e) {
            errors.add(new RowError(fileRow, "PERIOD_DATE", "対象日が読めません"));
            return null;
        }
    }

    /** 月・日だけの明細日付を対象日の範囲から決める（12月→1月の年またぎ・うるう日に対応）。 */
    private LocalDate resolveTxDate(String monthText, String dayText,
                                    LocalDate periodFrom, LocalDate periodTo,
                                    int fileRow, List<RowError> errors) {
        int month;
        int day;
        try {
            month = Integer.parseInt(monthText);
            day = Integer.parseInt(dayText);
        } catch (NumberFormatException e) {
            errors.add(new RowError(fileRow, "TX_DATE", "月・日が読めません: " + monthText + "/" + dayText));
            return null;
        }
        if (periodFrom == null || periodTo == null) {
            return null;
        }
        List<LocalDate> candidates = new ArrayList<>();
        for (int year = periodFrom.getYear(); year <= periodTo.getYear(); year++) {
            try {
                LocalDate date = LocalDate.of(year, month, day);
                if (!date.isBefore(periodFrom) && !date.isAfter(periodTo)) {
                    candidates.add(date);
                }
            } catch (DateTimeException ignored) {
                // その年には無い日（うるう年でない2/29等）は候補にしない
            }
        }
        if (candidates.size() != 1) {
            errors.add(new RowError(fileRow, "TX_DATE_OUT_OF_PERIOD",
                    "明細の日付" + month + "/" + day + "が対象日の範囲（" + periodFrom + "〜" + periodTo
                            + "）に入りません"));
            return null;
        }
        return candidates.get(0);
    }

    /**
     * 金額の読み取り。空は「無し」で null。{@code ¥}・桁区切り・全角数字を受ける。
     * 表計算ソフトで保存し直して {@code ¥} が落ちた形も同じ数字として読む。
     * 読めない形は黙って0にせずエラーにする。
     */
    private BigDecimal parseAmount(String raw, int fileRow, String label, List<RowError> errors) {
        String s = trimSpaces(raw);
        if (s.isEmpty()) {
            return null;
        }
        boolean negative = false;
        if (s.startsWith("△") || s.startsWith("▲") || s.startsWith("-") || s.startsWith("－")) {
            negative = true;
            s = s.substring(1);
        }
        s = s.replace("¥", "").replace("￥", "").replace(",", "").replace("，", "");
        StringBuilder digits = new StringBuilder();
        for (char c : s.toCharArray()) {
            if (c >= '０' && c <= '９') {
                digits.append((char) (c - '０' + '0'));
            } else {
                digits.append(c);
            }
        }
        s = digits.toString().trim();
        // 金額列は DECIMAL(18,0)。19桁以上は取込時のDB例外(500)にせず行エラーにする（#1677）
        if (!s.matches("\\d+") || s.replaceFirst("^0+", "").length() > 18) {
            errors.add(new RowError(fileRow, "AMOUNT_FORMAT", label + "が読めません: " + raw));
            return null;
        }
        BigDecimal value = new BigDecimal(s);
        return negative ? value.negate() : value;
    }

    /** 摘要の空白（全角含む）を整える。 */
    static String normalizeDescription(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.replaceAll("[\\s　]+", " ").trim();
    }

    /**
     * 摘要から相手を取り出す。摘要の形を決め打ちしないため、
     * 先頭の取引種別（振込・振替等）だけを落とし、残りをそのまま相手とする。
     */
    static String extractCounterparty(String description) {
        if (description == null || description.isBlank()) {
            return null;
        }
        String s = description.trim();
        for (String prefix : List.of("振込", "振替", "口座振替", "入金", "出金", "払出", "預入")) {
            if (s.startsWith(prefix + " ") && s.length() > prefix.length() + 1) {
                return s.substring(prefix.length() + 1).trim();
            }
        }
        return s;
    }

    private static String trimSpaces(String s) {
        return s == null ? "" : s.replaceAll("^[\\s　]+|[\\s　]+$", "");
    }

    private static boolean eq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    private static boolean hasErrorAt(List<RowError> errors, int fileRow) {
        return errors.stream().anyMatch(e -> e.fileRow() == fileRow);
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
