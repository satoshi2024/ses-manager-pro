package com.ses.dto.compliance;

import com.ses.entity.ComplianceResponsibleAssignment;

import java.time.LocalDateTime;

/**
 * R23-P1-01 P1-1: typed response DTO（allow-list）for responsible assignment。
 * entityをAPI契約にしない。
 */
public class ComplianceAssignmentDto {
    private Long id;
    private String tenantId;
    private Long workplaceId;
    /** 就業場所名（一覧表示用。解決できない場合はnull）。 */
    private String workplaceName;
    private Long userId;
    /** 担当者名（一覧表示用。解決できない場合はnull）。 */
    private String userName;
    /** 現在有効な割当か（active_slot=1）。 */
    private boolean active;
    private String roleCode;
    private LocalDateTime effectiveFrom;
    private LocalDateTime effectiveTo;
    private Integer activeSlot;
    private Long assignedBy;
    private Long endedBy;
    private String endReason;

    public static ComplianceAssignmentDto fromEntity(ComplianceResponsibleAssignment a) {
        ComplianceAssignmentDto dto = new ComplianceAssignmentDto();
        dto.id = a.getId();
        dto.tenantId = a.getTenantId();
        dto.workplaceId = a.getWorkplaceId();
        dto.userId = a.getUserId();
        dto.roleCode = a.getRoleCode();
        dto.effectiveFrom = a.getEffectiveFrom();
        dto.effectiveTo = a.getEffectiveTo();
        dto.activeSlot = a.getActiveSlot();
        dto.assignedBy = a.getAssignedBy();
        dto.endedBy = a.getEndedBy();
        dto.endReason = a.getEndReason();
        dto.active = Integer.valueOf(1).equals(a.getActiveSlot());
        return dto;
    }

    public Long getId() {
        return id;
    }

    public String getTenantId() {
        return tenantId;
    }

    public Long getWorkplaceId() {
        return workplaceId;
    }

    public String getWorkplaceName() {
        return workplaceName;
    }

    public void setWorkplaceName(String workplaceName) {
        this.workplaceName = workplaceName;
    }

    public String getUserName() {
        return userName;
    }

    public void setUserName(String userName) {
        this.userName = userName;
    }

    public boolean isActive() {
        return active;
    }

    public Long getUserId() {
        return userId;
    }

    public String getRoleCode() {
        return roleCode;
    }

    public LocalDateTime getEffectiveFrom() {
        return effectiveFrom;
    }

    public LocalDateTime getEffectiveTo() {
        return effectiveTo;
    }

    public Integer getActiveSlot() {
        return activeSlot;
    }

    public Long getAssignedBy() {
        return assignedBy;
    }

    public Long getEndedBy() {
        return endedBy;
    }

    public String getEndReason() {
        return endReason;
    }
}
