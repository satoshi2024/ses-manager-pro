package com.ses.dto.gl;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** 銀行明細CSV取込・対応づけ・残高照合のDTO（#1573）。 */
public final class GlBankStatementDtos {

    private GlBankStatementDtos() {
    }

    /** 法人の口座（店番号・入金取込元の設定を含む）。 */
    @Data
    public static class AccountView {
        private Long bankAccountId;
        private Long legalEntityId;
        private String bankName;
        private String branchName;
        private String branchNumber;
        private String accountType;
        private String accountNumber;
        private String depositSource;
        private Long freeeWalletableId;
        private Integer defaultFlag;
        private LocalDate lastPeriodTo;
        private BigDecimal bankBalance;
        private BigDecimal glBalance;
        private BigDecimal balanceDiff;
        private Long unprocessedCount;
        /** 差し引かれた振込手数料として認める上限（円。システム設定）。画面の手数料の初期値に使う（#1856）。 */
        private BigDecimal feeLimit;
    }

    /** 口座の店番号・入金取込元の設定。 */
    @Data
    public static class AccountSettingRequest {
        @Size(max = 10, message = "error.gl.bank.validation.branchNumberTooLong")
        private String branchNumber;
        @NotBlank(message = "error.gl.bank.validation.depositSourceRequired")
        private String depositSource;
        /** freeeの銀行口座ID（walletable_id。口座ごとのfreee取得で他口座を混ぜないため）。 */
        private Long freeeWalletableId;
    }

    /** 取込前の確認（確定するまで何も保存しない）。 */
    @Data
    public static class PreviewView {
        private Long bankAccountId;
        private String formatCode;
        private String fileName;
        private String fileSha256;
        private LocalDate periodFrom;
        private LocalDate periodTo;
        private BigDecimal openingBalance;
        private BigDecimal closingBalance;
        private int lineCount;
        private int newLineCount;
        private int duplicateLineCount;
        private List<String> warnings;
        private List<LineView> lines;
    }

    /** 取込記録。 */
    @Data
    public static class ImportView {
        private Long importId;
        private Long bankAccountId;
        private String formatCode;
        private String fileName;
        private String fileSha256;
        private Long fileSize;
        private LocalDate periodFrom;
        private LocalDate periodTo;
        private BigDecimal openingBalance;
        private BigDecimal closingBalance;
        private Integer lineCount;
        private Integer importedLineCount;
        private Integer duplicateLineCount;
        private LocalDateTime importedAt;
    }

    /** 明細行（候補・対応づけを含む）。 */
    @Data
    public static class LineView {
        private Long lineId;
        private Long bankAccountId;
        private Long importId;
        private Integer lineNo;
        private LocalDate txDate;
        private String direction;
        private BigDecimal amount;
        private BigDecimal balanceAfter;
        private String description;
        private String counterpartyName;
        private String status;
        private String excludeReason;
        private Long glEntryId;
        private boolean duplicate;
        private List<CandidateView> candidates;
        /** 候補が全体上限（50件）を超えて打ち切られたか。画面で続きがある旨を表示する。 */
        private boolean candidatesTruncated;
        private List<LinkView> links;
    }

    /** 対応づけ候補（人が確定する。自動確定しない）。 */
    @Data
    public static class CandidateView {
        /** INVOICE / BP_PAYMENT / EXPENSE_REQUEST / ACCOUNT / TRANSFER */
        private String type;
        private Long targetId;
        private String label;
        private BigDecimal amount;
        /** 支払日・入金日・期日・仕訳日など、候補の代表日（#1663。同額候補の区別に使う）。 */
        private LocalDate date;
        /** 対象月（BP支払の稼働月・請求書の請求月。yyyy-MM、#1663）。 */
        private String targetMonth;
        /** 要員名（BP支払・経費。#1663）。 */
        private String personName;
        /** 案件名（BP支払。#1663）。 */
        private String projectName;
        private int score;
        private boolean amountMatch;
        private boolean nameMatch;
        private boolean alreadyPaid;
        private String accountCode;
        private String accountName;
        private String taxCode;
        private String note;
    }

    /** 対応づけ済みの内容。 */
    @Data
    public static class LinkView {
        private String linkType;
        private Long targetId;
        private BigDecimal amount;
        private BigDecimal feeAmount;
        private Long glEntryId;
        private Integer createdByStatement;
    }

    /** 入金を請求書へ対応づける（既存 addPayment 経由で仕訳ができる）。 */
    @Data
    public static class MatchInvoiceRequest {
        @NotNull(message = "error.gl.bank.validation.invoiceRequired")
        private Long invoiceId;
        /** 差し引かれた振込手数料（任意。入金額+手数料が請求残高と合う想定）。 */
        @Digits(integer = 18, fraction = 100, message = "error.gl.validation.amountTooLarge")
        private BigDecimal fee;
    }

