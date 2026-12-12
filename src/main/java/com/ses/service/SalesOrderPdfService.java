package com.ses.service;

import com.ses.entity.SalesOrder;

import java.util.Locale;

/**
 * 注文請書PDF生成サービス（order-acceptance-workflow design §3）。
 * 注文請書PDFはcompany/legal entity・注文条件・明細・顧客PO参照を印字し、
 * 文書台帳（ORDER_ACKNOWLEDGEMENT）へ登録する。
 */
public interface SalesOrderPdfService {

    /**
     * 注文請書PDF生成の結果。文書台帳への登録は別トランザクション（NOT_SUPPORTED）で
     * commitされるため、呼び出し側が外側トランザクションのsnapshotから引き直すと
     * 初回発行時に見えない（#239）。登録したdocumentIdはここで直接受け渡す。
     */
    record GeneratedPdf(byte[] pdf, Long documentId) {}

    /** 注文請書PDFを生成する（文書台帳へ冪等登録し、バイト列とdocumentIdを返す）。 */
    GeneratedPdf generate(SalesOrder order);

    /** 指定ロケールで注文請書PDFを生成する。 */
    GeneratedPdf generate(SalesOrder order, Locale locale);
}
