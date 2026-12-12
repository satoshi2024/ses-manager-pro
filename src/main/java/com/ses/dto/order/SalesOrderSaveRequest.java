package com.ses.dto.order;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 注文作成・更新リクエスト。 */
@Data
public class SalesOrderSaveRequest {

    private Long customerId;
    private Long contactId;
    private Long quotationId;
    private Long legalEntityId;
    private String customerPoNo;
    @NotNull(message = "error.order.orderDateRequired")
    private LocalDate orderDate;
    private LocalDate startDate;
    private LocalDate endDate;
    private String paymentTerms;

    @NotNull(message = "error.order.lineRequired")
    @Valid
    private List<Line> lines;

    /** JSON に出現した任意項目名。未出現は既存値保持、明示 null は NULL 保存（#240 の部分更新対策）。 */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private final Set<String> presentAlwaysFields = new HashSet<>();

    @com.fasterxml.jackson.annotation.JsonIgnore
    public Set<String> getPresentAlwaysFields() {
        return Collections.unmodifiableSet(presentAlwaysFields);
    }

    public void setContactId(Long contactId) {
        this.contactId = contactId;
        presentAlwaysFields.add("contactId");
    }

    public void setCustomerPoNo(String customerPoNo) {
        this.customerPoNo = customerPoNo;
        presentAlwaysFields.add("customerPoNo");
    }

    public void setStartDate(LocalDate startDate) {
        this.startDate = startDate;
        presentAlwaysFields.add("startDate");
    }

    public void setEndDate(LocalDate endDate) {
        this.endDate = endDate;
        presentAlwaysFields.add("endDate");
    }

    public void setPaymentTerms(String paymentTerms) {
        this.paymentTerms = paymentTerms;
        presentAlwaysFields.add("paymentTerms");
    }

    @Data
    public static class Line {
        private Long id;
        @NotNull(message = "error.order.engineerRequired")
        private Long engineerId;
        private Long projectId;
        @PositiveOrZero(message = "error.order.validation.unitPriceNegative")
        @NotNull(message = "error.order.unitPriceRequired")
        // t_sales_order_line.unit_price は DECIMAL(12,0)。桁あふれを500にせず400で返す（#241）。
        @Digits(integer = 12, fraction = 0, message = "error.order.validation.unitPriceDigits")
        private BigDecimal unitPrice;
        // settlement_min/max は DECIMAL(5,1)。精算時間の負数は見積と同様に拒否する（#242）。
        @Digits(integer = 4, fraction = 1, message = "error.order.validation.settlementMinDigits")
        @PositiveOrZero(message = "error.order.validation.settlementMinNegative")
        private BigDecimal settlementMin;
        @Digits(integer = 4, fraction = 1, message = "error.order.validation.settlementMaxDigits")
        @PositiveOrZero(message = "error.order.validation.settlementMaxNegative")
        private BigDecimal settlementMax;
        private String remarks;
    }
}
