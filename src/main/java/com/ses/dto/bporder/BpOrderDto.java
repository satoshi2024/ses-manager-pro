package com.ses.dto.bporder;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * BP注文書の表示用DTO（#827）。顧客名・売単価・粗利は含めない。
 * warnings は発行時のみ、発行を止めない検査 WARNING の code を入れる。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class BpOrderDto {

    private Long id;
    private Long contractId;
    private Long bpCompanyId;
    private String bpCompanyName;
    private String orderNo;
    private Integer versionNo;
    private LocalDate orderDate;

    /** ISSUED / SUPERSEDED。 */
    private String status;

    /** 委託料（月額・税抜、発行時点snapshotの値）。 */
    private BigDecimal monthlyAmount;

    private LocalDateTime deliveredAt;

    /** PORTAL / DOWNLOAD。 */
    private String deliveryMethod;

    private LocalDateTime acknowledgedAt;

    /** PORTAL / UPLOAD。 */
    private String ackMethod;

    /** 注文書PDFの文書台帳ID。 */
    private Long documentId;

    private List<BpOrderIssueRequest.UndecidedItem> undecidedItems;

    /** 発行時の検査WARNING code（発行以外では空）。 */
    private List<String> warnings;

    private LocalDateTime createdAt;
}
