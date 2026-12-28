package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import lombok.Data;

import java.time.LocalDateTime;

/** 法人×月ごとの会計締め状態。 */
@Data
@TableName("t_gl_period_month")
public class GlPeriodMonth {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String tenantId;
    private Long legalEntityId;
    private Long periodId;
    private String workMonth;
    /** OPEN / CLOSED / FINALIZED */
    private String status;
    private LocalDateTime closedAt;
    private Long closedBy;
    private String bankDiffOverrideReason;

    @Version
    private Integer version;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
