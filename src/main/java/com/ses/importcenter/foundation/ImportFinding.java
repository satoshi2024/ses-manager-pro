package com.ses.importcenter.foundation;

/**
 * PII本文を含めず行番号・hash・固定codeで問題を示す。
 * {@code field} は対象項目のcanonical名（#391。画面・エラーCSVで「どの項目か」を示すため）。
 * 項目を特定できない場合はnull。
 */
public record ImportFinding(long sourceRowNumber, String sourceRowHash, String code, String message, String field) {
    public ImportFinding(long sourceRowNumber, String sourceRowHash, String code, String message) {
        this(sourceRowNumber, sourceRowHash, code, message, null);
    }
}
