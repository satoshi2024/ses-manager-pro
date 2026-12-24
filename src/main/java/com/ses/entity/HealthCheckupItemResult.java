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
@TableName("t_health_checkup_item")
public class HealthCheckupItemResult extends BaseEntity {
    private String tenantId;
    private Long checkupId;
    private String itemCode;
    private String resultStatus;
    private String omitReason;
    private Integer findingFlag;
    @Version
    private Integer version;
}
