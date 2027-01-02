package com.ses.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.enums.FileKind;
import com.ses.common.audit.ExecutionActorContext;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.config.AiConfig;
import com.ses.dto.document.DocumentRegisterRequest;
import com.ses.dto.file.StoredFile;
import com.ses.dto.resume.ParsedResumeDto;
import com.ses.dto.resume.ReviewedResumeDto;
import com.ses.dto.skill.SkillReplaceRequest;
import com.ses.entity.Candidate;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerCareer;
import com.ses.entity.EngineerSkill;
import com.ses.entity.ResumeIngestion;
import com.ses.mapper.ResumeIngestionMapper;
import com.ses.service.CandidateService;
import com.ses.service.DocumentService;
import com.ses.service.DocumentTextExtractor;
import com.ses.service.EngineerCareerService;
import com.ses.service.EngineerService;
import com.ses.service.EngineerSkillService;
import com.ses.service.FileStorageService;
import com.ses.service.ResumeIngestionService;
import com.ses.service.SkillTagResolver;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.ai.ResumeParseService;
import com.ses.service.security.CandidateOwnershipResolver;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/** スキルシート取込。tenant境界と状態CASを全て専用mapperへ集約する。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ResumeIngestionServiceImpl extends com.baomidou.mybatisplus.spring.service.impl.ServiceImpl<ResumeIngestionMapper, ResumeIngestion>
        implements ResumeIngestionService {

    private static final String STATUS_PENDING = "取込待ち";
    private static final String STATUS_PARSING = "抽出中";
    private static final String STATUS_REVIEW = "要確認";
    private static final String STATUS_DONE = "確定済";
    private static final String STATUS_REJECTED = "却下";
    private static final String STATUS_FAILED = "失敗";

    /**
     * 「抽出中」のまま再解析を受け付けるまでの時間。解析は通常数秒〜数十秒で終わるため、
     * これを超えたジョブは解析スレッドが戻っていない（Error・プロセス再起動等）とみなす。
     * 判定は updated_at（遷移のたびに ON UPDATE CURRENT_TIMESTAMP で進む）からの経過で行う。
     */
    static final java.time.Duration STALE_PARSING_AFTER = java.time.Duration.ofMinutes(10);

    /** 確定先の ENUM 値（V1: t_engineer.gender / employment_type、t_engineer_skill.proficiency）。 */
    static final Set<String> GENDERS = Set.of("男性", "女性");
    static final Set<String> EMPLOYMENT_TYPES = Set.of("正社員", "契約社員", "BP");
    static final Set<String> PROFICIENCIES = Set.of("初級", "中級", "上級");
    /**
     * 経歴要約（t_engineer.resume_summary）と経歴の業務内容（t_engineer_career.description）は
     * どちらも TEXT（65,535バイト）。案件取込の業務内容と同じく、4バイト文字だけでも
     * 収まる 10,000 文字を上限とする。
     */
    static final int TEXT_MAX_LENGTH = 10000;

    private final FileStorageService fileStorageService;
    private final DocumentTextExtractor documentTextExtractor;
    private final ResumeParseService resumeParseService;
    private final EngineerService engineerService;
    private final EngineerSkillService engineerSkillService;
    private final EngineerCareerService engineerCareerService;
    private final SkillTagResolver skillTagResolver;
    private final CandidateService candidateService;
    private final AiConfig aiConfig;
    private final ObjectMapper objectMapper;
    private final ObjectProvider<ResumeIngestionService> selfProvider;
    private final ObjectProvider<DocumentService> documentServiceProvider;
    private final CandidateOwnershipResolver candidateOwnershipResolver;
    private final org.springframework.context.MessageSource messageSource;

    @Override
    public com.baomidou.mybatisplus.extension.plugins.pagination.Page<ResumeIngestion> pageForCurrentTenant(
            com.baomidou.mybatisplus.extension.plugins.pagination.Page<ResumeIngestion> page, String status) {
        return baseMapper.selectPageForTenant(page, requireTenant(), status);
    }

    @Override
    public ResumeIngestion getForCurrentTenant(Long id) {
        return baseMapper.selectByIdForTenant(id, requireTenant());
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.LegalEntityContextService legalEntityContextService;

    /** 継承した汎用saveも、作成元の法人を必ず現在のsecurity contextへ束縛する。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean save(ResumeIngestion entity) {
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
    public boolean updateById(ResumeIngestion entity) {
        if (entity == null || entity.getId() == null || legalEntityContextService == null) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        ResumeIngestion current = super.getById(entity.getId());
        assertJobLegalEntity(current);
        if (entity.getLegalEntityId() != null) {
            legalEntityContextService.assertSame(current.getLegalEntityId(), entity.getLegalEntityId());
        }
        entity.setLegalEntityId(current.getLegalEntityId());
        return super.updateById(entity);
    }

    @Override
    public ResumeIngestion createJob(MultipartFile file, Long candidateId) {
        requireLegalEntityContext();
        String tenantId = requireTenant();
        if (candidateId != null && (candidateOwnershipResolver == null
                || candidateOwnershipResolver.select(tenantId, candidateId) == null)) {
            throw BusinessException.of(404, "error.candidate.notFound");
        }
        StoredFile stored = fileStorageService.store(file, FileKind.SKILL_SHEET);
        ResumeIngestion job = new ResumeIngestion();
        job.setTenantId(tenantId);
        job.setOriginalFileName(stored.getOriginalName());
        job.setStoredFileName(stored.getStoredName());
        job.setFileExt(extensionOf(stored.getStoredName()));
        job.setStatus(STATUS_PENDING);
        job.setCandidateId(candidateId);
        job.setLegalEntityId(legalEntityContextService.requireCurrentLegalEntityId());
        job.setVersion(0);
        if (!this.save(job)) {
            deleteStoredFileQuietly(stored);
            throw BusinessException.of("error.resume.saveFailed");
        }

        DocumentService documentService = documentServiceProvider == null
                ? null : documentServiceProvider.getIfAvailable();
        if (documentService == null) {
            baseMapper.deleteNewJobForTenant(job.getId(), tenantId, versionOf(job));
            deleteStoredFileQuietly(stored);
            throw BusinessException.of(503, "error.document.unavailable");
        }
        try (java.io.InputStream original = fileStorageService.load(stored.getStoredName()).getInputStream()) {
            documentService.registerReceived(DocumentRegisterRequest.builder()
                    .tenantId(tenantId)
                    .documentType("RESUME_INGESTION")
                    .title(stored.getOriginalName())
                    .sourceType("RECEIVED")
                    .businessKey("RESUME_INGESTION:" + job.getId())
                    .versionDiscriminator("original")
                    .originalName(stored.getOriginalName())
                    .contentType(file.getContentType())
                    .targetType("RESUME_INGESTION")
                    .targetId(job.getId())
                    .createdBy(SecurityUtils.currentUserId())
                    .build(), original);
        } catch (Exception e) {
            baseMapper.deleteNewJobForTenant(job.getId(), tenantId, versionOf(job));
            deleteStoredFileQuietly(stored);
            throw e instanceof RuntimeException runtime ? runtime
                    : new IllegalStateException("原本の文書台帳登録に失敗しました", e);
        }

        try {
            job.setDuplicateCount(baseMapper.countSameFile(job.getId(), tenantId, job.getLegalEntityId()));
        } catch (RuntimeException e) {
            // 警告のための照合なので、失敗しても取込は続ける（#1834）。
            log.warn("スキルシート取込の重複確認に失敗しました: jobId={} exceptionType={}", job.getId(),
                    com.ses.common.util.LogRedaction.exceptionType(e));
        }
        log.info("スキルシート取込ジョブを作成しました: jobId={}, fileName={}", job.getId(), stored.getOriginalName());
        ResumeIngestionService self = selfProvider == null ? null : selfProvider.getIfAvailable();
        if (self != null) {
            self.parseAsync(job.getId(), tenantId, job.getLegalEntityId(), SecurityUtils.currentUserId());
        }
        return job;
    }

    @Override
    @Async("taskExecutor")
    public void parseAsync(Long id) {
        parseAsync(id, requireTenant(), null, SecurityUtils.currentUserId());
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
        // （parseAsyncInTenant側でjob取得後に設定する）。
        AccountingTenantContextHolder.runWithTenant(tenantId, () ->
                ExecutionActorContext.runAsOperator(operatorUserId,
                        () -> parseAsyncInTenant(id, tenantId, expectedLegalEntityId)));
    }

    private void parseAsyncInTenant(Long id, String tenantId, Long expectedLegalEntityId) {
        ResumeIngestion job = baseMapper.selectByIdForTenant(id, tenantId);
        if (job == null) {
            log.error("ジョブが見つかりません: id={}", id);
            return;
        }
        // #819 操作利用者が渡されていない場合はjob作成者を操作者とする。
        ExecutionActorContext.runAsOperatorIfAbsent(job.getCreatedBy(),
                () -> parseAsyncInTenantJob(id, tenantId, expectedLegalEntityId, job));
    }

    private void parseAsyncInTenantJob(Long id, String tenantId, Long expectedLegalEntityId, ResumeIngestion job) {
        try {
            assertAsyncJobLegalEntity(job, expectedLegalEntityId);
        } catch (BusinessException e) {
            log.warn("非同期解析開始前の法人境界検証に失敗しました: jobId={}, code={}", id, e.getMessage());
            return;
        }
        // 抽出中へ遷移できたときの version を保持する。完了・失敗の記録はこの version でのみ行い、
        // 長時間止まったジョブを再解析した後に古いスレッドが戻ってきても、新しい解析の結果を上書きしない。
        int parsingVersion = -1;
        for (String fromStatus : List.of(STATUS_PENDING, STATUS_REVIEW, STATUS_FAILED)) {
            if (job != null && casStatus(id, tenantId, fromStatus, STATUS_PARSING, versionOf(job))) {
                parsingVersion = versionOf(job) + 1;
                break;
            }
            job = baseMapper.selectByIdForTenant(id, tenantId);
        }
        if (parsingVersion < 0) {
            log.warn("状態を抽出中へ遷移できませんでした: id={}", id);
            return;
        }

        try {
            job = baseMapper.selectByIdForTenant(id, tenantId);
            if (job == null) return;
            assertAsyncJobLegalEntity(job, expectedLegalEntityId);
            // Excel・罫線のある PDF・Word は表の構造のまま解析できる実装があればそれを使い、無ければテキスト抽出して解析する
            java.util.Optional<ResumeParseService.DocumentParse> structured =
                    resumeParseService.parseDocument(job.getStoredFileName(), job.getFileExt());
            String text;
            ParsedResumeDto parsed;
            if (structured != null && structured.isPresent()) {
                text = structured.get().extractedText();
                parsed = structured.get().parsed();
            } else {
                text = documentTextExtractor.extract(job.getStoredFileName(), job.getFileExt());
                if (text == null || text.isBlank()) {
                    updateFailed(id, tenantId, "error.ingestion.textExtractionFailedFile",
                            parsingVersion);
                    return;
                }
                parsed = resumeParseService.parse(text);
            }
            clearNoteConfirmations(parsed);
            String parsedJson = objectMapper.writeValueAsString(parsed);
            String provider = resumeParseService.providerLabel() != null
                    ? resumeParseService.providerLabel() : aiConfig.getProvider();
            String model = resumeParseService.modelLabel() != null
                    ? resumeParseService.modelLabel() : aiConfig.getModel();
            int updated = baseMapper.saveParsedForTenant(id, tenantId, STATUS_REVIEW,
                    text, parsedJson, provider, model, parsingVersion);
            if (updated != 1) {
                throw BusinessException.of(409, "error.common.optimisticLock");
            }
            log.info("スキルシート解析完了: jobId={}", id);
        } catch (BusinessException e) {
            log.error("スキルシート解析失敗: jobId={}, msg={}", id, e.getMessage());
            // keyと安全な差し込み値だけを保存し、表示時に言語を解決する（#1235）。
            updateFailed(id, tenantId,
                    com.ses.common.exception.SafeErrorPolicy.persistedBusinessMessageKey(e),
                    parsingVersion);
        } catch (OutOfMemoryError e) {
            // 巨大・細工されたファイルでメモリを使い切っても「抽出中」のまま残さない（失敗の記録自体も失敗しうるので最善努力）
            log.error("スキルシート解析でメモリ不足になりました: jobId={}", id, e);
            updateFailed(id, tenantId, "error.ingestion.fileTooComplex", parsingVersion);
        } catch (Throwable e) {
            // StackOverflowError 等の Error も含め、「抽出中」のまま残さない。
            // 解析対象は外から届くファイルであり、想定外の Error でジョブが止まる経路を残さない。
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.error("スキルシート解析失敗（予期しないエラー）: jobId={}", id, e);
            updateFailed(id, tenantId, "error.ingestion.internalError", parsingVersion);
        }
    }

    @Override
    public void reparse(Long id) {
        ResumeIngestion job = getJobOrThrow(id);
        assertJobLegalEntity(job);
        if (STATUS_PARSING.equals(job.getStatus())) {
            // 解析スレッドが戻らず「抽出中」のまま止まったジョブの回復経路。
            // まだ解析中の可能性がある間は受け付けず、十分に時間がたったものだけを
            // version CAS で「失敗」に落としてから再解析する。CAS に負けた場合は
            // 状態が進んでいる（完了・却下・別の再解析）ため、重ねて開始しない。
            if (!isStaleParsing(job)
                    || !casStatus(id, requireTenant(), STATUS_PARSING, STATUS_FAILED, versionOf(job))) {
                throw BusinessException.of("error.resume.invalidStatus");
            }
            log.warn("長時間「抽出中」のままのジョブを再解析します: jobId={}, updatedAt={}", id, job.getUpdatedAt());
        } else if (!STATUS_REVIEW.equals(job.getStatus()) && !STATUS_FAILED.equals(job.getStatus())) {
            throw BusinessException.of("error.resume.invalidStatus");
        }
        ResumeIngestionService self = selfProvider == null ? null : selfProvider.getIfAvailable();
        if (self != null) {
            self.parseAsync(id, requireTenant(), job.getLegalEntityId(), SecurityUtils.currentUserId());
        }
    }

    /** 「抽出中」へ遷移してから十分に時間がたっているか。updated_at が無い行は安全側に倒して対象にしない。 */
    private static boolean isStaleParsing(ResumeIngestion job) {
        return job.getUpdatedAt() != null
                && !job.getUpdatedAt().isAfter(java.time.LocalDateTime.now().minus(STALE_PARSING_AFTER));
    }

    @Override
    public void saveReview(Long id, ReviewedResumeDto dto) {
        assertReviewNoteLength(dto == null ? null : dto.getReviewNote());
        ResumeIngestion job = getJobOrThrow(id);
        assertJobLegalEntity(job);
        // 解析に失敗した行も、原本を見ながら手入力して一時保存できる（#1188）。
        if (!STATUS_REVIEW.equals(job.getStatus()) && !STATUS_FAILED.equals(job.getStatus())) {
            throw BusinessException.of("error.resume.invalidStatus");
        }
        if (dto == null) {
            throw BusinessException.of("error.engineer.nameRequired");
        }
        // 画面が開いた時の version を条件にする（#1694）。直前に読んだサーバの版を
        // 使うと古い画面を検知できず、先の人の修正を丸ごと消してしまう。
        if (dto.getVersion() == null) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        try {
            mergeStoredNotesAndWarnings(job, dto);
            String parsedJson = objectMapper.writeValueAsString(dto);
            if (baseMapper.saveReviewForTenant(id, requireTenant(), parsedJson, dto.getReviewNote(), dto.getVersion()) != 1) {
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
    public Long confirm(Long id, ReviewedResumeDto dto) {
        assertReviewNoteLength(dto == null ? null : dto.getReviewNote());
        String tenantId = requireTenant();
        ResumeIngestion job = getJobOrThrow(id);
        assertJobLegalEntity(job);
        if (job.getConvertedEngineerId() != null) {
            throw BusinessException.of(409, "error.resume.alreadyConfirmed");
        }
        // 解析に失敗した行も、手入力した内容で確定できる（#1188）。
        if (!STATUS_REVIEW.equals(job.getStatus()) && !STATUS_FAILED.equals(job.getStatus())) {
            throw BusinessException.of("error.resume.invalidStatus");
        }
        if (job.getCandidateId() != null && (candidateOwnershipResolver == null
                || candidateOwnershipResolver.select(tenantId, job.getCandidateId()) == null)) {
            throw BusinessException.of(404, "error.candidate.notFound");
        }

        ReviewedResumeDto.EngineerPart ep = dto == null ? null : dto.getEngineer();
        if (ep == null || ep.getFullName() == null || ep.getFullName().isBlank()) {
            throw BusinessException.of("error.engineer.nameRequired");
        }
        // 古い画面からの確定で先の人の一時保存を消さない（#1694）。
        if (dto.getVersion() == null || !dto.getVersion().equals(versionOf(job))) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        if (ep.getEmploymentType() == null || ep.getEmploymentType().isBlank()) {
            // 雇用形態はスキルシートに書かれないことが多い。既定値で入れず、確認者に選んでもらう
            throw BusinessException.of("error.resume.employmentTypeRequired");
        }
        assertReviewedLengths(dto);
        assertReviewedNumbers(dto);
        if (ep.getBirthDate() != null && ep.getBirthDate().isAfter(java.time.LocalDate.now())) {
            throw BusinessException.of(400, "error.engineer.validation.birthDateFuture");
        }
        assertReviewedEnumValues(dto);
        assertNotesConfirmed(job, dto);
        if (dto.getCareers() != null) {
            for (ReviewedResumeDto.CareerPart cp : dto.getCareers()) {
                if (cp == null) {
                    continue;
                }
                if (cp.getPeriodTo() != null && cp.getPeriodFrom() != null
                        && cp.getPeriodTo().isBefore(cp.getPeriodFrom())) {
                    // 黙って捨てると経歴が消えるため、直してもらう
                    throw BusinessException.of("error.resume.careerPeriodInvalid");
                }
            }
        }
        Engineer engineer = new Engineer();
        engineer.setTenantId(tenantId);
        engineer.setVersion(0);
        engineer.setFullName(ep.getFullName());
        engineer.setFullNameKana(ep.getFullNameKana());
        engineer.setInitialName(ep.getInitialName());
        engineer.setGender(blankToNull(ep.getGender()));
        engineer.setBirthDate(ep.getBirthDate());
        engineer.setNationality(ep.getNationality());
        engineer.setNearestStation(ep.getNearestStation());
        engineer.setPrefecture(ep.getPrefecture());
        engineer.setRailwayCompany(ep.getRailwayCompany());
        engineer.setEmploymentType(ep.getEmploymentType());
        engineer.setStatus("Bench");
        engineer.setExpectedUnitPrice(ep.getExpectedUnitPrice());
        engineer.setAvailableDate(ep.getAvailableDate());
        engineer.setExperienceYears(ep.getExperienceYears());
        engineer.setJapaneseLevel(ep.getJapaneseLevel());
        engineer.setResumeSummary(ep.getResumeSummary());
        engineer.setLegalEntityId(job.getLegalEntityId());
        com.ses.common.util.EntityProtectUtil.protectForCreate(engineer);
        engineerService.save(engineer);
        Long engineerId = engineer.getId();

        List<com.ses.service.SkillTagResolver.ResolvedSkill> resolvedSkills = new ArrayList<>();
        if (dto.getSkills() != null && !dto.getSkills().isEmpty()) {
            List<SkillReplaceRequest.SkillItem> items = new ArrayList<>();
            for (ReviewedResumeDto.SkillPart sp : dto.getSkills()) {
                if (sp == null || sp.getName() == null || sp.getName().isBlank()) {
                    continue;
                }
                com.ses.service.SkillTagResolver.ResolvedSkill resolved =
                        skillTagResolver.resolveOrCreateDetailed(sp.getName());
                resolvedSkills.add(resolved);
                SkillReplaceRequest.SkillItem item = new SkillReplaceRequest.SkillItem();
                item.setSkillId(resolved.skillId());
                item.setProficiency(blankToNull(sp.getProficiency()));
                item.setExperienceYears(sp.getExperienceYears());
                items.add(item);
            }
            if (!items.isEmpty()) {
                SkillReplaceRequest skillRequest = new SkillReplaceRequest();
                skillRequest.setExpectedVersion(0);
                skillRequest.setReason("スキルシート取込確定");
                skillRequest.setSkills(items);
                engineerSkillService.replaceSkills(engineerId, skillRequest);
            }
        }

        if (dto.getCareers() != null) {
            for (ReviewedResumeDto.CareerPart cp : dto.getCareers()) {
                if (cp == null) {
                    continue;
                }
                EngineerCareer career = new EngineerCareer();
                career.setEngineerId(engineerId);
                career.setPeriodFrom(cp.getPeriodFrom());
                career.setPeriodTo(cp.getPeriodTo());
                career.setProjectName(cp.getProjectName());
                career.setClientIndustry(cp.getClientIndustry());
                career.setRole(cp.getRole());
                career.setTechStack(cp.getTechStack());
                career.setDescription(cp.getDescription());
                career.setTeamSize(cp.getTeamSize());
                // 担当工程は構造化列へ（#830）。確認画面で工程欄が空でも、説明文の
                // 【担当工程】行（旧解析結果・AI解析分）から拾える場合は拾う。
                String phases = com.ses.dto.skillsheet.CareerPhases.normalize(cp.getPhases());
                if (phases == null && cp.getDescription() != null
                        && cp.getDescription().startsWith("【担当工程】")) {
                    int nl = cp.getDescription().indexOf('\n');
                    phases = com.ses.dto.skillsheet.CareerPhases.normalize(nl >= 0
                            ? cp.getDescription().substring("【担当工程】".length(), nl)
                            : cp.getDescription().substring("【担当工程】".length()));
                }
                career.setPhases(phases);
                career.setOs(blankToNull(cp.getOs()));
                career.setDb(blankToNull(cp.getDb()));
                career.setFramework(blankToNull(cp.getFramework()));
                engineerCareerService.save(career);
            }
        }

        // 確定時の寄せ（確認者が書き直した名前の分）は、ログだけでなくレビューメモに残して見えるようにする
        String reviewNote = com.ses.service.SkillTagResolver.appendMergeNote(dto.getReviewNote(), resolvedSkills, 500);
        if (baseMapper.confirmForTenant(id, tenantId, engineerId, reviewNote, dto.getVersion()) != 1) {
            throw BusinessException.of(409, "error.resume.alreadyConfirmed");
        }
        if (job.getCandidateId() != null) {
            // candidate link failure is part of the same transaction; never report a partial confirmation.
            Candidate candidate = candidateService.getForCurrentTenant(job.getCandidateId());
            if (candidate == null || candidate.getVersion() == null) {
                throw BusinessException.of(404, "error.candidate.notFound");
            }
            candidateService.linkConvertedEngineer(job.getCandidateId(), engineerId, candidate.getVersion());
        }
        return engineerId;
    }

    @Override
    public void reject(Long id, String reason) {
        ResumeIngestion job = getJobOrThrow(id);
        assertJobLegalEntity(job);
        if (baseMapper.rejectForTenant(id, requireTenant(), reason, versionOf(job)) != 1) {
            throw BusinessException.of(409, "error.resume.invalidStatus");
        }
        log.info("スキルシート取込を却下しました: id={}", id);
    }

    /**
     * 推定・補正した値（注記が INFERRED / CORRECTED）は、確認者が確認済みにしたものだけ確定できる。
     * 読み取りを誤った値が確認されないまま要員に入るのを防ぐ。
     *
     * <p>提出された dto の注記だけを見ると、注記を送らないクライアント（古い画面の JS や API の直接呼び出し）で
     * 確認を飛ばせる。そのため、サーバに保存済みの解析結果（中間保存後はその内容）の注記とも照合する。
     * 保存済みの注記は、対応する確認済み注記が提出されているか、その項目の値が保存時から書き換えられている
     * （確認者が見て直した）か、対応するスキル・経歴の行自体が消えているときにだけ満たされたものとする。
     * 値がそのままで注記だけが落ちている提出は拒否する。</p>
     */
    private void assertNotesConfirmed(ResumeIngestion job, ReviewedResumeDto dto) {
        assertSubmittedNotesConfirmed(dto);
        if (STATUS_FAILED.equals(job.getStatus()) && storedParsedTree(job) == null) {
            // 解析に失敗して保存済みの解析結果が無い行は、全て手入力のため
            // 照合する注記が無い（#1188）。提出側の注記確認は上で済んでいる。
            return;
        }
        JsonNode stored = requireStoredParsedTree(job);
        JsonNode submitted = dto == null ? null : objectMapper.valueToTree(dto);
        if (submitted == null) {
            throw BusinessException.of("error.resume.parsedDataUnreadable");
        }
        for (OwnerMatch match : matchOwners(stored, submitted, dto, true)) {
            for (JsonNode note : notesOf(match.stored())) {
                if (!needsConfirmation(note) || Boolean.TRUE.equals(booleanOrNull(note.get("confirmed")))) {
                    continue;
                }
                boolean confirmed = match.submittedNotes() != null && match.submittedNotes().stream()
                        .anyMatch(n -> sameNote(note, n) && Boolean.TRUE.equals(n.getConfirmed()));
                boolean valueChanged = !jsonEquals(match.stored().get(textOrNull(note.get("field"))),
                        match.submitted().get(textOrNull(note.get("field"))));
                if (!confirmed && !valueChanged) {
                    throw BusinessException.of("error.resume.unconfirmedFields");
                }
            }
        }
    }

    private static void assertSubmittedNotesConfirmed(ReviewedResumeDto dto) {
        List<List<ParsedResumeDto.FieldNote>> all = new ArrayList<>();
        if (dto.getEngineer() != null) {
            all.add(dto.getEngineer().getNotes());
        }
        if (dto.getSkills() != null) {
            dto.getSkills().forEach(s -> all.add(s == null ? null : s.getNotes()));
        }
        if (dto.getCareers() != null) {
            dto.getCareers().forEach(c -> all.add(c == null ? null : c.getNotes()));
        }
        for (List<ParsedResumeDto.FieldNote> notes : all) {
            if (notes == null) {
                continue;
            }
            for (ParsedResumeDto.FieldNote n : notes) {
                if (n != null && n.needsConfirmation() && !Boolean.TRUE.equals(n.getConfirmed())) {
                    throw BusinessException.of("error.resume.unconfirmedFields");
                }
            }
        }
    }


    /**
     * 保存済みの解析結果を必ず読める形で返す。空・破損・オブジェクトでない場合は拒否する。
     * 要確認のジョブには解析結果が保存されているはずで、読めないまま確定や中間保存を通すと
     * 注記の照合自体が無効になるため、再解析を促して止める。
     */
    private JsonNode requireStoredParsedTree(ResumeIngestion job) {
        JsonNode stored = storedParsedTree(job);
        if (stored == null || !stored.isObject()) {
            log.warn("保存済みの解析結果が空か壊れているため処理を止めました: jobId={}",
                    job == null ? null : job.getId());
            throw BusinessException.of("error.resume.parsedDataUnreadable");
        }
        return stored;
    }

    /** 保存済みの解析結果（解析直後は ParsedResumeDto、中間保存後は ReviewedResumeDto の JSON）。読めなければ null。 */
    private JsonNode storedParsedTree(ResumeIngestion job) {
        String json = job == null ? null : job.getParsedJson();
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readTree(json);
        } catch (Exception e) {
            log.warn("保存済みの解析結果を読めませんでした: jobId={}", job.getId());
            return null;
        }
    }

    /**
     * 中間保存で、解析時の警告と注記を落とさない。クライアントが送らなかった警告は保存済みから引き継ぎ、
     * 送られなかった注記は対応する行に付け直す（行を消した場合は付け直さない）。
     * これが無いと、中間保存を挟むだけで警告が見えなくなり、確定時の注記照合もすり抜けられる。
     */
    private void mergeStoredNotesAndWarnings(ResumeIngestion job, ReviewedResumeDto dto) {
        if (STATUS_FAILED.equals(job.getStatus()) && storedParsedTree(job) == null) {
            // 解析失敗で保存済みの解析結果が無い行の手入力一時保存（#1188）。
            // 引き継ぐ警告・注記が無いため、そのまま保存する。
            return;
        }
        // 保存済みの解析結果が読めないまま中間保存で上書きすると、注記も警告も無い内容に
        // 洗い替えられて確定時の照合をすり抜けられるため、ここでも拒否して再解析を促す
        JsonNode stored = requireStoredParsedTree(job);
        if (dto == null) {
            return;
        }
        List<String> warnings = new ArrayList<>();
        for (JsonNode w : stored.path("warnings")) {
            if (w.isTextual() && !warnings.contains(w.asText())) {
                warnings.add(w.asText());
            }
        }
        if (dto.getWarnings() != null) {
            for (String w : dto.getWarnings()) {
                if (w != null && !warnings.contains(w)) {
                    warnings.add(w);
                }
            }
        }
        if (!warnings.isEmpty()) {
            dto.setWarnings(warnings);
        }
        JsonNode submitted = objectMapper.valueToTree(dto);
        if (submitted == null) {
            return;
        }
        for (OwnerMatch match : matchOwners(stored, submitted, dto, false)) {
            List<ParsedResumeDto.FieldNote> notes = match.submittedNotes() == null
                    ? new ArrayList<>() : new ArrayList<>(match.submittedNotes());
            boolean changed = false;
            for (JsonNode note : notesOf(match.stored())) {
                ParsedResumeDto.FieldNote matchedSubmitted = notes.stream()
                        .filter(n -> sameNote(note, n))
                        .findFirst()
                        .orElse(null);
                if (matchedSubmitted == null) {
                    notes.add(toFieldNote(note));
                    changed = true;
                } else {
                    Boolean storedRequired = booleanOrNull(note.get("requiresConfirmation"));
                    if (!java.util.Objects.equals(matchedSubmitted.getRequiresConfirmation(), storedRequired)) {
                        matchedSubmitted.setRequiresConfirmation(storedRequired);
                        changed = true;
                    }
                }
            }
            if (changed) {
                match.setNotes().accept(notes);
            }
        }
    }

    /** 解析結果の注記は、解析側（AI 含む）が確認済みにできないよう、保存前に確認フラグを落とす。 */
    private static void clearNoteConfirmations(ParsedResumeDto parsed) {
        if (parsed == null) {
            return;
        }
        List<List<ParsedResumeDto.FieldNote>> all = new ArrayList<>();
        if (parsed.getEngineer() != null) {
            all.add(parsed.getEngineer().getNotes());
        }
        if (parsed.getSkills() != null) {
            parsed.getSkills().forEach(s -> all.add(s == null ? null : s.getNotes()));
        }
        if (parsed.getCareers() != null) {
            parsed.getCareers().forEach(c -> all.add(c == null ? null : c.getNotes()));
        }
        for (List<ParsedResumeDto.FieldNote> notes : all) {
            if (notes != null) {
                notes.forEach(n -> {
                    if (n != null) {
                        n.setConfirmed(null);
                    }
                });
            }
        }
    }

    /** 保存済みと提出された、注記を持つ単位（基本情報・スキル 1 件・経歴 1 件）の対応。 */
    private record OwnerMatch(JsonNode stored, JsonNode submitted,
                              List<ParsedResumeDto.FieldNote> submittedNotes,
                              Consumer<List<ParsedResumeDto.FieldNote>> setNotes) {
    }

    /**
     * 保存済みの基本情報・スキル・経歴を、提出されたものに対応付ける。
     * スキルは名前、経歴は期間と案件名で対応付ける。対応が付かない保存済みの行は、
     * 確認者が消したものとして扱う。
     *
     * @param positionalFallback 対応が付かなかった保存済みの行を、余った提出行と並び順で対応付けるか。
     *                           確定時の照合では、名前・期間を書き換えたうえに行数を変えて注記を
     *                           落とす提出を、行の削除と区別するため使う。余った提出行が無い分
     *                           （純粋な削除）だけ対応付けず、消した行として扱う。
     *                           中間保存では使わない。行を消して別の行を足しただけの保存で、
     *                           消した行の注記が名前も期間も違う行に付け直されてしまうため。
     */
    private static List<OwnerMatch> matchOwners(JsonNode stored, JsonNode submitted, ReviewedResumeDto dto,
                                                boolean positionalFallback) {
        List<OwnerMatch> matches = new ArrayList<>();
        if (dto.getEngineer() != null && stored.hasNonNull("engineer") && submitted.hasNonNull("engineer")) {
            matches.add(new OwnerMatch(stored.get("engineer"), submitted.get("engineer"),
                    dto.getEngineer().getNotes(), dto.getEngineer()::setNotes));
        }
        List<JsonNode> storedSkills = arrayOf(stored.get("skills"));
        List<JsonNode> submittedSkills = arrayOf(submitted.get("skills"));
        if (dto.getSkills() != null) {
            Set<Integer> used = new HashSet<>();
            List<Integer> unmatchedStored = new ArrayList<>();
            for (int i = 0; i < storedSkills.size(); i++) {
                int j = findUnused(storedSkills.get(i), submittedSkills, used, "name");
                if (j >= 0 && j < dto.getSkills().size() && dto.getSkills().get(j) != null) {
                    used.add(j);
                    ReviewedResumeDto.SkillPart part = dto.getSkills().get(j);
                    matches.add(new OwnerMatch(storedSkills.get(i), submittedSkills.get(j),
                            part.getNotes(), part::setNotes));
                } else {
                    unmatchedStored.add(i);
                }
            }
            if (positionalFallback) {
                pairUnmatched(unmatchedStored, submittedSkills, used, dto.getSkills().size(),
                        (i, j) -> {
                            ReviewedResumeDto.SkillPart part = dto.getSkills().get(j);
                            return part == null ? null : new OwnerMatch(storedSkills.get(i),
                                    submittedSkills.get(j), part.getNotes(), part::setNotes);
                        }, matches);
            }
        }
        List<JsonNode> storedCareers = arrayOf(stored.get("careers"));
        List<JsonNode> submittedCareers = arrayOf(submitted.get("careers"));
        if (dto.getCareers() != null) {
            Set<Integer> used = new HashSet<>();
            List<Integer> unmatchedStored = new ArrayList<>();
            for (int i = 0; i < storedCareers.size(); i++) {
                int j = findCareer(storedCareers.get(i), submittedCareers, used);
                if (j >= 0 && j < dto.getCareers().size() && dto.getCareers().get(j) != null) {
                    used.add(j);
                    ReviewedResumeDto.CareerPart part = dto.getCareers().get(j);
                    matches.add(new OwnerMatch(storedCareers.get(i), submittedCareers.get(j),
                            part.getNotes(), part::setNotes));
                } else {
                    unmatchedStored.add(i);
                }
            }
            if (positionalFallback) {
                pairUnmatched(unmatchedStored, submittedCareers, used, dto.getCareers().size(),
                        (i, j) -> {
                            ReviewedResumeDto.CareerPart part = dto.getCareers().get(j);
                            return part == null ? null : new OwnerMatch(storedCareers.get(i),
                                    submittedCareers.get(j), part.getNotes(), part::setNotes);
                        }, matches);
            }
        }
        return matches;
    }

    /**
     * 対応が付かなかった保存済みの行を、余った提出行と並び順に対応付ける（確定時の照合用）。
     * 件数が同じ場合だけでなく、行を足して件数を変えた場合も、書き換えた行の注記が
     * 「消えた行」として素通りしないようにする。余った提出行が無い保存済みの行は
     * 確認者が消したものとして対応付けない。
     */
    private static void pairUnmatched(List<Integer> unmatchedStored, List<JsonNode> submitted,
                                      Set<Integer> used, int submittedSize,
                                      java.util.function.BiFunction<Integer, Integer, OwnerMatch> factory,
                                      List<OwnerMatch> matches) {
        List<Integer> spare = new ArrayList<>();
        for (int j = 0; j < submitted.size() && j < submittedSize; j++) {
            if (!used.contains(j)) {
                spare.add(j);
            }
        }
        int pairs = Math.min(unmatchedStored.size(), spare.size());
        for (int k = 0; k < pairs; k++) {
            OwnerMatch match = factory.apply(unmatchedStored.get(k), spare.get(k));
            if (match != null) {
                matches.add(match);
            }
        }
    }

    private static int findUnused(JsonNode stored, List<JsonNode> submitted, Set<Integer> used, String keyField) {
        String key = textOrNull(stored.get(keyField));
        if (key == null) {
            return -1;
        }
        for (int j = 0; j < submitted.size(); j++) {
            if (!used.contains(j) && key.equals(textOrNull(submitted.get(j).get(keyField)))) {
                return j;
            }
        }
        return -1;
    }

    private static int findCareer(JsonNode stored, List<JsonNode> submitted, Set<Integer> used) {
        int best = -1;
        int bestScore = 1;
        for (int j = 0; j < submitted.size(); j++) {
            if (used.contains(j)) {
                continue;
            }
            JsonNode candidate = submitted.get(j);
            int score = 0;
            if (sameText(stored, candidate, "periodFrom")) {
                score += 2;
            }
            if (sameText(stored, candidate, "projectName")) {
                score += 2;
            }
            if (sameText(stored, candidate, "periodTo")) {
                score += 1;
            }
            if (score > bestScore) {
                bestScore = score;
                best = j;
            }
        }
        return best;
    }

    private static boolean sameText(JsonNode a, JsonNode b, String field) {
        String av = textOrNull(a.get(field));
        return av != null && av.equals(textOrNull(b.get(field)));
    }

    private static List<JsonNode> arrayOf(JsonNode node) {
        List<JsonNode> result = new ArrayList<>();
        if (node != null && node.isArray()) {
            node.forEach(result::add);
        }
        return result;
    }

    private static List<JsonNode> notesOf(JsonNode owner) {
        return owner == null ? List.of() : arrayOf(owner.get("notes"));
    }

    private static boolean needsConfirmation(JsonNode note) {
        String status = textOrNull(note.get("status"));
        if (!ParsedResumeDto.FieldNote.INFERRED.equals(status)
                && !ParsedResumeDto.FieldNote.CORRECTED.equals(status)) {
            return false;
        }
        Boolean req = booleanOrNull(note.get("requiresConfirmation"));
        return req == null || Boolean.TRUE.equals(req);
    }

    /** 同じ注記か（項目・種別・原文・場所で見る。説明文の違いでは別物にしない）。 */
    private static boolean sameNote(JsonNode stored, ParsedResumeDto.FieldNote submitted) {
        return submitted != null
                && java.util.Objects.equals(textOrNull(stored.get("field")), submitted.getField())
                && java.util.Objects.equals(textOrNull(stored.get("status")), submitted.getStatus())
                && java.util.Objects.equals(textOrNull(stored.get("raw")), submitted.getRaw())
                && java.util.Objects.equals(textOrNull(stored.get("source")), submitted.getSource());
    }

    private static ParsedResumeDto.FieldNote toFieldNote(JsonNode note) {
        ParsedResumeDto.FieldNote result = new ParsedResumeDto.FieldNote(
                textOrNull(note.get("field")), textOrNull(note.get("status")),
                textOrNull(note.get("raw")), textOrNull(note.get("source")),
                textOrNull(note.get("message")));
        result.setConfirmed(booleanOrNull(note.get("confirmed")));
        result.setRequiresConfirmation(booleanOrNull(note.get("requiresConfirmation")));
        return result;
    }

    private static String textOrNull(JsonNode node) {
        return node == null || node.isNull() ? null : node.asText();
    }

    private static Boolean booleanOrNull(JsonNode node) {
        return node == null || !node.isBoolean() ? null : node.asBoolean();
    }

    private static boolean jsonEquals(JsonNode a, JsonNode b) {
        boolean aEmpty = a == null || a.isNull();
        boolean bEmpty = b == null || b.isNull();
        if (aEmpty || bEmpty) {
            return aEmpty == bEmpty;
        }
        if (a.isNumber() && b.isNumber()) {
            return a.decimalValue().compareTo(b.decimalValue()) == 0;
        }
        return a.equals(b);
    }

    /**
     * 確定で登録する要員・スキル・経歴の文字数を、t_engineer / m_skill / t_engineer_career の列長に合わせて検査する。
     * 列長を超えたまま INSERT すると MySQL の桁あふれで 500 になるため、項目が分かる 400 で止める（#546）。
     */
    private static void assertReviewedLengths(ReviewedResumeDto dto) {
        ReviewedResumeDto.EngineerPart ep = dto.getEngineer();
        assertMaxLength(ep.getFullName(), 100, "error.engineer.validation.nameTooLong");
        assertMaxLength(ep.getFullNameKana(), 100, "error.engineer.validation.nameKanaTooLong");
        assertMaxLength(ep.getInitialName(), 10, "error.engineer.validation.initialNameTooLong");
        assertMaxLength(ep.getNationality(), 50, "error.resume.validation.nationalityTooLong");
        assertMaxLength(ep.getNearestStation(), 100, "error.engineer.validation.nearestStationTooLong");
        assertMaxLength(ep.getPrefecture(), 50, "error.engineer.validation.prefectureTooLong");
        assertMaxLength(ep.getRailwayCompany(), 150, "error.engineer.validation.railwayCompanyTooLong");
        assertMaxLength(ep.getJapaneseLevel(), 20, "error.resume.validation.japaneseLevelTooLong");
        assertMaxLength(ep.getResumeSummary(), TEXT_MAX_LENGTH,
                "error.resume.validation.resumeSummaryTooLong");
        if (dto.getSkills() != null) {
            for (ReviewedResumeDto.SkillPart sp : dto.getSkills()) {
                if (sp != null) {
                    assertMaxLength(sp.getName(), 100, "error.resume.validation.skillNameTooLong");
                }
            }
        }
        if (dto.getCareers() != null) {
            for (ReviewedResumeDto.CareerPart cp : dto.getCareers()) {
                if (cp == null) {
                    continue;
                }
                assertMaxLength(cp.getProjectName(), 200, "error.resume.validation.careerProjectNameTooLong");
                assertMaxLength(cp.getClientIndustry(), 100, "error.resume.validation.careerIndustryTooLong");
                assertMaxLength(cp.getRole(), 100, "error.resume.validation.careerRoleTooLong");
                assertMaxLength(cp.getTechStack(), 500, "error.resume.validation.careerTechStackTooLong");
                assertMaxLength(cp.getDescription(), TEXT_MAX_LENGTH,
                        "error.resume.validation.careerDescriptionTooLong");
                assertMaxLength(cp.getPhases(), 200, "skillSheet.validation.phasesTooLong");
                assertMaxLength(cp.getOs(), 200, "skillSheet.validation.environmentTooLong");
                assertMaxLength(cp.getDb(), 200, "skillSheet.validation.environmentTooLong");
                assertMaxLength(cp.getFramework(), 200, "skillSheet.validation.environmentTooLong");
            }
        }
    }

    /**
     * 性別・雇用形態・習熟度を確定先の ENUM（V1）に照らして検査する。
     * 選択肢外の自由文をそのまま保存すると MySQL の ENUM 例外で 500 になるため、
     * 項目別の入力エラー（400）にする。空欄は未設定として扱う（性別・習熟度は
     * NULL 保存、雇用形態は必須検査で別途止める）。スキルは名前が空で保存対象に
     * ならない行を検査しない（後段の保存条件と揃える）。
     */
    private static void assertReviewedEnumValues(ReviewedResumeDto dto) {
        ReviewedResumeDto.EngineerPart ep = dto.getEngineer();
        assertEnumValue(ep.getGender(), GENDERS, "error.resume.validation.genderInvalid");
        assertEnumValue(ep.getEmploymentType(), EMPLOYMENT_TYPES,
                "error.resume.validation.employmentTypeInvalid");
        if (dto.getSkills() != null) {
            for (ReviewedResumeDto.SkillPart sp : dto.getSkills()) {
                if (sp != null && sp.getName() != null && !sp.getName().isBlank()) {
                    assertEnumValue(sp.getProficiency(), PROFICIENCIES,
                            "error.resume.validation.proficiencyInvalid");
                }
            }
        }
    }

    private static void assertEnumValue(String value, Set<String> allowed, String messageKey) {
        if (value != null && !value.isBlank() && !allowed.contains(value)) {
            throw BusinessException.of(400, messageKey);
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    /**
     * 経験年数・希望単価・スキルの経験年数は 0 以上だけを受け付ける（#547）。
     * 経歴の人数は経歴APIの {@code @Min(1)}（#511）・変更申請と揃えて 1 以上とし、
     * 未入力（null）は従来どおりそのまま保存する。
     * 希望単価は t_engineer.expected_unit_price（DECIMAL(10,0)）に収まる整数であることも確かめる。
     */
    private static void assertReviewedNumbers(ReviewedResumeDto dto) {
        ReviewedResumeDto.EngineerPart ep = dto.getEngineer();
        if (ep.getExperienceYears() != null && ep.getExperienceYears() < 0) {
            throw BusinessException.of("error.resume.validation.experienceYearsNegative");
        }
        java.math.BigDecimal price = ep.getExpectedUnitPrice();
        if (price != null) {
            if (price.signum() < 0) {
                throw BusinessException.of("error.engineer.validation.expectedUnitPriceNegative");
            }
            java.math.BigDecimal integral = price.stripTrailingZeros();
            if (integral.scale() > 0 || integral.precision() - integral.scale() > 10) {
                throw BusinessException.of("error.engineer.validation.expectedUnitPriceDigits");
            }
        }
        if (dto.getSkills() != null) {
            for (ReviewedResumeDto.SkillPart sp : dto.getSkills()) {
                if (sp != null && sp.getExperienceYears() != null && sp.getExperienceYears() < 0) {
                    throw BusinessException.of("error.resume.validation.skillExperienceYearsNegative");
                }
            }
        }
        if (dto.getCareers() != null) {
            for (ReviewedResumeDto.CareerPart cp : dto.getCareers()) {
                if (cp != null && cp.getTeamSize() != null && cp.getTeamSize() < 1) {
                    throw BusinessException.of("error.resume.validation.careerTeamSizeNegative");
                }
            }
        }
    }

    private static void assertMaxLength(String value, int max, String messageKey) {
        // 列長（VARCHAR(n)）は文字数で数えるため、サロゲートペアも1文字として数える
        if (value != null && value.codePointCount(0, value.length()) > max) {
            throw BusinessException.of(messageKey);
        }
    }

    /** レビューメモは確定時に技能名の寄せを追記する分を空けるため、入力時点で上限を明示して止める。 */
    private static void assertReviewNoteLength(String reviewNote) {
        if (reviewNote != null && reviewNote.length() > com.ses.service.SkillTagResolver.REVIEW_NOTE_MAX_LENGTH) {
            throw BusinessException.of("error.ingestion.reviewNoteTooLong");
        }
    }

    private ResumeIngestion getJobOrThrow(Long id) {
        ResumeIngestion job = baseMapper.selectByIdForTenant(id, requireTenant());
        if (job == null) {
            throw BusinessException.of(404, "error.resume.notFound");
        }
        return job;
    }

    private void requireLegalEntityContext() {
        if (legalEntityContextService == null) {
            throw BusinessException.of(503, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
    }

    private void assertJobLegalEntity(ResumeIngestion job) {
        requireLegalEntityContext();
        if (job == null || job.getLegalEntityId() == null) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        legalEntityContextService.assertCurrent(job.getLegalEntityId());
    }

    /** 非同期ワーカーはHTTP認証コンテキストを持たないため、ジョブに刻印済みの法人IDと期待値のみを検証する。 */
    private void assertAsyncJobLegalEntity(ResumeIngestion job, Long expectedLegalEntityId) {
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

    private boolean casStatus(Long id, String tenantId, String fromStatus, String toStatus, Integer expectedVersion) {
        return baseMapper.casStatusForTenant(id, tenantId, fromStatus, toStatus, expectedVersion) == 1;
    }

    /**
     * 解析失敗を記録する。version は「抽出中」へ遷移したときのもので、状態が進んでいれば何もしない。
     * 記録自体が失敗しても（DB 障害・メモリ不足の直後等）例外を外へ出さない。
     * その場合はジョブが「抽出中」のまま残るが、一定時間後に再解析で回復できる。
     */
    private void updateFailed(Long id, String tenantId, String message, int parsingVersion) {
        try {
            baseMapper.updateFailedForTenant(id, tenantId,
                    message != null && message.length() > 500 ? message.substring(0, 500) : message,
                    parsingVersion);
        } catch (Throwable failure) {
            log.error("解析失敗の記録にも失敗しました: jobId={}", id, failure);
        }
    }

    private String requireTenant() {
        return AccountingTenantContextHolder.requireTenantContext();
    }

    private int versionOf(ResumeIngestion job) {
        return job.getVersion() == null ? 0 : job.getVersion();
    }

    private String extensionOf(String storedName) {
        int dot = storedName == null ? -1 : storedName.lastIndexOf('.');
        return dot < 0 ? "" : storedName.substring(dot + 1);
    }

    /** 文書台帳登録に失敗した場合も保存実体を孤児化させない。元の例外を優先して返す。 */
    private void deleteStoredFileQuietly(StoredFile stored) {
        if (stored == null || stored.getStoredName() == null) {
            return;
        }
        try {
            fileStorageService.delete(stored.getStoredName());
        } catch (RuntimeException cleanupFailure) {
            log.error("スキルシート保存実体の補償削除に失敗しました: fileName={}",
                    stored.getStoredName(), cleanupFailure);
        }
    }
}
