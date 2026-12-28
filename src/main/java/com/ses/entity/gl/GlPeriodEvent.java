package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 会計締め・再開・期確定・申告日記録の追記専用履歴。 */
@Data
@TableName("t_gl_period_event")
public class GlPeriodEvent {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String tenantId;
    private Long legalEntityId;
    private Long periodId;
    private String workMonth;
    /** MONTH_CLOSE / MONTH_REOPEN / PERIOD_FINALIZE / PERIOD_REOPEN / TAX_FILED_RECORD */
    private String eventType;
    private String fromStatus;
    private String toStatus;
    private Long actorId;
    private String actorName;
    private LocalDateTime eventAt;
    private String reason;
}
