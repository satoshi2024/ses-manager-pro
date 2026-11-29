package com.ses.service.impl;

import com.ses.common.enums.FileKind;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.config.UploadProperties;
import com.ses.dto.file.StoredFile;
import com.ses.entity.FileSecurityMetadata;
import com.ses.mapper.FileSecurityMetadataMapper;
import com.ses.service.FileStorageService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.security.FileScanResult;
import com.ses.service.security.FileScanner;
import com.ses.service.security.impl.LocalSignatureFileScanner;
import com.ses.service.security.impl.UnavailableFileScanner;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.Resource;
import org.springframework.core.io.UrlResource;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.net.MalformedURLException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.util.UUID;

/** quarantine保存後にmagic/MIME/scanを行い、CLEANだけを公開領域へ移す。 */
@Slf4j
@Service
public class FileStorageServiceImpl implements FileStorageService {

    private final UploadProperties uploadProperties;
    private final FileScanner fileScanner;
    private final FileSecurityMetadataMapper metadataMapper;

    /** 既存の単体テストとローカル利用向けの安全な直接生成経路。 */
    public FileStorageServiceImpl(UploadProperties uploadProperties) {
        this(uploadProperties,
                uploadProperties.isScannerEnabled() ? new LocalSignatureFileScanner() : new UnavailableFileScanner(),
                null);
    }

    @Autowired
    public FileStorageServiceImpl(UploadProperties uploadProperties,
                                  ObjectProvider<FileScanner> scannerProvider,
                                  ObjectProvider<FileSecurityMetadataMapper> metadataProvider) {
        this(uploadProperties,
                scannerProvider.getIfAvailable(UnavailableFileScanner::new),
                metadataProvider.getIfAvailable());
    }

    FileStorageServiceImpl(UploadProperties uploadProperties,
                           FileScanner fileScanner,
                           FileSecurityMetadataMapper metadataMapper) {
        this.uploadProperties = uploadProperties;
        this.fileScanner = fileScanner;
        this.metadataMapper = metadataMapper;
    }


    /** backup の書込み静止の gate（RB-QUIESCE BWQ-015。upload root の下の file の変更の最後の防線）。無い context では何もしない。 */
    private com.ses.backup.quiesce.BackupWriteGate backupWriteGate;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setBackupWriteGate(com.ses.backup.quiesce.BackupWriteGate backupWriteGate) {
        this.backupWriteGate = backupWriteGate;
    }

    /** upload root の下の file を変える前に呼ぶ（静止中に permit が無ければ BackupWriteQuiescedException）。 */
    private void assertUploadsWritable(String operation) {
        com.ses.backup.quiesce.BackupWriteGate gate = backupWriteGate;
        if (gate != null) {
            gate.assertUploadsMutationAllowed(operation);
        }
    }
    private Path baseDir() {
        return Paths.get(uploadProperties.getBasePath()).toAbsolutePath().normalize();
    }

    private Path quarantineDir() {
        return baseDir().resolve("quarantine").normalize();
    }

    private Path publishedDir() {
        return baseDir().resolve("published").normalize();
    }

    @Override
    public StoredFile store(MultipartFile file, FileKind kind) {
        if (file == null || file.isEmpty()) {
            throw BusinessException.of("error.file.empty");
        }
        if (file.getSize() > kind.getMaxBytes()) {
            throw BusinessException.of("error.file.sizeOver", (kind.getMaxBytes() / 1024 / 1024));
        }
        String cleanName = StringUtils.cleanPath(file.getOriginalFilename() == null ? "" : file.getOriginalFilename());
        String extension = StringUtils.getFilenameExtension(cleanName);
        if (!kind.isExtensionAllowed(extension)) {
            throw BusinessException.of("error.file.extensionInvalid", kind.allowedExtensionsLabel());
        }
        if (!kind.isContentTypeAllowed(extension, file.getContentType())) {
            throw BusinessException.of("error.file.formatInvalid");
        }
        try {
            return storeBytes(file.getBytes(), file.getOriginalFilename(), kind);
        } catch (IOException e) {
            throw BusinessException.of("error.file.readFailed");
        }
    }

    @Override
    public StoredFile store(byte[] data, String originalName, FileKind kind) {
        return storeBytes(data, originalName, kind);
    }

