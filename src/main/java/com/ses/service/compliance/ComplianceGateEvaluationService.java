package com.ses.service.compliance;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.entity.ComplianceMappingReviewRequirementGroup;
import com.ses.entity.ComplianceMappingReviewRequirementType;
import com.ses.common.exception.BusinessException;
import com.ses.entity.ComplianceExternalReviewAdoptionEvent;
import com.ses.entity.ComplianceExternalReviewerVerificationEvent;
import com.ses.entity.ComplianceMappingVersion;
import com.ses.mapper.ComplianceExternalReviewAdoptionEventMapper;
import com.ses.mapper.ComplianceExternalReviewerVerificationEventMapper;
import com.ses.mapper.ComplianceMappingVersionMapper;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * R23-P1-01 §4-8/9/10: ACTIVE・future promote・formal generateで共通のgate評価service。
 *
 * <p>gate採用条件（§3.2 K3固定）:
 * <ol>
 *   <li>exact APPROVED adoption event（reducer正本=adopted_at, id）</li>
 *   <li>adoptionがREVOKEDされていない</li>
 *   <li>adoptionが参照する必要verification event（当該frozen policyが要求するverification set）がVERIFIED</li>
 *   <li>verificationがREVOKEDされていない</li>
 *   <li>verificationがasOf時点で有効（checked_at &lt;= asOf・valid_until/max_age考慮・§3.7）</li>
 *   <li>mapping/policy/evidence snapshotが完全一致</li>
 * </ol>
 *
 * <p>旧ComplianceExternalReviewEvaluator（self-declared hash・latest evidence・旧APPROVED直接採用）は
 * 本serviceのgate正本から除外される（§4-8）。distinct reviewer判定はreviewer_subject_idで行う（§G2-VERIFY-13）。
 */
@Component
public class ComplianceGateEvaluationService {

    private final ComplianceExternalReviewAdoptionEventMapper adoptionEventMapper;
    private final ComplianceExternalReviewerVerificationEventMapper verificationEventMapper;
    private final ComplianceMappingVersionMapper versionMapper;
    private final com.ses.mapper.ComplianceExternalReviewEventMapper reviewEventMapper;
    private final com.ses.mapper.ComplianceMappingReviewRequirementGroupMapper requirementGroupMapper;
    private final com.ses.mapper.ComplianceMappingReviewRequirementTypeMapper requirementTypeMapper;

    public ComplianceGateEvaluationService(
            ComplianceExternalReviewAdoptionEventMapper adoptionEventMapper,
            ComplianceExternalReviewerVerificationEventMapper verificationEventMapper,
            ComplianceMappingVersionMapper versionMapper,
            com.ses.mapper.ComplianceExternalReviewEventMapper reviewEventMapper,
            com.ses.mapper.ComplianceMappingReviewRequirementGroupMapper requirementGroupMapper,
            com.ses.mapper.ComplianceMappingReviewRequirementTypeMapper requirementTypeMapper) {
        this.adoptionEventMapper = adoptionEventMapper;
        this.verificationEventMapper = verificationEventMapper;
        this.versionMapper = versionMapper;
        this.reviewEventMapper = reviewEventMapper;
        this.requirementGroupMapper = requirementGroupMapper;
        this.requirementTypeMapper = requirementTypeMapper;
    }

