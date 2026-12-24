package com.ses.dto.engineer;

import com.ses.entity.Engineer;
import lombok.Data;
import lombok.EqualsAndHashCode;

@Data
@EqualsAndHashCode(callSuper = true)
public class EngineerListDto extends Engineer {
    private Long primarySalesUserId;
    private String primarySalesUserName;

    /** 定着リスクスコア（0-100、RetentionRiskService） */
    private Integer retentionRiskScore;

    /** 定着リスク高判定 */
    private Boolean retentionHighRisk;

    /** 定着リスクの加点理由（#1156。一覧でも点の理由が分かるようにする） */
    private java.util.List<com.ses.dto.engineerfollowup.RetentionRiskDto.Reason> retentionRiskReasons;

    /**
     * ログインアカウントが紐付いているか。
     *
     * <p>未紐付けは「不備」とは限らない（BP要員などセルフサービスを使わない要員も多い）ため
     * 一覧では警告表示せず、絞り込みで探せるようにするための項目である。
     */
    private Boolean accountLinked;

    /** 休職手続が完了し復職していないか（#1160。一覧で「休職中」と示す）。 */
    private Boolean onLeave;
}
