package com.ses.service.attendance.overtime;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.attendance.overtime.OvertimeAgreementDto;
import com.ses.dto.attendance.overtime.OvertimeAgreementSaveRequest;
import com.ses.dto.attendance.overtime.OvertimeApplicabilityDto;
import com.ses.dto.attendance.overtime.OvertimeApplicabilityUpdateRequest;
import com.ses.entity.ContractComplianceProfile;
import com.ses.entity.Engineer;
import com.ses.entity.OrganizationUnit;
import com.ses.entity.OvertimeAgreement;
import com.ses.mapper.ContractComplianceProfileMapper;
import com.ses.mapper.OrganizationUnitMapper;
import com.ses.mapper.OvertimeAgreementMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 36協定（m_overtime_agreement）の登録・変更・削除（#1131）。
 *
 * <p>これまで行を作る入口が無く、{@link OvertimeAgreementResolver} が常に
 * null を返して残業上限の判定が働かなかった。ここで登録した行を resolver と
 * 契約コンプライアンスの「36協定」選択肢がそのまま拾う。</p>
 *
 * <p>権限は管理者と HR だけ（画面で隠すだけにせず service でも確かめる）。
 * 対象月判定は月初 asOf のため、適用開始は月初でなければならない
 * （DB の CHECK と同じ）。同じ法人で有効期間が重なる行は、対象月の協定が
 * 一意に決まらなくなるため登録させない。</p>
 */
@Service
@RequiredArgsConstructor
public class OvertimeAgreementAdminService {

    private final OvertimeAgreementMapper overtimeAgreementMapper;
    private final OrganizationUnitMapper organizationUnitMapper;
    private final ContractComplianceProfileMapper contractComplianceProfileMapper;
    private final com.ses.service.security.OrganizationScopeService organizationScopeService;
    private final com.ses.mapper.EngineerMapper engineerMapper;

    @Transactional(readOnly = true)
    public List<OvertimeAgreementDto> listAgreements() {
        requireAdminOrHr();
        Map<Long, String> legalEntityNames = legalEntityNames();
        return overtimeAgreementMapper.selectList(new LambdaQueryWrapper<OvertimeAgreement>()
                        .orderByAsc(OvertimeAgreement::getLegalEntityId)
                        .orderByDesc(OvertimeAgreement::getValidFrom)
                        .orderByDesc(OvertimeAgreement::getId))
                .stream()
                .map(agreement -> OvertimeAgreementDto.from(
                        agreement, legalEntityNames.get(agreement.getLegalEntityId())))
                .toList();
    }

    @Transactional(rollbackFor = Exception.class)
    public OvertimeAgreementDto createAgreement(OvertimeAgreementSaveRequest request) {
        requireAdminOrHr();
        validate(request, null);
        OvertimeAgreement agreement = new OvertimeAgreement();
        applyRequest(agreement, request);
        agreement.setVersion(0);
        overtimeAgreementMapper.insert(agreement);
        return OvertimeAgreementDto.from(overtimeAgreementMapper.selectById(agreement.getId()),
                legalEntityNames().get(agreement.getLegalEntityId()));
    }

    @Transactional(rollbackFor = Exception.class)
    public OvertimeAgreementDto updateAgreement(Long id, OvertimeAgreementSaveRequest request) {
        requireAdminOrHr();
        // 最初の読取りから対象行をX lockする（現在読取り）。通常の読取りを先にすると
        // REPEATABLE READ の snapshot がその時点で固定され、validate の法人lockの後に行う
        // 期間重複の確認が、同時に commit された行を見落とす（登録経路は法人lockが最初の
        // 読取りのため起きない）。旧法人の特定と version の照合も lock 済みの現在値で行う。
        OvertimeAgreement agreement = requireAgreementForUpdate(id);
        if (request.getVersion() == null || !request.getVersion().equals(agreement.getVersion())) {
            throw BusinessException.of(409, "overtimeAgreement.error.versionConflict");
        }
        // 法人を移す変更でも旧・新どちらの法人でも重複を作らないよう、両方を錠にかける。
        validate(request, id, agreement.getLegalEntityId());
        applyRequest(agreement, request);
        // update-strategy: not_null のため、上限や適用終了を空欄へ戻す変更は
        // updateById では書けない。全項目を明示して version 条件付きで更新する。
        int updated = overtimeAgreementMapper.update(null, new LambdaUpdateWrapper<OvertimeAgreement>()
                .set(OvertimeAgreement::getLegalEntityId, agreement.getLegalEntityId())
                .set(OvertimeAgreement::getValidFrom, agreement.getValidFrom())
                .set(OvertimeAgreement::getValidTo, agreement.getValidTo())
                .set(OvertimeAgreement::getSpecialClause, agreement.getSpecialClause())
                .set(OvertimeAgreement::getNormalMonthLimitMinutes, agreement.getNormalMonthLimitMinutes())
                .set(OvertimeAgreement::getNormalYearLimitMinutes, agreement.getNormalYearLimitMinutes())
                .set(OvertimeAgreement::getSpecialYearLimitMinutes, agreement.getSpecialYearLimitMinutes())
                .set(OvertimeAgreement::getTotalMonthLimitMinutes, agreement.getTotalMonthLimitMinutes())
                .set(OvertimeAgreement::getMultiMonthAverageLimitMinutes,
                        agreement.getMultiMonthAverageLimitMinutes())
                .set(OvertimeAgreement::getExceedMonthCountLimit, agreement.getExceedMonthCountLimit())
                .set(OvertimeAgreement::getWarningThresholdPercent, agreement.getWarningThresholdPercent())
                .set(OvertimeAgreement::getWarningRecipients, agreement.getWarningRecipients())
                .set(OvertimeAgreement::getVersion, agreement.getVersion() + 1)
                .set(OvertimeAgreement::getUpdatedAt, java.time.LocalDateTime.now())
                .eq(OvertimeAgreement::getId, id)
                .eq(OvertimeAgreement::getVersion, agreement.getVersion()));
        if (updated != 1) {
            throw BusinessException.of(409, "overtimeAgreement.error.versionConflict");
        }
        return OvertimeAgreementDto.from(overtimeAgreementMapper.selectById(id),
                legalEntityNames().get(agreement.getLegalEntityId()));
    }

