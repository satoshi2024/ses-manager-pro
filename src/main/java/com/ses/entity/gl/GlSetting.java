package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 会計帳簿の設定（法人×適用開始日）。 */
@Data
@TableName("m_gl_setting")
public class GlSetting {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String tenantId;
    private Long legalEntityId;
    private LocalDate effectiveFrom;
    private LocalDate bookkeepingStartDate;
    /** 自動仕訳開始日（NULL時は bookkeepingStartDate を使用） */
    private LocalDate autoPostingStartDate;
    /** EXCLUSIVE（税抜経理） / INCLUSIVE（税込経理） */
    private String taxAccountingMethod;
    /** TAXABLE（課税事業者） / EXEMPT（免税事業者） */
    private String taxPayerType;
    /** GENERAL（一般課税のみ） */
    private String taxCalculationMethod;
    /** 少額特例（税込1万円未満・〜2029-09-30）適用可否（1=可 / 0=不可） */
    private Integer smallAmountExceptionEnabled;
    /** 償却実行頻度（YEAR_END=期末一括 / MONTHLY=毎月見積） */
    private String depreciationPostingFrequency;
    /** 外注費の表示区分（COST_OF_SALES=売上原価 / SGA=販管費） */
    private String outsourcingDisplaySection;
    /** DOWN / HALF_UP / UP */
    private String taxRoundingMode;
    /** 通常業務処理サイクル（月、1〜2、既定2） */
    private Integer normalBusinessCycleMonths;
    /** 通常業務処理サイクル（日、任意指定、上限60） */
    private Integer normalBusinessCycleDays;
    private Long createdBy;
    private LocalDateTime createdAt;
    private Long updatedBy;
    private LocalDateTime updatedAt;

    @Version
    private Integer version;
}
