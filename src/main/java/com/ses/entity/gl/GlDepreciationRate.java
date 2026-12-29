package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;

/** 減価償却資産の償却率表（耐用年数省令 別表第八・別表第十）。 */
@Data
@TableName("m_gl_depreciation_rate")
public class GlDepreciationRate {

    @TableId
    private Integer usefulLife;
    private BigDecimal slRate;
    private BigDecimal db200Rate;
    private BigDecimal db200RevisedRate;
    private BigDecimal db200GuaranteeRate;
}
