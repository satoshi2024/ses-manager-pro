package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** 前払費用スケジュール（AC-11 #1575）。 */
@Data
@TableName("t_deferral_schedule")
public class GlDeferralSchedule {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String tenantId;
    private Long legalEntityId;
    private String name;
    private Long sourceEntryId;
    private Long prepaidAccountId;
    private Long expenseAccountId;
    private BigDecimal totalAmount;
    private String startMonth;
    private String endMonth;
    private LocalDate paymentDate;
    private Integer shortTermExpenseFlag;
    private String contractGroupKey;
    private String consistencyWarningNote;
    /** ACTIVE / COMPLETED / CANCELLED */
    private String status;
    private String note;
    private Long createdBy;
    private LocalDateTime createdAt;
    private Long updatedBy;
    private LocalDateTime updatedAt;

    @Version
    private Integer version;

    @TableLogic
    private Integer deletedFlag;
}
