package com.ses.service.compliance;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.entity.Contract;
import com.ses.entity.ContractComplianceProfile;
import com.ses.entity.ContractComplianceSnapshot;
import com.ses.entity.ComplianceSnapshotOperation;
import com.ses.dto.form.IssuerSnapshot;
import com.ses.entity.Customer;
import com.ses.entity.DispatchOffice;
import com.ses.entity.Workplace;
import com.ses.entity.WorkplaceUnit;
import com.ses.mapper.ComplianceSnapshotOperationMapper;
import com.ses.mapper.ContractComplianceProfileMapper;
import com.ses.mapper.ContractComplianceSnapshotMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.DispatchOfficeMapper;
import com.ses.mapper.WorkplaceMapper;
import com.ses.mapper.WorkplaceUnitMapper;
import com.ses.service.IssuerProfileService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.BeanUtils;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * T064 B1: compliance snapshotの作成・再利用（design §5.4・field-mapping §4.1/§4.2）。
 *  - snapshotはUNIQUE(contract_id, snapshot_version)のappend-only（DB triggerでUPDATE/DELETE拒否）。
 *  - 生成の冪等キーは「profile内容＋印字する値全部のhash」（#1020）: 派遣元の名称・住所・
 *    代表者・事業所・許可番号、派遣先の名称、就業事業所・組織単位の値が1つでも変われば
 *    新しい版を作り、変わっていなければ最新snapshotを再利用する。既存行は書き換えない。
 *  - operation row（operation_id一意）＋profile current pointerのversion CASで競合を制御し、
 *    失敗時は同一transactionで全rollback（orphan 0、A/B/Aの履歴を保持）。
 */
@Service
@RequiredArgsConstructor
public class ComplianceSnapshotWriter {

    /** profileHash計算から除外する管理field。 */
    private static final Set<String> EXCLUDED_FIELDS = Set.of(
            "id", "tenantId", "contractId", "currentSnapshotId", "currentSnapshotVersion",
            "version", "createdAt", "updatedAt", "deletedFlag");

    private final ContractComplianceProfileMapper profileMapper;
    private final ContractComplianceSnapshotMapper snapshotMapper;
    private final ComplianceSnapshotOperationMapper operationMapper;
    private final WorkplaceMapper workplaceMapper;
    private final WorkplaceUnitMapper workplaceUnitMapper;
    private final DispatchOfficeMapper dispatchOfficeMapper;
    private final CustomerMapper customerMapper;
    private final IssuerProfileService issuerProfileService;

