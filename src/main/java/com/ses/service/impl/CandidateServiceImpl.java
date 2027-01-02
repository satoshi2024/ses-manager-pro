package com.ses.service.impl;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ses.common.constant.StatusConstants;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.candidate.CandidateEngineerInitialDto;
import com.ses.entity.Candidate;
import com.ses.entity.CandidateActivity;
import com.ses.mapper.CandidateActivityMapper;
import com.ses.mapper.CandidateMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.service.CandidateService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;

/**
 * 候補者サービス実装。
 *
 * SalesActivityと見た目が似ているが意図的にコード共有しない(design.md参照)。
 * ステージ変更はここが唯一の入口とし、t_candidate_activityの記録とt_candidate.currentStageの
 * 同期更新を1トランザクションで行う。
 */
@Service
@RequiredArgsConstructor
public class CandidateServiceImpl extends ServiceImpl<CandidateMapper, Candidate> implements CandidateService {

    private static final Set<String> ALLOWED_STAGES = Set.of(
            StatusConstants.CANDIDATE_STAGE_APPLIED,
            StatusConstants.CANDIDATE_STAGE_DOCUMENT_SCREENING,
            StatusConstants.CANDIDATE_STAGE_FIRST_INTERVIEW,
            StatusConstants.CANDIDATE_STAGE_FINAL_INTERVIEW,
            StatusConstants.CANDIDATE_STAGE_OFFER,
            StatusConstants.CANDIDATE_STAGE_OFFER_DECLINED,
            StatusConstants.CANDIDATE_STAGE_HIRED,
            StatusConstants.CANDIDATE_STAGE_REJECTED
    );

    private static final Set<String> REASON_REQUIRED_STAGES = Set.of(
            StatusConstants.CANDIDATE_STAGE_REJECTED,
            StatusConstants.CANDIDATE_STAGE_OFFER_DECLINED
    );

    private static final List<String> STAGE_SEQUENCE = List.of(
            StatusConstants.CANDIDATE_STAGE_APPLIED,
            StatusConstants.CANDIDATE_STAGE_DOCUMENT_SCREENING,
            StatusConstants.CANDIDATE_STAGE_FIRST_INTERVIEW,
            StatusConstants.CANDIDATE_STAGE_FINAL_INTERVIEW,
            StatusConstants.CANDIDATE_STAGE_OFFER,
            StatusConstants.CANDIDATE_STAGE_HIRED
    );

    private final CandidateActivityMapper candidateActivityMapper;
    private final EngineerMapper engineerMapper;

