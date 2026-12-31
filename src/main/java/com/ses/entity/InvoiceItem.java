package com.ses.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 請求書明細（t_invoice_item、#824）。
 * 1実績から基本行（BASE）+超過行（OVER）/控除行（UNDER）を作る。
 * 手入力行（EXPENSE/ADJUST 等）は workRecordId がNULL。
 * 既存行は lineType がNULLの旧形（摘要・金額のみ）で、再計算しない。
 */
@Data
@TableName("t_invoice_item")
public class InvoiceItem {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long invoiceId;
    /** 対象実績ID（手入力行はNULL。uk_invoice_item_work_record_line で行種別ごとに1行） */
    private Long workRecordId;
    /** 返還明細の原明細ID（#858-10。明細単位の累計返還検証用。原請求書明細・手入力行はNULL） */
    private Long originalInvoiceItemId;
    /** この明細へ累計返還済みの税抜金額（原明細の符号方向。詳細表示用・DB列なし） */
    @com.baomidou.mybatisplus.annotation.TableField(exist = false)
    private BigDecimal returnedAmount;
    /** この明細の残り返還可能額（原明細の符号方向。詳細表示用・DB列なし） */
    @com.baomidou.mybatisplus.annotation.TableField(exist = false)
    private BigDecimal returnableAmount;
    /**
     * 二重請求防止の請求権（#824）。有効な（返還済でない）請求書の基本行だけが
     * workRecordId と同じ値を持ち、uk_invoice_item_active_work_record で
     * 請求書を跨いだ重複をDBで止める。超過/控除行・手入力行・返還明細はNULL。
     * 内部の整合性用であり画面・APIへは出さない。
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private Long activeWorkRecordId;
    /** 摘要（旧形の表示・互換用） */
    private String description;
    /** 金額（円・税抜。控除行は負） */
    private BigDecimal amount;

    /** BASE/OVER/UNDER/EXPENSE/ADJUST（既存行はNULL=旧形） */
    private String lineType;
    /** 明細の並び順 */
    private Integer lineNo;
    /** 品目名 */
    private String itemName;
    /** 内容（案件名・作業期間・実績時間等の補足） */
    private String detailText;
    /** 数量 */
    private BigDecimal quantity;
    /** 単位（式/h等） */
    private String unit;
    /** 単価（円。控除行は負） */
    private BigDecimal unitPrice;
    /** 税区分（10/8R/EXEMPT=対象外（不課税）/NONTAX=非課税。#1682） */
    private String taxCategory;
    /** 発行時点の要員表示名（イニシャル。見積書と統一） */
    private String engineerDisplayName;
    /** 作業期間開始日 */
    private LocalDate workPeriodFrom;
    /** 作業期間終了日 */
    private LocalDate workPeriodTo;
    /** 実績時間（h） */
    private BigDecimal actualHours;
    /** 精算幅下限（h） */
    private BigDecimal settlementMin;
    /** 精算幅上限（h） */
    private BigDecimal settlementMax;
}
