package com.ses.dto.labor;

import lombok.Data;

import java.time.LocalDate;

/** 労働条件通知書の生成・交付（#1258 MR-05）。 */
@Data
public class LaborNoticeGenerateRequest {
    /** GENERAL / DISPATCH。省略時は派遣かどうかで選ぶ。 */
    private String formType;
    /** PAPER / EMAIL / PORTAL。 */
    private String deliveryMethod;
    private Boolean recipientWishConfirmed;
    private LocalDate recipientWishConfirmedDate;
    private String recipientEmail;
}
