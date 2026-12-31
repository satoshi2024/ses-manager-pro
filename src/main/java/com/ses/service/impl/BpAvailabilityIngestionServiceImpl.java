package com.ses.service.impl;

import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.audit.ExecutionActorContext;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.config.AiConfig;
import com.ses.common.enums.FileKind;
import com.ses.dto.file.StoredFile;
import com.ses.dto.bpavailability.ParsedBpAvailabilityDto;
import com.ses.dto.bpavailability.ReviewedBpAvailabilityDto;
import com.ses.entity.BpAvailability;
import com.ses.entity.BpAvailabilityIngestion;
import com.ses.mapper.BpAvailabilityIngestionMapper;
import com.ses.service.DocumentTextExtractor;
import com.ses.service.FileStorageService;
import com.ses.service.BpAvailabilityIngestionService;
import com.ses.service.BpAvailabilityService;
import com.ses.service.skillsheet.BpAvailabilityParseService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDate;

@Slf4j
@Service
@RequiredArgsConstructor
public class BpAvailabilityIngestionServiceImpl
        extends ServiceImpl<BpAvailabilityIngestionMapper, BpAvailabilityIngestion>
        implements BpAvailabilityIngestionService {

    private static final String STATUS_PENDING  = "取込待ち";
    private static final String STATUS_PARSING  = "抽出中";
    private static final String STATUS_REVIEW   = "要確認";
    private static final String STATUS_DONE     = "確定済";
    private static final String STATUS_REJECTED = "却下";
    private static final String STATUS_FAILED   = "失敗";

    /** 複数名メールを人数分の候補に分ける上限（AI 解析の回数が際限なく増えるのを防ぐ）。 */
    private static final int MAX_SPLIT_PERSONS = 20;

    /**
     * 重複確認とジョブ作成を直列化する錠（#1447）。一意制約は既に二重登録された
     * 既存データがある環境で migration が失敗するため付けず、単一プロセス前提
     * （capacity 規約）で確認→作成の競合を塞ぐ。複数インスタンス間の同時取込は残留。
     */
    private static final Object DUPLICATE_LOCK = new Object();

    private final FileStorageService fileStorageService;
    private final DocumentTextExtractor documentTextExtractor;
    private final BpAvailabilityParseService parseService;
    private final BpAvailabilityService bpAvailabilityService;
    private final AiConfig aiConfig;
    private final ObjectMapper objectMapper;
    private final ObjectProvider<BpAvailabilityIngestionService> selfProvider;
    private final com.ses.mapper.BpCompanyMapper bpCompanyMapper;
    private final org.springframework.context.MessageSource messageSource;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.LegalEntityContextService legalEntityContextService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.DataScopeService dataScopeService;

    /** 継承した汎用saveも、取込jobを現在のsecurity contextへ束縛する。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean save(BpAvailabilityIngestion entity) {
        if (entity == null || legalEntityContextService == null) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        Long currentLegalEntityId = legalEntityContextService.requireCurrentLegalEntityId();
        if (entity.getLegalEntityId() != null) {
            legalEntityContextService.assertSame(currentLegalEntityId, entity.getLegalEntityId());
        }
        entity.setLegalEntityId(currentLegalEntityId);
        if (entity.getVersion() == null) {
            entity.setVersion(0);
        }
        return super.save(entity);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean updateById(BpAvailabilityIngestion entity) {
        if (entity == null || entity.getId() == null || legalEntityContextService == null) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        BpAvailabilityIngestion current = super.getById(entity.getId());
        assertJobLegalEntity(current);
        if (entity.getLegalEntityId() != null) {
            legalEntityContextService.assertSame(current.getLegalEntityId(), entity.getLegalEntityId());
        }
        entity.setLegalEntityId(current.getLegalEntityId());
        if (entity.getVersion() == null) {
            entity.setVersion(current.getVersion() == null ? 0 : current.getVersion());
        }
        return super.updateById(entity);
    }

    @Override
    public Page<BpAvailabilityIngestion> pageForCurrentTenant(Page<BpAvailabilityIngestion> page, String status) {
        return baseMapper.selectPageForTenant(page, requireTenant(), status);
    }

    @Override
    public BpAvailabilityIngestion getForCurrentTenant(Long id) {
        return baseMapper.selectByIdForTenant(id, requireTenant());
    }

    @Override
    public BpAvailabilityIngestion createJob(MultipartFile file) {
        requireLegalEntityContext();
        String tenantId = requireTenant();
        Long legalEntityId = legalEntityContextService.requireCurrentLegalEntityId();
        // 同一ファイルの二重取込を保存前に止める（#1447）。上限超過は store 側の
        // 検証エラーに任せるため、大きすぎるファイルではハッシュ計算をしない。
        String contentHash = file != null && file.getSize() <= FileKind.BP_EMAIL.getMaxBytes()
                ? fileContentHash(file) : null;
        if (contentHash != null) {
            assertNotDuplicate(tenantId, legalEntityId, contentHash);
        }
        StoredFile stored = fileStorageService.store(file, FileKind.BP_EMAIL);

        BpAvailabilityIngestion job = new BpAvailabilityIngestion();
        int dotIndex = stored.getStoredName().lastIndexOf('.');
        job.setFileExt(dotIndex >= 0 ? stored.getStoredName().substring(dotIndex + 1) : "");
        job.setOriginalFileName(stored.getOriginalName());
        job.setStoredFileName(stored.getStoredName());
        job.setStatus(STATUS_PENDING);
        job.setLegalEntityId(legalEntityId);
        job.setContentHash(contentHash);
        synchronized (DUPLICATE_LOCK) {
            // 保存中に並行取込が先行した場合の再確認。当たったら保存済み実体も消す。
            if (contentHash != null) {
                BpAvailabilityIngestion duplicate =
                        baseMapper.selectDuplicateForTenant(tenantId, legalEntityId, contentHash);
                if (duplicate != null) {
                    fileStorageService.delete(stored.getStoredName());
                    throw duplicateException(duplicate);
                }
            }
            this.save(job);
        }

        log.info("要員空き状況メール取込ジョブを作成しました (FILE): jobId={}", job.getId());
        BpAvailabilityIngestionService self = selfProvider == null ? null : selfProvider.getIfAvailable();
        if (self != null) {
            self.parseAsync(job.getId(), tenantId, job.getLegalEntityId(), SecurityUtils.currentUserId());
        }
        return job;
    }

    @Override
    public BpAvailabilityIngestion createJobFromPaste(String text) {
        requireLegalEntityContext();
        String tenantId = requireTenant();
        Long legalEntityId = legalEntityContextService.requireCurrentLegalEntityId();
        String normalized = normalizePasteText(text);
        String contentHash = pasteContentHash(normalized);
        BpAvailabilityIngestion job = new BpAvailabilityIngestion();
        job.setFileExt("PASTE");
        job.setExtractedText(normalized);
        job.setStatus(STATUS_PENDING);
        job.setLegalEntityId(legalEntityId);
        job.setContentHash(contentHash);
        synchronized (DUPLICATE_LOCK) {
            assertNotDuplicate(tenantId, legalEntityId, contentHash);
            this.save(job);
        }

        log.info("要員空き状況メール取込ジョブを作成しました (PASTE): jobId={}", job.getId());
        BpAvailabilityIngestionService self = selfProvider == null ? null : selfProvider.getIfAvailable();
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
        BpAvailabilityIngestion job = baseMapper.selectByIdForTenant(id, tenantId);
        if (job == null) return;
        // #819 操作利用者が渡されていない場合はjob作成者を操作者とする。
        ExecutionActorContext.runAsOperatorIfAbsent(job.getCreatedBy(),
                () -> parseAsyncInTenantJob(id, tenantId, expectedLegalEntityId, job));
    }

    private void parseAsyncInTenantJob(Long id, String tenantId, Long expectedLegalEntityId, BpAvailabilityIngestion job) {
        try {
            assertAsyncJobLegalEntity(job, expectedLegalEntityId);
        } catch (BusinessException e) {
            log.warn("BP空き取込非同期解析開始前の法人境界検証に失敗しました: jobId={}, code={}", id, e.getMessage());
            return;
        }

        boolean firstParse = casStatus(id, tenantId, STATUS_PENDING, STATUS_PARSING);
        boolean casOk = firstParse;
        if (!casOk) {
            casOk = casStatus(id, tenantId, STATUS_REVIEW, STATUS_PARSING);
            if (!casOk) {
                casOk = casStatus(id, tenantId, STATUS_FAILED, STATUS_PARSING);
            }
        }
        if (!casOk) {
            log.warn("状態遷移ができませんでした: id={}", id);
            return;
        }

        job = baseMapper.selectByIdForTenant(id, tenantId);
        if (job == null) return;
        try {
            assertAsyncJobLegalEntity(job, expectedLegalEntityId);
            String text = job.getExtractedText();
            if (!"PASTE".equals(job.getFileExt())) {
                text = documentTextExtractor.extract(job.getStoredFileName(), job.getFileExt());
                job.setExtractedText(text);
            }

            if (text == null || text.isBlank()) {
                updateFailed(id, "error.ingestion.textExtractionFailed");
                return;
            }

            // 複数名のメールは人数分の確認候補に分ける（#1186）。1 件にまとめると
            // 氏名・単価・開始日が空になり、複数人のスキルが混ざってしまう。
            java.util.List<String> segments =
                    com.ses.service.skillsheet.impl.BpAvailabilityTextSupport.splitPersons(text);
            ParsedBpAvailabilityDto parsed;
            if (segments.size() >= 2 && segments.size() <= MAX_SPLIT_PERSONS) {
                parsed = parseSegment(segments.get(0), 1, segments.size());
                if (firstParse) {
                    // 再解析で候補を増やさないよう、分割候補の作成は初回解析だけにする。
                    for (int i = 1; i < segments.size(); i++) {
                        createSplitSibling(job, segments.get(i), i + 1, segments.size());
                    }
                } else {
                    parsed.getWarnings().add("再解析のため、この行は1人目だけを読み直しています。"
                            + "他の方は一覧の別の行で確認するか、1人ずつ貼り直してください。");
                }
            } else {
                parsed = parseService.parse(text);
                normalizeParsed(parsed, text);
                if (segments.size() > MAX_SPLIT_PERSONS
                        || com.ses.service.skillsheet.impl.BpAvailabilityTextSupport
                                .indicatesMultiplePersons(parsed.getWarnings())
                        || com.ses.service.skillsheet.impl.BpAvailabilityTextSupport
                                .looksLikeMultiplePersons(text)) {
                    // 区切りが読み取れず分けられない複数名メールは、混ざった値を確定できないよう
                    // 個人を特定する項目を空欄にし、日本語で次の操作を案内する（#1186）。
                    clearPersonFields(parsed);
                    parsed.getWarnings().add(0, "このメールには複数名の要員が書かれているようですが、"
                            + "人の区切りを読み取れませんでした。混ざったまま確定しないよう項目を空欄にしました。"
                            + "1人分ずつに分けて貼り直すか、原本を見ながら1人分を手入力してください。");
                }
            }
            String parsedJson = objectMapper.writeValueAsString(parsed);

            baseMapper.updateParsedForTenant(id, tenantId, STATUS_REVIEW, text, parsedJson,
                    aiConfig.getProvider(), aiConfig.getModel());

        } catch (BusinessException e) {
            // keyと安全な差し込み値だけを保存し、表示時に言語を解決する（#1235）。
            updateFailed(id,
                    com.ses.common.exception.SafeErrorPolicy.persistedBusinessMessageKey(e));
        } catch (Exception e) {
            log.error("要員空き状況メール解析失敗（予期しないエラー）: jobId={}", id, e);
            updateFailed(id, "error.ingestion.internalError");
        }
    }

    /** 1 人分の区切りだけを解析し、分割した旨の案内を付ける。 */
    private ParsedBpAvailabilityDto parseSegment(String segment, int index, int total) {
        ParsedBpAvailabilityDto parsed = parseService.parse(segment);
        normalizeParsed(parsed, segment);
        parsed.getWarnings().add(0, "このメールには" + total + "人分の要員が書かれていたため、"
                + "人数分の確認候補に分けました。これは" + index + "/" + total + "人目です。"
                + "他の方は一覧の別の行で確認してください。");
        return parsed;
    }

    /** 2 人目以降の確認候補を別ジョブとして作る。解析に失敗しても手入力できるよう失敗行として残す。 */
    private void createSplitSibling(BpAvailabilityIngestion job, String segment, int index, int total) {
        BpAvailabilityIngestion sibling = new BpAvailabilityIngestion();
        sibling.setLegalEntityId(job.getLegalEntityId());
        sibling.setOriginalFileName(job.getOriginalFileName());
        // 再解析でメール全体を読み直して1人目に戻らないよう、区切りテキストを原本として持つ。
        sibling.setFileExt("PASTE");
        sibling.setExtractedText(segment);
        sibling.setCreatedBy(job.getCreatedBy());
        sibling.setVersion(0);
        try {
            ParsedBpAvailabilityDto parsed = parseSegment(segment, index, total);
            sibling.setStatus(STATUS_REVIEW);
            sibling.setParsedJson(objectMapper.writeValueAsString(parsed));
            sibling.setAiProvider(aiConfig.getProvider());
            sibling.setAiModel(aiConfig.getModel());
        } catch (Exception e) {
            log.warn("複数名メールの分割候補の解析に失敗しました: jobId={}, index={}", job.getId(), index, e);
            sibling.setStatus(STATUS_FAILED);
            sibling.setErrorMessage("error.ingestion.parseFailedManual");
        }
        baseMapper.insert(sibling);
    }

    /** AI の警告文の内部用語を利用者向けの日本語に整え、空の入れ物を補う。 */
    private void normalizeParsed(ParsedBpAvailabilityDto parsed, String sourceText) {
        if (parsed.getAvailability() == null) {
            parsed.setAvailability(new ReviewedBpAvailabilityDto());
        }
        parsed.setWarnings(com.ses.service.skillsheet.impl.BpAvailabilityTextSupport
                .sanitizeWarnings(parsed.getWarnings(), sourceText));
    }

    /** 複数人が混ざった値を確定させないよう、個人を特定する項目を空欄にする。 */
    private void clearPersonFields(ParsedBpAvailabilityDto parsed) {
        ReviewedBpAvailabilityDto availability = parsed.getAvailability();
        availability.setInitialName(null);
        availability.setUnitPrice(null);
        availability.setAvailableFrom(null);
        availability.setExperienceYears(null);
        availability.setSkills(new java.util.ArrayList<>());
    }

    @Override
    public void reparse(Long id) {
        BpAvailabilityIngestion job = getJobOrThrow(id);
        assertJobLegalEntity(job);
        String status = job.getStatus();
        if (!STATUS_REVIEW.equals(status) && !STATUS_FAILED.equals(status)) {
            throw BusinessException.of("error.projectIngestion.invalidStatus");
        }
        BpAvailabilityIngestionService self = selfProvider == null ? null : selfProvider.getIfAvailable();
        if (self != null) {
            self.parseAsync(id, requireTenant(), job.getLegalEntityId(), SecurityUtils.currentUserId());
        }
    }

    @Override
    public void saveReview(Long id, ReviewedBpAvailabilityDto dto) {
        BpAvailabilityFieldRules.assertReviewNote(dto == null ? null : dto.getReviewNote());
        BpAvailabilityIngestion job = getJobOrThrow(id);
        assertJobLegalEntity(job);
        // 解析に失敗した行も、原本を見ながら手入力して一時保存できる（#1188）。
        if (!STATUS_REVIEW.equals(job.getStatus()) && !STATUS_FAILED.equals(job.getStatus())) {
            throw BusinessException.of("error.projectIngestion.invalidStatus");
        }
        if (dto == null) {
            throw BusinessException.of("error.bpAvailability.nameRequired");
        }
        // 画面が開いた時の version が必須（#1694）。古い画面からの保存や、
        // 確定・却下の後に届いた保存は 0 件となり、成功扱いにしない。
        if (dto.getVersion() == null) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        String parsedJson;
        try {
            parsedJson = objectMapper.writeValueAsString(dto);
        } catch (Exception e) {
            log.error("レビュー保存に失敗しました: jobId={}", id, e);
            throw BusinessException.of("error.systemError");
        }
        if (baseMapper.updateReviewForTenant(id, requireTenant(), parsedJson, dto.getReviewNote(),
                dto.getVersion()) != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Long confirm(Long id, ReviewedBpAvailabilityDto dto) {
        BpAvailabilityIngestion job = getJobOrThrow(id);
        assertJobLegalEntity(job);
        if (job.getConvertedAvailabilityId() != null) {
            throw BusinessException.of(409, "error.projectIngestion.alreadyConfirmed");
        }
        // 解析に失敗した行も、手入力した内容で確定できる（#1188）。
        if (!STATUS_REVIEW.equals(job.getStatus()) && !STATUS_FAILED.equals(job.getStatus())) {
            throw BusinessException.of("error.projectIngestion.invalidStatus");
        }

        if (dto == null || dto.getInitialName() == null || dto.getInitialName().isBlank()) {
            throw BusinessException.of("error.bpAvailability.nameRequired");
        }
        // 古い画面からの確定で先の人の一時保存を消さない（#1694）。
        if (dto.getVersion() == null
                || !dto.getVersion().equals(job.getVersion() == null ? 0 : job.getVersion())) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        if (dto.getBpCompany() != null && !dto.getBpCompany().isBlank() && dto.getBpCompanyId() == null) {
            throw BusinessException.of(400, "error.bpAvailability.bpCompanyRequired");
        }
        // 在庫編集と同じ規則で列長を検査する（超過を DB 例外の 500 にしない、#558）。
        BpAvailabilityFieldRules.assertInitialName(dto.getInitialName());
        BpAvailabilityFieldRules.assertRemarks(dto.getRemarks());
        BpAvailabilityFieldRules.assertReviewNote(dto.getReviewNote());
        BpAvailabilityFieldRules.assertUnitPrice(dto.getUnitPrice());
        BpAvailabilityFieldRules.assertExperienceYears(dto.getExperienceYears());

        BpAvailability availability = new BpAvailability();
        availability.setInitialName(dto.getInitialName());
        if (dto.getBpCompanyId() != null) {
            // 選択されたBP会社が同一tenant・稼働中（候補APIと同じ条件）で実在するか
            // 確認し、会社名はマスタの正式名に揃える（#292）。
            // 他tenant・取引停止・営業範囲外の会社は存在を漏らさないよう一律404にする。
            com.ses.entity.BpCompany company = requireAssociableBpCompany(
                    dto.getBpCompanyId(), requireTenant());
            availability.setBpCompany(company.getLegalName());
            availability.setBpCompanyId(company.getId());
        }
        
        try {
            availability.setSkillsJson(objectMapper.writeValueAsString(dto.getSkills()));
        } catch (Exception e) {
            availability.setSkillsJson("[]");
        }
        BpAvailabilityFieldRules.assertSkills(availability.getSkillsJson());

        availability.setUnitPrice(dto.getUnitPrice());
        if (dto.getAvailableFrom() != null && !dto.getAvailableFrom().isBlank()) {
            try {
                availability.setAvailableFrom(LocalDate.parse(dto.getAvailableFrom()));
            } catch (Exception e) {
                // Ignore parse error
            }
        }
        availability.setExperienceYears(dto.getExperienceYears());
        availability.setStatus("提案可能");
        availability.setRemarks(dto.getRemarks());
        availability.setLegalEntityId(job.getLegalEntityId());

        com.ses.common.util.EntityProtectUtil.protectForCreate(availability);
        bpAvailabilityService.save(availability);
        Long availabilityId = availability.getId();

        int updated = baseMapper.confirmForTenant(id, requireTenant(), availabilityId, dto.getReviewNote(),
                dto.getVersion());
        if (updated == 0) {
            throw BusinessException.of(409, "error.projectIngestion.alreadyConfirmed");
        }

        return availabilityId;
    }

    @Override
    public void reject(Long id, String reason) {
        BpAvailabilityIngestion job = getJobOrThrow(id);
        assertJobLegalEntity(job);
        int updated = baseMapper.rejectForTenant(id, requireTenant(), reason);
        if (updated == 0) {
            throw BusinessException.of(409, "error.projectIngestion.invalidStatus");
        }
    }

    /** 同一内容の既存ジョブがあれば、既存ジョブIDを伝えて409で止める（#1447）。 */
    private void assertNotDuplicate(String tenantId, Long legalEntityId, String contentHash) {
        BpAvailabilityIngestion duplicate =
                baseMapper.selectDuplicateForTenant(tenantId, legalEntityId, contentHash);
        if (duplicate != null) {
            throw duplicateException(duplicate);
        }
    }

    private BusinessException duplicateException(BpAvailabilityIngestion duplicate) {
        return BusinessException.of(409, "error.bpAvailabilityIngestion.duplicate", duplicate.getId());
    }

    /**
     * 貼付本文の正規化。改行コードと前後の空白だけを揃える。
     * strip() の空白集合（タブ・改行・全角空白 U+3000 等）は V276 の回填でも
     * REGEXP_REPLACE で同じ集合を明示している。片方だけ変えないこと。
     */
    static String normalizePasteText(String text) {
        return text == null ? null : text.replace("\r\n", "\n").replace('\r', '\n').strip();
    }

    static String pasteContentHash(String normalizedText) {
        return sha256Hex(("PASTE\n" + (normalizedText == null ? "" : normalizedText))
                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    /** アップロード実体のハッシュ。貼付本文とは領域を分ける（同一メールでも貼付とファイルは一致しない）。 */
    private String fileContentHash(MultipartFile file) {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            digest.update("FILE\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            try (java.io.InputStream in = file.getInputStream()) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = in.read(buffer)) >= 0) {
                    digest.update(buffer, 0, read);
                }
            }
            return java.util.HexFormat.of().formatHex(digest.digest());
        } catch (java.io.IOException | java.security.NoSuchAlgorithmException e) {
            // ハッシュが取れない場合は重複検知だけを諦め、取込自体は従来どおり進める。
            log.warn("要員空き状況メール取込の重複検知用ハッシュ計算に失敗しました", e);
            return null;
        }
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            return java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private BpAvailabilityIngestion getJobOrThrow(Long id) {
        BpAvailabilityIngestion job = baseMapper.selectByIdForTenant(id, requireTenant());
        if (job == null) {
            throw BusinessException.of(404, "error.projectIngestion.notFound");
        }
        return job;
    }

    private void requireLegalEntityContext() {
        if (legalEntityContextService == null) {
            throw BusinessException.of(503, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
    }

    private void assertJobLegalEntity(BpAvailabilityIngestion job) {
        requireLegalEntityContext();
        if (job == null || job.getLegalEntityId() == null) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        legalEntityContextService.assertCurrent(job.getLegalEntityId());
    }

    /** 非同期ワーカーはHTTP認証コンテキストを持たないため、ジョブに刻印済みの法人IDと期待値のみを検証する。 */
    private void assertAsyncJobLegalEntity(BpAvailabilityIngestion job, Long expectedLegalEntityId) {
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

    /**
     * 確定で関連付けるBP会社を解決する。候補API（bp-company-options）と同じく
     * 同一tenant・ACTIVE・営業データスコープ内だけを許可し、それ以外は404にする。
     * BpAvailabilityServiceImpl.requireAssociableBpCompany と同条件に保つこと。
     */
    private com.ses.entity.BpCompany requireAssociableBpCompany(Long bpCompanyId, String tenantId) {
        Long legacyTenantId = legacyBpTenantId(tenantId);
        com.ses.entity.BpCompany company = legacyTenantId == null
                ? null : bpCompanyMapper.selectByIdForTenant(bpCompanyId, legacyTenantId);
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

    private boolean casStatus(Long id, String tenantId, String fromStatus, String toStatus) {
        int count = baseMapper.updateStatusForTenant(id, tenantId, fromStatus, toStatus);
        return count > 0;
    }


    private void updateFailed(Long id, String message) {
        String tenantId = requireTenant();
        baseMapper.updateFailedForTenant(id, tenantId, message != null && message.length() > 500
                ? message.substring(0, 500) : message);
    }
}
