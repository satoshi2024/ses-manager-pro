package com.ses.service.labor;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.ses.common.constant.StatusConstants;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.labor.LaborConditionAllowanceDto;
import com.ses.dto.labor.LaborConditionDto;
import com.ses.dto.labor.LaborConditionListDto;
import com.ses.dto.labor.LaborConditionSaveRequest;
import com.ses.entity.Candidate;
import com.ses.entity.DocumentDelivery;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerDispatchEmployment;
import com.ses.entity.LaborCondition;
import com.ses.entity.LaborConditionAllowance;
import com.ses.entity.LaborConditionTemplate;
import com.ses.mapper.CandidateMapper;
import com.ses.mapper.DocumentDeliveryMapper;
import com.ses.mapper.EngineerDispatchEmploymentMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.LaborConditionAllowanceMapper;
import com.ses.mapper.LaborConditionMapper;
import com.ses.mapper.LaborConditionTemplateMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.security.DataScopeService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.BeanWrapperImpl;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.beans.PropertyDescriptor;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 労働条件台帳の実装（#1257 MR-04）。
 *
 * <p>権限: 管理者・HRは全部、マネージャーは自分の範囲の要員の期間・場所・業務・
 * 労働時間だけ（賃金等は応答JSONに出さない）、営業・要員本人は403。
 * 候補者の台帳は管理者・HRだけ（候補者画面は営業も見られるため）。</p>
 *
 * <p>確定した版は変更・削除できず、直すときは新しい版を作る。確定版の適用期間は
 * 重ねず、新しい版を確定すると前の版の適用終了日は開始日の前日になる。要員（候補者だけの場合は候補者）の行を先に lock してから確かめるため、
 * 同時に2人が確定しても1つだけ通る。</p>
 *
 * <p>期間の短い変更版を確定して前の版を切り詰めた結果、その後の期間に有効な
 * 確定版が無くなる場合は、元の条件を継承する復帰版の下書きを同じ transaction で
 * 自動作成し、確定の応答（{@code revertDraftId} 等）と画面の警告で知らせる。
 * 復帰版は下書きのままなので、内容を確認して確定するまでは有効にならない。</p>
 */
@Service
@RequiredArgsConstructor
public class LaborConditionServiceImpl implements LaborConditionService {

    static final Set<String> REASONS = Set.of(LaborCondition.REASON_HIRE, LaborCondition.REASON_RENEWAL,
            LaborCondition.REASON_CHANGE, LaborCondition.REASON_CONVERSION, LaborCondition.REASON_MIGRATION);
    private static final Set<String> CANDIDATE_ALLOWED_STAGES = Set.of(
            StatusConstants.CANDIDATE_STAGE_FINAL_INTERVIEW,
            StatusConstants.CANDIDATE_STAGE_OFFER,
            StatusConstants.CANDIDATE_STAGE_HIRED);

    private final LaborConditionMapper conditionMapper;
    private final LaborConditionAllowanceMapper allowanceMapper;
    private final LaborConditionTemplateMapper templateMapper;
    private final EngineerMapper engineerMapper;
    private final CandidateMapper candidateMapper;
    private final EngineerDispatchEmploymentMapper dispatchEmploymentMapper;
    private final DataScopeService dataScopeService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private DocumentDeliveryMapper deliveryMapper;

    // ===== 参照 =====

    @Override
    public LaborConditionListDto list(Long engineerId, Long candidateId, LocalDate asOf,
                                      Boolean undeliveredOnly) {
        assertCanView();
        if (engineerId == null && candidateId == null) {
            throw BusinessException.of(400, "laborCondition.error.targetRequired");
        }
        if (candidateId != null) {
            // 候補者の労働条件は管理者・HRだけ。engineerIdと併記してもマネージャーへ出さない。
            assertAdminOrHr();
            requireCandidate(candidateId);
        }
        if (engineerId != null) {
            requireEngineer(engineerId);
        }
        List<LaborCondition> items = selectForPerson(engineerId, candidateId);
        if (asOf != null) {
            items = items.stream()
                    .filter(c -> LaborCondition.STATUS_CONFIRMED.equals(c.getStatus())
                            && !c.getEffectiveFrom().isAfter(asOf)
                            && (c.getEffectiveTo() == null || !c.getEffectiveTo().isBefore(asOf)))
                    .toList();
        }
        LaborConditionListDto dto = new LaborConditionListDto();
        dto.setEngineerId(engineerId);
        dto.setCandidateId(candidateId);
        dto.setCanEdit(isAdminOrHr());
        LocalDate today = LocalDate.now();
        items.stream()
                .filter(c -> LaborCondition.STATUS_CONFIRMED.equals(c.getStatus())
                        && !c.getEffectiveFrom().isAfter(today)
                        && (c.getEffectiveTo() == null || !c.getEffectiveTo().isBefore(today)))
                .findFirst().ifPresent(c -> dto.setCurrentId(c.getId()));
        List<LaborConditionDto> dtos = new ArrayList<>();
        for (LaborCondition item : items) {
            LaborConditionDto d = toDto(item);
            if (Boolean.TRUE.equals(undeliveredOnly)
                    && (LaborCondition.REASON_MIGRATION.equals(item.getRevisionReason())
                    || !LaborCondition.STATUS_CONFIRMED.equals(item.getStatus())
                    || Boolean.TRUE.equals(d.getNoticeDelivered()))) {
                continue;
            }
            dtos.add(d);
        }
        dto.setItems(dtos);
        dto.setDispatchDifferences(engineerId == null ? List.of() : dispatchDifferences(engineerId, items));
        return dto;
    }

    @Override
    public LaborConditionDto get(Long id) {
        assertCanView();
        LaborCondition condition = requireCondition(id);
        assertPersonVisible(condition);
        return toDto(condition);
    }

    // ===== 登録・変更・確定・削除 =====

