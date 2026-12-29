package com.ses.service.gl.bank;

import java.util.List;

/**
 * 銀行明細fileを読み取れなかったときの例外（#1573）。
 * どの行が合わないかを全部持つ。1件も取り込まない。
 */
public class BankStatementParseException extends RuntimeException {

    private final List<BankStatementParser.RowError> errors;

    public BankStatementParseException(List<BankStatementParser.RowError> errors) {
        super(errors.isEmpty() ? "bank statement parse failed"
                : errors.get(0).code() + " (row " + errors.get(0).fileRow() + "): " + errors.get(0).detail());
        this.errors = List.copyOf(errors);
    }

    public List<BankStatementParser.RowError> errors() {
        return errors;
    }
}
