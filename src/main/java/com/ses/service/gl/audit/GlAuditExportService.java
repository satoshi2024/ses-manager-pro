package com.ses.service.gl.audit;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.dto.document.DocumentRegisterRequest;
import com.ses.dto.gl.GlAuditDtos.AuditExportOverview;
import com.ses.dto.gl.GlAuditDtos.PeriodArchiveView;
import com.ses.entity.Document;
import com.ses.entity.DocumentVersion;
import com.ses.entity.gl.GlAuditExport;
import com.ses.entity.gl.GlPeriod;
import com.ses.entity.gl.GlPeriodEvent;
import com.ses.mapper.DocumentVersionMapper;
import com.ses.mapper.gl.GlAuditExportMapper;
import com.ses.mapper.gl.GlPeriodEventMapper;
import com.ses.mapper.gl.GlPeriodMapper;
import com.ses.service.DocumentService;
import com.ses.service.gl.GlRetentionPolicy;
import com.ses.service.gl.GlScopeService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;

/**
 * 調査用ZIPの出力と、期を確定したときの自動保存（AC-15 #1579）。
 *
 * <p>期の確定そのものは、保存の失敗で止めない。確定がcommitした後に作り、失敗したら画面に「未作成」と出して、
 * 画面から作り直せるようにする。1つの確定（PERIOD_FINALIZE の記録）に保存は1つだけ。</p>
 */
@Slf4j
@Service
public class GlAuditExportService {

    private static final int OVERVIEW_LIMIT = 200;

    /** 期を確定した。commitした後に保存を作る。 */
    public record PeriodFinalizedEvent(Long periodId) {
    }

    /** 画面へ返すZIP。呼出側が読み終えたら {@link #path} を消す。 */
    public record ExportFile(Path path, String fileName) {
    }

    private record Built(Path path, GlAuditZipWriter.JournalTotals totals) {
    }

    private final GlScopeService scopeService;
    private final GlAuditZipWriter zipWriter;
    private final GlAuditExportMapper exportMapper;
    private final GlPeriodMapper periodMapper;
    private final GlPeriodEventMapper periodEventMapper;
    private final DocumentService documentService;
    private final DocumentVersionMapper documentVersionMapper;
    private final Clock clock;
    private final TransactionTemplate snapshotRead;
    private final TransactionTemplate write;

    public GlAuditExportService(GlScopeService scopeService, GlAuditZipWriter zipWriter, GlAuditExportMapper exportMapper,
                                GlPeriodMapper periodMapper, GlPeriodEventMapper periodEventMapper,
                                DocumentService documentService, DocumentVersionMapper documentVersionMapper,
                                Clock clock, PlatformTransactionManager transactionManager) {
        this.scopeService = scopeService;
        this.zipWriter = zipWriter;
        this.exportMapper = exportMapper;
        this.periodMapper = periodMapper;
        this.periodEventMapper = periodEventMapper;
        this.documentService = documentService;
        this.documentVersionMapper = documentVersionMapper;
        this.clock = clock;
        this.snapshotRead = new TransactionTemplate(transactionManager);
        this.snapshotRead.setReadOnly(true);
        this.snapshotRead.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        this.write = new TransactionTemplate(transactionManager);
    }

