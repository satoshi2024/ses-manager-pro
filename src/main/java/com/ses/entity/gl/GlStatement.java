package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 確定決算書スナップショット（追記専用・AC-12 #1576）。 */
@Data
@TableName("t_gl_statement")
public class GlStatement {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String tenantId;
    private Long legalEntityId;
    private Long periodId;
    private Integer versionNo;
    /** SNAPSHOT / FINALIZED */
    private String statementStatus;
    private String outsourcingDisplaySection;
    private String taxAccountingMethod;
    private BigDecimal totalAssets;
    private BigDecimal totalLiabilities;
    private BigDecimal totalEquity;
    private BigDecimal netIncome;
    private BigDecimal operatingIncome;
    private BigDecimal ordinaryIncome;
    private String bsJson;
    private String plJson;
    private String sceJson;
    private String notesJson;
    private String taxSummaryJson;
    private String validationJson;
    private Long generatedBy;
    private String generatedByName;
    private LocalDateTime generatedAt;
}
