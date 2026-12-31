package com.ses.dto.gl;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** 仕訳（AC-03 #1567）のDTO群。 */
public final class GlJournalDtos {

    private GlJournalDtos() {
    }

    @Data
    public static class LineRequest {
        @NotBlank(message = "error.gl.validation.sideRequired")
        private String side;
        @NotNull(message = "error.gl.validation.accountRequired")
        private Long accountId;
        private String subledgerType = "NONE";
        private Long subledgerId;
        @Size(max = 200, message = "error.gl.validation.nameTooLong")
        private String subledgerName;
        @NotNull(message = "error.gl.validation.amountRequired")
        // t_gl_line.amount は DECIMAL(18,0)。19桁以上はDB例外(500)にせず入力エラーにする（#1677）
        @Digits(integer = 18, fraction = 100, message = "error.gl.validation.amountTooLarge")
        private BigDecimal amount;
        private String taxCode;
        @Digits(integer = 18, fraction = 100, message = "error.gl.validation.amountTooLarge")
        private BigDecimal taxAmount;
        @Size(max = 20, message = "error.gl.validation.codeTooLong")
        private String counterpartyRegNo;
        private Integer invoiceRegistered;
        @Size(max = 500, message = "error.gl.validation.summaryTooLong")
        private String description;
        // quantity は DECIMAL(14,2)、unit_price は DECIMAL(18,2)（#1677）
        @Digits(integer = 12, fraction = 2, message = "error.gl.validation.numberTooLarge")
        private BigDecimal quantity;
        @Digits(integer = 16, fraction = 2, message = "error.gl.validation.numberTooLarge")
        private BigDecimal unitPrice;
    }

    @Data
    public static class DraftSaveRequest {
        @NotNull(message = "error.gl.validation.legalEntityRequired")
        private Long legalEntityId;
        @NotNull(message = "error.gl.validation.txDateRequired")
        private LocalDate transactionDate;
        private String entryType = "NORMAL";
        @NotBlank(message = "error.gl.validation.summaryRequired")
        @Size(max = 500, message = "error.gl.validation.summaryTooLong")
        private String summary;
        private Integer priorMonthFlag = 0;
        private Long templateId;
        private Integer version;
        /** 即時確定の依頼番号（画面が作る UUID）。同じ番号は 1 回だけ計上し、2 回目は先の仕訳を返す（GL-R16）。 */
        @Size(max = 64, message = "error.gl.validation.requestKeyTooLong")
        private String requestKey;
        @NotEmpty(message = "error.gl.validation.linesRequired")
        @Valid
        private List<LineRequest> lines;
    }

    @Data
    public static class DraftPostRequest {
        private Integer version;
    }

    @Data
    public static class ReverseRequest {
        @NotBlank(message = "error.gl.validation.reasonRequired")
        @Size(max = 500, message = "error.gl.validation.reasonTooLong")
        private String reason;
        /** 元月が締まっている場合のみ指定（開いている月の日付）。 */
        private LocalDate reversalDate;
    }

    @Data
    public static class CorrectRequest {
        @NotBlank(message = "error.gl.validation.reasonRequired")
        @Size(max = 500, message = "error.gl.validation.reasonTooLong")
        private String reason;
        private LocalDate reversalDate;
        @NotNull(message = "error.gl.validation.txDateRequired")
        private LocalDate correctedDate;
        @NotBlank(message = "error.gl.validation.summaryRequired")
        @Size(max = 500, message = "error.gl.validation.summaryTooLong")
        private String correctedSummary;
        @NotEmpty(message = "error.gl.validation.linesRequired")
        @Valid
        private List<LineRequest> correctedLines;
    }

    @Data
    public static class DraftView {
        private Long id;
        private Long legalEntityId;
        private LocalDate transactionDate;
        private String entryType;
        private String summary;
        private Integer priorMonthFlag;
        private Long templateId;
        private BigDecimal totalDebit;
        private BigDecimal totalCredit;
        private BigDecimal difference;
        private Integer version;
        private LocalDateTime createdAt;
        private LocalDateTime updatedAt;
        private List<LineView> lines;
        private List<AttachmentView> attachments;
    }

    @Data
    public static class EntryView {
        private Long id;
        private Long legalEntityId;
        private Long periodId;
        private Integer entryNumber;
        private LocalDate transactionDate;
        private LocalDateTime enteredAt;
        private Long enteredBy;
        private String enteredByName;
        private Long confirmedBy;
        private String confirmedByName;
        private String summary;
        private String entryType;
        private String sourceType;
        private Long sourceId;
        private String sourceEvent;
        private Long originalEntryId;
        private Long reversalEntryId;
        private Long linkedReversalEntryId;
        private List<Long> linkedCorrectionEntryIds;
        // 関連仕訳は画面に内部IDでなく仕訳番号（期が違うときは期番号も）で出す（#1667）
        private Integer periodNumber;
        private Integer originalEntryNumber;
        private Integer originalPeriodNumber;
        private Integer reversalEntryNumber;
        private Integer reversalPeriodNumber;
        private Integer linkedReversalEntryNumber;
        private Integer linkedReversalPeriodNumber;
        private List<LinkedEntryView> linkedCorrections;
        private boolean reversed;
        private Integer lateEntryFlag;
        private Integer priorMonthFlag;
        private String reason;
        private BigDecimal totalDebit;
        private BigDecimal totalCredit;
        private List<LineView> lines;
        private List<AttachmentView> attachments;
    }

    /** 関連仕訳へのリンク表示用（IDは遷移用、番号は表示用）。 */
    @Data
    public static class LinkedEntryView {
        private Long id;
        private Integer entryNumber;
        private Integer periodNumber;
    }

    @Data
    public static class LineView {
        private Long id;
        private Integer lineNo;
        private String side;
        private Long accountId;
        private String accountCode;
        private String accountName;
        private String accountCategory;
        private String subledgerType;
        private Long subledgerId;
        private String subledgerName;
        private BigDecimal amount;
        private String taxCode;
        private String taxCodeName;
        private BigDecimal taxRate;
        private BigDecimal deductibleRatio;
        private BigDecimal taxAmount;
        private String counterpartyRegNo;
        private Integer invoiceRegistered;
        private String description;
        private BigDecimal quantity;
        private BigDecimal unitPrice;
    }

    @Data
    public static class AttachmentView {
        private Long id;
        private Long draftId;
        private Long entryId;
        private String originalName;
        private String contentType;
        private Long fileSize;
        private LocalDateTime uploadedAt;
    }

    @Data
    public static class TemplateView {
        private Long id;
        private String templateCode;
        private String name;
        private String defaultSummary;
        private Integer recurringMonthly;
        private Integer recurringDay;
        private List<TemplateLineView> lines;
    }

    @Data
    public static class TemplateLineView {
        private Integer lineNo;
        private String side;
        private String accountCode;
        private String taxCode;
        private String description;
    }

    @Data
    public static class IntegrityReport {
        private LocalDateTime checkedAt;
        private boolean ok;
        private int mismatchCount;
        private List<IntegrityMismatch> mismatches;
    }

    @Data
    public static class IntegrityMismatch {
        private Long entryId;
        private Integer entryNumber;
        private Long legalEntityId;
        private LocalDate transactionDate;
        private BigDecimal headerDebit;
        private BigDecimal headerCredit;
        private BigDecimal lineDebit;
        private BigDecimal lineCredit;
    }
}
