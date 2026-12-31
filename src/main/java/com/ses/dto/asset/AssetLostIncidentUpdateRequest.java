package com.ses.dto.asset;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/** 紛失資産インシデント対応情報の部分更新リクエスト。 */
@Data
public class AssetLostIncidentUpdateRequest {
    private String incidentDetails;
    private String remoteWipeStatus;
    private LocalDateTime remoteWipeRequestedAt;
    private LocalDateTime remoteWipeExecutedAt;
    private LocalDateTime remoteWipeConfirmedAt;
    private String policeReportNumber;
    private String insuranceClaimStatus;
    private LocalDateTime insuranceClaimedAt;
    private List<Long> documentIds;

    /** true なら全項目を送る更新とみなし、空の日時・届出番号を消す。省略時は null の項目を変えない（#988）。 */
    private Boolean replaceAll;

    /** 編集開始時に取得した版（#1693）。必須で、現在の版と違えば409。 */
    private Integer version;
}
