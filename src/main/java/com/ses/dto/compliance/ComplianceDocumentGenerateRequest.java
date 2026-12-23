package com.ses.dto.compliance;

import lombok.Data;

/**
 * 法定帳票の生成リクエスト（T064 B1）。
 */
@Data
public class ComplianceDocumentGenerateRequest {

    /** EMPLOYMENT_CONDITIONS_STATEMENT / DISPATCH_NOTICE / DISPATCH_LEDGER / INDIVIDUAL_CONTRACT */
    private String documentType;

    /** EMAIL / PORTAL / PAPER / OTHER */
    private String deliveryMethod;

    /** 受領者（顧客担当者）。省略可。 */
    private Long recipientContactId;

    /**
     * 就業条件明示書をFAX・メールで渡すときの本人希望の確認（#1024）。
     * 本人が希望したときだけその方法で渡せるため、印と確認日が必須。
     */
    private Boolean recipientWishConfirmed;
    private java.time.LocalDate recipientWishConfirmedDate;
}
