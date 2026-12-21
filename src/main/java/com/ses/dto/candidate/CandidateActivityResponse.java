package com.ses.dto.candidate;

import com.ses.entity.CandidateActivity;
import lombok.Data;

import java.time.LocalDateTime;

/** 候補者活動履歴の安全な表示DTO。 */
@Data
public class CandidateActivityResponse {
    private Long id;
    private String stage;
    private String reason;
    private LocalDateTime changedAt;
    /** 変更者の表示名（IDは返さない。他tenant・削除済みユーザーはnull。#838）。 */
    private String changedByName;
    private String remarks;

    public static CandidateActivityResponse from(CandidateActivity source) {
        CandidateActivityResponse target = new CandidateActivityResponse();
        target.id = source.getId();
        target.stage = source.getStage();
        target.reason = source.getReason();
        target.changedAt = source.getChangedAt();
        target.changedByName = source.getChangedByName();
        target.remarks = source.getRemarks();
        return target;
    }
}