    /** 労使協定の有効期間の末日をsnapshotへ固定する（#1026）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.LaborAgreementMapper laborAgreementMapper;
    /** 抵触日の判定（#1025）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private LimitationDateService limitationDateService;
    /** 複数休憩の現在値（#1024）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.ComplianceBreakDetailMapper breakDetailMapper;
    /** 個別契約書の交付記録（差異の比較相手、#1024）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.DocumentDeliveryMapper deliveryMapper;

    /**
     * 契約のcompliance snapshotを保証する。
     * 最新snapshotのhashが現在profileの内容hashと一致すれば再利用（冪等）、
     * 異なれば新versionを作成してcurrent pointerをCASで進める。
     */
    @Transactional(rollbackFor = Exception.class)
    public ContractComplianceSnapshot ensureSnapshot(Contract contract, ContractComplianceProfile profile) {
        PrintedValues printed = resolvePrintedValues(contract, profile);
        String hash = snapshotHash(profile, printed);
        ContractComplianceSnapshot latest = latestSnapshot(contract.getId());
        if (latest != null && hash.equals(latest.getSnapshotHash())) {
            return latest;
        }
        int nextVersion = latest == null ? 1 : latest.getSnapshotVersion() + 1;

        ContractComplianceSnapshot snapshot = new ContractComplianceSnapshot();
        copyFromProfile(snapshot, contract, profile, printed);
        snapshot.setTenantId("default");
        snapshot.setContractId(contract.getId());
        snapshot.setSnapshotVersion(nextVersion);
        snapshot.setSnapshotHash(hash);
        snapshot.setSnapshotAt(LocalDateTime.now());
        try {
            snapshotMapper.insert(snapshot);
        } catch (DuplicateKeyException e) {
            // 並行生成: 同一versionのINSERT競合。相手が同じ内容なら最新を再利用する。
            ContractComplianceSnapshot concurrent = latestSnapshot(contract.getId());
            if (concurrent != null && hash.equals(concurrent.getSnapshotHash())) {
                return concurrent;
            }
            throw BusinessException.of(409, "contract.compliance.snapshotConflict");
        }

        ComplianceSnapshotOperation operation = new ComplianceSnapshotOperation();
        operation.setOperationId("GEN:" + contract.getId() + ":" + nextVersion);
        operation.setScopeType("CONTRACT");
        operation.setContractId(contract.getId());
        operation.setExpectedVersion(profile.getCurrentSnapshotVersion());
        operation.setResultingSnapshotId(snapshot.getId());
        operation.setRequestHash(hash);
        operation.setStatus("SUCCEEDED");
        try {
            operationMapper.insert(operation);
        } catch (DuplicateKeyException e) {
            throw BusinessException.of(409, "contract.compliance.snapshotConflict");
        }

        profile.setCurrentSnapshotId(snapshot.getId());
        profile.setCurrentSnapshotVersion(nextVersion);
        int rows = profileMapper.updateById(profile);
        if (rows == 0) {
            throw BusinessException.of(409, "contract.compliance.snapshotConflict");
        }
        return snapshot;
    }

    /** 最新snapshot（version降順の先頭）。 */
    public ContractComplianceSnapshot latestSnapshot(Long contractId) {
        List<ContractComplianceSnapshot> list = snapshotMapper.selectList(
                new LambdaQueryWrapper<ContractComplianceSnapshot>()
                        .eq(ContractComplianceSnapshot::getContractId, contractId)
                        .orderByDesc(ContractComplianceSnapshot::getSnapshotVersion)
                        .last("LIMIT 1"));
        return list.isEmpty() ? null : list.get(0);
    }

    /**
     * profileの業務field＋印字する値全部から決定的内容hashを計算する（冪等キー、#1020）。
     * 会社名・事業所・組織単位などを直してもprofile保存なしで新しい版になるよう、
     * snapshotへ固定する当事者・事業所の値をすべて含める。
     */
    public String snapshotHash(ContractComplianceProfile profile, PrintedValues printed) {
        String canonical = java.util.Arrays.stream(ContractComplianceProfile.class.getDeclaredFields())
                .filter(field -> !field.isSynthetic())
                .map(java.lang.reflect.Field::getName)
                .filter(name -> !EXCLUDED_FIELDS.contains(name))
                .sorted(Comparator.naturalOrder())
                .map(name -> name + "=" + readField(profile, name))
                .collect(Collectors.joining("|"));
        return sha256(canonical + "|" + printed.canonical());
    }

