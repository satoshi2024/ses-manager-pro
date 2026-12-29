package com.ses.dto.accounting.canonical;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.List;

/**
 * 外部会計（freee）の試算表（貸借対照表＋損益計算書）の取得結果。
 * freee API の定義（trial_bs / trial_pl の balances）から変換した正規形で、
 * 金額は freee の表示符号のまま保持する。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CanonicalTrialBalance {

    /** 集計が最新かどうか（freee の up_to_date）。false の間は「差なし」と判定しない。 */
    private boolean upToDate;

    /** up_to_date=false の理由（code: message を連結。無ければ null）。 */
    private String upToDateReasons;

    private List<Row> rows;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Row {
        /** BS / PL */
        private String reportType;
        private Long accountItemId;
        private String accountItemName;
        private BigDecimal openingBalance;
        private BigDecimal debitAmount;
        private BigDecimal creditAmount;
        private BigDecimal closingBalance;
    }
}
