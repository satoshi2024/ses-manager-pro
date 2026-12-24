package com.ses.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** 面談・カレンダー連携（#1254〜#1256）。 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_interview_schedule")
public class InterviewSchedule extends BaseEntity {
    private String tenantId;
    private String subjectType;
    private Long subjectId;
    private String kind;
    private Integer roundNo;
    private String expectedContractForm;
    private Integer workerRequestedFlag;
    private LocalDate workerRequestedDate;
    private LocalDateTime startAt;
    private LocalDateTime endAt;
    private String locationType;
    private String locationText;
    private String meetingUrl;
    private String status;
    private Long organizerUserId;
    private String internalMemo;
    private String resultMemo;
    private String calendarUid;
    private Integer calendarSequence;
    private Long lastMailDeliveryId;
    private Integer version;
}