    private StoredFile storeBytes(byte[] data, String originalName, FileKind kind) {
        if (kind == null || data == null || data.length == 0) {
            throw BusinessException.of("error.file.empty");
        }
        if (data.length > kind.getMaxBytes()) {
            throw BusinessException.of("error.file.sizeOver", (kind.getMaxBytes() / 1024 / 1024));
        }
        String cleanName = StringUtils.cleanPath(originalName == null ? "" : originalName);
        String extension = StringUtils.getFilenameExtension(cleanName);
        if (!kind.isExtensionAllowed(extension)) {
            throw BusinessException.of("error.file.extensionInvalid", kind.allowedExtensionsLabel());
        }
        if (!kind.isMagicBytesAllowed(extension, data)) {
            throw BusinessException.of("error.file.formatInvalid");
        }

        String storedName = UUID.randomUUID().toString().replace("-", "") + "." + extension.toLowerCase();
        Path quarantine = quarantineDir().resolve(storedName).normalize();
        Path published = publishedDir().resolve(storedName).normalize();
        assertUploadsWritable("file-storage.store");
        boolean scanRejectionRecorded = false;
        FileSecurityMetadata metadata = null;
        try {
            Files.createDirectories(quarantineDir());
            Files.createDirectories(publishedDir());
            if (!quarantine.startsWith(quarantineDir()) || !published.startsWith(publishedDir())) {
                throw BusinessException.of("error.file.invalidDestination");
            }
            Files.write(quarantine, data);
            metadata = createPendingMetadata(storedName, kind);
            FileScanResult result;
            try {
                result = fileScanner == null
                        ? FileScanResult.unavailable("scanner is not configured")
                        : fileScanner.scan(quarantine, kind);
            } catch (RuntimeException e) {
                result = FileScanResult.unavailable("scanner failed");
            }
            if (result == null || result.status() != FileScanResult.Status.CLEAN) {
                updateMetadata(metadata, "QUARANTINED",
                        result == null ? FileScanResult.Status.UNAVAILABLE.name() : result.status().name(),
                        result, result == null ? "scanner returned no result" : result.reason());
                // 再scan可能なよう、拒否結果を記録できた実体はquarantineへ保持する。server が生成する種別（DSAR の開示
                // package 等）は再scanの対象にせず実体を残さない（生成し直せる副本で、残すと期限の管理から外れる。NF07-A2b review P2-1）。
                // 機能の開放の署名の文書も同じく残さない（upload し直せる。誰も claim しない file を残さない。FE design §6.1）
                scanRejectionRecorded = !kind.isDedicatedPathOnly();
                throw BusinessException.of("error.file.scanRejected");
            }
            Files.move(quarantine, published);
            updateMetadata(metadata, "PUBLISHED", FileScanResult.Status.CLEAN.name(), result, null);
            return new StoredFile(storedName, cleanName, data.length);
        } catch (BusinessException e) {
            if (!scanRejectionRecorded) {
                deleteQuietly(quarantine);
            }
            discardServerGenerated(kind, metadata, published);
            throw e;
        } catch (IOException | RuntimeException e) {
            deleteQuietly(quarantine);
            discardServerGenerated(kind, metadata, published);
            log.error("ファイル保存またはscanに失敗しました: storedName={} exceptionClass={} detail={}",
                    storedName,
                    com.ses.common.util.LogRedaction.exceptionType(e),
                    com.ses.common.util.LogRedaction.safeThrowableSummary(e));
            throw BusinessException.of("error.file.scanRejected");
        }
    }

    /**
     * 保存できなかった専用の経路だけの種別（server 生成の file・機能の開放の署名の文書）の後始末。公開領域に移った実体も消し、
     * 拒否の結果を書いた metadata は論理削除する（孤児清掃・再scan・取得のどの対象にも残さない）。失敗しても元の例外を優先し、log だけを出す。
     */
    private void discardServerGenerated(FileKind kind, FileSecurityMetadata metadata, Path published) {
        if (kind == null || !kind.isDedicatedPathOnly()) {
            return;
        }
        deleteQuietly(published);
        if (metadata == null || metadata.getId() == null || metadataMapper == null) {
            return;
        }
        try {
            metadataMapper.markDeletedForTenant(metadata.getId(), metadata.getTenantId());
        } catch (RuntimeException e) {
            log.warn("保存できなかったserver生成fileのmetadataを論理削除できません: exceptionClass={}",
                    e.getClass().getSimpleName());
        }
    }

