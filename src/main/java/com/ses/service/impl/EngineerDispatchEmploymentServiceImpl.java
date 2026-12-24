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

    /** 労働条件台帳（#1257）。派遣の雇用条件を作るときに同じ値を写す。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.LaborConditionMapper laborConditionMapper;

    /** 変更履歴の監査（#1077）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.AuditLogService auditLogService;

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
        copyFromLaborCondition(engineerId, request);
        validate(request, null, engineerId);
        EngineerDispatchEmployment entity = new EngineerDispatchEmployment();
        entity.setTenantId(tenantId());
        entity.setEngineerId(engineerId);
        applyRequest(entity, request);
        entity.setVersion(0);
        employmentMapper.insert(entity);
        EngineerDispatchEmployment created = employmentMapper.selectById(entity.getId());
        audit(engineerId, created, "POST", "DISPATCH_EMPLOYMENT_CREATED", null, auditState(created));
        return created;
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
        // 上書きで消える前の値を、同じトランザクションの監査へ残す（#1077）。
        String beforeState = auditState(entity);
        applyRequest(entity, request);
        if (employmentMapper.updateById(entity) == 0) {
            throw BusinessException.of(409, "dispatchEmployment.error.versionConflict");
        }
        EngineerDispatchEmployment updated = employmentMapper.selectById(entity.getId());
        audit(engineerId, updated, "PUT", "DISPATCH_EMPLOYMENT_UPDATED", beforeState, auditState(updated));
        return updated;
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
        String beforeState = auditState(entity);
        // 確認の後に他の人が保存した場合も消さないよう、versionを条件に付ける。
        if (employmentMapper.delete(new LambdaQueryWrapper<EngineerDispatchEmployment>()
                .eq(EngineerDispatchEmployment::getId, entity.getId())
                .eq(EngineerDispatchEmployment::getVersion, version)) == 0) {
            throw BusinessException.of(409, "dispatchEmployment.error.versionConflict");
        }
        audit(engineerId, entity, "DELETE", "DISPATCH_EMPLOYMENT_DELETED", beforeState, "deleted");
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
        if (request.getLaborAgreementId() != null && laborAgreementMapper != null) {
            com.ses.entity.LaborAgreement agreement =
                    laborAgreementMapper.selectById(request.getLaborAgreementId());
            if (agreement == null) {
                throw BusinessException.of(400, "dispatchEmployment.error.invalidAgreement");
            }
            // #1095: 必須項目が不足する協定は選べない。
            if (!agreement.isComplete()) {
                throw BusinessException.of(400, "dispatchEmployment.error.agreementIncomplete");
            }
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

    /**
     * 労働条件台帳（#1257）から同じ値を写す。空の項目だけを埋め、自動で上書きしない。
     * 派遣の帳票が読む先は今のまま変えない。
     */
    private void copyFromLaborCondition(Long engineerId,
                                        EngineerDispatchEmploymentSaveRequest request) {
        if (laborConditionMapper == null || request == null) {
            return;
        }
        java.util.List<com.ses.entity.LaborCondition> rows = laborConditionMapper.selectList(
                new LambdaQueryWrapper<com.ses.entity.LaborCondition>()
                        .eq(com.ses.entity.LaborCondition::getTenantId, tenantId())
                        .eq(com.ses.entity.LaborCondition::getEngineerId, engineerId)
                        .eq(com.ses.entity.LaborCondition::getStatus,
                                com.ses.entity.LaborCondition.STATUS_CONFIRMED)
                        .orderByDesc(com.ses.entity.LaborCondition::getEffectiveFrom));
        if (rows.isEmpty()) {
            return;
        }
        com.ses.entity.LaborCondition c = rows.get(0);
        if (request.getEmploymentTermType() == null) {
            request.setEmploymentTermType(c.getTermType());
        }
        if (request.getEmploymentStartDate() == null) {
            request.setEmploymentStartDate(c.getContractStartDate());
        }
        if (request.getEmploymentEndDate() == null) {
            request.setEmploymentEndDate(c.getContractEndDate());
        }
        if (request.getContinuousEmploymentStartDate() == null) {
            request.setContinuousEmploymentStartDate(c.getContinuousStartDate());
        }
        if (request.getSalaryRaiseFlag() == null) {
            request.setSalaryRaiseFlag(c.getSalaryRaiseFlag());
        }
        if (request.getBonusFlag() == null) {
            request.setBonusFlag(c.getBonusFlag());
        }
        if (request.getRetirementAllowanceFlag() == null) {
            request.setRetirementAllowanceFlag(c.getRetirementAllowanceFlag());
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

    // ===== 変更履歴の監査（#1077） =====

    /**
     * 登録・変更・削除と同じトランザクションで必須の監査を書く。誰が・いつは監査行の
     * username / human_user_id / created_at、前後の値は before_state / after_state に残る。
     * 監査を書けなければ業務の変更も rollback する（履歴の無い上書きを作らない）。
     */
    private void audit(Long engineerId, EngineerDispatchEmployment entity, String method,
                       String applicationCode, String beforeState, String afterState) {
        if (auditLogService == null || entity == null) {
            return;
        }
        com.ses.entity.AuditLog entry = new com.ses.entity.AuditLog();
        entry.setUsername(SecurityUtils.currentUsername());
        entry.setMethod(method);
        entry.setUri("/api/engineers/" + engineerId + "/dispatch-employment/" + entity.getId());
        entry.setStatus(200);
        entry.setApplicationCode(applicationCode);
        entry.setSuccessFlag(true);
        entry.setReferenceType("ENGINEER_DISPATCH_EMPLOYMENT");
        entry.setReferenceId(entity.getId());
        Long humanUserId = SecurityUtils.currentUserId();
        // HUMAN は利用者ID必須（ActorAttribution）。IDを解決できない主体でも履歴を落とさず、
        // username は残したまま未解決として記録する。
        entry.setActorType(humanUserId == null
                ? com.ses.common.audit.ActorType.LEGACY_UNRESOLVED.name()
                : com.ses.common.audit.ActorType.HUMAN.name());
        entry.setConfirmationSource(humanUserId == null
                ? com.ses.common.audit.ConfirmationSource.LEGACY_UNRESOLVED.name()
                : com.ses.common.audit.ConfirmationSource.MANUAL_API.name());
        entry.setHumanUserId(humanUserId);
        entry.setCorrelationId(java.util.UUID.randomUUID().toString());
        entry.setBeforeState(limitAuditState(beforeState));
        entry.setAfterState(limitAuditState(afterState));
        auditLogService.recordDomainEventRequired(entry);
    }

    /**
     * 監査へ残す状態（255文字以内）。無期・有期、雇用期間、通算雇用の始まり、適用期間、
     * 有無の印、協定IDは値そのものを残す。賃金などの文章項目は金額を含み得るため
     * 値そのものは出さず、有無と内容の指紋（SHA-256先頭8桁）だけを残す。
     * 指紋が変われば文章が書き換わったことが分かり、元の文章が手元にあれば照合できる。
     */
    static String auditState(EngineerDispatchEmployment e) {
        if (e == null) {
            return null;
        }
        return "term=" + value(e.getEmploymentTermType())
                + ";emp=" + value(e.getEmploymentStartDate()) + ".." + value(e.getEmploymentEndDate())
                + ";cont=" + value(e.getContinuousEmploymentStartDate())
                + ";valid=" + value(e.getValidFrom()) + ".." + value(e.getValidTo())
                + ";flags=" + value(e.getSalaryRaiseFlag()) + "/" + value(e.getRetirementAllowanceFlag())
                + "/" + value(e.getBonusFlag()) + "/" + value(e.getAgreementTargetFlag())
                + ";agr=" + value(e.getLaborAgreementId())
                + ";wage=" + textState(e.getWageDeterminationDetail())
                + ";leave=" + textState(e.getLeaveDetail())
                + ";complaint=" + textState(e.getComplaintHandlingDetail())
                + ";contact=" + textState(e.getExplanationContactDetail());
    }

    private static String value(Object value) {
        return value == null ? "-" : String.valueOf(value);
    }

    private static String textState(String text) {
        if (text == null || text.isBlank()) {
            return "empty";
        }
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder("set#");
            for (int i = 0; i < 4; i++) {
                hex.append(String.format("%02x", digest[i]));
            }
            return hex.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            return "set";
        }
    }

    private static String limitAuditState(String state) {
        return state == null || state.length() <= 255 ? state : state.substring(0, 255);
    }
}
