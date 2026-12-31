package com.ses.dto.gl;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** 会計月締め・期確定（AC-05 #1569）のDTO群。 */
public final class GlClosingDtos {

    private GlClosingDtos() {
    }

    @Data
    public static class MonthStatusView {
        private Long legalEntityId;
        private Long periodId;
        private String periodName;
        private String workMonth;
        private String glStatus;
        private boolean businessMonthClosed;
        private LocalDateTime closedAt;
        private Long closedBy;
        private String bankDiffOverrideReason;
        private long pendingAutoJournalCount;
        private long draftCount;
        private boolean readyToClose;
        private List<CheckItem> blockers;
        private List<CheckItem> warnings;
    }

    @Data
    public static class CheckItem {
        private String code;
        private String message;
        private Long count;
        private BigDecimal amount;
    }

    @Data
    public static class MonthCloseRequest {
        @NotNull(message = "error.gl.validation.legalEntityRequired")
        private Long legalEntityId;
        @NotBlank(message = "error.gl.validation.workMonthRequired")
        private String workMonth;
        @Size(max = 500, message = "error.gl.validation.reasonTooLong")
        private String reason;
        @Size(max = 500, message = "error.gl.validation.reasonTooLong")
        private String bankDiffOverrideReason;
        @Size(max = 500, message = "error.gl.validation.reasonTooLong")
        private String businessArOverrideReason;
    }

    @Data
    public static class MonthReopenRequest {
        @NotNull(message = "error.gl.validation.legalEntityRequired")
        private Long legalEntityId;
        @NotBlank(message = "error.gl.validation.workMonthRequired")
        private String workMonth;
        @NotBlank(message = "error.gl.validation.reasonRequired")
        @Size(max = 500, message = "error.gl.validation.reasonTooLong")
        private String reason;
    }

    @Data
    public static class PeriodFinalizeRequest {
        @Size(max = 500, message = "error.gl.validation.reasonTooLong")
        private String reason;
    }

    @Data
    public static class PeriodReopenRequest {
        @NotBlank(message = "error.gl.validation.reasonRequired")
        @Size(max = 500, message = "error.gl.validation.reasonTooLong")
        private String reason;
    }

    @Data
    public static class TaxFiledRequest {
        @NotNull(message = "error.gl.validation.txDateRequired")
        private LocalDate taxFiledDate;
        @Size(max = 500, message = "error.gl.validation.reasonTooLong")
        private String reason;
    }

    @Data
    public static class PeriodEventView {
        private Long id;
        private Long legalEntityId;
        private Long periodId;
        private String workMonth;
        private String eventType;
        private String fromStatus;
        private String toStatus;
        private Long actorId;
        private String actorName;
        private LocalDateTime eventAt;
        private String reason;
    }

    @Data
    public static class PendingIgnoreRequest {
        @NotBlank(message = "error.gl.validation.reasonRequired")
        @Size(max = 500, message = "error.gl.validation.reasonTooLong")
        private String reason;
    }

    @Data
    public static class PendingItemView {
        private Long id;
        private Long legalEntityId;
        private String workMonth;
        private String sourceType;
        private Long sourceId;
        private String sourceEvent;
        /** 再試行可能な自動仕訳依頼ID。依頼が無い停止項目は null（画面は再試行ボタンを出さない）。 */
        private Long postingRequestId;
        private String reasonCode;
        private String reasonMessage;
        private String status;
        private String resolutionNote;
        private LocalDateTime createdAt;
    }
}
