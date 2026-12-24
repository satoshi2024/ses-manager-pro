package com.ses.dto.invoice;

import lombok.Data;
import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 未請求の確定実績1件。請求書の基本／超過／控除明細（#824）を作るため、
 * 契約単価・精算幅・契約期間・要員イニシャル・実績時間・精算内訳も運ぶ。
 * 全顧客版クエリ（月次締め）は従来列だけを埋め、追加列は null のままになる。
 */
@Data
public class UnbilledWorkRecordDto {
    private Long workRecordId;
    private BigDecimal billingAmount;
    private String engineerName;
    private String projectName;
    /** 全顧客版クエリ(月次締め)のみ設定。顧客単位クエリでは null。 */
    private Long customerId;
    private String customerName;

    // ===== #824 請求明細の内訳 =====
    /** 対象月に有効な月額単価（単価改定履歴があれば履歴単価）。基本行の単価になる。 */
    private BigDecimal sellingPrice;
    private BigDecimal settlementHoursMin;
    private BigDecimal settlementHoursMax;
    private LocalDate contractStartDate;
    private LocalDate contractEndDate;
    /** 客先提出物の要員名はイニシャル（見積書と統一）。 */
    private String engineerInitialName;
    /** イニシャル未設定時のフォールバック用カナ（#864。表示は先頭1文字＋「.」のみ）。 */
    private String engineerNameKana;
    private BigDecimal actualHours;
    /** 実績保存時に落庫した精算内訳。旧実績は null で、その場合は実績時間と精算幅から導く。 */
    private BigDecimal overHours;
    private BigDecimal underHours;
    private BigDecimal overUnitPrice;
    private BigDecimal underUnitPrice;
    /** 精算単位（分。#828）。請求明細の超過・控除導出も丸め後時間を使う。 */
    private Integer settlementUnitMinutes;
    /** 契約の精算方式（#858）。実績に内訳単価が無い旧実績の fallback 算出に使う。 */
    private String contractSettlementMethod;
    /** 契約の直接指定・超過単価（売単価側。#858） */
    private BigDecimal contractOverUnitPrice;
    /** 契約の直接指定・控除単価（売単価側。#858） */
    private BigDecimal contractUnderUnitPrice;
    /** 契約種別（準委任/請負/派遣。#1129 派遣は品目を「派遣料金」にする）。 */
    private String contractType;
}