    /** snapshotへ固定する印字値（派遣元・派遣先・就業事業所・組織単位）。hash対象を兼ねる。 */
    public record PrintedValues(
            String partyName, String partyAddress, String partyRepresentative,
            String dispatchOfficeName, String dispatchOfficeAddress,
            String dispatchOfficePhone, String dispatchLicenseNumber,
            String customerName,
            String workplaceName, String workplaceAddress, String workplacePhone,
            String organizationUnit, String organizationHeadTitle, String organizationUnitPhone,
            String laborAgreementValidTo,
            String workplaceLimitationDate, String organizationLimitationDate,
            String limitationExemptionType, String limitationExemptionBasis, String limitationAssessed,
            String contractNo, String contractDate,
            String breakDetailsSnapshot, String notificationDifferenceDetail,
            String individualContractSnapshotId) {

        /** 旧呼び出し互換（抵触日なし）。 */
        public PrintedValues(String partyName, String partyAddress, String partyRepresentative,
                             String dispatchOfficeName, String dispatchOfficeAddress,
                             String dispatchOfficePhone, String dispatchLicenseNumber,
                             String customerName,
                             String workplaceName, String workplaceAddress, String workplacePhone,
                             String organizationUnit, String organizationHeadTitle,
                             String organizationUnitPhone) {
            this(partyName, partyAddress, partyRepresentative, dispatchOfficeName, dispatchOfficeAddress,
                    dispatchOfficePhone, dispatchLicenseNumber, customerName, workplaceName,
                    workplaceAddress, workplacePhone, organizationUnit, organizationHeadTitle,
                    organizationUnitPhone, null, null, null, null, null, null,
                    null, null, null, null, null);
        }

        String canonical() {
            return String.join("|",
                    "partyName=" + value(partyName),
                    "partyAddress=" + value(partyAddress),
                    "partyRepresentative=" + value(partyRepresentative),
                    "dispatchOfficeName=" + value(dispatchOfficeName),
                    "dispatchOfficeAddress=" + value(dispatchOfficeAddress),
                    "dispatchOfficePhone=" + value(dispatchOfficePhone),
                    "dispatchLicenseNumber=" + value(dispatchLicenseNumber),
                    "customerName=" + value(customerName),
                    "workplaceName=" + value(workplaceName),
                    "workplaceAddress=" + value(workplaceAddress),
                    "workplacePhone=" + value(workplacePhone),
                    "organizationUnit=" + value(organizationUnit),
                    "organizationHeadTitle=" + value(organizationHeadTitle),
                    "organizationUnitPhone=" + value(organizationUnitPhone),
                    "laborAgreementValidTo=" + value(laborAgreementValidTo),
                    "workplaceLimitationDate=" + value(workplaceLimitationDate),
                    "organizationLimitationDate=" + value(organizationLimitationDate),
                    "limitationExemptionType=" + value(limitationExemptionType),
                    "limitationExemptionBasis=" + value(limitationExemptionBasis),
                    "limitationAssessed=" + value(limitationAssessed),
                    "contractNo=" + value(contractNo),
                    "contractDate=" + value(contractDate),
                    "breakDetailsSnapshot=" + value(breakDetailsSnapshot));
            // 個別契約書との差異（notificationDifferenceDetail）と、その比較相手の
            // snapshot ID は内容hashに入れない（#1089）。差異は「最後に交付した
            // 個別契約書」との比較結果であり、個別契約書を交付するたびに比較相手が
            // 自分自身へ進むため、hashに入れると内容が同じでも毎回新しいsnapshotと
            // 交付記録が増える。差異の印字値は派遣先通知書の生成時に現在値で
            // 組み立て直し、交付の冪等キー側で区別する。
        }

        private static String value(String v) {
            return v == null ? "∅" : v;
        }
    }

