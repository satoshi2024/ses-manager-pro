package com.ses.dto.report;

import lombok.Data;
import lombok.NoArgsConstructor;

/** 生成前に評価したrecipient scopeの結果。拒否理由は安全な分類コードだけを返す。 */
@Data
@NoArgsConstructor
public class ReportRecipientPreview {
    private Long recipientUserId;
    private String recipientRole;
    private String scopeDecision;
    private String reasonCode;
    private String recipientScopeHash;
    /** 配布確認の窓で宛先を氏名で出すための表示名（#1220。内部IDだけでは誰か分からない）。 */
    private String recipientName;

    public ReportRecipientPreview(Long recipientUserId, String recipientRole, String scopeDecision,
                                  String reasonCode, String recipientScopeHash) {
        this(recipientUserId, recipientRole, scopeDecision, reasonCode, recipientScopeHash, null);
    }

    public ReportRecipientPreview(Long recipientUserId, String recipientRole, String scopeDecision,
                                  String reasonCode, String recipientScopeHash, String recipientName) {
        this.recipientUserId = recipientUserId;
        this.recipientRole = recipientRole;
        this.scopeDecision = scopeDecision;
        this.reasonCode = reasonCode;
        this.recipientScopeHash = recipientScopeHash;
        this.recipientName = recipientName;
    }
}