    private FileSecurityMetadata createPendingMetadata(String storedName, FileKind kind) {
        if (metadataMapper == null) {
            return null;
        }
        FileSecurityMetadata metadata = new FileSecurityMetadata();
        metadata.setTenantId(AccountingTenantContextHolder.requireTenantContext());
        metadata.setStoredName(storedName);
        metadata.setFileKind(kind.name());
        metadata.setStorageState("QUARANTINED");
        metadata.setScanStatus("PENDING");
        metadata.setCreatedBy(SecurityUtils.currentUserId());
        if (metadataMapper.insert(metadata) != 1) {
            throw BusinessException.of("error.file.scanRejected");
        }
        return metadata;
    }

    private void updateMetadata(FileSecurityMetadata metadata, String storageState,
                                String scanStatus, FileScanResult result, String reason) {
        if (metadata == null || metadataMapper == null) {
            return;
        }
        int updated = metadataMapper.updateScanResult(metadata.getId(), storageState, scanStatus,
                LocalDateTime.now(), result == null ? null : result.scannerVersion(),
                reason == null ? null : reason.substring(0, Math.min(reason.length(), 500)));
        if (updated != 1) {
            throw BusinessException.of("error.file.scanRejected");
        }
    }

    @Override
    public Resource load(String storedName) {
        return loadPublished(storedName, null);
    }

    /**
     * server が生成した種別の file を、その種別の専用経路から読む（NF07-A2b review P3-8）。metadata の種別が一致しなければ 403。
     * 汎用の {@link #load} は server 生成の種別を開かない。
     */
    @Override
    public Resource loadServerGenerated(String storedName, FileKind kind) {
        if (kind == null || !kind.isServerGeneratedOnly()) {
            throw BusinessException.of(403, "error.forbidden");
        }
        return loadPublished(storedName, kind);
    }

    /**
     * 専用の経路だけが読む種別（{@link FileKind#isDedicatedPathOnly()}。機能の開放の署名の文書等）の file を、その種別の専用経路から
     * 読む（feature-enablement-console design §6.1）。metadata の種別が一致しなければ 403。汎用の {@link #load} はこれらの種別を開かない。
     */
    @Override
    public Resource loadDedicated(String storedName, FileKind kind) {
        if (kind == null || !kind.isDedicatedPathOnly()) {
            throw BusinessException.of(403, "error.forbidden");
        }
        return loadPublished(storedName, kind);
    }

    private Resource loadPublished(String storedName, FileKind dedicatedKind) {
        if (storedName == null || storedName.isBlank()
                || storedName.contains("/") || storedName.contains("\\") || storedName.contains("..")) {
            throw BusinessException.of("error.file.invalidName");
        }
        if (metadataMapper != null) {
            FileSecurityMetadata metadata = metadataMapper.selectByStoredName(
                    AccountingTenantContextHolder.requireTenantContext(), storedName);
            if (metadata == null || !"PUBLISHED".equals(metadata.getStorageState())
                    || !"CLEAN".equals(metadata.getScanStatus())) {
                throw BusinessException.of(403, "error.file.scanNotReady");
            }
            boolean dedicated = isDedicatedPathOnly(metadata);
            if (dedicatedKind == null ? dedicated
                    : !dedicatedKind.name().equals(metadata.getFileKind())) {
                // 汎用の取得では専用の経路だけが読む file（DSAR の開示 package・機能の開放の署名の文書等）を開かない。
                // 専用経路は種別の一致を要する
                throw BusinessException.of(403, "error.forbidden");
            }
        }
        Path published = publishedDir();
        Path target = published.resolve(storedName).normalize();
        if (!target.startsWith(published)) {
            throw BusinessException.of("error.file.invalidPath");
        }
        if (!Files.exists(target) || !Files.isReadable(target)) {
            throw BusinessException.of("error.file.notFound");
        }
        try {
            return new UrlResource(target.toUri());
        } catch (MalformedURLException e) {
            throw BusinessException.of("error.file.readFailed");
        }
    }

