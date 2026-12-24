package com.ses.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 健康管理（#1260〜#1263）。指名者だけが見られる。 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_stress_check_target")
public class StressCheckTarget extends BaseEntity {
    private String tenantId;
    private Long roundId;
    private Long workerId;
    private String targetReason;
    private LocalDate invitedDate;
    private Integer takenFlag;
    private LocalDate takenDate;
    private Integer reminderCount;
    @Version
    private Integer version;
}
