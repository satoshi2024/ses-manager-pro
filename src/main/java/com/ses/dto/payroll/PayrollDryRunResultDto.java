package com.ses.dto.payroll;

import lombok.Data;

import java.util.List;

/**
 * 給与ドライランの結果（#1762）。永続化しない読み取り専用DTO。
 *
 * <p>{@code dryRun}は常にtrueで、画面・呼出側が通常の明細取得と取り違えないための印。
 * {@code missingEngineerIds}は指定されたが明細が返らなかった要員
 * （未対応付け・BP・削除済み・当該月の明細なし等）で、テスト要員の検証漏れを防ぐ。</p>
 */
@Data
public class PayrollDryRunResultDto {
    private boolean dryRun = true;
    private Integer year;
    private Integer month;
    private String type;
    /** 重複除去後の指定対象者数。 */
    private int requestedCount;
    private List<PayrollStatementDto> statements;
    private List<Long> missingEngineerIds;
}
