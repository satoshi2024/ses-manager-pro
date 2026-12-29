package com.ses.dto.reconciliation;

import lombok.Data;

/** 入金消込の口座選択肢（#1573。取込元は口座ごとに freee/CSV のどちらか1つ）。 */
@Data
public class DepositAccountOptionDto {
    private Long bankAccountId;
    private String label;
    private String depositSource;
}
