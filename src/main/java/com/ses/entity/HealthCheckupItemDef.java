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
@TableName("m_health_checkup_item")
public class HealthCheckupItemDef extends BaseEntity {
    private String tenantId;
    private String itemCode;
    private String itemName;
    private Integer omittableFlag;
    private Integer omitMinAge;
    private Integer omitMaxAge;
    private String omitAlwaysAges;
    private LocalDate validFrom;
    private LocalDate validTo;
    private Integer sortOrder;
    @Version
    private Integer version;
}