    /**
     * 専用の経路だけの種別で、登録の rollback により持ち主の行と metadata を失った実体を消す（review rb-fe-a1 P3-1）。metadata が
     * 無いため {@link #delete} は使えない。汎用の種別は何もしない（metadata のある経路は {@link #delete}）。
     *
     * <p>誤って現存の原本の保存名を渡されても消さないよう、どの tenant にも（論理削除済みを含め）metadata の行が無いことを確かめて
     * から消す（行がある・確かめられない時は 409 で何も消さない）。backup の書込み静止の最中は {@link #store}・{@link #delete} と同じく
     * 拒否する（何も消さない）。どちらで拒んでも、持ち主の無い実体は孤児の清掃が消す（review rb-fe-a1 1a4fd48d 差分 P3-N1）。</p>
     */
    @Override
    public void discardUnregistered(String storedName, FileKind kind) {
        if (kind == null || !kind.isDedicatedPathOnly()) {
            return;
        }
        validateStoredName(storedName);
        Path published = publishedDir().resolve(storedName).normalize();
        Path quarantine = quarantineDir().resolve(storedName).normalize();
        if (!published.startsWith(publishedDir()) || !quarantine.startsWith(quarantineDir())) {
            throw BusinessException.of("error.file.invalidPath");
        }
        if (metadataMapper == null || metadataMapper.countAnyByStoredName(storedName) != 0) {
            throw BusinessException.of(409, "error.file.unknownReference");
        }
        assertUploadsWritable("file-storage.discard-unregistered");
        deleteQuietly(published);
        deleteQuietly(quarantine);
    }

    @Override
    public void delete(String storedName) {
        validateStoredName(storedName);
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        FileSecurityMetadata metadata = metadataMapper == null ? null
                : metadataMapper.selectByStoredName(tenantId, storedName);
        if (metadataMapper != null && metadata == null) {
            // tenant不明・metadata不在の実体は削除対象として扱わない。
            throw BusinessException.of(403, "error.file.unknownReference");
        }
        Path published = publishedDir().resolve(storedName).normalize();
        Path quarantine = quarantineDir().resolve(storedName).normalize();
        if (!published.startsWith(publishedDir()) || !quarantine.startsWith(quarantineDir())) {
            throw BusinessException.of("error.file.invalidPath");
        }
        assertUploadsWritable("file-storage.delete");
        try {
            Files.deleteIfExists(published);
            Files.deleteIfExists(quarantine);
            if (metadata != null && metadataMapper.markDeletedForTenant(metadata.getId(), tenantId) != 1) {
                throw BusinessException.of(409, "error.file.deleteConflict");
            }
        } catch (IOException e) {
            throw BusinessException.of("error.file.deleteFailed");
        }
    }

    @Override
    public boolean rescan(String storedName) {
        return rescanWithResult(storedName).status() == FileScanResult.Status.CLEAN;
    }

    @Override
    public FileScanResult rescanWithResult(String storedName) {
        validateStoredName(storedName);
        if (metadataMapper == null) {
            throw BusinessException.of(403, "error.file.scanNotReady");
        }
        FileSecurityMetadata metadata = metadataMapper.selectByStoredName(
                AccountingTenantContextHolder.requireTenantContext(), storedName);
        if (metadata == null || "PUBLISHED".equals(metadata.getStorageState())) {
            throw BusinessException.of(404, "error.file.unknownReference");
        }
        if (isDedicatedPathOnly(metadata)) {
            // 専用の経路だけが読む file（server 生成の file・機能の開放の署名の文書）は再scanで公開しない（保存の失敗時に実体を残さず、
            // 生成し直す・upload し直す。NF07-A2b review P2-1、FE design §6.1）
            throw BusinessException.of(403, "error.forbidden");
        }
        FileKind kind;
        try {
            kind = FileKind.valueOf(metadata.getFileKind());
        } catch (RuntimeException e) {
            throw BusinessException.of(403, "error.file.scanNotReady");
        }
        Path quarantine = quarantineDir().resolve(storedName).normalize();
        Path published = publishedDir().resolve(storedName).normalize();
        if (!quarantine.startsWith(quarantineDir()) || !Files.isRegularFile(quarantine)) {
            throw BusinessException.of(404, "error.file.notFound");
        }
        FileScanResult result;
        try {
            long size = Files.size(quarantine);
            String extension = StringUtils.getFilenameExtension(storedName);
            if (size == 0 || size > kind.getMaxBytes()) {
                result = FileScanResult.unavailable(FileScanResult.REASON_FILE_SIZE);
            } else if (!kind.isMagicBytesAllowed(extension, Files.readAllBytes(quarantine))) {
                result = FileScanResult.unavailable(FileScanResult.REASON_FILE_SIGNATURE);
            } else {
                try {
                    result = fileScanner == null
                            ? FileScanResult.unavailable("scanner is not configured")
                            : fileScanner.scan(quarantine, kind);
                } catch (RuntimeException e) {
                    result = FileScanResult.unavailable("scanner failed");
                }
            }
        } catch (IOException e) {
            result = FileScanResult.unavailable(FileScanResult.REASON_FILE_UNREADABLE);
        }
        if (result != null && result.status() == FileScanResult.Status.INFECTED) {
            quarantineInfected(metadata, result, quarantine, published);
            return result;
        }
        if (result == null || result.status() != FileScanResult.Status.CLEAN) {
            FileScanResult unavailable = result == null
                    ? FileScanResult.unavailable("scanner returned no result") : result;
            if (metadataMapper.updateRescanRejected(metadata.getId(), FileScanResult.Status.UNAVAILABLE.name(),
                    LocalDateTime.now(), null, limitedReason(unavailable.reason())) != 1) {
                requireStillInfected(metadata.getId());
            }
            return unavailable;
        }
        assertUploadsWritable("file-storage.rescan");
        try {
            Files.createDirectories(publishedDir());
            Files.move(quarantine, published);
        } catch (IOException e) {
            throw BusinessException.of("error.file.scanRejected");
        }
        boolean publishedRow = false;
        try {
            publishedRow = metadataMapper.publishAfterRescan(metadata.getId(),
                    FileScanResult.Status.INFECTED.name().equals(metadata.getScanStatus()), metadata.getScannedAt(),
                    LocalDateTime.now(), result.scannerVersion()) == 1;
        } finally {
            if (!publishedRow) {
                moveBackToQuarantine(published, quarantine);
            }
        }
        if (!publishedRow) {
            // 同時に動いた別の再検査がウイルスの疑いと判定した（この判定で公開しない）
            throw BusinessException.of(409, "error.file.rescanConflict");
        }
        return result;
    }

