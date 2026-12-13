package com.ses.dto.lifecycle;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * ライフサイクルイベントDTO
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LifecycleEventDto {

    private Long id;
    private Long caseId;
    private Long taskId;
    private String taskName;
    private String eventType;
    private Long actorUserId;
    private String actorName;
    private String actorRoleSnapshot;
    private String actorType;
    private String confirmationSource;
    private String beforeState;
    private String afterState;
    /** 状態遷移の表示名（担当変更では新旧担当者の氏名。内部IDを画面に出さないためサーバーで解決する。#349） */
    private String beforeStateLabel;
    private String afterStateLabel;
    private String detailsJson;
    private LocalDateTime occurredAt;
}
