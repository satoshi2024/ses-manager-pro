package com.ses.service.compliance;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.dto.compliance.LimitationAssessmentDto;
import com.ses.entity.Contract;
import com.ses.entity.ContractComplianceProfile;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerDispatchEmployment;
import com.ses.entity.Workplace;
import com.ses.entity.WorkplaceLimitationNotice;
import com.ses.entity.WorkplaceUnit;
import com.ses.mapper.ContractComplianceProfileMapper;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.EngineerDispatchEmploymentMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.WorkplaceLimitationNoticeMapper;
import com.ses.mapper.WorkplaceMapper;
import com.ses.mapper.WorkplaceUnitMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 抵触日の判定を1か所に集める（#1025 HK-06）。
 * 個人単位は同じ要員×同じ就業事業所×同じ組織単位、事業所単位は派遣先の通知
 * （t_workplace_limitation_notice）の最新が正で、無ければ全要員の派遣からの参考値。
 * 対象外（無期・60歳以上は #1021 の値から自動、他は根拠必須）もここで決める。
 * 指摘（MissingLimitationDateRule）・契約詳細・帳票生成停止・保存時警告が同じ判定を使う。
 */
@Service
@RequiredArgsConstructor
public class LimitationDateService {

    public static final String SOURCE_NOTICE = "NOTICE";
    public static final String SOURCE_REFERENCE = "REFERENCE";
    public static final String SOURCE_NONE = "NONE";

    private final ContractMapper contractMapper;
    private final ContractComplianceProfileMapper profileMapper;
    private final WorkplaceMapper workplaceMapper;
    private final WorkplaceUnitMapper workplaceUnitMapper;
    private final WorkplaceLimitationNoticeMapper noticeMapper;
    private final EngineerMapper engineerMapper;
    private final EngineerDispatchEmploymentMapper dispatchEmploymentMapper;
    private final LimitationDateCalculator calculator;
    private final ComplianceTenantResolver tenantResolver;

    /** 契約とprofileから判定する。profile未作成でも契約だけから判定する。 */
    public LimitationAssessmentDto assess(Contract contract, ContractComplianceProfile profile) {
        LimitationAssessmentDto dto = new LimitationAssessmentDto();
        if (contract == null || !"派遣".equals(contract.getContractType())) {
            return dto;
        }
        dto.setDispatch(true);
        LocalDate dispatchStart = ComplianceWorkerSnapshotWriter.dispatchStart(contract, profile);
        LocalDate dispatchEnd = profile != null && profile.getDispatchPeriodEnd() != null
                ? profile.getDispatchPeriodEnd() : contract.getEndDate();
        dto.setDispatchEndDate(dispatchEnd);
        dto.setManualWorkplaceDate(profile == null ? null : profile.getWorkplaceLimitationDate());
        dto.setManualOrganizationDate(profile == null ? null : profile.getOrganizationLimitationDate());

        applyExemption(dto, contract, profile, dispatchStart);
        if (dto.isExempt()) {
            return dto;
        }

        Long workplaceId = profile == null ? null : profile.getWorkplaceId();
        List<LimitationDateCalculator.ChainContract> chainContracts = loadChainContracts(contract, profile);
        LimitationDateCalculator.ChainContract target = chainContracts.stream()
                .filter(c -> contract.getId() != null && contract.getId().equals(c.contractId()))
                .findFirst()
                .orElseGet(() -> toChainContract(contract, profile,
                        workplaceOf(workplaceId), unitOf(profile == null ? null : profile.getWorkplaceUnitId())));

        LimitationDateCalculator.ChainResult personal = calculator.personalChain(target, chainContracts);
        dto.setOrganizationDate(personal.date());
        dto.setOrganizationOriginContractId(personal.originContractId());
        dto.setOrganizationOriginStart(personal.originStart());
        dto.setOrganizationCountedContractIds(personal.countedContractIds());

        WorkplaceLimitationNotice notice = latestNotice(workplaceId);
        if (notice != null) {
            dto.setWorkplaceDate(notice.getLimitationDate());
            dto.setWorkplaceSource(SOURCE_NOTICE);
            dto.setWorkplaceReference(false);
            dto.setWorkplaceNoticeReceivedDate(notice.getNoticeReceivedDate());
            dto.setWorkplaceNoticeExtension(Integer.valueOf(1).equals(notice.getExtensionFlag()));
        } else {
            LimitationDateCalculator.ChainResult reference =
                    calculator.workplaceReferenceChain(target, chainContracts);
            dto.setWorkplaceDate(reference.date());
            dto.setWorkplaceSource(reference.date() == null ? SOURCE_NONE : SOURCE_REFERENCE);
            dto.setWorkplaceReference(reference.date() != null);
            dto.setWorkplaceOriginContractId(reference.originContractId());
            dto.setWorkplaceOriginStart(reference.originStart());
            dto.setWorkplaceCountedContractIds(reference.countedContractIds());
        }

        dto.setWorkplaceMismatch(isLater(dto.getManualWorkplaceDate(), dto.getWorkplaceDate()));
        dto.setOrganizationMismatch(isLater(dto.getManualOrganizationDate(), dto.getOrganizationDate()));
        dto.setDispatchEndOnOrAfterLimitation(dispatchEnd != null
                && (onOrAfter(dispatchEnd, dto.getWorkplaceDate())
                || onOrAfter(dispatchEnd, dto.getOrganizationDate())));
        return dto;
    }

