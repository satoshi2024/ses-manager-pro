package com.ses.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ses.common.base.BaseEntity;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/** 外部勤怠同期の実行（法人×月×方向。#1714）。人ごと結果は {@link AttendanceSyncPerson}。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@EqualsAndHashCode(callSuper = true)
@TableName("t_attendance_sync_run")
public class AttendanceSyncRun extends BaseEntity {
    private String tenantId;
    private Long legalEntityId;
    private String workMonth;
    private String direction;
    private String provider;
    /** PENDING / RUNNING / WAITING / SUCCEEDED / PARTIAL / FAILED / CANCELLED */
    private String status;
    private String correlationId;
    private String leaseToken;
    private Long requestedBy;
    private Integer totalCount;
    private Integer successCount;
    private Integer failedCount;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;
    /** 制限（429・制限の可能性がある403）で待っている間の再開予定日時（#1715） */
    private LocalDateTime nextAttemptAt;
    /** 制限の可能性がある403で待った回数。2回目の403は権限の誤りとして失敗にする（#1715） */
    private Integer rateLimitPauseCount;
    /** 制限（429・制限の可能性がある403）による待機の開始日時。合計待機の上限判定用（#1711） */
    private LocalDateTime sendWaitStartedAt;
    /** 受付時のcaller scope（JSON。対象者を列挙できないproviderの裏取得でscopeを広げないため） */
    private String scopeSnapshot;
    private Integer version;
}
