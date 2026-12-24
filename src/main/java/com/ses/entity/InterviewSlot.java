package com.ses.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;
import java.time.LocalDateTime;

/** 面談・カレンダー連携（#1254〜#1256）。 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_interview_slot")
public class InterviewSlot extends BaseEntity {
    private String tenantId;
    private Long scheduleId;
    private LocalDateTime startAt;
    private LocalDateTime endAt;
    private String status;
    private Integer version;
}
