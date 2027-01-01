package com.ses.dto.payroll;

import lombok.Data;

import java.util.List;

/**
 * 給与ドライラン（対象者限定の試算確認）の要求（#1762）。
 *
 * <p>給与計算・確定はfreee人事労務側で行われ、本システムは明細の読み取り専用。
 * ドライランは指定した内部要員（1名〜上限名）分だけを対象に現在の計算結果を返し、
 * 本システムへの保存・freeeへの送信・確定操作は一切行わない。</p>
 */
@Data
public class PayrollDryRunRequest {
    /** 対象の内部要員ID（1件以上必須。重複は除去される）。 */
    private List<Long> engineerIds;
    private Integer year;
    private Integer month;
    /** salary / bonus。未指定はsalary。 */
    private String type;
}
