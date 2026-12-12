package com.ses.dto.quotation;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

@Data
public class QuotationSaveRequest {
    @NotNull(message = "error.quotation.validation.customerRequired")
    private Long customerId;

    private Long projectId;
    private Long engineerId;
    private Long proposalId;

    @NotBlank(message = "error.quotation.validation.titleRequired")
    @Size(max = 200, message = "error.quotation.validation.titleTooLong")
    private String title;

    @NotNull(message = "error.quotation.validation.unitPriceRequired")
    @PositiveOrZero(message = "error.quotation.validation.unitPriceNegative")
    @Digits(integer = 10, fraction = 0, message = "error.quotation.validation.unitPriceDigits")
    private BigDecimal unitPrice;

    @PositiveOrZero(message = "error.quotation.validation.settlementMinNegative")
    @Digits(integer = 4, fraction = 1, message = "error.quotation.validation.settlementMinDigits")
    private BigDecimal settlementHoursMin;

    @PositiveOrZero(message = "error.quotation.validation.settlementMaxNegative")
    @Digits(integer = 4, fraction = 1, message = "error.quotation.validation.settlementMaxDigits")
    private BigDecimal settlementHoursMax;

    private LocalDate validUntil;

    @Size(max = 500, message = "error.quotation.validation.remarksTooLong")
    private String remarks;

    /** JSON に出現した ALWAYS フィールド名。未出現は既存値保持、明示 null は NULL 保存。 */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private final Set<String> presentAlwaysFields = new HashSet<>();

    @com.fasterxml.jackson.annotation.JsonIgnore
    public Set<String> getPresentAlwaysFields() {
        return Collections.unmodifiableSet(presentAlwaysFields);
    }

    public void setProjectId(Long projectId) {
        this.projectId = projectId;
        presentAlwaysFields.add("projectId");
    }

    public void setEngineerId(Long engineerId) {
        this.engineerId = engineerId;
        presentAlwaysFields.add("engineerId");
    }

    public void setSettlementHoursMin(BigDecimal settlementHoursMin) {
        this.settlementHoursMin = settlementHoursMin;
        presentAlwaysFields.add("settlementHoursMin");
    }

    public void setSettlementHoursMax(BigDecimal settlementHoursMax) {
        this.settlementHoursMax = settlementHoursMax;
        presentAlwaysFields.add("settlementHoursMax");
    }

    public void setValidUntil(LocalDate validUntil) {
        this.validUntil = validUntil;
        presentAlwaysFields.add("validUntil");
    }

    public void setRemarks(String remarks) {
        this.remarks = remarks;
        presentAlwaysFields.add("remarks");
    }
}
