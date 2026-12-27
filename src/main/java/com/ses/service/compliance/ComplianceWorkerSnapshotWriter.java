package com.ses.service.compliance;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.entity.Contract;
import com.ses.entity.ContractComplianceProfile;
import com.ses.entity.ContractComplianceWorkerSnapshot;
import com.ses.entity.ContractComplianceWorkerState;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerDispatchEmployment;
import com.ses.mapper.ContractComplianceWorkerSnapshotMapper;
import com.ses.mapper.ContractComplianceWorkerStateMapper;
import com.ses.mapper.EngineerDispatchEmploymentMapper;
import com.ses.mapper.EngineerMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * worker snapshot の作成・再利用（#1021 HK-02、design §5.5・§5.6）。
 *  - 帳票生成時に要員・雇用条件（生成日に有効な行）・保険の現在値から組み立てる。
 *  - 内容 hash が現行版と同じなら旧版を再利用し、変われば版を1つ進める。旧行は書き換えない。
 *  - t_contract_compliance_worker_state の行を SELECT ... FOR UPDATE で押さえ、
 *    current pointer を version CAS で切り替えるため、並行生成でも同じ版を2件作らない。
 *  - 作る snapshot の snapshot_at は交付時刻 deliveredAt（秒以下切り捨て）を超えない。
 *    lock を待つ間に相手が作った版を再利用した時だけ deliveredAt より後になり得るので、
 *    呼び出し側は交付時刻をその版の snapshot_at に合わせる。
 * プレビュー用は保存しない組み立てだけを行う（previewAssessment）。
 */
@Service
@RequiredArgsConstructor
public class ComplianceWorkerSnapshotWriter {

    private final EngineerMapper engineerMapper;
    private final EngineerDispatchEmploymentMapper employmentMapper;
    private final ContractComplianceWorkerSnapshotMapper workerSnapshotMapper;
    private final ContractComplianceWorkerStateMapper workerStateMapper;

    /** 派遣契約かどうか（worker snapshot の対象）。 */
    public static boolean isDispatch(Contract contract) {
        return contract != null && "派遣".equals(contract.getContractType());
    }

    /** 年齢判定の基準になる派遣開始日（profile 優先、無ければ契約開始日）。 */
    public static LocalDate dispatchStart(Contract contract, ContractComplianceProfile profile) {
        if (profile != null && profile.getDispatchPeriodStart() != null) {
            return profile.getDispatchPeriodStart();
        }
        return contract == null ? null : contract.getStartDate();
    }

    /**
     * 雇用条件と60歳以上の別（#1518）を決める基準日。今の雇用条件を印字するため基準は asOf（生成日）で、
     * 派遣期間の外なら開始日か終了日へ寄せる。派遣開始日が無ければ null。
     */
    public static LocalDate employmentReferenceDate(Contract contract, ContractComplianceProfile profile,
                                                    LocalDate asOf) {
        LocalDate end = profile != null && profile.getDispatchPeriodEnd() != null
                ? profile.getDispatchPeriodEnd() : (contract == null ? null : contract.getEndDate());
        return clampToDispatch(dispatchStart(contract, profile), end, asOf);
    }

    /** asOf が派遣期間の外なら開始日か終了日へ寄せる。派遣開始日が無ければ null。 */
    public static LocalDate clampToDispatch(LocalDate start, LocalDate end, LocalDate asOf) {
        if (start == null || asOf == null || asOf.isBefore(start)) {
            return start;
        }
        return end != null && !end.isBefore(start) && asOf.isAfter(end) ? end : asOf;
    }

