package com.ses.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 面談・カレンダー連携（#1254〜#1256）。 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_interview_participant")
public class InterviewParticipant extends BaseEntity {
    private String tenantId;
    private Long scheduleId;
    private String participantType;
    private Long participantId;
    private String displayName;
    private String email;
    private String initialName;
    private Integer externalFlag;
}
