package com.ses.service.impl;

import com.ses.common.util.LikeEscape;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.entity.ComplianceExternalReviewerType;
import com.ses.entity.ComplianceResponsibleAssignment;
import com.ses.mapper.ComplianceExternalReviewerTypeMapper;
import com.ses.mapper.ComplianceResponsibleAssignmentMapper;
import com.ses.service.ComplianceGateAdminService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.List;

/**
 * G2 gate admin service（Phase A step 3）。
 *  - reviewer type: tenant単位のtype_code一意・credential label/required・enabled
 *  - assignment: 半開区間（effective_from <= now < effective_to）・同一workplaceのopen assignmentは
 *    active_slot=1で常に1つ（新規create時に既存openを終了し、CASで競合制御）
 */
@Service
@RequiredArgsConstructor
public class ComplianceGateAdminServiceImpl implements ComplianceGateAdminService {

    private final ComplianceExternalReviewerTypeMapper reviewerTypeMapper;
    private final ComplianceResponsibleAssignmentMapper assignmentMapper;
    private final com.ses.mapper.ComplianceMappingReviewRequirementGroupMapper requirementGroupMapper;
    private final com.ses.mapper.ComplianceMappingReviewRequirementTypeMapper requirementTypeMapper;
    private final com.ses.mapper.ComplianceMappingVersionMapper versionMapper;
    private final com.ses.mapper.WorkplaceMapper workplaceMapper;
    private final com.ses.mapper.SysUserMapper sysUserMapper;
    private final com.ses.mapper.CustomerMapper customerMapper;
    private final com.ses.service.compliance.ComplianceMappingCanonicalizer canonicalizer;
    private final com.ses.mapper.ComplianceExternalReviewEventMapper externalReviewEventMapper;
    private final com.ses.mapper.ComplianceExternalReviewerSubjectMapper reviewerSubjectMapper;
    private final com.ses.mapper.ComplianceExternalReviewerVerificationEventMapper verificationEventMapper;
    private final com.ses.mapper.ComplianceVerificationSourceMapper verificationSourceMapper;
    private final com.ses.mapper.ComplianceVerificationMethodMapper verificationMethodMapper;
    private final com.ses.mapper.ComplianceReviewerQualificationMapper qualificationMapper;
    private final com.ses.mapper.DocumentVersionMapper documentVersionMapper;
    private final com.ses.mapper.DocumentMapper documentMapper;
    private final com.ses.mapper.ComplianceMappingSourceMapper complianceSourceMapper;
    private final com.ses.mapper.ComplianceMappingApprovalEventMapper complianceApprovalEventMapper;
    private final com.ses.mapper.ComplianceExternalReviewAdoptionEventMapper complianceAdoptionEventMapper;
    private final com.ses.service.compliance.ComplianceGateCredentialCryptoService credentialCryptoService;
    private final com.ses.service.compliance.ComplianceGateCredentialKeyProvider keyProvider;
    private final com.ses.service.compliance.ComplianceReviewerFingerprintService fingerprintService;
    private final com.ses.service.compliance.ComplianceReviewerFingerprintKeyProvider fingerprintKeyProvider;
    private final com.ses.service.compliance.ComplianceTenantResolver tenantResolver;

