package com.ses.dto.reconciliation;

import lombok.Data;

import java.time.LocalDate;

/** fetch対象期間（省略時はサービス側で既定値=直近30日を適用）。 */
@Data
public class ReconciliationFetchRequest {
    private LocalDate from;
    private LocalDate to;
    /** 口座ID（#1573。口座の取込元 freee/CSV で取得経路を切り替える。省略時は従来どおり）。 */
    private Long bankAccountId;
}
