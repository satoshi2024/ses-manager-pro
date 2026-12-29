package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** 固定資産・繰延資産台帳（AC-11 #1575）。 */
@Data
@TableName("t_fixed_asset")
public class GlFixedAsset {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String tenantId;
    private Long legalEntityId;
    private String assetCode;
    private String name;
    /** TANGIBLE / INTANGIBLE / DEFERRED */
    private String assetKind;
    /** TOOLS_EQUIPMENT / SOFTWARE / FACILITIES / FOUNDING_COST / OPENING_COST / OTHER */
    private String assetCategory;
    private LocalDate acquisitionDate;
    private LocalDate inServiceDate;
    private BigDecimal acquisitionCost;
    private Long accountId;
    private Long accumDeprAccountId;
    private Long expenseAccountId;
    /** NORMAL / LUMP_SUM_3Y / SME_IMMEDIATE / EXPENSE / DEFERRED_ARBITRARY */
    private String depreciationTreatment;
    /** DECLINING_BALANCE_200 / STRAIGHT_LINE / LUMP_SUM_3Y / IMMEDIATE / ARBITRARY */
    private String depreciationMethod;
    private Integer usefulLifeYears;
    private Integer deferredAmortYears;
    private BigDecimal residualValue;
    /** INDIRECT / DIRECT */
    private String postingMode;
    private String location;
    private Long mAssetId;
    private Long acquisitionEntryId;
    /** ACTIVE / FULLY_DEPRECIATED / RETIRED / SOLD */
    private String status;
    private LocalDate disposalDate;
    /** RETIREMENT / SALE */
    private String disposalType;
    private BigDecimal salePriceExclTax;
    private String saleTaxCode;
    private BigDecimal saleTaxAmount;
    private Long disposalDraftId;
    private Long disposalEntryId;
    private String disposalNote;
    private String note;
    private Long createdBy;
    private LocalDateTime createdAt;
    private Long updatedBy;
    private LocalDateTime updatedAt;

    @Version
    private Integer version;

    @TableLogic
    private Integer deletedFlag;
}