    /** 状態event（凍結・有効化など、#1085）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.ComplianceMappingStatusEventMapper statusEventMapper;

    private String tenantId() {
        return tenantResolver.currentTenantId();
    }

    @Override
    public List<ComplianceExternalReviewerType> listReviewerTypes() {
        return reviewerTypeMapper.selectList(new LambdaQueryWrapper<ComplianceExternalReviewerType>()
                .eq(ComplianceExternalReviewerType::getTenantId, tenantId())
                .orderByAsc(ComplianceExternalReviewerType::getSortOrder));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ComplianceExternalReviewerType createReviewerType(String typeCode, String displayName, String description,
                                                             String credentialLabel, boolean credentialRequired) {
        if (!StringUtils.hasText(typeCode) || !StringUtils.hasText(displayName)) {
            throw BusinessException.of(400, "compliance.gate.invalidReviewerType");
        }
        Long existing = reviewerTypeMapper.selectCount(new LambdaQueryWrapper<ComplianceExternalReviewerType>()
                .eq(ComplianceExternalReviewerType::getTenantId, tenantId())
                .eq(ComplianceExternalReviewerType::getTypeCode, typeCode));
        if (existing != null && existing > 0) {
            throw BusinessException.of(400, "compliance.gate.duplicateReviewerType");
        }
        ComplianceExternalReviewerType type = new ComplianceExternalReviewerType();
        type.setTenantId(tenantId());
        type.setTypeCode(typeCode);
        type.setDisplayName(displayName);
        type.setDescription(description);
        type.setCredentialLabel(credentialLabel);
        type.setCredentialRequired(credentialRequired ? 1 : 0);
        type.setEnabled(1);
        type.setSortOrder(0);
        type.setCreatedBy(SecurityUtils.currentUserId());
        reviewerTypeMapper.insert(type);
        return type;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ComplianceExternalReviewerType updateReviewerType(Long typeId, String displayName, String description,
                                                             String credentialLabel, boolean credentialRequired) {
        ComplianceExternalReviewerType type = reviewerTypeMapper.selectById(typeId);
        if (type == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        type.setDisplayName(displayName);
        type.setDescription(description);
        type.setCredentialLabel(credentialLabel);
        type.setCredentialRequired(credentialRequired ? 1 : 0);
        type.setUpdatedBy(SecurityUtils.currentUserId());
        int rows = reviewerTypeMapper.updateById(type);
        if (rows == 0) {
            throw BusinessException.of(409, "contract.compliance.versionConflict");
        }
        return type;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ComplianceExternalReviewerType setReviewerTypeEnabled(Long typeId, boolean enabled) {
        ComplianceExternalReviewerType type = reviewerTypeMapper.selectById(typeId);
        if (type == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        type.setEnabled(enabled ? 1 : 0);
        type.setUpdatedBy(SecurityUtils.currentUserId());
        int rows = reviewerTypeMapper.updateById(type);
        if (rows == 0) {
            throw BusinessException.of(409, "contract.compliance.versionConflict");
        }
        return type;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ComplianceResponsibleAssignment createAssignment(Long workplaceId, Long userId, LocalDateTime effectiveFrom) {
        if (workplaceId == null || userId == null || effectiveFrom == null) {
            throw BusinessException.of(400, "compliance.gate.invalidAssignment");
        }
        LocalDateTime now = LocalDateTime.now();
        if (effectiveFrom.isAfter(now)) {
            throw BusinessException.of(400, "compliance.gate.invalidAssignment");
        }
        // P6・§2.2（G2-ASG）: anchor lockで同一workplaceの並行createAssignmentを直列化する
        Long locked = workplaceMapper.selectIdForUpdate(tenantId(), workplaceId);
        if (locked == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        // P6・§2.2（G2-ASG）: 有限期間assignmentとのoverlap拒否。
        // 新開始時点（effectiveFrom）で既に有効区間が終了していない有限期間行（effective_to > effectiveFrom）が
        // あれば、同一workplaceに有効1件の契約（asOfで有効は常に1件）に違反するため拒否する。
        // 現行open（active_slot=1・effective_to NULL）は交代として終了されるため対象外。
        Long overlapping = assignmentMapper.selectCount(
                new LambdaQueryWrapper<ComplianceResponsibleAssignment>()
                        .eq(ComplianceResponsibleAssignment::getTenantId, tenantId())
                        .eq(ComplianceResponsibleAssignment::getWorkplaceId, workplaceId)
                        .isNotNull(ComplianceResponsibleAssignment::getEffectiveTo)
                        .gt(ComplianceResponsibleAssignment::getEffectiveTo, effectiveFrom));
        if (overlapping != null && overlapping > 0) {
            throw BusinessException.of(409, "compliance.gate.assignmentOverlap");
        }
        // 既存open（active_slot=1・effective_to NULL）を終了する
        List<ComplianceResponsibleAssignment> open = assignmentMapper.selectList(
                new LambdaQueryWrapper<ComplianceResponsibleAssignment>()
                        .eq(ComplianceResponsibleAssignment::getTenantId, tenantId())
                        .eq(ComplianceResponsibleAssignment::getWorkplaceId, workplaceId)
                        .eq(ComplianceResponsibleAssignment::getActiveSlot, 1));
        for (ComplianceResponsibleAssignment current : open) {
            // endAssignmentと同じtick問題（TIMESTAMP(6)丸めで期間CHECK違反）へのガード。
            // DB保存はµs精度のため、nowをµsへtruncateしてから比較・設定しないと、
            // nowがeffective_fromより後でもµs丸めで同値になりchk_g2_assignment_period違反になり得る。
            LocalDateTime endAt = LocalDateTime.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
            if (current.getEffectiveFrom() != null && !endAt.isAfter(current.getEffectiveFrom())) {
                endAt = current.getEffectiveFrom().plusNanos(1000);
            }
            current.setEffectiveTo(endAt);
            current.setActiveSlot(null);
            current.setEndedBy(SecurityUtils.currentUserId());
            current.setEndReason("交代（新assignment開始）");
            int rows = assignmentMapper.updateById(current);
            if (rows == 0) {
                throw BusinessException.of(409, "contract.compliance.versionConflict");
            }
        }
        ComplianceResponsibleAssignment assignment = new ComplianceResponsibleAssignment();
        assignment.setTenantId(tenantId());
        assignment.setWorkplaceId(workplaceId);
        assignment.setUserId(userId);
        assignment.setRoleCode("COMPLIANCE_RESPONSIBLE");
        assignment.setEffectiveFrom(effectiveFrom);
        assignment.setActiveSlot(1);
        assignment.setAssignedBy(SecurityUtils.currentUserId());
        assignmentMapper.insert(assignment);
        return assignment;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ComplianceResponsibleAssignment endAssignment(Long assignmentId, String reason) {
        if (!StringUtils.hasText(reason)) {
            throw BusinessException.of(400, "compliance.gate.endReasonRequired");
        }
        ComplianceResponsibleAssignment assignment = assignmentMapper.selectById(assignmentId);
        if (assignment == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        if (!Integer.valueOf(1).equals(assignment.getActiveSlot())) {
            throw BusinessException.of(400, "compliance.gate.assignmentNotOpen");
        }
        // Windows等の粗い時刻粒度でnow()がeffective_fromと同一tickになると、
        // H2/MySQLのTIMESTAMP(6)丸めと合わせて期間CHECK（effective_from < effective_to）違反になり得るため、
        // effective_toは常にµs丸め後もeffective_fromより後になるようガードする（TIMESTAMP(6)はµs精度のため1µs余裕）。
        LocalDateTime now = LocalDateTime.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        if (assignment.getEffectiveFrom() != null && !now.isAfter(assignment.getEffectiveFrom())) {
            now = assignment.getEffectiveFrom().plusNanos(1000);
        }
        assignment.setEffectiveTo(now);
        assignment.setActiveSlot(null);
        assignment.setEndedBy(SecurityUtils.currentUserId());
        assignment.setEndReason(reason);
        int rows = assignmentMapper.updateById(assignment);
        if (rows == 0) {
            throw BusinessException.of(409, "contract.compliance.versionConflict");
        }
        return assignment;
    }

    @Override
    public List<com.ses.dto.compliance.ComplianceWorkplaceOptionDto> listWorkplaceOptions() {
        List<com.ses.entity.Workplace> workplaces = workplaceMapper.selectList(
                new LambdaQueryWrapper<com.ses.entity.Workplace>()
                        .eq(com.ses.entity.Workplace::getTenantId, tenantId())
                        .orderByAsc(com.ses.entity.Workplace::getName)
                        .orderByAsc(com.ses.entity.Workplace::getId));
        if (workplaces.isEmpty()) {
            return List.of();
        }
        // 顧客名は一括解決する（N+1回避）。他テナントの顧客名は出さない。
        java.util.Set<Long> customerIds = workplaces.stream()
                .map(com.ses.entity.Workplace::getCustomerId)
                .filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.toSet());
        java.util.Map<Long, String> customerNames = customerIds.isEmpty() ? java.util.Map.of()
                : customerMapper.selectBatchIds(customerIds).stream()
                        .filter(c -> tenantId().equals(c.getTenantId()))
                        .filter(c -> c.getCompanyName() != null)
                        .collect(java.util.stream.Collectors.toMap(
                                com.ses.entity.Customer::getId, com.ses.entity.Customer::getCompanyName,
                                (a, b) -> a));
        return workplaces.stream().map(w -> {
            com.ses.dto.compliance.ComplianceWorkplaceOptionDto dto =
                    new com.ses.dto.compliance.ComplianceWorkplaceOptionDto();
            dto.setId(w.getId());
            dto.setName(w.getName());
            dto.setOrganizationUnit(w.getOrganizationUnit());
            dto.setCustomerName(customerNames.get(w.getCustomerId()));
            dto.setStatus(w.getStatus());
            return dto;
        }).toList();
    }

    @Override
    public List<com.ses.dto.compliance.ComplianceAssignmentDto> listAssignments() {
        List<ComplianceResponsibleAssignment> assignments = assignmentMapper.selectList(
                new LambdaQueryWrapper<ComplianceResponsibleAssignment>()
                        .eq(ComplianceResponsibleAssignment::getTenantId, tenantId())
                        .orderByAsc(ComplianceResponsibleAssignment::getWorkplaceId)
                        .orderByDesc(ComplianceResponsibleAssignment::getEffectiveFrom)
                        .orderByDesc(ComplianceResponsibleAssignment::getId));
        if (assignments.isEmpty()) {
            return List.of();
        }
        // 名称は一括解決する（N+1回避）。他テナントの就業場所名は出さない。
        java.util.Set<Long> workplaceIds = assignments.stream()
                .map(ComplianceResponsibleAssignment::getWorkplaceId)
                .filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.toSet());
        java.util.Map<Long, String> workplaceNames = workplaceIds.isEmpty() ? java.util.Map.of()
                : workplaceMapper.selectBatchIds(workplaceIds).stream()
                        .filter(w -> tenantId().equals(w.getTenantId()))
                        .collect(java.util.stream.Collectors.toMap(
                                com.ses.entity.Workplace::getId, com.ses.entity.Workplace::getName,
                                (a, b) -> a));
        java.util.Set<Long> userIds = assignments.stream()
                .map(ComplianceResponsibleAssignment::getUserId)
                .filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.toSet());
        java.util.Map<Long, String> userNames = userIds.isEmpty() ? java.util.Map.of()
                : sysUserMapper.selectBatchIds(userIds).stream()
                        .filter(u -> tenantId().equals(u.getTenantId()))
                        .collect(java.util.stream.Collectors.toMap(
                                com.ses.entity.SysUser::getId,
                                u -> u.getRealName() != null ? u.getRealName() : u.getUsername(),
                                (a, b) -> a));
        return assignments.stream().map(a -> {
            com.ses.dto.compliance.ComplianceAssignmentDto dto =
                    com.ses.dto.compliance.ComplianceAssignmentDto.fromEntity(a);
            dto.setWorkplaceName(workplaceNames.get(a.getWorkplaceId()));
            dto.setUserName(userNames.get(a.getUserId()));
            return dto;
        }).toList();
    }

    @Override
    public List<com.ses.dto.compliance.ComplianceRequirementGroupDto> listRequirementGroups(Long mappingId) {
        List<com.ses.entity.ComplianceMappingReviewRequirementGroup> groups = requirementGroupMapper.selectList(new LambdaQueryWrapper<com.ses.entity.ComplianceMappingReviewRequirementGroup>()
                .eq(com.ses.entity.ComplianceMappingReviewRequirementGroup::getTenantId, tenantId())
                .eq(com.ses.entity.ComplianceMappingReviewRequirementGroup::getMappingId, mappingId)
                .orderByAsc(com.ses.entity.ComplianceMappingReviewRequirementGroup::getRequirementGroupCode));
        if (groups.isEmpty()) {
            return List.of();
        }
        // 種別は一括で引く（N+1回避）
        java.util.Map<Long, List<com.ses.entity.ComplianceMappingReviewRequirementType>> typesByGroup =
                requirementTypeMapper.selectList(new LambdaQueryWrapper<com.ses.entity.ComplianceMappingReviewRequirementType>()
                                .eq(com.ses.entity.ComplianceMappingReviewRequirementType::getTenantId, tenantId())
                                .in(com.ses.entity.ComplianceMappingReviewRequirementType::getRequirementGroupId,
                                        groups.stream().map(com.ses.entity.ComplianceMappingReviewRequirementGroup::getId).toList())
                                .orderByAsc(com.ses.entity.ComplianceMappingReviewRequirementType::getId))
                        .stream()
                        .collect(java.util.stream.Collectors.groupingBy(
                                com.ses.entity.ComplianceMappingReviewRequirementType::getRequirementGroupId));
        return groups.stream()
                .map(g -> com.ses.dto.compliance.ComplianceRequirementGroupDto.fromEntity(
                        g, typesByGroup.getOrDefault(g.getId(), List.of())))
                .toList();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public com.ses.entity.ComplianceMappingReviewRequirementGroup createRequirementGroup(Long mappingId, String groupCode,
                                                                                         String displayName,
                                                                                         int minimumDistinctReviewers) {
        if (!StringUtils.hasText(groupCode) || !StringUtils.hasText(displayName) || minimumDistinctReviewers < 1) {
            throw BusinessException.of(400, "compliance.gate.invalidRequirementGroup");
        }
        com.ses.entity.ComplianceMappingVersion version = versionMapper.selectById(mappingId);
        if (version == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        if (!ComplianceMappingServiceImpl.STATUS_DRAFT.equals(version.getStatus())) {
            throw BusinessException.of(400, "compliance.gate.mappingFrozen");
        }
        com.ses.entity.ComplianceMappingReviewRequirementGroup group =
                new com.ses.entity.ComplianceMappingReviewRequirementGroup();
        group.setTenantId(tenantId());
        group.setMappingId(mappingId);
        group.setRequirementGroupCode(groupCode);
        group.setDisplayName(displayName);
        group.setMinimumDistinctReviewers(minimumDistinctReviewers);
        group.setSortOrder(0);
        group.setCreatedBy(SecurityUtils.currentUserId());
        requirementGroupMapper.insert(group);
        refreshPolicyHash(mappingId);
        return group;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public com.ses.entity.ComplianceMappingReviewRequirementType addRequirementType(Long groupId, Long reviewerTypeId) {
        com.ses.entity.ComplianceMappingReviewRequirementGroup group =
                requirementGroupMapper.selectById(groupId);
        if (group == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        com.ses.entity.ComplianceMappingVersion version = versionMapper.selectById(group.getMappingId());
        if (version == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        if (!ComplianceMappingServiceImpl.STATUS_DRAFT.equals(version.getStatus())) {
            throw BusinessException.of(400, "compliance.gate.mappingFrozen");
        }
        com.ses.entity.ComplianceExternalReviewerType type = reviewerTypeMapper.selectById(reviewerTypeId);
        if (type == null || Integer.valueOf(0).equals(type.getEnabled())) {
            throw BusinessException.of(400, "compliance.gate.invalidRequirementType");
        }
        com.ses.entity.ComplianceMappingReviewRequirementType requirementType =
                new com.ses.entity.ComplianceMappingReviewRequirementType();
        requirementType.setTenantId(tenantId());
        requirementType.setRequirementGroupId(group.getId());
        requirementType.setReviewerTypeId(type.getId());
        requirementType.setReviewerTypeCodeSnapshot(type.getTypeCode());
        requirementType.setReviewerTypeNameSnapshot(type.getDisplayName());
        requirementType.setCredentialLabelSnapshot(type.getCredentialLabel());
        requirementType.setCredentialRequiredSnapshot(type.getCredentialRequired());
        requirementType.setCreatedBy(SecurityUtils.currentUserId());
        requirementTypeMapper.insert(requirementType);
        refreshPolicyHash(group.getMappingId());
        return requirementType;
    }

    /** policy（group/type）変更をmapping versionのreview_policy_hashへ反映する（DRAFTのみ）。 */
    private void refreshPolicyHash(Long mappingId) {
        com.ses.entity.ComplianceMappingVersion version = versionMapper.selectById(mappingId);
        if (version == null || !ComplianceMappingServiceImpl.STATUS_DRAFT.equals(version.getStatus())) {
            return;
        }
        List<com.ses.entity.ComplianceMappingReviewRequirementGroup> groups =
                requirementGroupMapper.selectList(new LambdaQueryWrapper<com.ses.entity.ComplianceMappingReviewRequirementGroup>()
                        .eq(com.ses.entity.ComplianceMappingReviewRequirementGroup::getTenantId, tenantId())
                        .eq(com.ses.entity.ComplianceMappingReviewRequirementGroup::getMappingId, mappingId));
        List<Long> groupIds = groups.stream().map(com.ses.entity.ComplianceMappingReviewRequirementGroup::getId).toList();
        List<com.ses.entity.ComplianceMappingReviewRequirementType> types = groupIds.isEmpty() ? List.of() :
                requirementTypeMapper.selectList(new LambdaQueryWrapper<com.ses.entity.ComplianceMappingReviewRequirementType>()
                        .eq(com.ses.entity.ComplianceMappingReviewRequirementType::getTenantId, tenantId())
                        .in(com.ses.entity.ComplianceMappingReviewRequirementType::getRequirementGroupId, groupIds));
        version.setReviewPolicyHash(canonicalizer.computeReviewPolicyHash(groups, types));
        versionMapper.updateById(version);
    }