    /** 労働条件台帳（#1257）。結び付けと同じtransactionで engineer_id を入れる。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.LaborConditionMapper laborConditionMapper;

    /** 労働条件通知書の交付記録（#1258）。結び付け後は本人の画面からも見えるようにする。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.DocumentDeliveryMapper documentDeliveryMapper;

    /** 文書linkの書込み窓口（文書行lock・epoch増分）。直接mapperへ書かない。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.document.DocumentLinkCommandService documentLinkCommandService;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean save(Candidate candidate) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        if (candidate.getTenantId() != null && !tenantId.equals(candidate.getTenantId())) {
            throw BusinessException.of(403, "error.tenant.mismatch");
        }
        candidate.setTenantId(tenantId);
        if (!StringUtils.hasText(candidate.getCurrentStage())) {
            candidate.setCurrentStage(StatusConstants.CANDIDATE_STAGE_APPLIED);
        } else {
            validateStage(candidate.getCurrentStage());
        }
        return super.save(candidate);
    }

    @Override
    public Page<Candidate> pageForCurrentTenant(Page<Candidate> page, String name, String stage,
                                                String skillKeyword) {
        return baseMapper.selectPageForTenant(page,
                AccountingTenantContextHolder.requireTenantContext(), name, stage, skillKeyword);
    }

    @Override
    public List<Candidate> overdueForCurrentTenant(LocalDate today) {
        return baseMapper.selectOverdueForTenant(
                AccountingTenantContextHolder.requireTenantContext(), today);
    }

    @Override
    public Candidate getForCurrentTenant(Long candidateId) {
        return baseMapper.selectByIdForTenant(candidateId,
                AccountingTenantContextHolder.requireTenantContext());
    }

    @Override
    public boolean createForCurrentTenant(Candidate candidate) {
        return save(candidate);
    }

    @Override
    public List<com.ses.dto.candidate.CandidateDuplicateDto> findDuplicatesForCurrentTenant(
            String contactEmail, String contactPhone, Long excludeId) {
        String email = normalizeEmail(contactEmail);
        String phoneDigits = normalizePhoneDigits(contactPhone);
        if (email == null && phoneDigits == null) {
            return List.of();
        }
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        return baseMapper.selectDuplicatesForTenant(tenantId, email, phoneDigits, excludeId).stream()
                .map(c -> {
                    List<String> matchedBy = new java.util.ArrayList<>();
                    if (email != null && email.equals(normalizeEmail(c.getContactEmail()))) {
                        matchedBy.add("EMAIL");
                    }
                    if (phoneDigits != null && phoneDigits.equals(normalizePhoneDigits(c.getContactPhone()))) {
                        matchedBy.add("PHONE");
                    }
                    return new com.ses.dto.candidate.CandidateDuplicateDto(c.getId(), c.getName(),
                            c.getContactEmail(), c.getContactPhone(), c.getCurrentStage(),
                            List.copyOf(matchedBy));
                })
                .filter(d -> !d.matchedBy().isEmpty())
                .toList();
    }

    /** メールの比較用正規化（前後空白除去・小文字化）。空なら null。 */
    static String normalizeEmail(String email) {
        if (!StringUtils.hasText(email)) {
            return null;
        }
        return email.trim().toLowerCase(java.util.Locale.ROOT);
    }

    /** 電話番号の比較用正規化（数字だけを残す）。数字が無ければ null。 */
    static String normalizePhoneDigits(String phone) {
        if (!StringUtils.hasText(phone)) {
            return null;
        }
        String digits = phone.replaceAll("[^0-9]", "");
        return digits.isEmpty() ? null : digits;
    }