    /**
     * 現在値から snapshot 候補と不足項目を組み立てる（保存しない）。
     * 本番生成の可否判定とプレビュー表示の両方で使う。
     *
     * @param employerName 雇用主名称（発行法人プロフィールの法人名＝派遣元）
     * @param asOf         生成日。この日に有効な雇用条件を使う
     */
    public WorkerSnapshotAssembler.Assessment assess(Contract contract, ContractComplianceProfile profile,
                                                     String employerName, LocalDate asOf) {
        Engineer engineer = contract.getEngineerId() == null ? null
                : engineerMapper.selectById(contract.getEngineerId());
        LocalDate start = dispatchStart(contract, profile);
        EngineerDispatchEmployment employment = null;
        if (contract.getEngineerId() != null && start != null) {
            List<EngineerDispatchEmployment> rows = employmentMapper.selectList(
                    new LambdaQueryWrapper<EngineerDispatchEmployment>()
                            .eq(EngineerDispatchEmployment::getEngineerId, contract.getEngineerId()));
            employment = WorkerSnapshotAssembler.selectValidAt(rows,
                    employmentReferenceDate(contract, profile, asOf));
        }
        WorkerSnapshotAssembler.Assessment assessment =
                WorkerSnapshotAssembler.assess(engineer, employment, profile, start,
                        employmentReferenceDate(contract, profile, asOf), employerName);
        if (employerName != null && !employerName.isBlank()) {
            return assessment;
        }
        // 雇用主の名称は要員ではなく発行法人の登録漏れなので、指摘（rule）ではなくここで足す。
        List<WorkerSnapshotAssembler.MissingItem> missing = new ArrayList<>(assessment.missing());
        missing.add(new WorkerSnapshotAssembler.MissingItem("EMPLOYER_NAME", "雇用主の名称"));
        return new WorkerSnapshotAssembler.Assessment(assessment.candidate(), List.copyOf(missing));
    }

    /**
     * 本番帳票用の worker snapshot を保証する。
     * 不足項目があれば BusinessException（不足項目名を日本語で含む）で止める。
     * 呼び出し側の transaction 内で実行し、生成全体と一緒に commit / rollback する。
     */
    @Transactional(rollbackFor = Exception.class)
    public ContractComplianceWorkerSnapshot ensureWorkerSnapshot(Contract contract,
                                                                 ContractComplianceProfile profile,
                                                                 String employerName,
                                                                 String tenantId,
                                                                 LocalDateTime deliveredAt) {
        WorkerSnapshotAssembler.Assessment assessment = assess(contract, profile, employerName,
                deliveredAt.toLocalDate());
        if (!assessment.complete()) {
            throw BusinessException.of(400, "contract.compliance.missingWorkerEmployment",
                    assessment.missingFingerprint());
        }
        ContractComplianceWorkerSnapshot candidate = assessment.candidate();
        String hash = WorkerSnapshotAssembler.contentHash(candidate);
        Long contractId = contract.getId();
        Long workerId = contract.getEngineerId();

        ContractComplianceWorkerState state = lockState(contractId, workerId, tenantId);

        ContractComplianceWorkerSnapshot current = currentSnapshot(state, contractId, workerId);
        // lock を待つ間に相手が作った版は deliveredAt より後の時刻になり得る。その時刻へ合わせて再利用する。
        // 今より未来の時刻の行は異常な旧行なので合わせない。
        if (current != null && current.getSnapshotAt() != null
                && current.getSnapshotAt().isAfter(deliveredAt)
                && !current.getSnapshotAt().isAfter(LocalDateTime.now())) {
            deliveredAt = current.getSnapshotAt();
        }
        // 再利用するのは deliveredAt 以前に確定した版だけ（snapshot_at が NULL・未来の旧行は選ばない）。
        if (current != null && hash.equals(current.getSnapshotHash())
                && current.getSnapshotAt() != null
                && !current.getSnapshotAt().isAfter(deliveredAt)) {
            // 内容が同じなら旧版を再利用する。pointer が旧行を指していない場合だけ合わせる。
            if (!current.getId().equals(state.getCurrentSnapshotId())) {
                switchPointer(state, current);
            }
            return current;
        }

        int nextVersion = nextVersion(state, contractId, workerId);
        candidate.setTenantId(tenantId);
        candidate.setContractId(contractId);
        candidate.setWorkerId(workerId);
        candidate.setSnapshotVersion(nextVersion);
        candidate.setSnapshotHash(hash);
        candidate.setOperationId("WORKER-GEN:" + contractId + ":" + workerId + ":" + nextVersion);
        // deliveredAt 以前の snapshot だけが選ばれるため、snapshot_at は deliveredAt を超えない。
        candidate.setSnapshotAt(deliveredAt);
        try {
            workerSnapshotMapper.insert(candidate);
        } catch (DuplicateKeyException e) {
            // state 行のロックで直列化しているため通常は起きない。起きたら競合として止める。
            throw BusinessException.of(409, "contract.compliance.snapshotConflict");
        }
        switchPointer(state, candidate);
        return candidate;
    }

