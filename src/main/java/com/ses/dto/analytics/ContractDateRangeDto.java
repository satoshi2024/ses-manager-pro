package com.ses.dto.analytics;

import lombok.Data;

import java.time.LocalDate;

/**
 * 稼動率推移の集計専用の軽量射影（要員ID・契約期間・稼働判定に必要な列のみ）。
 * Contractエンティティ全体（単価・備考等）を丸ごと読み込む代わりに
 * 必要な列だけを取得し、大量データ時のメモリ使用量を抑える。
 * status は UtilizationCalcService.targetContractStatuses()（稼動中/準備中/終了）で
 * SQL側で絞り込み、稼働判定は同サービスへ委ねる（#247）。
 */
@Data
public class ContractDateRangeDto {
    private Long engineerId;
    private LocalDate startDate;
    private LocalDate endDate;
    private String status;
    private Integer autoRenew;
    private String renewalDecision;
}
