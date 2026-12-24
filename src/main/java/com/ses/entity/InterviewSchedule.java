package com.ses.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** 面談・カレンダー連携（#1254〜#1256）。 nullable列は updateStrategy=ALWAYS で、nullを送ると空に戻る（updateByIdがnullを書かない問題の対策）。 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_interview_schedule")
public class InterviewSchedule extends BaseEntity {
    private String tenantId;
    private String subjectType;
    private Long subjectId;
    private String kind;
    private Integer roundNo;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String expectedContractForm;
    private Integer workerRequestedFlag;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate workerRequestedDate;
    private LocalDateTime startAt;
    private LocalDateTime endAt;
    private String locationType;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String locationText;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String meetingUrl;
    private String status;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long organizerUserId;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String internalMemo;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String resultMemo;
    private String calendarUid;
    private Integer calendarSequence;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long lastMailDeliveryId;
    private Integer version;
}
