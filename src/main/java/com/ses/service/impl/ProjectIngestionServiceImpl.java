package com.ses.service.impl;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.enums.FileKind;
import com.ses.common.audit.ExecutionActorContext;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.common.util.EntityProtectUtil;
import com.ses.config.AiConfig;
import com.ses.dto.file.StoredFile;
import com.ses.dto.projectingestion.ParsedProjectDto;
import com.ses.dto.projectingestion.ReviewedProjectDto;
import com.ses.entity.Customer;
import com.ses.entity.Project;
import com.ses.entity.ProjectIngestion;
import com.ses.entity.ProjectSkill;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.ProjectIngestionMapper;
import com.ses.service.DocumentTextExtractor;
import com.ses.service.FileStorageService;
import com.ses.service.ProjectIngestionService;
import com.ses.service.ProjectService;
import com.ses.service.ProjectSkillService;
import com.ses.service.SkillTagResolver;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.ai.ProjectParseService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.util.ArrayList;
import java.util.List;

/**
 * 案件メール取込サービス実装。
 *
 * <p>ジョブの全状態遷移は tenant と version を含む専用SQLだけを使用する。
 * 非同期解析にもtenantを明示的に渡し、worker threadへ認証threadの状態を継承させない。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ProjectIngestionServiceImpl
        extends ServiceImpl<ProjectIngestionMapper, ProjectIngestion>
        implements ProjectIngestionService {

    private static final String STATUS_PENDING = "取込待ち";
    private static final String STATUS_PARSING = "抽出中";
    private static final String STATUS_REVIEW = "要確認";
    private static final String STATUS_DONE = "確定済";
    private static final String STATUS_REJECTED = "却下";
    private static final String STATUS_FAILED = "失敗";

    /** 確定先 t_project / m_skill_tag の列長（V1）。画面の maxlength と揃える（#554）。 */
    static final int PROJECT_NAME_MAX_LENGTH = 200;
    static final int WORK_LOCATION_MAX_LENGTH = 200;
    static final int COMMERCIAL_FLOW_MAX_LENGTH = 50;
    static final int SKILL_NAME_MAX_LENGTH = 100;
    /** エンド顧客名は備考（TEXT）へ「エンド顧客名: 」付きで残すため、画面で扱える長さに抑える。 */
    static final int END_CLIENT_NAME_MAX_LENGTH = 200;
    /** 業務内容は TEXT（65,535バイト）。4バイト文字だけでも収まる文字数に抑える。 */
    static final int DESCRIPTION_MAX_LENGTH = 10000;
    /** t_project.remote_type の ENUM 値（V1）。 */
    static final java.util.Set<String> REMOTE_TYPES = java.util.Set.of("フル出社", "フルリモート", "ハイブリッド");

    private final FileStorageService fileStorageService;
    private final DocumentTextExtractor documentTextExtractor;
    private final ProjectParseService projectParseService;
    private final ProjectService projectService;
    private final ProjectSkillService projectSkillService;
    private final SkillTagResolver skillTagResolver;
    private final AiConfig aiConfig;
    private final ObjectMapper objectMapper;
    private final ObjectProvider<ProjectIngestionService> selfProvider;
    private final CustomerMapper customerMapper;
    private final com.ses.service.security.DataScopeService dataScopeService;
    private final org.springframework.context.MessageSource messageSource;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.LegalEntityContextService legalEntityContextService;

    /** 継承した汎用saveも、作成元の法人を必ず現在のsecurity contextへ束縛する。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean save(ProjectIngestion entity) {
        if (entity == null || legalEntityContextService == null) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        Long currentLegalEntityId = legalEntityContextService.requireCurrentLegalEntityId();
        if (entity.getLegalEntityId() != null) {
            legalEntityContextService.assertSame(currentLegalEntityId, entity.getLegalEntityId());
        }
        entity.setLegalEntityId(currentLegalEntityId);
        return super.save(entity);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean updateById(ProjectIngestion entity) {
        if (entity == null || entity.getId() == null || legalEntityContextService == null) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        ProjectIngestion current = super.getById(entity.getId());
        assertJobLegalEntity(current);
        if (entity.getLegalEntityId() != null) {
            legalEntityContextService.assertSame(current.getLegalEntityId(), entity.getLegalEntityId());
        }
        entity.setLegalEntityId(current.getLegalEntityId());
        return super.updateById(entity);
    }

    @Override
    public ProjectIngestion createJob(MultipartFile file) {
        requireLegalEntityContext();
        String tenantId = requireTenant();
        StoredFile stored = fileStorageService.store(file, FileKind.PROJECT_EMAIL);
        ProjectIngestion job = new ProjectIngestion();
        job.setTenantId(tenantId);
        job.setSourceType("EML");
        job.setOriginalFileName(stored.getOriginalName());
        job.setStoredFileName(stored.getStoredName());
        job.setStatus(STATUS_PENDING);
        job.setLegalEntityId(legalEntityContextService.requireCurrentLegalEntityId());
        job.setVersion(0);
        if (baseMapper.insert(job) != 1) throw BusinessException.of("error.systemError");
        log.info("案件メール取込ジョブを作成しました (FILE): jobId={}", job.getId());
        ProjectIngestionService self = selfProvider == null ? null : selfProvider.getIfAvailable();
        if (self != null) self.parseAsync(job.getId(), tenantId, job.getLegalEntityId(), SecurityUtils.currentUserId());
        return job;
    }

    @Override
    public ProjectIngestion createJobFromPaste(String text) {
        requireLegalEntityContext();
        String tenantId = requireTenant();
        ProjectIngestion job = new ProjectIngestion();
        job.setTenantId(tenantId);
        job.setSourceType("PASTE");
        job.setRawText(text);
        job.setStatus(STATUS_PENDING);
        job.setLegalEntityId(legalEntityContextService.requireCurrentLegalEntityId());
        job.setVersion(0);
        if (baseMapper.insert(job) != 1) throw BusinessException.of("error.systemError");
        log.info("案件メール取込ジョブを作成しました (PASTE): jobId={}", job.getId());
        ProjectIngestionService self = selfProvider == null ? null : selfProvider.getIfAvailable();
        if (self != null) self.parseAsync(job.getId(), tenantId, job.getLegalEntityId(), SecurityUtils.currentUserId());
        return job;
    }

    @Override
    public Page<ProjectIngestion> pageForCurrentTenant(Page<ProjectIngestion> page, String status) {
        return baseMapper.selectPageForTenant(page, requireTenant(), status);
    }

    @Override
    public ProjectIngestion getForCurrentTenant(Long id) {
        return baseMapper.selectByIdForTenant(id, requireTenant());
    }

    @Override
    @Async("taskExecutor")
    public void parseAsync(Long id, String tenantId) {
        parseAsync(id, tenantId, null);
    }

    @Override
    @Async("taskExecutor")
    public void parseAsync(Long id, String tenantId, Long expectedLegalEntityId) {
        parseAsync(id, tenantId, expectedLegalEntityId, null);
    }

    @Override
    @Async("taskExecutor")
    public void parseAsync(Long id, String tenantId, Long expectedLegalEntityId, Long operatorUserId) {
        if (tenantId == null || tenantId.isBlank()) {
            throw BusinessException.of(403, "error.tenant.contextRequired");
        }
        // #819 操作利用者を非同期threadへ引き継ぐ。渡されなければjob作成者へ倒す
        // （parseInTenant側でjob取得後に設定する）。
        AccountingTenantContextHolder.runWithTenant(tenantId, () ->
                ExecutionActorContext.runAsOperator(operatorUserId,
                        () -> parseInTenant(id, tenantId, expectedLegalEntityId)));
    }

    private void parseInTenant(Long id, String tenantId, Long expectedLegalEntityId) {
        ProjectIngestion job = baseMapper.selectByIdForTenant(id, tenantId);
        if (job == null) return;
        // #819 操作利用者が渡されていない場合はjob作成者を操作者とする。
        ExecutionActorContext.runAsOperatorIfAbsent(job.getCreatedBy(),
                () -> parseInTenantJob(id, tenantId, expectedLegalEntityId, job));
    }

    private void parseInTenantJob(Long id, String tenantId, Long expectedLegalEntityId, ProjectIngestion job) {
        if (!STATUS_PENDING.equals(job.getStatus())
                && !STATUS_REVIEW.equals(job.getStatus())
                && !STATUS_FAILED.equals(job.getStatus())) {
            log.warn("案件メール取込の不正な状態遷移をスキップしました: id={}, status={}", id, job.getStatus());
            return;
        }
        try {
            assertAsyncJobLegalEntity(job, expectedLegalEntityId);
        } catch (BusinessException e) {
            log.warn("案件メール非同期解析開始前の法人境界検証に失敗しました: jobId={}, code={}", id, e.getMessage());
            return;
        }
        Integer expectedVersion = versionOf(job);
        if (baseMapper.casStatusForTenant(id, tenantId, job.getStatus(), STATUS_PARSING,
                expectedVersion) != 1) {
            log.warn("案件メール取込の状態遷移が競合しました: id={}, tenantId={}", id, tenantId);
            return;
        }
        ProjectIngestion parsingJob = baseMapper.selectByIdForTenant(id, tenantId);
        if (parsingJob == null) return;
        Integer parsingVersion = versionOf(parsingJob);
        try {
            assertAsyncJobLegalEntity(parsingJob, expectedLegalEntityId);
            String text = parsingJob.getRawText();
            if ("EML".equals(parsingJob.getSourceType())) {
                String storedName = parsingJob.getStoredFileName();
                String ext = storedName != null && storedName.contains(".")
                        ? storedName.substring(storedName.lastIndexOf('.') + 1) : "";
                text = documentTextExtractor.extract(storedName, ext);
            }
            if (text == null || text.isBlank()) {
                updateFailed(id, tenantId, parsingVersion, "error.ingestion.textExtractionFailed");
                return;
            }
            ParsedProjectDto parsed = projectParseService.parse(text);
            parsed.setWarnings(com.ses.service.skillsheet.impl.BpAvailabilityTextSupport
                    .sanitizeWarnings(parsed.getWarnings(), text));
            String parsedJson = objectMapper.writeValueAsString(parsed);
            if (baseMapper.saveParsedForTenant(id, tenantId, text, parsedJson,
                    aiConfig.getProvider(), aiConfig.getModel(), parsingVersion) != 1) {
                log.warn("案件メール解析結果の保存が競合しました: id={}, tenantId={}", id, tenantId);
            }
        } catch (BusinessException e) {
            // keyと安全な差し込み値だけを保存し、表示時に言語を解決する（#1235。モデル名は差し込み値で残る）。
            updateFailed(id, tenantId, parsingVersion,
                    com.ses.common.exception.SafeErrorPolicy.persistedBusinessMessageKey(e));
        } catch (Exception e) {
            log.error("案件メール解析失敗（予期しないエラー）: jobId={}", id, e);
            updateFailed(id, tenantId, parsingVersion, "error.ingestion.internalError");
        }
    }

    @Override
    public void reparse(Long id) {
        String tenantId = requireTenant();
        ProjectIngestion job = getJobOrThrow(id, tenantId);
        assertJobLegalEntity(job);
        if (!STATUS_REVIEW.equals(job.getStatus()) && !STATUS_FAILED.equals(job.getStatus())) {
            throw BusinessException.of("error.projectIngestion.invalidStatus");
        }
        ProjectIngestionService self = selfProvider == null ? null : selfProvider.getIfAvailable();
        if (self != null) self.parseAsync(id, tenantId, job.getLegalEntityId(), SecurityUtils.currentUserId());
    }

    @Override
    public void saveReview(Long id, ReviewedProjectDto dto) {
        assertReviewNoteLength(dto == null ? null : dto.getReviewNote());
        String tenantId = requireTenant();
        ProjectIngestion job = getJobOrThrow(id, tenantId);
        assertJobLegalEntity(job);
        // 解析に失敗した行も、原本を見ながら手入力して一時保存できる（#1188）。
        if (!STATUS_REVIEW.equals(job.getStatus()) && !STATUS_FAILED.equals(job.getStatus())) {
            throw BusinessException.of("error.projectIngestion.invalidStatus");
        }
        if (dto == null) {
            throw BusinessException.of("error.project.nameRequired");
        }
        // 画面が開いた時の version を条件にする（#1694）。直前に読んだサーバの版を
        // 使うと古い画面を検知できず、先の人の修正を丸ごと消してしまう。
        if (dto.getVersion() == null) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        try {
            String parsedJson = objectMapper.writeValueAsString(dto);
            if (baseMapper.saveReviewForTenant(id, tenantId, parsedJson, dto.getReviewNote(),
                    dto.getVersion()) != 1) {
                throw BusinessException.of(409, "error.common.optimisticLock");
            }
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            log.error("レビュー保存に失敗しました: jobId={}", id, e);
            throw BusinessException.of("error.systemError");
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Long confirm(Long id, ReviewedProjectDto dto) {
        assertReviewNoteLength(dto == null ? null : dto.getReviewNote());
        String tenantId = requireTenant();
        ProjectIngestion job = getJobOrThrowForUpdate(id, tenantId);
        assertJobLegalEntity(job);
        if (job.getConvertedProjectId() != null) {
            throw BusinessException.of(409, "error.projectIngestion.alreadyConfirmed");
        }
        // 解析に失敗した行も、手入力した内容で確定できる（#1188）。
        if (!STATUS_REVIEW.equals(job.getStatus()) && !STATUS_FAILED.equals(job.getStatus())) {
            throw BusinessException.of("error.projectIngestion.invalidStatus");
        }
        ReviewedProjectDto.ProjectPart pp = dto == null ? null : dto.getProject();
        if (pp == null || pp.getName() == null || pp.getName().isBlank()) {
            throw BusinessException.of("error.project.nameRequired");
        }
        if (pp.getCustomerId() == null) {
            throw BusinessException.of(400, "error.project.validation.customerRequired");
        }
        // 古い画面からの確定で先の人の一時保存を消さない（#1694）。
        if (dto.getVersion() == null || !dto.getVersion().equals(versionOf(job))) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        validateReviewedProject(dto);
        Customer customer = customerMapper.selectByIdForTenant(pp.getCustomerId(), tenantId);
        if (customer == null) throw BusinessException.of(404, "error.scope.notFound");
        // 案件登録（ProjectApiController）と同じく、担当外顧客での確定を防ぐ。
        dataScopeService.assertAllowedCustomer(customer.getId());

        Project project = new Project();
        project.setProjectName(pp.getName());
        project.setCustomerId(customer.getId());
        project.setUnitPriceMin(pp.getMinUnitPrice());
        project.setUnitPriceMax(pp.getMaxUnitPrice());
        project.setWorkLocation(pp.getLocation());
        project.setRemoteType(blankToNull(pp.getRemoteAllowed()));
        project.setStartDate(pp.getStartDate());
        project.setEndDate(pp.getEndDate());
        project.setCommercialFlow(pp.getCommercialFlow());
        project.setRequiredCount(pp.getHeadCount() != null ? pp.getHeadCount() : 1);
        project.setDescription(pp.getDescription());
        if (pp.getEndClientName() != null && !pp.getEndClientName().isBlank()) {
            project.setRemarks("エンド顧客名: " + pp.getEndClientName());
        }
        project.setStatus("募集中");
        EntityProtectUtil.protectForCreate(project);
        if (!projectService.save(project) || project.getId() == null) {
            throw BusinessException.of("error.systemError");
        }

        List<com.ses.service.SkillTagResolver.ResolvedSkill> resolvedSkills = new ArrayList<>();
        if (dto.getSkills() != null && !dto.getSkills().isEmpty()) {
            List<ProjectSkill> skillEntities = new ArrayList<>();
            for (ReviewedProjectDto.SkillPart sp : dto.getSkills()) {
                if (sp == null || sp.getName() == null || sp.getName().isBlank()) continue;
                try {
                    com.ses.service.SkillTagResolver.ResolvedSkill resolved =
                            skillTagResolver.resolveOrCreateDetailed(sp.getName());
                    resolvedSkills.add(resolved);
                    ProjectSkill skill = new ProjectSkill();
                    skill.setProjectId(project.getId());
                    skill.setSkillId(resolved.skillId());
                    skillEntities.add(skill);
                } catch (Exception e) {
                    log.warn("案件スキル登録をスキップしました: skillName={}", sp.getName());
                }
            }
            if (!skillEntities.isEmpty()) {
                com.ses.dto.skill.SkillReplaceRequest request = new com.ses.dto.skill.SkillReplaceRequest();
                request.setExpectedVersion(0);
                request.setReason("案件メール取込確定");
                request.setSkills(skillEntities.stream().map(skill -> {
                    com.ses.dto.skill.SkillReplaceRequest.SkillItem item =
                            new com.ses.dto.skill.SkillReplaceRequest.SkillItem();
                    item.setSkillId(skill.getSkillId());
                    item.setRequiredLevel(skill.getRequiredLevel());
                    item.setIsMust(skill.getIsMust());
                    return item;
                }).toList());
                projectSkillService.replaceSkills(project.getId(), request);
            }
        }

        // 寄せたスキル名はレビューメモに残し、確定後に確認できるようにする
        String reviewNote = com.ses.service.SkillTagResolver.appendMergeNote(dto.getReviewNote(), resolvedSkills, 500);
        if (baseMapper.confirmForTenant(id, tenantId, project.getId(), reviewNote,
                dto.getVersion()) != 1) {
            throw BusinessException.of(409, "error.projectIngestion.alreadyConfirmed");
        }
        return project.getId();
    }

    @Override
    public void reject(Long id, String reason) {
        String tenantId = requireTenant();
        ProjectIngestion job = getJobOrThrowForUpdate(id, tenantId);
        assertJobLegalEntity(job);
        if (baseMapper.rejectForTenant(id, tenantId, reason, versionOf(job)) != 1) {
            throw BusinessException.of(409, "error.projectIngestion.invalidStatus");
        }
    }

    /**
     * 確定内容を t_project（V1）の列長・ENUM に照らして検査する。
     * 超過・選択肢外の値をそのまま保存すると DB 例外で 500 になるため、項目別の入力エラー（400）にする（#554）。
     */
    static void validateReviewedProject(ReviewedProjectDto dto) {
        ReviewedProjectDto.ProjectPart pp = dto.getProject();
        assertMaxLength(pp.getName(), PROJECT_NAME_MAX_LENGTH, "error.projectIngestion.validation.nameTooLong");
        assertMaxLength(pp.getLocation(), WORK_LOCATION_MAX_LENGTH, "error.projectIngestion.validation.locationTooLong");
        assertMaxLength(pp.getCommercialFlow(), COMMERCIAL_FLOW_MAX_LENGTH,
                "error.projectIngestion.validation.commercialFlowTooLong");
        assertMaxLength(pp.getEndClientName(), END_CLIENT_NAME_MAX_LENGTH,
                "error.projectIngestion.validation.endClientNameTooLong");
        assertMaxLength(pp.getDescription(), DESCRIPTION_MAX_LENGTH,
                "error.projectIngestion.validation.descriptionTooLong");
        String remoteType = blankToNull(pp.getRemoteAllowed());
        if (remoteType != null && !REMOTE_TYPES.contains(remoteType)) {
            throw BusinessException.of(400, "error.projectIngestion.validation.remoteTypeInvalid");
        }
        // 単価・募集人数・期間は案件登録（ProjectSaveDto）と同じ規則・同じメッセージで止める（#555）。
        assertUnitPrice(pp.getMinUnitPrice(), "error.project.validation.unitPriceMinNegative",
                "error.project.validation.unitPriceMinDigits");
        assertUnitPrice(pp.getMaxUnitPrice(), "error.project.validation.unitPriceMaxNegative",
                "error.project.validation.unitPriceMaxDigits");
        if (pp.getMinUnitPrice() != null && pp.getMaxUnitPrice() != null
                && pp.getMinUnitPrice().compareTo(pp.getMaxUnitPrice()) > 0) {
            throw BusinessException.of(400, "error.project.validation.unitPriceRange");
        }
        if (pp.getHeadCount() != null && pp.getHeadCount() <= 0) {
            throw BusinessException.of(400, "error.project.validation.requiredCountPositive");
        }
        if (pp.getStartDate() != null && pp.getEndDate() != null && pp.getEndDate().isBefore(pp.getStartDate())) {
            throw BusinessException.of(400, "error.project.validation.dateRange");
        }
        if (dto.getSkills() != null) {
            for (ReviewedProjectDto.SkillPart sp : dto.getSkills()) {
                if (sp != null && sp.getName() != null && sp.getName().trim().length() > SKILL_NAME_MAX_LENGTH) {
                    throw BusinessException.of(400, "error.projectIngestion.validation.skillNameTooLong");
                }
            }
        }
    }

    /** 単価は 0 以上かつ DECIMAL(10,0)（t_project.unit_price_min/max）に収まる整数だけを受け付ける。 */
    private static void assertUnitPrice(java.math.BigDecimal value, String negativeKey, String digitsKey) {
        if (value == null) {
            return;
        }
        if (value.signum() < 0) {
            throw BusinessException.of(400, negativeKey);
        }
        java.math.BigDecimal normalized = value.stripTrailingZeros();
        if (normalized.scale() > 0 || normalized.precision() - normalized.scale() > 10) {
            throw BusinessException.of(400, digitsKey);
        }
    }

    private static void assertMaxLength(String value, int max, String messageKey) {
        if (value != null && value.length() > max) {
            throw BusinessException.of(400, messageKey);
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /** レビューメモは確定時に技能名の寄せを追記する分を空けるため、入力時点で上限を明示して止める。 */
    private static void assertReviewNoteLength(String reviewNote) {
        if (reviewNote != null && reviewNote.length() > com.ses.service.SkillTagResolver.REVIEW_NOTE_MAX_LENGTH) {
            throw BusinessException.of("error.ingestion.reviewNoteTooLong");
        }
    }

    private ProjectIngestion getJobOrThrow(Long id, String tenantId) {
        ProjectIngestion job = baseMapper.selectByIdForTenant(id, tenantId);
        if (job == null) throw BusinessException.of(404, "error.projectIngestion.notFound");
        return job;
    }

    private void requireLegalEntityContext() {
        if (legalEntityContextService == null) {
            throw BusinessException.of(503, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
    }

    private void assertJobLegalEntity(ProjectIngestion job) {
        requireLegalEntityContext();
        if (job == null || job.getLegalEntityId() == null) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        legalEntityContextService.assertCurrent(job.getLegalEntityId());
    }

    /** 非同期ワーカーはHTTP認証コンテキストを持たないため、ジョブに刻印済みの法人IDと期待値のみを検証する。 */
    private void assertAsyncJobLegalEntity(ProjectIngestion job, Long expectedLegalEntityId) {
        if (job == null || job.getLegalEntityId() == null) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        if (expectedLegalEntityId != null) {
            if (legalEntityContextService != null) {
                legalEntityContextService.assertSame(expectedLegalEntityId, job.getLegalEntityId());
            } else if (!java.util.Objects.equals(expectedLegalEntityId, job.getLegalEntityId())) {
                throw BusinessException.of(403, "LEGAL_ENTITY_MISMATCH");
            }
        }
    }

    private ProjectIngestion getJobOrThrowForUpdate(Long id, String tenantId) {
        ProjectIngestion job = baseMapper.selectByIdForUpdateForTenant(id, tenantId);
        if (job == null) throw BusinessException.of(404, "error.projectIngestion.notFound");
        return job;
    }

    private void updateFailed(Long id, String tenantId, Integer expectedVersion, String message) {
        String safeMessage = message != null && message.length() > 500 ? message.substring(0, 500) : message;
        baseMapper.updateFailedForTenant(id, tenantId, safeMessage, expectedVersion);
    }

    private Integer versionOf(ProjectIngestion job) {
        return job.getVersion() == null ? 0 : job.getVersion();
    }

    private String requireTenant() {
        return AccountingTenantContextHolder.requireTenantContext();
    }
}
