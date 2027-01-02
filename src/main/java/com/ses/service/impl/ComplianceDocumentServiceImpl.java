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
import com.ses.entity.ContractComplianceWorkerSnapshot;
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
        // 待遇明示書（派遣時・雇入れ時）は管理者・HRと本人だけ（#1026）。
        // 契約画面の一覧にも営業・マネージャーには出さない（ダウンロード入口を残さない）。
        boolean canSeeTreatment = com.ses.service.compliance.TreatmentAccess.isAdminOrHr();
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
        return deliveries.stream()
                .filter(delivery -> canSeeTreatment
                        || !ComplianceDocumentGenerator.isTreatmentStatement(delivery.getDocumentType()))
                .map(delivery -> {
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
     * 派遣管理「台帳」タブの一覧（#1023、#1243でページ送り・名前検索・batch化）。
     * 派遣元事業所・無期／有期・派遣先・期間・キーワード（要員名・契約番号・派遣先名）で
     * 絞り、1人（1契約）ずつ出す。管理者・HRだけ。本文は含めない。
     *
     * <p>#1243: 従来は契約1件ごとに profile・要員・派遣先・事業所・雇用条件・
     * 保存期限（履歴全件読み）・最新交付・内容hash（候補snapshot＋台帳組立）で
     * 約10本以上のSQLを発行し、上限500件で打ち切っていた。今は絞り込み材料を
     * IN句でまとめて読み（IDが多いときは1000件ずつ）、ページ分だけを
     * batchで組み立てるため、SQL数は契約件数によらずほぼ一定になる。
     * 権限（管理者・HR、compliance閲覧、dataScope）は従来どおり先に判定し、
     * 絞り込み・ページ送りで範囲外の行が混ざらないようにする。</p>
     */
    @Override
    public com.baomidou.mybatisplus.extension.plugins.pagination.Page<
            com.ses.dto.compliance.DispatchLedgerListDto> listLedgers(
            Long dispatchOfficeId, String employmentTermType, Long customerId,
            LocalDate from, LocalDate to, String keyword, long current, long size) {
        String role = SecurityUtils.currentRole();
        if (!"管理者".equals(role) && !"HR".equals(role)) {
            throw BusinessException.of(403, "error.accessDenied");
        }
        requireComplianceAccess();
        com.baomidou.mybatisplus.extension.plugins.pagination.Page<
                com.ses.dto.compliance.DispatchLedgerListDto> page =
                com.ses.common.util.PageUtils.safePage(current, size, 20L, 100L);

        // キーワードは要員名・契約番号・派遣先名の部分一致（#1243）。
        String kw = keyword == null ? null : keyword.trim();
        List<Long> keywordEngineerIds = List.of();
        List<Long> keywordCustomerIds = List.of();
        if (kw != null && !kw.isEmpty()) {
            String escaped = com.ses.common.util.LikeEscape.escape(kw);
            keywordEngineerIds = engineerMapper.selectList(
                    new LambdaQueryWrapper<com.ses.entity.Engineer>()
                            .select(com.ses.entity.Engineer::getId)
                            .and(wrapper -> wrapper
                                    .like(com.ses.entity.Engineer::getFullName, escaped)
                                    .or().like(com.ses.entity.Engineer::getFullNameKana, escaped)))
                    .stream().map(com.ses.entity.Engineer::getId).toList();
            keywordCustomerIds = customerMapper.selectList(
                    new LambdaQueryWrapper<com.ses.entity.Customer>()
                            .select(com.ses.entity.Customer::getId)
                            .and(wrapper -> wrapper
                                    .like(com.ses.entity.Customer::getCompanyName, escaped)
                                    .or().like(com.ses.entity.Customer::getCompanyNameKana, escaped)))
                    .stream().map(com.ses.entity.Customer::getId).toList();
        }
        boolean hasKeyword = kw != null && !kw.isEmpty();
        List<Long> kwEngineers = keywordEngineerIds;
        List<Long> kwCustomers = keywordCustomerIds;

        // dataScope はSQL側のIN句で先に絞る（空なら1件も出さない。fail-closed）。
        java.util.Set<Long> allowed = dataScopeService.isScoped()
                ? dataScopeService.allowedContractIds() : null;
        if (allowed != null && allowed.isEmpty()) {
            page.setRecords(List.of());
            page.setTotal(0);
            return page;
        }
        LambdaQueryWrapper<Contract> contractQuery = new LambdaQueryWrapper<Contract>()
                .select(Contract::getId, Contract::getContractNo, Contract::getEngineerId,
                        Contract::getCustomerId, Contract::getStartDate, Contract::getEndDate,
                        Contract::getContractType)
                .eq(Contract::getContractType, "派遣")
                .eq(customerId != null, Contract::getCustomerId, customerId)
                .in(allowed != null, Contract::getId,
                        allowed == null ? List.of() : allowed);
        if (hasKeyword) {
            contractQuery.and(wrapper -> {
                wrapper.like(Contract::getContractNo,
                        com.ses.common.util.LikeEscape.escape(kw));
                if (!kwEngineers.isEmpty()) {
                    wrapper.or().in(Contract::getEngineerId, kwEngineers);
                }
                if (!kwCustomers.isEmpty()) {
                    wrapper.or().in(Contract::getCustomerId, kwCustomers);
                }
            });
        }
        List<Contract> contracts = contractService.list(contractQuery
                .orderByDesc(Contract::getStartDate)
                .orderByDesc(Contract::getId));
        if (contracts.isEmpty()) {
            page.setRecords(List.of());
            page.setTotal(0);
            return page;
        }

        // profile・雇用条件は候補契約ぶんをまとめて読む（契約ごとのselectOneをやめる）。
        Map<Long, ContractComplianceProfile> profileByContract = new java.util.HashMap<>();
        for (List<Long> chunk : idChunks(contracts.stream().map(Contract::getId).toList())) {
            for (ContractComplianceProfile profile : profileMapper.selectList(
                    new LambdaQueryWrapper<ContractComplianceProfile>()
                            .select(ContractComplianceProfile::getContractId,
                                    ContractComplianceProfile::getDispatchOfficeId,
                                    ContractComplianceProfile::getWorkplaceId,
                                    ContractComplianceProfile::getWorkplaceUnitId,
                                    ContractComplianceProfile::getDispatchPeriodStart,
                                    ContractComplianceProfile::getDispatchPeriodEnd,
                                    ContractComplianceProfile::getWorkStartMinute,
                                    ContractComplianceProfile::getWorkEndMinute,
                                    ContractComplianceProfile::getBreakStartMinute,
                                    ContractComplianceProfile::getBreakEndMinute)
                            .in(ContractComplianceProfile::getContractId, chunk))) {
                profileByContract.putIfAbsent(profile.getContractId(), profile);
            }
        }
        Map<Long, List<com.ses.entity.EngineerDispatchEmployment>> employmentsByEngineer =
                new java.util.HashMap<>();
        if (dispatchEmploymentMapper != null) {
            List<Long> engineerIds = contracts.stream().map(Contract::getEngineerId)
                    .filter(java.util.Objects::nonNull).distinct().toList();
            for (List<Long> chunk : idChunks(engineerIds)) {
                for (com.ses.entity.EngineerDispatchEmployment row
                        : dispatchEmploymentMapper.selectList(
                        new LambdaQueryWrapper<com.ses.entity.EngineerDispatchEmployment>()
                                .select(com.ses.entity.EngineerDispatchEmployment::getId,
                                        com.ses.entity.EngineerDispatchEmployment::getEngineerId,
                                        com.ses.entity.EngineerDispatchEmployment::getEmploymentTermType,
                                        com.ses.entity.EngineerDispatchEmployment::getEmploymentEndDate,
                                        com.ses.entity.EngineerDispatchEmployment::getValidFrom,
                                        com.ses.entity.EngineerDispatchEmployment::getValidTo)
                                .in(com.ses.entity.EngineerDispatchEmployment::getEngineerId, chunk)
                                .orderByDesc(com.ses.entity.EngineerDispatchEmployment::getValidFrom)
                                .orderByDesc(com.ses.entity.EngineerDispatchEmployment::getId))) {
                    employmentsByEngineer.computeIfAbsent(row.getEngineerId(),
                            key -> new ArrayList<>()).add(row);
                }
            }
        }

        // profile必須・事業所・期間・無期／有期で絞ってからページを切る（総件数を正しく出す）。
        record Candidate(Contract contract, ContractComplianceProfile profile,
                         com.ses.entity.EngineerDispatchEmployment employment,
                         LocalDate dispatchFrom, LocalDate dispatchTo) {
        }
        List<Candidate> candidates = new ArrayList<>();
        for (Contract contract : contracts) {
            ContractComplianceProfile profile = profileByContract.get(contract.getId());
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
            var employment = applicableEmployment(
                    employmentsByEngineer.getOrDefault(contract.getEngineerId(), List.of()),
                    dispatchFrom != null ? dispatchFrom : LocalDate.now());
            String termType = employment == null ? null : employment.getEmploymentTermType();
            if (employmentTermType != null && !employmentTermType.isBlank()
                    && !employmentTermType.equals(termType)) {
                continue;
            }
            candidates.add(new Candidate(contract, profile, employment, dispatchFrom, dispatchTo));
        }
        page.setTotal(candidates.size());
        long offset = (page.getCurrent() - 1) * page.getSize();
        if (offset >= candidates.size()) {
            page.setRecords(List.of());
            return page;
        }
        List<Candidate> pageCandidates = candidates.subList((int) offset,
                (int) Math.min(candidates.size(), offset + page.getSize()));

        // ここからはページ分（最大100件）だけをbatchで組み立てる。
        Map<Long, String> workerNames = new java.util.HashMap<>();
        List<Long> pageEngineerIds = pageCandidates.stream()
                .map(c -> c.contract().getEngineerId())
                .filter(java.util.Objects::nonNull).distinct().toList();
        if (!pageEngineerIds.isEmpty()) {
            engineerMapper.selectBatchIds(pageEngineerIds).forEach(engineer ->
                    workerNames.put(engineer.getId(), engineer.getFullName()));
        }
        Map<Long, String> customerNames = new java.util.HashMap<>();
        List<Long> pageCustomerIds = pageCandidates.stream()
                .map(c -> c.contract().getCustomerId())
                .filter(java.util.Objects::nonNull).distinct().toList();
        if (!pageCustomerIds.isEmpty()) {
            customerMapper.selectBatchIds(pageCustomerIds).forEach(customer ->
                    customerNames.put(customer.getId(), customer.getCompanyName()));
        }
        Map<Long, String> officeNames = new java.util.HashMap<>();
        if (dispatchOfficeMapper != null) {
            List<Long> pageOfficeIds = pageCandidates.stream()
                    .map(c -> c.profile().getDispatchOfficeId())
                    .filter(java.util.Objects::nonNull).distinct().toList();
            if (!pageOfficeIds.isEmpty()) {
                dispatchOfficeMapper.selectBatchIds(pageOfficeIds).forEach(office ->
                        officeNames.put(office.getId(), office.getName()));
            }
        }
        Map<Long, DocumentDelivery> latestByContract = new java.util.HashMap<>();
        for (List<Long> chunk : idChunks(pageCandidates.stream()
                .map(c -> c.contract().getId()).toList())) {
            for (DocumentDelivery delivery : deliveryMapper.selectList(
                    new LambdaQueryWrapper<DocumentDelivery>()
                            .select(DocumentDelivery::getId, DocumentDelivery::getContractId,
                                    DocumentDelivery::getDeliveredAt,
                                    DocumentDelivery::getLedgerContentHash)
                            .in(DocumentDelivery::getContractId, chunk)
                            .eq(DocumentDelivery::getDocumentType,
                                    ComplianceDocumentGenerator.TYPE_DISPATCH_LEDGER)
                            .eq(DocumentDelivery::getGenerationState, "READY")
                            .orderByDesc(DocumentDelivery::getId))) {
                latestByContract.putIfAbsent(delivery.getContractId(), delivery);
            }
        }

        // 保存期限・内容hashの材料（履歴・就業実績・休憩印字値）もページ分をまとめて読む。
        com.ses.service.compliance.DispatchLedgerAssembler.BatchContext ledgerContext =
                ledgerAssembler == null ? null : ledgerAssembler.prepareBatch(
                        pageCandidates.stream().map(Candidate::contract).toList());
        Map<Long, ContractComplianceProfile> pageProfiles = new java.util.HashMap<>();
        pageCandidates.forEach(c -> pageProfiles.put(c.contract().getId(), c.profile()));
        Map<Long, String> breakDetails = snapshotWriter.breakDetailsSnapshots(pageProfiles);
        LocalDate today = LocalDate.now();

        List<com.ses.dto.compliance.DispatchLedgerListDto> result = new ArrayList<>();
        for (Candidate candidate : pageCandidates) {
            Contract contract = candidate.contract();
            ContractComplianceProfile profile = candidate.profile();
            var employment = candidate.employment();
            com.ses.dto.compliance.DispatchLedgerListDto dto =
                    new com.ses.dto.compliance.DispatchLedgerListDto();
            dto.setContractId(contract.getId());
            dto.setContractNo(contract.getContractNo());
            dto.setEngineerId(contract.getEngineerId());
            dto.setWorkerName(workerNames.get(contract.getEngineerId()));
            dto.setCustomerId(contract.getCustomerId());
            dto.setCustomerName(customerNames.get(contract.getCustomerId()));
            dto.setDispatchOfficeId(profile.getDispatchOfficeId());
            dto.setDispatchOfficeName(officeNames.get(profile.getDispatchOfficeId()));
            dto.setEmploymentTermType(employment == null ? null
                    : employment.getEmploymentTermType());
            dto.setDispatchFrom(candidate.dispatchFrom());
            dto.setDispatchTo(candidate.dispatchTo());
            if (ledgerContext != null) {
                var retention = ledgerAssembler.retentionForBatch(ledgerContext, contract, profile,
                        employment == null ? null : employment.getEmploymentEndDate(), today);
                dto.setRetentionDueDate(retention.dueDate());
                dto.setOngoing(retention.ongoingDispatch());
            }
            DocumentDelivery latest = latestByContract.get(contract.getId());
            if (latest != null) {
                dto.setLatestLedgerDeliveryId(latest.getId());
                dto.setLatestLedgerStoredAt(latest.getDeliveredAt());
                if (ledgerContext != null) {
                    // 内容hashは台帳組立が使う項目（派遣期間・就業時刻・休憩）だけが
                    // 効くため、候補snapshot全体（派遣先・事業所・抵触日等の解決で
                    // 契約ごとに複数SQL）を組み立て直さず、profileの現在値から
                    // 同じ項目だけを渡す。保管時のhashと比べる意味は変わらない。
                    ContractComplianceSnapshot hashSnapshot = new ContractComplianceSnapshot();
                    hashSnapshot.setDispatchFrom(profile.getDispatchPeriodStart());
                    hashSnapshot.setDispatchTo(profile.getDispatchPeriodEnd());
                    hashSnapshot.setWorkStartMinute(profile.getWorkStartMinute());
                    hashSnapshot.setWorkEndMinute(profile.getWorkEndMinute());
                    hashSnapshot.setBreakStartMinute(profile.getBreakStartMinute());
                    hashSnapshot.setBreakEndMinute(profile.getBreakEndMinute());
                    hashSnapshot.setBreakDetailsSnapshot(breakDetails.get(contract.getId()));
                    ContractComplianceWorkerSnapshot worker =
                            new ContractComplianceWorkerSnapshot();
                    worker.setEmploymentTo(ledgerWorkerEmploymentEnd(contract, profile,
                            employmentsByEngineer.getOrDefault(contract.getEngineerId(),
                                    List.of()), today));
                    String currentHash = ledgerAssembler.assembleBatch(ledgerContext, contract,
                            profile, hashSnapshot, worker, today, true).contentHash();
                    dto.setContentChangedAfterStored(
                            !currentHash.equals(latest.getLedgerContentHash()));
                }
            }
            result.add(dto);
        }
        page.setRecords(result);
        return page;
    }

    /** IN句を1000件ずつに割る（#1243）。 */
    private static List<List<Long>> idChunks(List<Long> ids) {
        List<List<Long>> chunks = new ArrayList<>();
        for (int i = 0; i < ids.size(); i += 1000) {
            chunks.add(ids.subList(i, Math.min(ids.size(), i + 1000)));
        }
        return chunks;
    }

    /**
     * 台帳hashの保存期限部分に効く雇用終了日（#1243）。
     * 従来の workerSnapshotWriter.assess が選ぶ雇用条件（基準日に有効な行）と
     * 同じ選び方を、batchで読んだ行から純粋に再現する。有期だけ終了日を持ち、
     * 無期・未登録はnull（WorkerSnapshotAssemblerと同じ）。
     */
    private LocalDate ledgerWorkerEmploymentEnd(
            Contract contract, ContractComplianceProfile profile,
            List<com.ses.entity.EngineerDispatchEmployment> rows, LocalDate today) {
        LocalDate start = com.ses.service.compliance.ComplianceWorkerSnapshotWriter
                .dispatchStart(contract, profile);
        if (contract.getEngineerId() == null || start == null) {
            return null;
        }
        var employment = com.ses.service.compliance.WorkerSnapshotAssembler.selectValidAt(rows,
                com.ses.service.compliance.ComplianceWorkerSnapshotWriter
                        .employmentReferenceDate(contract, profile, today));
        if (employment == null
                || !com.ses.entity.EngineerDispatchEmployment.TERM_FIXED_TERM
                        .equals(employment.getEmploymentTermType())) {
            return null;
        }
        return employment.getEmploymentEndDate();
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
            if ("notificationDifferenceDetail".equals(name)) {
                // #1860: 差異は生成のたびに現在値で印字するため、版に残る値ではなく実際に印字した値と比べる
                if (notice && printedDifferenceChanged(delivery, delivered, candidate)) {
                    return true;
                }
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

    /**
     * 派遣先通知書に印字した「個別契約書と違う就業条件」が、今の差異と違うか（#1860）。
     * 印字した差異の hash は交付記録の companyConfigSnapshotHash に入っている（{@link #noticeConfigHash}）。
     * 差異を入れる前（#1089 より前）の交付記録は、印字した値が版の値と同じなので版の値と比べる。
     */
    private boolean printedDifferenceChanged(DocumentDelivery delivery, ContractComplianceSnapshot delivered,
                                             ContractComplianceSnapshot candidate) {
        String current = candidate.getNotificationDifferenceDetail();
        String recorded = delivery.getCompanyConfigSnapshotHash();
        if (recorded == null || recorded.equals(sha256Hex(companyConfigHash(delivered) + ":"))) {
            return !java.util.Objects.equals(delivered.getNotificationDifferenceDetail(), current);
        }
        return !recorded.equals(noticeConfigHash(delivered, current));
    }

    /** 派遣先通知書の交付記録に残す hash（派遣元の情報 + 印字した差異）。 */
    private String noticeConfigHash(ContractComplianceSnapshot snapshot, String printedDifference) {
        return sha256Hex(companyConfigHash(snapshot) + "::" + sha256Hex(nullToEmpty(printedDifference)));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ComplianceDocumentDeliveryDto generate(Long contractId, ComplianceDocumentGenerateRequest request) {
        Contract contract = requireVisibleContract(contractId);
        requireComplianceAccess();
        requireWritable();
        if (request == null || request.getDocumentType() == null
                || !ComplianceDocumentGenerator.DOCUMENT_TYPES.contains(request.getDocumentType())) {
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
        // #1096: 雇用条件の協定対象と契約の印が食い違うまま本番帳票を作らない
        // （雇入れ時の明示書と派遣時の明示書で反対の記載になるため）。
        assertAgreementTargetConsistent(contract, profile);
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
        // #1090: 設定不足の理由と直す場所が分かる文にする（HRは派遣コンプライアンス管理を開けない）。
        if (activeMapping == null) {
            throw BusinessException.of(409, "compliance.gate.mappingMissing");
        }
        if ((activeMapping.getEffectiveFrom() != null && asOf.isBefore(activeMapping.getEffectiveFrom()))
                || (activeMapping.getEffectiveTo() != null && asOf.isAfter(activeMapping.getEffectiveTo()))) {
            throw BusinessException.of(409, "compliance.gate.mappingOutOfPeriod");
        }

        // 2. Active responsible assignment for target workplace
        com.ses.entity.ComplianceResponsibleAssignment activeAssignment = assignmentMapper != null ? assignmentMapper.selectOne(
                new LambdaQueryWrapper<com.ses.entity.ComplianceResponsibleAssignment>()
                        .eq(com.ses.entity.ComplianceResponsibleAssignment::getTenantId, tenantId())
                        .eq(com.ses.entity.ComplianceResponsibleAssignment::getWorkplaceId, workplaceId)
                        .eq(com.ses.entity.ComplianceResponsibleAssignment::getActiveSlot, 1)
                        .last("LIMIT 1")) : null;
        if (activeAssignment == null) {
            throw BusinessException.of(409, "compliance.gate.assignmentMissing");
        }
        LocalDate asgFrom = activeAssignment.getEffectiveFrom() == null ? null : activeAssignment.getEffectiveFrom().toLocalDate();
        LocalDate asgTo = activeAssignment.getEffectiveTo() == null ? null : activeAssignment.getEffectiveTo().toLocalDate();
        if ((asgFrom != null && asOf.isBefore(asgFrom)) || (asgTo != null && asOf.isAfter(asgTo))) {
            throw BusinessException.of(409, "compliance.gate.assignmentOutOfPeriod");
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
        // 派遣先通知書の「個別契約書と違う就業条件」は、最後に交付した個別契約書との
        // 比較結果であり snapshot の内容そのものではない（#1089）。snapshot の
        // 内容hashからは外し、生成のたびに現在値で組み立て直して印字し、
        // 差異が変われば別の交付として区別できるよう configHash に入れる。
        boolean notice = ComplianceDocumentGenerator.TYPE_DISPATCH_NOTICE.equals(request.getDocumentType());
        if (notice) {
            snapshot.setNotificationDifferenceDetail(snapshotWriter.resolvePrintedValues(contract, profile)
                    .notificationDifferenceDetail());
        }
        String noticeDifferenceHash = notice
                ? sha256Hex(nullToEmpty(snapshot.getNotificationDifferenceDetail())) : "";
        // 通知書の hash の形は変えない（前の交付記録と比べられるように。#1860）
        String configHash = notice ? noticeConfigHash(snapshot, snapshot.getNotificationDifferenceDetail())
                : sha256Hex(companyConfigHash(snapshot) + ":" + treatmentHash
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

        String contentKey = computeDeliveryBusinessKey(contractId, request.getDocumentType(), templateVersion,
                snapshot.getId(), snapshot.getSnapshotHash(),
                workerSnapshot == null ? null : workerSnapshot.getId(),
                workerSnapshot == null ? null : workerSnapshot.getSnapshotHash(),
                workplaceId, recipientHash, configHash,
                mappingVersionId, mappingVersionStr, mappingHashStr, reviewPolicyHashStr,
                approvalEvent.getId(), fieldMaskHash, ledgerHash);

        // 交付方法と本人の希望の確認も交付記録の同一性に入れる（#1087）。
        // 内容が同じでも方法を変えて渡し直したら、その方法と希望確認の記録を
        // 残さなければならない。台帳は交付ではなく保管のため従来どおり。
        boolean wishConfirmed = Boolean.TRUE.equals(request.getRecipientWishConfirmed());
        String businessKey = ledger ? contentKey : sha256Hex(contentKey
                + "|method=" + request.getDeliveryMethod()
                + "|wish=" + wishConfirmed
                + "|wishDate=" + (wishConfirmed && request.getRecipientWishConfirmedDate() != null
                        ? request.getRecipientWishConfirmedDate() : ""));

        String legacyIdempotencyKey = idempotencyKey(contractId, request.getDocumentType(), templateVersion,
                snapshot.getSnapshotHash());

        // Check if delivery already exists for businessKey (R8.4, S4-6, P2-N-3)
        DocumentDelivery existing = deliveryMapper.selectOne(
                new LambdaQueryWrapper<DocumentDelivery>()
                        .eq(DocumentDelivery::getDeliveryBusinessKey, businessKey)
                        .last("LIMIT 1"));
        if (existing == null && ledger) {
            // 台帳は方法の区別が無いため、legacy 行も既存として扱う。
            existing = deliveryMapper.selectOne(
                    new LambdaQueryWrapper<DocumentDelivery>()
                            .isNull(DocumentDelivery::getDeliveryBusinessKey)
                            .eq(DocumentDelivery::getIdempotencyKey, legacyIdempotencyKey)
                            .last("LIMIT 1"));
        }
        if (existing != null && "READY".equals(existing.getGenerationState())) {
            // 版IDが欠けた既存行（#1106）と下書きのままの既存行（#1100）は、
            // 再生成のときに直してから返す。
            healRenditionVersionIds(existing);
            if (ledger) {
                confirmStoredLedger(existing, ledgerData);
            } else {
                confirmDeliveryDocuments(existing);
            }
            return toDto(existing);
        }
        if (!ledger) {
            // 方法だけを変えた再生成は、同じ内容の既存交付（旧形式の
            // contentKey の行・legacy 行を含む）の PDF を使い回し、
            // 方法と希望確認を記録した交付行だけを足す（#1087）。
            DocumentDelivery sameContent = deliveryMapper.selectOne(
                    new LambdaQueryWrapper<DocumentDelivery>()
                            .eq(DocumentDelivery::getDeliveryBusinessKey, contentKey)
                            .or(w -> w.isNull(DocumentDelivery::getDeliveryBusinessKey)
                                    .eq(DocumentDelivery::getIdempotencyKey, legacyIdempotencyKey))
                            .last("LIMIT 1"));
            if (sameContent != null && "READY".equals(sameContent.getGenerationState())) {
                if (sameDeliveryMethodAndWish(sameContent, request)) {
                    return toDto(sameContent);
                }
                DocumentDelivery redelivery = copyDeliveryForMethodChange(
                        sameContent, request, businessKey, deliveredAt);
                try {
                    deliveryMapper.insert(redelivery);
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
                return toDto(redelivery);
            }
        }

        // 3 Renditions generation: FULL, MASK, LIMITED sharing single rendition_group_id (§9.1)
        String renditionGroupId = java.util.UUID.randomUUID().toString();

        byte[] fullPdf = documentGenerator.toPdf(
                documentGenerator.build(contract, snapshot, request.getDocumentType(), "FULL", engineerName, workerSnapshot, false, treatment, ledgerData),
                messageSource);
        String fullSha256 = sha256HexBytes(fullPdf);
        Document fullDoc = registerRendition(contract, request.getDocumentType(), templateVersion, snapshot.getSnapshotHash(), workerSnapshot, "FULL", fullPdf, treatmentHash + noticeDifferenceHash, ledgerHash);

        byte[] maskPdf = documentGenerator.toPdf(
                documentGenerator.build(contract, snapshot, request.getDocumentType(), "MASK", engineerName, workerSnapshot, false, treatment, ledgerData),
                messageSource);
        String maskSha256 = sha256HexBytes(maskPdf);
        Document maskDoc = registerRendition(contract, request.getDocumentType(), templateVersion, snapshot.getSnapshotHash(), workerSnapshot, "MASK", maskPdf, treatmentHash + noticeDifferenceHash, ledgerHash);

        byte[] limitedPdf = documentGenerator.toPdf(
                documentGenerator.build(contract, snapshot, request.getDocumentType(), "LIMITED", engineerName, workerSnapshot, false, treatment, ledgerData),
                messageSource);
        String limitedSha256 = sha256HexBytes(limitedPdf);
        Document limitedDoc = registerRendition(contract, request.getDocumentType(), templateVersion, snapshot.getSnapshotHash(), workerSnapshot, "LIMITED", limitedPdf, treatmentHash + noticeDifferenceHash, ledgerHash);
        // 交付した法定帳票は種類を問わず確定する（#1100）。
        if (ledger) {
            // 台帳は「確定して保管」として文書台帳へ確定し、保存期限を固定する（#1023）。
            // 派遣中・労働契約継続中で期限が未確定なら未設定のままにし、廃棄候補にしない。
            java.time.LocalDate retentionUntil = ledgerData.retention() == null ? null
                    : ledgerData.retention().retentionUntil();
            documentService.confirmWithRetentionUntil(fullDoc.getId(), retentionUntil);
            documentService.confirmWithRetentionUntil(maskDoc.getId(), retentionUntil);
            documentService.confirmWithRetentionUntil(limitedDoc.getId(), retentionUntil);
        } else if (ComplianceDocumentGenerator.isTreatmentStatement(request.getDocumentType())) {
            // 明示書は確定する。保存期間（5年）は退職の日から数え、在職中は派遣が終わっても期限を空にする（#1520）。
            documentService.confirmIfDraft(fullDoc.getId());
            documentService.confirmIfDraft(maskDoc.getId());
            documentService.confirmIfDraft(limitedDoc.getId());
        } else {
            java.time.LocalDate retentionUntil = dispatchRetentionUntil(
                    snapshot.getDispatchTo(), deliveredAt.toLocalDate());
            documentService.confirmWithRetentionUntil(fullDoc.getId(), retentionUntil);
            documentService.confirmWithRetentionUntil(maskDoc.getId(), retentionUntil);
            documentService.confirmWithRetentionUntil(limitedDoc.getId(), retentionUntil);
        }

        // 文書・版は registerGenerated が別transactionでcommitする。外枠transactionの
        // 通常SELECT（REPEATABLE READ snapshot）では初回生成の版が見えず版IDがNULLに
        // なり、downloadが全項目版へ落ちて伏せ字が漏れた（#1106）。current readで読む
        // （#550と同じ扱い）。読めなければ交付記録を作らずに止める（fail-closed）。
        DocumentVersion fullVersion = documentVersionMapper
                .findLatestByTenantAndDocumentIdForUpdate(tenantId(), fullDoc.getId());
        DocumentVersion maskVersion = documentVersionMapper
                .findLatestByTenantAndDocumentIdForUpdate(tenantId(), maskDoc.getId());
        DocumentVersion limitedVersion = documentVersionMapper
                .findLatestByTenantAndDocumentIdForUpdate(tenantId(), limitedDoc.getId());
        if (fullVersion == null || maskVersion == null || limitedVersion == null) {
            throw BusinessException.of(409, "contract.compliance.versionConflict");
        }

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
        if (request == null || request.getDocumentType() == null
                || !ComplianceDocumentGenerator.DOCUMENT_TYPES.contains(request.getDocumentType())) {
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
        if (ComplianceDocumentGenerator.TYPE_DISPATCH_NOTICE.equals(request.getDocumentType())) {
            // 差異は snapshot の固定値ではなく現在値で組み立てる（#1089）。
            snapshot.setNotificationDifferenceDetail(
                    snapshotWriter.resolvePrintedValues(contract, profile)
                            .notificationDifferenceDetail());
        }
        ComplianceDocumentGenerator.Content content = documentGenerator.build(
                contract, snapshot, request.getDocumentType(), viewerMask, engineerName, workerSnapshot, true, treatment, ledgerData);
        // 台帳の今の内容は印刷して使うため透かしを付けず、作成日と「今の内容」を印字する。
        return documentGenerator.toPdf(content, messageSource,
                ledger ? null : "PREVIEW / 本番交付物ではありません");
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ComplianceDocumentDeliveryDto confirm(Long contractId, Long deliveryId, String note,
                                                 LocalDate receivedDate) {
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
        // #1092: 受領済みへの再操作は成功扱いにせず止める（古い画面の二度押し対策）。
        if (delivery.getConfirmedAt() != null) {
            throw BusinessException.of(409, "contract.compliance.alreadyConfirmed");
        }
        delivery.setConfirmedAt(confirmedAt(receivedDate));
        delivery.setConfirmationNote(note == null || note.isBlank() ? null : note.trim());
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
        // 待遇明示書は区分版でも営業・マネージャーには渡さない（#1026）。
        // 生成・プレビュー・受領確認と同じく管理者・HRだけ。本人は本人向け入口を使う。
        if (ComplianceDocumentGenerator.isTreatmentStatement(delivery.getDocumentType())) {
            com.ses.service.compliance.TreatmentAccess.assertAdminOrHr();
        }
        if (ComplianceDocumentGenerator.TYPE_DISPATCH_LEDGER.equals(delivery.getDocumentType())
                && "営業".equals(SecurityUtils.currentRole())) {
            // 台帳は営業には渡さない（#1023。マネージャーは本文を隠した版）。
            throw BusinessException.of(403, "error.accessDenied");
        }

        // 版IDが欠けた既存行は、保存済みのsha256から版を特定して直す（#1106）。
        healRenditionVersionIds(delivery);

        // 見る人の区分の版だけを渡す。区分の版が特定できないときは全項目版へ
        // 落とさずに止める（#1106。以前は版IDがNULLだとdocument_idの全項目版を
        // 誰にでも渡していた）。全項目を見てよい人だけ、版分け前の旧記録に限り
        // document_idの最新版へ落とせる。
        String viewerMask = maskLevel();
        Long versionId = null;
        String expectedSha256 = null;
        if ("LIMITED".equals(viewerMask)) {
            versionId = delivery.getLimitedDocumentVersionId();
            expectedSha256 = delivery.getLimitedDocumentSha256();
        } else if ("MASK".equals(viewerMask)) {
            versionId = delivery.getMaskDocumentVersionId();
            expectedSha256 = delivery.getMaskDocumentSha256();
        } else {
            versionId = delivery.getFullDocumentVersionId();
            expectedSha256 = delivery.getFullDocumentSha256();
        }

        DocumentVersion version = null;
        if (versionId != null) {
            version = documentVersionMapper.selectById(versionId);
        } else if ("FULL".equals(viewerMask) && delivery.getDocumentId() != null) {
            version = documentVersionMapper.findLatestByDocumentId(delivery.getDocumentId());
        } else {
            throw BusinessException.of(403, "error.accessDenied");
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

    /**
     * download時にviewer roleで適用するmask（営業=LIMITED、マネージャー=MASK、管理者/HR=FULL）。
     * 未知のroleを全項目版へ落とさない（fail-closed）。
     */
    private String maskLevel() {
        String role = SecurityUtils.currentRole();
        if ("営業".equals(role)) {
            return "LIMITED";
        }
        if ("マネージャー".equals(role)) {
            return "MASK";
        }
        if ("管理者".equals(role) || "HR".equals(role)) {
            return "FULL";
        }
        throw BusinessException.of(403, "error.accessDenied");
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
                        .title(renditionTitle(documentType, renditionLevel))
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

    /** 審査ポリシーを満たす外部確認の採用が無い時は、本番用の帳票を作らせない。 */
    private List<com.ses.entity.ComplianceExternalReviewAdoptionEvent> requireExternalReviewAdopted(
            com.ses.entity.ComplianceMappingVersion activeMapping, LocalDate asOf) {
        try {
            return gateEvaluationService.evaluatePolicy(tenantId(), activeMapping, asOf);
        } catch (BusinessException e) {
            throw BusinessException.of(409, e.getMessageKey(), e.getArgs());
        }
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
        for (com.ses.entity.ComplianceExternalReviewAdoptionEvent adoption
                : requireExternalReviewAdopted(activeMapping, asOf)) {
            payload.append("adoption_event_id=").append(adoption.getId()).append('\n');
            payload.append("adoption_action=").append(adoption.getAction()).append('\n');
            payload.append("adoption_review_chain_id=").append(adoption.getReviewChainId()).append('\n');
            payload.append("adoption_identity_verification_id=").append(adoption.getIdentityVerificationEventId()).append('\n');
            payload.append("adoption_qualification_verification_id=").append(adoption.getQualificationVerificationEventId()).append('\n');
            payload.append("adoption_active_status_verification_id=").append(adoption.getActiveStatusVerificationEventId()).append('\n');
            payload.append("adoption_authorship_verification_id=").append(adoption.getAuthorshipVerificationEventId()).append('\n');
            payload.append("adoption_evidence_version_id=").append(adoption.getEvidenceDocumentVersionId()).append('\n');
            payload.append("adoption_evidence_hash=").append(adoption.getEvidenceDocumentHash()).append('\n');
        }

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
        // BP の要員は自社で雇用していないため、雇入れ時の明示の対象外（#1735）
        if ("BP".equals(engineer.getEmploymentType())) {
            throw BusinessException.of(400, "error.hiringTreatmentStatement.bpNotAllowed");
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
        // 交付方法も同一性に入れる（#1087と同型。方法を変えたら記録を残す）。
        String businessKey = sha256Hex("HIRING_TREATMENT:" + engineerId + ":v" + templateVersion
                + ":" + treatmentHash + "|method=" + deliveryMethod);
        DocumentDelivery existing = deliveryMapper.selectOne(new LambdaQueryWrapper<DocumentDelivery>()
                .eq(DocumentDelivery::getDeliveryBusinessKey, businessKey)
                .last("LIMIT 1"));
        if (existing != null && "READY".equals(existing.getGenerationState())) {
            healRenditionVersionIds(existing);
            confirmDeliveryDocuments(existing);
            return toDto(existing);
        }

        Contract pseudoContract = new Contract();
        pseudoContract.setEngineerId(engineerId);
        String renditionGroupId = java.util.UUID.randomUUID().toString();
        // 登録は別transactionで文書・版を書く。1件ごとに外枠側で確定・版のFOR UPDATEまで
        // 進めると、外枠が握ったlockを次の登録が待ち、自分自身を待ち続けて時間切れになる
        // （#1271）。契約側の帳票と同じく、3件とも登録してから確定し、最後に版を読む。
        Map<String, Document> documents = new java.util.LinkedHashMap<>();
        for (String level : List.of("FULL", "MASK", "LIMITED")) {
            byte[] pdf = documentGenerator.toPdf(documentGenerator.build(
                    pseudoContract, null, ComplianceDocumentGenerator.TYPE_HIRING_TREATMENT,
                    level, engineer.getFullName(), null, false, treatment), messageSource);
            documents.put(level, registerHiringRendition(engineer, templateVersion, treatmentHash, level, pdf));
        }
        Document fullDoc = documents.get("FULL");
        Document maskDoc = documents.get("MASK");
        Document limitedDoc = documents.get("LIMITED");
        documentService.confirmIfDraft(fullDoc.getId());
        documentService.confirmIfDraft(maskDoc.getId());
        documentService.confirmIfDraft(limitedDoc.getId());
        // 初回生成の版は外枠transactionのsnapshotから見えないためcurrent readで
        // 読む（#1106）。読めなければ交付記録を作らずに止める。
        DocumentVersion fullVersion = documentVersionMapper
                .findLatestByTenantAndDocumentIdForUpdate(tenantId(), fullDoc.getId());
        DocumentVersion maskVersion = documentVersionMapper
                .findLatestByTenantAndDocumentIdForUpdate(tenantId(), maskDoc.getId());
        DocumentVersion limitedVersion = documentVersionMapper
                .findLatestByTenantAndDocumentIdForUpdate(tenantId(), limitedDoc.getId());
        if (fullVersion == null || maskVersion == null || limitedVersion == null) {
            throw BusinessException.of(409, "contract.compliance.versionConflict");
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
        delivery.setFullDocumentVersionId(fullVersion.getId());
        delivery.setFullDocumentSha256(fullVersion.getSha256());
        delivery.setMaskDocumentVersionId(maskVersion.getId());
        delivery.setMaskDocumentSha256(maskVersion.getSha256());
        delivery.setLimitedDocumentVersionId(limitedVersion.getId());
        delivery.setLimitedDocumentSha256(limitedVersion.getSha256());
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
            Long engineerId, Long deliveryId, String note, LocalDate receivedDate) {
        com.ses.service.compliance.TreatmentAccess.assertAdminOrHr();
        DocumentDelivery delivery = requireHiringDelivery(engineerId, deliveryId);
        if (delivery.getConfirmedAt() != null) {
            throw BusinessException.of(409, "contract.compliance.alreadyConfirmed");
        }
        delivery.setConfirmedAt(confirmedAt(receivedDate));
        delivery.setConfirmationNote(note == null || note.isBlank() ? null : note.trim());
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
        // 本人・管理者・HRだけが全項目版を見る入口。版IDが欠けた既存行は
        // sha256から直し、それでも無ければ版分け前の旧記録としてdocument_idを
        // 使う（どちらも全項目版なので区分の取り違えにはならない、#1106）。
        healRenditionVersionIds(delivery);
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

    /** #1092: 受け取った日（省略時は今日）。未来日は受け付けない。今日は現在時刻、過去日はその日の開始時刻で記録する。 */
    private LocalDateTime confirmedAt(LocalDate receivedDate) {
        LocalDate today = LocalDate.now();
        if (receivedDate == null || receivedDate.equals(today)) {
            return LocalDateTime.now();
        }
        if (receivedDate.isAfter(today)) {
            throw BusinessException.of(400, "contract.compliance.receivedDateFuture");
        }
        return receivedDate.atStartOfDay();
    }

    /**
     * #1096: 契約の協定対象の印と、要員の雇用条件（派遣開始日に適用される行）の
     * 協定対象が食い違う場合は本番生成を止める。雇用条件が未登録・印が未入力の
     * 場合は従来どおり不足項目の判定に委ねる（ここでは止めない）。
     */
    private void assertAgreementTargetConsistent(Contract contract,
                                                 ContractComplianceProfile profile) {
        if (contract == null || profile == null || contract.getEngineerId() == null) {
            return;
        }
        LocalDate asOf = profile.getDispatchPeriodStart() != null
                ? profile.getDispatchPeriodStart() : LocalDate.now();
        com.ses.entity.EngineerDispatchEmployment employment =
                applicableEmployment(contract.getEngineerId(), asOf);
        if (employment == null || employment.getAgreementTargetFlag() == null) {
            return;
        }
        boolean employmentTarget = Integer.valueOf(1).equals(employment.getAgreementTargetFlag());
        boolean contractTarget = Integer.valueOf(1).equals(profile.getAgreementTargetFlag());
        if (employmentTarget != contractTarget) {
            throw BusinessException.of(400,
                    "contract.compliance.treatmentScheme.agreementTargetEmploymentMismatch");
        }
    }

    // ===== 本人向け明示書（#1091。雇入れ時・派遣時の待遇明示書と就業条件明示書） =====

    /** 本人に渡す帳票種別。派遣先通知書・台帳・個別契約書は本人のものではないため含めない。 */
    private static final java.util.Set<String> MY_DOCUMENT_TYPES = java.util.Set.of(
            ComplianceDocumentGenerator.TYPE_HIRING_TREATMENT,
            ComplianceDocumentGenerator.TYPE_DISPATCH_TREATMENT,
            ComplianceDocumentGenerator.TYPE_EMPLOYMENT_CONDITIONS,
            // 労働条件通知書（#1258）も同じ画面で本人が開ける。新しいメニューは増やさない。
            ComplianceDocumentGenerator.TYPE_LABOR_CONDITION_NOTICE);

    @Override
    public List<ComplianceDocumentDeliveryDto> listMyDocuments(Long engineerId) {
        assertHiringStatementViewer(engineerId);
        return deliveryMapper.selectList(new LambdaQueryWrapper<DocumentDelivery>()
                        .eq(DocumentDelivery::getEngineerId, engineerId)
                        .in(DocumentDelivery::getDocumentType, MY_DOCUMENT_TYPES)
                        .orderByDesc(DocumentDelivery::getId))
                .stream().map(this::toDto).toList();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public byte[] downloadMyDocument(Long engineerId, Long deliveryId) {
        assertHiringStatementViewer(engineerId);
        DocumentDelivery delivery = deliveryId == null ? null : deliveryMapper.selectById(deliveryId);
        if (delivery == null || !java.util.Objects.equals(engineerId, delivery.getEngineerId())
                || !MY_DOCUMENT_TYPES.contains(delivery.getDocumentType())) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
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
                        .title(renditionTitle(
                                ComplianceDocumentGenerator.TYPE_HIRING_TREATMENT, renditionLevel))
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
        if (activeMapping == null) {
            throw BusinessException.of(409, "compliance.gate.mappingMissing");
        }
        if ((activeMapping.getEffectiveFrom() != null && asOf.isBefore(activeMapping.getEffectiveFrom()))
                || (activeMapping.getEffectiveTo() != null && asOf.isAfter(activeMapping.getEffectiveTo()))) {
            throw BusinessException.of(409, "compliance.gate.mappingOutOfPeriod");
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
        return applicableEmployment(rows, asOf);
    }

    /**
     * batchで読んだ雇用条件の行から基準日の行を選ぶ（#1243）。
     * rows は validFrom 降順・id 降順であること（単件版のSQLと同じ並び）。
     */
    private com.ses.entity.EngineerDispatchEmployment applicableEmployment(
            List<com.ses.entity.EngineerDispatchEmployment> rows, LocalDate asOf) {
        for (com.ses.entity.EngineerDispatchEmployment row : rows) {
            if (row.getValidFrom() != null && !row.getValidFrom().isAfter(asOf)
                    && (row.getValidTo() == null || !row.getValidTo().isBefore(asOf))) {
                return row;
            }
        }
        return rows.stream()
                .filter(r -> r.getValidFrom() != null && !r.getValidFrom().isAfter(asOf))
                .findFirst().orElse(null);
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
     * 法定文書台帳で3つの版（全項目・伏せ字・限定）を見分けられるよう、
     * タイトルへ版の区分を付ける（#1100）。タイトルは従来どおり日本語で保存する。
     */
    private String renditionTitle(String documentType, String renditionLevel) {
        String title = messageSource.getMessage("doc.title." + documentType,
                null, documentType, java.util.Locale.JAPANESE);
        String level = messageSource.getMessage("doc.rendition." + renditionLevel,
                null, renditionLevel, java.util.Locale.JAPANESE);
        return title + "（" + level + "）";
    }

    /**
     * 就業条件明示書・派遣先通知書・個別契約書の保存期限（#1100）。
     * 文書種別の保存年数は3年・起算は派遣終了（DISPATCH_END）のため、
     * 派遣が終わっていれば終了日から3年、派遣中は台帳（#1023）と同じく
     * 未確定（null）にして廃棄候補にしない。再生成で延ばす方向だけに動く。
     */
    private static java.time.LocalDate dispatchRetentionUntil(java.time.LocalDate dispatchTo,
                                                              java.time.LocalDate asOf) {
        if (dispatchTo == null || asOf == null || !dispatchTo.isBefore(asOf)) {
            return null;
        }
        return dispatchTo.plusYears(3);
    }

    /**
     * 版IDがNULLの既存交付記録を、保存済みのsha256と版のbusinessKeyから
     * 特定して直す（#1106）。sha256も無い行は特定できないので触らない
     * （download側で伏せ字対象者には渡さずに止める）。
     */
    private void healRenditionVersionIds(DocumentDelivery delivery) {
        boolean changed = false;
        if (delivery.getFullDocumentVersionId() == null) {
            DocumentVersion version = findRenditionVersion(delivery, "FULL",
                    delivery.getFullDocumentSha256());
            if (version != null) {
                delivery.setFullDocumentVersionId(version.getId());
                changed = true;
            }
        }
        if (delivery.getMaskDocumentVersionId() == null) {
            DocumentVersion version = findRenditionVersion(delivery, "MASK",
                    delivery.getMaskDocumentSha256());
            if (version != null) {
                delivery.setMaskDocumentVersionId(version.getId());
                changed = true;
            }
        }
        if (delivery.getLimitedDocumentVersionId() == null) {
            DocumentVersion version = findRenditionVersion(delivery, "LIMITED",
                    delivery.getLimitedDocumentSha256());
            if (version != null) {
                delivery.setLimitedDocumentVersionId(version.getId());
                changed = true;
            }
        }
        if (changed && deliveryMapper.updateById(delivery) != 1) {
            // 版違いで0件（#1697）。これは画面入力の保存ではなく既存行の自己修復で、
            // 今回の読取りはメモリ上の版IDで続けられる。409で download や再生成を
            // 止めず、DB の修復は次回のアクセスで再試行する。
            log.warn("版IDの修復が並行更新と重なり保存されませんでした。次回アクセスで再試行します: deliveryId={}",
                    delivery.getId());
        }
    }

    private DocumentVersion findRenditionVersion(DocumentDelivery delivery, String level,
                                                 String sha256) {
        if (sha256 == null || sha256.isBlank()) {
            return null;
        }
        String businessKey = delivery.getContractId() != null
                ? "COMPLIANCE:" + delivery.getContractId() + ":"
                        + delivery.getDocumentType() + ":" + level
                : "COMPLIANCE:HIRING:" + delivery.getEngineerId() + ":"
                        + delivery.getDocumentType() + ":" + level;
        List<DocumentVersion> versions = documentVersionMapper.selectList(
                new LambdaQueryWrapper<DocumentVersion>()
                        .eq(DocumentVersion::getTenantId, delivery.getTenantId())
                        .eq(DocumentVersion::getSourceType, "COMPLIANCE_DELIVERY_RENDITION")
                        .eq(DocumentVersion::getBusinessKey, businessKey)
                        .eq(DocumentVersion::getSha256, sha256)
                        .orderByDesc(DocumentVersion::getId)
                        .last("LIMIT 1"));
        return versions.isEmpty() ? null : versions.get(0);
    }

    /**
     * 既存交付記録の3つの版を確定する（#1100。再生成のときに下書きのままの
     * 既存行を直す）。台帳は保存期限の計算が別（confirmStoredLedger）なので除く。
     */
    private void confirmDeliveryDocuments(DocumentDelivery delivery) {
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
        if (ComplianceDocumentGenerator.isTreatmentStatement(delivery.getDocumentType())) {
            documentIds.forEach(documentService::confirmIfDraft);
            return;
        }
        java.time.LocalDate retentionUntil = dispatchRetentionUntil(
                delivery.getEffectiveTo(), java.time.LocalDate.now());
        for (Long documentId : documentIds) {
            documentService.confirmWithRetentionUntil(documentId, retentionUntil);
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
            if (deliveryMapper.updateById(delivery) != 1) {
                // 版違いで0件（#1697）。保存期限がそろっていないのに
                // 「確定して保管」が成功と出ないよう409で止める。
                throw BusinessException.of(409, "contract.compliance.versionConflict");
            }
        }
    }

    /** 既存交付の方法・希望確認が今回の指定と同じか（#1087）。 */
    private boolean sameDeliveryMethodAndWish(DocumentDelivery existing,
                                              ComplianceDocumentGenerateRequest request) {
        boolean wishConfirmed = Boolean.TRUE.equals(request.getRecipientWishConfirmed());
        boolean existingWish = Integer.valueOf(1).equals(existing.getRecipientWishConfirmedFlag());
        return java.util.Objects.equals(existing.getDeliveryMethod(), request.getDeliveryMethod())
                && existingWish == wishConfirmed
                && (!wishConfirmed || java.util.Objects.equals(
                        existing.getRecipientWishConfirmedDate(),
                        request.getRecipientWishConfirmedDate()));
    }

    /**
     * 同じ内容を別の方法で渡し直した交付行（#1087）。PDF・snapshot・gate の
     * 記録は既存行を引き継ぎ、方法・希望確認・交付日時だけを今回の値にする。
     * 受領確認は渡し直し分としては未確認に戻す。
     */
    private DocumentDelivery copyDeliveryForMethodChange(DocumentDelivery source,
                                                         ComplianceDocumentGenerateRequest request,
                                                         String businessKey,
                                                         LocalDateTime deliveredAt) {
        DocumentDelivery copy = new DocumentDelivery();
        copy.setTenantId(source.getTenantId());
        copy.setContractId(source.getContractId());
        copy.setEngineerId(source.getEngineerId());
        copy.setDocumentId(source.getDocumentId());
        copy.setDocumentType(source.getDocumentType());
        copy.setTemplateVersion(source.getTemplateVersion());
        copy.setEffectiveFrom(source.getEffectiveFrom());
        copy.setEffectiveTo(source.getEffectiveTo());
        copy.setSnapshotHash(source.getSnapshotHash());
        copy.setRecipientContactId(source.getRecipientContactId());
        copy.setRecipientNameSnapshot(source.getRecipientNameSnapshot());
        copy.setRecipientEmailSnapshot(source.getRecipientEmailSnapshot());
        copy.setDeliveryMethod(request.getDeliveryMethod());
        if (Boolean.TRUE.equals(request.getRecipientWishConfirmed())) {
            copy.setRecipientWishConfirmedFlag(1);
            copy.setRecipientWishConfirmedDate(request.getRecipientWishConfirmedDate());
        }
        copy.setDeliveryStatus("DELIVERED");
        copy.setDeliveredAt(deliveredAt);
        copy.setIdempotencyKey(businessKey);
        copy.setMappingVersionId(source.getMappingVersionId());
        copy.setMappingVersion(source.getMappingVersion());
        copy.setMappingHash(source.getMappingHash());
        copy.setReviewPolicyHash(source.getReviewPolicyHash());
        copy.setGateEvaluatedAt(source.getGateEvaluatedAt());
        copy.setGateSnapshotHash(source.getGateSnapshotHash());
        copy.setProfileSnapshotId(source.getProfileSnapshotId());
        copy.setProfileSnapshotHash(source.getProfileSnapshotHash());
        copy.setWorkerSnapshotId(source.getWorkerSnapshotId());
        copy.setWorkerSnapshotHash(source.getWorkerSnapshotHash());
        copy.setWorkplaceId(source.getWorkplaceId());
        copy.setRenderInputHash(source.getRenderInputHash());
        copy.setRecipientDisplaySnapshotHash(source.getRecipientDisplaySnapshotHash());
        copy.setCompanyConfigSnapshotHash(source.getCompanyConfigSnapshotHash());
        copy.setFieldMaskPolicyHash(source.getFieldMaskPolicyHash());
        copy.setRenderEngineVersion(source.getRenderEngineVersion());
        copy.setRenditionGroupId(source.getRenditionGroupId());
        copy.setFullDocumentVersionId(source.getFullDocumentVersionId());
        copy.setFullDocumentSha256(source.getFullDocumentSha256());
        copy.setMaskDocumentVersionId(source.getMaskDocumentVersionId());
        copy.setMaskDocumentSha256(source.getMaskDocumentSha256());
        copy.setLimitedDocumentVersionId(source.getLimitedDocumentVersionId());
        copy.setLimitedDocumentSha256(source.getLimitedDocumentSha256());
        copy.setDeliveryBusinessKey(businessKey);
        copy.setGenerationState("READY");
        return copy;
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