    @Override
    @Transactional(rollbackFor = Exception.class)
    public com.ses.entity.ComplianceExternalReviewEvent recordExternalReview(Long mappingId, Long requirementGroupId, Long reviewerTypeId,
                                                                               String reviewerName, String organization, String credentialRaw,
                                                                               String action, LocalDateTime reviewedAt,
                                                                               LocalDateTime validUntil, Long evidenceDocumentId, String reason,
                                                                               Long targetEventId) {
        if (!StringUtils.hasText(reviewerName) || !StringUtils.hasText(organization)) {
            throw BusinessException.of(400, "compliance.gate.invalidExternalReview");
        }
        // K1: 新規write pathはSUBMITTEDのみ。旧APPROVED/REJECTED/REVOKED直接記録は廃止（legacy rowは新gate不採用）。
        // adoption（APPROVED/REJECTED/REVOKED）はt_compliance_external_review_adoption_eventへ別途記録される。
        String normalizedAction = StringUtils.hasText(action) ? action.trim().toUpperCase() : "SUBMITTED";
        if (!"SUBMITTED".equals(normalizedAction)) {
            throw BusinessException.of(400, "compliance.gate.invalidAction");
        }

        com.ses.entity.ComplianceMappingVersion version = versionMapper.selectById(mappingId);
        if (version == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        com.ses.entity.ComplianceMappingReviewRequirementGroup group = requirementGroupMapper.selectById(requirementGroupId);
        if (group == null || !mappingId.equals(group.getMappingId())) {
            throw BusinessException.of(400, "compliance.gate.invalidRequirementGroup");
        }
        com.ses.entity.ComplianceExternalReviewerType type = reviewerTypeMapper.selectById(reviewerTypeId);
        if (type == null || Integer.valueOf(0).equals(type.getEnabled())) {
            throw BusinessException.of(400, "compliance.gate.invalidReviewerType");
        }

        // Verify reviewerType is assigned to requirementGroupId
        Long reqTypeCount = requirementTypeMapper.selectCount(new LambdaQueryWrapper<com.ses.entity.ComplianceMappingReviewRequirementType>()
                .eq(com.ses.entity.ComplianceMappingReviewRequirementType::getTenantId, tenantId())
                .eq(com.ses.entity.ComplianceMappingReviewRequirementType::getRequirementGroupId, requirementGroupId)
                .eq(com.ses.entity.ComplianceMappingReviewRequirementType::getReviewerTypeId, reviewerTypeId));
        if (reqTypeCount == null || reqTypeCount == 0) {
            throw BusinessException.of(409, "compliance.gate.invalidRequirementType");
        }

        // 根拠文書の番号は無検証で受け取らない（#1439）。健康の文書を
        // 根拠に付けると、担当者でない管理者へ文書の存在が伝わる。
        // 他tenant・削除済み・種別不明も含め、見つからない場合と同じ応答で断る。
        if (evidenceDocumentId != null) {
            com.ses.entity.Document evidence = documentMapper.selectOne(
                    new LambdaQueryWrapper<com.ses.entity.Document>()
                            .eq(com.ses.entity.Document::getId, evidenceDocumentId)
                            .eq(com.ses.entity.Document::getTenantId, tenantId()));
            if (evidence == null || evidence.getDocumentType() == null
                    || evidence.getDocumentType().startsWith("HEALTH")) {
                throw BusinessException.of(400, "compliance.gate.evidenceVersionNotFound");
            }
        }

        // §4-4: credential必須判定はcurrent reviewer type masterではなくfreeze済みsnapshotを使用する
        // （mapping policyはmapping versionへfreezeされ、master変更の影響を受けない）。
        List<com.ses.entity.ComplianceMappingReviewRequirementType> frozenTypes = requirementTypeMapper.selectList(
                new LambdaQueryWrapper<com.ses.entity.ComplianceMappingReviewRequirementType>()
                        .eq(com.ses.entity.ComplianceMappingReviewRequirementType::getTenantId, tenantId())
                        .eq(com.ses.entity.ComplianceMappingReviewRequirementType::getRequirementGroupId, requirementGroupId)
                        .eq(com.ses.entity.ComplianceMappingReviewRequirementType::getReviewerTypeId, reviewerTypeId));
        boolean credentialRequired = !frozenTypes.isEmpty()
                && Integer.valueOf(1).equals(frozenTypes.get(0).getCredentialRequiredSnapshot());
        boolean hasCredential = StringUtils.hasText(credentialRaw);
        if (credentialRequired && !hasCredential) {
            throw BusinessException.of(400, "compliance.gate.credentialRequired");
        }

        String opId = java.util.UUID.randomUUID().toString();
        String encrypted = null;
        String keyVer = null;
        String cipherFormat = null;
        String masked = null;

        if (hasCredential) {
            String rawTrim = credentialRaw.trim();
            encrypted = credentialCryptoService.encrypt(tenantId(), mappingId, version.getMappingVersion(), opId, rawTrim);
            keyVer = keyProvider.getCurrentKeyVersion();
            cipherFormat = com.ses.service.compliance.ComplianceGateCredentialCryptoServiceImpl.CIPHER_FORMAT_CGC1;
            masked = rawTrim.length() > 4 ? "****" + rawTrim.substring(rawTrim.length() - 4) : "VALIDATED";
        }

        String identityHash = credentialCryptoService.computeIdentityHash(type.getTypeCode(), credentialRaw, organization, reviewerName);

        String reviewChainId = null;
        Long supersedesId = null;
        Long targetId = null;

        if (targetEventId != null) {
            com.ses.entity.ComplianceExternalReviewEvent targetEvent = externalReviewEventMapper.selectByTenantAndId(tenantId(), targetEventId);
            if (targetEvent != null && mappingId.equals(targetEvent.getMappingId()) && requirementGroupId.equals(targetEvent.getRequirementGroupId())) {
                reviewChainId = targetEvent.getReviewChainId();
                supersedesId = targetEvent.getId();
            }
        }
        if (!StringUtils.hasText(reviewChainId)) {
            reviewChainId = java.util.UUID.randomUUID().toString();
        }

        com.ses.entity.ComplianceExternalReviewEvent event = new com.ses.entity.ComplianceExternalReviewEvent();
        event.setTenantId(tenantId());
        event.setMappingId(mappingId);
        event.setMappingVersion(version.getMappingVersion());
        event.setMappingHash(version.getMappingHash());
        event.setReviewPolicyHash(version.getReviewPolicyHash());
        event.setRequirementGroupId(group.getId());
        event.setRequirementGroupCodeSnapshot(group.getRequirementGroupCode());
        event.setReviewerTypeId(type.getId());
        event.setReviewerTypeCodeSnapshot(type.getTypeCode());
        event.setReviewerTypeNameSnapshot(type.getDisplayName());
        event.setReviewerNameSnapshot(reviewerName);
        event.setOrganizationSnapshot(organization);
        event.setCredentialSnapshotEncrypted(encrypted);
        event.setCredentialKeyVersion(keyVer);
        event.setCredentialCipherFormat(cipherFormat);
        event.setCredentialMaskedSnapshot(masked);
        event.setReviewerIdentityHash(identityHash);
        event.setAction(normalizedAction);
        event.setReviewChainId(reviewChainId);
        event.setTargetEventId(targetId);
        event.setSupersedesEventId(supersedesId);
        event.setReviewedAt(reviewedAt != null ? reviewedAt : LocalDateTime.now());
        event.setValidUntil(validUntil);
        event.setRecordedAt(LocalDateTime.now());
        event.setEvidenceDocumentId(evidenceDocumentId);
        event.setRecordedBy(SecurityUtils.currentUserId());
        event.setOperationId(opId);
        event.setCorrelationId(java.util.UUID.randomUUID().toString());

        // E-4: 決定論的idempotencyKey（requestパラメータのみから導出・reviewedAt等のサーバー既定時刻を含めない）。
        // 同内容の再送は同一キーとなり、UNIQUE(tenant_id, idempotency_key)の二重防御で重複挿入を409で拒否する（approvalと同契約）。
        String idemKey = sha256Hex("EXT_REV:default:" + mappingId + ":" + group.getId() + ":" + identityHash + ":" + normalizedAction);
        event.setIdempotencyKey(idemKey);

        if (externalReviewEventMapper != null) {
            try {
                externalReviewEventMapper.insertEvent(event);
            } catch (org.springframework.dao.DuplicateKeyException e) {
                throw BusinessException.of(409, "contract.compliance.versionConflict");
            }
        }
        return event;
    }

    @Override
    public List<com.ses.entity.ComplianceExternalReviewEvent> listExternalReviews(Long mappingId) {
        if (externalReviewEventMapper == null) {
            return List.of();
        }
        return externalReviewEventMapper.selectByMapping(tenantId(), mappingId);
    }

    @Override
    public List<com.ses.dto.compliance.ComplianceApprovalEventOptionDto> listApprovalEvents(Long mappingId) {
        Long mappingCount = versionMapper.selectCount(
                new LambdaQueryWrapper<com.ses.entity.ComplianceMappingVersion>()
                        .eq(com.ses.entity.ComplianceMappingVersion::getId, mappingId)
                        .eq(com.ses.entity.ComplianceMappingVersion::getTenantId, tenantId()));
        if (mappingCount == null || mappingCount == 0) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        return complianceApprovalEventMapper.selectByMapping(tenantId(), mappingId, "APPROVE").stream()
                .map(com.ses.dto.compliance.ComplianceApprovalEventOptionDto::fromEntity)
                .toList();
    }

    /**
     * イベント履歴（#1085）。記録は各event表に揃っているのに画面が外部レビューと
     * 確認しか読んでいなかったため、凍結・採用・内部承認・有効化が説明できなかった。
     * 全種別を1つの時系列へまとめ、人と対象者は表示名で返す。
     * 担当割当はmappingに直接紐付かないため、このmappingの内部承認が参照した
     * 割当だけを出す（無関係な割当を混ぜない）。
     */
    @Override
    public List<com.ses.dto.compliance.ComplianceMappingHistoryEventDto> listMappingHistory(Long mappingId) {
        Long mappingCount = versionMapper.selectCount(
                new LambdaQueryWrapper<com.ses.entity.ComplianceMappingVersion>()
                        .eq(com.ses.entity.ComplianceMappingVersion::getId, mappingId)
                        .eq(com.ses.entity.ComplianceMappingVersion::getTenantId, tenantId()));
        if (mappingCount == null || mappingCount == 0) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        String tenantId = tenantId();
        List<com.ses.dto.compliance.ComplianceMappingHistoryEventDto> events =
                new java.util.ArrayList<>();

        // 状態変更（凍結・有効化・旧バージョン化など）
        if (statusEventMapper != null) {
            for (com.ses.entity.ComplianceMappingStatusEvent event
                    : statusEventMapper.selectByMapping(tenantId, mappingId)) {
                events.add(new com.ses.dto.compliance.ComplianceMappingHistoryEventDto(
                        "status", event.getAfterStatus(), event.getOccurredAt(),
                        event.getActorDisplayNameSnapshot(),
                        joinDetail(event.getBeforeStatus(), event.getAfterStatus())));
            }
        }

        // 内部承認（承認・却下・取消の全操作）
        List<com.ses.entity.ComplianceMappingApprovalEvent> approvals =
                new java.util.ArrayList<>();
        for (String action : List.of("APPROVE", "REJECT", "REVOKE")) {
            approvals.addAll(complianceApprovalEventMapper.selectByMapping(tenantId, mappingId, action));
        }
        java.util.Set<Long> assignmentIds = new java.util.HashSet<>();
        for (com.ses.entity.ComplianceMappingApprovalEvent event : approvals) {
            if (event.getAssignmentId() != null) {
                assignmentIds.add(event.getAssignmentId());
            }
            events.add(new com.ses.dto.compliance.ComplianceMappingHistoryEventDto(
                    "approval", event.getAction(), event.getOccurredAt(),
                    event.getActorDisplayNameSnapshot(), null));
        }

        // 担当割当（内部承認が参照した割当の開始・終了）
        if (!assignmentIds.isEmpty() && assignmentMapper != null) {
            List<ComplianceResponsibleAssignment> assignments = assignmentMapper.selectBatchIds(assignmentIds)
                    .stream().filter(a -> tenantId.equals(a.getTenantId())).toList();
            java.util.Map<Long, String> userNames = userNames(assignments.stream()
                    .flatMap(a -> java.util.stream.Stream.of(a.getUserId(), a.getAssignedBy(), a.getEndedBy()))
                    .collect(java.util.stream.Collectors.toSet()));
            java.util.Map<Long, String> workplaceNames = workplaceNames(assignments.stream()
                    .map(ComplianceResponsibleAssignment::getWorkplaceId)
                    .collect(java.util.stream.Collectors.toSet()));
            for (ComplianceResponsibleAssignment assignment : assignments) {
                String detail = joinDetail(workplaceNames.get(assignment.getWorkplaceId()),
                        userNames.get(assignment.getUserId()));
                events.add(new com.ses.dto.compliance.ComplianceMappingHistoryEventDto(
                        "assignment", "ASSIGNED", assignment.getEffectiveFrom(),
                        userNames.get(assignment.getAssignedBy()), detail));
                if (assignment.getEffectiveTo() != null) {
                    events.add(new com.ses.dto.compliance.ComplianceMappingHistoryEventDto(
                            "assignment", "ENDED", assignment.getEffectiveTo(),
                            userNames.get(assignment.getEndedBy()), detail));
                }
            }
        }

        // 外部確認
        for (com.ses.entity.ComplianceExternalReviewEvent event : listExternalReviews(mappingId)) {
            events.add(new com.ses.dto.compliance.ComplianceMappingHistoryEventDto(
                    "externalReview", event.getAction(),
                    event.getReviewedAt() != null ? event.getReviewedAt() : event.getRecordedAt(),
                    event.getReviewerNameSnapshot(),
                    joinDetail(event.getReviewerTypeNameSnapshot() != null
                                    ? event.getReviewerTypeNameSnapshot()
                                    : event.getReviewerTypeCodeSnapshot(),
                            event.getOrganizationSnapshot())));
        }

        // 本人・資格・作成者確認（対象者・確認者は表示名で）
        List<com.ses.entity.ComplianceExternalReviewerVerificationEvent> verifications =
                listVerificationsByMapping(mappingId);
        java.util.Map<Long, String> checkerNames = userNames(verifications.stream()
                .map(com.ses.entity.ComplianceExternalReviewerVerificationEvent::getCheckedBy)
                .collect(java.util.stream.Collectors.toSet()));
        java.util.Map<Long, String> subjectNames = subjectNames(verifications.stream()
                .map(com.ses.entity.ComplianceExternalReviewerVerificationEvent::getReviewerSubjectId)
                .collect(java.util.stream.Collectors.toSet()));
        for (com.ses.entity.ComplianceExternalReviewerVerificationEvent event : verifications) {
            events.add(new com.ses.dto.compliance.ComplianceMappingHistoryEventDto(
                    "verification", event.getResult(), event.getCheckedAt(),
                    checkerNames.get(event.getCheckedBy()),
                    joinDetail(event.getVerificationKind(),
                            subjectNames.get(event.getReviewerSubjectId()),
                            event.getAuthoritySourceName())));
        }

        // 外部確認の採用
        List<com.ses.entity.ComplianceExternalReviewAdoptionEvent> adoptions =
                complianceAdoptionEventMapper == null ? List.of()
                        : complianceAdoptionEventMapper.selectByMapping(tenantId, mappingId);
        java.util.Map<Long, String> adopterNames = userNames(adoptions.stream()
                .map(com.ses.entity.ComplianceExternalReviewAdoptionEvent::getAdoptedBy)
                .collect(java.util.stream.Collectors.toSet()));
        for (com.ses.entity.ComplianceExternalReviewAdoptionEvent event : adoptions) {
            events.add(new com.ses.dto.compliance.ComplianceMappingHistoryEventDto(
                    "adoption", event.getAction(), event.getAdoptedAt(),
                    adopterNames.get(event.getAdoptedBy()), null));
        }

        events.sort(java.util.Comparator
                .comparing(com.ses.dto.compliance.ComplianceMappingHistoryEventDto::occurredAt,
                        java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder()))
                .thenComparing(com.ses.dto.compliance.ComplianceMappingHistoryEventDto::category));
        return events;
    }

