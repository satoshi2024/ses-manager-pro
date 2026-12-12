package com.ses.dto.analytics;

import lombok.Data;

/**
 * 稼動率推移(月次1ポイント分)DTO
 * benchCount の画面表示名は「契約なし数」(契約ベースで、ステータスBenchの人数とは異なる)。
 */
@Data
public class UtilizationPointDto {
    /** 対象年月 (例: "2026-07") */
    private String yearMonth;
    /** 表示用ラベル (例: "7月") */
    private String label;
    /** 稼動要員数(対象月内に有効な契約を持つ要員数。UtilizationCalcService の共通基準) */
    private int activeCount;
    /** 契約なし数（在籍要員数 − 稼動要員数。ステータス Bench の人数とは異なる） */
    private int benchCount;
    /** 在籍要員数(月末時点で在籍とみなす要員数。登録日と最古の対象契約開始日の早い方を在籍開始とみなす) */
    private int totalCount;
    /** 稼動率(%、小数第1位まで、totalCount が 0 の場合は null) */
    private Double utilizationRate;
}
