package com.ses.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** 労働条件通知・契約期限の通知を段階ごとに1回だけ出すための記録（#1258/#1259）。 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_labor_reminder_log")
public class LaborReminderLog extends BaseEntity {
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String tenantId;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String reminderKind;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long laborConditionId;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String stage;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDateTime notifiedAt;

    @Version
    private Integer version;
}
