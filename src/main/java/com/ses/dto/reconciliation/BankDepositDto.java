package com.ses.dto.reconciliation;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 取込元（freee / 銀行明細CSV）から取得した銀行入金明細1件（永続化前の生データ）。
 */
@Data
public class BankDepositDto {
    /** 取込元（FREEE / CSV）。未設定はFREEEとして扱う。 */
    private String sourceType;
    private String tenantId;
    private Long legalEntityId;
    private Long bankAccountId;
    /** 銀行明細行ID（CSV由来の冪等キー）。 */
    private Long statementLineId;
    private String freeeDepositId;
    private LocalDate depositDate;
    private BigDecimal amount;
    private String payerName;
}
