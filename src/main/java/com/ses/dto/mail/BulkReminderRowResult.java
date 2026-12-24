package com.ses.dto.mail;

import lombok.AllArgsConstructor;
import lombok.Data;

/**
 * 一括督促の請求書単位の結果行（R3R-20）。
 * 請求書IDとreasonを保持し、送信/失敗/skipを行と1対1で対応付けられるようにする。
 * 画面の「請求書番号」列には内部IDではなく invoiceNo を出す（#1217。請求書が見つからない行は null）。
 */
@Data
@AllArgsConstructor
public class BulkReminderRowResult {
    private Long invoiceId;
    /** 請求書番号（表示用。見つからない請求書では null） */
    private String invoiceNo;
    /** QUEUED / SENT / DRY_RUN / SKIPPED / FAILED */
    private String status;
    /** 失敗・skip の理由（i18nキー。成功時は null） */
    private String reason;
    /** 送信受付ID（skip/失敗時は null） */
    private Long deliveryId;

    public BulkReminderRowResult(Long invoiceId, String status, String reason, Long deliveryId) {
        this(invoiceId, null, status, reason, deliveryId);
    }
}
