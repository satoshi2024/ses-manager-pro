package com.ses.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 雇用安定措置の依頼・回答・実施のappend-only history（EMPLOYMENT_STABILITY_HISTORY）。
 * 訂正・取消はevent_type=CORRECTED/CANCELLEDの新行INSERTで行い、旧行は不変。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_employment_stability_history")
public class EmploymentStabilityHistory extends BaseEntity {

    private String tenantId;
    private Long contractId;
    private Long workerId;
    private String eventId;
    private String eventType;
    private String supersedesEventId;
    private String correctionReason;
    private Long actorUserId;
    private LocalDateTime occurredAt;
    private LocalDate effectiveFrom;
    private LocalDate effectiveTo;
    private LocalDate requestAt;
    private String requestMethod;
    private LocalDate responseAt;
    private String responseContent;
    private String action;
    private String outcome;
    /** 記録の種類（HEARING=希望聴取 / MEASURE=措置）（#1022）。 */
    private String recordKind;
    /** 希望を聴いた日。 */
    private LocalDate hearingOn;
    /** 希望の内容。本文と同じくマネージャーには出さない。 */
    private String hearingContent;
    /** 措置の種類（1号〜4号。4号の教育訓練・紹介予定派遣・その他は分ける）。 */
    private String measureType;
    /** 措置を行った日。 */
    private LocalDate implementedOn;
    /** 派遣先が直接雇用を受け入れたか（1=受け入れた）。 */
    private Integer clientAccepted;
    /** 同じ組織単位で働く見込みの期間の区分（A / B / C）。 */
    private String expectedPeriodBand;

    @Version
    private Integer version;
}
