package com.ses.dto.gl;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** 帳簿（AC-04 #1568）のDTO群。 */
public final class GlBookDtos {

    private GlBookDtos() {
    }

    @Data
    public static class JournalFilter {
        private Long legalEntityId;
        private LocalDate dateFrom;
        private LocalDate dateTo;
        private BigDecimal minAmount;
        private BigDecimal maxAmount;
        private String partnerName;
        private Long accountId;
        private String summary;
        private Integer entryNumber;
        private LocalDate enteredFrom;
        private LocalDate enteredTo;
        private Long enteredBy;
        private String entryType;
        private String taxCode;
        private Boolean lateOnly;
        private boolean includeClosingAdj = true;
        private int page = 1;
        private int size = 50;
    }

    @Data
    public static class JournalPage {
        private List<GlJournalDtos.EntryView> items;
        private long total;
        private int page;
        private int size;
        private BigDecimal totalDebit;
        private BigDecimal totalCredit;
    }

    @Data
    public static class GeneralLedgerResponse {
        private Long legalEntityId;
        private Long accountId;
        private String accountCode;
        private String accountName;
        private String normalBalance;
        private LocalDate dateFrom;
        private LocalDate dateTo;
        private BigDecimal openingBalance;
        private BigDecimal totalDebit;
        private BigDecimal totalCredit;
        private BigDecimal closingBalance;
        private List<GeneralLedgerRow> rows;
    }

    @Data
    public static class GeneralLedgerRow {
        private Long entryId;
        private Integer entryNumber;
        private LocalDate transactionDate;
        private LocalDateTime enteredAt;
        private String entryType;
        private String counterpartAccount;
        private String summary;
        private String subledgerName;
        private BigDecimal debit;
        private BigDecimal credit;
        private BigDecimal balance;
        private String sourceType;
        private Long sourceId;
        private Integer lateEntryFlag;
        private Integer priorMonthFlag;
        private Long originalEntryId;
    }

    @Data
    public static class SubledgerResponse {
        private String subledgerKind;
        private LocalDate dateFrom;
        private LocalDate dateTo;
        private BigDecimal totalDebit;
        private BigDecimal totalCredit;
        private BigDecimal closingBalance;
        private List<SubledgerGroup> groups;
        private List<DailyTotal> dailyTotals;
    }

    @Data
    public static class SubledgerGroup {
        private String accountCode;
        private String accountName;
        private String partnerName;
        private BigDecimal openingBalance;
        private BigDecimal totalDebit;
        private BigDecimal totalCredit;
        private BigDecimal closingBalance;
        private List<SubledgerRow> rows;
    }

    @Data
    public static class SubledgerRow {
        private Long entryId;
        private Integer entryNumber;
        private LocalDate transactionDate;
        private String entryType;
        private String summary;
        private String description;
        private BigDecimal quantity;
        private BigDecimal unitPrice;
        private BigDecimal debit;
        private BigDecimal credit;
        private BigDecimal balance;
        private String taxCode;
        private BigDecimal taxAmount;
        private String counterpartyRegNo;
        private String sourceType;
        private Long sourceId;
    }

    @Data
    public static class DailyTotal {
        private LocalDate date;
        private BigDecimal amount;
    }

    @Data
    public static class TrialBalanceResponse {
        private Long legalEntityId;
        private LocalDate dateFrom;
        private LocalDate dateTo;
        private boolean includeClosingAdj;
        private boolean provisionalOpening;
        private List<TrialBalanceRow> rows;
        private BigDecimal sumOpeningDebit;
        private BigDecimal sumOpeningCredit;
        private BigDecimal sumPeriodDebit;
        private BigDecimal sumPeriodCredit;
        private BigDecimal sumClosingDebit;
        private BigDecimal sumClosingCredit;
        private boolean balanced;
    }

    @Data
    public static class TrialBalanceRow {
        private Long accountId;
        private String accountCode;
        private String accountName;
        private String category;
        private String displaySection;
        private String normalBalance;
        private BigDecimal openingDebit;
        private BigDecimal openingCredit;
        private BigDecimal periodDebit;
        private BigDecimal periodCredit;
        private BigDecimal closingDebit;
        private BigDecimal closingCredit;
    }

    @Data
    public static class ReconciliationDiagnostics {
        private LocalDate dateTo;
        private boolean allOk;
        private boolean journalTrialBalanceMatch;
        private BigDecimal journalTotalDebit;
        private BigDecimal journalTotalCredit;
        private BigDecimal trialBalanceTotalDebit;
        private BigDecimal trialBalanceTotalCredit;
        private boolean subledgerGlMatch;
        private BigDecimal glArBalance;
        private BigDecimal subledgerArBalance;
        private boolean businessArMatch;
        private BigDecimal businessArTotal;
        private List<ArMismatchItem> arMismatches;
    }

    @Data
    public static class ArMismatchItem {
        private Long invoiceId;
        private String invoiceNo;
        private String customerName;
        private BigDecimal businessBalance;
        private BigDecimal glBalance;
        private BigDecimal difference;
    }
}
