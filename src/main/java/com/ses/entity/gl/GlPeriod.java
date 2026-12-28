package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 会計期間（法人×期番号。12か月未満の第1期を許容）。 */
@Data
@TableName("t_gl_period")
public class GlPeriod {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String tenantId;
    private Long legalEntityId;
    private Integer periodNumber;
    private String name;
    private LocalDate startDate;
    private LocalDate endDate;
    /** OPEN / CLOSED / FINALIZED */
    private String status;
    private LocalDateTime finalizedAt;
    private Long finalizedBy;
    private LocalDate taxFiledDate;
    private LocalDateTime taxFiledRecordedAt;
    private Long taxFiledRecordedBy;
    private Long createdBy;
    private LocalDateTime createdAt;
    private Long updatedBy;
    private LocalDateTime updatedAt;

    @Version
    private Integer version;
}
