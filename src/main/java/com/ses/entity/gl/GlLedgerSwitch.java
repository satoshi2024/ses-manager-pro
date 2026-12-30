package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import lombok.Data;

import java.time.LocalDateTime;

/** 正式帳簿の切り替え状態（法人×第1期・AC-10 #1574 切り替え部分）。 */
@Data
@TableName("t_gl_ledger_switch")
public class GlLedgerSwitch {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String tenantId;
    private Long legalEntityId;
    private Long periodId;
    /** PREPARING / SWITCHED / REVERTED */
    private String status;
    private LocalDateTime switchedAt;
    private Long switchedBy;
    private LocalDateTime revertedAt;
    private Long revertedBy;
    private String revertReason;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    @Version
    private Integer version;
}