    /**
     * 印字値を現在のマスタ・設定から解決する（#1020）。
     * 派遣元の名称・住所・代表者は発行法人プロフィール（無ければlegacy company.*）から、
     * 事業所・許可番号は派遣元事業所から、派遣先の名称は顧客から取る。
     * 値が無い項目は空のままにし、推測で埋めない。
     */
    public PrintedValues resolvePrintedValues(Contract contract, ContractComplianceProfile profile) {
        IssuerSnapshot issuer = issuerProfileService.resolve(contract.getLegalEntityId(), null);
        DispatchOffice office = resolveDispatchOffice(contract, profile);
        Customer customer = contract.getCustomerId() == null ? null
                : customerMapper.selectById(contract.getCustomerId());
        Workplace workplace = profile.getWorkplaceId() == null ? null
                : workplaceMapper.selectById(profile.getWorkplaceId());
        WorkplaceUnit unit = profile.getWorkplaceUnitId() == null ? null
                : workplaceUnitMapper.selectById(profile.getWorkplaceUnitId());
        // 抵触日の印字値（#1025）: 事業所単位は派遣先の通知の日付だけを使い、参考値は印字しない。
        // 個人単位は計算した日付を優先する。対象外は理由と根拠を固定する。
        com.ses.dto.compliance.LimitationAssessmentDto assessment =
                limitationDateService == null || !"派遣".equals(contract.getContractType())
                        ? null : limitationDateService.assess(contract, profile);
        String workplaceLimitation = null;
        String organizationLimitation = null;
        String exemptionType = null;
        String exemptionBasis = null;
        if (assessment != null && assessment.isExempt()) {
            exemptionType = assessment.getExemptionType();
            exemptionBasis = assessment.getExemptionBasis();
        } else if (assessment != null) {
            workplaceLimitation = LimitationDateService.SOURCE_NOTICE.equals(assessment.getWorkplaceSource())
                    && assessment.getWorkplaceDate() != null
                    ? assessment.getWorkplaceDate().toString() : null;
            java.time.LocalDate organization = assessment.getOrganizationDate() != null
                    ? assessment.getOrganizationDate() : profile.getOrganizationLimitationDate();
            organizationLimitation = organization == null ? null : organization.toString();
            // profileに残る理由は使わない。無期から有期へ直した後などに、今の判定と違う理由を印字しないため。
        }
        String breakDetailsSnapshot = breakDetailsSnapshot(contract, profile);
        ContractComplianceSnapshot baseline = individualContractBaseline(contract);
        ContractComplianceSnapshot candidate = new ContractComplianceSnapshot();
        org.springframework.beans.BeanUtils.copyProperties(profile, candidate);
        candidate.setDispatchFrom(profile.getDispatchPeriodStart());
        candidate.setDispatchTo(profile.getDispatchPeriodEnd());
        candidate.setWorkplaceName(workplace == null ? null : workplace.getName());
        candidate.setWorkplaceAddress(workplace == null ? null : workplace.getAddress());
        candidate.setWorkplacePhone(workplace == null ? null : workplace.getPhone());
        candidate.setOrganizationUnit(unit != null ? unit.getName()
                : (workplace == null ? null : workplace.getOrganizationUnit()));
        candidate.setBreakDetailsSnapshot(breakDetailsSnapshot);
        String notificationDifference = NotificationDifference.compare(baseline, candidate);
        return new PrintedValues(
                issuer == null ? null : issuer.legalName(),
                issuer == null ? null : emptyToNull(issuer.addressLine()),
                issuer == null ? null : issuer.representativeName(),
                office == null ? null : office.getName(),
                office == null ? null : office.getAddress(),
                office == null ? null : office.getPhone(),
                office == null ? null : office.getLicenseNumber(),
                customer == null ? null : customer.getCompanyName(),
                workplace == null ? null : workplace.getName(),
                workplace == null ? null : workplace.getAddress(),
                workplace == null ? null : workplace.getPhone(),
                unit != null ? unit.getName()
                        : (workplace == null ? null : workplace.getOrganizationUnit()),
                unit == null ? null : unit.getHeadTitle(),
                unit == null ? null : unit.getPhone(),
                laborAgreementValidTo(profile),
                workplaceLimitation, organizationLimitation, exemptionType, exemptionBasis,
                assessment == null ? null : "1",
                contract.getContractNo(),
                contract.getContractDate() == null ? null : contract.getContractDate().toString(),
                breakDetailsSnapshot, notificationDifference,
                baseline == null || baseline.getId() == null ? null
                        : String.valueOf(baseline.getId()));
    }

