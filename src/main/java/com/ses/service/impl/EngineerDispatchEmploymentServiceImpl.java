package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.constant.StatusConstants;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.dispatch.EngineerDispatchEmploymentListDto;
import com.ses.dto.dispatch.EngineerDispatchEmploymentSaveRequest;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerDispatchEmployment;
import com.ses.mapper.EngineerDispatchEmploymentMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.service.EngineerDispatchEmploymentService;
import com.ses.service.compliance.ComplianceTenantResolver;
import com.ses.service.security.DataScopeService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;

/**
 * 派遣労働者の雇用条件の実装（#1021）。
 *
 * <p>権限: 参照は管理者・HR・マネージャー、編集は管理者・HRだけ。
 * 営業・要員は参照も編集も403。対象要員は
 * {@link DataScopeService#assertAllowedEngineer} でも確かめる。</p>
 *
 * <p>適用期間（valid_from〜valid_to、終了日なしは無期限）が重なる履歴は
 * 登録・変更とも400で拒否する。BP要員は自社で雇用していないため
 * 登録・変更を拒否する（削除は、雇用形態が後からBPへ変わった場合の
 * 後始末として許す）。</p>
 */
@Service
@RequiredArgsConstructor
public class EngineerDispatchEmploymentServiceImpl implements EngineerDispatchEmploymentService {

    private final EngineerDispatchEmploymentMapper employmentMapper;
    private final EngineerMapper engineerMapper;
    private final DataScopeService dataScopeService;
    private final ComplianceTenantResolver tenantResolver;

    /** 労使協定台帳（#1026）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.LaborAgreementMapper laborAgreementMapper;

    @Override
    public EngineerDispatchEmploymentListDto list(Long engineerId) {
        assertCanView();
        Engineer engineer = requireEngineer(engineerId);
        EngineerDispatchEmploymentListDto dto = new EngineerDispatchEmploymentListDto();
        dto.setEngineerId(engineerId);
        dto.setEmploymentType(engineer.getEmploymentType());
        dto.setCanEdit(canEdit());
        List<EngineerDispatchEmployment> items = employmentMapper.selectList(
                new LambdaQueryWrapper<EngineerDispatchEmployment>()
                        .eq(EngineerDispatchEmployment::getTenantId, tenantId())
                        .eq(EngineerDispatchEmployment::getEngineerId, engineerId)
                        .orderByDesc(EngineerDispatchEmployment::getValidFrom)
                        .orderByDesc(EngineerDispatchEmployment::getId));
        if (!canEdit()) {
            // マネージャーには賃金・賞与などの待遇の値を出さない（#1026）。
            items.forEach(EngineerDispatchEmploymentServiceImpl::maskTreatmentValues);
        }
        dto.setItems(items);
        return dto;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public EngineerDispatchEmployment create(Long engineerId, EngineerDispatchEmploymentSaveRequest request) {
        assertCanEdit();
        lockEngineer(engineerId);
        Engineer engineer = requireEngineer(engineerId);
        assertNotBp(engineer);
        validate(request, null, engineerId);
        EngineerDispatchEmployment entity = new EngineerDispatchEmployment();
        entity.setTenantId(tenantId());
        entity.setEngineerId(engineerId);
        applyRequest(entity, request);
        entity.setVersion(0);
        employmentMapper.insert(entity);
        return employmentMapper.selectById(entity.getId());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public EngineerDispatchEmployment update(Long engineerId, Long id,
                                             EngineerDispatchEmploymentSaveRequest request) {
        assertCanEdit();
        lockEngineer(engineerId);
        Engineer engineer = requireEngineer(engineerId);
        assertNotBp(engineer);
        EngineerDispatchEmployment entity = requireEmployment(engineerId, id);
        // versionが無い・古い保存は上書きせず409にする（先に保存した人の変更を守る）。
        if (request.getVersion() == null || !request.getVersion().equals(entity.getVersion())) {
            throw BusinessException.of(409, "dispatchEmployment.error.versionConflict");
        }
        validate(request, id, engineerId);
        applyRequest(entity, request);
        if (employmentMapper.updateById(entity) == 0) {
            throw BusinessException.of(409, "dispatchEmployment.error.versionConflict");
        }
        return employmentMapper.selectById(entity.getId());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void delete(Long engineerId, Long id, Integer version) {
        assertCanEdit();
        requireEngineer(engineerId);
        EngineerDispatchEmployment entity = requireEmployment(engineerId, id);
        if (version == null || !version.equals(entity.getVersion())) {
            throw BusinessException.of(409, "dispatchEmployment.error.versionConflict");
        }
        // 確認の後に他の人が保存した場合も消さないよう、versionを条件に付ける。
        if (employmentMapper.delete(new LambdaQueryWrapper<EngineerDispatchEmployment>()
                .eq(EngineerDispatchEmployment::getId, entity.getId())
                .eq(EngineerDispatchEmployment::getVersion, version)) == 0) {
            throw BusinessException.of(409, "dispatchEmployment.error.versionConflict");
        }
    }

    // ===== 権限・対象の確認 =====

    private boolean canEdit() {
        String role = SecurityUtils.currentRole();
        return StatusConstants.ROLE_ADMIN.equals(role) || StatusConstants.ROLE_HR.equals(role);
    }

    /** 参照は管理者・HR・マネージャーだけ。営業・要員は403。 */
    private void assertCanView() {
        if (!canEdit() && !StatusConstants.ROLE_MANAGER.equals(SecurityUtils.currentRole())) {
            throw BusinessException.of(403, "error.forbidden");
        }
    }

