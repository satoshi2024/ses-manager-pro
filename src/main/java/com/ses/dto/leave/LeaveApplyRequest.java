package com.ses.dto.leave;

import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalTime;

/** 休暇申請command（T071）。sourceはmanual固定、分計算はサーバー側のcalendarを正とする。
 * engineerIdは代行申請（#1757）の対象者指定にだけ使い、本人申請では無視する。 */
@Data
public class LeaveApplyRequest {
    /** 代行申請の対象要員ID（#1757）。本人申請では使わない。 */
    private Long engineerId;
    private String leaveType;
    private LocalDate startDate;
    private LocalDate endDate;
    @JsonFormat(pattern = "HH:mm")
    private LocalTime startTime;
    @JsonFormat(pattern = "HH:mm")
    private LocalTime endTime;
    private String reason;
}