    private static String joinDetail(String... parts) {
        List<String> present = java.util.Arrays.stream(parts)
                .filter(part -> part != null && !part.isBlank()).toList();
        return present.isEmpty() ? null : String.join(" / ", present);
    }

    /** 利用者ID→表示名（自tenantのみ。解決できないIDは含めない）。 */
    private java.util.Map<Long, String> userNames(java.util.Set<Long> userIds) {
        java.util.Set<Long> ids = userIds.stream()
                .filter(java.util.Objects::nonNull).collect(java.util.stream.Collectors.toSet());
        if (ids.isEmpty() || sysUserMapper == null) {
            return java.util.Map.of();
        }
        return sysUserMapper.selectBatchIds(ids).stream()
                .filter(u -> tenantId().equals(u.getTenantId()))
                .filter(u -> u.getRealName() != null || u.getUsername() != null)
                .collect(java.util.stream.Collectors.toMap(
                        com.ses.entity.SysUser::getId,
                        u -> u.getRealName() != null ? u.getRealName() : u.getUsername(),
                        (a, b) -> a));
    }

    private java.util.Map<Long, String> workplaceNames(java.util.Set<Long> workplaceIds) {
        java.util.Set<Long> ids = workplaceIds.stream()
                .filter(java.util.Objects::nonNull).collect(java.util.stream.Collectors.toSet());
        if (ids.isEmpty() || workplaceMapper == null) {
            return java.util.Map.of();
        }
        return workplaceMapper.selectBatchIds(ids).stream()
                .filter(w -> tenantId().equals(w.getTenantId()) && w.getName() != null)
                .collect(java.util.stream.Collectors.toMap(
                        com.ses.entity.Workplace::getId, com.ses.entity.Workplace::getName,
                        (a, b) -> a));
    }

