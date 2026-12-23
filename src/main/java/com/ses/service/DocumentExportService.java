package com.ses.service;

import com.ses.dto.document.DocumentSearchQuery;

import java.io.OutputStream;

/**
 * 税務調査用一括エクスポートサービス（T026）。
 */
public interface DocumentExportService {

    /**
     * 検索条件に一致する文書群のファイルと manifest.csv を含む ZIP アーカイブをストリームへ出力する。
     *
     * <p>manifest の {@code hash_verification_result} は実際に読み取った内容で判定する（#1014）:
     * {@code MATCH}=内容のSHA-256が記録と一致、{@code MISMATCH}=読めたが一致しない（実体は含む）、
     * {@code UNREADABLE}=実体を読めない（実体は含まない）、{@code DISPOSED}=廃棄済（実体は含まない）、
     * {@code SKIPPED}=ウイルス検査がCLEANでない（実体は含まない）。
     * 判定結果を集めるため manifest.csv はZIPの最後のエントリになる。</p>
     *
     * @param query  検索クエリ
     * @param os     出力ストリーム
     */
    void exportTaxZip(DocumentSearchQuery query, OutputStream os);
}
