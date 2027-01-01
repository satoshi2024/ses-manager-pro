package com.ses.dto.attendance;

import lombok.Data;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** 月次勤怠のread DTO。 */
@Data
public class AttendanceMonthDto {
    private Long id;
    private Long engineerId;
    private String engineerName;
    private LocalDate workMonth;
    private Integer workedMinutes;
    private Integer regularMinutes;
    private Integer overtimeMinutes;
    private Integer holidayMinutes;
    private Integer lateNightMinutes;
    private Integer leaveMinutes;
    private String status;
    /** 提出者（操作者）。代行提出では代行者（#1757）。 */
    private Long submittedBy;
    /** 代行提出の代行者（#1757）。本人提出はnull。 */
    private Long proxySubmittedBy;
    /** 現在利用者がその月の日次を代行入力したか（自己承認禁止のため承認ボタンを出さない）。 */
    private boolean proxyInputByCurrentUser;
    private Integer version;
    private List<AttendanceDayDto> days = new ArrayList<>();
}