    @Transactional(rollbackFor = Exception.class)
    public void deleteAgreement(Long id) {
        requireAdminOrHr();
        requireAgreement(id);
        // 契約コンプライアンスが参照している協定を消すと紐付けが壊れるため拒否する。
        long referenced = contractComplianceProfileMapper.selectCount(
                new LambdaQueryWrapper<ContractComplianceProfile>()
                        .eq(ContractComplianceProfile::getAgreementReferenceId, id));
        if (referenced > 0) {
            throw BusinessException.of(400, "overtimeAgreement.error.referenced");
        }
        overtimeAgreementMapper.deleteById(id);
    }

    /** 36協定の適用区分の一覧（在籍中の要員）。区分が無い要員は「未確認」で、上限を判定できない。 */
    @Transactional(readOnly = true)
    public List<OvertimeApplicabilityDto> listApplicability() {
        requireAdminOrHr();
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        return engineerMapper.selectList(new LambdaQueryWrapper<Engineer>()
                        .select(Engineer::getId, Engineer::getFullName, Engineer::getEmploymentType,
                                Engineer::getOvertimeExemptFlag)
                        .eq(Engineer::getTenantId, tenantId)
                        .isNull(Engineer::getResignedAt)
                        .apply(com.ses.common.constant.StatusConstants.ENGINEER_NOT_INTERNAL_SQL)
                        .orderByAsc(Engineer::getId))
                .stream()
                .map(engineer -> new OvertimeApplicabilityDto(engineer.getId(), engineer.getFullName(),
                        engineer.getEmploymentType(), engineer.getOvertimeExemptFlag() == null ? null
                        : Integer.valueOf(1).equals(engineer.getOvertimeExemptFlag())))
                .toList();
    }

    /**
     * 適用区分をまとめて登録する。区分だけを更新し、他の項目には触らない。
     * 一部だけ更新できた状態を残さないよう、対象が1人でも見つからなければ全体を取り消す。
     */
    @Transactional(rollbackFor = Exception.class)
    public int updateApplicability(OvertimeApplicabilityUpdateRequest request) {
        requireAdminOrHr();
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        List<Long> engineerIds = request.getEngineerIds().stream().distinct().sorted().toList();
        int updated = engineerMapper.update(null, new LambdaUpdateWrapper<Engineer>()
                .set(Engineer::getOvertimeExemptFlag, Boolean.TRUE.equals(request.getExempt()) ? 1 : 0)
                .setSql("version = version + 1")
                .eq(Engineer::getTenantId, tenantId)
                .in(Engineer::getId, engineerIds));
        if (updated != engineerIds.size()) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        return updated;
    }

    private void validate(OvertimeAgreementSaveRequest request, Long excludeId) {
        validate(request, excludeId, null);
    }

