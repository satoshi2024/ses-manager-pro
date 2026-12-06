package com.ses.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 機能の開放の遷移の履歴（{@code t_feature_enablement_event}、V203・V204。追記専用）。氏名を含めない（design §2.7）。自由記述は、管理者が
 * 書いた理由（{@link #getReason() reason}。開いた・閉じた・設定を変えた）だけで、個人名・連絡先を書かない案内を画面に出す。
 * 更新・削除は {@link com.ses.mapper.FeatureEnablementEventMapper} と DB の trigger が拒否する。
 */
@Data
@TableName("t_feature_enablement_event")
public class FeatureEnablementEvent {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String tenantId;

    /** FEATURE / SETTING / SUBGATE（REQUEST / SIGN_OFF / BUNDLE は、申請と署名を撤去する前の行だけ）。 */
    private String subjectType;

    /** 開放単位・設定・副入口の key。 */
    private String subjectKey;

    private Long subjectId;

    private String eventType;

    private String fromState;

    private String toState;

    private String reasonCode;

    /** 条件の code と成否だけ。 */
    private String conditionSummary;

    /** USER / SYSTEM。 */
    private String actorType;

    private Long actorUserId;

    private String correlationId;

    /** 遷移の後の世代。 */
    private Long generation;

    private LocalDateTime occurredAt;

    /** 管理者が書いた理由（開いた・閉じた・設定を変えた。無ければ null。log に入れない）。 */
    private String reason;
}
