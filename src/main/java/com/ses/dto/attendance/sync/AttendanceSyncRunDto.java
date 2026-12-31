package com.ses.dto.attendance.sync;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/** 外部勤怠同期の実行と進み具合（法人×月×方向。#1714 / #1715）。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AttendanceSyncRunDto {
    private Long runId;
    private Long legalEntityId;
    private String workMonth;
    private String direction;
    private String provider;
    /** PENDING / RUNNING / WAITING / SUCCEEDED / PARTIAL / FAILED */
    private String status;
    private Integer totalCount;
    /** 終わった人数（成功＋失敗＋対象外） */
    private Integer doneCount;
    private Integer successCount;
    private Integer failedCount;
    /** 次に続きを進める時刻（制限で待っている間。#1715） */
    private LocalDateTime nextAttemptAt;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;
}
