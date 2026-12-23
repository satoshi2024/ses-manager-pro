package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.compliance.ComplianceDocumentDeliveryDto;
import com.ses.dto.compliance.ComplianceDocumentGenerateRequest;
import com.ses.entity.ComplianceFinding;
import com.ses.entity.Contract;
import com.ses.entity.ContractComplianceProfile;
import com.ses.entity.ContractComplianceSnapshot;
import com.ses.entity.CustomerContact;
import com.ses.entity.Document;
import com.ses.entity.DocumentDelivery;
import com.ses.entity.DocumentVersion;
import com.ses.mapper.ComplianceFindingMapper;
import com.ses.mapper.ContractComplianceProfileMapper;
import com.ses.mapper.ContractComplianceSnapshotMapper;
import com.ses.mapper.ContractComplianceWorkerSnapshotMapper;
import com.ses.mapper.CustomerContactMapper;
import com.ses.mapper.DocumentAccessLogMapper;
import com.ses.mapper.DocumentDeliveryMapper;
import com.ses.mapper.DocumentVersionMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.service.ComplianceDocumentService;
import com.ses.service.ContractService;
import com.ses.service.DocumentService;
import com.ses.service.MenuCacheService;
import com.ses.service.SystemConfigService;
import com.ses.service.compliance.ComplianceAccessControl;
import com.ses.service.compliance.ComplianceDocumentGenerator;
import com.ses.service.compliance.ComplianceSnapshotWriter;
import com.ses.service.security.DataScopeService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.MessageSource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayInputStream;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * T064 B1: 法定帳票の生成・交付・受領確認・ダウンロード。
 *  - 生成: profile → snapshot（ComplianceSnapshotWriter、append-only＋CAS）→ 帳票PDF
 *    → DocumentService.registerGenerated（document archive）→ t_document_delivery記録。
 *  - 冪等: (contract_id, document_type, template_version, snapshot_hash)の既存交付行があれば再生成しない。
 *  - mask: PDFは生成roleのmaskLevel（管理者/HR=FULL、マネージャー=MASK）を適用（R4.2）。
 *  - 営業は生成・確認・ダウンロード不可（403、fail-closed）。一覧はcompliance権限ロールのみ。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ComplianceDocumentServiceImpl implements ComplianceDocumentService {

    private static final Set<String> DELIVERY_METHODS = Set.of("EMAIL", "FAX", "PORTAL", "PAPER", "OTHER");

    private final ContractService contractService;
    private final ContractComplianceProfileMapper profileMapper;
    private final ContractComplianceSnapshotMapper snapshotMapper;
    private final ContractComplianceWorkerSnapshotMapper workerSnapshotMapper;
    private final ComplianceSnapshotWriter snapshotWriter;
    private final ComplianceDocumentGenerator documentGenerator;
    private final DocumentService documentService;
    private final DocumentDeliveryMapper deliveryMapper;
    private final DocumentVersionMapper documentVersionMapper;
    private final DocumentAccessLogMapper documentAccessLogMapper;
    private final CustomerContactMapper customerContactMapper;
    private final EngineerMapper engineerMapper;
    private final com.ses.mapper.CustomerMapper customerMapper;
    private final com.ses.mapper.ComplianceMappingVersionMapper mappingVersionMapper;
    private final com.ses.mapper.ComplianceResponsibleAssignmentMapper assignmentMapper;
    private final com.ses.mapper.ComplianceMappingApprovalEventMapper approvalEventMapper;
    private final com.ses.mapper.ComplianceMappingSourceMapper mappingSourceMapper;
    private final com.ses.mapper.ComplianceMappingReviewRequirementGroupMapper requirementGroupMapper;
    private final com.ses.mapper.ComplianceMappingReviewRequirementTypeMapper requirementTypeMapper;
    private final com.ses.service.compliance.ComplianceMappingCanonicalizer canonicalizer;
    private final com.ses.service.storage.DocumentStorage documentStorage;
    private final com.ses.mapper.SysUserMapper sysUserMapper;
    private final ComplianceFindingMapper findingMapper;
    private final SystemConfigService systemConfigService;
    private final DataScopeService dataScopeService;
    private final com.ses.service.compliance.ComplianceGateEvaluationService gateEvaluationService;
    private final com.ses.mapper.ComplianceExternalReviewAdoptionEventMapper adoptionEventMapper;
    private final com.ses.mapper.ComplianceExternalReviewerVerificationEventMapper verificationEventMapper;
    private final com.ses.service.compliance.ComplianceWorkerSnapshotWriter workerSnapshotWriter;
    private final ObjectProvider<MenuCacheService> menuCacheServiceProvider;
    private final MessageSource messageSource;
    private final com.ses.service.compliance.ComplianceTenantResolver tenantResolver;

    /** 待遇の値（雇用条件）と協定台帳（#1026）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.EngineerDispatchEmploymentMapper dispatchEmploymentMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.LaborAgreementMapper laborAgreementMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.IssuerProfileService issuerProfileService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.EngineerAccountLinkService engineerAccountLinkService;
    /** 抵触日の判定（#1025）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.compliance.LimitationDateService limitationDateService;
    /** 台帳の記録・就業実績・保存期限（#1023）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.compliance.DispatchLedgerAssembler ledgerAssembler;
    /** 台帳一覧の派遣元事業所名（#1023）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.DispatchOfficeMapper dispatchOfficeMapper;

    private String tenantId() {
        return tenantResolver.currentTenantId();
    }

    @Override
    public List<ComplianceDocumentDeliveryDto> list(Long contractId) {
        Contract contract = requireVisibleContract(contractId);
        requireAnyContractRole();
        List<DocumentDelivery> deliveries = deliveryMapper.selectList(
                new LambdaQueryWrapper<DocumentDelivery>()
                        .eq(DocumentDelivery::getContractId, contractId)
                        .orderByDesc(DocumentDelivery::getId));
        // 交付後に内容が変わっていたら、帳票種別ごとの最新交付行にだけ知らせる（#1024）。
        // 作り直すと最新行が今の内容になり知らせは消え、前のPDFは残る。
        java.util.Set<Long> latestIds = new java.util.HashSet<>();
        java.util.Set<String> seenTypes = new java.util.HashSet<>();
        for (DocumentDelivery delivery : deliveries) {
            if (seenTypes.add(delivery.getDocumentType())) {
                latestIds.add(delivery.getId());
            }
        }
        ContractComplianceProfile profile = profileMapper.selectOne(
                new LambdaQueryWrapper<ContractComplianceProfile>()
                        .eq(ContractComplianceProfile::getContractId, contractId));
        ContractComplianceSnapshot candidate = profile == null ? null
                : snapshotWriter.candidateSnapshot(contract, profile);
        String currentWorkerHash = currentWorkerHash(contract, profile, candidate);
        // 台帳は記録・就業実績が変わっても知らせる（#1023）。
        String currentLedgerHash = null;
        boolean hasLedger = deliveries.stream().anyMatch(delivery ->
                latestIds.contains(delivery.getId())
                        && ComplianceDocumentGenerator.TYPE_DISPATCH_LEDGER
                                .equals(delivery.getDocumentType()));
        if (hasLedger && profile != null && candidate != null && ledgerAssembler != null) {
            var workerCandidate = com.ses.service.compliance.ComplianceWorkerSnapshotWriter
                    .isDispatch(contract)
                    ? workerSnapshotWriter.assess(contract, profile, candidate.getPartyName(),
                            LocalDate.now()).candidate()
                    : null;
            currentLedgerHash = ledgerAssembler.assemble(contract, profile, candidate,
                    workerCandidate, LocalDate.now(), true).contentHash();
        }
        String ledgerHash = currentLedgerHash;
        return deliveries.stream().map(delivery -> {
            ComplianceDocumentDeliveryDto dto = toDto(delivery);
            if (latestIds.contains(delivery.getId()) && candidate != null
                    && !ComplianceDocumentGenerator.isTreatmentStatement(delivery.getDocumentType())) {
                dto.setContentChangedAfterDelivery(
                        contentChangedAfterDelivery(delivery, candidate, currentWorkerHash,
                                ledgerHash));
            }
            return dto;
        }).toList();
    }

    /**
     * 派遣管理「台帳」タブの一覧（#1023）。
     * 派遣元事業所・無期／有期・派遣先・期間で絞り、1人（1契約）ずつ出す。
     * 管理者・HRだけ（記録を書ける人と同じ初期値）。本文は含めない。
     */
    @Override
    public List<com.ses.dto.compliance.DispatchLedgerListDto> listLedgers(
            Long dispatchOfficeId, String employmentTermType, Long customerId,
            LocalDate from, LocalDate to) {
        String role = SecurityUtils.currentRole();
        if (!"管理者".equals(role) && !"HR".equals(role)) {
            throw BusinessException.of(403, "error.accessDenied");
        }
        requireComplianceAccess();
        List<Contract> contracts = contractService.list(
                new LambdaQueryWrapper<Contract>()
                        .eq(Contract::getContractType, "派遣")
                        .eq(customerId != null, Contract::getCustomerId, customerId)
                        .orderByDesc(Contract::getStartDate)
                        .orderByDesc(Contract::getId)
                        .last("LIMIT 500"));
        List<com.ses.dto.compliance.DispatchLedgerListDto> result = new ArrayList<>();
        for (Contract contract : contracts) {
            if (dataScopeService.isScoped()
                    && !dataScopeService.allowedContractIds().contains(contract.getId())) {
                continue;
            }
            ContractComplianceProfile profile = profileMapper.selectOne(
                    new LambdaQueryWrapper<ContractComplianceProfile>()
                            .eq(ContractComplianceProfile::getContractId, contract.getId()));
            if (profile == null) {
                continue;
            }
            if (dispatchOfficeId != null
                    && !dispatchOfficeId.equals(profile.getDispatchOfficeId())) {
                continue;
            }
            LocalDate dispatchFrom = profile.getDispatchPeriodStart() != null
                    ? profile.getDispatchPeriodStart() : contract.getStartDate();
            LocalDate dispatchTo = profile.getDispatchPeriodEnd() != null
                    ? profile.getDispatchPeriodEnd() : contract.getEndDate();
            if (from != null && dispatchTo != null && dispatchTo.isBefore(from)) {
                continue;
            }
            if (to != null && dispatchFrom != null && dispatchFrom.isAfter(to)) {
                continue;
            }
            var employment = applicableEmployment(contract.getEngineerId(),
                    dispatchFrom != null ? dispatchFrom : LocalDate.now());
            String termType = employment == null ? null : employment.getEmploymentTermType();
            if (employmentTermType != null && !employmentTermType.isBlank()
                    && !employmentTermType.equals(termType)) {
                continue;
            }
            com.ses.dto.compliance.DispatchLedgerListDto dto =
                    new com.ses.dto.compliance.DispatchLedgerListDto();
            dto.setContractId(contract.getId());
            dto.setContractNo(contract.getContractNo());
            dto.setEngineerId(contract.getEngineerId());
            dto.setWorkerName(contract.getEngineerId() == null ? null
                    : java.util.Optional.ofNullable(engineerMapper.selectById(contract.getEngineerId()))
                            .map(com.ses.entity.Engineer::getFullName).orElse(null));
            dto.setCustomerId(contract.getCustomerId());
            dto.setCustomerName(customerName(contract));
            dto.setDispatchOfficeId(profile.getDispatchOfficeId());
            dto.setDispatchOfficeName(profile.getDispatchOfficeId() == null
                    || dispatchOfficeMapper == null ? null
                    : java.util.Optional.ofNullable(
                                    dispatchOfficeMapper.selectById(profile.getDispatchOfficeId()))
                            .map(com.ses.entity.DispatchOffice::getName).orElse(null));
            dto.setEmploymentTermType(termType);
            dto.setDispatchFrom(dispatchFrom);
            dto.setDispatchTo(dispatchTo);
            if (ledgerAssembler != null) {
                var retention = ledgerAssembler.retentionFor(contract, profile,
                        employment == null ? null : employment.getEmploymentEndDate(),
                        LocalDate.now());
                dto.setRetentionDueDate(retention.dueDate());
                dto.setOngoing(retention.ongoingDispatch());
            }
            DocumentDelivery latest = deliveryMapper.selectOne(
                    new LambdaQueryWrapper<DocumentDelivery>()
                            .eq(DocumentDelivery::getContractId, contract.getId())
                            .eq(DocumentDelivery::getDocumentType,
                                    ComplianceDocumentGenerator.TYPE_DISPATCH_LEDGER)
                            .eq(DocumentDelivery::getGenerationState, "READY")
                            .orderByDesc(DocumentDelivery::getId)
                            .last("LIMIT 1"));
            if (latest != null) {
                dto.setLatestLedgerDeliveryId(latest.getId());
                dto.setLatestLedgerStoredAt(latest.getDeliveredAt());
                if (ledgerAssembler != null) {
                    ContractComplianceSnapshot candidate =
                            snapshotWriter.candidateSnapshot(contract, profile);
                    var workerCandidate = workerSnapshotWriter.assess(contract, profile,
                            candidate.getPartyName(), LocalDate.now()).candidate();
                    String currentHash = ledgerAssembler.assemble(contract, profile, candidate,
                            workerCandidate, LocalDate.now(), true).contentHash();
                    dto.setContentChangedAfterStored(
                            !currentHash.equals(latest.getLedgerContentHash()));
                }
            }
            result.add(dto);
        }
        return result;
    }

    /** 今の雇用条件の worker snapshot hash（未登録なら null）。 */
    private String currentWorkerHash(Contract contract, ContractComplianceProfile profile,
                                     ContractComplianceSnapshot candidate) {
        if (profile == null || candidate == null
                || !com.ses.service.compliance.ComplianceWorkerSnapshotWriter.isDispatch(contract)) {
            return null;
        }
        // #1028作業時の基点（feat/dispatch-law-1019）のコンパイル不整合の最小修正。
        // 「今の雇用条件」のhashなので基準日は今日。
        var assessment = workerSnapshotWriter.assess(contract, profile, candidate.getPartyName(),
                LocalDate.now());
        return assessment.complete()
                ? com.ses.service.compliance.WorkerSnapshotAssembler.contentHash(assessment.candidate())
                : null;
    }

    /**
     * 最後に交付した版と今の内容が違うか。snapshotの印字値を項目ごとに比べ、
     * 差異（契約と違う就業条件）は通知書のときだけ比べる
     * （個別契約書自身の交付で差異の比較相手が変わっても知らせを出さない）。
     */
    private boolean contentChangedAfterDelivery(DocumentDelivery delivery,
                                                ContractComplianceSnapshot candidate,
                                                String currentWorkerHash,
                                                String currentLedgerHash) {
        if (ComplianceDocumentGenerator.TYPE_DISPATCH_LEDGER.equals(delivery.getDocumentType())
                && currentLedgerHash != null
                && !currentLedgerHash.equals(delivery.getLedgerContentHash())) {
            return true;
        }
        if (!java.util.Objects.equals(delivery.getWorkerSnapshotHash(), currentWorkerHash)
                && (delivery.getWorkerSnapshotHash() != null || currentWorkerHash != null)
                && (ComplianceDocumentGenerator.TYPE_DISPATCH_NOTICE.equals(delivery.getDocumentType())
                || ComplianceDocumentGenerator.TYPE_DISPATCH_LEDGER.equals(delivery.getDocumentType())
                || ComplianceDocumentGenerator.TYPE_EMPLOYMENT_CONDITIONS.equals(delivery.getDocumentType()))) {
            return true;
        }
        ContractComplianceSnapshot delivered = delivery.getProfileSnapshotId() == null ? null
                : snapshotMapper.selectById(delivery.getProfileSnapshotId());
        if (delivered == null) {
            return false;
        }
        boolean notice = ComplianceDocumentGenerator.TYPE_DISPATCH_NOTICE.equals(delivery.getDocumentType());
        for (java.lang.reflect.Field field : ContractComplianceSnapshot.class.getDeclaredFields()) {
            String name = field.getName();
            if (java.util.Set.of("id", "tenantId", "contractId", "snapshotVersion", "snapshotHash",
                    "operationId", "snapshotAt", "version", "createdAt", "updatedAt", "deletedFlag")
                    .contains(name)) {
                continue;
            }
            if ("notificationDifferenceDetail".equals(name) && !notice) {
                continue;
            }
            field.setAccessible(true);
            try {
                Object before = field.get(delivered);
                Object after = field.get(candidate);
                if (before instanceof java.math.BigDecimal beforeDecimal
                        && after instanceof java.math.BigDecimal afterDecimal) {
                    if (beforeDecimal.compareTo(afterDecimal) != 0) {
                        return true;
                    }
                } else if (!java.util.Objects.equals(before, after)) {
                    return true;
                }
            } catch (IllegalAccessException e) {
                throw new IllegalStateException("snapshot項目を読めません: " + name, e);
            }
        }
        return false;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ComplianceDocumentDeliveryDto generate(Long contractId, ComplianceDocumentGenerateRequest request) {
        Contract contract = requireVisibleContract(contractId);
        requireComplianceAccess();
        requireWritable();
        if (request == null || !ComplianceDocumentGenerator.DOCUMENT_TYPES.contains(request.getDocumentType())) {
            throw BusinessException.of(400, "contract.compliance.invalidDocumentType");
        }
        boolean ledger = ComplianceDocumentGenerator.TYPE_DISPATCH_LEDGER
                .equals(request.getDocumentType());
        if (!ledger && (request.getDeliveryMethod() == null
                || !DELIVERY_METHODS.contains(request.getDeliveryMethod()))) {
            throw BusinessException.of(400, "contract.compliance.invalidDeliveryMethod");
        }
        // 就業条件明示書をFAX・メールで渡せるのは本人が希望したときだけ（#1024）。
        // 希望の確認の印と確認日が無ければ400にする。
        if (ComplianceDocumentGenerator.TYPE_EMPLOYMENT_CONDITIONS.equals(request.getDocumentType())
                && ("EMAIL".equals(request.getDeliveryMethod())
                || "FAX".equals(request.getDeliveryMethod()))) {
            if (!Boolean.TRUE.equals(request.getRecipientWishConfirmed())
                    || request.getRecipientWishConfirmedDate() == null
                    || request.getRecipientWishConfirmedDate().isAfter(LocalDate.now())) {
                throw BusinessException.of(400, "contract.compliance.recipientWishRequired");
            }
        }
        // 明示書の生成は管理者・HRだけ（#1026。マネージャー・営業は不可）。
        if (ComplianceDocumentGenerator.isTreatmentStatement(request.getDocumentType())) {
            com.ses.service.compliance.TreatmentAccess.assertAdminOrHr();
        }
        int templateVersion = templateVersion(request.getDocumentType());

        ContractComplianceProfile profile = profileMapper.selectOne(
                new LambdaQueryWrapper<ContractComplianceProfile>()
                        .eq(ContractComplianceProfile::getContractId, contractId));
        if (profile == null || profile.getWorkplaceId() == null) {
            throw BusinessException.of(400, "contract.compliance.profileRequired");
        }
        Long workplaceId = profile.getWorkplaceId();
        ContractComplianceSnapshot snapshot = snapshotWriter.ensureSnapshot(contract, profile);

        LocalDateTime deliveredAt = LocalDateTime.now().withNano(0);
        LocalDate asOf = resolveAsOf();

        // 1. ACTIVE mapping version gate evaluation (§5, §6.4, R6.4, R8.1, S4-1)
        com.ses.entity.ComplianceMappingVersion activeMapping = mappingVersionMapper != null ? mappingVersionMapper.selectOne(
                new LambdaQueryWrapper<com.ses.entity.ComplianceMappingVersion>()
                        .eq(com.ses.entity.ComplianceMappingVersion::getTenantId, tenantId())
                        .eq(com.ses.entity.ComplianceMappingVersion::getMappingCode, "G2-MAPPING")
                        .eq(com.ses.entity.ComplianceMappingVersion::getStatus, "ACTIVE")
                        .eq(com.ses.entity.ComplianceMappingVersion::getActiveSlot, 1)
                        .last("LIMIT 1")) : null;
        if (activeMapping == null) {
            throw BusinessException.of(409, "compliance.gate.invalidTransition");
        }
        if ((activeMapping.getEffectiveFrom() != null && asOf.isBefore(activeMapping.getEffectiveFrom()))
                || (activeMapping.getEffectiveTo() != null && asOf.isAfter(activeMapping.getEffectiveTo()))) {
            throw BusinessException.of(409, "compliance.gate.invalidTransition");
        }

        // 2. Active responsible assignment for target workplace
        com.ses.entity.ComplianceResponsibleAssignment activeAssignment = assignmentMapper != null ? assignmentMapper.selectOne(
                new LambdaQueryWrapper<com.ses.entity.ComplianceResponsibleAssignment>()
                        .eq(com.ses.entity.ComplianceResponsibleAssignment::getTenantId, tenantId())
                        .eq(com.ses.entity.ComplianceResponsibleAssignment::getWorkplaceId, workplaceId)
                        .eq(com.ses.entity.ComplianceResponsibleAssignment::getActiveSlot, 1)
                        .last("LIMIT 1")) : null;
        if (activeAssignment == null) {
            throw BusinessException.of(409, "compliance.gate.invalidTransition");
        }
        LocalDate asgFrom = activeAssignment.getEffectiveFrom() == null ? null : activeAssignment.getEffectiveFrom().toLocalDate();
        LocalDate asgTo = activeAssignment.getEffectiveTo() == null ? null : activeAssignment.getEffectiveTo().toLocalDate();
        if ((asgFrom != null && asOf.isBefore(asgFrom)) || (asgTo != null && asOf.isAfter(asgTo))) {
            throw BusinessException.of(409, "compliance.gate.invalidTransition");
        }

        // 3. Valid unrevoked approval event (action = "APPROVE", countSubsequentRevokes == 0)
        com.ses.entity.ComplianceMappingApprovalEvent approvalEvent = null;
        if (approvalEventMapper != null) {
            List<com.ses.entity.ComplianceMappingApprovalEvent> approvals = approvalEventMapper.selectByMapping(tenantId(), activeMapping.getId(), "APPROVE");
            if (approvals != null) {
                for (com.ses.entity.ComplianceMappingApprovalEvent app : approvals) {
                    if (workplaceId.equals(app.getWorkplaceIdSnapshot())) {
                        long revokes = approvalEventMapper.countSubsequentRevokes(tenantId(), activeMapping.getId(), app.getId());
                        if (revokes == 0) {
                            approvalEvent = app;
                        }
                    }
                }
            }
        }
        if (approvalEvent == null) {
            throw BusinessException.of(409, "compliance.gate.approvalRevoked");
        }

        // 4. Re-verify DB mapping_hash and review_policy_hash match
        if (canonicalizer != null) {
            List<com.ses.entity.ComplianceMappingSource> sources = mappingSourceMapper != null ? mappingSourceMapper.selectList(
                    new LambdaQueryWrapper<com.ses.entity.ComplianceMappingSource>()
                            .eq(com.ses.entity.ComplianceMappingSource::getMappingId, activeMapping.getId())) : List.of();
            String recomputedMappingHash = canonicalizer.computeMappingHash(activeMapping, sources);
            if (!recomputedMappingHash.equals(activeMapping.getMappingHash())) {
                throw BusinessException.of(409, "compliance.gate.policyHashMismatch");
            }

            List<com.ses.entity.ComplianceMappingReviewRequirementGroup> groups = requirementGroupMapper != null ? requirementGroupMapper.selectList(
                    new LambdaQueryWrapper<com.ses.entity.ComplianceMappingReviewRequirementGroup>()
                            .eq(com.ses.entity.ComplianceMappingReviewRequirementGroup::getTenantId, tenantId())
                            .eq(com.ses.entity.ComplianceMappingReviewRequirementGroup::getMappingId, activeMapping.getId())) : List.of();
            List<Long> groupIds = groups.stream().map(com.ses.entity.ComplianceMappingReviewRequirementGroup::getId).filter(java.util.Objects::nonNull).toList();
            List<com.ses.entity.ComplianceMappingReviewRequirementType> types = (!groupIds.isEmpty() && requirementTypeMapper != null) ? requirementTypeMapper.selectList(
                    new LambdaQueryWrapper<com.ses.entity.ComplianceMappingReviewRequirementType>()
                            .in(com.ses.entity.ComplianceMappingReviewRequirementType::getRequirementGroupId, groupIds)) : List.of();
            String recomputedPolicyHash = canonicalizer.computeReviewPolicyHash(groups, types);
            if (!recomputedPolicyHash.equals(activeMapping.getReviewPolicyHash())) {
                throw BusinessException.of(409, "compliance.gate.policyHashMismatch");
            }
        }

        String engineerName = contract.getEngineerId() == null ? null
                : (engineerMapper.selectById(contract.getEngineerId()) == null ? null
                : engineerMapper.selectById(contract.getEngineerId()).getFullName());
        // #1021: 派遣契約は現在値から worker snapshot を作る（hash同一なら旧版再利用）。
        // 雇用条件・生年月日・性別が未登録なら、台帳と派遣先通知書の本番生成を止めて
        // 不足項目名を日本語で出す（値なし法定項目を推測で埋めない・空欄の本番帳票を作らない）。
        com.ses.entity.ContractComplianceWorkerSnapshot workerSnapshot;
        if (com.ses.service.compliance.ComplianceWorkerSnapshotWriter.isDispatch(contract)) {
            var assessment = workerSnapshotWriter.assess(contract, profile, snapshot.getPartyName(),
                    deliveredAt.toLocalDate());
            if (!assessment.complete()
                    && (ComplianceDocumentGenerator.TYPE_DISPATCH_LEDGER.equals(request.getDocumentType())
                    || ComplianceDocumentGenerator.TYPE_DISPATCH_NOTICE.equals(request.getDocumentType()))) {
                throw BusinessException.of(400, "contract.compliance.missingWorkerEmployment",
                        assessment.missingFingerprint());
            }
            if (assessment.complete()) {
                workerSnapshot = workerSnapshotWriter.ensureWorkerSnapshot(
                        contract, profile, snapshot.getPartyName(), tenantId(), deliveredAt);
                // 並行生成で相手の版を再利用した時は、その版より前の交付にならないよう時刻を合わせる。
                if (workerSnapshot.getSnapshotAt() != null
                        && workerSnapshot.getSnapshotAt().isAfter(deliveredAt)) {
                    deliveredAt = workerSnapshot.getSnapshotAt();
                }
            } else {
                workerSnapshot = workerSnapshot(contract, deliveredAt);
            }
        } else {
            workerSnapshot = workerSnapshot(contract, deliveredAt);
        }

        // 明示書（#1026）は待遇の値を組み立て、必須項目が空なら本番生成を止める。
        ComplianceDocumentGenerator.TreatmentStatementData treatment = null;
        if (ComplianceDocumentGenerator.TYPE_DISPATCH_TREATMENT.equals(request.getDocumentType())) {
            treatment = dispatchTreatmentData(contract, profile, snapshot);
            requireDispatchTreatmentComplete(treatment);
        } else if (ComplianceDocumentGenerator.TYPE_HIRING_TREATMENT.equals(request.getDocumentType())) {
            treatment = hiringTreatmentData(contract.getEngineerId());
            requireHiringTreatmentComplete(treatment);
        }
        String treatmentHash = treatment == null ? "" : sha256Hex(treatment.toString());
        // #1025: 事業所単位の抵触日は派遣先の通知が正。通知が無い間は参考値を本番帳票に
        // 使わず、不足項目として生成を止めて通知の登録を求める（対象外の人は除く）。
        // 既存の不足項目（雇用条件等）を先に出すため、worker判定の後に置く。
        if (limitationDateService != null
                && com.ses.service.compliance.ComplianceWorkerSnapshotWriter.isDispatch(contract)
                && !ComplianceDocumentGenerator.TYPE_DISPATCH_NOTICE.equals(request.getDocumentType())) {
            var limitation = limitationDateService.assess(contract, profile);
            if (!limitation.isExempt()
                    && !com.ses.service.compliance.LimitationDateService.SOURCE_NOTICE
                            .equals(limitation.getWorkplaceSource())) {
                throw BusinessException.of(400, "contract.compliance.missingWorkplaceLimitationNotice",
                        "WORKPLACE_LIMITATION_NOTICE");
            }
        }

        // 必須項目が空なら本番用を作らず、不足した項目名を出す（#1024。プレビューは作れる）。
        List<String> missingItems = com.ses.service.compliance.ComplianceDocumentRequiredItems.missing(
                request.getDocumentType(), snapshot, workerSnapshot, engineerName);
        if (!missingItems.isEmpty()) {
            throw BusinessException.of(400, "contract.compliance.missingDocumentItems",
                    String.join(",", missingItems));
        }

        // 台帳（#1023）: 有効な記録と就業実績と保存期限を組み立て、内容hashを
        // businessKey と renderInputHash に入れる。記録を足す・訂正する・取り消す、
        // 実績が確定すると別の台帳として生成し、前に確定したPDFは変えない。
        com.ses.service.compliance.DispatchLedgerData ledgerData = null;
        String ledgerHash = "";
        if (ledger) {
            if (ledgerAssembler == null) {
                throw BusinessException.of(409, "compliance.gate.invalidTransition");
            }
            ledgerData = ledgerAssembler.assemble(contract, profile, snapshot, workerSnapshot,
                    deliveredAt.toLocalDate(), true);
            ledgerHash = ledgerData.contentHash();
        }

        Long mappingVersionId = activeMapping.getId();
        String mappingVersionStr = activeMapping.getMappingVersion();
        String mappingHashStr = activeMapping.getMappingHash();
        String reviewPolicyHashStr = activeMapping.getReviewPolicyHash();

        String recipientHash = ledger ? sha256Hex("NO_RECIPIENT")
                : recipientHash(request.getRecipientContactId(), contract);
        String configHash = sha256Hex(companyConfigHash(snapshot) + ":" + treatmentHash
                + (ledger ? ":" + ledgerHash : ""));
        String fieldMaskHash = sha256Hex(maskLevel());

        String gateSnapshotHashStr = computeGateSnapshotHash(
                activeMapping, deliveredAt.toLocalDate(),
                workplaceId, activeAssignment, approvalEvent, deliveredAt);

        String renderInputHashStr = computeRenderInputHash(
                snapshot.getId(), snapshot.getSnapshotHash(),
                workerSnapshot == null ? null : workerSnapshot.getId(),
                workerSnapshot == null ? null : workerSnapshot.getSnapshotHash(),
                workplaceId, recipientHash, configHash,
                request.getDocumentType(), templateVersion, fieldMaskHash, deliveredAt, ledgerHash);

        String businessKey = computeDeliveryBusinessKey(contractId, request.getDocumentType(), templateVersion,
                snapshot.getId(), snapshot.getSnapshotHash(),
                workerSnapshot == null ? null : workerSnapshot.getId(),
                workerSnapshot == null ? null : workerSnapshot.getSnapshotHash(),
                workplaceId, recipientHash, configHash,
                mappingVersionId, mappingVersionStr, mappingHashStr, reviewPolicyHashStr,
                approvalEvent.getId(), fieldMaskHash, ledgerHash);

        String legacyIdempotencyKey = idempotencyKey(contractId, request.getDocumentType(), templateVersion,
                snapshot.getSnapshotHash());

        // Check if delivery already exists for businessKey or legacy idempotencyKey (R8.4, S4-6, P2-N-3)
        DocumentDelivery existing = deliveryMapper.selectOne(
                new LambdaQueryWrapper<DocumentDelivery>()
                        .eq(DocumentDelivery::getDeliveryBusinessKey, businessKey)
                        .or(w -> w.isNull(DocumentDelivery::getDeliveryBusinessKey)
                                .eq(DocumentDelivery::getIdempotencyKey, legacyIdempotencyKey))
                        .last("LIMIT 1"));
        if (existing != null && "READY".equals(existing.getGenerationState())) {
            if (ledger) {
                confirmStoredLedger(existing, ledgerData);
            }
            return toDto(existing);
        }

        // 3 Renditions generation: FULL, MASK, LIMITED sharing single rendition_group_id (§9.1)
        String renditionGroupId = java.util.UUID.randomUUID().toString();

        byte[] fullPdf = documentGenerator.toPdf(
                documentGenerator.build(contract, snapshot, request.getDocumentType(), "FULL", engineerName, workerSnapshot, false, treatment, ledgerData),
                messageSource);
        String fullSha256 = sha256HexBytes(fullPdf);
        Document fullDoc = registerRendition(contract, request.getDocumentType(), templateVersion, snapshot.getSnapshotHash(), workerSnapshot, "FULL", fullPdf, treatmentHash, ledgerHash);

        byte[] maskPdf = documentGenerator.toPdf(
                documentGenerator.build(contract, snapshot, request.getDocumentType(), "MASK", engineerName, workerSnapshot, false, treatment, ledgerData),
                messageSource);
        String maskSha256 = sha256HexBytes(maskPdf);
        Document maskDoc = registerRendition(contract, request.getDocumentType(), templateVersion, snapshot.getSnapshotHash(), workerSnapshot, "MASK", maskPdf, treatmentHash, ledgerHash);

        byte[] limitedPdf = documentGenerator.toPdf(
                documentGenerator.build(contract, snapshot, request.getDocumentType(), "LIMITED", engineerName, workerSnapshot, false, treatment, ledgerData),
                messageSource);
        String limitedSha256 = sha256HexBytes(limitedPdf);
        Document limitedDoc = registerRendition(contract, request.getDocumentType(), templateVersion, snapshot.getSnapshotHash(), workerSnapshot, "LIMITED", limitedPdf, treatmentHash, ledgerHash);
        if (ComplianceDocumentGenerator.isTreatmentStatement(request.getDocumentType())) {
            // 明示書は確定して保存期間（初期値3年）を付ける（#1026）。
            documentService.confirmIfDraft(fullDoc.getId());
            documentService.confirmIfDraft(maskDoc.getId());
            documentService.confirmIfDraft(limitedDoc.getId());
        }
        if (ledger) {
            // 台帳は「確定して保管」として文書台帳へ確定し、保存期限を固定する（#1023）。
            // 派遣中・労働契約継続中で期限が未確定なら未設定のままにし、廃棄候補にしない。
            java.time.LocalDate retentionUntil = ledgerData.retention() == null ? null
                    : ledgerData.retention().retentionUntil();
            documentService.confirmWithRetentionUntil(fullDoc.getId(), retentionUntil);
            documentService.confirmWithRetentionUntil(maskDoc.getId(), retentionUntil);
            documentService.confirmWithRetentionUntil(limitedDoc.getId(), retentionUntil);
        }

        DocumentVersion fullVersion = documentVersionMapper.findLatestByDocumentId(fullDoc.getId());
        DocumentVersion maskVersion = documentVersionMapper.findLatestByDocumentId(maskDoc.getId());
        DocumentVersion limitedVersion = documentVersionMapper.findLatestByDocumentId(limitedDoc.getId());

        DocumentDelivery delivery = new DocumentDelivery();
        delivery.setTenantId(tenantId());
        delivery.setContractId(contractId);
        delivery.setEngineerId(contract.getEngineerId());
        delivery.setDocumentId(fullDoc.getId());
        delivery.setDocumentType(request.getDocumentType());
        delivery.setTemplateVersion(String.valueOf(templateVersion));
        delivery.setEffectiveFrom(snapshot.getDispatchFrom());
        delivery.setEffectiveTo(snapshot.getDispatchTo());
        delivery.setSnapshotHash(snapshot.getSnapshotHash());
        if (!ledger) {
            fillRecipient(delivery, request.getRecipientContactId(), contract);
        }
        delivery.setDeliveryMethod(ledger ? "INTERNAL" : request.getDeliveryMethod());
        if (Boolean.TRUE.equals(request.getRecipientWishConfirmed())) {
            delivery.setRecipientWishConfirmedFlag(1);
            delivery.setRecipientWishConfirmedDate(request.getRecipientWishConfirmedDate());
        }
        delivery.setDeliveryStatus(ledger ? "STORED" : "DELIVERED");
        if (ledger) {
            delivery.setLedgerContentHash(ledgerHash);
            delivery.setLedgerRetentionDueDate(ledgerData.retention() == null ? null
                    : ledgerData.retention().dueDate());
        }
        delivery.setDeliveredAt(deliveredAt);
        // 新規deliveryはbusinessKeyをidempotency_keyとして使用（P2-N-3: legacyKeyはdelivery_business_key IS NULLの旧行の
        // フォールバック照合専用。legacyKeyをそのまま保存するとUNIQUE(tenant_id, idempotency_key)が別businessKeyと衝突する）
        delivery.setIdempotencyKey(businessKey);

        delivery.setMappingVersionId(mappingVersionId);
        delivery.setMappingVersion(mappingVersionStr);
        delivery.setMappingHash(mappingHashStr);
        delivery.setReviewPolicyHash(reviewPolicyHashStr);
        delivery.setGateEvaluatedAt(deliveredAt);
        delivery.setGateSnapshotHash(gateSnapshotHashStr);
        delivery.setProfileSnapshotId(snapshot.getId());
        delivery.setProfileSnapshotHash(snapshot.getSnapshotHash());
        delivery.setWorkerSnapshotId(workerSnapshot == null ? null : workerSnapshot.getId());
        delivery.setWorkerSnapshotHash(workerSnapshot == null ? null : workerSnapshot.getSnapshotHash());
        delivery.setWorkplaceId(workplaceId);
        delivery.setRenderInputHash(renderInputHashStr);
        delivery.setRecipientDisplaySnapshotHash(recipientHash);
        delivery.setCompanyConfigSnapshotHash(configHash);
        delivery.setFieldMaskPolicyHash(fieldMaskHash);
        delivery.setRenderEngineVersion("1.0.0");
        delivery.setRenditionGroupId(renditionGroupId);
        delivery.setFullDocumentVersionId(fullVersion != null ? fullVersion.getId() : null);
        delivery.setFullDocumentSha256(fullVersion != null ? fullVersion.getSha256() : fullSha256);
        delivery.setMaskDocumentVersionId(maskVersion != null ? maskVersion.getId() : null);
        delivery.setMaskDocumentSha256(maskVersion != null ? maskVersion.getSha256() : maskSha256);
        delivery.setLimitedDocumentVersionId(limitedVersion != null ? limitedVersion.getId() : null);
        delivery.setLimitedDocumentSha256(limitedVersion != null ? limitedVersion.getSha256() : limitedSha256);
        delivery.setDeliveryBusinessKey(businessKey);
        delivery.setGenerationState("READY");

        try {
            deliveryMapper.insert(delivery);
        } catch (DuplicateKeyException e) {
            DocumentDelivery concurrent = deliveryMapper.selectOne(
                    new LambdaQueryWrapper<DocumentDelivery>()
                            .eq(DocumentDelivery::getDeliveryBusinessKey, businessKey)
                            .last("LIMIT 1"));
            if (concurrent != null) {
                return toDto(concurrent);
            }
            throw e;
        }
        return toDto(delivery);
    }

    @Override
    public byte[] preview(Long contractId, ComplianceDocumentGenerateRequest request) {
        Contract contract = requireVisibleContract(contractId);
        requireComplianceAccess();
        requireWritable();
        if (request == null || !ComplianceDocumentGenerator.DOCUMENT_TYPES.contains(request.getDocumentType())) {
            throw BusinessException.of(400, "contract.compliance.invalidDocumentType");
        }
        if (ComplianceDocumentGenerator.isTreatmentStatement(request.getDocumentType())) {
            com.ses.service.compliance.TreatmentAccess.assertAdminOrHr();
        }

        ContractComplianceProfile profile = profileMapper.selectOne(
                new LambdaQueryWrapper<ContractComplianceProfile>()
                        .eq(ContractComplianceProfile::getContractId, contractId));
        if (profile == null) {
            throw BusinessException.of(400, "contract.compliance.profileRequired");
        }
        boolean ledger = ComplianceDocumentGenerator.TYPE_DISPATCH_LEDGER
                .equals(request.getDocumentType());
        // 台帳の「今の内容を表示・印刷」は保存しない（#1023）。候補snapshotだけを使い、
        // 文書台帳にも snapshot にも行を足さない。何回表示しても行は増えない。
        ContractComplianceSnapshot snapshot = ledger
                ? snapshotWriter.candidateSnapshot(contract, profile)
                : snapshotWriter.ensureSnapshot(contract, profile);

        LocalDateTime deliveredAt = LocalDateTime.now().withNano(0);
        String engineerName = contract.getEngineerId() == null ? null
                : (engineerMapper.selectById(contract.getEngineerId()) == null ? null
                : engineerMapper.selectById(contract.getEngineerId()).getFullName());
        // #1021: プレビューも今の雇用条件から作る。snapshot 行は足さず、
        // 値が無い所は「未登録」と出す（透かし付きプレビューは不足があっても作れる）。
        com.ses.entity.ContractComplianceWorkerSnapshot workerSnapshot;
        if (com.ses.service.compliance.ComplianceWorkerSnapshotWriter.isDispatch(contract)) {
            workerSnapshot = workerSnapshotWriter.assess(contract, profile, snapshot.getPartyName(),
                            deliveredAt.toLocalDate())
                    .candidate();
        } else {
            workerSnapshot = workerSnapshot(contract, deliveredAt);
        }

        String viewerMask = maskLevel();
        ComplianceDocumentGenerator.TreatmentStatementData treatment = null;
        if (ComplianceDocumentGenerator.TYPE_DISPATCH_TREATMENT.equals(request.getDocumentType())) {
            treatment = dispatchTreatmentData(contract, profile, snapshot);
        } else if (ComplianceDocumentGenerator.TYPE_HIRING_TREATMENT.equals(request.getDocumentType())) {
            treatment = hiringTreatmentData(contract.getEngineerId());
        }
        com.ses.service.compliance.DispatchLedgerData ledgerData = null;
        if (ledger) {
            if (ledgerAssembler == null) {
                throw BusinessException.of(409, "compliance.gate.invalidTransition");
            }
            ledgerData = ledgerAssembler.assemble(contract, profile, snapshot, workerSnapshot,
                    deliveredAt.toLocalDate(), false);
        }
        ComplianceDocumentGenerator.Content content = documentGenerator.build(
                contract, snapshot, request.getDocumentType(), viewerMask, engineerName, workerSnapshot, true, treatment, ledgerData);
        // 台帳の今の内容は印刷して使うため透かしを付けず、作成日と「今の内容」を印字する。
        return documentGenerator.toPdf(content, messageSource,
                ledger ? null : "PREVIEW / 本番交付物ではありません");
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ComplianceDocumentDeliveryDto confirm(Long contractId, Long deliveryId, String note) {
        Contract contract = requireVisibleContract(contractId);
        requireComplianceAccess();
        requireWritable();
        DocumentDelivery delivery = deliveryMapper.selectById(deliveryId);
        if (delivery == null || !contractId.equals(delivery.getContractId())) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        if (ComplianceDocumentGenerator.isTreatmentStatement(delivery.getDocumentType())) {
            com.ses.service.compliance.TreatmentAccess.assertAdminOrHr();
        }
        if (ComplianceDocumentGenerator.TYPE_DISPATCH_LEDGER.equals(delivery.getDocumentType())) {
            // 台帳は渡す相手がいないため受領確認を求めない（#1023）。
            throw BusinessException.of(400, "contract.compliance.ledgerNoReceiptConfirmation");
        }
        if (delivery.getConfirmedAt() != null) {
            return toDto(delivery);
        }
        delivery.setConfirmedAt(LocalDateTime.now());
        delivery.setConfirmationNote(note);
        int rows = deliveryMapper.updateById(delivery);
        if (rows == 0) {
            throw BusinessException.of(409, "contract.compliance.versionConflict");
        }
        return toDto(delivery);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public byte[] download(Long contractId, Long deliveryId) {
        Contract contract = requireVisibleContract(contractId);
        requireAnyContractRole();
        DocumentDelivery delivery = deliveryMapper.selectById(deliveryId);
        if (delivery == null || !contractId.equals(delivery.getContractId())) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        if (delivery.getGenerationState() != null && !"READY".equals(delivery.getGenerationState())) {
            throw BusinessException.of(409, "contract.compliance.versionConflict");
        }
        if (ComplianceDocumentGenerator.TYPE_DISPATCH_LEDGER.equals(delivery.getDocumentType())
                && "営業".equals(SecurityUtils.currentRole())) {
            // 台帳は営業には渡さない（#1023。マネージャーは本文を隠した版）。
            throw BusinessException.of(403, "error.accessDenied");
        }

        String viewerMask = maskLevel();
        Long versionId = null;
        String expectedSha256 = null;
        if ("LIMITED".equals(viewerMask) && delivery.getLimitedDocumentVersionId() != null) {
            versionId = delivery.getLimitedDocumentVersionId();
            expectedSha256 = delivery.getLimitedDocumentSha256();
        } else if ("MASK".equals(viewerMask) && delivery.getMaskDocumentVersionId() != null) {
            versionId = delivery.getMaskDocumentVersionId();
            expectedSha256 = delivery.getMaskDocumentSha256();
        } else if (delivery.getFullDocumentVersionId() != null) {
            versionId = delivery.getFullDocumentVersionId();
            expectedSha256 = delivery.getFullDocumentSha256();
        }

        DocumentVersion version = null;
        if (versionId != null) {
            version = documentVersionMapper.selectById(versionId);
        } else if (delivery.getDocumentId() != null) {
            version = documentVersionMapper.findLatestByDocumentId(delivery.getDocumentId());
        }

        if (version == null || !"CLEAN".equals(version.getScanStatus())) {
            throw BusinessException.of(403, "error.file.scanNotReady");
        }
        recordAccessLog(delivery.getDocumentId() != null ? delivery.getDocumentId() : 0L, version.getId());

        // Return the stored immutable PDF rendition bytes! (S4-2, P2-N-1 fail-closed)
        try {
            byte[] pdfBytes = documentStorage.readAll(version.getStorageKey());
            if (pdfBytes == null || pdfBytes.length == 0) {
                throw BusinessException.of(404, "error.scope.notFound");
            }
            String actualSha256 = sha256HexBytes(pdfBytes);
            if (version.getSha256() != null && !version.getSha256().isBlank()) {
                if (!version.getSha256().equalsIgnoreCase(actualSha256)) {
                    log.error("Stored DocumentVersion SHA-256 mismatch for versionId={}: expected={}, actual={}",
                            version.getId(), version.getSha256(), actualSha256);
                    throw BusinessException.of(500, "error.file.readFailed");
                }
            }
            if (expectedSha256 != null && !expectedSha256.isBlank()) {
                if (!expectedSha256.equalsIgnoreCase(actualSha256)) {
                    log.error("Delivery rendition SHA-256 mismatch for versionId={}: expected={}, actual={}",
                            version.getId(), expectedSha256, actualSha256);
                    throw BusinessException.of(500, "error.file.readFailed");
                }
            }
            return pdfBytes;
        } catch (BusinessException be) {
            throw be;
        } catch (Exception e) {
            log.error("Failed to read document rendition bytes from storage for versionId={}", version.getId(), e);
            throw BusinessException.of(500, "error.file.readFailed");
        }
    }

    /**
     * 帳票の基準時点以前で確定した要員snapshotだけを読む（無ければnull）。
     * 交付後に作成されたworker snapshotを参照すると、過去帳票が現在値で変わるため、
     * snapshotAtが不明な行も安全側で帳票へ渡さない。
     */
    private com.ses.entity.ContractComplianceWorkerSnapshot workerSnapshot(Contract contract,
                                                                            LocalDateTime asOf) {
        if (contract.getEngineerId() == null || asOf == null) {
            return null;
        }
        List<com.ses.entity.ContractComplianceWorkerSnapshot> list = workerSnapshotMapper.selectList(
                new LambdaQueryWrapper<com.ses.entity.ContractComplianceWorkerSnapshot>()
                        .eq(com.ses.entity.ContractComplianceWorkerSnapshot::getContractId, contract.getId())
                        .eq(com.ses.entity.ContractComplianceWorkerSnapshot::getWorkerId, contract.getEngineerId())
                        .le(com.ses.entity.ContractComplianceWorkerSnapshot::getSnapshotAt, asOf)
                        .isNotNull(com.ses.entity.ContractComplianceWorkerSnapshot::getSnapshotAt)
                        .orderByDesc(com.ses.entity.ContractComplianceWorkerSnapshot::getSnapshotAt)
                        .orderByDesc(com.ses.entity.ContractComplianceWorkerSnapshot::getSnapshotVersion)
                        .last("LIMIT 1"));
        return selectWorkerSnapshotAsOf(list, asOf);
    }

    static com.ses.entity.ContractComplianceWorkerSnapshot selectWorkerSnapshotAsOf(
            List<com.ses.entity.ContractComplianceWorkerSnapshot> snapshots, LocalDateTime asOf) {
        if (asOf == null) {
            return null;
        }
        return snapshots.stream()
                .filter(snapshot -> snapshot.getSnapshotAt() != null
                        && !snapshot.getSnapshotAt().isAfter(asOf))
                .max(Comparator.comparing(com.ses.entity.ContractComplianceWorkerSnapshot::getSnapshotAt)
                        .thenComparing(com.ses.entity.ContractComplianceWorkerSnapshot::getSnapshotVersion,
                                Comparator.nullsFirst(Comparator.naturalOrder())))
                .orElse(null);
    }

    // ===== 共通 =====

    private Contract requireVisibleContract(Long contractId) {
        Contract contract = contractService.getById(contractId);
        if (contract == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        dataScopeService.assertAllowedContract(contractId);
        return contract;
    }

    /** compliance menu権限の再チェック（管理者/HR=可、他はcompliance menu、fail-closed）。 */
    private void requireComplianceAccess() {
        String role = SecurityUtils.currentRole();
        MenuCacheService menuCacheService = null;
        try {
            menuCacheService = menuCacheServiceProvider.getIfAvailable();
        } catch (Exception ignored) {
            // fail-closed
        }
        if (!ComplianceAccessControl.canViewCompliance(role, menuCacheService)) {
            throw BusinessException.of(403, "error.accessDenied");
        }
    }

    /** 契約メニュー配下の全ロール（4管理ロール＋営業）を許容する（一覧・download）。 */
    private void requireAnyContractRole() {
        String role = SecurityUtils.currentRole();
        if (!java.util.Set.of("管理者", "HR", "マネージャー", "営業").contains(role)) {
            throw BusinessException.of(403, "error.accessDenied");
        }
    }

    /** 営業は生成・確認不可（writeはfail-closed）。 */
    private void requireWritable() {
        if ("営業".equals(SecurityUtils.currentRole())) {
            throw BusinessException.of(403, "contract.compliance.writeDenied");
        }
    }

    /** download時にviewer roleで適用するmask（営業=LIMITED、マネージャー=MASK、管理者/HR=FULL）。 */
    private String maskLevel() {
        String role = SecurityUtils.currentRole();
        if ("営業".equals(role)) {
            return "LIMITED";
        }
        if ("マネージャー".equals(role)) {
            return "MASK";
        }
        return "FULL";
    }

    @org.springframework.beans.factory.annotation.Value("${spring.jackson.time-zone:#{null}}")
    private String deploymentTimezone;

    private LocalDate resolveAsOf() {
        return LocalDate.now(resolveDeploymentZoneId());
    }

    private java.time.ZoneId resolveDeploymentZoneId() {
        if (!org.springframework.util.StringUtils.hasText(deploymentTimezone)) {
            throw BusinessException.of(409, "compliance.gate.timezoneUnavailable");
        }
        try {
            return java.time.ZoneId.of(deploymentTimezone.trim());
        } catch (Exception e) {
            throw BusinessException.of(409, "compliance.gate.timezoneUnavailable");
        }
    }

    private int templateVersion(String documentType) {
        // 派遣先通知書・就業条件明示書・個別契約書（#1024）と台帳（#1023）は
        // 様式を作り直したため既定は2。
        int defaultVersion = java.util.Set.of(
                ComplianceDocumentGenerator.TYPE_EMPLOYMENT_CONDITIONS,
                ComplianceDocumentGenerator.TYPE_DISPATCH_NOTICE,
                ComplianceDocumentGenerator.TYPE_DISPATCH_LEDGER,
                ComplianceDocumentGenerator.TYPE_INDIVIDUAL_CONTRACT).contains(documentType) ? 2 : 1;
        return systemConfigService.getInt(
                "compliance.template." + documentType + ".version", defaultVersion);
    }

    private String idempotencyKey(Long contractId, String documentType, int templateVersion, String snapshotHash) {
        return "COMPLIANCE:" + contractId + ":" + documentType + ":v" + templateVersion + ":" + snapshotHash;
    }

    private void fillRecipient(DocumentDelivery delivery, Long recipientContactId, Contract contract) {
        if (recipientContactId == null) {
            return;
        }
        CustomerContact contact = customerContactMapper.selectById(recipientContactId);
        if (contact == null) {
            throw BusinessException.of(400, "contract.compliance.invalidContact");
        }
        if (contract.getCustomerId() != null && contact.getCustomerId() != null
                && !contract.getCustomerId().equals(contact.getCustomerId())) {
            throw BusinessException.of(400, "contract.compliance.contactCustomerMismatch");
        }
        delivery.setRecipientContactId(recipientContactId);
        delivery.setRecipientNameSnapshot(contact.getName());
        delivery.setRecipientEmailSnapshot(contact.getEmail());
    }

    private String customerName(Contract contract) {
        if (contract.getCustomerId() == null) {
            return null;
        }
        com.ses.entity.Customer customer = customerMapper.selectById(contract.getCustomerId());
        return customer == null ? null : customer.getCompanyName();
    }

    private void recordAccessLog(Long documentId, Long versionId) {
        try {
            com.ses.entity.DocumentAccessLog accessLog = new com.ses.entity.DocumentAccessLog();
            accessLog.setDocumentId(documentId);
            accessLog.setVersionId(versionId);
            accessLog.setAction("DOWNLOAD");
            accessLog.setUserId(SecurityUtils.currentUserId());
            accessLog.setOccurredAt(LocalDateTime.now());
            documentAccessLogMapper.insert(accessLog);
        } catch (Exception e) {
            log.error("文書アクセス監査ログの記録に失敗したためダウンロードをロールバックします: documentId={} exceptionClass={}",
                    documentId, e.getClass().getName());
            throw new BusinessException(500, "文書アクセス監査ログの記録に失敗しました。", e);
        }
    }

    private Document registerRendition(Contract contract, String documentType, int templateVersion, String snapshotHash,
                                       com.ses.entity.ContractComplianceWorkerSnapshot workerSnapshot,
                                       String renditionLevel, byte[] pdf) {
        return registerRendition(contract, documentType, templateVersion, snapshotHash,
                workerSnapshot, renditionLevel, pdf, "", "");
    }

    private Document registerRendition(Contract contract, String documentType, int templateVersion, String snapshotHash,
                                       com.ses.entity.ContractComplianceWorkerSnapshot workerSnapshot,
                                       String renditionLevel, byte[] pdf, String treatmentHash,
                                       String ledgerHash) {
        boolean statement = ComplianceDocumentGenerator.isTreatmentStatement(documentType);
        boolean ledger = ComplianceDocumentGenerator.TYPE_DISPATCH_LEDGER.equals(documentType);
        com.ses.dto.document.DocumentRegisterRequest registerRequest =
                com.ses.dto.document.DocumentRegisterRequest.builder()
                        .documentType(documentType)
                        .direction("DISPATCH_LEDGER".equals(documentType) ? "INTERNAL" : "OUTGOING")
                        .title(messageSource.getMessage("doc.title." + documentType,
                                null, documentType, java.util.Locale.JAPANESE))
                        .counterpartyType(statement || ledger ? "INTERNAL" : "CUSTOMER")
                        .counterpartyId(statement || ledger ? null : contract.getCustomerId())
                        .counterpartyNameSnapshot(statement || ledger ? null : customerName(contract))
                        .transactionDate(java.time.LocalDate.now())
                        .sourceType("COMPLIANCE_DELIVERY_RENDITION")
                        .businessKey("COMPLIANCE:" + contract.getId() + ":" + documentType + ":" + renditionLevel)
                        // worker snapshot が変われば profile が同じでも新しい版にする（#1021。
                        // 含めないと雇用期間の変更後も古いPDFが再利用される）。
                        // version_discriminator は VARCHAR(100) のため2つの hash は合成して入れる。
                        .versionDiscriminator("v" + templateVersion + ":"
                                + sha256Hex(snapshotHash + ":"
                                + (workerSnapshot == null ? "ABSENT" : workerSnapshot.getSnapshotHash())
                                + ":" + (treatmentHash == null ? "" : treatmentHash)
                                + ":" + (ledgerHash == null ? "" : ledgerHash))
                                + ":" + renditionLevel)
                        .originalName(documentType + "-" + contract.getId() + "-" + renditionLevel + ".pdf")
                        .contentType("application/pdf")
                        // 明示書は本人の文書として要員へ紐付ける（本人だけが取れる判定に使う、#1026）。
                        .targetType(statement && contract.getEngineerId() != null ? "ENGINEER" : "CONTRACT")
                        .targetId(statement && contract.getEngineerId() != null
                                ? contract.getEngineerId() : contract.getId())
                        .build();
        return documentService.registerGenerated(registerRequest, new ByteArrayInputStream(pdf));
    }

    private String sha256HexBytes(byte[] data) {
        if (data == null) {
            return "";
        }
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(data);
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 calculation failed", e);
        }
    }

    private String sha256Hex(String text) {
        return sha256HexBytes(text == null ? new byte[0] : text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private String recipientHash(Long contactId, Contract contract) {
        if (contactId == null) {
            return sha256Hex("NO_RECIPIENT");
        }
        CustomerContact contact = customerContactMapper.selectById(contactId);
        if (contact == null) {
            return sha256Hex("CONTACT_" + contactId);
        }
        return sha256Hex(contact.getName() + ":" + contact.getEmail());
    }

    /**
     * 派遣元の印字値のhash（#1020）。snapshotに固定した名称・住所・代表者に加え、
     * 派遣元事業所（名称・住所・電話）と許可番号も含め、変われば別の帳票として生成する。
     */
    private String companyConfigHash(ContractComplianceSnapshot snapshot) {
        return sha256Hex(String.join(":",
                nullToEmpty(snapshot.getPartyName()),
                nullToEmpty(snapshot.getPartyAddress()),
                nullToEmpty(snapshot.getPartyRepresentative()),
                nullToEmpty(snapshot.getDispatchOfficeName()),
                nullToEmpty(snapshot.getDispatchOfficeAddress()),
                nullToEmpty(snapshot.getDispatchOfficePhone()),
                nullToEmpty(snapshot.getDispatchLicenseNumber())));
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    /** 外部確認の採用が無い、または今は有効でない時は、本番用の帳票を作らせない。 */
    private com.ses.entity.ComplianceExternalReviewAdoptionEvent requireExternalReviewAdopted(
            com.ses.entity.ComplianceMappingVersion activeMapping, LocalDate asOf) {
        com.ses.entity.ComplianceExternalReviewAdoptionEvent latestAdoption =
                adoptionEventMapper.selectLatestAdoptionByMapping(tenantId(), activeMapping.getId());
        if (latestAdoption == null) {
            throw BusinessException.of(409, "compliance.gate.externalReviewIncomplete");
        }
        boolean qualificationRequired = false;
        boolean activeStatusRequired = false;
        com.ses.entity.ComplianceExternalReviewerVerificationEvent authorshipVerification =
                verificationEventMapper.selectByTenantAndId(tenantId(), latestAdoption.getAuthorshipVerificationEventId());
        if (authorshipVerification != null) {
            List<com.ses.entity.ComplianceMappingReviewRequirementType> frozenTypes = requirementTypeMapper.selectList(
                    new LambdaQueryWrapper<com.ses.entity.ComplianceMappingReviewRequirementType>()
                            .eq(com.ses.entity.ComplianceMappingReviewRequirementType::getTenantId, tenantId())
                            .eq(com.ses.entity.ComplianceMappingReviewRequirementType::getReviewerTypeId,
                                    authorshipVerification.getReviewerTypeId()));
            for (com.ses.entity.ComplianceMappingReviewRequirementType frozen : frozenTypes) {
                if (Integer.valueOf(1).equals(frozen.getCredentialRequiredSnapshot())) {
                    qualificationRequired = true;
                    activeStatusRequired = true;
                }
            }
        }
        gateEvaluationService.adopt(tenantId(), latestAdoption.getReviewChainId(), activeMapping, asOf,
                qualificationRequired, activeStatusRequired);
        return latestAdoption;
    }

    private String computeGateSnapshotHash(com.ses.entity.ComplianceMappingVersion activeMapping, LocalDate asOf,
                                           Long workplaceId, com.ses.entity.ComplianceResponsibleAssignment assignment,
                                           com.ses.entity.ComplianceMappingApprovalEvent approvalEvent, LocalDateTime gateEvaluatedAt) {
        StringBuilder payload = new StringBuilder();
        payload.append("mapping_id=").append(activeMapping.getId()).append('\n');
        payload.append("mapping_version=").append(activeMapping.getMappingVersion()).append('\n');
        payload.append("mapping_hash=").append(activeMapping.getMappingHash()).append('\n');
        payload.append("review_policy_hash=").append(activeMapping.getReviewPolicyHash()).append('\n');
        payload.append("workplace_id=").append(workplaceId).append('\n');
        payload.append("assignment_id=").append(assignment.getId()).append('\n');
        payload.append("assignment_user_id=").append(assignment.getUserId()).append('\n');
        payload.append("assignment_effective_from=").append(assignment.getEffectiveFrom()).append('\n');
        payload.append("assignment_effective_to=").append(assignment.getEffectiveTo()).append('\n');
        payload.append("approval_event_id=").append(approvalEvent.getId()).append('\n');
        payload.append("approval_event_action=").append(approvalEvent.getAction()).append('\n');
        payload.append("approval_event_occurred_at=").append(approvalEvent.getOccurredAt()).append('\n');

        List<com.ses.entity.ComplianceMappingReviewRequirementGroup> groups = requirementGroupMapper.selectList(
                new LambdaQueryWrapper<com.ses.entity.ComplianceMappingReviewRequirementGroup>()
                        .eq(com.ses.entity.ComplianceMappingReviewRequirementGroup::getTenantId, tenantId())
                        .eq(com.ses.entity.ComplianceMappingReviewRequirementGroup::getMappingId, activeMapping.getId()));
        List<Long> groupIds = groups.stream().map(com.ses.entity.ComplianceMappingReviewRequirementGroup::getId).toList();
        List<com.ses.entity.ComplianceMappingReviewRequirementType> types = groupIds.isEmpty() ? List.of() :
                requirementTypeMapper.selectList(
                        new LambdaQueryWrapper<com.ses.entity.ComplianceMappingReviewRequirementType>()
                                .eq(com.ses.entity.ComplianceMappingReviewRequirementType::getTenantId, tenantId())
                                .in(com.ses.entity.ComplianceMappingReviewRequirementType::getRequirementGroupId, groupIds));

        // §4-8/10/11: gateはComplianceGateEvaluationService（APPROVED adoption event・adopted_at, id reducer）のみ採用。
        // 旧ComplianceExternalReviewEvaluator（self-declared hash・latest evidence・旧APPROVED直接採用）はgate正本から除外。
        // gate snapshotへadopted external review IDs・verification event IDs・全evidence version ID/hashを含める（§4-11）。
        com.ses.entity.ComplianceExternalReviewAdoptionEvent latestAdoption =
                requireExternalReviewAdopted(activeMapping, asOf);
        payload.append("adoption_event_id=").append(latestAdoption.getId()).append('\n');
        payload.append("adoption_action=").append(latestAdoption.getAction()).append('\n');
        payload.append("adoption_review_chain_id=").append(latestAdoption.getReviewChainId()).append('\n');
        payload.append("adoption_identity_verification_id=").append(latestAdoption.getIdentityVerificationEventId()).append('\n');
        payload.append("adoption_qualification_verification_id=").append(latestAdoption.getQualificationVerificationEventId()).append('\n');
        payload.append("adoption_active_status_verification_id=").append(latestAdoption.getActiveStatusVerificationEventId()).append('\n');
        payload.append("adoption_authorship_verification_id=").append(latestAdoption.getAuthorshipVerificationEventId()).append('\n');
        payload.append("adoption_evidence_version_id=").append(latestAdoption.getEvidenceDocumentVersionId()).append('\n');
        payload.append("adoption_evidence_hash=").append(latestAdoption.getEvidenceDocumentHash()).append('\n');

        payload.append("gate_evaluated_at=").append(gateEvaluatedAt).append('\n');
        return sha256Hex(payload.toString());
    }

    private String computeRenderInputHash(Long profileSnapshotId, String profileSnapshotHash,
                                         Long workerSnapshotId, String workerSnapshotHash,
                                         Long workplaceId, String recipientHash, String configHash,
                                         String documentType, int templateVersion, String fieldMaskHash,
                                         LocalDateTime deliveredAt, String ledgerHash) {
        StringBuilder payload = new StringBuilder();
        payload.append("profile_snapshot_id=").append(profileSnapshotId).append('\n');
        payload.append("profile_snapshot_hash=").append(profileSnapshotHash).append('\n');
        payload.append("worker_snapshot_id=").append(workerSnapshotId == null ? "NULL" : workerSnapshotId).append('\n');
        payload.append("worker_snapshot_hash=").append(workerSnapshotHash == null ? "ABSENT" : workerSnapshotHash).append('\n');
        payload.append("workplace_id=").append(workplaceId).append('\n');
        payload.append("recipient_display_hash=").append(recipientHash).append('\n');
        payload.append("company_config_hash=").append(configHash).append('\n');
        payload.append("document_type=").append(documentType).append('\n');
        payload.append("template_version=").append(templateVersion).append('\n');
        payload.append("field_mask_policy_hash=").append(fieldMaskHash).append('\n');
        payload.append("render_engine_version=1.0.0\n");
        if (ledgerHash != null && !ledgerHash.isEmpty()) {
            payload.append("ledger_content_hash=").append(ledgerHash).append('\n');
        }
        payload.append("delivered_at=").append(deliveredAt).append('\n');
        return sha256Hex(payload.toString());
    }

    private String computeDeliveryBusinessKey(Long contractId, String documentType, int templateVersion,
                                               Long profileSnapshotId, String profileSnapshotHash,
                                               Long workerSnapshotId, String workerSnapshotHash,
                                               Long workplaceId, String recipientHash, String configHash,
                                               Long mappingVersionId, String mappingVersion,
                                               String mappingHash, String reviewPolicyHash,
                                               Long approvalEventId, String fieldMaskHash,
                                               String ledgerHash) {
        String workerHashOrAbsent = (workerSnapshotId != null && workerSnapshotHash != null)
                ? workerSnapshotHash : "ABSENT";
        String workerIdStr = workerSnapshotId != null ? String.valueOf(workerSnapshotId) : "NULL";
        String approvalIdStr = approvalEventId != null ? String.valueOf(approvalEventId) : "NULL";
        String payload = String.format("%s,%d,%s,%d,%d,%s,%s,%s,%d,%s,%s,%d,%s,%s,%s,%s,,,,,%s,1.0.0",
                "default", contractId, documentType, templateVersion,
                profileSnapshotId, profileSnapshotHash,
                workerIdStr, workerHashOrAbsent,
                workplaceId,
                recipientHash == null ? "" : recipientHash,
                configHash == null ? "" : configHash,
                mappingVersionId == null ? 0 : mappingVersionId,
                mappingVersion == null ? "" : mappingVersion,
                mappingHash == null ? "" : mappingHash,
                reviewPolicyHash == null ? "" : reviewPolicyHash,
                approvalIdStr,
                fieldMaskHash == null ? "" : fieldMaskHash);
        if (ledgerHash != null && !ledgerHash.isEmpty()) {
            payload = payload + ",ledger=" + ledgerHash;
        }
        return sha256Hex(payload);
    }


    // ===== 雇入れ時の待遇明示書（#1026。契約なしで要員だけで作る） =====

    @Override
    public List<ComplianceDocumentDeliveryDto> listHiringTreatmentStatements(Long engineerId) {
        assertHiringStatementViewer(engineerId);
        return deliveryMapper.selectList(new LambdaQueryWrapper<DocumentDelivery>()
                        .eq(DocumentDelivery::getEngineerId, engineerId)
                        .eq(DocumentDelivery::getDocumentType,
                                ComplianceDocumentGenerator.TYPE_HIRING_TREATMENT)
                        .orderByDesc(DocumentDelivery::getId))
                .stream().map(this::toDto).toList();
    }

    /**
     * 雇入れ時の明示書を生成して交付記録を作る。
     * 契約が決まる前に渡すため契約は要らないが、生成前の確認は外さない:
     * 有効なmappingと未取消の承認、hashの再照合、必須項目の充足を確かめる。
     * 就業事業所が無いため責任者割当の確認は対象外とし、その旨を残留として報告する。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public ComplianceDocumentDeliveryDto generateHiringTreatmentStatement(
            Long engineerId, ComplianceDocumentGenerateRequest request) {
        com.ses.service.compliance.TreatmentAccess.assertAdminOrHr();
        dataScopeService.assertAllowedEngineer(engineerId);
        com.ses.entity.Engineer engineer = engineerId == null ? null : engineerMapper.selectById(engineerId);
        if (engineer == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        String deliveryMethod = request == null ? null : request.getDeliveryMethod();
        if (deliveryMethod == null || !DELIVERY_METHODS.contains(deliveryMethod)) {
            throw BusinessException.of(400, "contract.compliance.invalidDeliveryMethod");
        }
        ComplianceDocumentGenerator.TreatmentStatementData treatment = hiringTreatmentData(engineerId);
        requireHiringTreatmentComplete(treatment);
        assertMappingGateForHiring();

        int templateVersion = templateVersion(ComplianceDocumentGenerator.TYPE_HIRING_TREATMENT);
        String treatmentHash = sha256Hex(treatment.toString());
        String businessKey = sha256Hex("HIRING_TREATMENT:" + engineerId + ":v" + templateVersion
                + ":" + treatmentHash);
        DocumentDelivery existing = deliveryMapper.selectOne(new LambdaQueryWrapper<DocumentDelivery>()
                .eq(DocumentDelivery::getDeliveryBusinessKey, businessKey)
                .last("LIMIT 1"));
        if (existing != null && "READY".equals(existing.getGenerationState())) {
            return toDto(existing);
        }

        Contract pseudoContract = new Contract();
        pseudoContract.setEngineerId(engineerId);
        String renditionGroupId = java.util.UUID.randomUUID().toString();
        Document fullDoc = null;
        DocumentVersion fullVersion = null;
        DocumentVersion maskVersion = null;
        DocumentVersion limitedVersion = null;
        for (String level : List.of("FULL", "MASK", "LIMITED")) {
            byte[] pdf = documentGenerator.toPdf(documentGenerator.build(
                    pseudoContract, null, ComplianceDocumentGenerator.TYPE_HIRING_TREATMENT,
                    level, engineer.getFullName(), null, false, treatment), messageSource);
            Document doc = registerHiringRendition(engineer, templateVersion, treatmentHash, level, pdf);
            documentService.confirmIfDraft(doc.getId());
            DocumentVersion version = documentVersionMapper.findLatestByDocumentId(doc.getId());
            if ("FULL".equals(level)) {
                fullDoc = doc;
                fullVersion = version;
            } else if ("MASK".equals(level)) {
                maskVersion = version;
            } else {
                limitedVersion = version;
            }
        }

        DocumentDelivery delivery = new DocumentDelivery();
        delivery.setTenantId(tenantId());
        delivery.setEngineerId(engineerId);
        delivery.setDocumentId(fullDoc.getId());
        delivery.setDocumentType(ComplianceDocumentGenerator.TYPE_HIRING_TREATMENT);
        delivery.setTemplateVersion(String.valueOf(templateVersion));
        delivery.setSnapshotHash(treatmentHash);
        delivery.setRecipientNameSnapshot(engineer.getFullName());
        delivery.setDeliveryMethod(deliveryMethod);
        delivery.setDeliveryStatus("DELIVERED");
        delivery.setDeliveredAt(LocalDateTime.now().withNano(0));
        delivery.setIdempotencyKey(businessKey);
        delivery.setDeliveryBusinessKey(businessKey);
        delivery.setGenerationState("READY");
        delivery.setRenditionGroupId(renditionGroupId);
        delivery.setFullDocumentVersionId(fullVersion == null ? null : fullVersion.getId());
        delivery.setFullDocumentSha256(fullVersion == null ? null : fullVersion.getSha256());
        delivery.setMaskDocumentVersionId(maskVersion == null ? null : maskVersion.getId());
        delivery.setMaskDocumentSha256(maskVersion == null ? null : maskVersion.getSha256());
        delivery.setLimitedDocumentVersionId(limitedVersion == null ? null : limitedVersion.getId());
        delivery.setLimitedDocumentSha256(limitedVersion == null ? null : limitedVersion.getSha256());
        delivery.setRenderEngineVersion("1.0.0");
        try {
            deliveryMapper.insert(delivery);
        } catch (DuplicateKeyException e) {
            DocumentDelivery concurrent = deliveryMapper.selectOne(
                    new LambdaQueryWrapper<DocumentDelivery>()
                            .eq(DocumentDelivery::getDeliveryBusinessKey, businessKey)
                            .last("LIMIT 1"));
            if (concurrent != null) {
                return toDto(concurrent);
            }
            throw e;
        }
        return toDto(delivery);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ComplianceDocumentDeliveryDto confirmHiringTreatmentStatement(
            Long engineerId, Long deliveryId, String note) {
        com.ses.service.compliance.TreatmentAccess.assertAdminOrHr();
        DocumentDelivery delivery = requireHiringDelivery(engineerId, deliveryId);
        if (delivery.getConfirmedAt() != null) {
            return toDto(delivery);
        }
        delivery.setConfirmedAt(LocalDateTime.now());
        delivery.setConfirmationNote(note);
        if (deliveryMapper.updateById(delivery) == 0) {
            throw BusinessException.of(409, "contract.compliance.versionConflict");
        }
        return toDto(delivery);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public byte[] downloadHiringTreatmentStatement(Long engineerId, Long deliveryId) {
        assertHiringStatementViewer(engineerId);
        DocumentDelivery delivery = requireHiringDelivery(engineerId, deliveryId);
        if (delivery.getGenerationState() != null && !"READY".equals(delivery.getGenerationState())) {
            throw BusinessException.of(409, "contract.compliance.versionConflict");
        }
        DocumentVersion version = delivery.getFullDocumentVersionId() == null
                ? documentVersionMapper.findLatestByDocumentId(delivery.getDocumentId())
                : documentVersionMapper.selectById(delivery.getFullDocumentVersionId());
        if (version == null || !"CLEAN".equals(version.getScanStatus())) {
            throw BusinessException.of(403, "error.file.scanNotReady");
        }
        recordAccessLog(delivery.getDocumentId(), version.getId());
        try {
            byte[] pdfBytes = documentStorage.readAll(version.getStorageKey());
            if (pdfBytes == null || pdfBytes.length == 0) {
                throw BusinessException.of(404, "error.scope.notFound");
            }
            if (version.getSha256() != null && !version.getSha256().isBlank()
                    && !version.getSha256().equalsIgnoreCase(sha256HexBytes(pdfBytes))) {
                throw BusinessException.of(500, "error.file.readFailed");
            }
            return pdfBytes;
        } catch (BusinessException be) {
            throw be;
        } catch (Exception e) {
            throw BusinessException.of(500, "error.file.readFailed");
        }
    }

    /** 本人の明示書は本人だけ（管理者・HRは全件）。マネージャー・営業・他の要員は403。 */
    private void assertHiringStatementViewer(Long engineerId) {
        if (com.ses.service.compliance.TreatmentAccess.isAdminOrHr()) {
            dataScopeService.assertAllowedEngineer(engineerId);
            return;
        }
        if ("要員".equals(SecurityUtils.currentRole()) && engineerAccountLinkService != null) {
            Long ownEngineerId = engineerAccountLinkService
                    .findEngineerIdByUserId(SecurityUtils.currentUserId());
            if (engineerId != null && engineerId.equals(ownEngineerId)) {
                return;
            }
        }
        throw BusinessException.of(403, "error.forbidden");
    }

    private DocumentDelivery requireHiringDelivery(Long engineerId, Long deliveryId) {
        DocumentDelivery delivery = deliveryId == null ? null : deliveryMapper.selectById(deliveryId);
        if (delivery == null || !java.util.Objects.equals(engineerId, delivery.getEngineerId())
                || !ComplianceDocumentGenerator.TYPE_HIRING_TREATMENT.equals(delivery.getDocumentType())) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        return delivery;
    }

    private Document registerHiringRendition(com.ses.entity.Engineer engineer, int templateVersion,
                                             String treatmentHash, String renditionLevel, byte[] pdf) {
        com.ses.dto.document.DocumentRegisterRequest registerRequest =
                com.ses.dto.document.DocumentRegisterRequest.builder()
                        .documentType(ComplianceDocumentGenerator.TYPE_HIRING_TREATMENT)
                        .direction("OUTGOING")
                        .title(messageSource.getMessage(
                                "doc.title." + ComplianceDocumentGenerator.TYPE_HIRING_TREATMENT,
                                null, ComplianceDocumentGenerator.TYPE_HIRING_TREATMENT,
                                java.util.Locale.JAPANESE))
                        .counterpartyType("INTERNAL")
                        .transactionDate(LocalDate.now())
                        .sourceType("COMPLIANCE_DELIVERY_RENDITION")
                        .businessKey("COMPLIANCE:HIRING:" + engineer.getId() + ":"
                                + ComplianceDocumentGenerator.TYPE_HIRING_TREATMENT + ":" + renditionLevel)
                        .versionDiscriminator("v" + templateVersion + ":" + treatmentHash
                                + ":" + renditionLevel)
                        .originalName(ComplianceDocumentGenerator.TYPE_HIRING_TREATMENT
                                + "-" + engineer.getId() + "-" + renditionLevel + ".pdf")
                        .contentType("application/pdf")
                        .targetType("ENGINEER")
                        .targetId(engineer.getId())
                        .build();
        return documentService.registerGenerated(registerRequest, new ByteArrayInputStream(pdf));
    }

    /** 雇入れ時明示書の生成前確認（有効なmapping・未取消の承認・hash再照合）。 */
    private void assertMappingGateForHiring() {
        LocalDate asOf = resolveAsOf();
        com.ses.entity.ComplianceMappingVersion activeMapping = mappingVersionMapper == null ? null
                : mappingVersionMapper.selectOne(
                        new LambdaQueryWrapper<com.ses.entity.ComplianceMappingVersion>()
                                .eq(com.ses.entity.ComplianceMappingVersion::getTenantId, tenantId())
                                .eq(com.ses.entity.ComplianceMappingVersion::getMappingCode, "G2-MAPPING")
                                .eq(com.ses.entity.ComplianceMappingVersion::getStatus, "ACTIVE")
                                .eq(com.ses.entity.ComplianceMappingVersion::getActiveSlot, 1)
                                .last("LIMIT 1"));
        if (activeMapping == null
                || (activeMapping.getEffectiveFrom() != null && asOf.isBefore(activeMapping.getEffectiveFrom()))
                || (activeMapping.getEffectiveTo() != null && asOf.isAfter(activeMapping.getEffectiveTo()))) {
            throw BusinessException.of(409, "compliance.gate.invalidTransition");
        }
        boolean approved = false;
        if (approvalEventMapper != null) {
            List<com.ses.entity.ComplianceMappingApprovalEvent> approvals =
                    approvalEventMapper.selectByMapping(tenantId(), activeMapping.getId(), "APPROVE");
            if (approvals != null) {
                for (com.ses.entity.ComplianceMappingApprovalEvent app : approvals) {
                    if (approvalEventMapper.countSubsequentRevokes(
                            tenantId(), activeMapping.getId(), app.getId()) == 0) {
                        approved = true;
                    }
                }
            }
        }
        if (!approved) {
            throw BusinessException.of(409, "compliance.gate.approvalRevoked");
        }
        requireExternalReviewAdopted(activeMapping, asOf);
        if (canonicalizer != null) {
            List<com.ses.entity.ComplianceMappingSource> sources = mappingSourceMapper == null
                    ? List.of() : mappingSourceMapper.selectList(
                            new LambdaQueryWrapper<com.ses.entity.ComplianceMappingSource>()
                                    .eq(com.ses.entity.ComplianceMappingSource::getMappingId,
                                            activeMapping.getId()));
            if (!canonicalizer.computeMappingHash(activeMapping, sources)
                    .equals(activeMapping.getMappingHash())) {
                throw BusinessException.of(409, "compliance.gate.policyHashMismatch");
            }
        }
    }

    // ===== 明示書の待遇の値（#1026） =====

    /** 雇入れ時の値。要員の雇用条件（適用中の行）と協定台帳から組み立てる。 */
    private ComplianceDocumentGenerator.TreatmentStatementData hiringTreatmentData(Long engineerId) {
        com.ses.entity.Engineer engineer = engineerId == null ? null : engineerMapper.selectById(engineerId);
        com.ses.entity.EngineerDispatchEmployment employment = applicableEmployment(engineerId, LocalDate.now());
        String employerName = null;
        if (issuerProfileService != null) {
            // 雇用主は要員の所属法人。法人のプロフィールが無いときだけ設定値へ落ちる。
            com.ses.dto.form.IssuerSnapshot issuer = issuerProfileService.resolve(
                    engineer == null ? null : engineer.getLegalEntityId(), null);
            employerName = issuer == null ? null : issuer.legalName();
        }
        return new ComplianceDocumentGenerator.TreatmentStatementData(
                engineer == null ? null : engineer.getFullName(),
                employerName,
                null,
                employment == null ? null : employment.getAgreementTargetFlag(),
                laborAgreementValidTo(employment == null ? null : employment.getLaborAgreementId()),
                employment == null ? null : employment.getSalaryRaiseFlag(),
                employment == null ? null : employment.getRetirementAllowanceFlag(),
                employment == null ? null : employment.getBonusFlag(),
                employment == null ? null : employment.getWageDeterminationDetail(),
                employment == null ? null : employment.getLeaveDetail(),
                employment == null ? null : employment.getComplaintHandlingDetail(),
                employment == null ? null : employment.getExplanationContactDetail());
    }

    /** 派遣時の値。方式と協定対象は契約profile、待遇の値は雇用条件から組み立てる。 */
    private ComplianceDocumentGenerator.TreatmentStatementData dispatchTreatmentData(
            Contract contract, ContractComplianceProfile profile, ContractComplianceSnapshot snapshot) {
        com.ses.entity.Engineer engineer = contract.getEngineerId() == null ? null
                : engineerMapper.selectById(contract.getEngineerId());
        LocalDate asOf = profile != null && profile.getDispatchPeriodStart() != null
                ? profile.getDispatchPeriodStart() : LocalDate.now();
        com.ses.entity.EngineerDispatchEmployment employment =
                applicableEmployment(contract.getEngineerId(), asOf);
        String explanationContact = employment == null ? null : employment.getExplanationContactDetail();
        if (explanationContact == null || explanationContact.isBlank()) {
            // 申出先が雇用条件に無ければ派遣元責任者を出す（どちらも無ければ必須不足で止める）。
            explanationContact = profile == null || profile.getDispatchResponsibleName() == null
                    ? null
                    : profile.getDispatchResponsibleName()
                            + (profile.getDispatchResponsibleDepartment() == null ? ""
                                    : "（" + profile.getDispatchResponsibleDepartment() + "）")
                            + (profile.getDispatchResponsiblePhone() == null ? ""
                                    : " " + profile.getDispatchResponsiblePhone());
        }
        LocalDate agreementValidTo = snapshot == null ? null : snapshot.getLaborAgreementValidTo();
        if (agreementValidTo == null && profile != null) {
            agreementValidTo = laborAgreementValidTo(profile.getLaborAgreementId());
        }
        return new ComplianceDocumentGenerator.TreatmentStatementData(
                engineer == null ? null : engineer.getFullName(),
                snapshot == null ? null : snapshot.getPartyName(),
                profile == null ? null : profile.getTreatmentScheme(),
                profile == null ? null : profile.getAgreementTargetFlag(),
                agreementValidTo,
                employment == null ? null : employment.getSalaryRaiseFlag(),
                employment == null ? null : employment.getRetirementAllowanceFlag(),
                employment == null ? null : employment.getBonusFlag(),
                employment == null ? null : employment.getWageDeterminationDetail(),
                employment == null ? null : employment.getLeaveDetail(),
                employment == null ? null : employment.getComplaintHandlingDetail(),
                explanationContact);
    }

    /** 基準日に適用される雇用条件の行（無ければ基準日以前で最新の行）。 */
    private com.ses.entity.EngineerDispatchEmployment applicableEmployment(Long engineerId, LocalDate asOf) {
        if (engineerId == null || dispatchEmploymentMapper == null) {
            return null;
        }
        List<com.ses.entity.EngineerDispatchEmployment> rows = dispatchEmploymentMapper.selectList(
                new LambdaQueryWrapper<com.ses.entity.EngineerDispatchEmployment>()
                        .eq(com.ses.entity.EngineerDispatchEmployment::getEngineerId, engineerId)
                        .orderByDesc(com.ses.entity.EngineerDispatchEmployment::getValidFrom)
                        .orderByDesc(com.ses.entity.EngineerDispatchEmployment::getId));
        for (com.ses.entity.EngineerDispatchEmployment row : rows) {
            if (!row.getValidFrom().isAfter(asOf)
                    && (row.getValidTo() == null || !row.getValidTo().isBefore(asOf))) {
                return row;
            }
        }
        return rows.stream().filter(r -> !r.getValidFrom().isAfter(asOf)).findFirst().orElse(null);
    }

    private LocalDate laborAgreementValidTo(Long laborAgreementId) {
        if (laborAgreementId == null || laborAgreementMapper == null) {
            return null;
        }
        com.ses.entity.LaborAgreement agreement = laborAgreementMapper.selectById(laborAgreementId);
        return agreement == null ? null : agreement.getValidTo();
    }

    /** 雇入れ時の必須項目が空なら本番帳票を作らない（不足項目名を出す）。 */
    private void requireHiringTreatmentComplete(
            ComplianceDocumentGenerator.TreatmentStatementData t) {
        List<String> missing = new ArrayList<>();
        if (t.workerName() == null || t.workerName().isBlank()) missing.add("WORKER_NAME");
        if (t.employerName() == null || t.employerName().isBlank()) missing.add("EMPLOYER_NAME");
        if (t.salaryRaiseFlag() == null) missing.add("SALARY_RAISE");
        if (t.retirementAllowanceFlag() == null) missing.add("RETIREMENT_ALLOWANCE");
        if (t.bonusFlag() == null) missing.add("BONUS");
        if (t.agreementTargetFlag() == null) missing.add("AGREEMENT_TARGET");
        if (Integer.valueOf(1).equals(t.agreementTargetFlag()) && t.agreementValidTo() == null) {
            missing.add("AGREEMENT_VALID_TO");
        }
        if (t.complaintHandlingDetail() == null || t.complaintHandlingDetail().isBlank()) {
            missing.add("COMPLAINT_HANDLING");
        }
        if (t.explanationContactDetail() == null || t.explanationContactDetail().isBlank()) {
            missing.add("EXPLANATION_CONTACT");
        }
        if (!missing.isEmpty()) {
            throw BusinessException.of(400, "contract.compliance.missingTreatmentStatementItems",
                    String.join(",", missing));
        }
    }

    /** 派遣時の必須項目（方式で変わる）が空なら本番帳票を作らない。 */
    private void requireDispatchTreatmentComplete(
            ComplianceDocumentGenerator.TreatmentStatementData t) {
        List<String> missing = new ArrayList<>();
        if (t.workerName() == null || t.workerName().isBlank()) missing.add("WORKER_NAME");
        if (!com.ses.service.compliance.TreatmentScheme.isKnown(t.treatmentScheme())) {
            missing.add("TREATMENT_SCHEME");
        }
        if (t.agreementTargetFlag() == null) missing.add("AGREEMENT_TARGET");
        if (Integer.valueOf(1).equals(t.agreementTargetFlag()) && t.agreementValidTo() == null) {
            missing.add("AGREEMENT_VALID_TO");
        }
        if (com.ses.service.compliance.TreatmentScheme.CLIENT_EQUAL_BALANCED.equals(t.treatmentScheme())) {
            if (t.wageDeterminationDetail() == null || t.wageDeterminationDetail().isBlank()) {
                missing.add("WAGE_DETERMINATION");
            }
            if (t.leaveDetail() == null || t.leaveDetail().isBlank()) missing.add("LEAVE");
            if (t.salaryRaiseFlag() == null) missing.add("SALARY_RAISE");
            if (t.retirementAllowanceFlag() == null) missing.add("RETIREMENT_ALLOWANCE");
            if (t.bonusFlag() == null) missing.add("BONUS");
        }
        if (t.explanationContactDetail() == null || t.explanationContactDetail().isBlank()) {
            missing.add("EXPLANATION_CONTACT");
        }
        if (!missing.isEmpty()) {
            throw BusinessException.of(400, "contract.compliance.missingTreatmentStatementItems",
                    String.join(",", missing));
        }
    }


    /**
     * 既に保管済みの台帳を再び「確定して保管」したとき、文書台帳の確定と
     * 保存期限を今の計算へそろえる（期限は延ばす方向だけ、#1023）。
     */
    private void confirmStoredLedger(DocumentDelivery delivery,
                                     com.ses.service.compliance.DispatchLedgerData ledgerData) {
        java.time.LocalDate retentionUntil = ledgerData == null || ledgerData.retention() == null
                ? null : ledgerData.retention().retentionUntil();
        java.util.Set<Long> documentIds = new java.util.LinkedHashSet<>();
        if (delivery.getDocumentId() != null) {
            documentIds.add(delivery.getDocumentId());
        }
        for (Long versionId : new Long[]{delivery.getFullDocumentVersionId(),
                delivery.getMaskDocumentVersionId(), delivery.getLimitedDocumentVersionId()}) {
            if (versionId != null) {
                DocumentVersion version = documentVersionMapper.selectById(versionId);
                if (version != null && version.getDocumentId() != null) {
                    documentIds.add(version.getDocumentId());
                }
            }
        }
        for (Long documentId : documentIds) {
            documentService.confirmWithRetentionUntil(documentId, retentionUntil);
        }
        if (ledgerData != null && ledgerData.retention() != null
                && !java.util.Objects.equals(delivery.getLedgerRetentionDueDate(),
                        ledgerData.retention().dueDate())) {
            delivery.setLedgerRetentionDueDate(ledgerData.retention().dueDate());
            deliveryMapper.updateById(delivery);
        }
    }

    private ComplianceDocumentDeliveryDto toDto(DocumentDelivery delivery) {
        ComplianceDocumentDeliveryDto dto = new ComplianceDocumentDeliveryDto();
        dto.setId(delivery.getId());
        dto.setDocumentId(delivery.getDocumentId());
        dto.setDocumentType(delivery.getDocumentType());
        dto.setTemplateVersion(delivery.getTemplateVersion() == null ? null
                : Integer.valueOf(delivery.getTemplateVersion()));
        dto.setSnapshotHash(delivery.getSnapshotHash());
        dto.setDeliveryMethod(delivery.getDeliveryMethod());
        dto.setDeliveryStatus(delivery.getDeliveryStatus());
        dto.setDeliveredAt(delivery.getDeliveredAt());
        dto.setConfirmedAt(delivery.getConfirmedAt());
        dto.setConfirmationNote(delivery.getConfirmationNote());
        dto.setRecipientNameSnapshot(delivery.getRecipientNameSnapshot());
        dto.setRecipientWishConfirmed(
                Integer.valueOf(1).equals(delivery.getRecipientWishConfirmedFlag()));
        dto.setRecipientWishConfirmedDate(delivery.getRecipientWishConfirmedDate());
        dto.setLedgerRetentionDueDate(delivery.getLedgerRetentionDueDate());
        return dto;
    }
}
