package com.ses.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 教育訓練のappend-only history（TRAINING_HISTORY）。
 * 訂正・取消はevent_type=CORRECTED/CANCELLEDの新行INSERTで行い、旧行は不変。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_training_history")
public class TrainingHistory extends BaseEntity {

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
    private LocalDate trainingDate;
    private Integer minutes;
    private String content;
    /** 開始日時（#1022）。trainingDateは開始日の写し。 */
    private LocalDateTime startedAt;
    /** 終了日時。開始より後であることをserviceとCHECKで確かめる。 */
    private LocalDateTime endedAt;
    /** 方法（OFF_JT / OJT）。 */
    private String method;
    /** 有給か（1=有給）。未入力はNULLのままにし推測しない。 */
    private Integer paidFlag;
    /** 無償か（1=無償）。 */
    private Integer freeFlag;
    /** 区分（CAREER_PLAN / SAFETY_HEALTH / OTHER）。 */
    private String category;
    /** 入職時の訓練か（1=入職時）。契約が無い要員にも登録できる。 */
    private Integer atHiringFlag;
    /** 訓練講座ID（任意。m_training_course.id）。 */
    private Long courseId;

    @Version
    private Integer version;
}
