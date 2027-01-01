package com.ses.dto.attendance;

import lombok.Data;

/** 本人による月次提出の取下げcommand（#1779）。理由は任意で、承認者への通知に残す。 */
@Data
public class AttendanceWithdrawRequest {
    private String month;
    private String reason;
}
