package com.ses.dto.attendance.calendar;

import lombok.Data;

import java.time.LocalDate;

/** 暦の変更の影響を数えるための休暇の1件（期間と状態だけ）。 */
@Data
public class WorkCalendarLeaveRow {
    private LocalDate startDate;
    private LocalDate endDate;
    private String status;
}
