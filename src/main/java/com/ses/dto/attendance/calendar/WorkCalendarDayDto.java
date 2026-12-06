package com.ses.dto.attendance.calendar;

import lombok.Data;

import java.time.LocalDate;

/** 暦の1日。 */
@Data
public class WorkCalendarDayDto {
    private LocalDate date;
    private String dayType;
    private Integer scheduledMinutes;
    private String dayName;
}
