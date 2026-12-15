package com.ses.dto.closing;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 月次締め画面へ返す未確定勤怠の公開項目。
 * tenant・監査・内部帰属情報をWorkRecord entityからそのまま公開しない。
 */
@Data
public class MonthlyClosingWorkRecordDto {

    private Long workRecordId;
    private Long contractId;
    /** 明細で対象を判別するための表示項目（#596。内部IDだけでは確認できない）。 */
    private String contractNo;
    private String engineerName;
    private String projectName;
    private String workMonth;
    private BigDecimal actualHours;
    private String status;
    private String remarks;
    private String rejectComment;
    private Integer version;
}
