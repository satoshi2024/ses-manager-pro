package com.ses.service;

import com.ses.dto.InvoiceDetailDto;

import java.util.Locale;

/**
 * 請求書PDF生成サービス。
 */
public interface InvoicePdfService {

    /**
     * 請求書詳細からA4のPDFバイト列を生成する。
     * 日本語描画用のCJKフォントが環境に見つからない場合は BusinessException を投げる。
     */
    byte[] generate(InvoiceDetailDto detail);

    /** locale に追随して生成する（#858項目9。法定記載事項は日本語併記）。 */
    default byte[] generate(InvoiceDetailDto detail, Locale locale) {
        return generate(detail);
    }

    /**
     * 送付した請求書の控えを文書台帳へ残す。発行回数は数えず、PDFも返さない（#1879）。
     * メールで送らない請求書は、誰もPDFを開かないと控えが残らないため、送付済にした時に呼ぶ。
     */
    default void archiveSent(InvoiceDetailDto detail) {
    }
}
