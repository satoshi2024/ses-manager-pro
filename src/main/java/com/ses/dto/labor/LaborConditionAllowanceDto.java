package com.ses.dto.labor;

import lombok.Data;

import java.math.BigDecimal;

/** 手当1件（#1257）。 */
@Data
public class LaborConditionAllowanceDto {
    private Long id;
    private String name;
    private BigDecimal amount;
    private String calculationMethod;
    private BigDecimal fixedOvertimeHours;
    private Integer sortOrder;
}