    /** profileを読み込んで判定する（契約保存時の警告用）。 */
    public LimitationAssessmentDto assess(Contract contract) {
        if (contract == null || contract.getId() == null) {
            return assess(contract, null);
        }
        ContractComplianceProfile profile = profileMapper.selectOne(
                new LambdaQueryWrapper<ContractComplianceProfile>()
                        .eq(ContractComplianceProfile::getContractId, contract.getId()));
        return assess(contract, profile);
    }

    /** 派遣先の通知の最新（延長含む）。受領日が新しいもの、同日は後に登録したもの。 */
    public WorkplaceLimitationNotice latestNotice(Long workplaceId) {
        if (workplaceId == null) {
            return null;
        }
        List<WorkplaceLimitationNotice> notices = noticeMapper.selectList(
                new LambdaQueryWrapper<WorkplaceLimitationNotice>()
                        .eq(WorkplaceLimitationNotice::getWorkplaceId, workplaceId));
        if (notices == null || notices.isEmpty()) {
            return null;
        }
        return notices.stream()
                .filter(n -> n.getLimitationDate() != null)
                .max(Comparator
                        .comparing(WorkplaceLimitationNotice::getNoticeReceivedDate,
                                Comparator.nullsFirst(Comparator.naturalOrder()))
                        .thenComparing(n -> n.getId() == null ? 0L : n.getId()))
                .orElse(null);
    }

    /**
     * 対象外の自動判定（無期・60歳以上）。該当しなければnull。
     * 雇用条件・生年月日が未登録なら推測せず、対象外にしない。
     */
    public LimitationExemptionType automaticExemption(Contract contract, LocalDate dispatchStart) {
        if (contract == null || contract.getEngineerId() == null || dispatchStart == null) {
            return null;
        }
        List<EngineerDispatchEmployment> rows = dispatchEmploymentMapper.selectList(
                new LambdaQueryWrapper<EngineerDispatchEmployment>()
                        .eq(EngineerDispatchEmployment::getEngineerId, contract.getEngineerId()));
        EngineerDispatchEmployment employment = WorkerSnapshotAssembler.selectValidAt(rows, dispatchStart);
        if (employment != null
                && EngineerDispatchEmployment.TERM_INDEFINITE.equals(employment.getEmploymentTermType())) {
            return LimitationExemptionType.INDEFINITE_EMPLOYMENT;
        }
        Engineer engineer = engineerMapper.selectById(contract.getEngineerId());
        if (engineer != null && engineer.getBirthDate() != null
                && WorkerSnapshotAssembler.ageAt(engineer.getBirthDate(), dispatchStart) >= 60) {
            return LimitationExemptionType.AGE_60_OR_OVER;
        }
        return null;
    }

    private void applyExemption(LimitationAssessmentDto dto, Contract contract,
                                ContractComplianceProfile profile, LocalDate dispatchStart) {
        LimitationExemptionType automatic = automaticExemption(contract, dispatchStart);
        if (automatic != null) {
            dto.setExempt(true);
            dto.setExemptionAutomatic(true);
            dto.setExemptionType(automatic.name());
            dto.setExemptionLabel(automatic.labelJa());
            dto.setExemptionBasis(automatic == LimitationExemptionType.INDEFINITE_EMPLOYMENT
                    ? "雇用条件の登録（無期）" : "生年月日と派遣開始日（60歳以上）");
            return;
        }
        if (profile == null) {
            return;
        }
        LimitationExemptionType manual = LimitationExemptionType.fromCode(profile.getLimitationExemptionType());
        // 無期・60歳以上は自動判定だけを正とする。手入力だけでは対象外にしない。
        if (manual == null || manual.automatic()) {
            return;
        }
        String basis = profile.getLimitationExemptionBasis();
        if (basis == null || basis.isBlank()) {
            return;
        }
        dto.setExempt(true);
        dto.setExemptionAutomatic(false);
        dto.setExemptionType(manual.name());
        dto.setExemptionLabel(manual.labelJa());
        dto.setExemptionBasis(basis);
    }