    @Override
    public boolean updateForCurrentTenant(Long candidateId, Candidate candidate, Integer expectedVersion) {
        return updateForCurrentTenant(candidateId, candidate, expectedVersion, Set.of());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean updateForCurrentTenant(Long candidateId, Candidate candidate, Integer expectedVersion,
                                          Set<String> clearFields) {
        if (expectedVersion == null) {
            throw BusinessException.of(400, "error.common.expectedVersionRequired");
        }
        candidate.setId(candidateId);
        candidate.setVersion(expectedVersion);
        return updateWithClearFields(candidate, clearFields == null ? Set.of() : clearFields);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean deleteForCurrentTenant(Long candidateId, Integer expectedVersion) {
        if (expectedVersion == null) {
            throw BusinessException.of(400, "error.common.expectedVersionRequired");
        }
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        Candidate current = baseMapper.selectByIdForUpdateForTenant(candidateId, tenantId);
        if (current == null) return false;
        if (!expectedVersion.equals(current.getVersion())) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        boolean deleted = baseMapper.deleteByIdForTenant(candidateId, tenantId, expectedVersion) == 1;
        if (deleted) {
            deleteLaborConditionsOfCandidate(candidateId, tenantId);
        }
        return deleted;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean updateById(Candidate candidate) {
        return updateWithClearFields(candidate, Set.of());
    }

    private boolean updateWithClearFields(Candidate candidate, Set<String> clearFields) {
        if (candidate == null || candidate.getId() == null || candidate.getVersion() == null) {
            throw BusinessException.of(400, "error.common.expectedVersionRequired");
        }
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        Candidate existing = baseMapper.selectByIdForUpdateForTenant(candidate.getId(), tenantId);
        if (existing == null) return false;
        if (!candidate.getVersion().equals(existing.getVersion())) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        boolean updated = (clearFields.isEmpty()
                ? baseMapper.updateByIdForTenant(candidate, tenantId, candidate.getVersion())
                : baseMapper.updateByIdForTenant(candidate, tenantId, candidate.getVersion(), clearFields)) == 1;
        if (updated && existing.getConvertedEngineerId() != null) {
            Long engineerId = existing.getConvertedEngineerId();
            com.ses.entity.Engineer eng = engineerMapper.selectByIdForTenant(engineerId, tenantId);
            if (eng != null) {
                boolean engChanged = false;
                if (candidate.getDesiredRate() != null && !candidate.getDesiredRate().equals(eng.getExpectedUnitPrice())) {
                    eng.setExpectedUnitPrice(candidate.getDesiredRate());
                    engChanged = true;
                } else if (candidate.getDesiredRate() == null && clearFields.contains("desiredRate")
                        && eng.getExpectedUnitPrice() != null) {
                    // 希望単価を明示的に空にした場合だけ、変換済み要員の希望単価も未設定へ戻す。
                    // 未送信（clearFieldsに無い）nullでは要員側を触らない。
                    eng.setExpectedUnitPrice(null);
                    engChanged = true;
                }
                if (engChanged) {
                    if (eng.getVersion() == null
                            || engineerMapper.updateByIdForTenant(eng, tenantId, eng.getVersion()) != 1) {
                        throw BusinessException.of(409, "error.common.optimisticLock");
                    }
                }
            }
        }
        return updated;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void changeStage(Long candidateId, String newStage, String reason, String remarks) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        Candidate candidate = baseMapper.selectByIdForTenant(candidateId, tenantId);
        if (candidate == null) {
            throw BusinessException.of("error.candidate.notFound");
        }
        changeStage(candidateId, newStage, reason, remarks, candidate.getVersion());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void changeStage(Long candidateId, String newStage, String reason, String remarks,
                            Integer expectedVersion) {
        if (expectedVersion == null) {
            throw BusinessException.of(400, "error.common.expectedVersionRequired");
        }
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        Candidate candidate = baseMapper.selectByIdForUpdateForTenant(candidateId, tenantId);
        if (candidate == null) {
            throw BusinessException.of("error.candidate.notFound");
        }
        if (!expectedVersion.equals(candidate.getVersion())) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        if (!StringUtils.hasText(newStage)) {
            throw BusinessException.of("error.candidate.stageRequired");
        }
        validateStage(newStage);
        if (REASON_REQUIRED_STAGES.contains(newStage) && !StringUtils.hasText(reason)) {
            throw BusinessException.of("error.candidate.reasonRequired");
        }

        String currentStage = candidate.getCurrentStage();
        if (!newStage.equals(currentStage)) {
            if (candidate.getConvertedEngineerId() != null && StatusConstants.CANDIDATE_STAGE_HIRED.equals(currentStage)) {
                throw BusinessException.of(400, "error.candidate.cannotChangeHiredWithEngineer");
            }
            if (!StatusConstants.CANDIDATE_STAGE_REJECTED.equals(newStage) && !StatusConstants.CANDIDATE_STAGE_OFFER_DECLINED.equals(newStage)) {
                int oldIdx = STAGE_SEQUENCE.indexOf(currentStage);
                int newIdx = STAGE_SEQUENCE.indexOf(newStage);
                if (oldIdx == -1 || newIdx == -1 || Math.abs(newIdx - oldIdx) > 1) {
                    throw BusinessException.of(400, "error.candidate.invalidStageTransition");
                }
            }
        }

        // 履歴の記録
        CandidateActivity activity = new CandidateActivity();
        activity.setCandidateId(candidateId);
        activity.setStage(newStage);
        activity.setReason(reason);
        activity.setRemarks(remarks);
        activity.setChangedAt(LocalDateTime.now());
        activity.setChangedBy(SecurityUtils.currentUserId());
        candidateActivityMapper.insert(activity);

        // 内定辞退・不採用になった候補者の労働条件の版は、候補者の情報と同じ扱いで消す（#1257）。
        // ただし交付済みの通知書がある版は保存義務のため残す。
        if (StatusConstants.CANDIDATE_STAGE_OFFER_DECLINED.equals(newStage)
                || StatusConstants.CANDIDATE_STAGE_REJECTED.equals(newStage)) {
            deleteLaborConditionsOfCandidate(candidateId, tenantId);
        }

        // currentStage(非正規化キャッシュ)の同期更新
        if (baseMapper.updateStageForTenant(candidateId, tenantId, currentStage, newStage,
                expectedVersion) != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
    }

    private void validateStage(String stage) {
        if (!ALLOWED_STAGES.contains(stage)) {
            throw BusinessException.of("error.candidate.stageInvalid", stage);
        }
    }

    @Override
    public List<CandidateActivity> getActivities(Long candidateId) {
        return getActivitiesForCurrentTenant(candidateId);
    }

    @Override
    public List<CandidateActivity> getActivitiesForCurrentTenant(Long candidateId) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        if (baseMapper.selectByIdForTenant(candidateId, tenantId) == null) {
            throw BusinessException.of(404, "error.candidate.notFound");
        }
        return candidateActivityMapper.selectByCandidateIdForTenant(candidateId, tenantId);
    }

    @Override
    public CandidateEngineerInitialDto getEngineerInitialDto(Long candidateId) {
        return getEngineerInitialDtoForCurrentTenant(candidateId);
    }

    @Override
    public CandidateEngineerInitialDto getEngineerInitialDtoForCurrentTenant(Long candidateId) {
        Candidate candidate = getForCurrentTenant(candidateId);
        if (candidate == null) {
            throw BusinessException.of("error.candidate.notFound");
        }
        if (!StatusConstants.CANDIDATE_STAGE_HIRED.equals(candidate.getCurrentStage())) {
            throw BusinessException.of("error.candidate.notHiredStage");
        }
        return new CandidateEngineerInitialDto(candidate.getId(), candidate.getName(), candidate.getSkillSummary(),
                candidate.getDesiredRate());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void linkConvertedEngineer(Long candidateId, Long engineerId) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        Candidate candidate = baseMapper.selectByIdForTenant(candidateId, tenantId);
        if (candidate == null) {
            throw BusinessException.of("error.candidate.notFound");
        }
        linkConvertedEngineer(candidateId, engineerId, candidate.getVersion());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void linkConvertedEngineer(Long candidateId, Long engineerId, Integer expectedVersion) {
        if (expectedVersion == null) {
            throw BusinessException.of(400, "error.common.expectedVersionRequired");
        }
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        Candidate candidate = baseMapper.selectByIdForUpdateForTenant(candidateId, tenantId);
        if (candidate == null) {
            throw BusinessException.of("error.candidate.notFound");
        }
        if (!expectedVersion.equals(candidate.getVersion())) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        if (!StatusConstants.CANDIDATE_STAGE_HIRED.equals(candidate.getCurrentStage())) {
            throw BusinessException.of("error.candidate.notHiredStage");
        }
        
        if (engineerId == null) {
            throw BusinessException.of(400, "error.candidate.invalidEngineerId");
        }
        com.ses.entity.Engineer eng = engineerMapper.selectByIdForTenant(engineerId, tenantId);
        if (eng == null) {
            throw BusinessException.of(404, "error.engineer.notFound");
        }

        if (candidate.getConvertedEngineerId() != null) {
            if (candidate.getConvertedEngineerId().equals(engineerId)) {
                // 冪等成功。ただし登録後に候補者側で作られた労働条件・交付記録
                // （engineer_id 空の既存行）は、再結び付けの時点で遡って付ける（#1706）。
                linkLaborConditionsToEngineer(candidateId, engineerId, tenantId);
                return;
            }
            throw BusinessException.of(409, "error.candidate.alreadyLinked");
        }
        
        // 他候補者との重複チェック
        if (baseMapper.countByConvertedEngineerForTenant(engineerId, tenantId) > 0) {
            throw BusinessException.of(409, "error.candidate.alreadyLinked");
        }

        if (candidate.getVersion() == null
                || baseMapper.linkConvertedEngineerForTenant(candidateId, engineerId, tenantId,
                candidate.getVersion()) != 1) {
            throw BusinessException.of(409, "error.candidate.alreadyLinked");
        }
        linkLaborConditionsToEngineer(candidateId, engineerId, tenantId);
    }

    /**
     * 候補者の労働条件の版と通知書の交付記録へ、同じtransactionで engineer_id を入れる
     * （#1257/#1258）。版の中身は変えず、2件にしない。要員に登録した後も同じ通知書が
     * 本人の画面から見えるよう、文書へ ENGINEER リンクも足す。
     */
    private void linkLaborConditionsToEngineer(Long candidateId, Long engineerId, String tenantId) {
        if (laborConditionMapper != null) {
            laborConditionMapper.update(null,
                    new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<
                            com.ses.entity.LaborCondition>()
                            .eq(com.ses.entity.LaborCondition::getTenantId, tenantId)
                            .eq(com.ses.entity.LaborCondition::getCandidateId, candidateId)
                            .isNull(com.ses.entity.LaborCondition::getEngineerId)
                            .set(com.ses.entity.LaborCondition::getEngineerId, engineerId));
        }
        if (documentDeliveryMapper != null) {
            java.util.List<com.ses.entity.DocumentDelivery> deliveries =
                    documentDeliveryMapper.selectList(
                            new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<
                                    com.ses.entity.DocumentDelivery>()
                                    .eq(com.ses.entity.DocumentDelivery::getTenantId, tenantId)
                                    .eq(com.ses.entity.DocumentDelivery::getCandidateId, candidateId)
                                    .eq(com.ses.entity.DocumentDelivery::getDocumentType,
                                            "LABOR_CONDITION_NOTICE"));
            for (com.ses.entity.DocumentDelivery delivery : deliveries) {
                if (delivery.getEngineerId() == null) {
                    // engineer_id の1列だけを、未設定の行に限って書く（#1697）。
                    // 全列の書き戻しが版違いで0件になると、通知書が要員に
                    // 紐づかないまま変換が成功と出る。0件は変換ごと409で止める。
                    com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<
                            com.ses.entity.DocumentDelivery> wrapper =
                            new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<
                                    com.ses.entity.DocumentDelivery>()
                                    .eq(com.ses.entity.DocumentDelivery::getId, delivery.getId())
                                    .eq(com.ses.entity.DocumentDelivery::getTenantId, tenantId)
                                    .isNull(com.ses.entity.DocumentDelivery::getEngineerId)
                                    .set(com.ses.entity.DocumentDelivery::getEngineerId, engineerId)
                                    .set(com.ses.entity.DocumentDelivery::getUpdatedAt,
                                            LocalDateTime.now())
                                    .setSql("version = COALESCE(version, 0) + 1");
                    if (documentDeliveryMapper.update(null, wrapper) != 1) {
                        throw BusinessException.of(409, "error.common.optimisticLock");
                    }
                    delivery.setEngineerId(engineerId);
                }
                if (documentLinkCommandService != null && delivery.getDocumentId() != null) {
                    // 冪等。文書tenantと一致しない場合は窓口が409で止める（別tenantのlinkを作らない）。
                    documentLinkCommandService.link(tenantId, delivery.getDocumentId(),
                            "ENGINEER", engineerId);
                }
            }
        }
    }

    /** 候補者の労働条件の版を消す。交付済み通知書のある版は保存義務のため残す。 */
    private void deleteLaborConditionsOfCandidate(Long candidateId, String tenantId) {
        if (laborConditionMapper == null) {
            return;
        }
        java.util.List<com.ses.entity.LaborCondition> conditions =
                laborConditionMapper.selectList(
                        new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<
                                com.ses.entity.LaborCondition>()
                                .eq(com.ses.entity.LaborCondition::getTenantId, tenantId)
                                .eq(com.ses.entity.LaborCondition::getCandidateId, candidateId)
                                .isNull(com.ses.entity.LaborCondition::getEngineerId));
        for (com.ses.entity.LaborCondition condition : conditions) {
            boolean delivered = documentDeliveryMapper != null
                    && documentDeliveryMapper.selectCount(
                            new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<
                                    com.ses.entity.DocumentDelivery>()
                                    .eq(com.ses.entity.DocumentDelivery::getTenantId, tenantId)
                                    .eq(com.ses.entity.DocumentDelivery::getLaborConditionId,
                                            condition.getId())) > 0;
            if (!delivered) {
                laborConditionMapper.deleteById(condition.getId());
            }
        }
    }
}
