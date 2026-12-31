package com.ses.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ses.common.base.BaseEntity;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 外部勤怠同期の人ごと結果（要員×月×方向で1行。#1714）。
 * 1人終わるごとに更新するので、途中で止まっても送れた人が分かり、失敗した人だけを送り直せる。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@EqualsAndHashCode(callSuper = true)
@TableName("t_attendance_sync_person")
public class AttendanceSyncPerson extends BaseEntity {
    private String tenantId;
    private Long runId;
    private Long legalEntityId;
    private Long engineerId;
    private String workMonth;
    private String direction;
    /** PENDING / RUNNING / SUCCEEDED / FAILED / UNKNOWN（確認できていない）/ NOT_LINKED / SKIPPED */
    private String status;
    /** PUSHED / DUPLICATE / PULLED 等の内訳 */
    private String outcome;
    private String payloadHash;
    private String payloadSnapshot;
    private Integer attemptCount;
    private String errorMessage;
    private Integer pulledCount;
    private Integer matchedCount;
    private Integer diffCount;
    private Integer unmatchedCount;
    private Integer rejectedCount;
    private String differencesSnapshot;
    private LocalDateTime attemptedAt;
    private LocalDateTime sentAt;
    private LocalDateTime finishedAt;
    private Integer version;
}
