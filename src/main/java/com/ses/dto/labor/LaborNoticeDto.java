package com.ses.dto.labor;

import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 労働条件通知書の交付記録（#1258）。 */
@Data
public class LaborNoticeDto {
    private Long deliveryId;
    private Long documentId;
    private Long laborConditionId;
    private Long engineerId;
    private Long candidateId;
    private String formType;
    private String templateVersion;
    private String snapshotHash;
    private String deliveryMethod;
    private String deliveryStatus;
    private LocalDateTime deliveredAt;
    private LocalDateTime confirmedAt;
    private Boolean recipientWishConfirmed;
    private LocalDate recipientWishConfirmedDate;
    private String recipientNameSnapshot;
}
