package com.ses.dto.contractdocument;

/** 結果不明の手動引き継ぎ（#1181）: CloudSign側で確認した外部書類ID。 */
public record ReconcileAttachRequest(String cloudsignDocumentId) {
}
