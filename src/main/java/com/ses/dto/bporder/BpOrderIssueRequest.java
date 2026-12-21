package com.ses.dto.bporder;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;
import java.util.List;

/**
 * BP注文書の発行リクエスト（#827）。
 *
 * <p>未定事項は、発注コンプライアンス検査の ERROR のうち未定で発行できるもの
 * （MISSING_* / VAGUE_PAYMENT_DAY / MISSING_TERMS）に対応する field ごとに、
 * 理由と決定予定日を明示するために渡す。書面には「未定（理由。決定予定日までに
 * 決定し通知します）」として印字される。</p>
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class BpOrderIssueRequest {

    /** 注文日（NULL可。既定は契約の委託日、無ければ発行日）。 */
    private LocalDate orderDate;

    /** 交付方法 PORTAL / DOWNLOAD（NULL可。既定 PORTAL）。 */
    private String deliveryMethod;

    /** 未定事項（NULL可）。 */
    private List<UndecidedItem> undecidedItems;

    /** 備考（NULL可。書面の備考欄に印字する）。 */
    private String remarks;

    /** 未定事項1件。field は検査 finding の field（または code）と対応付ける。 */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class UndecidedItem {

        /** 対応する項目（例: inspectionDueDate / paymentDay / terms）。 */
        private String field;

        /** 未定の理由（書面に明示する）。 */
        private String reason;

        /** 決定予定日（書面に明示する）。 */
        private LocalDate decideBy;
    }
}