    /**
     * 派遣元事業所を解決する。profileで選択されていればその行（無効でも過去の表示を保つ）、
     * 未選択なら {@link DispatchOfficeSelector#defaultOf} の既定を使う（#1020）。
     * 契約と違う法人の事業所は、選択済みでも印字しない（名称と許可番号の法人が食い違うため）。
     */
    private DispatchOffice resolveDispatchOffice(Contract contract, ContractComplianceProfile profile) {
        if (profile.getDispatchOfficeId() != null) {
            DispatchOffice selected = dispatchOfficeMapper.selectById(profile.getDispatchOfficeId());
            return selected != null && DispatchOfficeSelector.isUsable(selected, contract.getLegalEntityId())
                    ? selected : null;
        }
        List<DispatchOffice> active = dispatchOfficeMapper.selectList(
                new LambdaQueryWrapper<DispatchOffice>()
                        .eq(DispatchOffice::getStatus, "ACTIVE")
                        .orderByAsc(DispatchOffice::getId));
        return DispatchOfficeSelector.defaultOf(active, contract.getLegalEntityId());
    }

    private static String emptyToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private String readField(ContractComplianceProfile profile, String fieldName) {
        try {
            java.lang.reflect.Field field = ContractComplianceProfile.class.getDeclaredField(fieldName);
            field.setAccessible(true);
            Object value = field.get(profile);
            return value == null ? "∅" : String.valueOf(value);
        } catch (NoSuchFieldException | IllegalAccessException e) {
            throw new IllegalStateException("fieldがentityに存在しません: " + fieldName, e);
        }
    }

    private void copyFromProfile(ContractComplianceSnapshot snapshot, Contract contract,
                                 ContractComplianceProfile profile, PrintedValues printed) {
        BeanUtils.copyProperties(profile, snapshot);
        // profileの管理列（id/created_at等）をsnapshotへ複写しない。versionは@Version制御へ委ねる。
        snapshot.setId(null);
        snapshot.setCreatedAt(null);
        snapshot.setUpdatedAt(null);
        snapshot.setContractNo(contract.getContractNo());
        snapshot.setContractDate(contract.getContractDate());
        snapshot.setDispatchFrom(profile.getDispatchPeriodStart());
        snapshot.setDispatchTo(profile.getDispatchPeriodEnd());
        // 当事者・事業所の印字値は解決済みの値をそのまま固定する（#1020）。
        snapshot.setPartyName(printed.partyName());
        snapshot.setPartyAddress(printed.partyAddress());
        snapshot.setPartyRepresentative(printed.partyRepresentative());
        snapshot.setDispatchOfficeName(printed.dispatchOfficeName());
        snapshot.setDispatchOfficeAddress(printed.dispatchOfficeAddress());
        snapshot.setDispatchOfficePhone(printed.dispatchOfficePhone());
        snapshot.setDispatchLicenseNumber(printed.dispatchLicenseNumber());
        snapshot.setCustomerName(printed.customerName());
        snapshot.setWorkplaceName(printed.workplaceName());
        snapshot.setWorkplaceAddress(printed.workplaceAddress());
        snapshot.setWorkplaceDepartment(printed.organizationUnit());
        snapshot.setWorkplacePhone(printed.workplacePhone());
        snapshot.setOrganizationUnit(printed.organizationUnit());
        snapshot.setOrganizationHeadTitle(printed.organizationHeadTitle());
        snapshot.setOrganizationUnitPhone(printed.organizationUnitPhone());
        snapshot.setBreakDetailsSnapshot(printed.breakDetailsSnapshot());
        snapshot.setNotificationDifferenceDetail(printed.notificationDifferenceDetail());
        snapshot.setLaborAgreementValidTo(printed.laborAgreementValidTo() == null
                ? null : java.time.LocalDate.parse(printed.laborAgreementValidTo()));
        // 抵触日は印字値として固定する（#1025）。判定が無い旧経路ではprofileの値をそのまま使う。
        if (printed.limitationAssessed() != null) {
            snapshot.setWorkplaceLimitationDate(printed.workplaceLimitationDate() == null
                    ? null : java.time.LocalDate.parse(printed.workplaceLimitationDate()));
            snapshot.setOrganizationLimitationDate(printed.organizationLimitationDate() == null
                    ? null : java.time.LocalDate.parse(printed.organizationLimitationDate()));
            snapshot.setLimitationExemptionType(printed.limitationExemptionType());
            snapshot.setLimitationExemptionBasis(printed.limitationExemptionBasis());
            if (printed.limitationExemptionType() == null) {
                // 対象外でなければ、profileに残る対象外の詳細・期間も固定しない。
                snapshot.setLimitationExemptionDetail(null);
                snapshot.setLimitationExemptionFrom(null);
                snapshot.setLimitationExemptionTo(null);
            }
        }
    }