    private void validate(OvertimeAgreementSaveRequest request, Long excludeId,
                          Long alsoLockLegalEntityId) {
        if (request.getValidFrom() == null || request.getValidFrom().getDayOfMonth() != 1) {
            throw BusinessException.of(400, "overtimeAgreement.validation.validFromMonthStart");
        }
        if (request.getValidTo() != null && request.getValidTo().isBefore(request.getValidFrom())) {
            throw BusinessException.of(400, "overtimeAgreement.validation.periodOrder");
        }
        // 法人マスタは未導入で m_organization_unit.legal_entity_id が唯一の法人識別子。
        // 組織のどこにも現れない法人 ID は、判定対象の要員が居ない行になるため拒否する。
        // あわせて同じ法人の組織行をX lockし、期間重複の確認→登録を法人単位で直列化する
        // （lockが無いと同時登録が互いの未commit行を見ず、重複を許してしまう）。
        // 旧・新の法人が異なる場合は法人ID昇順にlockしてdeadlockを避ける。
        java.util.TreeSet<Long> legalEntityIdsToLock = new java.util.TreeSet<>();
        if (request.getLegalEntityId() != null) {
            legalEntityIdsToLock.add(request.getLegalEntityId());
        }
        if (alsoLockLegalEntityId != null) {
            legalEntityIdsToLock.add(alsoLockLegalEntityId);
        }
        boolean knownLegalEntity = false;
        for (Long legalEntityId : legalEntityIdsToLock) {
            List<Long> lockedUnitIds = organizationUnitMapper.lockIdsByLegalEntityId(legalEntityId);
            if (legalEntityId.equals(request.getLegalEntityId())
                    && lockedUnitIds != null && !lockedUnitIds.isEmpty()) {
                knownLegalEntity = true;
            }
        }
        if (!knownLegalEntity) {
            throw BusinessException.of(400, "overtimeAgreement.validation.legalEntityUnknown");
        }
        LocalDate from = request.getValidFrom();
        LocalDate to = request.getValidTo();
        List<OvertimeAgreement> sameLegalEntity = overtimeAgreementMapper.selectList(
                new LambdaQueryWrapper<OvertimeAgreement>()
                        .eq(OvertimeAgreement::getLegalEntityId, request.getLegalEntityId()));
        for (OvertimeAgreement other : sameLegalEntity) {
            if (excludeId != null && excludeId.equals(other.getId())) {
                continue;
            }
            boolean startsBeforeOtherEnds = other.getValidTo() == null || !from.isAfter(other.getValidTo());
            boolean endsAfterOtherStarts = to == null || !to.isBefore(other.getValidFrom());
            if (startsBeforeOtherEnds && endsAfterOtherStarts) {
                throw BusinessException.of(400, "overtimeAgreement.validation.periodOverlap");
            }
        }
    }

    private void applyRequest(OvertimeAgreement agreement, OvertimeAgreementSaveRequest request) {
        agreement.setLegalEntityId(request.getLegalEntityId());
        agreement.setValidFrom(request.getValidFrom());
        agreement.setValidTo(request.getValidTo());
        agreement.setSpecialClause(Boolean.TRUE.equals(request.getSpecialClause()) ? 1 : 0);
        agreement.setNormalMonthLimitMinutes(request.getNormalMonthLimitMinutes());
        agreement.setNormalYearLimitMinutes(request.getNormalYearLimitMinutes());
        agreement.setSpecialYearLimitMinutes(request.getSpecialYearLimitMinutes());
        agreement.setTotalMonthLimitMinutes(request.getTotalMonthLimitMinutes());
        agreement.setMultiMonthAverageLimitMinutes(request.getMultiMonthAverageLimitMinutes());
        agreement.setExceedMonthCountLimit(request.getExceedMonthCountLimit());
        agreement.setWarningThresholdPercent(request.getWarningThresholdPercent());
        agreement.setWarningRecipients(
                request.getWarningRecipients() == null || request.getWarningRecipients().isBlank()
                        ? null : request.getWarningRecipients().trim());
        // config_json は未使用列のため、変更時に既存値を消さない（ここでは触らない）。
    }

    private OvertimeAgreement requireAgreement(Long id) {
        OvertimeAgreement agreement = id == null ? null : overtimeAgreementMapper.selectById(id);
        if (agreement == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        return agreement;
    }

    /** 更新用に対象行をX lockして読む。無い（論理削除済みを含む）場合は 404。 */
    private OvertimeAgreement requireAgreementForUpdate(Long id) {
        OvertimeAgreement agreement = id == null ? null : overtimeAgreementMapper.selectByIdForUpdate(id);
        if (agreement == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        return agreement;
    }

    /**
     * 法人の表示名。登録欄の選択肢（/api/autocomplete/legal-entities）と同じ、今見える組織の代表の
     * 名前を使う（#1269。別の母集団から選ぶと、選んだ名前と違う名前が一覧に出る）。
     * 今は有効な組織が無い法人だけ、全組織から補う。
     */
    private Map<Long, String> legalEntityNames() {
        Map<Long, String> names = representativeNames(
                organizationScopeService.listVisibleOrganizations(null, LocalDate.now()));
        representativeNames(organizationUnitMapper.selectList(
                new LambdaQueryWrapper<OrganizationUnit>()
                        .isNotNull(OrganizationUnit::getLegalEntityId))).forEach(names::putIfAbsent);
        return names;
    }

    private static Map<Long, String> representativeNames(List<OrganizationUnit> units) {
        Map<Long, OrganizationUnit> representative = new LinkedHashMap<>();
        for (OrganizationUnit unit : units) {
            if (unit.getLegalEntityId() == null) {
                continue;
            }
            OrganizationUnit current = representative.get(unit.getLegalEntityId());
            if (current == null || (current.getParentId() != null && unit.getParentId() == null)) {
                representative.put(unit.getLegalEntityId(), unit);
            }
        }
        Map<Long, String> names = new LinkedHashMap<>();
        representative.forEach((legalEntityId, unit) -> names.put(legalEntityId, unit.getName()));
        return names;
    }

    private void requireAdminOrHr() {
        String role = SecurityUtils.currentRole();
        if (!"管理者".equals(role) && !"HR".equals(role)) {
            throw BusinessException.of(403, "error.forbidden");
        }
    }
}
