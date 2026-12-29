package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** 銀行明細の行（#1573）。状態は未処理→仕訳済/対象外の一方向。 */
@Data
@TableName("t_bank_statement_line")
public class BankStatementLine {
    public static final String DEPOSIT = "DEPOSIT";
    public static final String WITHDRAWAL = "WITHDRAWAL";
    public static final String UNPROCESSED = "UNPROCESSED";
    public static final String POSTED = "POSTED";
    public static final String EXCLUDED = "EXCLUDED";

    @TableId(type = IdType.AUTO)
    private Long id;
    private String tenantId;
    private Long legalEntityId;
    private Long bankAccountId;
    private Long importId;
    private Integer lineNo;
    private LocalDate txDate;
    private String direction;
    private BigDecimal amount;
    private BigDecimal balanceAfter;
    private String description;
    private String counterpartyName;
    private String status;
    private String excludeReason;
    private Long glEntryId;
    @Version
    private Integer version;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
