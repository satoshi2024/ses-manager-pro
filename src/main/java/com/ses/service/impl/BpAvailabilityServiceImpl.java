package com.ses.service.impl;

import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.exception.BusinessException;
import com.ses.entity.BpAvailability;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerSkill;
import com.ses.mapper.BpAvailabilityMapper;
import com.ses.service.BpAvailabilityService;
import com.ses.service.EngineerSkillService;
import com.ses.service.EngineerService;
import com.ses.service.SkillTagResolver;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.scheduler.TenantAwareBatchRunner;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import lombok.RequiredArgsConstructor;
import java.util.List;
import java.math.BigDecimal;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class BpAvailabilityServiceImpl extends ServiceImpl<BpAvailabilityMapper, BpAvailability> implements BpAvailabilityService {

    /**
     * 汎用PUT（編集保存）で許可するstatus遷移。未確認→提案可能/却下はreview専用、
     * 提案可能→要員化済はpromote専用であり、汎用PUTでは迂回できない。
     * 同一statusの再送（編集画面は常時statusを送る）は遷移として扱わない。
     */
    private static final java.util.Map<String, java.util.Set<String>> ALLOWED_GENERIC_STATUS_TRANSITIONS =
            java.util.Map.of(
                    "未確認", java.util.Set.of(),
                    "提案可能", java.util.Set.of("失効"),
                    "失効", java.util.Set.of("提案可能"),
                    "却下", java.util.Set.of("未確認"),
                    "要員化済", java.util.Set.of());

    private final EngineerService engineerService;
    private final EngineerSkillService engineerSkillService;
    private final SkillTagResolver skillTagResolver;
    private final ObjectMapper objectMapper;
    private final TenantAwareBatchRunner tenantAwareBatchRunner;
    private final com.ses.mapper.BpCompanyMapper bpCompanyMapper;
    private final com.ses.service.EngineerBpAffiliationService engineerBpAffiliationService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.LegalEntityContextService legalEntityContextService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.DataScopeService dataScopeService;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean save(BpAvailability entity) {
        String tenantId = requireTenant();
        if (entity == null) {
            return false;
        }
        if (entity.getTenantId() != null && !tenantId.equals(entity.getTenantId())) {
            throw BusinessException.of(403, "error.tenant.mismatch");
        }
        entity.setTenantId(tenantId);
        if (entity.getVersion() == null) {
            entity.setVersion(0);
        }
        if (legalEntityContextService != null) {
            entity.setLegalEntityId(legalEntityContextService.requireCurrentLegalEntityId());
        }
        return super.save(entity);
    }

    /**
     * 手動の新規登録（#1755）。内部の担当者が入力したものなので、確認済みの「提案可能」で始める。
     * 画面から送られた状態・要員化の結果・版・法人は使わず、項目ごとの検査は編集と同じにする。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public BpAvailability createForCurrentTenant(BpAvailability input) {
        String tenantId = requireTenant();
        if (input == null || input.getInitialName() == null || input.getInitialName().isBlank()) {
            throw BusinessException.of(400, "error.bpAvailability.nameRequired");
        }
        BpAvailabilityFieldRules.assertInitialName(input.getInitialName().trim());
        BpAvailabilityFieldRules.assertSkills(input.getSkillsJson());
        BpAvailabilityFieldRules.assertRemarks(input.getRemarks());
        BpAvailabilityFieldRules.assertUnitPrice(input.getUnitPrice());
        BpAvailabilityFieldRules.assertExperienceYears(input.getExperienceYears());
        BpAvailability created = new BpAvailability();
        created.setInitialName(input.getInitialName().trim());
        created.setSkillsJson(input.getSkillsJson());
        created.setUnitPrice(input.getUnitPrice());
        created.setAvailableFrom(input.getAvailableFrom());
        created.setExperienceYears(input.getExperienceYears());
        created.setRemarks(input.getRemarks());
        created.setStatus("提案可能");
        if (input.getBpCompanyId() != null) {
            com.ses.entity.BpCompany company = requireAssociableBpCompany(input.getBpCompanyId(), tenantId);
            created.setBpCompanyId(company.getId());
            created.setBpCompany(company.getLegalName());
        } else if (input.getBpCompany() != null && !input.getBpCompany().isBlank()) {
            throw BusinessException.of(400, "error.bpAvailability.bpCompanyRequired");
        }
        this.save(created);
        return created;
    }

    @Override
    public Page<BpAvailability> pageForCurrentTenant(Page<BpAvailability> page, String status) {
        return baseMapper.selectPageForTenant(page, requireTenant(), status);
    }

    @Override
    public long pendingCountForCurrentTenant() {
        return baseMapper.countPendingForTenant(requireTenant());
    }

    @Override
    public BpAvailability getForCurrentTenant(Long id) {
        return baseMapper.selectByIdForTenant(id, requireTenant());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean updateForCurrentTenant(Long id, BpAvailability availability) {
        String tenantId = requireTenant();
        if (availability == null) {
            return false;
        }
        if (availability.getTenantId() != null && !tenantId.equals(availability.getTenantId())) {
            throw BusinessException.of(403, "error.tenant.mismatch");
        }
        BpAvailability existing = baseMapper.selectByIdForTenant(id, tenantId);
        if (existing == null) {
            return false;
        }
        // 法人境界: review/promote と同じく現在法人の行だけを更新できる。
        // 法人未設定の旧行も fail-closed（review/promote と同じ扱い）。
        if (legalEntityContextService != null) {
            if (existing.getLegalEntityId() == null) {
                throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
            }
            legalEntityContextService.assertCurrent(existing.getLegalEntityId());
            if (availability.getLegalEntityId() != null) {
                legalEntityContextService.assertSame(
                        existing.getLegalEntityId(), availability.getLegalEntityId());
            }
        }
        // 編集画面が開いた時の version が必須（#1690）。無い保存は古い画面・
        // 旧クライアントとして 409 にし、先の人の編集・要員化を消さない。
        if (availability.getVersion() == null) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        // promotedEngineerId は promote 専用。汎用PUTで付け替え・新規設定はできない
        // （編集画面はこの項目を送らない。同一値の再送だけは冪等として許す）。
        if (availability.getPromotedEngineerId() != null
                && !availability.getPromotedEngineerId().equals(existing.getPromotedEngineerId())) {
            throw BusinessException.of(409, "error.bpAvailability.promotedEngineerIdReadOnly");
        }
        // status は正当な遷移だけを許可する（review/promote の迂回防止）。
        if (availability.getStatus() != null
                && !availability.getStatus().equals(existing.getStatus())) {
            java.util.Set<String> allowed = ALLOWED_GENERIC_STATUS_TRANSITIONS
                    .getOrDefault(existing.getStatus(), java.util.Set.of());
            if (!allowed.contains(availability.getStatus())) {
                throw BusinessException.of(409, "error.bpAvailability.statusTransitionInvalid");
            }
        }
        // 空にできる項目は「明示的に送られた場合だけ」反映する（未送信の部分更新で消さない）。
        java.util.Set<String> present = availability.getPresentAlwaysFields();
        // 列長超過は DB 例外（500）にせず、項目別の入力エラーにする（#558）。
        BpAvailabilityFieldRules.assertInitialName(availability.getInitialName());
        if (present.contains("skillsJson")) BpAvailabilityFieldRules.assertSkills(availability.getSkillsJson());
        if (present.contains("remarks")) BpAvailabilityFieldRules.assertRemarks(availability.getRemarks());
        if (present.contains("unitPrice")) BpAvailabilityFieldRules.assertUnitPrice(availability.getUnitPrice());
        if (present.contains("experienceYears")) {
            BpAvailabilityFieldRules.assertExperienceYears(availability.getExperienceYears());
        }
        if (availability.getInitialName() != null) existing.setInitialName(availability.getInitialName());
        if (present.contains("skillsJson")) existing.setSkillsJson(availability.getSkillsJson());
        if (present.contains("unitPrice")) existing.setUnitPrice(availability.getUnitPrice());
        if (present.contains("availableFrom")) existing.setAvailableFrom(availability.getAvailableFrom());
        if (present.contains("experienceYears")) existing.setExperienceYears(availability.getExperienceYears());
        if (availability.getStatus() != null) existing.setStatus(availability.getStatus());
        // promotedEngineerId はここでは反映しない（promote専用・上記で検証済み）。
        if (present.contains("remarks")) existing.setRemarks(availability.getRemarks());
        // 所属BP（#291）: 従来は更新対象に含まれず、画面が会社名だけ送るため全件保存できなかった。
        // 新規・変更のBP会社IDは同一tenant・稼働中（候補APIと同じ条件）で実在確認し、
        // 会社名はマスタの正式名に揃える。他tenant・取引停止・営業範囲外の会社は
        // 存在を漏らさないよう一律404にする。
        // 未変更のID（取引停止後に編集保存する等）は再検証せず現在値を保持し、
        // マスタ名の再解決もしない（他tenant名称の取り込み防止）。
        // IDなしで会社名だけの場合は自由入力として拒否し、両方 null の明示送信はクリアとして扱う。
        if (present.contains("bpCompany") || present.contains("bpCompanyId")) {
            if (availability.getBpCompanyId() != null) {
                if (availability.getBpCompanyId().equals(existing.getBpCompanyId())) {
                    if (existing.getBpCompany() == null || existing.getBpCompany().isBlank()) {
                        // IDのみで名称が無い旧データは、同一tenantの場合だけ名称を補う。
                        com.ses.entity.BpCompany company = findBpCompanyInTenant(
                                availability.getBpCompanyId(), tenantId);
                        if (company != null) {
                            existing.setBpCompany(company.getLegalName());
                        }
                    }
                } else {
                    com.ses.entity.BpCompany company = requireAssociableBpCompany(
                            availability.getBpCompanyId(), tenantId);
                    existing.setBpCompanyId(company.getId());
                    existing.setBpCompany(company.getLegalName());
                }
            } else if (availability.getBpCompany() != null && !availability.getBpCompany().isBlank()) {
                throw BusinessException.of(400, "error.bpAvailability.bpCompanyRequired");
            } else {
                existing.setBpCompanyId(null);
                existing.setBpCompany(null);
            }
        }
        existing.setTenantId(tenantId);
        // version CAS（#1690）: 読取後に編集・要員化が入っていれば 0 件で 409。
        // promoted_engineer_id は SQL 側でも書かないため、要員化とのつながりは消えない。
        if (baseMapper.updateByIdForTenant(id, tenantId, existing, availability.getVersion()) == 0) {
            if (baseMapper.selectByIdForTenant(id, tenantId) == null) {
                return false;
            }
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        return true;
    }

    @Override
    public boolean removeForCurrentTenant(Long id) {
        return baseMapper.removeByIdForTenant(id, requireTenant()) > 0;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean updateById(BpAvailability entity) {
        if (entity == null || entity.getId() == null || legalEntityContextService == null) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        BpAvailability existing = super.getById(entity.getId());
        if (existing == null || existing.getLegalEntityId() == null) {
            throw BusinessException.of(404, "error.bpAvailability.notFound");
        }
        legalEntityContextService.assertCurrent(existing.getLegalEntityId());
        if (entity.getLegalEntityId() != null) {
            legalEntityContextService.assertSame(existing.getLegalEntityId(), entity.getLegalEntityId());
        }
        entity.setLegalEntityId(existing.getLegalEntityId());
        if (entity.getVersion() == null) {
            entity.setVersion(existing.getVersion() == null ? 0 : existing.getVersion());
        }
        return super.updateById(entity);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Engineer promoteToEngineer(Long id) {
        String tenantId = requireTenant();
        // 行ロックしてから要員を作る（#1690）。並行する編集・要員化は commit まで
        // 待たされ、二重の要員化と編集の巻き戻しを防ぐ。
        BpAvailability availability = baseMapper.selectByIdForUpdateForTenant(id, tenantId);
        if (availability == null) {
            throw BusinessException.of(404, "error.bpAvailability.notFound");
        }
        if (availability.getPromotedEngineerId() != null) {
            throw BusinessException.of(409, "error.bpAvailability.alreadyPromoted");
        }
        if (legalEntityContextService == null || availability.getLegalEntityId() == null) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        legalEntityContextService.assertCurrent(availability.getLegalEntityId());
        // 所属BPの無いBP要員は注文書・支払の宛先が決まらず、発注コンプライアンスも検査できない（#984）。
        if (availability.getBpCompanyId() == null) {
            throw BusinessException.of(400, "error.bpAvailability.promoteBpCompanyRequired");
        }

        Engineer engineer = new Engineer();
        engineer.setFullName(availability.getInitialName() != null ? availability.getInitialName() : "未設定");
        engineer.setInitialName(availability.getInitialName());
        engineer.setEmploymentType("BP");
        engineer.setRemarks(availability.getBpCompany() != null ? availability.getBpCompany() + "\n" + (availability.getRemarks() != null ? availability.getRemarks() : "") : availability.getRemarks());
        engineer.setExperienceYears(availability.getExperienceYears());
        engineer.setAvailableDate(availability.getAvailableFrom());
        if (availability.getUnitPrice() != null) {
            engineer.setExpectedUnitPrice(new BigDecimal(availability.getUnitPrice()));
        }
        engineer.setStatus("Bench");
        engineer.setLegalEntityId(availability.getLegalEntityId());
        
        com.ses.common.util.EntityProtectUtil.protectForCreate(engineer);
        engineerService.save(engineer);
        engineerBpAffiliationService.assignBpAffiliation(
                engineer.getId(), availability.getBpCompanyId(), java.time.LocalDate.now(), null);

        if (availability.getSkillsJson() != null && !availability.getSkillsJson().isBlank()) {
            try {
                List<String> skills = objectMapper.readValue(availability.getSkillsJson(), new TypeReference<List<String>>() {});
                List<EngineerSkill> engineerSkills = new java.util.ArrayList<>();
                List<com.ses.service.SkillTagResolver.ResolvedSkill> resolvedSkills = new java.util.ArrayList<>();
                for (String skill : skills) {
                    com.ses.service.SkillTagResolver.ResolvedSkill resolved =
                            skillTagResolver.resolveOrCreateDetailed(skill);
                    resolvedSkills.add(resolved);
                    EngineerSkill engSkill = new EngineerSkill();
                    engSkill.setSkillId(resolved.skillId());
                    engSkill.setProficiency("中級"); // Default value
                    engineerSkills.add(engSkill);
                }
                com.ses.dto.skill.SkillReplaceRequest request = new com.ses.dto.skill.SkillReplaceRequest();
                request.setExpectedVersion(0);
                request.setReason("BP稼働情報から要員化");
                request.setSkills(engineerSkills.stream().map(skill -> {
                    com.ses.dto.skill.SkillReplaceRequest.SkillItem item =
                            new com.ses.dto.skill.SkillReplaceRequest.SkillItem();
                    item.setSkillId(skill.getSkillId());
                    item.setProficiency(skill.getProficiency());
                    item.setExperienceYears(skill.getExperienceYears());
                    return item;
                }).toList());
                // 公式スキルの反映はHR・管理者だけ（EngineerSkillServiceImplの境界）。
                // 営業・マネージャーも要員化自体はできる（外部要員在庫メニューの対象）ため、
                // その場合は公式スキルへは写さず、未確定スキルとして要員の備考に残し、
                // HRが確認してから公式スキルへ反映する（#1001。最小権限）。
                String role = com.ses.common.util.SecurityUtils.currentRole();
                boolean official = role == null || "HR".equals(role)
                        || "管理者".equals(role) || "SYSTEM".equals(role);
                if (official) {
                    engineerSkillService.replaceSkills(engineer.getId(), request);
                } else {
                    String names = resolvedSkills.stream()
                            .map(com.ses.service.SkillTagResolver.ResolvedSkill::tagName)
                            .distinct()
                            .collect(java.util.stream.Collectors.joining("、"));
                    String note = "未確定スキル（HR確認待ち）: " + names;
                    String remarks = engineer.getRemarks();
                    String combined = remarks == null || remarks.isBlank()
                            ? note : remarks + "\n" + note;
                    // 備考の上限（寄せ注記と同じ2000字）に収める。元の在庫にもスキルは残る。
                    engineer.setRemarks(combined.length() > 2000
                            ? combined.substring(0, 1999) + "…" : combined);
                    engineerService.updateById(engineer);
                }
                // 寄せたスキル名は要員と稼働情報の備考に残し、要員化後に確認できるようにする
                String mergeNote = com.ses.service.SkillTagResolver.mergeNote(resolvedSkills);
                if (mergeNote != null) {
                    engineer.setRemarks(com.ses.service.SkillTagResolver.appendMergeNote(
                            engineer.getRemarks(), resolvedSkills, 2000));
                    engineerService.updateById(engineer);
                    availability.setRemarks(com.ses.service.SkillTagResolver.appendMergeNote(
                            availability.getRemarks(), resolvedSkills, 500));
                }
            } catch (Exception e) {
                if (e instanceof BusinessException businessException) {
                    throw businessException;
                }
                throw BusinessException.of(400, "error.bpAvailability.skillsInvalid");
            }
        }
        
        availability.setPromotedEngineerId(engineer.getId());
        availability.setStatus("要員化済");
        // 必要な列だけを promoted_engineer_id IS NULL 条件で書く（#1690）。
        // 0 件なら別の要員化が先行しているため、作成した要員ごと巻き戻す。
        if (baseMapper.promoteForTenant(id, tenantId, engineer.getId(), availability.getRemarks()) == 0) {
            throw BusinessException.of(409, "error.bpAvailability.alreadyPromoted");
        }

        return engineer;
    }

    /**
     * 毎日午前3時に実行。
     * 最終更新日から60日以上経過した「提案可能」な要員のステータスを「失効」に更新する。
     */
    @org.springframework.scheduling.annotation.Scheduled(cron = "0 0 3 * * ?")
    @net.javacrumbs.shedlock.spring.annotation.SchedulerLock(name = "bpAvailabilityExpireDaily", lockAtLeastFor = "PT1M", lockAtMostFor = "PT30M")
    @Transactional(rollbackFor = Exception.class)
    public void expireBpAvailabilities() {
        tenantAwareBatchRunner.run(tenantId -> {
            java.time.LocalDateTime threshold = java.time.LocalDateTime.now(
                    AccountingTenantContextHolder.getZoneId()).minusDays(60);
            com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<BpAvailability> wrapper =
                    new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<>();
            wrapper.eq(BpAvailability::getTenantId, tenantId)
                   .eq(BpAvailability::getStatus, "提案可能")
                   .isNotNull(BpAvailability::getLegalEntityId)
                   .lt(BpAvailability::getUpdatedAt, threshold)
                   .set(BpAvailability::getStatus, "失効")
                   .setSql("version = version + 1");
            this.update(wrapper);
        });
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void review(Long id, boolean approved, String comment) {
        BpAvailability availability = this.getById(id);
        if (availability == null) {
            throw BusinessException.of(404, "error.bpAvailability.notFound");
        }
        if (legalEntityContextService == null || availability.getLegalEntityId() == null) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        legalEntityContextService.assertCurrent(availability.getLegalEntityId());
        // 状態CAS（design §6.3）: 未確認→提案可能/却下。二重reviewの敗者は0件で409。
        String tenantId = requireTenant();
        String next = approved
                ? com.ses.service.portal.impl.PortalBpServiceImpl.AVAILABILITY_ACTIVE
                : com.ses.service.portal.impl.PortalBpServiceImpl.AVAILABILITY_REJECTED;
        boolean updated = this.update(new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<BpAvailability>()
                .eq(BpAvailability::getId, id)
                .eq(BpAvailability::getTenantId, tenantId)
                .eq(BpAvailability::getStatus, com.ses.service.portal.impl.PortalBpServiceImpl.AVAILABILITY_PENDING)
                .set(BpAvailability::getStatus, next)
                .setSql("version = version + 1")
                .set(comment != null && !comment.isBlank(), BpAvailability::getRemarks, comment == null ? null : comment.trim()));
        if (!updated) {
            BpAvailability existing = baseMapper.selectByIdForTenant(id, tenantId);
            if (existing == null) {
                throw BusinessException.of(404, "error.bpAvailability.notFound");
            }
            throw BusinessException.of(409, "error.portal.bp.availabilityReviewed");
        }
    }

    /**
     * 新規・変更で関連付けるBP会社を解決する。候補API（bp-company-options）と同じく
     * 同一tenant・ACTIVE・営業データスコープ内だけを許可し、それ以外は404にする。
     */
    private com.ses.entity.BpCompany requireAssociableBpCompany(Long bpCompanyId, String tenantId) {
        com.ses.entity.BpCompany company = findBpCompanyInTenant(bpCompanyId, tenantId);
        if (company == null || !"ACTIVE".equals(company.getStatus())) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        if (dataScopeService != null && dataScopeService.isSalesDataScoped()) {
            Long currentUserId = com.ses.common.util.SecurityUtils.currentUserId();
            if (currentUserId == null
                    || !java.util.Objects.equals(company.getPrimarySalesUserId(), currentUserId)) {
                throw BusinessException.of(404, "error.scope.notFound");
            }
        }
        return company;
    }

    /** BP会社のtenant_idは数値（legacy）。DocumentServiceImpl.legacyBpTenantId と同じ対応付け。 */
    private com.ses.entity.BpCompany findBpCompanyInTenant(Long bpCompanyId, String tenantId) {
        Long legacyTenantId = legacyBpTenantId(tenantId);
        if (legacyTenantId == null) {
            return null;
        }
        return bpCompanyMapper.selectByIdForTenant(bpCompanyId, legacyTenantId);
    }

    private Long legacyBpTenantId(String tenantId) {
        if ("default".equals(tenantId)) {
            return 1L;
        }
        try {
            return Long.valueOf(tenantId);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private String requireTenant() {
        return AccountingTenantContextHolder.requireTenantContext();
    }
}
