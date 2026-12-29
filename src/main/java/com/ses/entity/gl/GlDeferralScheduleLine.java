package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 前払費用の月次振替明細（AC-11 #1575）。 */
@Data
@TableName("t_deferral_schedule_line")
public class GlDeferralScheduleLine {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String tenantId;
    private Long scheduleId;
    private String workMonth;
    private BigDecimal amount;
    private BigDecimal remainingAfter;
    private Long draftId;
    private Long entryId;
    /** PLANNED / DRAFT / POSTED / SKIPPED */
    private String status;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
