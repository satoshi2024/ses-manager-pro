package com.ses.dto.invoice;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

/** 請求書の一括送付（#1867）。 */
public final class InvoiceBulkSendDtos {

    /** 1回で扱える件数。請求書の一覧に一度に出せる件数と同じ。 */
    public static final int MAX_INVOICES = 100;

    private InvoiceBulkSendDtos() {
    }

    @Data
    public static class SendRequest {
        @NotNull(message = "error.invoice.bulkSend.noTarget")
        @Size(min = 1, max = MAX_INVOICES, message = "error.invoice.bulkSend.tooMany")
        private List<@NotNull(message = "error.invoice.bulkSend.noTarget") @Valid Target> invoices;
    }

    /** 確認の画面で見せた請求書と、その時の版。 */
    @Data
    public static class Target {
        @NotNull(message = "error.invoice.bulkSend.noTarget")
        private Long invoiceId;
        @NotNull(message = "error.common.optimisticLock")
        private Integer version;
    }

    /** 送付の前の確認の1行。送れない行は理由を持つ。見えない請求書は番号も返さない。 */
    @Data
    public static class PreviewRow {
        private Long invoiceId;
        private Integer version;
        private String invoiceNo;
        private String customerName;
        private BigDecimal total;
        /** true=承認の後にメールで送る。false=送付済にするだけで、メールは送らない。 */
        private boolean email;
        private String recipient;
        /** 登録番号・振込先などの注意（文言のkey）。送付は止めない。 */
        private List<String> warnings = List.of();
        private boolean sendable;
        private String reason;
    }

    /** 送付の申請の結果の1行。 */
    @Data
    public static class ResultRow {
        public static final String REQUESTED = "REQUESTED";
        public static final String SKIPPED = "SKIPPED";
        public static final String FAILED = "FAILED";

        private Long invoiceId;
        private String invoiceNo;
        /** REQUESTED=申請した / SKIPPED=申請済み・送付済みのため何もしない / FAILED=申請できない */
        private String status;
        private String reason;
    }
}
