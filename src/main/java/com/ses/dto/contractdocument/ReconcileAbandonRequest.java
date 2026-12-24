package com.ses.dto.contractdocument;

/**
 * 結果不明の「外部に無かった」確認（#1181）。
 * confirmedAbsent=true は、CloudSign側に該当書類が無いことを運用者が確認した表明。
 */
public record ReconcileAbandonRequest(Boolean confirmedAbsent) {
}
