package com.ses.dto.invoice;

import lombok.Data;
import java.math.BigDecimal;
import java.time.LocalDate;

@Data
public class InvoiceStatusUpdateRequest {
    private String status;
    private LocalDate paidDate;
    /** 支払口座ID（BP支払用・任意。#1571）。 */
    private Long bankAccountId;
    /** 振込手数料（BP支払用・任意・税込円。#1571）。 */
    private BigDecimal bankTransferFee;
}