    /**
     * 休憩の印字値（#1024）。複数休憩の現在の一式があればそれを、
     * 無ければ旧1件の開始・終了を使う。どちらも無ければ「なし」ではなく空にし、
     * 必須項目の不足として生成を止める（休憩なしの明示は取消の一式で表す）。
     */
    private String breakDetailsSnapshot(Contract contract, ContractComplianceProfile profile) {
        List<ComplianceBreaks.BreakTime> breaks = currentBreaks(contract, profile);
        if (breaks == null) {
            return null;
        }
        return ComplianceBreaks.format(breaks);
    }

    /**
     * 台帳一覧（#1243）用に、複数契約の休憩印字値をまとめて解決する。
     * 契約ごとに currentBreaks を呼ぶのと同じ値になるよう、detail行を
     * contract_id IN で1回（1000件ずつ）だけ読む。戻り値は contractId → 印字値
     * （null の契約はキー自体を持たない）。
     */
    public java.util.Map<Long, String> breakDetailsSnapshots(
            java.util.Map<Long, ContractComplianceProfile> profileByContractId) {
        java.util.Map<Long, List<com.ses.entity.ComplianceBreakDetail>> rowsByContract =
                new java.util.HashMap<>();
        if (breakDetailMapper != null && !profileByContractId.isEmpty()) {
            List<Long> contractIds = new ArrayList<>(profileByContractId.keySet());
            for (int i = 0; i < contractIds.size(); i += 1000) {
                List<Long> chunk = contractIds.subList(i,
                        Math.min(contractIds.size(), i + 1000));
                for (com.ses.entity.ComplianceBreakDetail row : breakDetailMapper.selectList(
                        new LambdaQueryWrapper<com.ses.entity.ComplianceBreakDetail>()
                                .in(com.ses.entity.ComplianceBreakDetail::getContractId, chunk)
                                .orderByAsc(com.ses.entity.ComplianceBreakDetail::getId))) {
                    rowsByContract.computeIfAbsent(row.getContractId(),
                            key -> new ArrayList<>()).add(row);
                }
            }
        }
        java.util.Map<Long, String> result = new java.util.HashMap<>();
        profileByContractId.forEach((contractId, profile) -> {
            List<ComplianceBreaks.BreakTime> breaks = null;
            if (breakDetailMapper != null && contractId != null) {
                breaks = ComplianceBreaks.currentFromDetails(
                        rowsByContract.getOrDefault(contractId, List.of()),
                        profile.getWorkStartMinute());
            }
            if (breaks == null) {
                breaks = profile.getBreakStartMinute() == null
                        || profile.getBreakEndMinute() == null
                        ? null
                        : ComplianceBreaks.fromLegacy(profile.getBreakStartMinute(),
                                profile.getBreakEndMinute());
            }
            if (breaks != null) {
                result.put(contractId, ComplianceBreaks.format(breaks));
            }
        });
        return result;
    }

