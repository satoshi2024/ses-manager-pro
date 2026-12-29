package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 固定資産・繰延資産の償却履歴（AC-11 #1575）。 */
@Data
@TableName("t_fixed_asset_depreciation")
public class GlFixedAssetDepreciation {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String tenantId;
    private Long legalEntityId;
    private Long fixedAssetId;
    private Long periodId;
    /** YEAR_END / MONTHLY / DISPOSAL */
    private String runScope;
    /** YEAR_END / YYYY-MM / DISPOSAL */
    private String targetMonthKey;
    private BigDecimal openingBookValue;
    private BigDecimal depreciationLimit;
    private BigDecimal depreciationAmount;
    private BigDecimal closingBookValue;
    private BigDecimal revisedAcquisitionCost;
    private Integer revisedRateApplied;
    private Integer periodMonths;
    private Integer usedMonths;
    private BigDecimal appliedRate;
    private Long draftId;
    private Long entryId;
    /** DRAFT / POSTED / REVERSED */
    private String status;
    private Long createdBy;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    @Version
    private Integer version;
}