    /**
     * 審査ポリシー全体の評価（ACTIVE化・promote・本番用の帳票の生成で共用。requirements R7-2）。
     * 全てのグループについて、有効な採用の確認対象者（reviewer_subject_id）を重複なく数え、最小人数以上を求める。
     *
     * @return 有効な採用（採用した順）
     */
    public List<ComplianceExternalReviewAdoptionEvent> evaluatePolicy(
            String tenantId, ComplianceMappingVersion version, LocalDate asOf) {
        List<ComplianceMappingReviewRequirementGroup> groups = requirementGroupMapper.selectList(
                new LambdaQueryWrapper<ComplianceMappingReviewRequirementGroup>()
                        .eq(ComplianceMappingReviewRequirementGroup::getTenantId, tenantId)
                        .eq(ComplianceMappingReviewRequirementGroup::getMappingId, version.getId())
                        .orderByAsc(ComplianceMappingReviewRequirementGroup::getRequirementGroupCode));
        if (groups.isEmpty()) {
            throw BusinessException.of(400, "compliance.gate.policyInvalid");
        }
        Map<String, ComplianceExternalReviewAdoptionEvent> chains = new LinkedHashMap<>();
        for (ComplianceExternalReviewAdoptionEvent event : adoptionEventMapper.selectByMapping(tenantId, version.getId())) {
            chains.putIfAbsent(event.getReviewChainId(), event);
        }
        if (chains.isEmpty()) {
            throw BusinessException.of(400, "compliance.gate.externalReviewIncomplete");
        }
        Map<Long, Set<Long>> subjectsByGroup = new HashMap<>();
        Map<Long, BusinessException> failureByGroup = new HashMap<>();
        List<ComplianceExternalReviewAdoptionEvent> adopted = new ArrayList<>();
        for (ComplianceExternalReviewAdoptionEvent event : chains.values()) {
            com.ses.entity.ComplianceExternalReviewEvent submitted =
                    reviewEventMapper.selectByTenantAndId(tenantId, event.getSubmittedReviewEventId());
            if (submitted == null || !isTypeInGroup(tenantId, submitted)) {
                continue;
            }
            Long groupId = submitted.getRequirementGroupId();
            ComplianceExternalReviewerVerificationEvent authorship =
                    verificationEventMapper.selectByTenantAndId(tenantId, event.getAuthorshipVerificationEventId());
            boolean credentialRequired = authorship != null
                    && isCredentialRequired(tenantId, authorship.getReviewerTypeId());
            try {
                adopted.add(adopt(tenantId, event.getReviewChainId(), version, asOf,
                        credentialRequired, credentialRequired));
                subjectsByGroup.computeIfAbsent(groupId, key -> new HashSet<>())
                        .add(authorship.getReviewerSubjectId());
            } catch (BusinessException e) {
                // 取消・期限切れの採用は数えない。人数が足りない時だけ、その理由を返す
                failureByGroup.putIfAbsent(groupId, e);
            }
        }
        for (ComplianceMappingReviewRequirementGroup group : groups) {
            int required = group.getMinimumDistinctReviewers() == null ? 1 : group.getMinimumDistinctReviewers();
            if (subjectsByGroup.getOrDefault(group.getId(), Set.of()).size() < Math.max(1, required)) {
                // 自由入力のグループ名は共通のエラー処理が伏せるため、「審査ポリシー」の表示順の番号で示す
                BusinessException failure = failureByGroup.get(group.getId());
                throw failure != null ? failure : BusinessException.of(400,
                        "compliance.gate.groupReviewersShort", groups.indexOf(group) + 1, Math.max(1, required));
            }
        }
        return adopted;
    }

    private boolean isTypeInGroup(String tenantId, com.ses.entity.ComplianceExternalReviewEvent submitted) {
        return requirementTypeMapper.selectCount(new LambdaQueryWrapper<ComplianceMappingReviewRequirementType>()
                .eq(ComplianceMappingReviewRequirementType::getTenantId, tenantId)
                .eq(ComplianceMappingReviewRequirementType::getRequirementGroupId, submitted.getRequirementGroupId())
                .eq(ComplianceMappingReviewRequirementType::getReviewerTypeId, submitted.getReviewerTypeId())) > 0;
    }

    /** 資格の確認が必要な種別は、資格有効性と業務状態の確認も必須とする（§G2-VERIFY-14・§8）。 */
    private boolean isCredentialRequired(String tenantId, Long reviewerTypeId) {
        return requirementTypeMapper.selectCount(new LambdaQueryWrapper<ComplianceMappingReviewRequirementType>()
                .eq(ComplianceMappingReviewRequirementType::getTenantId, tenantId)
                .eq(ComplianceMappingReviewRequirementType::getReviewerTypeId, reviewerTypeId)
                .eq(ComplianceMappingReviewRequirementType::getCredentialRequiredSnapshot, 1)) > 0;
    }

