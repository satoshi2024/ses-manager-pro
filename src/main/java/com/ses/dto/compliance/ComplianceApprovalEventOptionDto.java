package com.ses.dto.compliance;

import com.ses.entity.ComplianceMappingApprovalEvent;

import java.time.LocalDateTime;

/**
 * 有効化時に承認イベントを選択するための allow-list DTO（#517）。
 * 選択に必要な id・日時・承認者表示名だけを返し、hash・理由・根拠等は含めない。
 */
public record ComplianceApprovalEventOptionDto(Long id, LocalDateTime occurredAt, String actorDisplayName) {

    public static ComplianceApprovalEventOptionDto fromEntity(ComplianceMappingApprovalEvent event) {
        return new ComplianceApprovalEventOptionDto(
                event.getId(), event.getOccurredAt(), event.getActorDisplayNameSnapshot());
    }
}
