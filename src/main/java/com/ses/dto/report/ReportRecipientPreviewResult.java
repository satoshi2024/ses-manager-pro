package com.ses.dto.report;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.List;

/** recipient previewの固定結果。generationはこのhashを受け取って再検証する。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ReportRecipientPreviewResult {
    private String previewHash;
    /** 旧scopeHash計算式（sha256(json)ベース）による互換hash。APIレスポンスには含めない。 */
    @JsonIgnore
    private String legacyPreviewHash;
    private String status;
    private LocalDateTime evaluatedAt;
    private List<ReportRecipientPreview> recipients;

    public ReportRecipientPreviewResult(String previewHash, String status, LocalDateTime evaluatedAt,
                                        List<ReportRecipientPreview> recipients) {
        this(previewHash, null, status, evaluatedAt, recipients);
    }

    /** 保存済みpreviewHashが現行式または旧式のいずれかと一致するか判定する。 */
    public boolean matchesHash(String storedHash) {
        if (storedHash == null || storedHash.isBlank()) {
            return false;
        }
        return storedHash.equals(previewHash)
                || (legacyPreviewHash != null && storedHash.equals(legacyPreviewHash));
    }
}
