package com.ses.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;
import java.time.LocalDateTime;

/** 面談・カレンダー連携（#1254〜#1256）。 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_calendar_sync_job")
public class CalendarSyncJob extends BaseEntity {
    private String tenantId;
    private Long scheduleId;
    private Long connectionId;
    private String action;
    private Integer calendarSequence;
    private String externalEventId;
    private String status;
    private Integer attemptCount;
    private LocalDateTime nextAttemptAt;
    private String lastErrorKind;
    private Integer version;
}
