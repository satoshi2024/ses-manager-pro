package com.ses.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 面談・カレンダー連携（#1254〜#1256）。 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_interview_history")
public class InterviewHistory extends BaseEntity {
    private String tenantId;
    private Long scheduleId;
    private Long actorUserId;
    private String action;
    private String beforeSummary;
    private String afterSummary;
}