    /** 編集は管理者・HRだけ。マネージャーは参照のみで、書き込みは403。 */
    private void assertCanEdit() {
        if (!canEdit()) {
            throw BusinessException.of(403, "error.forbidden");
        }
    }

    /**
     * 同じ要員への同時の登録・変更を1件ずつにする（適用期間の重なりを残さないため）。
     * transaction の最初の読取りより前に呼ぶこと。先に普通の読取りをすると、
     * lock を待った後も待つ前の内容が見え、相手が登録した行に気付かない。
     */
    private void lockEngineer(Long engineerId) {
        engineerMapper.selectByIdForUpdate(engineerId);
    }

    private Engineer requireEngineer(Long engineerId) {
        dataScopeService.assertAllowedEngineer(engineerId);
        Engineer engineer = engineerId == null ? null : engineerMapper.selectById(engineerId);
        if (engineer == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        // tenantが明示された要員は、他tenantから見せない（NULLの旧行は範囲判定に委ねる）。
        if (engineer.getTenantId() != null && !engineer.getTenantId().equals(tenantId())) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        return engineer;
    }

    private EngineerDispatchEmployment requireEmployment(Long engineerId, Long id) {
        EngineerDispatchEmployment entity = id == null ? null
                : employmentMapper.selectOne(new LambdaQueryWrapper<EngineerDispatchEmployment>()
                        .eq(EngineerDispatchEmployment::getTenantId, tenantId())
                        .eq(EngineerDispatchEmployment::getEngineerId, engineerId)
                        .eq(EngineerDispatchEmployment::getId, id));
        if (entity == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        return entity;
    }

    /** BP要員は自社で雇用していないため、派遣の雇用条件を登録できない。 */
    private void assertNotBp(Engineer engineer) {
        if ("BP".equals(engineer.getEmploymentType())) {
            throw BusinessException.of(400, "dispatchEmployment.error.bpNotAllowed");
        }
    }

    // ===== 入力の検証 =====

    private void validate(EngineerDispatchEmploymentSaveRequest request, Long excludeId, Long engineerId) {
        boolean fixedTerm = EngineerDispatchEmployment.TERM_FIXED_TERM.equals(request.getEmploymentTermType());
        if (fixedTerm && request.getEmploymentEndDate() == null) {
            // 有期は契約期間が帳票に要るため、終了日なしでは登録しない。
            throw BusinessException.of(400, "dispatchEmployment.error.employmentEndRequired");
        }
        if (!fixedTerm && request.getEmploymentEndDate() != null) {
            throw BusinessException.of(400, "dispatchEmployment.error.employmentEndNotAllowed");
        }
        if (request.getEmploymentStartDate() != null && request.getEmploymentEndDate() != null
                && request.getEmploymentStartDate().isAfter(request.getEmploymentEndDate())) {
            throw BusinessException.of(400, "dispatchEmployment.error.employmentPeriodOrder");
        }
        if (request.getValidFrom() != null && request.getValidTo() != null
                && request.getValidFrom().isAfter(request.getValidTo())) {
            throw BusinessException.of(400, "dispatchEmployment.error.validPeriodOrder");
        }
        assertNoOverlap(request, excludeId, engineerId);
        validateTreatment(request);
    }

    /** 待遇の値の検証（#1026）。有無は0/1だけ、協定対象と協定の選択の食い違いは拒否する。 */
    private void validateTreatment(EngineerDispatchEmploymentSaveRequest request) {
        for (Integer flag : new Integer[]{request.getSalaryRaiseFlag(),
                request.getRetirementAllowanceFlag(), request.getBonusFlag(),
                request.getAgreementTargetFlag()}) {
            if (flag != null && flag != 0 && flag != 1) {
                throw BusinessException.of(400, "dispatchEmployment.error.invalidFlag");
            }
        }
        boolean target = Integer.valueOf(1).equals(request.getAgreementTargetFlag());
        if (target && request.getLaborAgreementId() == null) {
            throw BusinessException.of(400, "dispatchEmployment.error.agreementRequired");
        }
        if (!target && request.getLaborAgreementId() != null) {
            throw BusinessException.of(400, "dispatchEmployment.error.agreementTargetMismatch");
        }
        if (request.getLaborAgreementId() != null && laborAgreementMapper != null
                && laborAgreementMapper.selectById(request.getLaborAgreementId()) == null) {
            throw BusinessException.of(400, "dispatchEmployment.error.invalidAgreement");
        }
    }

    /** マネージャー応答から待遇の値を消す（#1026）。 */
    static void maskTreatmentValues(EngineerDispatchEmployment entity) {
        entity.setSalaryRaiseFlag(null);
        entity.setRetirementAllowanceFlag(null);
        entity.setBonusFlag(null);
        entity.setWageDeterminationDetail(null);
        entity.setLeaveDetail(null);
        entity.setComplaintHandlingDetail(null);
        entity.setExplanationContactDetail(null);
        entity.setLaborAgreementId(null);
    }

    /** 適用期間の重なりを拒否する。終了日なしは無期限として扱い、両端を含む。 */
    private void assertNoOverlap(EngineerDispatchEmploymentSaveRequest request, Long excludeId, Long engineerId) {
        List<EngineerDispatchEmployment> existing = employmentMapper.selectList(
                new LambdaQueryWrapper<EngineerDispatchEmployment>()
                        .eq(EngineerDispatchEmployment::getTenantId, tenantId())
                        .eq(EngineerDispatchEmployment::getEngineerId, engineerId)
                        .ne(excludeId != null, EngineerDispatchEmployment::getId, excludeId));
        LocalDate from = request.getValidFrom();
        LocalDate to = request.getValidTo();
        for (EngineerDispatchEmployment other : existing) {
            boolean startsBeforeOtherEnds = other.getValidTo() == null || !from.isAfter(other.getValidTo());
            boolean endsAfterOtherStarts = to == null || !to.isBefore(other.getValidFrom());
            if (startsBeforeOtherEnds && endsAfterOtherStarts) {
                throw BusinessException.of(400, "dispatchEmployment.error.periodOverlap");
            }
        }
    }

    private void applyRequest(EngineerDispatchEmployment entity,
                              EngineerDispatchEmploymentSaveRequest request) {
        entity.setEmploymentTermType(request.getEmploymentTermType());
        entity.setEmploymentStartDate(request.getEmploymentStartDate());
        entity.setEmploymentEndDate(request.getEmploymentEndDate());
        entity.setContinuousEmploymentStartDate(request.getContinuousEmploymentStartDate());
        entity.setValidFrom(request.getValidFrom());
        entity.setValidTo(request.getValidTo());
        entity.setSalaryRaiseFlag(request.getSalaryRaiseFlag());
        entity.setRetirementAllowanceFlag(request.getRetirementAllowanceFlag());
        entity.setBonusFlag(request.getBonusFlag());
        entity.setWageDeterminationDetail(emptyToNull(request.getWageDeterminationDetail()));
        entity.setLeaveDetail(emptyToNull(request.getLeaveDetail()));
        entity.setComplaintHandlingDetail(emptyToNull(request.getComplaintHandlingDetail()));
        entity.setExplanationContactDetail(emptyToNull(request.getExplanationContactDetail()));
        entity.setAgreementTargetFlag(request.getAgreementTargetFlag());
        entity.setLaborAgreementId(request.getLaborAgreementId());
    }

    private static String emptyToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private String tenantId() {
        return tenantResolver.currentTenantId();
    }
}