    @Override
    @Transactional(rollbackFor = Exception.class)
    public LaborConditionDto create(LaborConditionSaveRequest request) {
        assertAdminOrHr();
        if (request == null || (request.getEngineerId() == null && request.getCandidateId() == null)) {
            throw BusinessException.of(400, "laborCondition.error.targetRequired");
        }
        lockPerson(request.getEngineerId(), request.getCandidateId());
        // 要員登録後に候補者側で作った版も要員へ結び付ける（#1706）。
        // 結び付けは登録時（CandidateServiceImpl）だけだったため、登録後に
        // 候補者側で追加・確定・交付した通知書が要員詳細に出なかった。
        if (request.getEngineerId() == null && request.getCandidateId() != null) {
            request.setEngineerId(resolveConvertedEngineerId(request.getCandidateId()));
        }
        validateTarget(request.getEngineerId(), request.getCandidateId());
        LaborCondition entity = new LaborCondition();
        entity.setTenantId(tenantId());
        // 前の版を写して始める。送られた値があればそちらを優先する。
        if (request.getPreviousId() != null) {
            LaborCondition previous = requireCondition(request.getPreviousId());
            assertSamePerson(previous, request.getEngineerId(), request.getCandidateId());
            BeanUtils.copyProperties(previous, entity,
                    "id", "tenantId", "status", "confirmedAt", "confirmedBy", "version",
                    "createdAt", "updatedAt", "deletedFlag");
            entity.setPreviousId(previous.getId());
        }
        overlayRequest(entity, request);
        if (request.getPreviousId() != null) {
            // 締結日・上限説明日・移行交付の記録は版ごとの出来事なので、
            // 明示されなければ前の版の値を引き継がない（nullで上書きする）。
            if (request.getContractConclusionDate() == null) {
                entity.setContractConclusionDate(null);
            }
            if (request.getRenewalLimitExplanationDate() == null) {
                entity.setRenewalLimitExplanationDate(null);
            }
            if (request.getMigrationPaperDeliveredDate() == null) {
                entity.setMigrationPaperDeliveredDate(null);
            }
            if (request.getMigrationDeliveryMethod() == null) {
                entity.setMigrationDeliveryMethod(null);
            }
        }
        // 前の版から引き継いだ適用終了日が新しい開始日より前なら引き継がない
        // （終了日未定の下書きにする）。画面・APIで明示された終了日は消さず、
        // 逆順なら validateBasic が期間順序エラーで断る（#1324）。
        if (request.getPreviousId() != null && request.getEffectiveTo() == null
                && entity.getEffectiveTo() != null && entity.getEffectiveFrom() != null
                && entity.getEffectiveTo().isBefore(entity.getEffectiveFrom())) {
            entity.setEffectiveTo(null);
        }
        entity.setStatus(LaborCondition.STATUS_DRAFT);
        entity.setConfirmedAt(null);
        entity.setConfirmedBy(null);
        entity.setVersion(0);
        applyTemplate(entity, request.getTemplateId());
        copyFromDispatchEmployment(entity);
        // 前の版から引き継いだだけの値（旧データの不正値を含む）は作成を止めない。
        // 編集保存・確定の時点で項目名を出して断るので、直してから確定できる。
        validateBasic(entity, inheritedRangeFields(request));
        conditionMapper.insert(entity);
        replaceAllowances(entity, request.getAllowances(),
                request.getPreviousId() != null && request.getAllowances() == null
                        ? allowancesOf(request.getPreviousId()) : null);
        return toDto(conditionMapper.selectById(entity.getId()));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public LaborConditionDto updateDraft(Long id, LaborConditionSaveRequest request) {
        assertAdminOrHr();
        LaborCondition entity = requireCondition(id);
        lockPerson(entity.getEngineerId(), entity.getCandidateId());
        // lock 前の通常 SELECT の読み取り時点に引きずられないよう、現在値で読み直す（#1320）。
        entity = requireConditionForUpdate(id);
        assertDraft(entity);
        if (request == null || request.getVersion() == null
                || !request.getVersion().equals(entity.getVersion())) {
            throw BusinessException.of(409, "laborCondition.error.versionConflict");
        }
        // 登録前に作った下書きを登録後に編集した場合も要員へ結び付ける（#1706）。
        linkConvertedEngineer(entity);
        validateTarget(entity.getEngineerId(), entity.getCandidateId());
        Long engineerId = entity.getEngineerId();
        Long candidateId = entity.getCandidateId();
        overlayRequest(entity, request);
        // 対象の付け替えはさせない（候補者→要員は結び付け処理だけが行う）。
        entity.setEngineerId(engineerId);
        entity.setCandidateId(candidateId);
        applyTemplate(entity, request.getTemplateId());
        validateBasic(entity);
        if (conditionMapper.updateById(entity) == 0) {
            throw BusinessException.of(409, "laborCondition.error.versionConflict");
        }
        if (request.getAllowances() != null) {
            replaceAllowances(entity, request.getAllowances(), null);
        }
        return toDto(conditionMapper.selectById(id));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public LaborConditionDto confirm(Long id, Integer version) {
        assertAdminOrHr();
        LaborCondition entity = requireCondition(id);
        // 同時確定を1件ずつにするため、対象の行を先に lock してから読み直す。
        // 最初の通常 SELECT で REPEATABLE-READ の読み取り時点が決まるため、
        // lock 後は FOR UPDATE の現在読み取りで読み直さないと、先に確定した
        // 版が見えず期間の重なる版が2つとも確定してしまう（#1320）。
        lockPerson(entity.getEngineerId(), entity.getCandidateId());
        entity = requireConditionForUpdate(id);
        assertDraft(entity);
        if (version == null || !version.equals(entity.getVersion())) {
            throw BusinessException.of(409, "laborCondition.error.versionConflict");
        }
        // 登録後に確定する版も要員へ結び付ける（#1706）。期間の重なり判定
        // （truncatePreviousConfirmed）が要員側の版も見るよう、確定前に付ける。
        linkConvertedEngineer(entity);
        validateTarget(entity.getEngineerId(), entity.getCandidateId());
        // 自動作成の復帰版であることを示す内部向けの注記は、確定版に残さない
        // （本人へ渡す労働条件通知書の備考に出てしまうため）。
        entity.setRemarks(RevertDraftNote.strip(entity.getRemarks()));
        validateForConfirm(entity);
        List<LaborCondition> truncated = truncatePreviousConfirmed(entity);
        entity.setStatus(LaborCondition.STATUS_CONFIRMED);
        entity.setConfirmedAt(LocalDateTime.now().withNano(0));
        entity.setConfirmedBy(SecurityUtils.currentUserId());
        if (conditionMapper.updateById(entity) == 0) {
            throw BusinessException.of(409, "laborCondition.error.versionConflict");
        }
        LaborConditionDto dto = toDto(conditionMapper.selectById(id));
        createRevertDraftIfGap(entity, truncated, dto);
        return dto;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteDraft(Long id, Integer version) {
        assertAdminOrHr();
        LaborCondition entity = requireCondition(id);
        assertDraft(entity);
        if (version == null || !version.equals(entity.getVersion())) {
            throw BusinessException.of(409, "laborCondition.error.versionConflict");
        }
        allowanceMapper.delete(new LambdaQueryWrapper<LaborConditionAllowance>()
                .eq(LaborConditionAllowance::getTenantId, tenantId())
                .eq(LaborConditionAllowance::getLaborConditionId, id));
        if (conditionMapper.delete(new LambdaQueryWrapper<LaborCondition>()
                .eq(LaborCondition::getId, id)
                .eq(LaborCondition::getVersion, version)
                .eq(LaborCondition::getStatus, LaborCondition.STATUS_DRAFT)) == 0) {
            throw BusinessException.of(409, "laborCondition.error.versionConflict");
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public LaborConditionDto copyAsNewDraft(Long id, String revisionReason, LocalDate effectiveFrom) {
        assertAdminOrHr();
        LaborCondition previous = requireCondition(id);
        lockPerson(previous.getEngineerId(), previous.getCandidateId());
        // 同じ元の版・同じ変更理由・同じ適用開始日の下書きが既にあれば二重に作らない（#1497）。
        // 変更理由を条件に含め、更新の下書きがあっても無期転換の申込み（REASON_CONVERSION）を妨げない。
        // COUNT(*) ... FOR UPDATE は H2 で拒否されるため、行ロック付きで1件だけ確認する。
        List<LaborCondition> duplicateDrafts = conditionMapper.selectList(new LambdaQueryWrapper<LaborCondition>()
                .select(LaborCondition::getId)
                .eq(LaborCondition::getTenantId, tenantId())
                .eq(LaborCondition::getPreviousId, previous.getId())
                .eq(revisionReason != null, LaborCondition::getRevisionReason, revisionReason)
                .isNull(revisionReason == null, LaborCondition::getRevisionReason)
                .eq(effectiveFrom != null, LaborCondition::getEffectiveFrom, effectiveFrom)
                .isNull(effectiveFrom == null, LaborCondition::getEffectiveFrom)
                .eq(LaborCondition::getStatus, LaborCondition.STATUS_DRAFT)
                .last("LIMIT 1 FOR UPDATE"));
        if (!duplicateDrafts.isEmpty()) {
            throw BusinessException.of(409, "laborCondition.error.duplicateDraft");
        }
        LaborConditionSaveRequest request = new LaborConditionSaveRequest();
        request.setEngineerId(previous.getEngineerId());
        request.setCandidateId(previous.getCandidateId());
        request.setPreviousId(previous.getId());
        request.setRevisionReason(revisionReason);
        request.setEffectiveFrom(effectiveFrom);
        request.setContractConclusionDate(null);
        request.setRenewalLimitExplanationDate(null);
        request.setMigrationPaperDeliveredDate(null);
        request.setMigrationDeliveryMethod(null);
        return create(request);
    }

    // ===== ひな型 =====

    @Override
    public List<LaborConditionTemplate> listTemplates(Long legalEntityId) {
        assertAdminOrHr();
        return templateMapper.selectList(new LambdaQueryWrapper<LaborConditionTemplate>()
                .eq(LaborConditionTemplate::getTenantId, tenantId())
                .eq(legalEntityId != null, LaborConditionTemplate::getLegalEntityId, legalEntityId)
                .orderByAsc(LaborConditionTemplate::getId));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public LaborConditionTemplate saveTemplate(LaborConditionTemplate template) {
        assertAdminOrHr();
        if (template == null || template.getName() == null || template.getName().isBlank()) {
            throw BusinessException.of(400, "laborCondition.error.templateNameRequired");
        }
        // 列の長さを超える入力はDBで500になる前に項目名つき400で断る（#1437）。
        // TEXT列の詳細は10000文字を上限にする（MySQL TEXTのバイト上限で落ちる前に断る）。
        requireTemplateMaxLength("laborTemplate.name", template.getName(), 200);
        requireTemplateMaxLength("laborCondition.wageClosingDay", template.getWageClosingDay(), 50);
        requireTemplateMaxLength("laborCondition.wagePaymentDay", template.getWagePaymentDay(), 50);
        requireTemplateMaxLength("laborCondition.wagePaymentMethod", template.getWagePaymentMethod(), 500);
        requireTemplateMaxLength("laborCondition.holidaysDetail", template.getHolidaysDetail(), 10000);
        requireTemplateMaxLength("laborCondition.leaveDetail", template.getLeaveDetail(), 10000);
        requireTemplateMaxLength("laborCondition.retirementDetail", template.getRetirementDetail(), 10000);
        requireTemplateMaxLength("laborCondition.continuedEmploymentDetail", template.getContinuedEmploymentDetail(), 10000);
        requireTemplateMaxLength("laborCondition.dismissalGroundsDetail", template.getDismissalGroundsDetail(), 10000);
        requireTemplateMaxLength("laborCondition.consultationContactDetail", template.getConsultationContactDetail(), 10000);
        requireTemplateMaxLength("laborCondition.explanationRequestContactDetail",
                template.getExplanationRequestContactDetail(), 10000);
        requireTemplateMaxLength("laborCondition.workRulesLocation", template.getWorkRulesLocation(), 10000);
        requireTemplateMaxLength("laborCondition.socialInsuranceDetail", template.getSocialInsuranceDetail(), 10000);
        requireTemplateMaxLength("laborCondition.employmentInsuranceDetail", template.getEmploymentInsuranceDetail(), 10000);
        template.setTenantId(tenantId());
        if (template.getActiveFlag() == null) {
            template.setActiveFlag(1);
        }
        if (template.getId() == null) {
            template.setVersion(0);
            templateMapper.insert(template);
        } else {
            LaborConditionTemplate existing = templateMapper.selectOne(
                    new LambdaQueryWrapper<LaborConditionTemplate>()
                            .eq(LaborConditionTemplate::getTenantId, tenantId())
                            .eq(LaborConditionTemplate::getId, template.getId()));
            if (existing == null) {
                throw BusinessException.of(404, "error.scope.notFound");
            }
            if (template.getVersion() == null || !template.getVersion().equals(existing.getVersion())) {
                throw BusinessException.of(409, "laborCondition.error.versionConflict");
            }
            if (templateMapper.updateById(template) == 0) {
                throw BusinessException.of(409, "laborCondition.error.versionConflict");
            }
        }
        return templateMapper.selectById(template.getId());
    }

    /**
     * ひな型の項目名と上限つきの長さ検証（#1437）。項目名は内部のfield名でなく、
     * 画面のラベルのmessage keyを渡す。表示時に利用者の言語の項目名へ解決する
     * （SafeErrorPolicy）。未知のkeyは項目名にせず「入力値」に倒れる。
     */
    private void requireTemplateMaxLength(String labelKey, String value, int max) {
        if (value != null && value.codePointCount(0, value.length()) > max) {
            throw BusinessException.of(400, "error.validation.fieldTooLong", labelKey, max);
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteTemplate(Long id, Integer version) {
        assertAdminOrHr();
        if (version == null || templateMapper.delete(new LambdaQueryWrapper<LaborConditionTemplate>()
                .eq(LaborConditionTemplate::getTenantId, tenantId())
                .eq(LaborConditionTemplate::getId, id)
                .eq(LaborConditionTemplate::getVersion, version)) == 0) {
            throw BusinessException.of(409, "laborCondition.error.versionConflict");
        }
    }

    // ===== 検証 =====

    /**
     * 候補者に紐づく要員（要員登録済みなら convertedEngineerId）。
     * 呼出元は候補者行を lock 済み（lockPerson）で、登録処理
     * （CandidateServiceImpl#linkConvertedEngineer、候補者行を lock する）と
     * 同時に走っても、どちらか一方の結び付けが必ず効く。
     */
    private Long resolveConvertedEngineerId(Long candidateId) {
        Candidate candidate = candidateMapper.selectByIdForTenant(candidateId, tenantId());
        return candidate == null ? null : candidate.getConvertedEngineerId();
    }

    /** engineer_id が空で候補者に要員が紐づいていれば、版へ engineer_id を入れる（#1706）。 */
    private void linkConvertedEngineer(LaborCondition entity) {
        if (entity.getEngineerId() == null && entity.getCandidateId() != null) {
            entity.setEngineerId(resolveConvertedEngineerId(entity.getCandidateId()));
        }
    }

    private void validateTarget(Long engineerId, Long candidateId) {
        if (engineerId != null) {
            Engineer engineer = requireEngineer(engineerId);
            if ("BP".equals(engineer.getEmploymentType())) {
                throw BusinessException.of(400, "laborCondition.error.bpNotAllowed");
            }
        }
        if (candidateId != null) {
            Candidate candidate = requireCandidate(candidateId);
            if (!CANDIDATE_ALLOWED_STAGES.contains(candidate.getCurrentStage())) {
                throw BusinessException.of(400, "laborCondition.error.candidateStage");
            }
        }
    }

    /** 値域・時刻形式を見る項目（#1335）。継承だけの場合は作成時に免除する。 */
    private static final Set<String> RANGE_FIELDS = Set.of(
            "wageAmount", "workStartTime", "workEndTime", "breakMinutes",
            "weeklyScheduledHours", "overtimePremiumRate", "holidayPremiumRate",
            "lateNightPremiumRate", "retirementAge", "resignationNoticeDays",
            "renewalLimitType", "renewalLimitValue", "specialExceptionType");

    /** 前の版を指定し、かつ明示されなかった値域項目（継承値として免除する）。 */
    private static Set<String> inheritedRangeFields(LaborConditionSaveRequest request) {
        if (request.getPreviousId() == null) {
            return Set.of();
        }
        BeanWrapperImpl source = new BeanWrapperImpl(request);
        java.util.Set<String> exempt = new java.util.HashSet<>();
        for (String field : RANGE_FIELDS) {
            if (source.getPropertyValue(field) == null) {
                exempt.add(field);
            }
        }
        return exempt;
    }

    private void validateBasic(LaborCondition e) {
        validateBasic(e, Set.of());
    }

    private void validateBasic(LaborCondition e, Set<String> exemptRangeFields) {
        if (e.getRevisionReason() == null || !REASONS.contains(e.getRevisionReason())) {
            throw BusinessException.of(400, "laborCondition.error.reasonRequired");
        }
        if (e.getEffectiveFrom() == null) {
            throw BusinessException.of(400, "laborCondition.error.effectiveFromRequired");
        }
        if (e.getEffectiveTo() != null && e.getEffectiveFrom().isAfter(e.getEffectiveTo())) {
            throw BusinessException.of(400, "laborCondition.error.periodOrder");
        }
        if (e.getContractStartDate() != null && e.getContractEndDate() != null
                && e.getContractStartDate().isAfter(e.getContractEndDate())) {
            throw BusinessException.of(400, "laborCondition.error.periodOrder");
        }
        for (Integer flag : new Integer[]{e.getProbationFlag(), e.getConversionConditionChangeFlag(),
                e.getShortTimeFlag(), e.getDispatchWorkerFlag(), e.getOvertimeFlag(),
                e.getDeductionFlag(), e.getSalaryRaiseFlag(), e.getBonusFlag(),
                e.getRetirementAllowanceFlag()}) {
            if (flag != null && flag != 0 && flag != 1) {
                throw BusinessException.of(400, "laborCondition.error.invalidFlag");
            }
        }
        if (e.getTermType() != null && !Set.of(LaborCondition.TERM_INDEFINITE, LaborCondition.TERM_FIXED)
                .contains(e.getTermType())) {
            throw BusinessException.of(400, "laborCondition.error.invalidTermType");
        }
        if (e.getRenewalType() != null
                && !Set.of("AUTOMATIC", "POSSIBLE", "NONE", "OTHER").contains(e.getRenewalType())) {
            throw BusinessException.of(400, "laborCondition.error.invalidRenewalType");
        }
        if (e.getWorkStyle() != null && !Set.of("FIXED", "VARIABLE", "FLEX", "DEEMED",
                "DISCRETIONARY", "SHIFT").contains(e.getWorkStyle())) {
            throw BusinessException.of(400, "laborCondition.error.invalidWorkStyle");
        }
        if (e.getWageType() != null && !Set.of("MONTHLY", "DAILY", "HOURLY", "ANNUAL", "PIECE")
                .contains(e.getWageType())) {
            throw BusinessException.of(400, "laborCondition.error.invalidWageType");
        }
        if (!exemptRangeFields.contains("wageAmount")
                && e.getWageAmount() != null && e.getWageAmount().signum() < 0) {
            throw BusinessException.of(400, "laborCondition.error.invalidAmount");
        }
        // あり得ない時刻・負の数・上限超えのまま確定できてしまうのを防ぐ（#1335）。
        // 確定した版は直せないため、保存（下書き）の時点で項目名を出して断る。
        if (!exemptRangeFields.contains("workStartTime")) {
            requireTimeFormat(e.getWorkStartTime(), "workStartTime", false);
        }
        if (!exemptRangeFields.contains("workEndTime")) {
            requireTimeFormat(e.getWorkEndTime(), "workEndTime", true);
        }
        if (!exemptRangeFields.contains("breakMinutes")) {
            requireRange(e.getBreakMinutes(), 0, 1440, "breakMinutes");
        }
        if (!exemptRangeFields.contains("weeklyScheduledHours")) {
            requireRange(e.getWeeklyScheduledHours(), BigDecimal.ZERO,
                    BigDecimal.valueOf(168), "weeklyScheduledHours");
        }
        if (!exemptRangeFields.contains("overtimePremiumRate")) {
            requireNonNegative(e.getOvertimePremiumRate(), "overtimePremiumRate");
        }
        if (!exemptRangeFields.contains("holidayPremiumRate")) {
            requireNonNegative(e.getHolidayPremiumRate(), "holidayPremiumRate");
        }
        if (!exemptRangeFields.contains("lateNightPremiumRate")) {
            requireNonNegative(e.getLateNightPremiumRate(), "lateNightPremiumRate");
        }
        if (!exemptRangeFields.contains("retirementAge")) {
            requireRange(e.getRetirementAge(), 0, 150, "retirementAge");
        }
        if (!exemptRangeFields.contains("resignationNoticeDays")) {
            requireRange(e.getResignationNoticeDays(), 0, null, "resignationNoticeDays");
        }
        if (!exemptRangeFields.contains("renewalLimitType")
                && e.getRenewalLimitType() != null
                && !Set.of("NONE", "COUNT", "TOTAL_YEARS").contains(e.getRenewalLimitType())) {
            throw invalidValue("renewalLimitType");
        }
        if (!exemptRangeFields.contains("renewalLimitValue")
                && e.getRenewalLimitValue() != null
                && e.getRenewalLimitValue().signum() <= 0) {
            throw invalidValue("renewalLimitValue");
        }
        if (!exemptRangeFields.contains("specialExceptionType")
                && e.getSpecialExceptionType() != null
                && !Set.of("NONE", "HIGHLY_SKILLED", "POST_RETIREMENT")
                        .contains(e.getSpecialExceptionType())) {
            throw invalidValue("specialExceptionType");
        }
    }

    private static BusinessException invalidValue(String field) {
        return BusinessException.of(400, "laborCondition.error.invalidValue", field);
    }

    /** 時刻は HH:mm（00:00〜23:59、終業の 24:00 のみ可）。「25:99」「あさ」は断る。 */
    private static void requireTimeFormat(String value, String field, boolean allow24) {
        if (value == null || value.isBlank()) {
            return;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(\\d{1,2}):(\\d{2})").matcher(value.trim());
        if (!m.matches()) {
            throw invalidValue(field);
        }
        int hour = Integer.parseInt(m.group(1));
        int minute = Integer.parseInt(m.group(2));
        if (minute > 59 || hour > 24 || (hour == 24 && (!allow24 || minute != 0))) {
            throw invalidValue(field);
        }
    }

    private static void requireRange(Integer value, int min, Integer max, String field) {
        if (value != null && (value < min || (max != null && value > max))) {
            throw invalidValue(field);
        }
    }

    private static void requireRange(BigDecimal value, BigDecimal min, BigDecimal max,
                                     String field) {
        if (value != null && (value.compareTo(min) < 0 || value.compareTo(max) > 0)) {
            throw invalidValue(field);
        }
    }

    private static void requireNonNegative(BigDecimal value, String field) {
        if (value != null && value.signum() < 0) {
            throw invalidValue(field);
        }
    }

    private void validateForConfirm(LaborCondition e) {
        validateBasic(e);
        // 手当も確定時に再判定する。複写・復帰版で継承した旧データの負の額や
        // 上限超えの固定残業時間が、編集なしの確定で通らないようにする（#1335）。
        if (e.getId() != null) {
            for (LaborConditionAllowanceDto allowance : allowancesOf(e.getId())) {
                requireNonNegative(allowance.getAmount(), "allowanceAmount");
                requireRange(allowance.getFixedOvertimeHours(), BigDecimal.ZERO,
                        BigDecimal.valueOf(744), "allowanceFixedOvertimeHours");
            }
        }
        boolean migration = LaborCondition.REASON_MIGRATION.equals(e.getRevisionReason());
        List<String> missing = new ArrayList<>();
        if (e.getTermType() == null) missing.add("termType");
        if (e.getContractStartDate() == null) missing.add("contractStartDate");
        if (LaborCondition.TERM_FIXED.equals(e.getTermType()) && e.getContractEndDate() == null) {
            missing.add("contractEndDate");
        }
        if (LaborCondition.TERM_INDEFINITE.equals(e.getTermType()) && e.getContractEndDate() != null) {
            throw BusinessException.of(400, "laborCondition.error.indefiniteEndNotAllowed");
        }
        // 移行の版は期間と労働時間だけ必須。ほかは空でも確定できる。
        if (e.getWorkStartTime() == null && e.getWeeklyScheduledHours() == null) {
            missing.add("workStartTime");
        }
        if (e.getWorkEndTime() == null && e.getWeeklyScheduledHours() == null) {
            missing.add("workEndTime");
        }
        if (!migration && e.getContractConclusionDate() == null
                && !LaborCondition.REASON_CHANGE.equals(e.getRevisionReason())) {
            // 雇入れ・更新・無期転換は契約を結ぶ日が通知・期限の基準になる。
            // 変更（復帰版を含む）は新たな契約締結ではないため必須にせず、
            // 通知書側の必須判定も同じ扱いに揃える（#1323。確定できた版の
            // 通知書が作れない状態を作らない）。
            missing.add("contractConclusionDate");
        }
        if (!missing.isEmpty()) {
            throw BusinessException.of(400, "laborCondition.error.missingFields",
                    String.join(", ", missing));
        }
        // 更新上限を新しく付けた・短くした版は、理由を説明した日が無いと確定できない（#1259）。
        if (e.getPreviousId() != null && renewalLimitTightened(e)) {
            if (e.getRenewalLimitExplanationDate() == null) {
                throw BusinessException.of(400, "laborCondition.error.renewalLimitExplanationRequired");
            }
        }
    }

    private boolean renewalLimitTightened(LaborCondition e) {
        LaborCondition previous = conditionMapper.selectById(e.getPreviousId());
        if (previous == null) {
            return false;
        }
        boolean hadLimit = previous.getRenewalLimitType() != null
                && !"NONE".equals(previous.getRenewalLimitType());
        boolean hasLimit = e.getRenewalLimitType() != null && !"NONE".equals(e.getRenewalLimitType());
        if (!hadLimit && hasLimit) {
            return true;
        }
        return hadLimit && hasLimit
                && Objects.equals(previous.getRenewalLimitType(), e.getRenewalLimitType())
                && previous.getRenewalLimitValue() != null && e.getRenewalLimitValue() != null
                && e.getRenewalLimitValue().compareTo(previous.getRenewalLimitValue()) < 0;
    }

    /**
     * 確定版の適用期間を重ねない。新しい版より前に始まって重なる確定版
     * （無期で終了日が無い版、有期の途中の変更など）は、同じtransactionで
     * 適用終了日を新しい開始日の前日にして履歴として残す。新しい版と
     * 同日以後に始まる確定版と重なる場合は、後ろの版を消すことになるため
     * 確定を断る（このとき前の版も書き換えない）。
     *
     * @return 切り詰める前の姿の写し（復帰版の下書きの継承元に使う）
     */
    private List<LaborCondition> truncatePreviousConfirmed(LaborCondition e) {
        List<LaborCondition> truncate = new ArrayList<>();
        // 重なり判定は現在読み取りで行う（#1320。通常 SELECT は lock 前の
        // 読み取り時点を見るため、先行確定した版と重なっても気付けない）。
        for (LaborCondition other : selectForPersonForUpdate(e.getEngineerId(),
                e.getCandidateId())) {
            if (other.getId().equals(e.getId())
                    || !LaborCondition.STATUS_CONFIRMED.equals(other.getStatus())) {
                continue;
            }
            boolean startsBeforeOtherEnds = other.getEffectiveTo() == null
                    || !e.getEffectiveFrom().isAfter(other.getEffectiveTo());
            boolean endsAfterOtherStarts = e.getEffectiveTo() == null
                    || !e.getEffectiveTo().isBefore(other.getEffectiveFrom());
            if (!startsBeforeOtherEnds || !endsAfterOtherStarts) {
                continue;
            }
            if (!other.getEffectiveFrom().isBefore(e.getEffectiveFrom())) {
                throw BusinessException.of(400, "laborCondition.error.periodOverlap");
            }
            truncate.add(other);
        }
        List<LaborCondition> snapshots = new ArrayList<>();
        for (LaborCondition other : truncate) {
            LaborCondition snapshot = new LaborCondition();
            BeanUtils.copyProperties(other, snapshot);
            snapshots.add(snapshot);
            other.setEffectiveTo(e.getEffectiveFrom().minusDays(1));
            if (conditionMapper.updateById(other) == 0) {
                throw BusinessException.of(409, "laborCondition.error.versionConflict");
            }
        }
        return snapshots;
    }

    /**
     * 期間の短い版を確定して前の版を切り詰めたため、その後の期間に有効な
     * 確定版が無くなる場合に、元の条件を継承する復帰版の下書きを作る。
     *
     * <p>空く期間の開始日（確定した版の終了日の翌日）だけではなく、元の版の
     * 終了日（後続の確定版がある場合はその開始日の前日）まで、確定版と
     * 確定できる下書きで連続して覆えているかを見る。途中までしか覆えていない
     * 場合は、覆えていない残りの期間について復帰版の下書きを作る。確定版と
     * 重なって確定できない下書き（開始日が今回確定した版の開始日以前で
     * その版と重なる下書きなど）は、カバーとして数えない。最後まで覆う
     * 下書きが既にあれば重ねて作らず、その下書きを応答で知らせる。</p>
     */
    private void createRevertDraftIfGap(LaborCondition confirmed,
                                        List<LaborCondition> truncated, LaborConditionDto dto) {
        if (confirmed.getEffectiveTo() == null) {
            return;
        }
        LocalDate gapStart = confirmed.getEffectiveTo().plusDays(1);
        // 切り詰める前は空く期間を覆っていた版のうち、直近のものを継承元にする。
        LaborCondition source = null;
        for (LaborCondition snapshot : truncated) {
            if (snapshot.getEffectiveTo() != null && snapshot.getEffectiveTo().isBefore(gapStart)) {
                continue;
            }
            if (source == null || snapshot.getEffectiveFrom().isAfter(source.getEffectiveFrom())
                    || (snapshot.getEffectiveFrom().equals(source.getEffectiveFrom())
                    && snapshot.getId() > source.getId())) {
                source = snapshot;
            }
        }
        if (source == null) {
            return;
        }
        // 契約の種類が変わった場合（無期→有期など）は、元の種類へ戻す前提が
        // 成り立たないため復帰版を作らない。種類が変わらない場合だけ作る。
        if (!Objects.equals(confirmed.getTermType(), source.getTermType())) {
            return;
        }
        List<LaborCondition> others = new ArrayList<>();
        for (LaborCondition other : selectForPersonForUpdate(confirmed.getEngineerId(),
                confirmed.getCandidateId())) {
            if (!other.getId().equals(confirmed.getId())) {
                others.add(other);
            }
        }
        // gapStart から元の版の終了日まで、連続して覆えているか順に辿る。
        // 後続の確定版にぶつかる場合は、その前日までが覆うべき期間になる
        // （復帰版の終了日の上限として下で使う）。
        LocalDate cursor = gapStart;
        LaborCondition coveringDraft = null;
        while (source.getEffectiveTo() == null || !cursor.isAfter(source.getEffectiveTo())) {
            LaborCondition cover = null;
            for (LaborCondition other : others) {
                boolean isConfirmed = LaborCondition.STATUS_CONFIRMED.equals(other.getStatus());
                boolean isDraft = LaborCondition.STATUS_DRAFT.equals(other.getStatus());
                if (!isConfirmed && !isDraft) {
                    continue;
                }
                if (other.getEffectiveFrom().isAfter(cursor)
                        || (other.getEffectiveTo() != null && other.getEffectiveTo().isBefore(cursor))) {
                    continue;
                }
                if (isDraft && !isConfirmableDraft(other, confirmed, others)) {
                    continue;
                }
                // 同じ日を覆う版が複数あれば、長く覆う方を採る（同点なら確定版を優先し、
                // 確定版で足りるのに下書きの確定を促さない）。
                if (cover == null || endsAfter(other, cover)
                        || (sameEnd(other, cover) && isConfirmed
                        && !LaborCondition.STATUS_CONFIRMED.equals(cover.getStatus()))) {
                    cover = other;
                }
            }
            if (cover == null) {
                break;
            }
            if (LaborCondition.STATUS_DRAFT.equals(cover.getStatus()) && coveringDraft == null) {
                coveringDraft = cover;
            }
            if (cover.getEffectiveTo() == null) {
                cursor = null;
                break;
            }
            cursor = cover.getEffectiveTo().plusDays(1);
        }
        if (cursor == null
                || (source.getEffectiveTo() != null && cursor.isAfter(source.getEffectiveTo()))) {
            // 元の版の終了日まで連続して覆えている。
            if (coveringDraft != null) {
                dto.setRevertDraftId(coveringDraft.getId());
                dto.setRevertDraftEffectiveFrom(coveringDraft.getEffectiveFrom());
                dto.setRevertDraftCreated(false);
            }
            return;
        }
        // 覆えていない残りの期間（cursor 以降）について復帰版を作る。
        // 終了日は元の版の終了日まで。後続の確定版がある場合はその前日で止める
        // （重ねると復帰版自体が確定できなくなるため）。
        LocalDate revertFrom = cursor;
        LocalDate revertTo = source.getEffectiveTo();
        for (LaborCondition other : others) {
            if (LaborCondition.STATUS_CONFIRMED.equals(other.getStatus())
                    && other.getEffectiveFrom().isAfter(revertFrom)) {
                LocalDate cap = other.getEffectiveFrom().minusDays(1);
                if (revertTo == null || revertTo.isAfter(cap)) {
                    revertTo = cap;
                }
            }
        }
        LaborCondition revert = new LaborCondition();
        BeanUtils.copyProperties(source, revert,
                "id", "status", "confirmedAt", "confirmedBy", "version",
                "createdAt", "updatedAt", "deletedFlag");
        revert.setPreviousId(confirmed.getId());
        revert.setRevisionReason(LaborCondition.REASON_CHANGE);
        revert.setEffectiveFrom(revertFrom);
        revert.setEffectiveTo(revertTo);
        revert.setStatus(LaborCondition.STATUS_DRAFT);
        revert.setConfirmedAt(null);
        revert.setConfirmedBy(null);
        revert.setVersion(0);
        // 締結日・上限説明日・移行交付の記録は版ごとの出来事なので引き継がない。
        revert.setContractConclusionDate(null);
        revert.setRenewalLimitExplanationDate(null);
        revert.setMigrationPaperDeliveredDate(null);
        revert.setMigrationDeliveryMethod(null);
        revert.setRemarks(RevertDraftNote.appendTo(source.getRemarks()));
        // 継承元の旧データに不正値があっても復帰版の下書き作成（＝今回の確定）を
        // 止めない。復帰版の編集・確定で直させる。
        validateBasic(revert, RANGE_FIELDS);
        conditionMapper.insert(revert);
        replaceAllowances(revert, null, allowancesOf(source.getId()));
        dto.setRevertDraftId(revert.getId());
        dto.setRevertDraftEffectiveFrom(revertFrom);
        dto.setRevertDraftCreated(true);
    }

    /**
     * 下書きがそのまま確定できるか。開始日以後に始まる確定版と重なる下書きは
     * 確定を断られる（{@link #truncatePreviousConfirmed}）ため、カバーとして
     * 数えない。今回確定した版より前に始まる確定版は、確定時に切り詰められる
     * だけなので妨げにならない。
     */
    private boolean isConfirmableDraft(LaborCondition draft, LaborCondition confirmed,
                                       List<LaborCondition> others) {
        if (overlaps(draft, confirmed)
                && !confirmed.getEffectiveFrom().isBefore(draft.getEffectiveFrom())) {
            return false;
        }
        for (LaborCondition other : others) {
            if (LaborCondition.STATUS_CONFIRMED.equals(other.getStatus())
                    && overlaps(draft, other)
                    && !other.getEffectiveFrom().isBefore(draft.getEffectiveFrom())) {
                return false;
            }
        }
        return true;
    }

    private boolean overlaps(LaborCondition a, LaborCondition b) {
        return (b.getEffectiveTo() == null || !a.getEffectiveFrom().isAfter(b.getEffectiveTo()))
                && (a.getEffectiveTo() == null || !a.getEffectiveTo().isBefore(b.getEffectiveFrom()));
    }

    /** {@code a} の終了日が {@code b} より後か（終了日が無い方が後）。 */
    private boolean endsAfter(LaborCondition a, LaborCondition b) {
        if (a.getEffectiveTo() == null) {
            return b.getEffectiveTo() != null;
        }
        return b.getEffectiveTo() != null && a.getEffectiveTo().isAfter(b.getEffectiveTo());
    }

    private boolean sameEnd(LaborCondition a, LaborCondition b) {
        return Objects.equals(a.getEffectiveTo(), b.getEffectiveTo());
    }

    // ===== 派遣の雇用条件との写し・食い違い（#1257 §3） =====

    private void copyFromDispatchEmployment(LaborCondition e) {
        if (e.getEngineerId() == null) {
            return;
        }
        EngineerDispatchEmployment dispatch = applicableDispatch(e.getEngineerId(), e.getEffectiveFrom());
        if (dispatch == null) {
            return;
        }
        if (e.getTermType() == null) e.setTermType(dispatch.getEmploymentTermType());
        if (e.getContractStartDate() == null) e.setContractStartDate(dispatch.getEmploymentStartDate());
        if (e.getContractEndDate() == null) e.setContractEndDate(dispatch.getEmploymentEndDate());
        if (e.getContinuousStartDate() == null) {
            e.setContinuousStartDate(dispatch.getContinuousEmploymentStartDate());
        }
        if (e.getSalaryRaiseFlag() == null) e.setSalaryRaiseFlag(dispatch.getSalaryRaiseFlag());
        if (e.getBonusFlag() == null) e.setBonusFlag(dispatch.getBonusFlag());
        if (e.getRetirementAllowanceFlag() == null) {
            e.setRetirementAllowanceFlag(dispatch.getRetirementAllowanceFlag());
        }
        if (e.getDispatchWorkerFlag() == null) e.setDispatchWorkerFlag(1);
    }

    private EngineerDispatchEmployment applicableDispatch(Long engineerId, LocalDate asOf) {
        List<EngineerDispatchEmployment> rows = dispatchEmploymentMapper.selectList(
                new LambdaQueryWrapper<EngineerDispatchEmployment>()
                        .eq(EngineerDispatchEmployment::getTenantId, tenantId())
                        .eq(EngineerDispatchEmployment::getEngineerId, engineerId)
                        .orderByDesc(EngineerDispatchEmployment::getValidFrom));
        LocalDate date = asOf == null ? LocalDate.now() : asOf;
        return rows.stream()
                .filter(r -> !r.getValidFrom().isAfter(date)
                        && (r.getValidTo() == null || !r.getValidTo().isBefore(date)))
                .findFirst().orElse(rows.isEmpty() ? null : rows.get(0));
    }

    /** 両方がある期間で値が食い違う項目コード。自動で上書きはしない。 */
    List<String> dispatchDifferences(Long engineerId, List<LaborCondition> conditions) {
        List<String> differences = new ArrayList<>();
        for (LaborCondition c : conditions) {
            if (!LaborCondition.STATUS_CONFIRMED.equals(c.getStatus())) {
                continue;
            }
            EngineerDispatchEmployment d = applicableDispatch(engineerId, c.getEffectiveFrom());
            if (d == null) {
                continue;
            }
            // 適用期間が重なる派遣雇用条件だけ比べる。
            boolean overlaps = (d.getValidTo() == null || !c.getEffectiveFrom().isAfter(d.getValidTo()))
                    && (c.getEffectiveTo() == null || !c.getEffectiveTo().isBefore(d.getValidFrom()));
            if (!overlaps) {
                continue;
            }
            if (bothSetAndDiffer(c.getTermType(), d.getEmploymentTermType())) differences.add("termType");
            if (bothSetAndDiffer(c.getContractStartDate(), d.getEmploymentStartDate())) {
                differences.add("contractStartDate");
            }
            if (bothSetAndDiffer(c.getContractEndDate(), d.getEmploymentEndDate())) {
                differences.add("contractEndDate");
            }
            if (bothSetAndDiffer(c.getContinuousStartDate(), d.getContinuousEmploymentStartDate())) {
                differences.add("continuousStartDate");
            }
            if (bothSetAndDiffer(c.getSalaryRaiseFlag(), d.getSalaryRaiseFlag())) {
                differences.add("salaryRaiseFlag");
            }
            if (bothSetAndDiffer(c.getBonusFlag(), d.getBonusFlag())) differences.add("bonusFlag");
            if (bothSetAndDiffer(c.getRetirementAllowanceFlag(), d.getRetirementAllowanceFlag())) {
                differences.add("retirementAllowanceFlag");
            }
        }
        return differences.stream().distinct().toList();
    }

    private static boolean bothSetAndDiffer(Object a, Object b) {
        return a != null && b != null && !Objects.equals(a, b);
    }

    // ===== 補助 =====

    private void applyTemplate(LaborCondition e, Long templateId) {
        if (templateId == null) {
            return;
        }
        LaborConditionTemplate t = templateMapper.selectOne(new LambdaQueryWrapper<LaborConditionTemplate>()
                .eq(LaborConditionTemplate::getTenantId, tenantId())
                .eq(LaborConditionTemplate::getId, templateId));
        if (t == null) {
            throw BusinessException.of(400, "laborCondition.error.templateNotFound");
        }
        if (e.getLegalEntityId() == null) e.setLegalEntityId(t.getLegalEntityId());
        if (blank(e.getWageClosingDay())) e.setWageClosingDay(t.getWageClosingDay());
        if (blank(e.getWagePaymentDay())) e.setWagePaymentDay(t.getWagePaymentDay());
        if (blank(e.getWagePaymentMethod())) e.setWagePaymentMethod(t.getWagePaymentMethod());
        if (blank(e.getHolidaysDetail())) e.setHolidaysDetail(t.getHolidaysDetail());
        if (blank(e.getLeaveDetail())) e.setLeaveDetail(t.getLeaveDetail());
        if (blank(e.getRetirementDetail())) e.setRetirementDetail(t.getRetirementDetail());
        if (blank(e.getContinuedEmploymentDetail())) {
            e.setContinuedEmploymentDetail(t.getContinuedEmploymentDetail());
        }
        if (blank(e.getDismissalGroundsDetail())) e.setDismissalGroundsDetail(t.getDismissalGroundsDetail());
        if (blank(e.getConsultationContactDetail())) {
            e.setConsultationContactDetail(t.getConsultationContactDetail());
        }
        if (blank(e.getExplanationRequestContactDetail())) {
            e.setExplanationRequestContactDetail(t.getExplanationRequestContactDetail());
        }
        if (blank(e.getWorkRulesLocation())) e.setWorkRulesLocation(t.getWorkRulesLocation());
        if (blank(e.getSocialInsuranceDetail())) e.setSocialInsuranceDetail(t.getSocialInsuranceDetail());
        if (blank(e.getEmploymentInsuranceDetail())) {
            e.setEmploymentInsuranceDetail(t.getEmploymentInsuranceDetail());
        }
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private void overlayRequest(LaborCondition entity, LaborConditionSaveRequest request) {
        BeanWrapperImpl target = new BeanWrapperImpl(entity);
        BeanWrapperImpl source = new BeanWrapperImpl(request);
        for (PropertyDescriptor pd : source.getPropertyDescriptors()) {
            String name = pd.getName();
            if (Set.of("class", "id", "status", "confirmedAt", "confirmedBy", "version",
                    "previousId", "allowances", "templateId", "noticeDelivered",
                    "dispatchDifferences", "changedFields").contains(name)) {
                continue;
            }
            Object value = source.getPropertyValue(name);
            if (value != null && target.isWritableProperty(name)) {
                target.setPropertyValue(name, value);
            }
        }
        // 下書き編集で空にした文字列は空として受ける（必須判定は確定時に行う）。
        // previousId は版のつながりなので編集で消したり付け替えたりしない。
        // 画面が送らなくても（nullでも）前の版との違いと更新上限の説明日
        // 必須判定が効くよう、登録時の値を保持する（#1321）。
        if (entity.getId() != null) {
            BeanUtils.copyProperties(request, entity,
                    "id", "engineerId", "candidateId", "previousId", "status",
                    "confirmedAt", "confirmedBy", "version", "allowances", "templateId",
                    "noticeDelivered", "dispatchDifferences", "changedFields");
        }
    }

    private void replaceAllowances(LaborCondition entity, List<LaborConditionAllowanceDto> requested,
                                   List<LaborConditionAllowanceDto> copied) {
        List<LaborConditionAllowanceDto> source = requested != null ? requested : copied;
        allowanceMapper.delete(new LambdaQueryWrapper<LaborConditionAllowance>()
                .eq(LaborConditionAllowance::getTenantId, tenantId())
                .eq(LaborConditionAllowance::getLaborConditionId, entity.getId()));
        if (source == null) {
            return;
        }
        int order = 0;
        for (LaborConditionAllowanceDto dto : source) {
            if (dto == null || dto.getName() == null || dto.getName().isBlank()) {
                throw BusinessException.of(400, "laborCondition.error.allowanceNameRequired");
            }
            // 入力された手当の額・固定残業時間が負なら断る（#1335）。
            // 前の版から写しただけの行（copied）は、旧データで複写・復帰版作成を
            // 止めないようここでは再判定しない。
            if (requested != null) {
                requireNonNegative(dto.getAmount(), "allowanceAmount");
                requireRange(dto.getFixedOvertimeHours(), BigDecimal.ZERO,
                        BigDecimal.valueOf(744), "allowanceFixedOvertimeHours");
            }
            LaborConditionAllowance allowance = new LaborConditionAllowance();
            allowance.setTenantId(tenantId());
            allowance.setLaborConditionId(entity.getId());
            allowance.setName(dto.getName().trim());
            allowance.setAmount(dto.getAmount());
            allowance.setCalculationMethod(dto.getCalculationMethod());
            allowance.setFixedOvertimeHours(dto.getFixedOvertimeHours());
            allowance.setSortOrder(dto.getSortOrder() == null ? order : dto.getSortOrder());
            allowance.setVersion(0);
            allowanceMapper.insert(allowance);
            order++;
        }
    }

    private List<LaborConditionAllowanceDto> allowancesOf(Long conditionId) {
        return allowanceMapper.selectList(new LambdaQueryWrapper<LaborConditionAllowance>()
                        .eq(LaborConditionAllowance::getTenantId, tenantId())
                        .eq(LaborConditionAllowance::getLaborConditionId, conditionId)
                        .orderByAsc(LaborConditionAllowance::getSortOrder)
                        .orderByAsc(LaborConditionAllowance::getId))
                .stream().map(a -> {
                    LaborConditionAllowanceDto dto = new LaborConditionAllowanceDto();
                    BeanUtils.copyProperties(a, dto);
                    return dto;
                }).toList();
    }

    List<LaborCondition> selectForPerson(Long engineerId, Long candidateId) {
        LambdaQueryWrapper<LaborCondition> wrapper = new LambdaQueryWrapper<LaborCondition>()
                .eq(LaborCondition::getTenantId, tenantId())
                .orderByDesc(LaborCondition::getEffectiveFrom)
                .orderByDesc(LaborCondition::getId);
        if (engineerId != null && candidateId != null) {
            wrapper.and(w -> w.eq(LaborCondition::getEngineerId, engineerId)
                    .or().eq(LaborCondition::getCandidateId, candidateId));
        } else if (engineerId != null) {
            wrapper.eq(LaborCondition::getEngineerId, engineerId);
        } else {
            wrapper.eq(LaborCondition::getCandidateId, candidateId);
        }
        return conditionMapper.selectList(wrapper);
    }

    /** lock 取得後の現在読み取り版（#1320）。確定・下書き編集の判定に使う。 */
    List<LaborCondition> selectForPersonForUpdate(Long engineerId, Long candidateId) {
        return conditionMapper.selectForPersonForUpdate(engineerId, candidateId, tenantId());
    }

    LaborCondition requireConditionForUpdate(Long id) {
        LaborCondition condition = id == null ? null
                : conditionMapper.selectByIdForUpdate(id, tenantId());
        if (condition == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        return condition;
    }

    LaborCondition requireCondition(Long id) {
        LaborCondition condition = id == null ? null : conditionMapper.selectOne(
                new LambdaQueryWrapper<LaborCondition>()
                        .eq(LaborCondition::getTenantId, tenantId())
                        .eq(LaborCondition::getId, id));
        if (condition == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        return condition;
    }

    private void assertSamePerson(LaborCondition previous, Long engineerId, Long candidateId) {
        boolean sameEngineer = engineerId != null && engineerId.equals(previous.getEngineerId());
        boolean sameCandidate = candidateId != null && candidateId.equals(previous.getCandidateId());
        if (!sameEngineer && !sameCandidate) {
            throw BusinessException.of(400, "laborCondition.error.previousPersonMismatch");
        }
    }

    private void assertPersonVisible(LaborCondition condition) {
        if (condition.getEngineerId() != null) {
            requireEngineer(condition.getEngineerId());
        } else {
            assertAdminOrHr();
            requireCandidate(condition.getCandidateId());
        }
    }

    private void assertDraft(LaborCondition entity) {
        if (!LaborCondition.STATUS_DRAFT.equals(entity.getStatus())) {
            throw BusinessException.of(409, "laborCondition.error.confirmedImmutable");
        }
    }

    private void lockPerson(Long engineerId, Long candidateId) {
        if (engineerId != null) {
            engineerMapper.selectByIdForUpdate(engineerId);
        } else if (candidateId != null) {
            candidateMapper.selectByIdForUpdateForTenant(candidateId, tenantId());
        }
    }

    Engineer requireEngineer(Long engineerId) {
        dataScopeService.assertAllowedEngineer(engineerId);
        Engineer engineer = engineerId == null ? null : engineerMapper.selectById(engineerId);
        if (engineer == null || (engineer.getTenantId() != null
                && !engineer.getTenantId().equals(tenantId()))) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        return engineer;
    }

    Candidate requireCandidate(Long candidateId) {
        Candidate candidate = candidateId == null ? null
                : candidateMapper.selectByIdForTenant(candidateId, tenantId());
        if (candidate == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        return candidate;
    }

    LaborConditionDto toDto(LaborCondition entity) {
        LaborConditionDto dto = new LaborConditionDto();
        BeanUtils.copyProperties(entity, dto);
        boolean manager = StatusConstants.ROLE_MANAGER.equals(SecurityUtils.currentRole());
        if (manager) {
            maskForManager(dto);
            dto.setAllowances(null);
        } else {
            dto.setAllowances(allowancesOf(entity.getId()));
        }
        dto.setDispatchDifferences(entity.getEngineerId() == null ? List.of()
                : dispatchDifferences(entity.getEngineerId(), List.of(entity)));
        dto.setNoticeDelivered(noticeDelivered(entity.getId()));
        dto.setChangedFields(changedFields(entity));
        return dto;
    }

    /** マネージャーには期間・場所・業務・労働時間だけ。賃金等はJSONに出さない。 */
    static void maskForManager(LaborConditionDto dto) {
        dto.setProbationDetail(null);
        dto.setRenewalCriteria(null);
        dto.setRenewalLimitExplanationDate(null);
        dto.setConversionOpportunityDetail(null);
        dto.setConversionConditionChangeFlag(null);
        dto.setConversionConditionDetail(null);
        dto.setSpecialExceptionType(null);
        dto.setSpecialExceptionDetail(null);
        dto.setSpecialExceptionEndDate(null);
        dto.setWageType(null);
        dto.setWageAmount(null);
        dto.setOvertimePremiumRate(null);
        dto.setHolidayPremiumRate(null);
        dto.setLateNightPremiumRate(null);
        dto.setWageClosingDay(null);
        dto.setWagePaymentDay(null);
        dto.setWagePaymentMethod(null);
        dto.setDeductionFlag(null);
        dto.setDeductionDetail(null);
        dto.setSalaryRaiseFlag(null);
        dto.setSalaryRaiseDetail(null);
        dto.setBonusFlag(null);
        dto.setBonusDetail(null);
        dto.setRetirementAllowanceFlag(null);
        dto.setRetirementAllowanceDetail(null);
        dto.setRetirementAge(null);
        dto.setRetirementDetail(null);
        dto.setContinuedEmploymentDetail(null);
        dto.setResignationNoticeDays(null);
        dto.setDismissalGroundsDetail(null);
        dto.setSocialInsuranceDetail(null);
        dto.setEmploymentInsuranceDetail(null);
        dto.setConsultationContactDetail(null);
        dto.setExplanationRequestContactDetail(null);
        dto.setWorkRulesLocation(null);
        dto.setMigrationPaperDeliveredDate(null);
        dto.setMigrationDeliveryMethod(null);
        dto.setRemarks(null);
        dto.setConfirmedBy(null);
    }

    private Boolean noticeDelivered(Long conditionId) {
        if (deliveryMapper == null) {
            return false;
        }
        return deliveryMapper.selectCount(new LambdaQueryWrapper<DocumentDelivery>()
                .eq(DocumentDelivery::getTenantId, tenantId())
                .eq(DocumentDelivery::getLaborConditionId, conditionId)
                .eq(DocumentDelivery::getDocumentType, "LABOR_CONDITION_NOTICE")) > 0;
    }

    private List<String> changedFields(LaborCondition entity) {
        if (entity.getPreviousId() == null) {
            return List.of();
        }
        LaborCondition previous = conditionMapper.selectById(entity.getPreviousId());
        if (previous == null) {
            return List.of();
        }
        List<String> changed = new ArrayList<>();
        BeanWrapperImpl current = new BeanWrapperImpl(entity);
        BeanWrapperImpl before = new BeanWrapperImpl(previous);
        for (PropertyDescriptor pd : current.getPropertyDescriptors()) {
            String name = pd.getName();
            if (Set.of("class", "id", "previousId", "revisionReason", "status", "confirmedAt",
                    "confirmedBy", "version", "createdAt", "updatedAt", "deletedFlag", "tenantId")
                    .contains(name)) {
                continue;
            }
            Object a = before.getPropertyValue(name);
            Object b = current.getPropertyValue(name);
            boolean differ = (a instanceof BigDecimal x && b instanceof BigDecimal y)
                    ? x.compareTo(y) != 0 : !Objects.equals(a, b);
            if (differ) {
                changed.add(name);
            }
        }
        return changed;
    }

    boolean isAdminOrHr() {
        String role = SecurityUtils.currentRole();
        return StatusConstants.ROLE_ADMIN.equals(role) || StatusConstants.ROLE_HR.equals(role);
    }

    void assertAdminOrHr() {
        if (!isAdminOrHr()) {
            throw BusinessException.of(403, "error.forbidden");
        }
    }

    private void assertCanView() {
        if (!isAdminOrHr()
                && !StatusConstants.ROLE_MANAGER.equals(SecurityUtils.currentRole())) {
            throw BusinessException.of(403, "error.forbidden");
        }
    }

    String tenantId() {
        return AccountingTenantContextHolder.requireTenantContext();
    }
}
