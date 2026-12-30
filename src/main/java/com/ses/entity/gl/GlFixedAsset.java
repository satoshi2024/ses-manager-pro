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
    /** 償却資産の種類（1=構築物 2=機械 3=船舶 4=航空機 5=車両 6=工具・器具・備品、AC-16 #1580） */
    private Integer eltDepreciableType;
    /** 提出先の団体コード（5桁） */
    private String eltSubmissionGroupCode;
    /** 提出先の区・事務所コード（3桁） */
    private String eltSubmissionOfficeCode;
    /** 提出先の名前（表示用） */
    private String eltSubmissionName;
    /** 申告に出すかどうかの上書き（1=出す 0=出さない null=初期値判定） */
    private Integer eltReportFlag;
    /** 上書きした理由 */
    private String eltReportReason;
    /** 数量（既定1） */
    private Integer eltQuantity;
    /** 所有者コード（自治体から通知されたもの。初めての年は空） */
    private String eltOwnerCode;
    private Long createdBy;
    private LocalDateTime createdAt;
    private Long updatedBy;
    private LocalDateTime updatedAt;

    @Version
    private Integer version;

    @TableLogic
    private Integer deletedFlag;
}
