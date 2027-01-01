package com.ses.dto.attendance.sync;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.List;

/** 外部勤怠同期の人ごと結果（画面表示用。#1714）。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AttendanceSyncPersonDto {
    private Long engineerId;
    private String engineerName;
    private Long legalEntityId;
    private String workMonth;
    private String direction;
    /** PENDING / RUNNING / SUCCEEDED / FAILED / UNKNOWN / NOT_LINKED / SKIPPED */
    private String status;
    private String outcome;
    private Integer attemptCount;
    private String errorMessage;
    private LocalDateTime attemptedAt;
    private LocalDateTime sentAt;
    private LocalDateTime finishedAt;
    /** 送信後に勤怠が変わり、送り直しが必要か（push成功行のみ判定） */
    private boolean resendRequired;
    private Integer pulledCount;
    private Integer matchedCount;
    private Integer diffCount;
    private Integer unmatchedCount;
    private Integer rejectedCount;
    private List<AttendanceSyncResultDto.ReconciliationItem> differences;
}