    public AuditExportOverview overview(Long legalEntityId) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        AuditExportOverview overview = new AuditExportOverview();
        overview.setPeriods(periodMapper.selectList(new LambdaQueryWrapper<GlPeriod>()
                        .eq(GlPeriod::getTenantId, tenantId)
                        .eq(GlPeriod::getLegalEntityId, entityId)
                        .eq(GlPeriod::getStatus, "FINALIZED")
                        .orderByDesc(GlPeriod::getStartDate))
                .stream().map(period -> {
                    GlPeriodEvent finalized = latestFinalizeEvent(period);
                    PeriodArchiveView view = new PeriodArchiveView();
                    view.setPeriodId(period.getId());
                    view.setPeriodName(period.getName());
                    view.setStartDate(period.getStartDate());
                    view.setEndDate(period.getEndDate());
                    view.setFinalizedAt(period.getFinalizedAt());
                    view.setDisposableFrom(GlRetentionPolicy.disposableFrom(period));
                    view.setArchive(finalized == null ? null : findArchive(tenantId, finalized.getId()));
                    return view;
                }).toList());
        overview.setExports(exportMapper.selectList(new LambdaQueryWrapper<GlAuditExport>()
                .eq(GlAuditExport::getTenantId, tenantId)
                .eq(GlAuditExport::getLegalEntityId, entityId)
                .orderByDesc(GlAuditExport::getId)
                .last("LIMIT " + OVERVIEW_LIMIT)));
        return overview;
    }

    /** 期間を選んで出力する。出した人・日時・合計を残す。 */
    public ExportFile export(Long legalEntityId, LocalDate from, LocalDate to) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        if (from == null || to == null || to.isBefore(from)) {
            throw BusinessException.of(400, "error.gl.audit.rangeInvalid");
        }
        Built built = build(entityId, from, to);
        try {
            GlAuditExport row = row(tenantId, entityId, GlAuditExport.KIND_MANUAL, from, to, built.totals());
            row.setFileSize(Files.size(built.path()));
            row.setFileSha256(sha256(built.path()));
            write.executeWithoutResult(status -> exportMapper.insert(row));
            return new ExportFile(built.path(), row.getFileName());
        } catch (IOException e) {
            deleteQuietly(built.path());
            throw new UncheckedIOException(e);
        } catch (RuntimeException e) {
            deleteQuietly(built.path());
            throw e;
        }
    }

    /**
     * 期の確定がcommitした後に保存を作る。確定は済んでいるので、ここで失敗しても例外を外へ出さない。
     * 確定のtransactionの同期がまだ残っているため、いったん外して新しいtransactionで動かす。
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.NOT_SUPPORTED, rollbackFor = Exception.class)
    public void onPeriodFinalized(PeriodFinalizedEvent event) {
        try {
            archive(event.periodId());
        } catch (Exception e) {
            log.error("[会計帳簿] 期の保存ZIPを作れませんでした。画面「書類・調査用出力」から作り直してください: periodId={}",
                    event.periodId(), e);
        }
    }

    /** 確定した期のZIPを文書台帳へ保存する。今の確定に対する保存が既にあれば、それを返す。 */
    public GlAuditExport archive(Long periodId) {
        String tenantId = scopeService.requireTenantId();
        GlPeriod period = periodId == null ? null : periodMapper.selectById(periodId);
        if (period == null || !tenantId.equals(period.getTenantId())) {
            throw BusinessException.of(404, "error.gl.period.notFound");
        }
        Long entityId = scopeService.requireLegalEntityAccess(period.getLegalEntityId());
        GlPeriodEvent finalized = latestFinalizeEvent(period);
        if (!"FINALIZED".equals(period.getStatus()) || finalized == null) {
            throw BusinessException.of(409, "error.gl.audit.periodNotFinalized");
        }
        GlAuditExport existing = findArchive(tenantId, finalized.getId());
        if (existing != null) {
            return existing;
        }
        Built built = build(entityId, period.getStartDate(), period.getEndDate());
        try (InputStream in = Files.newInputStream(built.path())) {
            GlAuditExport row = row(tenantId, entityId, GlAuditExport.KIND_PERIOD_ARCHIVE,
                    period.getStartDate(), period.getEndDate(), built.totals());
            Document document = documentService.registerGenerated(DocumentRegisterRequest.builder()
                    .documentType("GL_PERIOD_ARCHIVE")
                    .title("会計帳簿の保存 " + period.getName())
                    .transactionDate(period.getEndDate())
                    .direction("INTERNAL")
                    .sourceType("GENERATED")
                    .legalEntityId(entityId)
                    .businessKey("GL_PERIOD_ARCHIVE:" + period.getId() + ":" + finalized.getId())
                    .versionDiscriminator("1")
                    .originalName(row.getFileName())
                    .contentType("application/zip")
                    .createdBy(scopeService.currentUserId())
                    .build(), in);
            write.executeWithoutResult(status -> {
                documentService.confirmWithRetentionUntil(document.getId(), GlRetentionPolicy.disposableFrom(period));
                // 前回の記録だけが失敗していたときは、前に保存したfileがそのまま使われる。記録は保存した版の値にそろえる。
                DocumentVersion version =
                        documentVersionMapper.findLatestByTenantAndDocumentIdForUpdate(tenantId, document.getId());
                row.setPeriodId(period.getId());
                row.setFinalizeEventId(finalized.getId());
                row.setDocumentId(document.getId());
                row.setFileName(version.getOriginalName());
                row.setFileSha256(version.getSha256());
                row.setFileSize(version.getSizeBytes());
                exportMapper.insert(row);
            });
            log.info("[会計帳簿] 期の保存ZIPを作りました: periodId={} documentId={}", period.getId(), document.getId());
            return row;
        } catch (DuplicateKeyException e) {
            // 同じ確定の保存を、別の操作が先に作った。
            GlAuditExport other = findArchive(tenantId, finalized.getId());
            if (other == null) {
                throw e;
            }
            return other;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            deleteQuietly(built.path());
        }
    }

    /** 期ごとの保存を開く。法人の範囲をここで確かめる（文書台帳の一般の経路では管理者だけが開ける）。 */
    public GlAuditExport requireArchive(Long exportId) {
        GlAuditExport row = exportId == null ? null : exportMapper.selectById(exportId);
        if (row == null || row.getDocumentId() == null
                || !scopeService.requireTenantId().equals(row.getTenantId())) {
            throw BusinessException.of(404, "error.gl.audit.archiveNotFound");
        }
        scopeService.requireLegalEntityAccess(row.getLegalEntityId());
        return row;
    }

    public InputStream openArchive(GlAuditExport archive) {
        return documentService.download(archive.getDocumentId(), 1);
    }

    private Built build(Long entityId, LocalDate from, LocalDate to) {
        Path path;
        try {
            path = Files.createTempFile("gl-audit-", ".zip");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        try {
            GlAuditZipWriter.JournalTotals totals = snapshotRead.execute(status -> {
                try {
                    return zipWriter.write(path, entityId, from, to);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
            return new Built(path, totals);
        } catch (RuntimeException e) {
            deleteQuietly(path);
            throw e;
        }
    }

    private GlAuditExport row(String tenantId, Long entityId, String kind, LocalDate from, LocalDate to,
                              GlAuditZipWriter.JournalTotals totals) {
        GlAuditExport row = new GlAuditExport();
        row.setTenantId(tenantId);
        row.setLegalEntityId(entityId);
        row.setExportKind(kind);
        row.setDateFrom(from);
        row.setDateTo(to);
        row.setFileName("accounting-books_" + entityId + "_" + from + "_" + to + ".zip");
        row.setEntryCount(totals.entryCount());
        row.setLineCount(totals.lineCount());
        row.setTotalDebit(totals.debit());
        row.setTotalCredit(totals.credit());
        row.setManualVersion(GlAccountingDocumentService.BUNDLE_VERSION);
        row.setExportedBy(scopeService.currentUserId());
        row.setExportedByName(scopeService.currentUserName());
        row.setExportedAt(LocalDateTime.now(clock));
        return row;
    }

    private GlPeriodEvent latestFinalizeEvent(GlPeriod period) {
        return periodEventMapper.selectOne(new LambdaQueryWrapper<GlPeriodEvent>()
                .eq(GlPeriodEvent::getTenantId, period.getTenantId())
                .eq(GlPeriodEvent::getPeriodId, period.getId())
                .eq(GlPeriodEvent::getEventType, "PERIOD_FINALIZE")
                .orderByDesc(GlPeriodEvent::getId)
                .last("LIMIT 1"));
    }

    private GlAuditExport findArchive(String tenantId, Long finalizeEventId) {
        return exportMapper.selectOne(new LambdaQueryWrapper<GlAuditExport>()
                .eq(GlAuditExport::getTenantId, tenantId)
                .eq(GlAuditExport::getFinalizeEventId, finalizeEventId));
    }

    private static String sha256(Path path) throws IOException {
        try (DigestInputStream in = new DigestInputStream(Files.newInputStream(path),
                MessageDigest.getInstance("SHA-256"))) {
            in.transferTo(java.io.OutputStream.nullOutputStream());
            return HexFormat.of().formatHex(in.getMessageDigest().digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            log.warn("[会計帳簿] 一時ファイルを消せませんでした: {}", path, e);
        }
    }
}
