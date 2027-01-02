package com.ses.dto.gl;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** 自動仕訳（#1570 / #1571 / #1572）のDTO群。 */
public final class GlAutoPostingDtos {

    private GlAutoPostingDtos() {
    }

    @Data
    public static class PostingRuleView {
        private Long id;
        private Long legalEntityId;
        private String ruleCode;
        private String eventType;
        private String name;
        private String debitAccountCode;
        private String creditAccountCode;
        private String taxCode;
        private String dateBasis;
        private Integer enabled;
        private boolean overridden;
        private Integer version;
    }

    @Data
    public static class PostingRuleUpdateRequest {
        @NotNull(message = "error.gl.validation.legalEntityRequired")
        private Long legalEntityId;
        @Size(max = 20, message = "error.gl.validation.codeTooLong")
        private String debitAccountCode;
        @Size(max = 20, message = "error.gl.validation.codeTooLong")
        private String creditAccountCode;
        @Size(max = 500, message = "error.gl.validation.reasonTooLong")
        private String reason;
    }

    @Data
    public static class PostingRequestView {
        private Long id;
        private Long legalEntityId;
        private String sourceType;
        private Long sourceId;
        private String sourceEvent;
        private Integer eventSeq;
        private String workMonth;
        private LocalDate transactionDate;
        private String status;
        private Long entryId;
        private String reasonCode;
        private String reasonMessage;
        private Integer attemptCount;
        private LocalDateTime createdAt;
        private LocalDateTime updatedAt;
    }

    @Data
    public static class BackfillResult {
        private int enqueued;
        private int posted;
        private int stopped;
        private int skipped;
    }

    @Data
    public static class FreeeSalesDateDiffView {
        private Long invoiceId;
        private String invoiceNo;
        private String billingMonth;
        private String externalDealId;
        private LocalDate sentIssueDate;
        private LocalDate expectedRevenueDate;
        private String reason;
    }

    @Data
    public static class BpPaymentTaxUpdateRequest {
        /** 画面を開いた時の版（#1902）。今の版と違えば、ほかの人が先に直している。 */
        private Integer version;
        /** 税抜金額（#1906）。原価を税込で入れた行を、税抜に直す時に送る。省略した時は今の金額のまま。 */
        private BigDecimal amount;
        private BigDecimal taxRate;
        @Digits(integer = 18, fraction = 100, message = "error.gl.validation.amountTooLarge")
        private BigDecimal taxAmount;
        private Boolean taxAmountFromInvoice;
        private LocalDate serviceEndDate;
        private Boolean companyBearsPayment;
        /** true の時だけ、取引先マスタの今の登録番号で登録の有無を判定し直す（#1857）。 */
        private Boolean recheckRegistration;
        private Long paidBankAccountId;
        @Digits(integer = 18, fraction = 100, message = "error.gl.validation.amountTooLarge")
        private BigDecimal bankTransferFee;
    }

    @Data
    public static class BpCapWarningView {
        private Long bpCompanyId;
        private String bpCompanyName;
        private String periodName;
        private LocalDate periodStart;
        private LocalDate periodEnd;
        private BigDecimal cumulativeGrossAmount;
        private BigDecimal capAmount;
        private BigDecimal warningThreshold;
        private BigDecimal usagePercent;
        private boolean warning;
        private boolean exceeded;
    }

    @Data
    public static class ExpenseCategorySaveRequest {
        private Long legalEntityId;
        @Size(max = 30, message = "error.gl.validation.codeTooLong")
        private String categoryCode;
        @Size(max = 100, message = "error.gl.validation.nameTooLong")
        private String name;
        @Size(max = 20, message = "error.gl.validation.codeTooLong")
        private String accountCode;
        @Size(max = 40, message = "error.gl.validation.codeTooLong")
        private String defaultTaxCode;
        @Size(max = 30, message = "error.gl.validation.codeTooLong")
        private String defaultLedgerOnlyReason;
        private Integer requiresAccountSelection;
        private Integer sortOrder;
        private Integer enabled;
    }

    @Data
    public static class ExpenseAccountingConfirmRequest {
        @Size(max = 20, message = "error.gl.validation.codeTooLong")
        private String expenseAccountCode;
        @Size(max = 40, message = "error.gl.validation.codeTooLong")
        private String taxCode;
        @Digits(integer = 18, fraction = 100, message = "error.gl.validation.amountTooLarge")
        private BigDecimal taxAmount;
        @Size(max = 30, message = "error.gl.validation.codeTooLong")
        private String ledgerOnlyReason;
        private String counterpartyName;
        private String invoiceRegNo;
        private Integer hasInvoiceReg;
    }

    @Data
    public static class ExpenseMarkPaidRequest {
        private LocalDate paidDate;
        private Long bankAccountId;
    }
}
