package com.ses.dto.accounting;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.List;

/**
 * 会計・支払月次照合 DTO (design §5, §6.3)。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AccountingReconciliationSummaryDto {
    private String month;
    private int matchedCount;
    private int internalOnlyCount;
    private int externalOnlyCount;
    private int amountMismatchCount;
    private int ignoredCount;
    private boolean readyForClosing;
    private boolean externalFetchFailed;
    private List<ReconciliationItemDto> items;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ReconciliationItemDto {
        private String category; // SALES / PURCHASE / PAYMENT
        private Long internalId;
        private String internalNo;
        private String partnerName;
        private BigDecimal internalAmount;
        private String externalDealId;
        private String externalRefNo;
        private BigDecimal externalAmount;
        private String status; // MATCHED / INTERNAL_ONLY / EXTERNAL_ONLY / AMOUNT_MISMATCH / IGNORED
        private String discrepancyReason;
        /**
         * discrepancyReason の表示名キー（#603）。画面はこれで翻訳し、原文は互換のため残す。
         * 差異を作る側が原文と一緒に設定する（日本語文言の一致で後から決めない）。
         */
        private String discrepancyReasonKey;
        private java.util.List<String> discrepancyReasonArgs;
        /** partnerName が固定文言（外部サービス等）の場合の表示名キー。差異を作る側が設定し、実名の場合は null。 */
        private String partnerNameKey;
        private java.util.List<String> partnerNameArgs;
        private String ignoreReason;
    }
}
