package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** 日付つき税区分マスタ（国税・地方税・経過措置控除割合）。 */
@Data
@TableName("m_gl_tax_code")
public class GlTaxCode {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String tenantId;
    private String code;
    private String name;
    /** TAXABLE_SALES / TAXABLE_PURCHASE / SALES_REFUND / PURCHASE_REFUND / NON_TAXABLE / EXEMPT_EXPORT / OUT_OF_SCOPE */
    private String taxCategory;
    private BigDecimal taxRate;
    private BigDecimal nationalRate;
    private BigDecimal localRate;
    private BigDecimal deductibleRatio;
    private Integer requiresInvoiceReg;
    private LocalDate effectiveFrom;
    private LocalDate effectiveTo;
    private Integer sortOrder;
    private Integer enabled;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
