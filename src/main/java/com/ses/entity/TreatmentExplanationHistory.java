package com.ses.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;

/**
 * 待遇の説明の記録（#1026、派遣法31条の2第4・5項）。追記専用で、
 * 訂正は {@code correctionOfId} と訂正理由を持つ新しい行を足す。
 * 元の行は書き換えず、訂正の前後が履歴で見られるようにする。
 * 使った資料は文書台帳（TREATMENT_EXPLANATION_MATERIAL）へ入れる。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_treatment_explanation_history")
public class TreatmentExplanationHistory extends BaseEntity {

    private String tenantId;

    /** 派遣労働者（要員ID）。 */
    private Long engineerId;

    /** 関係する派遣契約ID（任意）。 */
    private Long contractId;

    /** 説明を求められた日。 */
    private LocalDate requestedDate;

    /** 説明した日。 */
    private LocalDate explainedDate;

    /** 説明した人。 */
    private String explainerName;

    /** 説明の内容。 */
    private String content;

    /** 使った資料の文書台帳ID。 */
    private Long materialDocumentId;

    /** 資料ファイルの保存名（FileReferenceProvider照合用）。 */
    private String materialFileName;

    /** 訂正対象の記録ID（訂正行だけ入る）。 */
    private Long correctionOfId;

    /** 訂正の理由。 */
    private String correctionReason;

    /** 記録したユーザーID。 */
    private Long recordedBy;
}
