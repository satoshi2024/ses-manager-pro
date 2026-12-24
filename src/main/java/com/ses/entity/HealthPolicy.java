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
@TableName("t_health_policy")
public class HealthPolicy extends BaseEntity {
    private String tenantId;
    private String versionLabel;
    private LocalDate decidedOn;
    private LocalDate notifiedOn;
    private LocalDate effectiveFrom;
    private LocalDate effectiveTo;
    private Long documentId;
    private String status;
    @Version
    private Integer version;
}
