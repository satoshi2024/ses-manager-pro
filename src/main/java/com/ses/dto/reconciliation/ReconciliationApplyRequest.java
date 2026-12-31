package com.ses.dto.reconciliation;

import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.math.BigDecimal;

@Data
public class ReconciliationApplyRequest {
    @NotNull(message = "{error.reconciliation.invoiceRequired}")
    private Long invoiceId;

    /**
     * 顧客が差し引いた振込手数料（円・0以上の整数。#1709）。
     * 未指定は0円。負・小数はサービス側で拒否する（入金額＋手数料が残高を超える場合も拒否）。
     */
    private BigDecimal fee;
}
