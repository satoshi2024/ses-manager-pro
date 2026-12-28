package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/** 仕訳番号の採番カウンタ（法人×会計期間）。 */
@Data
@TableName("t_gl_period_sequence")
public class GlPeriodSequence {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String tenantId;
    private Long legalEntityId;
    private Long periodId;
    private Integer nextNumber;
}