    /** 1 つの入金を、複数の請求書・登録済みの入金へ分けて対応づける（#1858）。 */
    @Data
    public static class MatchInvoicesRequest {
        private List<@NotNull(message = "error.gl.bank.validation.invoiceRequired") @jakarta.validation.Valid InvoiceAllocation> invoices;
        /** 登録済みで、まだ銀行明細につないでいない入金。金額は入金のまま使う。 */
        private List<Long> paymentIds;
    }

    /** 請求書 1 件へ充てる金額と、差し引かれた振込手数料。 */
    @Data
    public static class InvoiceAllocation {
        @NotNull(message = "error.gl.bank.validation.invoiceRequired")
        private Long invoiceId;
        @NotNull(message = "error.gl.bank.splitAmountInvalid")
        @Digits(integer = 18, fraction = 100, message = "error.gl.validation.amountTooLarge")
        private BigDecimal amount;
        @Digits(integer = 18, fraction = 100, message = "error.gl.validation.amountTooLarge")
        private BigDecimal fee;
    }

    /** 出金をBP支払・経費（複数可）へ対応づける。差が手数料なら feeAmount に入れる。 */
    @Data
    public static class MatchPaymentsRequest {
        private List<Long> bpPaymentIds;
        private List<Long> expenseIds;
        /** 画面で「支払済（つなぐだけ）」と見せた相手。未払に戻っていたら、黙って支払済にせず知らせる（#1868）。 */
        private List<Long> shownPaidBpPaymentIds;
        private List<Long> shownPaidExpenseIds;
        @Digits(integer = 18, fraction = 100, message = "error.gl.validation.amountTooLarge")
        private BigDecimal feeAmount;
    }

    /** 科目を選んで仕訳にする（摘要規則の候補もここで確定する）。 */
    @Data
    public static class MatchAccountRequest {
        @NotBlank(message = "error.gl.bank.validation.accountRequired")
        private String accountCode;
        private String taxCode;
        /** 確定と同時に摘要規則として覚えるか。 */
        private Boolean saveRule;
    }

    /** 口座間の振替として両方の明細を1つの仕訳にする。 */
    @Data
    public static class MatchTransferRequest {
        @NotNull(message = "error.gl.bank.validation.transferLineRequired")
        private Long otherLineId;
    }

    /** 既存の入金行（t_invoice_payment）または確定仕訳（t_gl_entry）へつなぐだけ（二重計上しない）。 */
    @Data
    public static class MatchExistingRequest {
        @NotBlank(message = "error.gl.bank.validation.linkTypeRequired")
        private String linkType;
        @NotNull(message = "error.gl.bank.validation.targetIdRequired")
        private Long targetId;
    }

    /** 対応づけ解除（未処理へ戻す）。 */
    @Data
    public static class UnlinkRequest {
        @Size(max = 500, message = "error.gl.bank.validation.unlinkReasonTooLong")
        private String reason;
    }

    /** 対象外にする。 */
    @Data
    public static class ExcludeRequest {
        @NotBlank(message = "error.gl.bank.validation.excludeReasonRequired")
        @Size(max = 500, message = "error.gl.bank.validation.excludeReasonTooLong")
        private String reason;
    }

    /** 摘要規則。 */
    @Data
    public static class RuleView {
        private Long ruleId;
        private Long legalEntityId;
        private Long bankAccountId;
        private String direction;
        private String matchType;
        private String pattern;
        private String accountCode;
        private String accountName;
        private String taxCode;
        private Integer priority;
        private Integer enabled;
    }

    /** 摘要規則の保存。 */
    @Data
    public static class RuleSaveRequest {
        @NotNull(message = "error.gl.bank.validation.legalEntityRequired")
        private Long legalEntityId;
        private Long bankAccountId;
        @NotBlank(message = "error.gl.bank.validation.directionRequired")
        private String direction;
        private String matchType;
        @NotBlank(message = "error.gl.bank.validation.patternRequired")
        @Size(max = 255, message = "error.gl.bank.validation.patternTooLong")
        private String pattern;
        @NotBlank(message = "error.gl.bank.validation.accountRequired")
        private String accountCode;
        private String taxCode;
        private Integer priority;
    }

    /** 残高照合（銀行にだけある／会計にだけある一覧つき）。 */
    @Data
    public static class ReconciliationView {
        private Long bankAccountId;
        private LocalDate asOf;
        private BigDecimal bankBalance;
        private BigDecimal glBalance;
        private BigDecimal diff;
        private boolean matched;
        private long bankOnlyCount;
        private long glOnlyCount;
        private long unassignedGlCount;
        private List<LineView> bankOnly;
        private List<GlOnlyView> glOnly;
        private List<GlOnlyView> unassignedGl;
    }

    /** 会計にだけある預金明細。 */
    @Data
    public static class GlOnlyView {
        private Long entryId;
        private Integer entryNumber;
        private LocalDate txDate;
        private String summary;
        private String side;
        private BigDecimal amount;
        private String sourceType;
        private Long sourceId;
    }
}