    /**
     * 数える候補の契約を集める。個人単位用に同じ要員の契約、事業所単位の参考値用に
     * 同じ就業事業所のprofileを持つ契約（全要員）を合わせる。
     */
    private List<LimitationDateCalculator.ChainContract> loadChainContracts(
            Contract contract, ContractComplianceProfile profile) {
        Map<Long, Contract> contractsById = new LinkedHashMap<>();
        if (contract.getId() != null) {
            contractsById.put(contract.getId(), contract);
        }
        String tenantId = tenantResolver.currentTenantId();
        if (contract.getEngineerId() != null) {
            for (Contract c : contractMapper.selectListForTenant(
                    new LambdaQueryWrapper<Contract>()
                            .eq(Contract::getEngineerId, contract.getEngineerId())
                            .eq(Contract::getContractType, "派遣"), tenantId)) {
                contractsById.put(c.getId(), c);
            }
        }
        Long workplaceId = profile == null ? null : profile.getWorkplaceId();
        if (workplaceId != null) {
            List<ContractComplianceProfile> workplaceProfiles = profileMapper.selectList(
                    new LambdaQueryWrapper<ContractComplianceProfile>()
                            .eq(ContractComplianceProfile::getWorkplaceId, workplaceId));
            Set<Long> ids = workplaceProfiles.stream()
                    .map(ContractComplianceProfile::getContractId)
                    .filter(java.util.Objects::nonNull)
                    .collect(Collectors.toSet());
            ids.removeAll(contractsById.keySet());
            if (!ids.isEmpty()) {
                for (Contract c : contractMapper.selectListForTenant(
                        new LambdaQueryWrapper<Contract>()
                                .in(Contract::getId, ids)
                                .eq(Contract::getContractType, "派遣"), tenantId)) {
                    contractsById.put(c.getId(), c);
                }
            }
        }
        if (contractsById.isEmpty()) {
            return List.of();
        }
        Map<Long, ContractComplianceProfile> profilesByContract = profileMapper.selectList(
                        new LambdaQueryWrapper<ContractComplianceProfile>()
                                .in(ContractComplianceProfile::getContractId, contractsById.keySet()))
                .stream().collect(Collectors.toMap(
                        ContractComplianceProfile::getContractId, p -> p, (a, b) -> a));
        if (profile != null && contract.getId() != null) {
            profilesByContract.put(contract.getId(), profile);
        }
        Set<Long> workplaceIds = profilesByContract.values().stream()
                .map(ContractComplianceProfile::getWorkplaceId)
                .filter(java.util.Objects::nonNull).collect(Collectors.toSet());
        Map<Long, Workplace> workplaces = workplaceIds.isEmpty() ? Map.of()
                : workplaceMapper.selectBatchIds(workplaceIds).stream()
                .collect(Collectors.toMap(Workplace::getId, w -> w, (a, b) -> a));
        Set<Long> unitIds = profilesByContract.values().stream()
                .map(ContractComplianceProfile::getWorkplaceUnitId)
                .filter(java.util.Objects::nonNull).collect(Collectors.toSet());
        Map<Long, WorkplaceUnit> units = unitIds.isEmpty() ? Map.of()
                : workplaceUnitMapper.selectBatchIds(unitIds).stream()
                .collect(Collectors.toMap(WorkplaceUnit::getId, u -> u, (a, b) -> a));

        List<LimitationDateCalculator.ChainContract> result = new ArrayList<>();
        for (Contract c : contractsById.values()) {
            ContractComplianceProfile p = profilesByContract.get(c.getId());
            Workplace workplace = p == null || p.getWorkplaceId() == null
                    ? null : workplaces.get(p.getWorkplaceId());
            WorkplaceUnit unit = p == null || p.getWorkplaceUnitId() == null
                    ? null : units.get(p.getWorkplaceUnitId());
            result.add(toChainContract(c, p, workplace, unit));
        }
        return result;
    }

    private LimitationDateCalculator.ChainContract toChainContract(
            Contract contract, ContractComplianceProfile profile, Workplace workplace, WorkplaceUnit unit) {
        LocalDate start = profile != null && profile.getDispatchPeriodStart() != null
                ? profile.getDispatchPeriodStart() : contract.getStartDate();
        LocalDate end = profile != null && profile.getDispatchPeriodEnd() != null
                ? profile.getDispatchPeriodEnd() : contract.getEndDate();
        // 解約は実終了日まで。profileの派遣終了日が実終了日より後でも、解約日（契約終了日）で止める。
        if ("解約".equals(contract.getStatus()) && contract.getEndDate() != null
                && (end == null || end.isAfter(contract.getEndDate()))) {
            end = contract.getEndDate();
        }
        String organizationUnit = unit != null ? unit.getName()
                : (workplace == null ? null : workplace.getOrganizationUnit());
        return new LimitationDateCalculator.ChainContract(
                contract.getId(), contract.getEngineerId(), contract.getContractType(), contract.getStatus(),
                start, end, contract.getCustomerId(),
                profile == null ? null : profile.getWorkplaceId(),
                profile == null ? null : profile.getWorkplaceUnitId(),
                organizationUnit);
    }

    private Workplace workplaceOf(Long workplaceId) {
        return workplaceId == null ? null : workplaceMapper.selectById(workplaceId);
    }

    private WorkplaceUnit unitOf(Long unitId) {
        return unitId == null ? null : workplaceUnitMapper.selectById(unitId);
    }

    private static boolean isLater(LocalDate manual, LocalDate computed) {
        return manual != null && computed != null && manual.isAfter(computed);
    }

    private static boolean onOrAfter(LocalDate end, LocalDate limitation) {
        return limitation != null && !end.isBefore(limitation);
    }
}
