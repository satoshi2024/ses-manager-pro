package com.ses.importcenter.foundation;

import com.ses.common.exception.BusinessException;

/**
 * CSV形式の誤りを原因別の文言へ写す（#390）。列名・行番号・列数だけを文言へ入れ、原文の値は出さない。
 * アップロード（400）と検証時の対応表不一致（409。#389）で共用する。
 */
public final class ImportCsvErrorMessages {
    private ImportCsvErrorMessages() { }

    public static BusinessException toBusinessException(SesCsvParser.CsvFormatException failure, int httpCode) {
        String detail = failure.detail() == null ? "" : failure.detail();
        return switch (failure.reason()) {
            case UNKNOWN_HEADER -> BusinessException.of(httpCode, "error.import.csv.unknownHeader", detail);
            case MISSING_REQUIRED_HEADER -> BusinessException.of(httpCode, "error.import.csv.missingRequiredHeader", detail);
            case DUPLICATE_HEADER -> BusinessException.of(httpCode, "error.import.csv.duplicateHeader", detail);
            case BLANK_HEADER -> BusinessException.of(httpCode, "error.import.csv.blankHeader");
            case NO_HEADER -> BusinessException.of(httpCode, "error.import.csv.noHeader");
            case COLUMN_COUNT_MISMATCH -> BusinessException.of(httpCode, "error.import.csv.columnCountMismatch", detail);
            case ROW_LIMIT -> BusinessException.of(httpCode, "error.import.csv.rowLimit");
            case BYTE_LIMIT, FIELD_LIMIT, COLUMN_LIMIT -> BusinessException.of(httpCode, "error.import.csv.sizeLimit");
            case ENCODING -> BusinessException.of(httpCode, "error.import.csv.encoding");
            case BOM_ENCODING_MISMATCH -> BusinessException.of(httpCode, "error.import.csv.bomEncodingMismatch");
            case STRUCTURE -> BusinessException.of(httpCode, "error.import.csv.structure", detail);
            case EXTENSION, ZIP_FORMAT -> BusinessException.of(httpCode, "error.import.csv.notCsv");
            case HEADER_MAPPING_MISMATCH -> BusinessException.of(httpCode, "error.import.mappingHeaderMismatch",
                    detail, failure.detail2() == null ? "" : failure.detail2());
            case OTHER -> BusinessException.of(httpCode, "error.import.uploadReadFailed");
        };
    }
}
