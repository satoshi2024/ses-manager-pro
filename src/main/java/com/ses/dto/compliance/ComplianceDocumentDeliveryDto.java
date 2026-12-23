package com.ses.dto.compliance;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 法定帳票の交付記録（T064 B1）。
 * confirmedAtがNULLの行は「受領未確認」（未交付ではない、design §5.1）。
 */
@Data
public class ComplianceDocumentDeliveryDto {

    private Long id;
    private Long documentId;
    private String documentType;
    private Integer templateVersion;
    private String snapshotHash;
    private String deliveryMethod;
    private String deliveryStatus;
    private LocalDateTime deliveredAt;
    private LocalDateTime confirmedAt;
    private String confirmationNote;
    private String recipientNameSnapshot;
    /** 本人希望の確認（就業条件明示書のFAX・メール交付、#1024）。 */
    private Boolean recipientWishConfirmed;
    private java.time.LocalDate recipientWishConfirmedDate;
    /**
     * 最後に交付した版の内容と今の内容が違うか（#1024）。
     * 帳票種別ごとの最新交付行にだけ付け、作り直すと消える。
     */
    private boolean contentChangedAfterDelivery;
    /** 台帳の保存期限（#1023。派遣中・未確定はnull）。 */
    private java.time.LocalDate ledgerRetentionDueDate;
}
