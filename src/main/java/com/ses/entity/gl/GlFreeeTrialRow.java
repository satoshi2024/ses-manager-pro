package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.math.BigDecimal;

/** freee 試算表の取込行（科目ごと、取込時点の値）。 */
@Data
@TableName("t_gl_freee_trial_row")
public class GlFreeeTrialRow {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String tenantId;
    private Long snapshotId;
    private String reportType;
    private Long freeeAccountItemId;
    private String freeeAccountName;
    private BigDecimal openingBalance;
    private BigDecimal debitAmount;
    private BigDecimal creditAmount;
    private BigDecimal closingBalance;
}
