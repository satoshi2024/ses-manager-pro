package com.ses.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ses.common.base.BaseEntity;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;

/**
 * 見積明細エンティティ（t_quotation_line。#825 複数名の見積）。
 * 親 {@link Quotation} の engineerId/unitPrice/settlementHoursMin/Max は
 * 先頭行の写しとして維持する（既存の承認・一覧・契約生成の互換）。
 * 超過・控除単価は保存時に上下割（SettlementCalculator）で自動算出する。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_quotation_line")
public class QuotationLine extends BaseEntity {

    /** 見積ID */
    @NotNull(message = "見積は必須です")
    private Long quotationId;

    /** 明細番号（1始まり） */
    private Integer lineNo;

    /** 要員ID（任意。未定の行も可。受注時は全行必須） */
    private Long engineerId;

    /** 作業内容 */
    private String workDescription;

    /** 技術サマリ（Java / Spring等） */
    private String skillSummary;

    /** 月額単価（税抜・円） */
    @NotNull(message = "単価は必須です")
    private BigDecimal unitPrice;

    /** 精算下限(h) */
    private BigDecimal settlementMin;

    /** 精算上限(h) */
    private BigDecimal settlementMax;

    /** 超過単価（円/h。上下割で自動算出・円未満切捨て） */
    private BigDecimal overUnitPrice;

    /** 控除単価（円/h。上下割で自動算出・円未満切捨て） */
    private BigDecimal underUnitPrice;
}
