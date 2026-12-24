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
@TableName("t_health_checkup_report")
public class HealthCheckupReport extends BaseEntity {
    private String tenantId;
    private Long workplaceId;
    private Integer fiscalYear;
    private LocalDate submittedDate;
    @Version
    private Integer version;
}