    /**
     * 現在の休憩。detail行の一式があればそれ（空は休憩なしの明示）、
     * 無ければ旧1件の値（無ければ null）。
     */
    public List<ComplianceBreaks.BreakTime> currentBreaks(Contract contract,
                                                          ContractComplianceProfile profile) {
        if (breakDetailMapper != null && contract.getId() != null) {
            List<com.ses.entity.ComplianceBreakDetail> rows = breakDetailMapper.selectList(
                    new LambdaQueryWrapper<com.ses.entity.ComplianceBreakDetail>()
                            .eq(com.ses.entity.ComplianceBreakDetail::getContractId, contract.getId())
                            .orderByAsc(com.ses.entity.ComplianceBreakDetail::getId));
            List<ComplianceBreaks.BreakTime> current = ComplianceBreaks.currentFromDetails(
                    rows, profile.getWorkStartMinute());
            if (current != null) {
                return current;
            }
        }
        if (profile.getBreakStartMinute() == null || profile.getBreakEndMinute() == null) {
            return null;
        }
        return ComplianceBreaks.fromLegacy(profile.getBreakStartMinute(), profile.getBreakEndMinute());
    }

    /**
     * 差異の比較相手（最後に交付した個別契約書のsnapshot、#1024）。
     * 交付記録が無ければ null（比較できない旨を帳票へ出す）。
     */
    private ContractComplianceSnapshot individualContractBaseline(Contract contract) {
        if (deliveryMapper == null || contract.getId() == null) {
            return null;
        }
        List<com.ses.entity.DocumentDelivery> deliveries = deliveryMapper.selectList(
                new LambdaQueryWrapper<com.ses.entity.DocumentDelivery>()
                        .eq(com.ses.entity.DocumentDelivery::getContractId, contract.getId())
                        .eq(com.ses.entity.DocumentDelivery::getDocumentType,
                                ComplianceDocumentGenerator.TYPE_INDIVIDUAL_CONTRACT)
                        .eq(com.ses.entity.DocumentDelivery::getGenerationState, "READY")
                        .isNotNull(com.ses.entity.DocumentDelivery::getProfileSnapshotId)
                        .orderByDesc(com.ses.entity.DocumentDelivery::getId)
                        .last("LIMIT 1"));
        if (deliveries.isEmpty()) {
            return null;
        }
        return snapshotMapper.selectById(deliveries.get(0).getProfileSnapshotId());
    }

    /**
     * 今の内容の候補snapshot（保存しない）。交付後に内容が変わったかの判定に使う（#1024）。
     */
    public ContractComplianceSnapshot candidateSnapshot(Contract contract,
                                                        ContractComplianceProfile profile) {
        PrintedValues printed = resolvePrintedValues(contract, profile);
        ContractComplianceSnapshot candidate = new ContractComplianceSnapshot();
        copyFromProfile(candidate, contract, profile, printed);
        candidate.setTenantId("default");
        candidate.setContractId(contract.getId());
        return candidate;
    }

    /** 選択した労使協定の有効期間の末日（明示書へ印字する値。協定が無ければnull）。 */
    private String laborAgreementValidTo(ContractComplianceProfile profile) {
        if (profile.getLaborAgreementId() == null || laborAgreementMapper == null) {
            return null;
        }
        com.ses.entity.LaborAgreement agreement = laborAgreementMapper.selectById(profile.getLaborAgreementId());
        return agreement == null || agreement.getValidTo() == null
                ? null : agreement.getValidTo().toString();
    }

    private String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder builder = new StringBuilder();
            for (byte b : bytes) {
                builder.append(String.format("%02x", b));
            }
            return builder.toString();
        } catch (Exception e) {
            throw new IllegalStateException("hash計算に失敗しました", e);
        }
    }

    /** 現在のprofile内容が最新snapshotと同一か（帳票生成の冪等判定用）。 */
    public boolean isCurrentProfileSnapshotted(Contract contract, ContractComplianceProfile profile) {
        ContractComplianceSnapshot latest = latestSnapshot(contract.getId());
        return latest != null && snapshotHash(profile, resolvePrintedValues(contract, profile))
                .equals(latest.getSnapshotHash());
    }
}