    /**
     * 検査できなかった結果を書けなかった時の読み直し。感染の判定がある行（始めから、または同時に動いた別の再検査の判定）は、その判定の
     * まま残す。公開されている（同時に動いた別の再検査が先に公開した）・行が無い時は 409 にし、この判定で隔離へ戻さない。
     */
    private void requireStillInfected(Long metadataId) {
        FileSecurityMetadata row = metadataMapper.selectById(metadataId);
        if (row == null || "PUBLISHED".equals(row.getStorageState())
                || !FileScanResult.Status.INFECTED.name().equals(row.getScanStatus())) {
            throw BusinessException.of(409, "error.file.rescanConflict");
        }
    }

    /**
     * ウイルスの判定は無条件に隔離へ戻す。同時に動いた別の再検査が（古い定義で）安全と判定して先に公開していても、行を
     * QUARANTINED・INFECTED にして {@code load} を拒み、実体も隔離の directory へ戻す（行を先に書く。実体を戻せなくても開けない）。
     */
    private void quarantineInfected(FileSecurityMetadata metadata, FileScanResult result, Path quarantine, Path published) {
        updateMetadata(metadata, "QUARANTINED", FileScanResult.Status.INFECTED.name(), result,
                limitedReason(result.reason()));
        moveBackToQuarantine(published, quarantine);
    }

    /** 公開の directory に残った実体を隔離へ戻す（無ければ何もしない。失敗しても、行が公開でないため開けない）。 */
    private void moveBackToQuarantine(Path published, Path quarantine) {
        try {
            if (Files.isRegularFile(published) && !Files.exists(quarantine)) {
                assertUploadsWritable("file-storage.rescan");
                Files.move(published, quarantine);
            }
        } catch (IOException | RuntimeException e) {
            log.warn("再検査の後の実体を隔離へ戻せません: exceptionClass={}", e.getClass().getSimpleName());
        }
    }

    private static String limitedReason(String reason) {
        return reason == null ? null : reason.substring(0, Math.min(reason.length(), 500));
    }

    private static boolean isDedicatedPathOnly(FileSecurityMetadata metadata) {
        if (metadata == null || metadata.getFileKind() == null) {
            return false;
        }
        for (FileKind candidate : FileKind.values()) {
            if (candidate.isDedicatedPathOnly() && candidate.name().equals(metadata.getFileKind())) {
                return true;
            }
        }
        return false;
    }

    private void validateStoredName(String storedName) {
        if (storedName == null || storedName.isBlank()
                || storedName.contains("/") || storedName.contains("\\") || storedName.contains("..")) {
            throw BusinessException.of("error.file.invalidName");
        }
    }

    private void deleteQuietly(Path path) {
        try {
            if (path != null) {
                Files.deleteIfExists(path);
            }
        } catch (IOException ignored) {
            log.warn("quarantine fileの削除に失敗しました");
        }
    }
}
