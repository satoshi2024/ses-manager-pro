package com.ses.service.gl.bank;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * 銀行明細fileの形式ごとの読み取り部品（#1573）。
 *
 * <p>形式は file の見出しから自動で見分ける。知らない形は取り込まない。
 * 後から形式を足すときは、この interface の実装を1つ追加する。</p>
 */
public interface BankStatementParser {

    /** 形式コード（t_bank_statement_import.format_code）。 */
    String formatCode();

    /** この file の見出しがこの形式か。 */
    boolean supports(byte[] content);

    /**
     * 読み取る。1つでも合わなければ {@link BankStatementParseException} で
     * 行ごとの理由を全部返し、部分結果は返さない。
     */
    ParsedStatement parse(byte[] content);

    /** 読み取った明細file全体。 */
    record ParsedStatement(
            String formatCode,
            String branchName,
            String branchNumber,
            String accountType,
            String accountNumber,
            LocalDate periodFrom,
            LocalDate periodTo,
            BigDecimal openingBalance,
            BigDecimal closingBalance,
            List<ParsedLine> lines) {
    }

    /** 明細1行（始まりの残高行は含まない）。 */
    record ParsedLine(
            int lineNo,
            LocalDate txDate,
            String direction,
            BigDecimal amount,
            BigDecimal balanceAfter,
            String description,
            String counterpartyName) {
    }

    /** 行ごとの読み取りエラー（fileの行番号は見出しを1行目とする）。 */
    record RowError(int fileRow, String code, String detail) {
    }
}
