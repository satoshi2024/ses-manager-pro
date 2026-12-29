package com.ses.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 銀行入金明細（入金消込）。取込元は口座ごとに freee か銀行明細CSV のどちらか1つ（#1573）。
 * status は 未消込→消込済 の一方向遷移のみ。候補提示/保留は未消込内の分類であり永続化しない。
 */
@Data
@TableName("t_bank_deposit")
public class BankDeposit {
    @TableId(type = IdType.AUTO)
    private Long id;
    /** テナントID（CSV由来のみ。freee由来の既存行はNULL） */
    private String tenantId;
    /** 法人ID（CSV由来のみ） */
    private Long legalEntityId;
    /** 入金口座（t_issuer_bank_account.id） */
    private Long bankAccountId;
    /** 銀行明細行（t_bank_statement_line.id。CSV由来の冪等キー） */
    private Long statementLineId;
    /** 取込元（FREEE/CSV） */
    private String sourceType;
    private String freeeDepositId;
    private LocalDate depositDate;
    private BigDecimal amount;
    private String payerName;
    private String status;
    private Long matchedInvoiceId;
    private Long matchedPaymentId;
    private String remarks;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
