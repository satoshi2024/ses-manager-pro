package com.ses.service.impl;

import com.ses.common.util.LikeEscape;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.common.audit.ActorAttribution;
import com.ses.common.audit.ActorType;
import com.ses.common.audit.ConfirmationSource;
import com.ses.common.audit.ExecutionActorContext;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.document.DocumentRegisterRequest;
import com.ses.dto.document.IntegrityFinding;
import com.ses.entity.Document;
import com.ses.entity.DocumentAccessLog;
import com.ses.entity.DocumentDisposalRequest;
import com.ses.entity.DocumentLink;
import com.ses.entity.DocumentType;
import com.ses.entity.DocumentVersion;
import com.ses.mapper.DocumentAccessLogMapper;
import com.ses.mapper.DocumentDisposalRequestMapper;
import com.ses.mapper.DocumentLinkMapper;
import com.ses.mapper.DocumentMapper;
import com.ses.mapper.DocumentTypeMapper;
import com.ses.mapper.DocumentVersionMapper;
import com.ses.service.DocumentService;
import com.ses.service.AssetScopeService;
import com.ses.service.security.FileScanResult;
import com.ses.service.security.FileScanner;
import com.ses.service.storage.DocumentStorage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.support.TransactionSynchronization;
import java.util.Set;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * 文書台帳サービス実装。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DocumentServiceImpl implements DocumentService {

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private DocumentMetadataCommitService metadataCommitService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.LegalEntityContextService legalEntityContextService;

    /** 取引先名snapshotの自動補完・既存文書の名称解決用（#310）。単体生成（試験等）では未配線で、解決しない。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.CustomerMapper customerMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.BpCompanyMapper bpCompanyMapper;

    /** 文書詳細の業務リンク表示名解決用（#312）。単体生成（試験等）では未配線で、解決しない。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.ContractMapper contractMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.QuotationMapper quotationMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.InvoiceMapper invoiceMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.EngineerMapper engineerMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.ProjectMapper projectMapper;

    /** スキルシート取込原本（RESUME_INGESTION）の詳細認可用（#850）。未配線ではfail-closed。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.ResumeIngestionMapper resumeIngestionMapper;

    /** 取込原本は resume-ingestion メニュー保持者だけに開く（FileScopeValidationServiceと同一境界。#850）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ObjectProvider<com.ses.service.MenuCacheService> menuCacheServiceProvider;

    /** 退職の日から保存期間を数える待遇の書類（#1520）。 */
    private static final Set<String> RESIGNATION_BASED_TREATMENT_TYPES =
            Set.of("HIRING_TREATMENT_STATEMENT", "DISPATCH_TREATMENT_STATEMENT", "TREATMENT_EXPLANATION_MATERIAL");

    private final DocumentMapper documentMapper;
    private final DocumentVersionMapper documentVersionMapper;
    private final DocumentLinkMapper documentLinkMapper;
    private final DocumentAccessLogMapper documentAccessLogMapper;
    private final DocumentDisposalRequestMapper documentDisposalRequestMapper;
    private final DocumentTypeMapper documentTypeMapper;
    private final com.ses.service.security.DataScopeService dataScopeService;
    private final DocumentStorage documentStorage;
    private final ObjectProvider<FileScanner> fileScannerProvider;
private final com.ses.mapper.SalesOrderMapper salesOrderMapper;
    private final com.ses.mapper.AcceptanceMapper acceptanceMapper;
    private final com.ses.mapper.DocumentHashClaimMapper documentHashClaimMapper;
    private final ObjectProvider<com.ses.service.security.AuthorizationService> authorizationServiceProvider;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ObjectProvider<com.ses.service.security.impl.FileScopeValidationService> fileScopeValidationServiceProvider;
    /** FileScope の RECEIPT/CRA 規則を list/detail で再利用（規則自体は広げない）。 */
    private final ObjectProvider<com.ses.service.EngineerAccountLinkService> engineerAccountLinkServiceProvider;
    private final ObjectProvider<com.ses.service.security.OrganizationScopeService> organizationScopeServiceProvider;
    private final AssetScopeService assetScopeService;
    /** 法的hold・廃棄・状態の書込み（文書行のX lockと証跡利用可否epoch。NF01 F3）。 */
    private final com.ses.service.document.DocumentEligibilityService documentEligibilityService;
    /** linkの書込み（文書行のX lockと証跡利用可否epoch。NF01 F3）。 */
    private final com.ses.service.document.DocumentLinkCommandService documentLinkCommandService;
    /** NF07 保全hold（subject・data element 単位。正本は Journal）の判定。廃棄の申請・執行（D1・D2）で使う（A1H-2）。 */
    private final com.ses.privacy.production.retention.hold.PrivacyHoldPathGuard privacyHoldPathGuard;

    /** 退職日起算の保存期限（#1258）用。単体の生成（試験等）では未配線でもよい。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.EngineerMapper engineerMapperForRetention;

    /** 文書種別名の表示言語解決用（#754）。単体の生成（試験等）では未配線で、マスタ名をそのまま返す。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ObjectProvider<org.springframework.context.MessageSource> messageSourceProvider;

    /** 二人の確認の冷却（ENT-AUTH-F1 裁定9）。単体の生成（試験等）では未配線で、判定しない。 */
    private com.ses.service.security.SensitiveActorPolicy sensitiveActorPolicy;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSensitiveActorPolicy(com.ses.service.security.SensitiveActorPolicy sensitiveActorPolicy) {
        this.sensitiveActorPolicy = sensitiveActorPolicy;
    }

    private static final Set<String> HASH_CLAIM_DOCUMENT_TYPES = Set.of(
            "ORDER_RECEIVED", "ORDER_ACKNOWLEDGEMENT", "ACCEPTANCE");
    /** FileScopeValidationService と同一の専用ACL文書種別（decision table §6.2）。 */
    private static final Set<String> FILE_SCOPE_SPECIAL_DOCUMENT_TYPES = Set.of(
            "PRIVATE_NOTE", "RECEIPT", "CHANGE_REQUEST_ATTACHMENT",
            // 待遇まわり（#1026）: 協定書・派遣先情報・説明資料は管理者・HRだけ、
            // 明示書は管理者・HRと本人だけ。法定帳票4種（#1106）は区分版が同一台帳に
            // 並ぶため、台帳経由は管理者・HRだけ（営業・マネージャーは契約画面の区分版）。
            "LABOR_AGREEMENT", "CLIENT_TREATMENT_INFO", "TREATMENT_EXPLANATION_MATERIAL",
            "DISPATCH_LEDGER", "DISPATCH_NOTICE", "EMPLOYMENT_CONDITIONS_STATEMENT", "INDIVIDUAL_CONTRACT",
            "HIRING_TREATMENT_STATEMENT", "DISPATCH_TREATMENT_STATEMENT",
            // 労働条件通知書（#1258）は管理者・HRと本人だけ。
            "LABOR_CONDITION_NOTICE",
            // 健康の文書（#1260）: 台帳の一覧・検索・CSVには出さず、健康APIだけが開く。
            "HEALTH_POLICY", "HEALTH_CHECKUP_RECORD", "HEALTH_DOCTOR_REPORT",
            "HEALTH_STRESS_GROUP", "HEALTH_STRESS_RULE");
    /** 電子インボイス原本はtenant内でも法人を越えて共有しない。 */
    private static final Set<String> DIGITAL_INVOICE_DOCUMENT_TYPES = Set.of(
            "INVOICE_IN", "INVOICE_OUT");
    // ----------------------------------------------------------------
    // 登録
    // ----------------------------------------------------------------

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED, rollbackFor = Exception.class)
    public Document registerGenerated(DocumentRegisterRequest request, InputStream content) {
        return doRegister(request, content);
    }

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED, rollbackFor = Exception.class)
    public Document registerGeneratedRevision(DocumentRegisterRequest request, String contentFingerprint,
                                              InputStream content) {
        if (request == null || request.getBusinessKey() == null || request.getBusinessKey().isBlank()
                || contentFingerprint == null || contentFingerprint.isBlank()) {
            throw BusinessException.of(400, "error.document.invalidRequest");
        }
        String tenantId = currentTenant(request);
        String sourceType = request.getSourceType() != null ? request.getSourceType() : "GENERATED";
        DocumentVersion latest = documentVersionMapper.findLatestByBusinessKey(
                tenantId, sourceType, request.getBusinessKey());
        if (latest == null) {
            request.setVersionDiscriminator(contentFingerprint);
            return doRegister(request, content);
        }
        Document current = getRegisteredDocumentOrThrow(latest.getDocumentId(), tenantId,
                resolveRegistrationLegalEntity(request), request.getDocumentType());
        String latestKey = latest.getVersionDiscriminator();
        if (contentFingerprint.equals(latestKey)
                || (latestKey != null && latestKey.startsWith(contentFingerprint + "#"))) {
            return current;
        }
        // 以前の固定の識別子で登録した版は、内容が固まった後に作られたものだけをそのまま使う（#1879）。
        if (latestKey != null && latestKey.equals(request.getVersionDiscriminator())
                && request.getLegacyVersionValidSince() != null && latest.getCreatedAt() != null
                && !latest.getCreatedAt().isBefore(request.getLegacyVersionValidSince())) {
            return current;
        }
        // A→B→A と元の内容に戻った場合も版として残すため、直前の版IDを識別子に含める。
        request.setVersionDiscriminator(contentFingerprint + "#" + latest.getId());
        // 台帳の検索項目も最新版の値にする（版の内容と検索金額が食い違わないように）。
        appendVersion(current.getId(), request, content, true);
        return getDocumentOrThrow(current.getId());
    }

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED, rollbackFor = Exception.class)
    public Document registerReceived(DocumentRegisterRequest request, InputStream content) {
        return doRegister(request, content);
    }

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED, rollbackFor = Exception.class)
    public StagedImportDocument stageReceivedForImport(DocumentRegisterRequest request, Path boundedTempFile,
                                                       long expectedSizeBytes, String expectedSha256,
                                                       Runnable deadlineCheckpoint) {
        if (request == null || boundedTempFile == null || expectedSizeBytes < 1
                || expectedSizeBytes > 64L * 1024 * 1024 || expectedSha256 == null
                || !expectedSha256.matches("[0-9a-f]{64}") || deadlineCheckpoint == null) {
            throw BusinessException.of(400, "error.document.invalidRequest");
        }
        if (!"IMPORT".equals(request.getDocumentType()) || !"text/csv".equals(request.getContentType())
                || !"RECEIVED".equals(request.getSourceType())) {
            throw BusinessException.of(400, "error.document.invalidType");
        }
        String tenantId = currentTenant(request);
        Long legalEntityId = request.getLegalEntityId();
        if (legalEntityId == null || legalEntityContextService == null
                || !java.util.Objects.equals(legalEntityContextService.requireCurrentLegalEntityId(), legalEntityId)) {
            throw BusinessException.of(403, "error.tenant.mismatch");
        }
        validateDocumentType(request.getDocumentType(), "INCOMING");
        deadlineCheckpoint.run();
        try {
            if (Files.size(boundedTempFile) != expectedSizeBytes
                    || !expectedSha256.equals(sha256File(boundedTempFile, deadlineCheckpoint))) {
                throw BusinessException.of(409, "error.import.sourceHashMismatch");
            }
        } catch (java.io.IOException failure) {
            // server側一時ファイルの再検証読込失敗。client入力の誤りとして400にしない。
            log.error("[文書台帳] import一時ファイルの再検証読込に失敗しました: exceptionType={}",
                    com.ses.common.util.LogRedaction.exceptionType(failure));
            throw BusinessException.of(500, "error.import.tempStorageFailed");
        }
        deadlineCheckpoint.run();
        FileScanner scanner = fileScannerProvider.getIfAvailable();
        FileScanResult scan;
        try {
            scan = scanner == null ? FileScanResult.unavailable("scanner is not configured")
                    : scanner.scan(boundedTempFile, com.ses.common.enums.FileKind.IMPORT);
        } catch (Exception failure) {
            log.warn("[文書台帳] import scanner実行中例外のためfail-closedで拒否します: exceptionType={}",
                    com.ses.common.util.LogRedaction.exceptionType(failure));
            scan = FileScanResult.unavailable("scanner failed");
        }
        if (scan == null || scan.status() != FileScanResult.Status.CLEAN) {
            throw BusinessException.of(400, "error.file.scanRejected");
        }
        // scannerが期限後に戻った場合は、CLEAN判定でもstorageへ進めない。
        deadlineCheckpoint.run();

        String storageKey = generateStorageKey();
        String operationId = UUID.randomUUID().toString();
        try {
            try (InputStream input = new DeadlineCheckpointInputStream(
                    Files.newInputStream(boundedTempFile), deadlineCheckpoint)) {
                documentStorage.put(storageKey, input, true);
            }
            deadlineCheckpoint.run();
            documentStorage.promote(storageKey);
            deadlineCheckpoint.run();
            verifyStoredImportObject(storageKey, expectedSizeBytes, expectedSha256, operationId, deadlineCheckpoint);
            deadlineCheckpoint.run();
            ActorAttribution actor = resolveActor(request);
            Document document = buildDocument(request, tenantId, legalEntityId, actor);
            DocumentVersion version = buildVersion(request, tenantId, null, storageKey,
                    expectedSizeBytes, expectedSha256, actor);
            version.setBusinessKey("IMPORT_UPLOAD:" + UUID.randomUUID());
            version.setVersionDiscriminator("v1");
            version.setScanStatus("CLEAN");
            return new StagedImportDocument(document, version, storageKey, operationId);
        } catch (Exception failure) {
            try {
                deleteImportStorageOrThrow(storageKey, operationId);
            } catch (RuntimeException cleanupFailure) {
                // 補償削除の失敗（ログ済み）で元の失敗（期限超過・検証失敗等）を上書きせず、suppressedとして残す。
                failure.addSuppressed(cleanupFailure);
            }
            if (failure instanceof RuntimeException runtime) throw runtime;
            throw new RuntimeException("CSV取込のstorage stageに失敗しました", failure);
        }
    }

    @Override
    public void discardImportStage(StagedImportDocument staged) {
        if (staged == null || staged.storageKey() == null || staged.version() == null
                || !staged.storageKey().equals(staged.version().getStorageKey())
                || staged.document() == null || !"IMPORT".equals(staged.document().getDocumentType())
                || staged.operationId() == null || staged.operationId().isBlank()) {
            return;
        }
        deleteImportStorageOrThrow(staged.storageKey(), staged.operationId());
    }

    private void verifyStoredImportObject(String storageKey, long expectedSize, String expectedSha256,
                                         String operationId, Runnable deadlineCheckpoint) {
        try (InputStream input = documentStorage.open(storageKey)) {
            if (input == null) throw new java.io.IOException("storageがstreamを返しませんでした");
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            long count = 0;
            for (int read; (read = input.read(buffer)) != -1;) {
                deadlineCheckpoint.run();
                count += read;
                if (count > 64L * 1024 * 1024) throw new java.io.IOException("保存済みimport objectが上限を超えています");
                digest.update(buffer, 0, read);
            }
            if (count != expectedSize || !expectedSha256.equals(HexFormat.of().formatHex(digest.digest()))) {
                throw BusinessException.of(409, "error.import.storedBytesMismatch");
            }
        } catch (BusinessException failure) {
            throw failure;
        } catch (Exception failure) {
            log.error("[文書台帳] import storage bytes検証失敗: operationId={} exceptionClass={}",
                    operationId, failure.getClass().getSimpleName());
            throw BusinessException.of(500, "error.import.storageVerificationFailed");
        }
    }

    /**
     * 取込stageの補償削除（stage失敗時と破棄時の両方）。N6-2: 失敗を握りつぶす{@code delete}ではなく
     * {@code deleteStrict}を使い、失敗は原因に{@link ImportStageCleanupFailure}を付けた500で返す。
     * 取込側はこの印から照合台帳へ記録し、metricで通知し、照合batchで再試行する。
     */
    private void deleteImportStorageOrThrow(String storageKey, String operationId) {
        try {
            documentStorage.deleteStrict(storageKey);
        } catch (Exception failure) {
            log.error("[文書台帳] import storageの補償削除に失敗しました: operationId={} storageKey={} exceptionClass={}",
                    operationId, storageKey, failure.getClass().getSimpleName());
            BusinessException cleanup = BusinessException.of(500, "error.import.storageCleanupFailed");
            cleanup.initCause(new ImportStageCleanupFailure(storageKey, operationId, failure));
            throw cleanup;
        }
    }

    private static String sha256File(Path path, Runnable deadlineCheckpoint) throws java.io.IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream input = Files.newInputStream(path)) {
                byte[] buffer = new byte[8192];
                for (int read; (read = input.read(buffer)) != -1;) {
                    deadlineCheckpoint.run();
                    digest.update(buffer, 0, read);
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256が利用できません", impossible);
        }
    }

    /** storage書込中もingress総期限を確認する。超過例外はそのまま伝播し、呼出元catchでstageを自己削除する。 */
    private static final class DeadlineCheckpointInputStream extends java.io.FilterInputStream {
        private final Runnable deadlineCheckpoint;

        private DeadlineCheckpointInputStream(InputStream input, Runnable deadlineCheckpoint) {
            super(input);
            this.deadlineCheckpoint = deadlineCheckpoint;
        }

        @Override
        public int read() throws java.io.IOException {
            deadlineCheckpoint.run();
            return super.read();
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws java.io.IOException {
            deadlineCheckpoint.run();
            return super.read(buffer, offset, length);
        }

        @Override
        public long skip(long count) throws java.io.IOException {
            deadlineCheckpoint.run();
            return super.skip(count);
        }
    }

    private Document doRegister(DocumentRegisterRequest request, InputStream content) {
        if (request == null || content == null) {
            throw BusinessException.of(400, "error.document.invalidRequest");
        }
        String sourceType = request.getSourceType() != null ? request.getSourceType() : "GENERATED";
        ActorAttribution actor = resolveActor(request);
        String direction = request.getDirection() != null ? request.getDirection()
                : ("RECEIVED".equalsIgnoreCase(sourceType) ? "INCOMING" : "OUTGOING");
        validateDocumentType(request.getDocumentType(), direction);
        String businessKey = (request.getBusinessKey() != null && !request.getBusinessKey().isBlank())
                ? request.getBusinessKey()
                : sourceType + ":" + UUID.randomUUID();
        String discriminator = (request.getVersionDiscriminator() != null && !request.getVersionDiscriminator().isBlank())
                ? request.getVersionDiscriminator()
                : "v1";

        // 1. 冪等チェック（tenant_id対応）
        String tenantId = currentTenant(request);
        Long legalEntityId = resolveRegistrationLegalEntity(request);
        DocumentVersion existingVersion = metadataCommitService == null
                ? documentVersionMapper.findByIdempotencyKey(tenantId, sourceType, businessKey, discriminator)
                : metadataCommitService.findByIdempotencyKey(tenantId, sourceType, businessKey, discriminator);
        if (existingVersion != null) {
            log.info("[文書台帳] 冪等登録: sourceType={} businessKey={} discriminator={} → 既存documentId={}",
                    sourceType, businessKey, discriminator, existingVersion.getDocumentId());
            return getRegisteredDocumentOrThrow(
                    existingVersion.getDocumentId(), tenantId, legalEntityId, request.getDocumentType());
        }

        // 2. 一時ファイルへストリーミング書き出し＆SHA-256ハッシュ算出（固定ヒープ化）
        String storageKey = generateStorageKey();
        StreamDigestResult streamResult = writeToTempAndDigest(content);

        // 3. スキャン処理（未知/失敗/感染はStorageへ保存する前にfail-closed）
        FileScanResult scanResult = scanQuarantinedPath(streamResult.tempPath(), request.getDocumentType());
        if (scanResult == null || scanResult.status() != FileScanResult.Status.CLEAN) {
            deleteTempFile(streamResult.tempPath());
            log.warn("[文書台帳] スキャン失敗・感染のため登録を拒否します: result={}", scanResult);
            throw BusinessException.of(400, "error.file.scanRejected");
        }

        try {
            // Storage I/OはDB transaction外で完了させる。DB未確定時はcatchで補償削除する。
            try (InputStream tempIs = Files.newInputStream(streamResult.tempPath())) {
                documentStorage.put(storageKey, tempIs, true);
            }
            documentStorage.promote(storageKey);

            Document doc = buildDocument(request, tenantId, legalEntityId, actor);
            DocumentVersion version = buildVersion(request, tenantId, null, storageKey,
                    streamResult.sizeBytes(), streamResult.sha256(), actor);
            version.setBusinessKey(businessKey);
            version.setVersionDiscriminator(discriminator);
            version.setScanStatus("CLEAN");
            if (request.getCreatedBy() != null) {
                version.setCreatedBy(request.getCreatedBy());
            }
            if (metadataCommitService != null) {
                try {
                    metadataCommitService.commitNew(doc, version, request.getTargetType(), request.getTargetId());
                } catch (org.springframework.dao.DuplicateKeyException duplicate) {
                    // 同一tenantの並行retryはDB一意制約を正本にし、確定済み文書を返す。
                    DocumentVersion concurrent = metadataCommitService == null
                            ? documentVersionMapper.findByIdempotencyKey(tenantId, sourceType, businessKey, discriminator)
                            : metadataCommitService.findByIdempotencyKey(tenantId, sourceType, businessKey, discriminator);
                    if (concurrent == null) {
                        throw duplicate;
                    }
                    cleanupStorageAfterFailure(storageKey);
                    return getRegisteredDocumentOrThrow(
                            concurrent.getDocumentId(), tenantId, legalEntityId, request.getDocumentType());
                }
            } else {
                // 直接生成された旧テストadapter向け。Spring経路は必ず上記commit serviceを使用する。
                registerStorageRollbackCompensation(storageKey);
                documentMapper.insert(doc);
                version.setDocumentId(doc.getId());
                claimHashIfRequired(doc, streamResult.sha256());
                documentVersionMapper.insert(version);
                if (request.getTargetType() != null && request.getTargetId() != null) {
                    documentLinkCommandService.link(tenantId, doc.getId(), request.getTargetType(), request.getTargetId());
                }
                recordAccessLog(doc.getId(), version.getId(), "REGISTER");
            }

            log.info("[文書台帳] 登録完了: documentId={} versionId={} sha256={}", doc.getId(), version.getId(), streamResult.sha256());
            return doc;

        } catch (Exception e) {
            cleanupStorageAfterFailure(storageKey);
            throw translateRegisterFailure("登録", storageKey, e);
        } finally {
            deleteTempFile(streamResult.tempPath());
        }
    }

    // ----------------------------------------------------------------
    // 版追加
    // ----------------------------------------------------------------

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED, rollbackFor = Exception.class)
    public DocumentVersion addVersion(Long documentId, DocumentRegisterRequest request, InputStream content) {
        return appendVersion(documentId, request, content, false);
    }

    private DocumentVersion appendVersion(Long documentId, DocumentRegisterRequest request, InputStream content,
                                          boolean refreshSearchFields) {
        if (request == null || content == null) {
            throw BusinessException.of(400, "error.document.invalidRequest");
        }
        Document doc = getDocumentOrThrow(documentId);
        // 健康の文書へ台帳経由で版を足させない（#1439同型）。足せると、
        // 健康APIで開く最新版が差し替わる。健康の文書は登録のたびに
        // 新しい文書を作る経路だけを使う。
        if (doc.getDocumentType() != null && doc.getDocumentType().startsWith("HEALTH")) {
            throw BusinessException.of(403, "error.forbidden");
        }
        String tenantId = currentTenant(request);
        if (!tenantId.equals(doc.getTenantId())) {
            throw BusinessException.of(404, "error.document.notFound");
        }
        if (isDigitalInvoiceDocument(doc)) {
            Long requestedLegalEntityId = resolveRegistrationLegalEntity(request);
            assertDocumentLegalEntity(doc, requestedLegalEntityId);
        }
        String sourceType = request.getSourceType() != null ? request.getSourceType() : "RECEIVED";
        String direction = request.getDirection() != null ? request.getDirection()
                : ("RECEIVED".equalsIgnoreCase(sourceType) ? "INCOMING" : "OUTGOING");
        validateDocumentType(request.getDocumentType(), direction);

        String businessKey = (request.getBusinessKey() != null && !request.getBusinessKey().isBlank())
                ? request.getBusinessKey()
                : sourceType + ":" + documentId + ":" + UUID.randomUUID();
        String discriminator = (request.getVersionDiscriminator() != null && !request.getVersionDiscriminator().isBlank())
                ? request.getVersionDiscriminator()
                : "v" + System.currentTimeMillis();

        DocumentVersion existing = documentVersionMapper.findByIdempotencyKey(
                tenantId, sourceType, businessKey, discriminator);
        if (existing != null) {
            if (!documentId.equals(existing.getDocumentId())) {
                throw new BusinessException(409, "冪等性キーが別の文書版に割り当て済みです。");
            }
            log.info("[文書台帳] 冪等addVersion: 既存versionId={}", existing.getId());
            return existing;
        }

        String storageKey = generateStorageKey();
        StreamDigestResult streamResult = writeToTempAndDigest(content);

        // fail-closed スキャン
        FileScanResult scanResult = scanQuarantinedPath(streamResult.tempPath(), request.getDocumentType());
        if (scanResult == null || scanResult.status() != FileScanResult.Status.CLEAN) {
            deleteTempFile(streamResult.tempPath());
            throw BusinessException.of(400, "error.file.scanRejected");
        }

        try {
            // put失敗時はcatchで部分実体を補償する。
            try (InputStream tempIs = Files.newInputStream(streamResult.tempPath())) {
                documentStorage.put(storageKey, tempIs, true);
            }
            documentStorage.promote(storageKey);

            ActorAttribution actor = resolveActor(request);
            DocumentVersion version = buildVersion(request, tenantId, documentId, storageKey, streamResult.sizeBytes(), streamResult.sha256(), actor);
            version.setBusinessKey(businessKey);
            version.setVersionDiscriminator(discriminator);
            version.setScanStatus("CLEAN");
            if (request.getCreatedBy() != null) {
                version.setCreatedBy(request.getCreatedBy());
            }
            if (metadataCommitService != null) {
                if (refreshSearchFields) {
                    metadataCommitService.commitVersion(doc, version, request.getAmount(), request.getTransactionDate());
                } else {
                    metadataCommitService.commitVersion(doc, version);
                }
            } else {
                // 直接生成された旧test adapterでは外側transactionのrollbackを補償する。
                registerStorageRollbackCompensation(storageKey);
                documentVersionMapper.insert(version);
                // AMENDEDは利用可否を変えないためepochを進めない（NF01 F3）。状態列の更新はDocumentEligibilityServiceへ集める。
                if (documentEligibilityService.markAmended(doc)) {
                    recordAccessLog(documentId, version.getId(), "AMEND");
                }
            }

            log.info("[文書台帳] 版追加完了: documentId={} newVersionId={}", documentId, version.getId());
            return version;

        } catch (Exception e) {
            cleanupStorageAfterFailure(storageKey);
            throw translateRegisterFailure("版追加", storageKey, e);
        } finally {
            deleteTempFile(streamResult.tempPath());
        }
    }

    /**
     * 登録・版追加の失敗を画面向け例外へ変換する（#1247）。
     *
     * <p>Storage書込み失敗（容量不足を含む）は DB 失敗と区別し、ログに失敗種別と元の例外
     * （cause の文言。秘匿化済み）を残したうえで「保存場所に書き込めません、管理者へ」の
     * 文言キーで返す。それ以外は従来どおり元の例外をそのまま返す。</p>
     */
    private RuntimeException translateRegisterFailure(String operation, String storageKey, Exception e) {
        if (com.ses.service.storage.DocumentStorageException.isStorageWriteFailure(e)) {
            log.error("[文書台帳] Storage保存失敗: operation={} storageKey={} failureKind={} "
                            + "exceptionClass={} causeMessage={} detail={}",
                    operation,
                    storageKey,
                    com.ses.service.storage.DocumentStorageException.failureKindName(e),
                    com.ses.common.util.LogRedaction.exceptionType(e),
                    com.ses.common.util.LogRedaction.redact(
                            com.ses.service.storage.DocumentStorageException.rootCauseMessage(e)),
                    com.ses.common.util.LogRedaction.safeThrowableSummary(e));
            return BusinessException.withCause(500, "error.file.storageWriteFailed", e);
        }
        log.error("[文書台帳] {}失敗: storageKey={} exceptionClass={} detail={}",
                operation,
                storageKey,
                com.ses.common.util.LogRedaction.exceptionType(e),
                com.ses.common.util.LogRedaction.safeThrowableSummary(e));
        if (e instanceof RuntimeException runtimeException) {
            return runtimeException;
        }
        return new RuntimeException("文書" + operation + "に失敗しました", e);
    }

    private void claimHashIfRequired(Document doc, String sha256) {
        if (doc == null || doc.getDocumentType() == null
                || !HASH_CLAIM_DOCUMENT_TYPES.contains(doc.getDocumentType())) {
            return;
        }
        String tenantId = doc.getTenantId();
        if (tenantId == null || tenantId.isBlank() || !tenantId.equals(currentTenant(null))) {
            throw BusinessException.of(403, "error.tenant.mismatch");
        }
        try {
            documentHashClaimMapper.insertClaim(tenantId, doc.getDocumentType(), sha256, doc.getId());
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            if ("ORDER_RECEIVED".equals(doc.getDocumentType())) {
                throw BusinessException.of(409, "error.order.duplicateSourceDocument");
            }
            throw BusinessException.of(409, "error.document.duplicateHash");
        }
    }

    private void registerStorageRollbackCompensation(String storageKey) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == TransactionSynchronization.STATUS_ROLLED_BACK) {
                    try {
                        documentStorage.delete(storageKey);
                    } catch (Exception e) {
                        log.error("[文書台帳] rollback補償削除失敗: storageKey={} exceptionClass={} detail={}",
                                storageKey,
                                com.ses.common.util.LogRedaction.exceptionType(e),
                                com.ses.common.util.LogRedaction.safeThrowableSummary(e));
                    }
                }
            }
        });
    }

    private void cleanupStorageAfterFailure(String storageKey) {
        // transaction中でも部分put/promoteの実体はDB rollbackの対象外なので、
        // catch時に即時削除する。afterCompletionの補償削除は冪等な二重保険として残す。
        try {
            documentStorage.delete(storageKey);
        } catch (Exception cleanupError) {
            log.error("[文書台帳] 例外時のStorage補償削除失敗: storageKey={} exceptionClass={} detail={}",
                    storageKey,
                    com.ses.common.util.LogRedaction.exceptionType(cleanupError),
                    com.ses.common.util.LogRedaction.safeThrowableSummary(cleanupError));
        }
    }

    // ----------------------------------------------------------------
    // リンク / 法的hold / 廃棄 / 他
    // ----------------------------------------------------------------

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void link(Long documentId, String targetType, Long targetId) {
        Document doc = getDocumentOrThrow(documentId);
        // 健康の文書は台帳経由で他の対象へ付けられない（#1439同型）。
        // 詳細・downloadと同じく403で断る。
        if (doc.getDocumentType() != null && doc.getDocumentType().startsWith("HEALTH")) {
            throw BusinessException.of(403, "error.forbidden");
        }
        // 文書行のX lock → link挿入 → 証跡利用可否epochの増分（NF01 F3）。tenantは文書行の値を使う。
        documentLinkCommandService.link(doc.getTenantId(), doc.getId(), targetType, targetId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void placeLegalHold(Long documentId, boolean hold, String reason) {
        Document doc = getDocumentOrThrow(documentId);
        assertDocumentOperationAllowed(doc);
        int newFlag = hold ? 1 : 0;
        if (Integer.valueOf(newFlag).equals(doc.getLegalHoldFlag())) {
            return;
        }
        // 文書行のX lock → CAS → 証跡利用可否epochの増分（設定・解除とも。NF01 F3）
        documentEligibilityService.changeLegalHold(doc, hold);
        recordAccessLog(documentId, null, hold ? "LEGAL_HOLD" : "LEGAL_HOLD_RELEASE");
        log.info("[文書台帳] legal hold {}. documentId={} reason={}", hold ? "設定" : "解除", documentId, reason);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public DocumentDisposalRequest requestDisposal(Long documentId, String reason) {
        Document doc = getDocumentOrThrow(documentId);
        assertDocumentOperationAllowed(doc);

        if (doc.getLegalHoldFlag() != null && doc.getLegalHoldFlag() == 1) {
            throw BusinessException.of(400, "error.document.legalHoldActive");
        }
        if (doc.getRetentionUntil() == null) {
            throw BusinessException.of(400, "error.document.retentionUndetermined");
        }
        // 保存期限未経過の文書は廃棄申請できない（#791）。廃棄候補の定義
        // （retention_until <= 当日）と揃え、期限日当日は申請可とする。
        if (doc.getRetentionUntil().isAfter(today())) {
            throw BusinessException.of(400, "error.document.retentionNotExpired");
        }
        if (!List.of("CONFIRMED", "AMENDED", "CANCELLED").contains(doc.getStatus())) {
            throw BusinessException.of(400, "error.document.notDisposable");
        }

        Long currentUserId = SecurityUtils.currentUserId();

        // D2: NF07 保全hold は legal_hold_flag と独立に、同じ transaction の中・申請の作成の前に判定する（plan §3.4.2）。
        // 当たれば（または判定できなければ）409 で申請を作らない。hold 機構を使っていない tenant では照会は gate の1回だけ
        privacyHoldPathGuard.requireDocumentDisposable(
                com.ses.privacy.production.retention.hold.PrivacyHoldPath.D2, doc.getTenantId(), doc.getId(),
                doc.getDocumentType());

        // 文書行のX lock → 条件の再確認 → 申請insert → 証跡利用可否epochの増分（NF01 F3）
        DocumentDisposalRequest req = documentEligibilityService.requestDisposal(
                doc.getTenantId(), doc.getId(), currentUserId, reason);

        recordAccessLog(documentId, null, "DISPOSE_REQUEST");
        log.info("[文書台帳] 廃棄申請: documentId={} requestedBy={}", documentId, currentUserId);
        return req;
    }

    /** 保存期限の判定に使う時計。直接生成する試験では未配線で、その場合は system の時計を使う。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private java.time.Clock clock;

    private LocalDate today() {
        return clock == null ? LocalDate.now() : LocalDate.now(clock);
    }

    private void assertAdminUser() {
        org.springframework.security.core.Authentication auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        boolean isAdmin = auth != null && auth.getAuthorities().stream().anyMatch(a -> "ROLE_管理者".equals(a.getAuthority()));
        if (!isAdmin) {
            throw BusinessException.of(403, "error.forbidden");
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void approveDisposal(Long disposalRequestId) {
        assertAdminUser();
        DisposalTarget target = getDisposalRequestOrThrow(disposalRequestId);
        DocumentDisposalRequest req = target.request();
        if (!"PENDING".equals(req.getStatus())) {
            throw BusinessException.of(400, "error.document.disposalNotPending");
        }

        Long currentUserId = SecurityUtils.currentUserId();
        if (currentUserId != null && currentUserId.equals(req.getRequestedBy())) {
            throw BusinessException.of(400, "error.document.disposalSelfApproval");
        }
        // 承認する人と申請者のどちらかが冷却の間なら承認しない（ENT-AUTH-F1 裁定9）
        if (sensitiveActorPolicy != null) {
            sensitiveActorPolicy.requireSettled(currentUserId, req.getRequestedBy());
        }

        // 文書行のX lock → 申請CAS（PENDING→APPROVED）→ 証跡利用可否epochの増分（NF01 F3）
        documentEligibilityService.approveDisposal(target.document().getTenantId(), target.document().getId(),
                disposalRequestId, currentUserId);

        recordAccessLog(req.getDocumentId(), null, "DISPOSE_APPROVE");
        log.info("[文書台帳] 廃棄申請を承認しました: requestId={} approvedBy={}", disposalRequestId, currentUserId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void rejectDisposal(Long disposalRequestId, String reason) {
        assertAdminUser();
        DisposalTarget target = getDisposalRequestOrThrow(disposalRequestId);
        DocumentDisposalRequest req = target.request();
        if (!"PENDING".equals(req.getStatus())) {
            throw BusinessException.of(400, "error.document.disposalNotPending");
        }

        Long currentUserId = SecurityUtils.currentUserId();
        // 文書行のX lock → 申請CAS（PENDING→REJECTED）→ 証跡利用可否epochの増分（NF01 F3）
        documentEligibilityService.rejectDisposal(target.document().getTenantId(), target.document().getId(),
                disposalRequestId, currentUserId,
                (req.getReason() != null ? req.getReason() + " | 却下理由: " : "却下理由: ") + reason);

        recordAccessLog(req.getDocumentId(), null, "DISPOSE_REJECT");
        log.info("[文書台帳] 廃棄申請を却下しました: requestId={} rejectedBy={}", disposalRequestId, currentUserId);
    }

    /**
     * 承認済みの廃棄申請を執行する。READ_COMMITTEDで動かし、文書行のX lockを取った後に版の一覧を読む
     * （REPEATABLE READでは最初の読取のsnapshotのままlock前にcommitされた版を取りこぼし、その版のstorageが残る）。
     * 版追加（{@code DocumentMetadataCommitService.commitVersion}）は同じ文書行のX lockの下でDISPOSEDを拒否するため、
     * lock後に読んだ一覧が廃棄対象の全版になる。
     */
    @Override
    @Transactional(rollbackFor = Exception.class, isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public void executeDisposal(Long disposalRequestId) {
        assertAdminUser();
        DisposalTarget target = getDisposalRequestOrThrow(disposalRequestId);
        DocumentDisposalRequest req = target.request();
        if (!"APPROVED".equals(req.getStatus())) {
            throw BusinessException.of(400, "error.document.disposalNotApproved");
        }

        Document doc = target.document();
        if (doc.getLegalHoldFlag() != null && doc.getLegalHoldFlag() == 1) {
            throw BusinessException.of(400, "error.document.legalHoldActive");
        }
        if ("DISPOSED".equals(doc.getStatus())) {
            return;
        }
        // 執行時点でも保存期限を再検証する（#791。申請後に期限が延びた・旧申請の救済）。
        if (doc.getRetentionUntil() == null) {
            throw BusinessException.of(400, "error.document.retentionUndetermined");
        }
        if (doc.getRetentionUntil().isAfter(today())) {
            throw BusinessException.of(400, "error.document.retentionNotExpired");
        }

        // D1: NF07 保全hold は legal_hold_flag と独立に、同じ transaction の中・DISPOSED への更新の前に判定する（plan §3.4.2）。
        // 当たれば（または判定できなければ）409。legal_hold_flag は立てない（正本を2つにしない）
        privacyHoldPathGuard.requireDocumentDisposable(
                com.ses.privacy.production.retention.hold.PrivacyHoldPath.D1, doc.getTenantId(), doc.getId(),
                doc.getDocumentType());

        // 文書行のX lock → holdと状態の再確認 → DISPOSED・申請CAS → 証跡利用可否epochの増分（NF01 F3）。
        // storageの物理削除はcommit後に行うため、証跡readerはDISPOSEDを必ず先に観測する。
        if (!documentEligibilityService.executeDisposal(doc.getTenantId(), doc.getId(), disposalRequestId)) {
            return;
        }
        // lock取得後に読む（READ_COMMITTEDのため、lock前にcommitされた版も含む）。
        List<DocumentVersion> versions = findVersions(doc.getTenantId(), req.getDocumentId());
        String failedReasonPrefix = req.getReason() != null ? req.getReason() + " | " : "";

        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    List<String> failedKeys = deleteDisposedStorage(versions);
                    if (!failedKeys.isEmpty()) {
                        log.error("[文書台帳] 一部Storageの削除に失敗しました: documentId={} failedKeys={}",
                                req.getDocumentId(), failedKeys);
                        recordDisposalStorageFailure(disposalRequestId, req.getDocumentId(),
                                failedReasonPrefix + "Storage物理削除失敗: " + String.join(", ", failedKeys));
                    }
                }
            });
        } else {
            List<String> failedKeys = deleteDisposedStorage(versions);
            if (!failedKeys.isEmpty()) {
                recordDisposalStorageFailure(disposalRequestId, req.getDocumentId(),
                        failedReasonPrefix + "Storage物理削除失敗: " + String.join(", ", failedKeys));
            }
        }

        recordAccessLog(req.getDocumentId(), null, "DISPOSE");
        log.info("[文書台帳] 廃棄実行指示完了: documentId={}", req.getDocumentId());
    }

    private List<String> deleteDisposedStorage(List<DocumentVersion> versions) {
        List<String> failedKeys = new ArrayList<>();
        for (DocumentVersion v : versions) {
            try {
                documentStorage.delete(v.getStorageKey());
            } catch (Exception e) {
                failedKeys.add(v.getStorageKey());
                log.error("[文書台帳] Storage削除失敗: key={} exceptionClass={} detail={}",
                        v.getStorageKey(),
                        com.ses.common.util.LogRedaction.exceptionType(e),
                        com.ses.common.util.LogRedaction.safeThrowableSummary(e));
            }
        }
        return failedKeys;
    }

    /**
     * storage削除失敗をFAILEDとして記録する。廃棄はcommit済みのため、記録の失敗で応答を500にせずWARNだけを残す
     * （DISPOSEDは終端で不適格のままのためepochは進めない）。
     */
    private void recordDisposalStorageFailure(Long disposalRequestId, Long documentId, String reasonText) {
        try {
            if (documentEligibilityService.markDisposalStorageFailed(disposalRequestId, reasonText) == 0) {
                log.warn("[文書台帳] 廃棄申請がDISPOSEDでないためFAILEDを記録しませんでした: requestId={} documentId={}",
                        disposalRequestId, documentId);
            }
        } catch (RuntimeException failure) {
            log.warn("[文書台帳] storage削除失敗のFAILED記録に失敗しました: requestId={} documentId={} exceptionType={}",
                    disposalRequestId, documentId, com.ses.common.util.LogRedaction.exceptionType(failure));
        }
    }

    @Override
    public List<IntegrityFinding> verifyIntegrity(Long documentId) {
        Document document = getDocumentOrThrow(documentId);
        List<IntegrityFinding> findings = new ArrayList<>();
        List<DocumentVersion> versions = findVersions(document.getTenantId(), documentId);

        for (DocumentVersion v : versions) {
            try (InputStream is = documentStorage.open(v.getStorageKey())) {
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                byte[] buffer = new byte[8192];
                int read;
                while ((read = is.read(buffer)) != -1) {
                    md.update(buffer, 0, read);
                }
                String actualSha256 = HexFormat.of().formatHex(md.digest());

                if (!v.getSha256().equals(actualSha256)) {
                    findings.add(IntegrityFinding.builder()
                            .documentId(documentId)
                            .versionId(v.getId())
                            .storageKey(v.getStorageKey())
                            .expectedSha256(v.getSha256())
                            .actualSha256(actualSha256)
                            .findingType("HASH_MISMATCH")
                            .message("SHA-256不一致: DBの期待値と実体が異なります")
                            .build());
                }
            } catch (Exception e) {
                findings.add(IntegrityFinding.builder()
                        .documentId(documentId)
                        .versionId(v.getId())
                        .storageKey(v.getStorageKey())
                        .expectedSha256(v.getSha256())
                        .findingType("STORAGE_MISSING")
                        // Storage SDKの例外messageにはcredential、署名URL、内部pathが混入し得る。
                        // findingには固定文言・例外型・関連IDだけを残す。
                        .message("Storage実体の取得に失敗しました"
                                + " (exceptionType=" + e.getClass().getSimpleName()
                                + ", versionId=" + v.getId() + ")")
                        .build());
            }
        }
        return findings;
    }

    @Override
    // 登録（registerReceived）はNOT_SUPPORTED＋REQUIRES_NEWで独立コミットされるため、
    // 呼出元の外枠transaction（REPEATABLE READ snapshot）内では通常のSELECTだと新規文書行が見えず
    // 初回だけ404になる（#411）。REQUIRES_NEWにはせず（外枠のロールバックやロック競合を避けるため）、
    // FOR UPDATEのcurrent readで最新行を読んで確定する。
    @Transactional(rollbackFor = Exception.class)
    public void confirm(Long documentId) {
        Document doc = getDocumentForUpdateOrThrow(documentId);
        if (!"DRAFT".equals(doc.getStatus())) {
            throw BusinessException.of(400, "error.document.notDraft");
        }

        LocalDate retentionUntil = computeRetentionUntil(doc);

        // DRAFT→CONFIRMEDは利用可否を変えないためepochを進めない。文書行のX lockの下でCASする（NF01 F3）。
        documentEligibilityService.confirm(doc, retentionUntil);
        log.info("[文書台帳] 確定: documentId={} retentionUntil={}", documentId, retentionUntil);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void confirmIfDraft(Long documentId) {
        confirmIfDraftLocked(getDocumentForUpdateOrThrow(documentId));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void confirmIfDraftForRetentionJob(String tenantId, Long documentId) {
        // 保存期限jobはtenant contextもログイン利用者も持たない。文書行自身のtenantで
        // 読み直し、請求書の法人照合（ログイン利用者の法人）は行わない（文書行の法人が正）。
        Document doc = documentMapper.selectOne(new LambdaQueryWrapper<Document>()
                .eq(Document::getId, documentId)
                .eq(Document::getTenantId, tenantId)
                .last("FOR UPDATE"));
        if (doc == null) {
            throw BusinessException.of(404, "error.document.notFound");
        }
        confirmIfDraftLocked(doc);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void extendContractDocumentRetention(String tenantId, Long contractId) {
        if (tenantId == null || contractId == null) {
            return;
        }
        List<DocumentLink> links = documentLinkMapper.selectList(new LambdaQueryWrapper<DocumentLink>()
                .eq(DocumentLink::getTenantId, tenantId)
                .eq(DocumentLink::getTargetType, "CONTRACT")
                .eq(DocumentLink::getTargetId, contractId)
                .orderByAsc(DocumentLink::getDocumentId));
        for (DocumentLink link : links) {
            // 廃棄済み・取消済みの契約書は対象外（含めると契約の更新全体が error.document.notDraft で失敗する。PR #1486 再レビュー 中1）。
            Document doc = documentMapper.selectOne(new LambdaQueryWrapper<Document>()
                    .eq(Document::getId, link.getDocumentId())
                    .eq(Document::getTenantId, tenantId)
                    .eq(Document::getDocumentType, "CONTRACT")
                    .in(Document::getStatus, "DRAFT", "CONFIRMED", "AMENDED")
                    .last("FOR UPDATE"));
            if (doc != null) {
                // 確定済みは延ばす方向だけ、下書きは確定して期限を付ける。
                confirmIfDraftLocked(doc);
            }
        }
    }

    /**
     * 待遇の書類の保存期限をそろえる（#1520）。起算日が決まらない間は空に戻し、決まったら設定する。
     * 今の期限より早くはしない。legal hold 中でも期限はそろえる（廃棄は hold が止める）。
     */
    private void applyTreatmentRetention(Document doc, LocalDate retentionUntil) {
        if (retentionUntil == null || doc.getRetentionUntil() == null
                || doc.getRetentionUntil().isBefore(retentionUntil)) {
            documentEligibilityService.resetRetentionUntil(doc, retentionUntil);
        }
    }

    private void confirmIfDraftLocked(Document doc) {
        Long documentId = doc.getId();
        if ("DRAFT".equals(doc.getStatus())) {
            LocalDate retentionUntil = computeRetentionUntil(doc);
            documentEligibilityService.confirm(doc, retentionUntil);
            log.info("[文書台帳] 確定: documentId={} retentionUntil={}", documentId, retentionUntil);
            return;
        }
        if ("CONFIRMED".equals(doc.getStatus()) || "AMENDED".equals(doc.getStatus())) {
            // 手動確定済み等で保存期限だけ欠けている場合は、種別の保存年数から補う（#759）。
            // 契約終了日の延長等で起算日が後ろへ動いた場合は、期限も延ばす方向だけ追随する
            // （早めることはしない。PR #1486 review 中1）。
            LocalDate retentionUntil = computeRetentionUntil(doc);
            if (retentionUntil != null) {
                if (doc.getRetentionUntil() == null) {
                    // alignRetention は legal hold 中では何もしない。
                    documentEligibilityService.alignRetention(doc, retentionUntil);
                } else if (doc.getRetentionUntil().isBefore(retentionUntil)) {
                    documentEligibilityService.extendRetention(doc, retentionUntil);
                }
            }
            return;
        }
        throw BusinessException.of(400, "error.document.notDraft");
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void confirmWithRetentionUntil(Long documentId, LocalDate retentionUntil) {
        Document doc = getDocumentForUpdateOrThrow(documentId);
        if ("DRAFT".equals(doc.getStatus())) {
            documentEligibilityService.confirm(doc, retentionUntil);
            log.info("[文書台帳] 確定（保存期限指定）: documentId={} retentionUntil={}",
                    documentId, retentionUntil);
            return;
        }
        if ("CONFIRMED".equals(doc.getStatus()) || "AMENDED".equals(doc.getStatus())) {
            if (retentionUntil != null) {
                // 期限は延ばす方向だけ。早める・消すことはしない（#1023）。
                documentEligibilityService.extendRetention(doc, retentionUntil);
            }
            return;
        }
        throw BusinessException.of(400, "error.document.notDraft");
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void extendRetention(Long documentId, LocalDate transactionDate) {
        Document doc = getDocumentForUpdateOrThrow(documentId);
        doc.setTransactionDate(transactionDate);
        LocalDate retentionUntil = computeRetentionUntil(doc);
        if (retentionUntil != null
                && documentEligibilityService.extendRetention(doc, transactionDate, retentionUntil)) {
            log.info("[文書台帳] 保存期限を延長: documentId={} retentionUntil={}", documentId, retentionUntil);
        }
    }

    @Override
    // 補償取消は呼出元の業務transactionのrollbackに巻き込まれてはならないため
    // 独立transactionで確定させる（#858 項目12）。呼出元は業務transactionの
    // rollback完了後（afterCompletion）に呼ぶこと。rollback前に呼ぶと、確定
    // （confirm）が業務transaction内で取った文書行lockと競合する。
    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public void cancelRegistration(Long documentId) {
        Document doc = getDocumentForUpdateOrThrow(documentId);
        if (documentEligibilityService.cancel(doc.getTenantId(), doc.getId())) {
            recordAccessLog(documentId, null, "CANCEL");
            log.info("[文書台帳] 取消: documentId={}", documentId);
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void disposeHealthDocument(String tenantId, Long documentId, String expectedDocumentType) {
        if (documentId == null || expectedDocumentType == null
                || !HEALTH_ONLY_TYPES.contains(expectedDocumentType)) {
            throw BusinessException.of(400, "error.health.documentInvalid");
        }
        Document doc = documentMapper.selectOne(new LambdaQueryWrapper<Document>()
                .eq(Document::getId, documentId)
                .eq(Document::getTenantId, tenantId)
                .last("FOR UPDATE"));
        if (doc == null || !expectedDocumentType.equals(doc.getDocumentType())) {
            throw BusinessException.of(404, "error.document.notFound");
        }
        if (doc.getLegalHoldFlag() != null && doc.getLegalHoldFlag() == 1) {
            throw BusinessException.of(400, "error.document.legalHoldActive");
        }
        if ("DISPOSED".equals(doc.getStatus())) {
            return;
        }
        privacyHoldPathGuard.requireDocumentDisposable(
                com.ses.privacy.production.retention.hold.PrivacyHoldPath.D2,
                doc.getTenantId(), doc.getId(), doc.getDocumentType());
        if (!documentEligibilityService.disposeHealthDocument(
                doc.getTenantId(), doc.getId(), expectedDocumentType)) {
            return;
        }
        List<DocumentVersion> versions = findVersions(doc.getTenantId(), doc.getId());
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    List<String> failedKeys = deleteDisposedStorage(versions);
                    if (!failedKeys.isEmpty()) {
                        log.error("[文書台帳] 健康文書のStorage削除に失敗しました: documentId={} failedKeys={}",
                                doc.getId(), failedKeys);
                    }
                }
            });
        } else {
            List<String> failedKeys = deleteDisposedStorage(versions);
            if (!failedKeys.isEmpty()) {
                log.error("[文書台帳] 健康文書のStorage削除に失敗しました: documentId={} failedKeys={}",
                        doc.getId(), failedKeys);
            }
        }
        recordAccessLog(doc.getId(), null, "DISPOSE");
        log.info("[文書台帳] 健康文書廃棄完了: documentId={} type={}", doc.getId(), expectedDocumentType);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void markHealthDocumentSuperseded(String tenantId, Long documentId,
                                             String expectedDocumentType,
                                             String targetType, Long targetId) {
        if (documentId == null || targetId == null
                || expectedDocumentType == null || !HEALTH_ONLY_TYPES.contains(expectedDocumentType)
                || targetType == null || !HEALTH_REPLACED_LINK_TYPES.contains(targetType)) {
            throw BusinessException.of(400, "error.health.documentInvalid");
        }
        Document doc = documentMapper.selectOne(new LambdaQueryWrapper<Document>()
                .eq(Document::getId, documentId)
                .eq(Document::getTenantId, tenantId)
                .last("FOR UPDATE"));
        if (doc == null || !expectedDocumentType.equals(doc.getDocumentType())) {
            throw BusinessException.of(404, "error.document.notFound");
        }
        documentLinkCommandService.link(doc.getTenantId(), doc.getId(), targetType, targetId);
    }

    private static final Set<String> HEALTH_ONLY_TYPES = Set.of(
            "HEALTH_POLICY", "HEALTH_CHECKUP_RECORD", "HEALTH_DOCTOR_REPORT",
            "HEALTH_STRESS_GROUP", "HEALTH_STRESS_RULE");

    private static final Set<String> HEALTH_REPLACED_LINK_TYPES = Set.of(
            "HEALTH_POLICY_REPLACED", "HEALTH_CHECKUP_REPLACED", "HEALTH_DOCTOR_REPORT_REPLACED",
            "HEALTH_STRESS_RULE_REPLACED", "HEALTH_STRESS_GROUP_REPLACED");

    @Override
    public InputStream download(Long documentId, Integer versionNo) {
        assertNotDisposed(documentId);
        DocumentVersion version = findVersion(documentId, versionNo);
        if (version == null) {
            throw BusinessException.of(404, "error.document.versionNotFound");
        }
        String scanStatus = version.getScanStatus();
        if (scanStatus == null || !"CLEAN".equals(scanStatus)) {
            throw BusinessException.of(403, "error.file.scanNotReady");
        }

        recordAccessLog(documentId, version.getId(), "DOWNLOAD");
        return documentStorage.open(version.getStorageKey());
    }

    @Override
    public InputStream downloadForForm(Long documentId, Integer versionNo) {
        assertNotDisposed(documentId);
        DocumentVersion version = findVersion(documentId, versionNo);
        if (version == null) {
            throw BusinessException.of(404, "error.document.versionNotFound");
        }
        if (!"CLEAN".equals(version.getScanStatus())) {
            throw BusinessException.of(403, "error.file.scanNotReady");
        }
        // 帳票生成のたびに利用者閲覧と同じDOWNLOADログを積まない。
        return documentStorage.open(version.getStorageKey());
    }

    @Override
    public Integer latestVersionNo(Long documentId) {
        if (documentId == null) {
            return null;
        }
        Document doc = getDocumentOrThrow(documentId);
        DocumentVersion latest = findLatestVersion(doc.getTenantId(), documentId);
        return latest == null ? null : latest.getVersionNo();
    }

    @Override
    public String getLatestOriginalName(Long documentId) {
        Document doc = getDocumentOrThrow(documentId);
        DocumentVersion latest = findLatestVersion(doc.getTenantId(), documentId);
        return latest == null ? null : latest.getOriginalName();
    }

    @Override
    public String getVersionStorageKey(Long documentId, Integer versionNo) {
        DocumentVersion version = findVersion(documentId, versionNo);
        return version != null ? version.getStorageKey() : null;
    }

    /**
     * 廃棄済み文書の実体は物理削除済みのため、storage を開く前に 410 で返す（#1003）。
     * 開いてから失敗すると RuntimeException が 500 になり、理由も伝わらない。
     * 文書詳細・注文の原本DLなど download の全入口で共通に効くようここで判定する。
     */
    private void assertNotDisposed(Long documentId) {
        Document doc = getDocumentOrThrow(documentId);
        if ("DISPOSED".equals(doc.getStatus())) {
            throw BusinessException.of(410, "error.document.disposedFileGone");
        }
    }

    private DocumentVersion findVersion(Long documentId, Integer versionNo) {
        Document doc = getDocumentOrThrow(documentId);
        if (versionNo == null) {
            return findLatestVersion(doc.getTenantId(), documentId);
        }
        return documentVersionMapper.selectOne(new LambdaQueryWrapper<DocumentVersion>()
                .eq(DocumentVersion::getTenantId, doc.getTenantId())
                .eq(DocumentVersion::getDocumentId, documentId)
                .eq(DocumentVersion::getVersionNo, versionNo));
    }

    private List<DocumentVersion> findVersions(String tenantId, Long documentId) {
        List<DocumentVersion> versions = documentVersionMapper.findByTenantAndDocumentId(tenantId, documentId);
        return versions == null ? List.of() : versions;
    }

    private DocumentVersion findLatestVersion(String tenantId, Long documentId) {
        DocumentVersion latest = documentVersionMapper.findLatestByTenantAndDocumentId(tenantId, documentId);
        return latest;
    }

    // ----------------------------------------------------------------
    // 内部ユーティリティ
    // ----------------------------------------------------------------

    private Document getDocumentForUpdateOrThrow(Long documentId) {
        String tenantId = currentTenant(null);
        Document doc = documentMapper.selectOne(new LambdaQueryWrapper<Document>()
                .eq(Document::getId, documentId)
                .eq(Document::getTenantId, tenantId)
                .last("FOR UPDATE"));
        if (doc == null) {
            throw BusinessException.of(404, "error.document.notFound");
        }
        assertDigitalInvoiceDocumentAccess(doc);
        return doc;
    }

    private Document getDocumentOrThrow(Long documentId) {
        String tenantId = currentTenant(null);
        Document doc = getDocumentByTenant(documentId, tenantId);
        if (doc == null) {
            throw BusinessException.of(404, "error.document.notFound");
        }
        assertDigitalInvoiceDocumentAccess(doc);
        return doc;
    }

    private Document getRegisteredDocumentOrThrow(
            Long documentId, String tenantId, Long legalEntityId, String expectedDocumentType) {
        Document doc = getDocumentByTenant(documentId, tenantId);
        if (doc == null) {
            throw BusinessException.of(404, "error.document.notFound");
        }
        if (!java.util.Objects.equals(expectedDocumentType, doc.getDocumentType())) {
            throw new BusinessException(409, "冪等性キーが別の文書種別に割り当て済みです。");
        }
        if (DIGITAL_INVOICE_DOCUMENT_TYPES.contains(expectedDocumentType)) {
            assertDocumentLegalEntity(doc, legalEntityId);
        }
        return doc;
    }

    private Document getDocumentByTenant(Long documentId, String tenantId) {
        return documentMapper.selectOne(new LambdaQueryWrapper<Document>()
                .eq(Document::getId, documentId)
                .eq(Document::getTenantId, tenantId));
    }

    /** 廃棄申請と、その親文書（tenant・法人境界を検証済み）。親文書のtenantを証跡利用可否epochのanchorに使う。 */
    private record DisposalTarget(DocumentDisposalRequest request, Document document) {}

    private DisposalTarget getDisposalRequestOrThrow(Long id) {
        DocumentDisposalRequest req = documentDisposalRequestMapper.selectById(id);
        if (req == null) {
            throw BusinessException.of(404, "error.document.disposalNotFound");
        }
        // 申請IDだけで別法人の廃棄操作へ到達できないよう、親文書の境界も検証する。
        Document document = getDocumentOrThrow(req.getDocumentId());
        return new DisposalTarget(req, document);
    }

    private Document buildDocument(DocumentRegisterRequest request, String tenantId, Long legalEntityId,
                                   ActorAttribution actor) {
        Document doc = new Document();
        doc.setTenantId(tenantId);
        doc.setLegalEntityId(legalEntityId == null ? null : String.valueOf(legalEntityId));
        doc.setDocumentType(request.getDocumentType());
        doc.setDocumentNo(request.getDocumentNo());
        doc.setTitle(request.getTitle());
        doc.setCounterpartyType(request.getCounterpartyType());
        doc.setCounterpartyId(request.getCounterpartyId());
        doc.setCounterpartyNameSnapshot(resolveCounterpartyNameForRegistration(
                request.getCounterpartyNameSnapshot(), request.getCounterpartyType(),
                request.getCounterpartyId(), tenantId));
        doc.setTransactionDate(request.getTransactionDate());
        doc.setAmount(request.getAmount());
        doc.setCurrency("JPY");
        String direction = request.getDirection() != null ? request.getDirection()
                : ("RECEIVED".equalsIgnoreCase(request.getSourceType()) ? "INCOMING" : "OUTGOING");
        doc.setDirection(direction);
        doc.setStatus("DRAFT");
        doc.setLegalHoldFlag(0);
        doc.setVersion(1L);
        doc.setCreatedBy(actor.humanUserId());
        setActorFields(doc, actor);
        return doc;
    }

    private DocumentVersion buildVersion(DocumentRegisterRequest request, String tenantId, Long documentId,
                                          String storageKey, long sizeBytes, String sha256,
                                          ActorAttribution actor) {
        DocumentVersion latest = documentId == null ? null
                : documentVersionMapper.findLatestByTenantAndDocumentId(tenantId, documentId);
        int nextVersionNo = (latest == null) ? 1 : latest.getVersionNo() + 1;

        DocumentVersion v = new DocumentVersion();
        v.setTenantId(tenantId);
        v.setDocumentId(documentId);
        v.setVersionNo(nextVersionNo);
        v.setStorageKey(storageKey);
        v.setOriginalName(request.getOriginalName() != null ? request.getOriginalName() : "document");
        v.setContentType(request.getContentType());
        v.setSizeBytes(sizeBytes);
        v.setSha256(sha256);
        v.setSourceType(request.getSourceType());
        v.setExternalId(request.getExternalId());
        v.setChangeReason(request.getChangeReason());
        v.setCreatedBy(actor.humanUserId());
        v.setActorType(actor.actorType().name());
        v.setConfirmationSource(actor.confirmationSource().name());
        v.setHumanUserId(actor.humanUserId());
        v.setCorrelationId(actor.correlationId());
        v.setIdempotencyKey(actor.idempotencyKey());
        return v;
    }

    /** 文書種別マスタと方向を必ず突合し、未登録種別は保存前に拒否する。 */
    private void validateDocumentType(String documentType, String direction) {
        if (documentType == null || documentType.isBlank() || direction == null || direction.isBlank()) {
            throw BusinessException.of(400, "error.document.invalidType");
        }
        DocumentType registered = documentTypeMapper.selectActiveByCode(documentType);
        if (registered == null) {
            // 未登録種別は、既知コードであっても本番の正本マスタが欠落しているため許可しない。
            throw BusinessException.of(400, "error.document.invalidType");
        }
        if (!documentType.equals(registered.getCode())
                || registered.getDirection() == null || !registered.getDirection().equalsIgnoreCase(direction)) {
            throw BusinessException.of(400, "error.document.invalidType");
        }
    }

    private ActorAttribution resolveActor(DocumentRegisterRequest request) {
        if (request.getActorType() == null && request.getConfirmationSource() == null
                && request.getHumanUserId() == null && request.getCreatedBy() == null) {
            return ExecutionActorContext.resolve();
        }
        ActorType type = request.getActorType() == null ? ActorType.HUMAN : request.getActorType();
        ConfirmationSource source = request.getConfirmationSource();
        Long humanUserId = request.getHumanUserId() != null ? request.getHumanUserId() : request.getCreatedBy();
        if (source == null) {
            source = switch (type) {
                case HUMAN -> ConfirmationSource.MANUAL_API;
                case SYSTEM -> ConfirmationSource.SCHEDULER_POLL;
                case PROVIDER -> ConfirmationSource.PROVIDER_CALLBACK;
                case LEGACY_UNRESOLVED -> ConfirmationSource.LEGACY_UNRESOLVED;
            };
        }
        return new ActorAttribution(type, source, humanUserId,
                request.getCorrelationId(), request.getIdempotencyKey());
    }

    private void setActorFields(Document doc, ActorAttribution actor) {
        doc.setActorType(actor.actorType().name());
        doc.setConfirmationSource(actor.confirmationSource().name());
        doc.setHumanUserId(actor.humanUserId());
        doc.setCorrelationId(actor.correlationId());
        doc.setIdempotencyKey(actor.idempotencyKey());
    }

    private String currentTenant(DocumentRegisterRequest request) {
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        if (tenantId == null || tenantId.isBlank()) {
            throw BusinessException.of(403, "error.tenant.contextRequired");
        }
        if (request != null && request.getTenantId() != null && !request.getTenantId().isBlank()
                && !tenantId.equals(request.getTenantId())) {
            throw BusinessException.of(403, "error.tenant.mismatch");
        }
        return tenantId;
    }

    private Long resolveRegistrationLegalEntity(DocumentRegisterRequest request) {
        // documentType未指定は不変Setへのcontains(null)でNPE(500)にせず、
        // 後段のvalidateDocumentTypeで400にする（#1442同型。addVersionは検証前にここを通る）。
        if (request == null || request.getDocumentType() == null
                || !DIGITAL_INVOICE_DOCUMENT_TYPES.contains(request.getDocumentType())) {
            return request == null ? null : request.getLegalEntityId();
        }
        Long requested = request.getLegalEntityId();
        if (requested == null) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        ActorAttribution explicitActor = ExecutionActorContext.current();
        if (explicitActor != null && (explicitActor.actorType() == ActorType.SYSTEM
                || explicitActor.actorType() == ActorType.PROVIDER)) {
            if (request.getActorType() != null && request.getActorType() != explicitActor.actorType()) {
                throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_MISMATCH");
            }
            return requested;
        }
        Long authoritative = requireLegalEntityContextService().requireCurrentLegalEntityId();
        if (!authoritative.equals(requested)) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_MISMATCH");
        }
        return authoritative;
    }

    private com.ses.service.security.LegalEntityContextService requireLegalEntityContextService() {
        if (legalEntityContextService == null) {
            throw BusinessException.of(503, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        return legalEntityContextService;
    }

    private boolean isDigitalInvoiceDocument(Document doc) {
        return doc != null && doc.getDocumentType() != null
                && DIGITAL_INVOICE_DOCUMENT_TYPES.contains(doc.getDocumentType());
    }

    private void assertDigitalInvoiceDocumentAccess(Document doc) {
        if (!isDigitalInvoiceDocument(doc)) {
            return;
        }
        assertDocumentLegalEntity(doc, requireLegalEntityContextService().requireCurrentLegalEntityId());
    }

    private void assertDocumentLegalEntity(Document doc, Long expectedLegalEntityId) {
        if (doc == null || expectedLegalEntityId == null || doc.getLegalEntityId() == null
                || !String.valueOf(expectedLegalEntityId).equals(doc.getLegalEntityId())) {
            throw BusinessException.of(404, "error.document.notFound");
        }
    }

    /**
     * 法定保存期限算出。
     * 起算日が明確に確定できない場合は null を返し、勝手に LocalDate.now() へフォールバックしない。
     */

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void refreshLaborNoticeRetention(Long engineerId, LocalDate resignedAt) {
        if (engineerId == null) {
            return;
        }
        // ENGINEERリンクのある労働条件通知書の期限を、退職日の5年後（在職中は空）へ揃える。
        List<DocumentLink> links = documentLinkMapper.selectList(new LambdaQueryWrapper<DocumentLink>()
                .eq(DocumentLink::getTargetType, "ENGINEER")
                .eq(DocumentLink::getTargetId, engineerId));
        LocalDate retentionUntil = resignedAt == null ? null : resignedAt.plusYears(5);
        for (DocumentLink link : links) {
            Document doc = documentMapper.selectById(link.getDocumentId());
            if (doc != null && RESIGNATION_BASED_TREATMENT_TYPES.contains(doc.getDocumentType())) {
                // 雇入れ時・派遣時の待遇明示書と待遇の説明資料も退職の日から数える（#1520）。
                if ("CONFIRMED".equals(doc.getStatus()) || "AMENDED".equals(doc.getStatus())) {
                    applyTreatmentRetention(doc, resignedAt == null ? null
                            : retentionUntilFrom(doc.getDocumentType(), resignedAt));
                }
                continue;
            }
            if (doc == null || !"LABOR_CONDITION_NOTICE".equals(doc.getDocumentType())) {
                continue;
            }
            // 保存期限の書込みは窓口（DocumentEligibilityService）を通す（文書行lock・version CAS）。
            documentEligibilityService.resetRetentionUntil(doc, retentionUntil);
        }
    }

    /** 種別の保存年数を {@code startDate} へ足す。年数が無い種別は null（期限を決めない）。 */
    private LocalDate retentionUntilFrom(String documentType, LocalDate startDate) {
        DocumentType docType = documentTypeMapper.selectActiveByCode(documentType);
        return docType == null || docType.getRetentionYears() == null
                ? null : startDate.plusYears(docType.getRetentionYears());
    }

    LocalDate computeRetentionUntil(Document doc) {
        DocumentType docType = documentTypeMapper.selectActiveByCode(doc.getDocumentType());
        if (docType == null || docType.getRetentionYears() == null) {
            return null;
        }

        LocalDate startDate = null;
        String rule = docType.getRetentionStartRule();
        if ("TRANSACTION_DATE".equals(rule) || "SIGNED_AT".equals(rule)) {
            // 署名済PDF・合意締結証明書（SIGNED_AT）も取引日（署名日として登録される）から起算する。
            startDate = doc.getTransactionDate();
        } else if ("RESIGNATION_DATE".equals(rule)) {
            // 労働条件通知書（#1258）と待遇明示書2種・待遇の説明資料（#1520）: 起算は退職の日。在職中は期限が空のままで、
            // 今の作りどおり廃棄の申請が拒まれる。
            // linkはlocking readで読む（#1471。登録直後はsnapshotで見えない）。
            Long engineerId = linkedTargetIdForUpdate(doc.getId(), "ENGINEER");
            if (engineerId != null && engineerMapperForRetention != null) {
                com.ses.entity.Engineer engineer = engineerMapperForRetention.selectById(engineerId);
                if (engineer != null && doc.getTenantId() != null
                        && doc.getTenantId().equals(engineer.getTenantId())) {
                    startDate = engineer.getResignedAt();
                }
            }
        } else if ("CLOSED_AT".equals(rule) || "DISPATCH_END".equals(rule)) {
            // 契約書（CLOSED_AT・#1470）と派遣の法定帳票（DISPATCH_END）は
            // リンク先契約の終了日から起算する。終了日が未登録の契約は未確定のまま
            // （保存期限jobが後日、確定済み・期限未確定の文書を再計算して補う）。
            Long contractId = linkedTargetIdForUpdate(doc.getId(), "CONTRACT");
            if (contractId != null && contractMapper != null) {
                com.ses.entity.Contract contract = contractMapper.selectById(contractId);
                if (contract != null && doc.getTenantId() != null
                        && doc.getTenantId().equals(contract.getTenantId())) {
                    startDate = contract.getEndDate();
                }
            }
        }
        if (startDate == null) {
            return null;
        }
        return startDate.plusYears(docType.getRetentionYears());
    }

    private record StreamDigestResult(Path tempPath, long sizeBytes, String sha256) {}

    private StreamDigestResult writeToTempAndDigest(InputStream input) {
        Path temp = null;
        try {
            temp = Files.createTempFile("doc-upload-", ".tmp");
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            long size = 0;
            try (DigestInputStream dis = new DigestInputStream(new BufferedInputStream(input), md)) {
                size = Files.copy(dis, temp, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            String sha256 = HexFormat.of().formatHex(md.digest());
            return new StreamDigestResult(temp, size, sha256);
        } catch (Exception e) {
            deleteTempFile(temp);
            // 一時ファイル書込みでの容量不足も保存場所の問題として画面・ログで区別する（#1247）。
            // 入力読込の失敗まで保存失敗に化けさせないため、容量不足と判別できる場合だけ変換する。
            if (com.ses.service.storage.DocumentStorageException.isNoSpace(e)) {
                log.error("[文書台帳] 一時ファイル保存失敗: failureKind=NO_SPACE exceptionClass={} "
                                + "causeMessage={} detail={}",
                        com.ses.common.util.LogRedaction.exceptionType(e),
                        com.ses.common.util.LogRedaction.redact(
                                com.ses.service.storage.DocumentStorageException.rootCauseMessage(e)),
                        com.ses.common.util.LogRedaction.safeThrowableSummary(e));
                throw BusinessException.withCause(500, "error.file.storageWriteFailed", e);
            }
            throw new RuntimeException("アップロードストリーム書込・ハッシュ計算失敗", e);
        }
    }

    private FileScanResult scanQuarantinedPath(Path path, String documentType) {
        FileScanner scanner = fileScannerProvider.getIfAvailable();
        if (scanner == null) {
            log.warn("[文書台帳] FileScannerが未配線のためfail-closedで感染扱いとします");
            return FileScanResult.infected("scanner-unavailable");
        }
        try {
            // 契約書PDFはSKILL_SHEET(10MB)を代用しない（HFP-02-BUG-04）
            com.ses.common.enums.FileKind kind = isContractPdfDocumentType(documentType)
                    ? com.ses.common.enums.FileKind.CONTRACT_PDF
                    : "ISSUER_IMAGE".equals(documentType)
                            ? com.ses.common.enums.FileKind.PHOTO
                            : "GL_PERIOD_ARCHIVE".equals(documentType)
                                    ? com.ses.common.enums.FileKind.GL_EVIDENCE
                                    : com.ses.common.enums.FileKind.SKILL_SHEET;
            return scanner.scan(path, kind);
        } catch (Exception e) {
            log.warn("[文書台帳] スキャン実行中例外: exceptionClass={} detail={}",
                    com.ses.common.util.LogRedaction.exceptionType(e),
                    com.ses.common.util.LogRedaction.safeThrowableSummary(e));
            return FileScanResult.unavailable("scanner-execution-failed");
        }
    }

    /** 契約書・署名PDF・合意締結証明書は CONTRACT_PDF（50MB）でscanする。 */
    private static boolean isContractPdfDocumentType(String documentType) {
        if (documentType == null || documentType.isBlank()) {
            return false;
        }
        return "CONTRACT".equals(documentType)
                || "SIGNED_PDF".equals(documentType)
                || "ESIGN_CERT".equals(documentType);
    }

    private void deleteTempFile(Path temp) {
        try {
            if (temp != null) {
                Files.deleteIfExists(temp);
            }
        } catch (Exception ignored) {}
    }

    private void recordAccessLog(Long documentId, Long versionId, String action) {
        try {
            DocumentAccessLog log = new DocumentAccessLog();
            log.setDocumentId(documentId);
            log.setVersionId(versionId);
            log.setAction(action);
            ActorAttribution actor = ExecutionActorContext.resolve();
            log.setUserId(actor.humanUserId());
            log.setActorType(actor.actorType().name());
            log.setConfirmationSource(actor.confirmationSource().name());
            log.setHumanUserId(actor.humanUserId());
            log.setCorrelationId(actor.correlationId());
            log.setIdempotencyKey(actor.idempotencyKey());
            log.setOccurredAt(LocalDateTime.now());
            documentAccessLogMapper.insert(log);
        } catch (Exception e) {
            log.error("[文書台帳] アクセスログ記録失敗のため業務をロールバックします: documentId={} action={} exceptionClass={} detail={}",
                    documentId, action,
                    com.ses.common.util.LogRedaction.exceptionType(e),
                    com.ses.common.util.LogRedaction.safeThrowableSummary(e));
            throw new BusinessException(500, "文書アクセス監査ログの記録に失敗しました。", e);
        }
    }

    private static String generateStorageKey() {
        return UUID.randomUUID().toString().replace("-", "") + "/" + UUID.randomUUID();
    }

    @Override
    public com.baomidou.mybatisplus.extension.plugins.pagination.Page<com.ses.dto.document.DocumentListDTO> searchDocuments(com.ses.dto.document.DocumentSearchQuery query) {
        com.baomidou.mybatisplus.extension.plugins.pagination.Page<Document> pageParam =
                com.ses.common.util.PageUtils.safePage(query.getPage(), query.getPageSize(), 1000L);

        LambdaQueryWrapper<Document> wrapper = new LambdaQueryWrapper<Document>()
                .eq(Document::getTenantId, currentTenant(null));

        applyDigitalInvoiceLegalEntityFilter(wrapper);

        applyDataScopeFilter(wrapper);
        // 待遇まわりの文書（#1026）は管理者・HR以外の一覧に出さない。
        String searchRole = SecurityUtils.currentRole();
        if (!"管理者".equals(searchRole) && !"HR".equals(searchRole)) {
            wrapper.notIn(Document::getDocumentType, List.of(
                    "LABOR_AGREEMENT", "CLIENT_TREATMENT_INFO", "TREATMENT_EXPLANATION_MATERIAL", "DISPATCH_LEDGER", "DISPATCH_NOTICE", "EMPLOYMENT_CONDITIONS_STATEMENT", "INDIVIDUAL_CONTRACT",
                    "HIRING_TREATMENT_STATEMENT", "DISPATCH_TREATMENT_STATEMENT",
                    "LABOR_CONDITION_NOTICE"));
        }

        if (query.getDocumentType() != null && !query.getDocumentType().isBlank()) {
            wrapper.eq(Document::getDocumentType, query.getDocumentType());
        }
        if (query.getCounterpartyName() != null && !query.getCounterpartyName().isBlank()) {
            applyCounterpartyNameFilter(wrapper, query.getCounterpartyName(), currentTenant(null));
        }
        if (query.getStartDate() != null) {
            wrapper.ge(Document::getTransactionDate, query.getStartDate());
        }
        if (query.getEndDate() != null) {
            wrapper.le(Document::getTransactionDate, query.getEndDate());
        }
        if (query.getMinAmount() != null) {
            wrapper.ge(Document::getAmount, query.getMinAmount());
        }
        if (query.getMaxAmount() != null) {
            wrapper.le(Document::getAmount, query.getMaxAmount());
        }
        if (query.getDirection() != null && !query.getDirection().isBlank()) {
            wrapper.eq(Document::getDirection, query.getDirection());
        }
        if (query.getStatus() != null && !query.getStatus().isBlank()) {
            wrapper.eq(Document::getStatus, query.getStatus());
        }
        if (query.getLegalHoldFlag() != null) {
            wrapper.eq(Document::getLegalHoldFlag, query.getLegalHoldFlag());
        }

        wrapper.orderByDesc(Document::getId);

        com.baomidou.mybatisplus.extension.plugins.pagination.Page<Document> pageResult = documentMapper.selectPage(pageParam, wrapper);

        // N+1 対策: 全DocumentTypeをキャッシュ
        Map<String, String> typeNameMap = documentTypeMapper.selectList(new LambdaQueryWrapper<DocumentType>())
                .stream().collect(Collectors.toMap(DocumentType::getCode, DocumentType::getName, (a, b) -> a));

        // 取引先名はページ分をまとめて解決する（snapshot空の文書ごとのN+1回避）。
        Map<Long, String> counterpartyNames = resolveCounterpartyNameSnapshots(pageResult.getRecords());
        List<com.ses.dto.document.DocumentListDTO> dtoList = new ArrayList<>();
        for (Document doc : pageResult.getRecords()) {
            DocumentVersion latestVersion = findLatestVersion(doc.getTenantId(), doc.getId());
            String typeName = localizedDocumentTypeName(doc.getDocumentType(),
                    typeNameMap.getOrDefault(doc.getDocumentType(), doc.getDocumentType()));

            com.ses.dto.document.DocumentListDTO dto = com.ses.dto.document.DocumentListDTO.builder()
                    .id(doc.getId())
                    .tenantId(doc.getTenantId())
                    .documentType(doc.getDocumentType())
                    .documentTypeName(typeName)
                    .documentNo(doc.getDocumentNo())
                    .title(doc.getTitle())
                    .counterpartyType(doc.getCounterpartyType())
                    .counterpartyNameSnapshot(counterpartyNames.get(doc.getId()))
                    .transactionDate(doc.getTransactionDate())
                    .amount(doc.getAmount())
                    .currency(doc.getCurrency())
                    .direction(doc.getDirection())
                    .status(doc.getStatus())
                    .retentionUntil(doc.getRetentionUntil())
                    .legalHoldFlag(doc.getLegalHoldFlag())
                    .version(doc.getVersion())
                    .latestVersionNo(latestVersion != null ? latestVersion.getVersionNo() : null)
                    .latestOriginalName(latestVersion != null ? latestVersion.getOriginalName() : null)
                    .latestSizeBytes(latestVersion != null ? latestVersion.getSizeBytes() : null)
                    .latestSha256(latestVersion != null ? latestVersion.getSha256() : null)
                    .createdAt(doc.getCreatedAt())
                    .build();
            dtoList.add(dto);
        }

        com.baomidou.mybatisplus.extension.plugins.pagination.Page<com.ses.dto.document.DocumentListDTO> dtoPage =
                new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(pageResult.getCurrent(), pageResult.getSize(), pageResult.getTotal());
        dtoPage.setRecords(dtoList);
        return dtoPage;
    }

    @Override
    public com.baomidou.mybatisplus.extension.plugins.pagination.Page<com.ses.dto.document.DocumentDisposalListDTO>
            searchDisposalRequests(String status, Long requestId, Long page, Long pageSize) {
        assertAdminUser();
        // 承認・実行（getDocumentOrThrow）と同じ tenant・法人境界の文書の申請だけを出す。
        LambdaQueryWrapper<Document> documents = new LambdaQueryWrapper<Document>()
                .eq(Document::getTenantId, currentTenant(null))
                .eq(Document::getDeletedFlag, 0);
        applyDigitalInvoiceLegalEntityFilter(documents);
        com.baomidou.mybatisplus.extension.plugins.pagination.Page<com.ses.dto.document.DocumentDisposalListDTO> pageParam =
                com.ses.common.util.PageUtils.safePage(page, pageSize, 100L);
        var result = documentDisposalRequestMapper.selectDisposalPage(pageParam, documents,
                status == null || status.isBlank() ? null : status, requestId);

        Map<String, String> typeNames = documentTypeMapper.selectList(new LambdaQueryWrapper<DocumentType>())
                .stream().collect(Collectors.toMap(DocumentType::getCode, DocumentType::getName, (a, b) -> a));
        Long currentUserId = SecurityUtils.currentUserId();
        for (com.ses.dto.document.DocumentDisposalListDTO row : result.getRecords()) {
            row.setDocumentTypeName(localizedDocumentTypeName(row.getDocumentType(),
                    typeNames.getOrDefault(row.getDocumentType(), row.getDocumentType())));
            row.setSystemRequest(row.getRequestedBy() != null && row.getRequestedBy()
                    == com.ses.service.document.DocumentEligibilityService.SYSTEM_REQUESTER);
            row.setRequestedByMe(currentUserId != null && currentUserId.equals(row.getRequestedBy()));
        }
        return result;
    }

    @Override
    public com.ses.dto.document.DocumentDetailDTO getDocumentDetail(Long documentId) {
        Document doc = getDocumentOrThrow(documentId);
        assertDocumentAccessAllowed(doc);
        DocumentType type = documentTypeMapper.selectOne(new LambdaQueryWrapper<DocumentType>().eq(DocumentType::getCode, doc.getDocumentType()));

        List<DocumentVersion> versionEntities = findVersions(doc.getTenantId(), documentId);
        List<com.ses.dto.document.DocumentVersionDTO> versionDTOs = new ArrayList<>();
        for (DocumentVersion v : versionEntities) {
            versionDTOs.add(com.ses.dto.document.DocumentVersionDTO.builder()
                    .id(v.getId())
                    .documentId(v.getDocumentId())
                    .versionNo(v.getVersionNo())
                    .storageKey(null)
                    .originalName(v.getOriginalName())
                    .contentType(v.getContentType())
                    .sizeBytes(v.getSizeBytes())
                    .sha256(v.getSha256())
                    .sourceType(v.getSourceType())
                    .businessKey(v.getBusinessKey())
                    .versionDiscriminator(v.getVersionDiscriminator())
                    .externalId(v.getExternalId())
                    .scanStatus(v.getScanStatus())
                    .changeReason(v.getChangeReason())
                    .createdBy(v.getCreatedBy())
                    .createdAt(v.getCreatedAt())
                    .build());
        }

        List<DocumentLink> linkEntities = documentLinkMapper.selectList(new LambdaQueryWrapper<DocumentLink>()
                .eq(DocumentLink::getDocumentId, documentId)
                .eq(DocumentLink::getTenantId, doc.getTenantId()));
        List<com.ses.dto.document.DocumentLinkDTO> linkDTOs = new ArrayList<>();
        for (DocumentLink l : linkEntities) {
            // 内部コード・内部IDではなく業務上の番号・名称で表示する（#312）
            String targetName = resolveLinkTargetName(l, doc.getTenantId());
            linkDTOs.add(com.ses.dto.document.DocumentLinkDTO.builder()
                    .id(l.getId())
                    .documentId(l.getDocumentId())
                    .targetType(l.getTargetType())
                    .targetId(l.getTargetId())
                    .targetName(targetName)
                    .targetUrl(targetName == null ? null : linkTargetUrl(l))
                    .createdAt(l.getCreatedAt())
                    .build());
        }

        DocumentDisposalRequest latestDisposal = documentDisposalRequestMapper.selectOne(
                new LambdaQueryWrapper<DocumentDisposalRequest>()
                        .eq(DocumentDisposalRequest::getDocumentId, documentId)
                        .orderByDesc(DocumentDisposalRequest::getId).last("LIMIT 1"));

        return com.ses.dto.document.DocumentDetailDTO.builder()
                // 廃棄申請ボタンの可否は端末時計でなくサーバーの今日で判定する（#1470補足）。
                .serverToday(LocalDate.now())
                .operable(isOperable(doc))
                .disposalRequestId(latestDisposal == null ? null : latestDisposal.getId())
                .disposalRequestStatus(latestDisposal == null ? null : latestDisposal.getStatus())
                .id(doc.getId())
                .tenantId(doc.getTenantId())
                .documentType(doc.getDocumentType())
                .documentTypeName(localizedDocumentTypeName(doc.getDocumentType(),
                        type != null ? type.getName() : doc.getDocumentType()))
                .documentNo(doc.getDocumentNo())
                .title(doc.getTitle())
                .counterpartyType(doc.getCounterpartyType())
                .counterpartyId(doc.getCounterpartyId())
                .counterpartyNameSnapshot(resolveCounterpartyNameSnapshot(doc))
                .transactionDate(doc.getTransactionDate())
                .amount(doc.getAmount())
                .currency(doc.getCurrency())
                .direction(doc.getDirection())
                .status(doc.getStatus())
                .retentionUntil(doc.getRetentionUntil())
                .retentionStartRule(type == null ? null : type.getRetentionStartRule())
                .retentionYears(type == null ? null : type.getRetentionYears())
                .legalHoldFlag(doc.getLegalHoldFlag())
                .version(doc.getVersion())
                .createdAt(doc.getCreatedAt())
                .updatedAt(doc.getUpdatedAt())
                .versions(versionDTOs)
                .links(linkDTOs)
                .build();
    }

    /** 文書種別コード → {@code document.type.*} キーの接尾辞（document/list.html の選択肢と同一集合）。 */
    private static final Map<String, String> DOCUMENT_TYPE_MESSAGE_SUFFIX = Map.ofEntries(
            Map.entry("CONTRACT", "contract"),
            Map.entry("INVOICE_OUT", "invoiceOut"),
            Map.entry("INVOICE_IN", "invoiceIn"),
            Map.entry("QUOTATION", "quotation"),
            Map.entry("WORK_REPORT", "workReport"),
            Map.entry("SIGNED_PDF", "signedPdf"),
            Map.entry("ESIGN_CERT", "esignCert"),
            Map.entry("DISPATCH_LEDGER", "dispatchLedger"),
            Map.entry("ORDER_RECEIVED", "orderReceived"),
            Map.entry("ORDER_ACKNOWLEDGEMENT", "orderAcknowledgement"),
            Map.entry("ACCEPTANCE", "acceptance"),
            Map.entry("INDIVIDUAL_CONTRACT", "individualContract"),
            Map.entry("DISPATCH_NOTICE", "dispatchNotice"),
            Map.entry("EMPLOYMENT_CONDITIONS_STATEMENT", "employmentConditionsStatement"),
            Map.entry("RECEIPT", "receipt"),
            Map.entry("SKILL_SHEET", "skillSheet"),
            Map.entry("RESUME_INGESTION", "resumeIngestion"),
            Map.entry("IMPORT", "import"),
            Map.entry("BP_SUBMISSION", "bpSubmission"),
            Map.entry("CERTIFICATION_EVIDENCE", "certificationEvidence"),
            Map.entry("CHANGE_REQUEST_ATTACHMENT", "changeRequestAttachment"),
            Map.entry("SERVICE_REQUEST_ATTACHMENT", "serviceRequestAttachment"),
            Map.entry("MANAGEMENT_REPORT", "managementReport"),
            Map.entry("PRIVATE_NOTE", "privateNote"),
            Map.entry("BP_ORDER", "bpOrder"),
            Map.entry("BP_ORDER_ACK", "bpOrderAck"),
            Map.entry("ISSUER_IMAGE", "issuerImage"),
            Map.entry("GL_PERIOD_ARCHIVE", "glPeriodArchive"),
            Map.entry("HIRING_TREATMENT_STATEMENT", "hiringTreatmentStatement"),
            Map.entry("DISPATCH_TREATMENT_STATEMENT", "dispatchTreatmentStatement"),
            Map.entry("LABOR_AGREEMENT", "laborAgreement"),
            Map.entry("CLIENT_TREATMENT_INFO", "clientTreatmentInfo"),
            Map.entry("TREATMENT_EXPLANATION_MATERIAL", "treatmentExplanationMaterial"),
            Map.entry("LABOR_CONDITION_NOTICE", "laborConditionNotice"),
            Map.entry("HEALTH_POLICY", "healthPolicy"),
            Map.entry("HEALTH_CHECKUP_RECORD", "healthCheckupRecord"),
            Map.entry("HEALTH_DOCTOR_REPORT", "healthDoctorReport"),
            Map.entry("HEALTH_STRESS_GROUP", "healthStressGroup"),
            Map.entry("HEALTH_STRESS_RULE", "healthStressRule"));

    /**
     * 一覧・詳細の文書種別バッジ名を表示言語で解決する（#754）。
     * マスタ（{@code m_document_type.name}）は日本語名のため、そのまま返すと
     * zh-CN/ko/en 表示でも日本語が残る。対応キーが無い種別（追加マスタ等）と
     * MessageSource 未配線の単体構成ではマスタ名へ落とす。
     */
    private String localizedDocumentTypeName(String documentType, String masterName) {
        String suffix = documentType == null ? null : DOCUMENT_TYPE_MESSAGE_SUFFIX.get(documentType);
        org.springframework.context.MessageSource source =
                messageSourceProvider == null ? null : messageSourceProvider.getIfAvailable();
        if (suffix == null || source == null) {
            return masterName;
        }
        String key = "document.type." + suffix;
        try {
            String resolved = source.getMessage(key, null, masterName,
                    org.springframework.context.i18n.LocaleContextHolder.getLocale());
            return resolved == null || resolved.equals(key) ? masterName : resolved;
        } catch (RuntimeException unresolved) {
            return masterName;
        }
    }

    /**
     * 業務リンク先の表示名（契約番号・見積番号・注文番号・請求書番号・氏名等）を解決する（#312）。
     * tenant境界を確認できない対象は名称を返さない（他tenantの業務番号を漏らさない）。
     */
    private String resolveLinkTargetName(DocumentLink link, String tenantId) {
        if (link == null || link.getTargetType() == null || link.getTargetId() == null || tenantId == null) {
            return null;
        }
        Long targetId = link.getTargetId();
        try {
            switch (link.getTargetType()) {
                case "CONTRACT" -> {
                    if (contractMapper == null) return null;
                    var contract = contractMapper.selectByIdForTenant(targetId, tenantId);
                    return contract == null ? null : contract.getContractNo();
                }
                case "SALES_ORDER" -> {
                    if (salesOrderMapper == null) return null;
                    var order = salesOrderMapper.selectOne(new LambdaQueryWrapper<com.ses.entity.SalesOrder>()
                            .eq(com.ses.entity.SalesOrder::getId, targetId)
                            .eq(com.ses.entity.SalesOrder::getTenantId, tenantId));
                    return order == null ? null : order.getOrderNo();
                }
                case "QUOTATION" -> {
                    if (quotationMapper == null) return null;
                    var quotation = quotationMapper.selectById(targetId);
                    // 見積自体にtenant列が無いため、顧客のtenant所有権で境界を確認する
                    if (quotation == null || !isCustomerInTenant(quotation.getCustomerId(), tenantId)) return null;
                    return quotation.getQuotationNo();
                }
                case "INVOICE" -> {
                    if (invoiceMapper == null) return null;
                    var invoice = invoiceMapper.selectById(targetId);
                    if (invoice == null || !isCustomerInTenant(invoice.getCustomerId(), tenantId)) return null;
                    return invoice.getInvoiceNo();
                }
                case "ENGINEER" -> {
                    if (engineerMapper == null) return null;
                    var engineer = engineerMapper.selectByIdForTenant(targetId, tenantId);
                    return engineer == null ? null : engineer.getFullName();
                }
                case "PROJECT" -> {
                    if (projectMapper == null) return null;
                    var project = projectMapper.selectByIdForTenant(targetId, tenantId);
                    return project == null ? null : project.getProjectName();
                }
                case "CUSTOMER" -> {
                    if (customerMapper == null) return null;
                    var customer = customerMapper.selectByIdForTenant(targetId, tenantId);
                    return customer == null ? null : customer.getCompanyName();
                }
                case "IMPORT_JOB", "RESUME_INGESTION" -> {
                    // 取込ジョブの紐付け先（#533・#850）。ジョブ番号と同じIDで示し、氏名等は出さない
                    return "#" + targetId;
                }
                default -> {
                    return null;
                }
            }
        } catch (Exception e) {
            // 表示名解決の失敗で文書詳細自体を止めない
            log.warn("[文書台帳] 業務リンク表示名の解決に失敗しました: type={} id={} error={}",
                    link.getTargetType(), targetId, e.getMessage());
            return null;
        }
    }

    private boolean isCustomerInTenant(Long customerId, String tenantId) {
        return customerId != null && customerMapper != null
                && customerMapper.selectByIdForTenant(customerId, tenantId) != null;
    }

    /** 見積書など、業務の画面と同じ人にだけ見せる文書の規則（#1507）。未配線のsliceでは見せない（fail-closed）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.document.LinkedDocumentAccess linkedDocumentAccess;

    /** 原価を見られない利用者へ見せない契約書か（#1869）。 */
    private boolean isHiddenBpContract(Document doc) {
        return linkedDocumentAccess != null
                && com.ses.service.document.LinkedDocumentAccess.CONTRACT_TYPE.equals(doc.getDocumentType())
                && !linkedDocumentAccess.hiddenBpContractIds(List.of(doc.getId())).isEmpty();
    }

    private Set<String> hiddenLinkedDocumentTypes() {
        return linkedDocumentAccess == null
                ? com.ses.service.document.LinkedDocumentAccess.allRuledDocumentTypes()
                : linkedDocumentAccess.hiddenDocumentTypes();
    }

    /**
     * 法的ホールドの設定・解除と廃棄申請の可否。閲覧できることに加え、閲覧とダウンロードだけを開いた種別
     * （#1507）では管理者に限る。それ以外の種別は、従来どおり閲覧できる人が操作できる。
     */
    private void assertDocumentOperationAllowed(Document doc) {
        assertDocumentAccessAllowed(doc);
        if (!isOperable(doc)) {
            throw BusinessException.of(403, "error.forbidden");
        }
    }

    private static boolean isOperable(Document doc) {
        return "管理者".equals(SecurityUtils.currentRole())
                || !com.ses.service.document.LinkedDocumentAccess.isAdminOperatedType(doc.getDocumentType());
    }

    /** 閲覧者が開けない画面へのURLを返さないための判定（#1508）。未配線のsliceでは従来どおり返す。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.MenuAccessService menuAccessService;

    /** 業務リンク先画面のURL（#312）。対象画面が無い種別と、閲覧者が開けない画面は null（リンクなし表示）。 */
    private String linkTargetUrl(DocumentLink link) {
        Long targetId = link.getTargetId();
        String url = switch (link.getTargetType()) {
            case "CONTRACT" -> "/contract/detail/" + targetId;
            case "SALES_ORDER" -> "/sales-order?openId=" + targetId;
            case "QUOTATION" -> "/quotation?openId=" + targetId;
            case "INVOICE" -> "/invoice?invoiceId=" + targetId;
            case "ENGINEER" -> "/engineer/detail?id=" + targetId;
            case "PROJECT" -> "/project/detail?id=" + targetId;
            case "CUSTOMER" -> "/customer/" + targetId;
            default -> null;
        };
        return url == null || menuAccessService == null || menuAccessService.canCurrentUserOpenPath(url)
                ? url : null;
    }

    @Override
    public Set<Long> findAccessibleDocumentIds(Collection<Long> documentIds) {
        if (documentIds == null || documentIds.isEmpty()) {
            return Set.of();
        }
        List<Long> distinctIds = documentIds.stream().filter(java.util.Objects::nonNull).distinct().toList();
        if (distinctIds.isEmpty()) {
            return Set.of();
        }
        String tenantId = currentTenant(null);
        List<Document> docs = documentMapper.selectList(new LambdaQueryWrapper<Document>()
                .in(Document::getId, distinctIds)
                .eq(Document::getTenantId, tenantId));
        if (docs == null || docs.isEmpty()) {
            return Set.of();
        }
        org.springframework.security.core.Authentication auth =
                org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        boolean isAdmin = auth != null && auth.getAuthorities().stream()
                .anyMatch(a -> "ROLE_管理者".equals(a.getAuthority()));
        Set<Long> accessible = new HashSet<>();
        if (isAdmin) {
            for (Document doc : docs) {
                try {
                    assertDigitalInvoiceDocumentAccess(doc);
                    accessible.add(doc.getId());
                } catch (BusinessException ignored) {
                    // 法人境界を越える電子インボイスは不可
                }
            }
            return accessible;
        }
        Set<String> hiddenTypes = hiddenLinkedDocumentTypes();
        boolean isHr = com.ses.common.util.SecurityUtils.isHrRole();
        Set<String> hrDeniedTypes = Set.of("ORDER_RECEIVED", "ORDER_ACKNOWLEDGEMENT", "ACCEPTANCE");
        List<Document> linkCheckedDocs = new ArrayList<>();
        for (Document doc : docs) {
            try {
                assertDigitalInvoiceDocumentAccess(doc);
            } catch (BusinessException ignored) {
                continue;
            }
            String docType = doc.getDocumentType();
            if (docType != null && FILE_SCOPE_SPECIAL_DOCUMENT_TYPES.contains(docType)) {
                try {
                    assertFileScopeSpecialDocumentAccess(doc);
                    accessible.add(doc.getId());
                } catch (BusinessException ignored) {
                    // 専用ACLで拒否
                }
                continue;
            }
            if (docType != null && hiddenTypes.contains(docType)) {
                continue;
            }
            if (isHr && hrDeniedTypes.contains(docType)) {
                continue;
            }
            linkCheckedDocs.add(doc);
        }
        if (linkCheckedDocs.isEmpty()) {
            return accessible;
        }
        if (linkedDocumentAccess != null) {
            Set<Long> hiddenBpContracts = linkedDocumentAccess.hiddenBpContractIds(linkCheckedDocs.stream()
                    .filter(doc -> com.ses.service.document.LinkedDocumentAccess.CONTRACT_TYPE.equals(doc.getDocumentType()))
                    .map(Document::getId).toList());
            linkCheckedDocs.removeIf(doc -> hiddenBpContracts.contains(doc.getId()));
            if (linkCheckedDocs.isEmpty()) {
                return accessible;
            }
        }
        List<Long> linkDocIds = linkCheckedDocs.stream().map(Document::getId).toList();
        List<DocumentLink> allLinks = documentLinkMapper.selectList(new LambdaQueryWrapper<DocumentLink>()
                .in(DocumentLink::getDocumentId, linkDocIds)
                .eq(DocumentLink::getTenantId, tenantId));
        Map<Long, List<DocumentLink>> linksByDocId = new HashMap<>();
        boolean hasLinkedAccessTarget = false;
        if (allLinks != null) {
            for (DocumentLink link : allLinks) {
                linksByDocId.computeIfAbsent(link.getDocumentId(), ignored -> new ArrayList<>()).add(link);
                if (linkedDocumentAccess != null && com.ses.service.document.LinkedDocumentAccess.covers(link.getTargetType())) {
                    hasLinkedAccessTarget = true;
                }
            }
        }
        // LinkedDocumentAccess の対象文書はページ全体で1回だけまとめて判定する（#1525 review 低1）。
        Set<Long> visibleLinkedDocIds = hasLinkedAccessTarget
                ? linkedDocumentAccess.visibleDocumentIds(tenantId, linkDocIds) : Set.of();
        for (Document doc : linkCheckedDocs) {
            if ("ACCEPTANCE".equals(doc.getDocumentType())) {
                try {
                    assertDocumentAccessAllowed(doc);
                    accessible.add(doc.getId());
                } catch (BusinessException ignored) {
                    // 検収の契約スコープ外
                }
                continue;
            }
            List<DocumentLink> links = linksByDocId.getOrDefault(doc.getId(), List.of());
            if (links.isEmpty()) {
                continue;
            }
            if (isAnyLinkAllowed(doc, links, isHr, visibleLinkedDocIds)) {
                accessible.add(doc.getId());
            }
        }
        return accessible;
    }

    private boolean isAnyLinkAllowed(Document doc, List<DocumentLink> links, boolean isHr,
                                     Set<Long> visibleLinkedDocIds) {
        if (visibleLinkedDocIds.contains(doc.getId())) {
            return true;
        }
        for (DocumentLink link : links) {
            if (com.ses.service.document.LinkedDocumentAccess.covers(link.getTargetType())) {
                continue;
            }
            try {
                String type = link.getTargetType();
                Long targetId = link.getTargetId();
                if ("ASSET_ASSIGNMENT".equals(type) || "ASSET_LOST_INCIDENT".equals(type)) {
                    if (assetScopeService != null
                            && assetScopeService.isAccessibleByDocumentLink(doc.getId(), SecurityUtils.currentRole(), SecurityUtils.currentUserId())) {
                        return true;
                    }
                } else if ("CUSTOMER".equals(type)) {
                    dataScopeService.assertAllowedCustomer(targetId);
                    return true;
                } else if ("ENGINEER".equals(type)) {
                    dataScopeService.assertAllowedEngineer(targetId);
                    return true;
                } else if ("CONTRACT".equals(type)) {
                    dataScopeService.assertAllowedContract(targetId);
                    return true;
                } else if ("PROJECT".equals(type)) {
                    dataScopeService.assertAllowedProject(targetId);
                    return true;
                } else if ("PROPOSAL".equals(type)) {
                    dataScopeService.assertAllowedProposal(targetId);
                    return true;
                } else if ("SALES_ORDER".equals(type)) {
                    if (isHr) {
                        continue;
                    }
                    com.ses.entity.SalesOrder salesOrder = salesOrderMapper == null ? null
                            : salesOrderMapper.selectById(targetId);
                    if (salesOrder != null) {
                        dataScopeService.assertAllowedCustomer(salesOrder.getCustomerId());
                        return true;
                    }
                } else if ("RESUME_INGESTION".equals(type)) {
                    assertResumeIngestionDocumentAllowed(doc, targetId);
                    return true;
                }
            } catch (BusinessException ignored) {
                // 次のリンクを試行
            }
        }
        return false;
    }

    @Override
    public void assertDocumentAccessAllowed(Document doc) {
        // 管理者も法人境界は越えない。歴史NULLは修復完了までfail-closedとする。
        assertDigitalInvoiceDocumentAccess(doc);
        // FileScopeValidationService と同一の専用種別ACL（RECEIPT/CRA/PRIVATE_NOTE）。
        // リンク DataScope より先に適用し、営業が ENGINEER リンク経由で領収書へ到達できないようにする。
        if (doc != null && doc.getDocumentType() != null
                && FILE_SCOPE_SPECIAL_DOCUMENT_TYPES.contains(doc.getDocumentType())) {
            assertFileScopeSpecialDocumentAccess(doc);
            return;
        }
        org.springframework.security.core.Authentication auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        boolean isAdmin = auth != null && auth.getAuthorities().stream().anyMatch(a -> "ROLE_管理者".equals(a.getAuthority()));
        if (isAdmin) {
            return;
        }
        // #1507: 一覧に出さない種別は、他のリンク経由でも開かせない。
        if (doc.getDocumentType() != null && hiddenLinkedDocumentTypes().contains(doc.getDocumentType())) {
            throw BusinessException.of(403, "error.forbidden");
        }

        // 種別ごとの規則（ここと呼出し先の private method、FileScopeValidationService）へ SKILL_SHEET を加えるときは、
        // NF01 二者確認の可視性（DocumentEvidenceEligibility#visibleEvidenceCandidate。ENGINEER link の data scope だけを見る）も
        // 同じ規則へ合わせ直す。DocumentEvidenceEligibilityTest が source を読んで SKILL_SHEET が無いことを固定している（RB-NF01 D-P3-1）。
        boolean isHr = com.ses.common.util.SecurityUtils.isHrRole();
        if (isHiddenBpContract(doc)) {
            throw BusinessException.of(403, "error.forbidden");
        }
        if (isHr) {
            if (Set.of("ORDER_RECEIVED", "ORDER_ACKNOWLEDGEMENT", "ACCEPTANCE").contains(doc.getDocumentType())) {
                throw BusinessException.of(403, "error.forbidden");
            }
        }

        if ("ACCEPTANCE".equals(doc.getDocumentType()) && acceptanceMapper != null) {
            com.ses.entity.Acceptance acceptance = acceptanceMapper.selectOne(
                    new LambdaQueryWrapper<com.ses.entity.Acceptance>().eq(com.ses.entity.Acceptance::getDocumentId, doc.getId()));
            if (acceptance != null) {
                java.time.LocalDate monthEnd = acceptance.getWorkMonth() != null && !acceptance.getWorkMonth().isBlank()
                        ? java.time.YearMonth.parse(acceptance.getWorkMonth()).atEndOfMonth()
                        : java.time.LocalDate.now();
                Set<Long> allowedContracts = dataScopeService.allowedContractIdsAsOf(monthEnd);
                if (allowedContracts != null && !allowedContracts.contains(acceptance.getContractId())) {
                    throw BusinessException.of(403, "error.forbidden");
                }
            }
        }

        List<DocumentLink> links = documentLinkMapper.selectList(
                new LambdaQueryWrapper<DocumentLink>().eq(DocumentLink::getDocumentId, doc.getId())
                        .eq(DocumentLink::getTenantId, currentTenant(null)));
        if (links.isEmpty()) {
            throw BusinessException.of(403, "error.forbidden");
        }

        boolean anyAllowed = false;
        for (DocumentLink link : links) {
            try {
                String type = link.getTargetType();
                Long targetId = link.getTargetId();
                if ("ASSET_ASSIGNMENT".equals(type) || "ASSET_LOST_INCIDENT".equals(type)) {
                    if (assetScopeService != null
                            && assetScopeService.isAccessibleByDocumentLink(doc.getId(), SecurityUtils.currentRole(), SecurityUtils.currentUserId())) {
                        anyAllowed = true;
                        break;
                    }
                } else if ("CUSTOMER".equals(type)) {
                    dataScopeService.assertAllowedCustomer(targetId);
                    anyAllowed = true;
                    break;
                } else if ("ENGINEER".equals(type)) {
                    dataScopeService.assertAllowedEngineer(targetId);
                    anyAllowed = true;
                    break;
                } else if ("CONTRACT".equals(type)) {
                    if ("ACCEPTANCE".equals(doc.getDocumentType()) && acceptanceMapper != null) {
                        com.ses.entity.Acceptance acc = acceptanceMapper.selectOne(
                                new LambdaQueryWrapper<com.ses.entity.Acceptance>().eq(com.ses.entity.Acceptance::getDocumentId, doc.getId()));
                        if (acc != null) {
                            java.time.LocalDate monthEnd = acc.getWorkMonth() != null && !acc.getWorkMonth().isBlank()
                                    ? java.time.YearMonth.parse(acc.getWorkMonth()).atEndOfMonth()
                                    : java.time.LocalDate.now();
                            Set<Long> allowedContracts = dataScopeService.allowedContractIdsAsOf(monthEnd);
                            if (allowedContracts != null && allowedContracts.contains(acc.getContractId())) {
                                anyAllowed = true;
                                break;
                            } else {
                                throw BusinessException.of(403, "error.forbidden");
                            }
                        }
                    }
                    dataScopeService.assertAllowedContract(targetId);
                    anyAllowed = true;
                    break;
                } else if ("PROJECT".equals(type)) {
                    dataScopeService.assertAllowedProject(targetId);
                    anyAllowed = true;
                    break;
                } else if ("PROPOSAL".equals(type)) {
                    dataScopeService.assertAllowedProposal(targetId);
                    anyAllowed = true;
                    break;
                } else if ("SALES_ORDER".equals(type)) {
                    if (isHr) {
                        throw BusinessException.of(403, "error.forbidden");
                    }
                    // 注文書原本・注文請書は注文一覧と同じscope（顧客DataScope）で見せる
                    com.ses.entity.SalesOrder salesOrder = salesOrderMapper == null ? null
                            : salesOrderMapper.selectById(targetId);
                    if (salesOrder != null) {
                        dataScopeService.assertAllowedCustomer(salesOrder.getCustomerId());
                        anyAllowed = true;
                        break;
                    }
                } else if ("RESUME_INGESTION".equals(type)) {
                    // #850: 取込原本は一覧に出るのに詳細だけ403だった。原本ファイルの
                    // FileScope規則（resume-ingestionメニュー保持者＋変換先要員のDataScope）と
                    // 同じ境界で詳細も開き、営業等へは一覧・詳細とも出さない。
                    assertResumeIngestionDocumentAllowed(doc, targetId);
                    anyAllowed = true;
                    break;
                } else if (linkedDocumentAccess != null
                        && linkedDocumentAccess.canView(type, targetId, currentTenant(null))) {
                    // #1507: 見積書など。一覧・ダウンロードと同じ規則で開く。
                    anyAllowed = true;
                    break;
                }
                // 未対応・未定義のターゲットタイプはスキップ（fail-closed）
            } catch (BusinessException ignored) {
                // 次のリンクを試行
            }
        }
        if (!anyAllowed) {
            throw BusinessException.of(403, "error.forbidden");
        }
    }

    /**
     * スキルシート取込原本（RESUME_INGESTION）の閲覧可否（#850）。
     * 取込画面（resume-ingestionメニュー）は管理者・HRだけに配られているため、
     * 管理者以外の詳細・一覧はメニュー保持者（実質HR）に限る。変換先要員が
     * 決まっている原本は、その要員のDataScopeも満たすこと（原本ファイルの
     * FileScopeValidationService の規則と同一）。判定材料が欠ければfail-closed。
     */
    private boolean canAccessResumeIngestionDocuments() {
        String role = SecurityUtils.currentRole();
        if (role == null || menuCacheServiceProvider == null) {
            return false;
        }
        com.ses.service.MenuCacheService menuCacheService = menuCacheServiceProvider.getIfAvailable();
        return menuCacheService != null
                && menuCacheService.getMenuKeysByRole(role).contains("resume-ingestion");
    }

    private void assertResumeIngestionDocumentAllowed(Document doc, Long ingestionId) {
        if (doc == null || !"RESUME_INGESTION".equals(doc.getDocumentType())
                || !canAccessResumeIngestionDocuments() || resumeIngestionMapper == null
                || ingestionId == null) {
            throw BusinessException.of(403, "error.forbidden");
        }
        com.ses.entity.ResumeIngestion ingestion =
                resumeIngestionMapper.selectByIdForTenant(ingestionId, currentTenant(null));
        if (ingestion == null) {
            throw BusinessException.of(403, "error.forbidden");
        }
        if (ingestion.getConvertedEngineerId() != null) {
            dataScopeService.assertAllowedEngineer(ingestion.getConvertedEngineerId());
        }
    }

    /**
     * 一覧のDataScope絞り込み中でも、詳細を開ける取込原本だけを母集団へ残す（#850）。
     * 変換先要員がscope外の原本は詳細403になるため一覧にも出さない。
     */
    private Set<Long> allowedResumeIngestionDocumentIds(Set<Long> allowedEngineers) {
        if (!canAccessResumeIngestionDocuments() || resumeIngestionMapper == null) {
            return Set.of();
        }
        // 一覧のたびに全件読まないよう、必要列だけ取得し変換先scopeはSQL側で絞る（#850）。
        List<DocumentLink> resumeLinks = documentLinkMapper.selectList(
                new LambdaQueryWrapper<DocumentLink>()
                        .select(DocumentLink::getDocumentId, DocumentLink::getTargetId)
                        .eq(DocumentLink::getTenantId, currentTenant(null))
                        .eq(DocumentLink::getTargetType, "RESUME_INGESTION"));
        if (resumeLinks == null || resumeLinks.isEmpty()) {
            return Set.of();
        }
        Set<Long> ingestionIds = resumeLinks.stream().map(DocumentLink::getTargetId)
                .filter(java.util.Objects::nonNull).collect(Collectors.toSet());
        if (ingestionIds.isEmpty()) {
            return Set.of();
        }
        LambdaQueryWrapper<com.ses.entity.ResumeIngestion> ingestionWrapper =
                new LambdaQueryWrapper<com.ses.entity.ResumeIngestion>()
                        .select(com.ses.entity.ResumeIngestion::getId)
                        .eq(com.ses.entity.ResumeIngestion::getTenantId, currentTenant(null))
                        .in(com.ses.entity.ResumeIngestion::getId, ingestionIds);
        // 変換先未定（null）か、変換先がscope内のものだけが詳細を開ける。
        if (allowedEngineers != null && !allowedEngineers.isEmpty()) {
            ingestionWrapper.and(w -> w.isNull(com.ses.entity.ResumeIngestion::getConvertedEngineerId)
                    .or().in(com.ses.entity.ResumeIngestion::getConvertedEngineerId, allowedEngineers));
        } else {
            ingestionWrapper.isNull(com.ses.entity.ResumeIngestion::getConvertedEngineerId);
        }
        List<com.ses.entity.ResumeIngestion> ingestions = resumeIngestionMapper.selectList(ingestionWrapper);
        if (ingestions == null || ingestions.isEmpty()) {
            return Set.of();
        }
        Set<Long> allowedIngestionIds = ingestions.stream()
                .filter(ingestion -> ingestion.getConvertedEngineerId() == null
                        || (allowedEngineers != null
                        && allowedEngineers.contains(ingestion.getConvertedEngineerId())))
                .map(com.ses.entity.ResumeIngestion::getId)
                .collect(Collectors.toSet());
        return resumeLinks.stream()
                .filter(link -> allowedIngestionIds.contains(link.getTargetId()))
                .map(DocumentLink::getDocumentId)
                .collect(Collectors.toSet());
    }

    /**
     * 登録時の取引先名snapshot（#310）。呼び出し側が渡さなかった場合は取引先IDから
     * tenant一致を確認して補完する。これにより見積書・注文請書・契約書・請求書等の
     * PDF発行経路が個別に名称を渡さなくても台帳に取引先が記録される。
     * 解決できない（他tenant・削除済み・未配線）場合は null のまま登録を止めない。
     */
    private String resolveCounterpartyNameForRegistration(String snapshot, String counterpartyType,
                                                          Long counterpartyId, String tenantId) {
        if (snapshot != null && !snapshot.isBlank()) {
            return snapshot;
        }
        return resolveCounterpartyName(counterpartyType, counterpartyId, tenantId);
    }

    @Override
    public String resolveCounterpartyNameSnapshot(Document doc) {
        if (doc == null) {
            return null;
        }
        if (doc.getCounterpartyNameSnapshot() != null && !doc.getCounterpartyNameSnapshot().isBlank()) {
            return doc.getCounterpartyNameSnapshot();
        }
        // snapshot空の既存文書は取引先IDから解決して表示する（#310）
        return resolveCounterpartyName(doc.getCounterpartyType(), doc.getCounterpartyId(), doc.getTenantId());
    }

    /**
     * 批量版（#310）。snapshot空の文書だけを tenant×取引先種別ごとにまとめ、
     * 顧客・BP会社を IN 検索（500件ずつ）で引く。文書ごとの selectByIdForTenant
     * （一覧・エクスポートでの N+1）を避ける。解決できない文書は null のまま。
     */
    @Override
    public Map<Long, String> resolveCounterpartyNameSnapshots(Collection<Document> docs) {
        Map<Long, String> names = new HashMap<>();
        if (docs == null || docs.isEmpty()) {
            return names;
        }
        Map<String, Set<Long>> customerIdsByTenant = new HashMap<>();
        Map<String, Set<Long>> bpIdsByTenant = new HashMap<>();
        for (Document doc : docs) {
            if (doc == null || doc.getId() == null) {
                continue;
            }
            if (doc.getCounterpartyNameSnapshot() != null && !doc.getCounterpartyNameSnapshot().isBlank()) {
                names.put(doc.getId(), doc.getCounterpartyNameSnapshot());
                continue;
            }
            names.put(doc.getId(), null);
            if (doc.getCounterpartyId() == null || doc.getTenantId() == null) {
                continue;
            }
            if ("CUSTOMER".equals(doc.getCounterpartyType())) {
                customerIdsByTenant.computeIfAbsent(doc.getTenantId(), k -> new HashSet<>())
                        .add(doc.getCounterpartyId());
            } else if ("BP".equals(doc.getCounterpartyType())) {
                bpIdsByTenant.computeIfAbsent(doc.getTenantId(), k -> new HashSet<>())
                        .add(doc.getCounterpartyId());
            }
        }
        Map<String, String> resolved = new HashMap<>();
        customerIdsByTenant.forEach((tenantId, ids) -> {
            if (customerMapper == null) {
                return;
            }
            try {
                for (List<Long> chunk : chunks(ids)) {
                    customerMapper.selectList(new LambdaQueryWrapper<com.ses.entity.Customer>()
                                    .select(com.ses.entity.Customer::getId, com.ses.entity.Customer::getCompanyName)
                                    .eq(com.ses.entity.Customer::getTenantId, tenantId)
                                    .in(com.ses.entity.Customer::getId, chunk))
                            .forEach(c -> resolved.put("CUSTOMER|" + tenantId + "|" + c.getId(), c.getCompanyName()));
                }
            } catch (Exception e) {
                log.warn("[文書台帳] 取引先名の批量解決に失敗しました: type=CUSTOMER error={}", e.getMessage());
            }
        });
        bpIdsByTenant.forEach((tenantId, ids) -> {
            Long legacyTenantId = legacyBpTenantId(tenantId);
            if (bpCompanyMapper == null || legacyTenantId == null) {
                return;
            }
            try {
                for (List<Long> chunk : chunks(ids)) {
                    bpCompanyMapper.selectList(new LambdaQueryWrapper<com.ses.entity.BpCompany>()
                                    .select(com.ses.entity.BpCompany::getId, com.ses.entity.BpCompany::getLegalName)
                                    .eq(com.ses.entity.BpCompany::getTenantId, legacyTenantId)
                                    .in(com.ses.entity.BpCompany::getId, chunk))
                            .forEach(bp -> resolved.put("BP|" + tenantId + "|" + bp.getId(), bp.getLegalName()));
                }
            } catch (Exception e) {
                log.warn("[文書台帳] 取引先名の批量解決に失敗しました: type=BP error={}", e.getMessage());
            }
        });
        for (Document doc : docs) {
            if (doc == null || doc.getId() == null || names.get(doc.getId()) != null) {
                continue;
            }
            String name = resolved.get(doc.getCounterpartyType() + "|" + doc.getTenantId() + "|" + doc.getCounterpartyId());
            if (name != null) {
                names.put(doc.getId(), name);
            }
        }
        return names;
    }

    /** IN 句が際限なく長くならないよう ID を分割する。 */
    private static List<List<Long>> chunks(Set<Long> ids) {
        List<Long> all = new ArrayList<>(ids);
        List<List<Long>> result = new ArrayList<>();
        for (int i = 0; i < all.size(); i += 500) {
            result.add(all.subList(i, Math.min(i + 500, all.size())));
        }
        return result;
    }

    /** 取引先IDから名称を解決する。tenant境界を越えた名称は返さない。 */
    private String resolveCounterpartyName(String counterpartyType, Long counterpartyId, String tenantId) {
        if (counterpartyId == null || tenantId == null) {
            return null;
        }
        try {
            if ("CUSTOMER".equals(counterpartyType) && customerMapper != null) {
                com.ses.entity.Customer customer = customerMapper.selectByIdForTenant(counterpartyId, tenantId);
                return customer == null ? null : customer.getCompanyName();
            }
            if ("BP".equals(counterpartyType) && bpCompanyMapper != null) {
                Long legacyTenantId = legacyBpTenantId(tenantId);
                if (legacyTenantId == null) {
                    return null;
                }
                com.ses.entity.BpCompany bp = bpCompanyMapper.selectByIdForTenant(counterpartyId, legacyTenantId);
                return bp == null ? null : bp.getLegalName();
            }
        } catch (Exception e) {
            // 名称解決の失敗で文書登録・表示自体を止めない（snapshot空として扱う）
            log.warn("[文書台帳] 取引先名の解決に失敗しました: type={} id={} error={}",
                    counterpartyType, counterpartyId, e.getMessage());
        }
        return null;
    }

    /** BP会社のtenant_idは数値（legacy）。PortalBpServiceImpl.legacyTenantId と同じ対応付け。 */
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

    @Override
    public void applyCounterpartyNameFilter(LambdaQueryWrapper<Document> wrapper,
                                            String counterpartyName, String tenantId) {
        String name = counterpartyName.trim();
        // snapshot部分一致に加え、snapshot空の既存文書を取引先ID経由でも拾う（#310）。
        // ID分岐は snapshot が空の文書だけに限る: snapshot がある文書は登録時点の名称で
        // 表示されるため、取引先の現在の名称で拾うと表示名と検索結果が食い違う。
        // 一致IDを先に全件引いて IN に並べる方式は、一致が多いと IN が際限なく長く
        // なるため、tenant・論理削除を条件に含めたサブクエリで判定する。
        Long legacyTenantId = tenantId == null ? null : legacyBpTenantId(tenantId);
        wrapper.and(w -> {
            w.like(Document::getCounterpartyNameSnapshot, LikeEscape.escape(name));
            if (tenantId != null) {
                w.or(w2 -> w2.eq(Document::getCounterpartyType, "CUSTOMER")
                        .and(snapshotBlank())
                        .apply("counterparty_id IN (SELECT id FROM m_customer"
                                        + " WHERE tenant_id = {0} AND deleted_flag = 0"
                                        + " AND company_name LIKE {1})",
                                tenantId, "%" + name + "%"));
            }
            if (legacyTenantId != null) {
                w.or(w2 -> w2.eq(Document::getCounterpartyType, "BP")
                        .and(snapshotBlank())
                        .apply("counterparty_id IN (SELECT id FROM m_bp_company"
                                        + " WHERE tenant_id = {0} AND deleted_flag = 0"
                                        + " AND legal_name LIKE {1})",
                                legacyTenantId, "%" + name + "%"));
            }
        });
    }

    /** snapshot が未設定（NULL・空・空白のみ）であること。表示側の isBlank 判定と揃える。 */
    private static java.util.function.Consumer<LambdaQueryWrapper<Document>> snapshotBlank() {
        return w -> w.isNull(Document::getCounterpartyNameSnapshot)
                .or().apply("TRIM(counterparty_name_snapshot) = ''");
    }

    public void applyDataScopeFilter(LambdaQueryWrapper<Document> wrapper) {
        // #1260: 健康の文書は文書台帳の一覧・件数・検索・CSVのどこにも出さない（指名者も健康APIから開く）。
        wrapper.notIn(Document::getDocumentType, "HEALTH_POLICY", "HEALTH_CHECKUP_RECORD",
                "HEALTH_DOCTOR_REPORT", "HEALTH_STRESS_GROUP", "HEALTH_STRESS_RULE");
        // R1-P1-07: PRIVATE_NOTEはHR/明示権限割当管理者以外へSQL母集団で非表示にする
        // （一般管理者を含む。decision table §6.2「管理者=ただしconfidential相談は明示権限割当者のみ」）。
        if (!canAccessPrivateNote()) {
            wrapper.ne(Document::getDocumentType, "PRIVATE_NOTE");
        }
        org.springframework.security.core.Authentication auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        boolean isAdmin = auth != null && auth.getAuthorities().stream().anyMatch(a -> "ROLE_管理者".equals(a.getAuthority()));
        if (isAdmin) {
            return;
        }

        // FileScope と同一: RECEIPTは営業・HR不可視、CHANGE_REQUEST_ATTACHMENTは営業不可視
        String role = SecurityUtils.currentRole();
        if ("営業".equals(role) || "HR".equals(role)) {
            wrapper.ne(Document::getDocumentType, "RECEIPT");
        }
        if ("営業".equals(role)) {
            wrapper.ne(Document::getDocumentType, "CHANGE_REQUEST_ATTACHMENT");
        }
        // #1258: 労働条件通知書は管理者・HRと本人だけ。一覧・件数・検索・CSVにも
        // 題名や元ファイル名を出さない（詳細・downloadの403だけでは漏れる）。
        if (!"HR".equals(role)) {
            wrapper.ne(Document::getDocumentType, "LABOR_CONDITION_NOTICE");
        }
        // #850: 取込原本はresume-ingestionメニュー保持者（管理者・HR）だけ。
        // DataScope無効でも一覧に出すと、詳細403の文書の題名・元ファイル名が漏れる。
        if (!canAccessResumeIngestionDocuments()) {
            wrapper.ne(Document::getDocumentType, "RESUME_INGESTION");
        }

        // #1507: 元の業務画面を開けない人の一覧・件数・CSV・一括ZIPに、見積書などの題名を出さない。
        Set<String> hiddenLinkedTypes = hiddenLinkedDocumentTypes();
        if (!hiddenLinkedTypes.isEmpty()) {
            wrapper.notIn(Document::getDocumentType, hiddenLinkedTypes);
        }
        if (linkedDocumentAccess != null) {
            linkedDocumentAccess.excludeBpContracts(wrapper);
        }
        if (linkedDocumentAccess != null && !dataScopeService.isScoped()) {
            linkedDocumentAccess.excludeOrphans(wrapper, currentTenant(null));
        }

        // NF-09の資産証跡は、既存DataScopeが無効でもAssetScopeServiceを独立した同一境界として適用する。
        if (assetScopeService != null && Set.of("営業", "マネージャー", "要員").contains(role)) {
            List<Long> assetDocumentIds = assetScopeService.getAccessibleAssetDocumentIds(role, SecurityUtils.currentUserId());
            if (assetDocumentIds == null || assetDocumentIds.isEmpty()) {
                wrapper.ne(Document::getDocumentType, "ASSET_ASSIGNMENT");
                if (assetDocumentIds != null && assetDocumentIds.isEmpty()) {
                    // ASSET_ASSIGNMENTに限らず、下の既存DataScope条件へ進む。資産文書だけは0件にする。
                    wrapper.and(w -> w.ne(Document::getDocumentType, "ASSET_ASSIGNMENT")
                            .or().in(Document::getId, List.of(-1L)));
                }
            } else {
                wrapper.and(w -> w.ne(Document::getDocumentType, "ASSET_ASSIGNMENT")
                        .or().in(Document::getId, assetDocumentIds));
            }
        }

        boolean isHr = com.ses.common.util.SecurityUtils.isHrRole();
        if (isHr) {
            wrapper.notIn(Document::getDocumentType, "ORDER_RECEIVED", "ORDER_ACKNOWLEDGEMENT", "ACCEPTANCE");
            if (!dataScopeService.isScoped()) {
                return;
            }
        } else {
            if (!dataScopeService.isScoped()) {
                return;
            }
        }

        // 非管理者の場合: 許可されたターゲットID集合により SQL レベルで絞り込み
        Set<Long> allowedCustomers = dataScopeService.allowedCustomerIds();
        Set<Long> allowedEngineers = dataScopeService.allowedEngineerIds();
        Set<Long> allowedContracts = dataScopeService.allowedContractIds();
        Set<Long> allowedProjects = dataScopeService.allowedProjectIds();
        Set<Long> allowedProposals = dataScopeService.allowedProposalIds();

        com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<DocumentLink> linkWrapper =
                new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<>();
        boolean hasCondition = false;

        if (allowedCustomers != null && !allowedCustomers.isEmpty()) {
            linkWrapper.or(w -> w.eq("target_type", "CUSTOMER").in("target_id", allowedCustomers));
            hasCondition = true;
        }
        if (allowedEngineers != null && !allowedEngineers.isEmpty()) {
            linkWrapper.or(w -> w.eq("target_type", "ENGINEER").in("target_id", allowedEngineers));
            hasCondition = true;
        }
        if (allowedContracts != null && !allowedContracts.isEmpty()) {
            // ACCEPTANCE文書以外は契約の現在DataScopeを適用
            linkWrapper.or(w -> w.eq("target_type", "CONTRACT").in("target_id", allowedContracts));
            hasCondition = true;
        }
        if (allowedProjects != null && !allowedProjects.isEmpty()) {
            linkWrapper.or(w -> w.eq("target_type", "PROJECT").in("target_id", allowedProjects));
            hasCondition = true;
        }
        if (allowedProposals != null && !allowedProposals.isEmpty()) {
            linkWrapper.or(w -> w.eq("target_type", "PROPOSAL").in("target_id", allowedProposals));
            hasCondition = true;
        }
        if (allowedCustomers != null && !allowedCustomers.isEmpty() && salesOrderMapper != null) {
            List<Long> allowedOrderIds = salesOrderMapper.selectOrderIdsByCustomerScope(
                    new java.util.ArrayList<>(allowedCustomers));
            if (!allowedOrderIds.isEmpty()) {
                linkWrapper.or(w -> w.eq("target_type", "SALES_ORDER").in("target_id", allowedOrderIds));
                hasCondition = true;
            }
        }

        Set<Long> allowedAcceptanceDocIds = new java.util.HashSet<>();

        // ACCEPTANCE 文書の月別複合タプルスコープ判定 (R9-P0-01)
        // 月の候補取得とdocument_id導出はMapper SQLで行う。acceptance全件をJavaへ
        // ロードしてからfilterすると、list/count/downloadの認可境界をDBで保証できない。
        if (acceptanceMapper != null) {
            List<String> documentWorkMonths = acceptanceMapper.selectDocumentWorkMonths();
            if (documentWorkMonths != null) {
                for (String month : documentWorkMonths) {
                    if (month == null || month.isBlank()) {
                        continue;
                    }
                    java.time.LocalDate monthEnd = java.time.YearMonth.parse(month).atEndOfMonth();
                    Set<Long> allowedContractsForMonth = dataScopeService.allowedContractIdsAsOf(monthEnd);
                    if (allowedContractsForMonth != null && !allowedContractsForMonth.isEmpty()) {
                        List<Long> documentIds = acceptanceMapper.selectDocumentIdsByWorkMonthAndContractIds(
                                month, new java.util.ArrayList<>(allowedContractsForMonth));
                        if (documentIds != null) {
                            allowedAcceptanceDocIds.addAll(documentIds);
                        }
                    }
                }
            }
        }

        // #850: scope絞り込み中でも、詳細を開ける取込原本（メニュー保持＋変換先scope内）は残す。
        Set<Long> allowedResumeDocIds = allowedResumeIngestionDocumentIds(allowedEngineers);
        // #1507: 見積書などは、元の業務データが範囲内のものを残す。
        Set<Long> allowedLinkedDocIds = linkedDocumentAccess == null
                ? Set.of() : linkedDocumentAccess.visibleDocumentIds(currentTenant(null));

        if (!hasCondition && allowedAcceptanceDocIds.isEmpty() && allowedResumeDocIds.isEmpty()
                && allowedLinkedDocIds.isEmpty()) {
            wrapper.eq(Document::getId, -1L);
            return;
        }

        if (hasCondition) {
            linkWrapper.eq("tenant_id", currentTenant(null));
        }
        List<DocumentLink> links = hasCondition ? documentLinkMapper.selectList(linkWrapper) : List.of();
        Set<Long> allowedDocIds = links.stream().map(DocumentLink::getDocumentId).collect(Collectors.toSet());
        allowedDocIds.addAll(allowedResumeDocIds);
        allowedDocIds.addAll(allowedLinkedDocIds);

        if (allowedDocIds.isEmpty() && allowedAcceptanceDocIds.isEmpty()) {
            wrapper.eq(Document::getId, -1L);
        } else if (allowedAcceptanceDocIds.isEmpty()) {
            wrapper.ne(Document::getDocumentType, "ACCEPTANCE")
                    .in(Document::getId, allowedDocIds);
        } else if (allowedDocIds.isEmpty()) {
            wrapper.eq(Document::getDocumentType, "ACCEPTANCE")
                    .in(Document::getId, allowedAcceptanceDocIds);
        } else {
            // 現在DataScopeのCONTRACTリンクではACCEPTANCEを許可しない。
            // ACCEPTANCEだけは(contract_id, work_month)のas-of複合タプルで決めた集合を使う。
            wrapper.and(w -> w.and(current -> current
                            .ne(Document::getDocumentType, "ACCEPTANCE")
                            .in(Document::getId, allowedDocIds))
                    .or(acceptance -> acceptance
                            .eq(Document::getDocumentType, "ACCEPTANCE")
                            .in(Document::getId, allowedAcceptanceDocIds)));
        }
    }

    private void applyDigitalInvoiceLegalEntityFilter(LambdaQueryWrapper<Document> wrapper) {
        Long legalEntityId;
        try {
            legalEntityId = requireLegalEntityContextService().requireCurrentLegalEntityId();
        } catch (BusinessException unresolved) {
            // 法人を一意に解決できない利用者には電子インボイス原本だけを表示しない。
            wrapper.notIn(Document::getDocumentType, DIGITAL_INVOICE_DOCUMENT_TYPES);
            return;
        }
        wrapper.and(scope -> scope.notIn(Document::getDocumentType, DIGITAL_INVOICE_DOCUMENT_TYPES)
                .or(invoice -> invoice.in(Document::getDocumentType, DIGITAL_INVOICE_DOCUMENT_TYPES)
                        .eq(Document::getLegalEntityId, String.valueOf(legalEntityId))));
    }

    public static String computeSha256(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(data));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new RuntimeException("SHA-256算出失敗", e);
        }
    }

    /** PRIVATE_NOTE（1on1 confidential相談）の閲覧可否。HRは全件、管理者はone-on-one.confidential権限割当のみ（fail-closed）。 */
    private boolean canAccessPrivateNote() {
        String role = SecurityUtils.currentRole();
        if ("HR".equals(role)) {
            return true;
        }
        com.ses.service.security.AuthorizationService authorizationService = authorizationServiceProvider.getIfAvailable();
        if (authorizationService == null) {
            return false; // bean不在はfail-closed
        }
        org.springframework.security.core.Authentication auth =
                org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        return authorizationService.isAllowed(auth, "one-on-one.confidential");
    }

    /**
     * FileScopeValidationService の専用種別規則をメタデータ境界でも再利用する（規則は広げない）。
     */
    private void assertFileScopeSpecialDocumentAccess(Document doc) {
        String documentType = doc.getDocumentType();
        // 待遇まわり（#1026）: 協定書・派遣先情報・説明資料は管理者・HRだけ。
        // 明示書は管理者・HRと、紐付いた要員本人だけ。
        if (Set.of("LABOR_AGREEMENT", "CLIENT_TREATMENT_INFO",
                "TREATMENT_EXPLANATION_MATERIAL",
                    "DISPATCH_LEDGER", "DISPATCH_NOTICE", "EMPLOYMENT_CONDITIONS_STATEMENT", "INDIVIDUAL_CONTRACT").contains(documentType)) {
            String role = SecurityUtils.currentRole();
            if ("管理者".equals(role) || "HR".equals(role)) {
                return;
            }
            throw BusinessException.of(403, "error.forbidden");
        }
        if (Set.of("HIRING_TREATMENT_STATEMENT", "DISPATCH_TREATMENT_STATEMENT",
                "LABOR_CONDITION_NOTICE").contains(documentType)) {
            String role = SecurityUtils.currentRole();
            if ("管理者".equals(role) || "HR".equals(role)) {
                return;
            }
            if ("要員".equals(role)) {
                com.ses.service.EngineerAccountLinkService linkService =
                        engineerAccountLinkServiceProvider.getIfAvailable();
                Long ownEngineerId = linkService == null
                        ? null : linkService.findEngineerIdByUserId(SecurityUtils.currentUserId());
                Long fileEngineerId = linkedEngineerId(doc.getId());
                if (fileEngineerId != null && fileEngineerId.equals(ownEngineerId)) {
                    return;
                }
            }
            throw BusinessException.of(403, "error.forbidden");
        }
        if (documentType != null && documentType.startsWith("HEALTH_")) {
            // 健康の文書は健康APIの専用経路だけ。台帳の詳細・downloadからは誰も開けない
            // （集団分析の期限付き閲覧者・本人も健康APIで確かめる）。
            throw BusinessException.of(403, "error.forbidden");
        }
        if ("PRIVATE_NOTE".equals(documentType)) {
            if (!canAccessPrivateNote()) {
                throw BusinessException.of(403, "error.forbidden");
            }
            return;
        }
        if ("RECEIPT".equals(documentType)) {
            Long engineerId = linkedEngineerId(doc.getId());
            if (engineerId == null || !canViewReceipt(engineerId)) {
                throw BusinessException.of(403, "error.forbidden");
            }
            return;
        }
        if ("CHANGE_REQUEST_ATTACHMENT".equals(documentType)) {
            String role = SecurityUtils.currentRole();
            if ("HR".equals(role) || "管理者".equals(role)) {
                return;
            }
            Long fileEngineerId = linkedEngineerId(doc.getId());
            if ("マネージャー".equals(role)) {
                if (fileEngineerId != null && isEngineerInManagerScope(fileEngineerId)) {
                    return;
                }
                throw BusinessException.of(403, "error.forbidden");
            }
            if ("要員".equals(role)) {
                com.ses.service.EngineerAccountLinkService linkService =
                        engineerAccountLinkServiceProvider.getIfAvailable();
                Long ownEngineerId = linkService == null
                        ? null : linkService.findEngineerIdByUserId(SecurityUtils.currentUserId());
                if (fileEngineerId != null && fileEngineerId.equals(ownEngineerId)) {
                    return;
                }
            }
            throw BusinessException.of(403, "error.forbidden");
        }
        throw BusinessException.of(403, "error.forbidden");
    }

    /**
     * 保存期限の起算に使うリンク先をlocking read（current read）で読む（#1471）。
     * 呼出元は文書行をX lock済みであること（confirm・confirmIfDraft経由）。
     */
    private Long linkedTargetIdForUpdate(Long documentId, String targetType) {
        if (documentId == null) {
            return null;
        }
        DocumentLink link = documentLinkMapper.selectByDocumentAndTargetForUpdate(documentId, targetType);
        return link != null ? link.getTargetId() : null;
    }

    private Long linkedEngineerId(Long documentId) {
        DocumentLink link = documentLinkMapper.selectOne(new LambdaQueryWrapper<DocumentLink>()
                .eq(DocumentLink::getDocumentId, documentId)
                .eq(DocumentLink::getTargetType, "ENGINEER")
                .last("LIMIT 1"));
        return link != null ? link.getTargetId() : null;
    }

    private boolean canViewReceipt(Long engineerId) {
        String role = SecurityUtils.currentRole();
        if ("管理者".equals(role)) {
            return true;
        }
        if ("要員".equals(role)) {
            com.ses.service.EngineerAccountLinkService linkService = engineerAccountLinkServiceProvider.getIfAvailable();
            Long ownEngineerId = linkService == null ? null : linkService.findEngineerIdByUserId(SecurityUtils.currentUserId());
            return engineerId.equals(ownEngineerId);
        }
        if ("マネージャー".equals(role)) {
            return isEngineerInManagerScope(engineerId);
        }
        return false;
    }

    private boolean isEngineerInManagerScope(Long engineerId) {
        com.ses.service.security.OrganizationScopeService scopeService = organizationScopeServiceProvider.getIfAvailable();
        if (scopeService == null) {
            return false;
        }
        if (scopeService.hasFullAccess()) {
            return true;
        }
        Set<Long> allowed = scopeService.allowedEngineerIds(LocalDate.now());
        return allowed != null && allowed.contains(engineerId);
    }
}
