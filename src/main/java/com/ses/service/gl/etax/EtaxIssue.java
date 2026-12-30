package com.ses.service.gl.etax;

import java.util.List;

/**
 * 作る前の検査で見つかった、直す所。1つでもあればfileを出さない。
 * 文言は {@code gl.etax.issue.<code>} で、{@link #args} を位置引数にする。
 */
public record EtaxIssue(Code code, List<Object> args) {

    public enum Code {
        // 会社・期間
        COMPANY_NAME_MISSING, COMPANY_NAME_TOO_LONG, COMPANY_NAME_CHAR, PERIOD_MISSING,
        // 科目の対応
        ACCOUNT_CODE_MISSING, ACCOUNT_CODE_UNKNOWN, ACCOUNT_CODE_TITLE, ACCOUNT_CODE_TOTAL, ACCOUNT_CODE_SECTION,
        ACCOUNT_CODE_PARENT, ACCOUNT_CODE_DUPLICATE, ACCOUNT_NAME_CHAR, EQUITY_CODE_UNSUPPORTED, NOTE_CHAR, NOTES_EMPTY,
        // 金額と式
        AMOUNT_TOO_LONG, AMOUNT_NOT_INTEGER, STATEMENT_TOTAL_MISMATCH, STATEMENT_INVALID, COMPARE_MISMATCH,
        // 出来たfileの決まり
        FILE_COLUMN_COUNT, FILE_HEADER, FILE_ROW_KIND, FILE_LEVEL, FILE_CODE, FILE_DUPLICATE, FILE_REPEAT,
        FILE_AMOUNT, FILE_CHAR,
        // 勘定科目内訳明細書
        DETAIL_LEDGER_MISMATCH, DETAIL_TOTAL_MISMATCH, DETAIL_ROUTE_MISMATCH, DETAIL_PARTS_MISMATCH,
        DETAIL_FAMILY_OVER, DETAIL_NAME_MISSING, DETAIL_REQUIRED, DETAIL_TOO_LONG, DETAIL_CHAR, DETAIL_FORMAT,
        DETAIL_DATE, DETAIL_FILE_ROW,
        // 止めない知らせ
        DETAIL_BLANK, DETAIL_NOT_APPLICABLE, DETAIL_BUSINESS_OFFICE, DETAIL_INTEREST_DIFFERENT,
        DETAIL_MEMO_DROPPED, DETAIL_INPUT_UNUSED, DETAIL_INPUT_SETTLED, DETAIL_TYPE_MISSING
    }

    public static EtaxIssue of(Code code, Object... args) {
        return new EtaxIssue(code, List.of(args));
    }

    public String messageKey() {
        return "gl.etax.issue." + code.name();
    }
}
