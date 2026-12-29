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
    /** freee有効だが会計接続（認証トークン）が無い（#650。締め不可の理由を接続不足として示す）。 */
    private boolean externalConnectionMissing;
    /** freee無効構成のため外部照合そのものが対象外（#650。締めを妨げない）。 */
    private boolean reconciliationSkipped;
    /** 閲覧者の組織scopeで母集団を絞った照合か（#638。trueのとき readyForClosing は常にfalse）。 */
    private boolean scopeLimited;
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
        /**
         * 外部取引が決済済みか（#1565）。税抜のまま送った古い取引を人が直す際、
         * 決済済みだと決済記録の金額も書き換わるため、一覧で区別できるようにする。
         * 外部取引が無い場合は null。
         */
        private Boolean externalSettled;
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
