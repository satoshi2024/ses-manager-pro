package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import lombok.Data;

import java.time.LocalDateTime;

/** 会計期間の繰越管理（仮繰越・確定繰越・AC-12 #1576）。 */
@Data
@TableName("t_gl_carry_forward")
public class GlCarryForward {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String tenantId;
    private Long legalEntityId;
    private Long fromPeriodId;
    private Long toPeriodId;
    private Integer isProvisional;
    private Long closingEntryId;
    private Long statementId;
    private String balancesJson;
    private Long executedBy;
    private LocalDateTime executedAt;
    private LocalDateTime updatedAt;

    @Version
    private Integer version;
}