    /** worker state 行を用意してロックし、最新の内容を返す。並行生成はここで1件ずつになる。 */
    private ContractComplianceWorkerState lockState(Long contractId, Long workerId, String tenantId) {
        workerStateMapper.ensureRow(tenantId, contractId, workerId);
        ContractComplianceWorkerState state = selectStateForUpdate(contractId, workerId);
        if (state == null) {
            throw BusinessException.of(409, "contract.compliance.snapshotConflict");
        }
        return state;
    }

    private ContractComplianceWorkerState selectStateForUpdate(Long contractId, Long workerId) {
        List<ContractComplianceWorkerState> list = workerStateMapper.selectList(
                new LambdaQueryWrapper<ContractComplianceWorkerState>()
                        .eq(ContractComplianceWorkerState::getContractId, contractId)
                        .eq(ContractComplianceWorkerState::getWorkerId, workerId)
                        .last("LIMIT 1 FOR UPDATE"));
        return list.isEmpty() ? null : list.get(0);
    }

    /**
     * 現行版の snapshot。state の pointer が指す行を正とし、
     * pointer が無い既存行（手作業で入れた旧行など）は最新版を現行とみなす。
     */
    private ContractComplianceWorkerSnapshot currentSnapshot(ContractComplianceWorkerState state,
                                                             Long contractId, Long workerId) {
        if (state.getCurrentSnapshotId() != null) {
            // 普通の読取りは transaction 開始時点の内容を返し、相手が作ったばかりの版を見落とす。
            // pointer の指す行は必ず在るので、主キー1点の FOR UPDATE で最新を読む（gap lock にならない）。
            List<ContractComplianceWorkerSnapshot> pointed = workerSnapshotMapper.selectList(
                    new LambdaQueryWrapper<ContractComplianceWorkerSnapshot>()
                            .eq(ContractComplianceWorkerSnapshot::getId, state.getCurrentSnapshotId())
                            .last("FOR UPDATE"));
            if (!pointed.isEmpty()) {
                return pointed.get(0);
            }
        }
        return latestSnapshot(contractId, workerId);
    }

    private ContractComplianceWorkerSnapshot latestSnapshot(Long contractId, Long workerId) {
        List<ContractComplianceWorkerSnapshot> list = workerSnapshotMapper.selectList(
                new LambdaQueryWrapper<ContractComplianceWorkerSnapshot>()
                        .eq(ContractComplianceWorkerSnapshot::getContractId, contractId)
                        .eq(ContractComplianceWorkerSnapshot::getWorkerId, workerId)
                        .orderByDesc(ContractComplianceWorkerSnapshot::getSnapshotVersion)
                        .last("LIMIT 1"));
        return list.isEmpty() ? null : list.get(0);
    }

    private int nextVersion(ContractComplianceWorkerState state, Long contractId, Long workerId) {
        // 並行生成の版は lock 済みの state の版で分かる。最新行の読取りは pointer の無い旧行のため。
        ContractComplianceWorkerSnapshot latest = latestSnapshot(contractId, workerId);
        int fromLatest = latest == null || latest.getSnapshotVersion() == null
                ? 0 : latest.getSnapshotVersion();
        int fromState = state.getCurrentSnapshotVersion() == null ? 0 : state.getCurrentSnapshotVersion();
        return Math.max(fromLatest, fromState) + 1;
    }

    /** current pointer を version CAS で切り替える。失敗したら生成全体を止める。 */
    private void switchPointer(ContractComplianceWorkerState state,
                               ContractComplianceWorkerSnapshot snapshot) {
        state.setCurrentSnapshotId(snapshot.getId());
        state.setCurrentSnapshotVersion(snapshot.getSnapshotVersion());
        int rows = workerStateMapper.updateById(state);
        if (rows == 0) {
            throw BusinessException.of(409, "contract.compliance.snapshotConflict");
        }
    }
}
