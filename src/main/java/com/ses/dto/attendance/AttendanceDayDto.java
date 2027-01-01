package com.ses.dto.attendance;

import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

/** 雇用勤怠APIのread DTO。内部entityを直接公開しない。 */
@Data
public class AttendanceDayDto {
    private Long id;
    private Long engineerId;
    private LocalDate workDate;
    @JsonFormat(pattern = "HH:mm")
    private LocalTime clockIn;
    @JsonFormat(pattern = "HH:mm")
    private LocalTime clockOut;
    private Integer breakMinutes;
    /** 保存済み休憩区間（時刻表示）。区間不明の既存行は空で、breakMinutesだけが残る。 */
    private List<AttendanceBreakDto> breaks;
    private Integer workedMinutes;
    /** 法定内・時間外・休日・深夜の内訳（#1132。一覧・明細で残業量を見せる）。 */
    private Integer regularMinutes;
    private Integer overtimeMinutes;
    private Integer holidayMinutes;
    private Integer lateNightMinutes;
    private String workType;
    private String workplaceType;
    private String status;
    private String remarks;
    /** 代行入力の代行者（#1757中4）。本人入力・取込はnull。日次明細で代行入力と分かるよう出す。 */
    private Long proxyInputBy;
    /** 代行入力者の氏名（#1757中4）。解決できないときはnull。 */
    private String proxyInputByName;
    private Integer version;
}
