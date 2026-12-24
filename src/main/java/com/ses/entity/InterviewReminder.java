package com.ses.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;
import java.time.LocalDateTime;

/** 面談・カレンダー連携（#1254〜#1256）。 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_interview_reminder")
public class InterviewReminder extends BaseEntity {
    private String tenantId;
    private Long scheduleId;
    private Long userId;
    private String reminderKind;
    private LocalDateTime scheduleStartAt;
    private LocalDateTime notifiedAt;
}