    /**
     * 指定review_chain_idのAPPROVED adoptionをgate採用する。
     *
     * @return 採用されたAPPROVED adoption event
     * @throws BusinessException 採用条件を満たさない場合
     */
    public ComplianceExternalReviewAdoptionEvent adopt(String tenantId, String reviewChainId,
                                                       ComplianceMappingVersion version, LocalDate asOf,
                                                       boolean qualificationRequired, boolean activeStatusRequired) {
        if (reviewChainId == null || version == null || asOf == null) {
            throw BusinessException.of(400, "compliance.gate.invalidGateEvaluation");
        }
        List<ComplianceExternalReviewAdoptionEvent> chain =
                adoptionEventMapper.selectChain(tenantId, reviewChainId);
        if (chain.isEmpty()) {
            throw BusinessException.of(400, "compliance.gate.externalReviewIncomplete");
        }
        // reducer: adopted_at, id順の最新action
        ComplianceExternalReviewAdoptionEvent latest = chain.get(chain.size() - 1);
        if (!"APPROVED".equals(latest.getAction())) {
            throw BusinessException.of(400, "compliance.gate.externalReviewIncomplete");
        }
        // mapping/policy snapshot一致（§G2-VERIFY-12・§3.6: review_policy_version正本=mapping_version）
        if (!version.getMappingVersion().equals(latest.getMappingVersion())
                || !version.getMappingHash().equals(latest.getMappingHash())
                || !version.getMappingVersion().equals(latest.getReviewPolicyVersion())
                || !version.getReviewPolicyHash().equals(latest.getReviewPolicyHash())) {
            throw BusinessException.of(400, "compliance.gate.mappingHashMismatch");
        }
        // 必要verification（当該frozen policyが要求するset）の検証
        verifyRequired("IDENTITY", latest.getIdentityVerificationEventId(), tenantId, asOf);
        verifyRequired("REVIEW_AUTHORSHIP", latest.getAuthorshipVerificationEventId(), tenantId, asOf);
        if (qualificationRequired) {
            verifyRequired("QUALIFICATION", latest.getQualificationVerificationEventId(), tenantId, asOf);
        }
        if (activeStatusRequired) {
            verifyRequired("ACTIVE_STATUS", latest.getActiveStatusVerificationEventId(), tenantId, asOf);
        }
        return latest;
    }

    /**
     * 必要verification（当該frozen policyが要求するset）の検証。adoption record serviceからも再利用する。
     * 同一tenant・同一kind・VERIFIED・REVOKEDされていない（§4-12）・asOf時点で有効（§3.7）。
     */
    public void verifyRequired(String kind, Long verificationEventId, String tenantId, LocalDate asOf) {
        if (verificationEventId == null) {
            throw BusinessException.of(400, "compliance.gate.verificationRequired");
        }
        ComplianceExternalReviewerVerificationEvent event =
                verificationEventMapper.selectByTenantAndId(tenantId, verificationEventId);
        if (event == null || !kind.equals(event.getVerificationKind())) {
            throw BusinessException.of(400, "compliance.gate.verificationRequired");
        }
        if (!"VERIFIED".equals(event.getResult())) {
            throw BusinessException.of(400, "compliance.gate.verificationNotVerified");
        }
        // §4-12: verificationがREVOKEされた後は新規gate採用を拒否する
        // （revokeはappend-onlyのREVOKED rowとして記録され、元rowはVERIFIEDのまま残るため明示検出が必要）。
        if (verificationEventMapper.countRevokesOf(tenantId, verificationEventId) > 0) {
            throw BusinessException.of(400, "compliance.gate.verificationRevoked");
        }
        // asOf有効（§3.7: checked_at <= asOf・effective expiry）
        if (event.getCheckedAt() != null && event.getCheckedAt().toLocalDate().isAfter(asOf)) {
            throw BusinessException.of(400, "compliance.gate.verificationExpired");
        }
        LocalDateTime effectiveExpiry = effectiveExpiry(event);
        if (effectiveExpiry != null && asOf.atStartOfDay().isAfter(effectiveExpiry)) {
            throw BusinessException.of(400, "compliance.gate.verificationExpired");
        }
    }

    /** §3.7: effective expiry = min(authority valid_until（存在時）, checked_at + frozen max_age) */
    private LocalDateTime effectiveExpiry(ComplianceExternalReviewerVerificationEvent event) {
        LocalDateTime authority = event.getValidUntil();
        if (event.getMaxAgeDaysSnapshot() != null && event.getCheckedAt() != null) {
            LocalDateTime byMaxAge = event.getCheckedAt().plusDays(event.getMaxAgeDaysSnapshot());
            authority = authority == null ? byMaxAge : authority.isBefore(byMaxAge) ? authority : byMaxAge;
        }
        return authority;
    }
}