    private java.util.Map<Long, String> subjectNames(java.util.Set<Long> subjectIds) {
        java.util.Set<Long> ids = subjectIds.stream()
                .filter(java.util.Objects::nonNull).collect(java.util.stream.Collectors.toSet());
        if (ids.isEmpty() || reviewerSubjectMapper == null) {
            return java.util.Map.of();
        }
        return reviewerSubjectMapper.selectBatchIds(ids).stream()
                .filter(s -> tenantId().equals(s.getTenantId()) && s.getDisplayName() != null)
                .collect(java.util.stream.Collectors.toMap(
                        com.ses.entity.ComplianceExternalReviewerSubject::getId,
                        com.ses.entity.ComplianceExternalReviewerSubject::getDisplayName,
                        (a, b) -> a));
    }

    @Override
    public List<com.ses.entity.ComplianceExternalReviewerSubject> listSubjects() {
        return reviewerSubjectMapper.selectList(new LambdaQueryWrapper<com.ses.entity.ComplianceExternalReviewerSubject>()
                .eq(com.ses.entity.ComplianceExternalReviewerSubject::getTenantId, tenantId())
                .orderByAsc(com.ses.entity.ComplianceExternalReviewerSubject::getId));
    }

    @Override
    public List<com.ses.entity.ComplianceExternalReviewerVerificationEvent> listVerificationsByMapping(Long mappingId) {
        if (mappingId == null) {
            return List.of();
        }
        // mappingに属するSUBMITTED review event配下のverification eventを結合で取得する
        List<com.ses.entity.ComplianceExternalReviewEvent> reviews =
                externalReviewEventMapper.selectByMapping(tenantId(), mappingId);
        if (reviews.isEmpty()) {
            return List.of();
        }
        java.util.List<com.ses.entity.ComplianceExternalReviewerVerificationEvent> result = new java.util.ArrayList<>();
        for (com.ses.entity.ComplianceExternalReviewEvent review : reviews) {
            result.addAll(verificationEventMapper.selectBySubmittedReview(tenantId(), review.getId()));
        }
        result.sort(java.util.Comparator.comparing(com.ses.entity.ComplianceExternalReviewerVerificationEvent::getCreatedAt));
        return result;
    }

    // ===== R23-P1-01 §3.8/§8 dynamic policy（V102_3・P0-3） =====

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ComplianceExternalReviewerType updateReviewerTypeDynamic(Long typeId, Integer qualificationVerificationRequired,
                                                                    Integer activeStatusVerificationRequired,
                                                                    Long verificationSourceId, Long verificationMethodId,
                                                                    Integer maxAgeDays, java.time.LocalDate effectiveFrom,
                                                                    java.time.LocalDate effectiveTo) {
        ComplianceExternalReviewerType type = reviewerTypeMapper.selectById(typeId);
        if (type == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        // §8: flagsは管理者の明示選択（true/false）を必須。NULL=UNCONFIGUREDはAPI経由では設定不可。
        if (qualificationVerificationRequired == null || activeStatusVerificationRequired == null) {
            throw BusinessException.of(400, "compliance.gate.requiredFlagsMissing");
        }
        if ((qualificationVerificationRequired != 0 && qualificationVerificationRequired != 1)
                || (activeStatusVerificationRequired != 0 && activeStatusVerificationRequired != 1)) {
            throw BusinessException.of(400, "compliance.gate.invalidReviewerType");
        }
        if (verificationSourceId != null && verificationSourceMapper.selectById(verificationSourceId) == null) {
            throw BusinessException.of(400, "compliance.gate.sourceNotFound");
        }
        if (verificationMethodId != null && verificationMethodMapper.selectById(verificationMethodId) == null) {
            throw BusinessException.of(400, "compliance.gate.methodNotFound");
        }
        if (maxAgeDays != null && maxAgeDays < 1) {
            throw BusinessException.of(400, "compliance.gate.invalidMaxAge");
        }
        if (effectiveFrom != null && effectiveTo != null && effectiveFrom.isAfter(effectiveTo)) {
            throw BusinessException.of(400, "compliance.gate.invalidEffectivePeriod");
        }
        type.setQualificationVerificationRequired(qualificationVerificationRequired);
        type.setActiveStatusVerificationRequired(activeStatusVerificationRequired);
        type.setVerificationSourceId(verificationSourceId);
        type.setVerificationMethodId(verificationMethodId);
        type.setMaxAgeDays(maxAgeDays);
        type.setEffectiveFrom(effectiveFrom);
        type.setEffectiveTo(effectiveTo);
        type.setUpdatedBy(SecurityUtils.currentUserId());
        int rows = reviewerTypeMapper.updateById(type);
        if (rows == 0) {
            throw BusinessException.of(409, "contract.compliance.versionConflict");
        }
        return type;
    }

    @Override
    public List<com.ses.entity.ComplianceVerificationSource> listVerificationSources() {
        return verificationSourceMapper.selectList(new LambdaQueryWrapper<com.ses.entity.ComplianceVerificationSource>()
                .eq(com.ses.entity.ComplianceVerificationSource::getTenantId, tenantId())
                .orderByAsc(com.ses.entity.ComplianceVerificationSource::getSortOrder));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public com.ses.entity.ComplianceVerificationSource createVerificationSource(
            String sourceCode, String sourceName, String officialUrl, boolean enabled,
            java.time.LocalDate effectiveFrom, java.time.LocalDate effectiveTo) {
        if (!StringUtils.hasText(sourceCode) || !StringUtils.hasText(sourceName)) {
            throw BusinessException.of(400, "compliance.gate.invalidSource");
        }
        Long existing = verificationSourceMapper.selectCount(new LambdaQueryWrapper<com.ses.entity.ComplianceVerificationSource>()
                .eq(com.ses.entity.ComplianceVerificationSource::getTenantId, tenantId())
                .eq(com.ses.entity.ComplianceVerificationSource::getSourceCode, sourceCode));
        if (existing != null && existing > 0) {
            throw BusinessException.of(400, "compliance.gate.duplicateSource");
        }
        com.ses.entity.ComplianceVerificationSource source = new com.ses.entity.ComplianceVerificationSource();
        source.setTenantId(tenantId());
        source.setSourceCode(sourceCode);
        source.setSourceName(sourceName);
        source.setOfficialUrl(officialUrl);
        source.setEnabled(enabled ? 1 : 0);
        source.setEffectiveFrom(effectiveFrom);
        source.setEffectiveTo(effectiveTo);
        source.setSortOrder(0);
        source.setCreatedBy(SecurityUtils.currentUserId());
        verificationSourceMapper.insert(source);
        return source;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public com.ses.entity.ComplianceVerificationSource updateVerificationSource(
            Long sourceId, String sourceName, String officialUrl, boolean enabled,
            java.time.LocalDate effectiveFrom, java.time.LocalDate effectiveTo) {
        com.ses.entity.ComplianceVerificationSource source = verificationSourceMapper.selectById(sourceId);
        if (source == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        if (!StringUtils.hasText(sourceName)) {
            throw BusinessException.of(400, "compliance.gate.invalidSource");
        }
        source.setSourceName(sourceName);
        source.setOfficialUrl(officialUrl);
        source.setEnabled(enabled ? 1 : 0);
        source.setEffectiveFrom(effectiveFrom);
        source.setEffectiveTo(effectiveTo);
        source.setUpdatedBy(SecurityUtils.currentUserId());
        int rows = verificationSourceMapper.updateById(source);
        if (rows == 0) {
            throw BusinessException.of(409, "contract.compliance.versionConflict");
        }
        return source;
    }

    @Override
    public List<com.ses.entity.ComplianceVerificationMethod> listVerificationMethods() {
        return verificationMethodMapper.selectList(new LambdaQueryWrapper<com.ses.entity.ComplianceVerificationMethod>()
                .eq(com.ses.entity.ComplianceVerificationMethod::getTenantId, tenantId())
                .orderByAsc(com.ses.entity.ComplianceVerificationMethod::getSortOrder));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public com.ses.entity.ComplianceVerificationMethod createVerificationMethod(
            String methodCode, String methodName, String description, boolean enabled,
            java.time.LocalDate effectiveFrom, java.time.LocalDate effectiveTo) {
        if (!StringUtils.hasText(methodCode) || !StringUtils.hasText(methodName)) {
            throw BusinessException.of(400, "compliance.gate.invalidMethod");
        }
        Long existing = verificationMethodMapper.selectCount(new LambdaQueryWrapper<com.ses.entity.ComplianceVerificationMethod>()
                .eq(com.ses.entity.ComplianceVerificationMethod::getTenantId, tenantId())
                .eq(com.ses.entity.ComplianceVerificationMethod::getMethodCode, methodCode));
        if (existing != null && existing > 0) {
            throw BusinessException.of(400, "compliance.gate.duplicateMethod");
        }
        com.ses.entity.ComplianceVerificationMethod method = new com.ses.entity.ComplianceVerificationMethod();
        method.setTenantId(tenantId());
        method.setMethodCode(methodCode);
        method.setMethodName(methodName);
        method.setDescription(description);
        method.setEnabled(enabled ? 1 : 0);
        method.setEffectiveFrom(effectiveFrom);
        method.setEffectiveTo(effectiveTo);
        method.setSortOrder(0);
        method.setCreatedBy(SecurityUtils.currentUserId());
        verificationMethodMapper.insert(method);
        return method;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public com.ses.entity.ComplianceVerificationMethod updateVerificationMethod(
            Long methodId, String methodName, String description, boolean enabled,
            java.time.LocalDate effectiveFrom, java.time.LocalDate effectiveTo) {
        com.ses.entity.ComplianceVerificationMethod method = verificationMethodMapper.selectById(methodId);
        if (method == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        if (!StringUtils.hasText(methodName)) {
            throw BusinessException.of(400, "compliance.gate.invalidMethod");
        }
        method.setMethodName(methodName);
        method.setDescription(description);
        method.setEnabled(enabled ? 1 : 0);
        method.setEffectiveFrom(effectiveFrom);
        method.setEffectiveTo(effectiveTo);
        method.setUpdatedBy(SecurityUtils.currentUserId());
        int rows = verificationMethodMapper.updateById(method);
        if (rows == 0) {
            throw BusinessException.of(409, "contract.compliance.versionConflict");
        }
        return method;
    }

    // ===== R23-P1-01 §9 subject create path（P0-4） =====

    @Override
    @Transactional(rollbackFor = Exception.class)
    public com.ses.entity.ComplianceExternalReviewerSubject createSubject(String subjectCode, String displayName,
                                                                          String organizationName) {
        if (!StringUtils.hasText(subjectCode) || !StringUtils.hasText(displayName)) {
            throw BusinessException.of(400, "compliance.gate.invalidSubject");
        }
        Long existing = reviewerSubjectMapper.selectCount(new LambdaQueryWrapper<com.ses.entity.ComplianceExternalReviewerSubject>()
                .eq(com.ses.entity.ComplianceExternalReviewerSubject::getTenantId, tenantId())
                .eq(com.ses.entity.ComplianceExternalReviewerSubject::getSubjectCode, subjectCode));
        if (existing != null && existing > 0) {
            throw BusinessException.of(400, "compliance.gate.duplicateSubject");
        }
        com.ses.entity.ComplianceExternalReviewerSubject subject = new com.ses.entity.ComplianceExternalReviewerSubject();
        subject.setTenantId(tenantId());
        subject.setSubjectCode(subjectCode);
        subject.setDisplayName(displayName);
        subject.setOrganizationName(organizationName);
        subject.setFingerprintKeyVersion(
                fingerprintKeyProvider.getCurrentKeyVersion(tenantId()));
        subject.setPersonFingerprintSnapshot(
                fingerprintService.personFingerprint(tenantId(), subject));
        subject.setCreatedBy(SecurityUtils.currentUserId());
        reviewerSubjectMapper.insert(subject);
        return subject;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public com.ses.entity.ComplianceReviewerQualification addQualification(
            Long reviewerSubjectId, Long reviewerTypeId, String registrationIdentifierMaskedSnapshot,
            String registrationIdentifierLabel) {
        if (reviewerSubjectId == null || reviewerTypeId == null) {
            throw BusinessException.of(400, "compliance.gate.invalidQualification");
        }
        if (reviewerSubjectMapper.selectById(reviewerSubjectId) == null) {
            throw BusinessException.of(400, "compliance.gate.reviewerSubjectNotFound");
        }
        if (reviewerTypeMapper.selectById(reviewerTypeId) == null) {
            throw BusinessException.of(400, "compliance.gate.invalidReviewerType");
        }
        Long existing = qualificationMapper.selectCount(new LambdaQueryWrapper<com.ses.entity.ComplianceReviewerQualification>()
                .eq(com.ses.entity.ComplianceReviewerQualification::getTenantId, tenantId())
                .eq(com.ses.entity.ComplianceReviewerQualification::getReviewerSubjectId, reviewerSubjectId)
                .eq(com.ses.entity.ComplianceReviewerQualification::getReviewerTypeId, reviewerTypeId));
        if (existing != null && existing > 0) {
            throw BusinessException.of(400, "compliance.gate.duplicateQualification");
        }
        com.ses.entity.ComplianceReviewerQualification qualification =
                new com.ses.entity.ComplianceReviewerQualification();
        qualification.setTenantId(tenantId());
        qualification.setReviewerSubjectId(reviewerSubjectId);
        qualification.setReviewerTypeId(reviewerTypeId);
        qualification.setRegistrationIdentifierMaskedSnapshot(registrationIdentifierMaskedSnapshot);
        qualification.setRegistrationIdentifierLabel(registrationIdentifierLabel);
        qualification.setEnabled(1);
        qualification.setCreatedBy(SecurityUtils.currentUserId());
        qualificationMapper.insert(qualification);
        return qualification;
    }

    @Override
    public List<com.ses.entity.ComplianceReviewerQualification> listQualifications(Long reviewerSubjectId) {
        return qualificationMapper.selectList(new LambdaQueryWrapper<com.ses.entity.ComplianceReviewerQualification>()
                .eq(com.ses.entity.ComplianceReviewerQualification::getTenantId, tenantId())
                .eq(com.ses.entity.ComplianceReviewerQualification::getReviewerSubjectId, reviewerSubjectId)
                .orderByAsc(com.ses.entity.ComplianceReviewerQualification::getId));
    }

    @Override
    public List<com.ses.dto.compliance.ComplianceEvidencePickerDto> searchEvidence(String query) {
        // P0-5: evidence pickerはallow-list（document/version/title/originalName/SHA-256/scan/createdAt）。
        // CLEANのみを返す（PENDING/INFECTEDはfail-closed・§4-6）。
        // 健康の文書（HEALTH_*）は、健康情報の担当者でない管理者にも
        // ファイル名・登録日・SHA-256を見せない（#1439）。文書台帳の一覧と
        // 同じくSQLの母集団で除く（LIMITの後で除くと、健康の文書が多い時に
        // 正規の候補が押し出されるうえ、件数から存在が推測できる）。
        // 親文書が無い・他tenant・削除済み・種別が空の版も出さない。
        // 版のbusiness_keyが健康の形（HEALTH:...）のものも、親文書の種別が
        // 書き換わっていても出さない。
        LambdaQueryWrapper<com.ses.entity.DocumentVersion> wrapper =
                new LambdaQueryWrapper<com.ses.entity.DocumentVersion>()
                        .eq(com.ses.entity.DocumentVersion::getTenantId, tenantId())
                        .eq(com.ses.entity.DocumentVersion::getScanStatus, "CLEAN")
                        .eq(com.ses.entity.DocumentVersion::getDeletedFlag, 0)
                        .apply("EXISTS (SELECT 1 FROM t_document d"
                                        + " WHERE d.id = t_document_version.document_id"
                                        + " AND d.tenant_id = {0} AND d.deleted_flag = 0"
                                        + " AND d.document_type IS NOT NULL"
                                        + " AND d.document_type NOT LIKE 'HEALTH%')",
                                tenantId())
                        .and(w -> w.isNull(com.ses.entity.DocumentVersion::getBusinessKey)
                                .or().apply("business_key NOT LIKE 'HEALTH:%'"));
        if (StringUtils.hasText(query)) {
            wrapper.and(w -> w.like(com.ses.entity.DocumentVersion::getOriginalName,
                            LikeEscape.escape(query))
                    .or().like(com.ses.entity.DocumentVersion::getBusinessKey,
                            LikeEscape.escape(query)));
        }
        wrapper.orderByDesc(com.ses.entity.DocumentVersion::getCreatedAt)
                .last("LIMIT 50");
        java.util.List<com.ses.entity.DocumentVersion> versions =
                documentVersionMapper.selectList(wrapper);
        return versions.stream().map(v -> {
            com.ses.dto.compliance.ComplianceEvidencePickerDto dto =
                    new com.ses.dto.compliance.ComplianceEvidencePickerDto();
            dto.setDocumentId(v.getDocumentId());
            dto.setVersionId(v.getId());
            dto.setDocumentTitle(v.getOriginalName());
            dto.setOriginalName(v.getOriginalName());
            dto.setSha256(v.getSha256());
            dto.setScanStatus(v.getScanStatus());
            dto.setCreatedAt(v.getCreatedAt());
            return dto;
        }).toList();
    }

    @Override
    public com.ses.dto.compliance.ComplianceManifestDto buildManifest(Long mappingId) {
        com.ses.entity.ComplianceMappingVersion version = versionMapper.selectById(mappingId);
        if (version == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        com.ses.dto.compliance.ComplianceManifestDto dto = new com.ses.dto.compliance.ComplianceManifestDto();
        dto.setMappingId(version.getId());
        dto.setMappingVersion(version.getMappingVersion());
        dto.setMappingHash(version.getMappingHash());
        dto.setReviewPolicyHash(version.getReviewPolicyHash());
        dto.setStatus(version.getStatus());
        dto.setActiveSlot(version.getActiveSlot());
        dto.setFutureSlot(version.getFutureSlot());

        // sources
        List<com.ses.entity.ComplianceMappingSource> sources = complianceSourceMapper.selectList(
                new LambdaQueryWrapper<com.ses.entity.ComplianceMappingSource>()
                        .eq(com.ses.entity.ComplianceMappingSource::getMappingId, mappingId)
                        .orderByAsc(com.ses.entity.ComplianceMappingSource::getId));
        dto.setSources(sources.stream().map(s -> {
            com.ses.dto.compliance.ComplianceManifestDto.SourceEntry e =
                    new com.ses.dto.compliance.ComplianceManifestDto.SourceEntry();
            e.setSourceId(s.getId());
            e.setSourceCode(s.getSourceCode());
            e.setSourceUrl(s.getSourceUrl());
            e.setSourceVersion(s.getSourceVersion());
            return e;
        }).toList());

        // policy groups/types
        List<com.ses.entity.ComplianceMappingReviewRequirementGroup> groups =
                requirementGroupMapper.selectList(new LambdaQueryWrapper<com.ses.entity.ComplianceMappingReviewRequirementGroup>()
                        .eq(com.ses.entity.ComplianceMappingReviewRequirementGroup::getTenantId, tenantId())
                        .eq(com.ses.entity.ComplianceMappingReviewRequirementGroup::getMappingId, mappingId)
                        .orderByAsc(com.ses.entity.ComplianceMappingReviewRequirementGroup::getSortOrder));
        List<Long> groupIds = groups.stream().map(com.ses.entity.ComplianceMappingReviewRequirementGroup::getId).toList();
        List<com.ses.entity.ComplianceMappingReviewRequirementType> types = groupIds.isEmpty() ? List.of() :
                requirementTypeMapper.selectList(new LambdaQueryWrapper<com.ses.entity.ComplianceMappingReviewRequirementType>()
                        .eq(com.ses.entity.ComplianceMappingReviewRequirementType::getTenantId, tenantId())
                        .in(com.ses.entity.ComplianceMappingReviewRequirementType::getRequirementGroupId, groupIds));
        java.util.List<com.ses.dto.compliance.ComplianceManifestDto.PolicyEntry> policy = new java.util.ArrayList<>();
        for (com.ses.entity.ComplianceMappingReviewRequirementGroup g : groups) {
            for (com.ses.entity.ComplianceMappingReviewRequirementType t : types) {
                if (!g.getId().equals(t.getRequirementGroupId())) {
                    continue;
                }
                com.ses.dto.compliance.ComplianceManifestDto.PolicyEntry e =
                        new com.ses.dto.compliance.ComplianceManifestDto.PolicyEntry();
                e.setGroupId(g.getId());
                e.setGroupCode(g.getRequirementGroupCode());
                e.setRequirementTypeId(t.getId());
                e.setReviewerTypeCodeSnapshot(t.getReviewerTypeCodeSnapshot());
                e.setCredentialRequiredSnapshot(t.getCredentialRequiredSnapshot());
                e.setQualificationVerificationRequiredSnapshot(t.getQualificationVerificationRequiredSnapshot());
                e.setActiveStatusVerificationRequiredSnapshot(t.getActiveStatusVerificationRequiredSnapshot());
                policy.add(e);
            }
        }
        dto.setPolicy(policy);

        // approvals
        dto.setApprovals(complianceApprovalEventMapper.selectByMapping(tenantId(), mappingId, "APPROVE")
                .stream().map(a -> {
            com.ses.dto.compliance.ComplianceManifestDto.ApprovalEntry e =
                    new com.ses.dto.compliance.ComplianceManifestDto.ApprovalEntry();
            e.setEventId(a.getId());
            e.setActorId(a.getActorId());
            e.setAction(a.getAction());
            e.setMappingHash(a.getMappingHash());
            e.setReviewPolicyHash(a.getReviewPolicyHash());
            e.setEvidenceDocumentVersionId(a.getEvidenceDocumentVersionId());
            e.setEvidenceDocumentHash(a.getEvidenceDocumentHash());
            e.setEvidenceScanStatus(a.getEvidenceScanStatus());
            return e;
        }).toList());

        // external reviews（SUBMITTED）・verification・adoption
        List<com.ses.entity.ComplianceExternalReviewEvent> reviews =
                externalReviewEventMapper.selectByMapping(tenantId(), mappingId);
        dto.setExternalReviews(reviews.stream().map(r -> {
            com.ses.dto.compliance.ComplianceManifestDto.ExternalReviewEntry e =
                    new com.ses.dto.compliance.ComplianceManifestDto.ExternalReviewEntry();
            e.setEventId(r.getId());
            e.setReviewChainId(r.getReviewChainId());
            e.setReviewerTypeCodeSnapshot(r.getReviewerTypeCodeSnapshot());
            e.setReviewerNameSnapshot(r.getReviewerNameSnapshot());
            e.setOrganizationSnapshot(r.getOrganizationSnapshot());
            e.setAction(r.getAction());
            e.setEvidenceDocumentId(r.getEvidenceDocumentId());
            return e;
        }).toList());

        java.util.List<com.ses.dto.compliance.ComplianceManifestDto.VerificationEntry> verifications =
                new java.util.ArrayList<>();
        java.util.List<com.ses.dto.compliance.ComplianceManifestDto.AdoptionEntry> adoptions =
                new java.util.ArrayList<>();
        for (com.ses.entity.ComplianceExternalReviewEvent r : reviews) {
            for (com.ses.entity.ComplianceExternalReviewerVerificationEvent v :
                    verificationEventMapper.selectBySubmittedReview(tenantId(), r.getId())) {
                com.ses.dto.compliance.ComplianceManifestDto.VerificationEntry e =
                        new com.ses.dto.compliance.ComplianceManifestDto.VerificationEntry();
                e.setEventId(v.getId());
                e.setVerificationKind(v.getVerificationKind());
                e.setResult(v.getResult());
                e.setReviewerSubjectId(v.getReviewerSubjectId());
                e.setReviewerTypeCodeSnapshot(v.getReviewerTypeCodeSnapshot());
                e.setFingerprintKeyVersion(v.getFingerprintKeyVersion());
                e.setEvidenceDocumentVersionId(v.getEvidenceDocumentVersionId());
                e.setEvidenceDocumentHash(v.getEvidenceDocumentHash());
                e.setReviewPolicyHash(v.getReviewPolicyHash());
                e.setMappingHash(v.getMappingHash());
                e.setExternalReviewChainId(v.getExternalReviewChainId());
                verifications.add(e);
            }
            for (com.ses.entity.ComplianceExternalReviewAdoptionEvent a :
                    complianceAdoptionEventMapper.selectChainBySubmittedReview(tenantId(), r.getId())) {
                com.ses.dto.compliance.ComplianceManifestDto.AdoptionEntry e =
                        new com.ses.dto.compliance.ComplianceManifestDto.AdoptionEntry();
                e.setEventId(a.getId());
                e.setAction(a.getAction());
                e.setReviewChainId(a.getReviewChainId());
                e.setIdentityVerificationEventId(a.getIdentityVerificationEventId());
                e.setQualificationVerificationEventId(a.getQualificationVerificationEventId());
                e.setActiveStatusVerificationEventId(a.getActiveStatusVerificationEventId());
                e.setAuthorshipVerificationEventId(a.getAuthorshipVerificationEventId());
                e.setMappingHash(a.getMappingHash());
                e.setReviewPolicyHash(a.getReviewPolicyHash());
                e.setEvidenceDocumentVersionId(a.getEvidenceDocumentVersionId());
                e.setEvidenceDocumentHash(a.getEvidenceDocumentHash());
                e.setAdoptedAt(a.getAdoptedAt());
                adoptions.add(e);
            }
        }
        dto.setVerifications(verifications);
        dto.setAdoptions(adoptions);
        return dto;
    }

    private String sha256Hex(String text) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(64);
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
