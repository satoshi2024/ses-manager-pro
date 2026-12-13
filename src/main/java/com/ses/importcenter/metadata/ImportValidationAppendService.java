package com.ses.importcenter.metadata;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.importcenter.foundation.ImportEntity;
import com.ses.importcenter.foundation.ImportFinding;
import com.ses.importcenter.foundation.ImportValidationPipeline;
import com.ses.importcenter.foundation.ImportValidationCodebook;
import com.ses.importcenter.foundation.ImportValidationService;
import com.ses.importcenter.foundation.ImportEncoding;
import com.ses.importcenter.foundation.ReadOnlyImportResolver;
import com.ses.importcenter.foundation.ValidationContext;
import com.ses.importcenter.foundation.ValidatedRow;
import com.ses.importcenter.foundation.SesCsvParser;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;

/** F1b-2: exact sourceを先頭から検証し、privacy-safe row metadataを最大250件ずつappendする。
 * F2 sessionは最大100,000件までexternal key setを保持するため、heapはnonempty row数に対してO(n)となる。 */
@Service
public class ImportValidationAppendService {
    private static final ReadOnlyImportResolver FAIL_CLOSED_RESOLVER = (type, tenant, legalEntity, key) -> null;
    private static final int CHUNK_ROWS = 250;
    private static final int PREFIX_PAGE_SIZE = 250;
    private static final String ROW_COMMIT_DOMAIN = "SES-IMPORT-VALIDATION-ROW-V1";
    private static final String ROW_SET_DOMAIN = "SES-IMPORT-ROW-SET-V1";
    private static final String FINDING_DOMAIN = "SES-IMPORT-FINDING-CODES-V1";
    private static final TypeReference<Map<String, String>> MAPPING_TYPE = new TypeReference<>() { };
    private static final Consumer<ImportValidationLifecycleService.RunLease> NO_PROGRESS = lease -> { };
    private final JdbcTemplate jdbc;
    private final ImportMetadataService metadata;
    private final ImportValidationLifecycleService lifecycle;
    private final ObjectMapper objectMapper;
    private final ImportValidationPipeline pipeline;
    private final ReadOnlyImportResolver validationResolver;

    @Autowired
    public ImportValidationAppendService(JdbcTemplate jdbc, ImportMetadataService metadata,
                                         ImportValidationLifecycleService lifecycle, ObjectMapper objectMapper) {
        this(jdbc, metadata, lifecycle, objectMapper, new ImportValidationPipeline(
                new SesCsvParser(), new ImportValidationService()));
    }

    ImportValidationAppendService(JdbcTemplate jdbc, ImportMetadataService metadata,
                                  ImportValidationLifecycleService lifecycle, ObjectMapper objectMapper,
                                  ImportValidationPipeline pipeline) {
        this(jdbc, metadata, lifecycle, objectMapper, pipeline, FAIL_CLOSED_RESOLVER);
    }

    ImportValidationAppendService(JdbcTemplate jdbc, ImportMetadataService metadata,
                                  ImportValidationLifecycleService lifecycle, ObjectMapper objectMapper,
                                  ImportValidationPipeline pipeline, ReadOnlyImportResolver validationResolver) {
        this.jdbc = jdbc;
        this.metadata = metadata;
        this.lifecycle = lifecycle;
        this.objectMapper = objectMapper;
        this.pipeline = Objects.requireNonNull(pipeline);
        this.validationResolver = Objects.requireNonNull(validationResolver);
    }

    /** callerはrow metadataを渡せない。run leaseからexact inputを導出してsource全体を再検証する。 */
    public ImportValidationLifecycleService.RunLease appendRemaining(ImportValidationLifecycleService.RunLease lease) {
        return appendRemainingWithSealCapability(lease).lease();
    }

    /** EOFと全保存rowの照合完了後だけseal用証明を発行する。caller入力から証明は構築できない。 */
    AppendCompletion appendRemainingWithSealCapability(ImportValidationLifecycleService.RunLease lease) {
        return appendRemainingWithSealCapability(lease, NO_PROGRESS);
    }

    /**
     * 進捗通知付きの版（A1a検証編成用）。renewで最新になったleaseをchunk境界ごとに{@code progress}へ渡す。
     * 呼出元は総期限の確認（超過時は例外で中断）と、中断時のabortに使う最新leaseの保持に使う。
     */
    AppendCompletion appendRemainingWithSealCapability(ImportValidationLifecycleService.RunLease lease,
                                                       Consumer<ImportValidationLifecycleService.RunLease> progress) {
        ImportValidationLifecycleService.RunLease authorizedLease = lifecycle.renew(lease);
        progress.accept(authorizedLease);
        var snapshot = lifecycle.appendSnapshot(authorizedLease);
        Map<String, String> mapping = loadMapping(snapshot);
        ValidationContext context = new ValidationContext(snapshot.context().tenantId(),
                Long.toString(snapshot.context().legalEntityId()), validationResolver);

        ScanResult verified = scan(snapshot, mapping, context, false, authorizedLease, false, progress);
        if (!MessageDigest.isEqual(snapshot.sourceSha(), HexFormat.of().parseHex(verified.sourceSha256()))) conflict();

        ImportValidationLifecycleService.RunLease currentLease = lifecycle.renew(verified.lease());
        progress.accept(currentLease);
        ScanResult appended = scan(snapshot, mapping, context, true, currentLease, false, progress);
        if (!MessageDigest.isEqual(snapshot.sourceSha(), HexFormat.of().parseHex(appended.sourceSha256()))) conflict();
        if (!verified.counters().sameValues(appended.counters())) conflict();
        ImportValidationLifecycleService.RunLease finalLease = lifecycle.renew(appended.lease());
        progress.accept(finalLease);
        var counters = appended.counters();
        if (counters.sourceRows() != appended.rowCount()
                || counters.sourceRows() != counters.validatedAcceptedTotal() + counters.rejected()
                || counters.physicalRows() != counters.sourceRows() + counters.emptySkipped()) conflict();
        SealCapability capability = new SealCapability(finalLease, snapshot, appended.sourceSha256(),
                appended.rowSetSha256(), counters);
        return new AppendCompletion(finalLease, capability);
    }

    /** SEALED snapshotをsource先頭から再検証し、final exact gate通過後だけprivate capabilityを発行する。 */
    PublishCapability recountSealed(ImportValidationLifecycleService.RunLease lease) {
        return recountSealed(lease, NO_PROGRESS);
    }

    /** 進捗通知付きの版（A1a検証編成用）。通知の意味はappendRemainingWithSealCapabilityの進捗通知と同じ。 */
    PublishCapability recountSealed(ImportValidationLifecycleService.RunLease lease,
                                    Consumer<ImportValidationLifecycleService.RunLease> progress) {
        ImportValidationLifecycleService.RunLease started = lifecycle.beginSealedRecount(lease);
        progress.accept(started);
        ImportValidationLifecycleService.AppendSnapshot snapshot = lifecycle.appendSnapshot(started);
        Map<String, String> mapping = loadMapping(snapshot);
        ValidationContext context = new ValidationContext(snapshot.context().tenantId(),
                Long.toString(snapshot.context().legalEntityId()), validationResolver);
        ScanResult result = scan(snapshot, mapping, context, false, started, true, progress);
        if (!MessageDigest.isEqual(snapshot.sourceSha(), HexFormat.of().parseHex(result.sourceSha256()))) conflict();
        var counters = result.counters();
        if (counters.sourceRows() != result.rowCount()
                || counters.sourceRows() != counters.validatedAcceptedTotal() + counters.rejected()
                || counters.physicalRows() != counters.sourceRows() + counters.emptySkipped()) conflict();
        byte[] rowSetSha = HexFormat.of().parseHex(result.rowSetSha256());
        byte[] summarySha = ImportValidationLifecycleService.calculateSummarySha256(snapshot.context().tenantId(),
                snapshot.jobId(), snapshot.runId(), snapshot.sourceSha(), snapshot.validatorFingerprint(), rowSetSha, counters);
        RecountProof proof = new RecountProof(result.lease(), lifecycle.appendSnapshot(result.lease()), result.sourceSha256(), result.rowSetSha256(),
                HexFormat.of().formatHex(summarySha), counters);
        ImportValidationLifecycleService.RunLease confirmed = lifecycle.confirmSealedRecount(proof);
        progress.accept(confirmed);
        return new PublishCapability(confirmed, lifecycle.appendSnapshot(confirmed), result.sourceSha256(), result.rowSetSha256(),
                HexFormat.of().formatHex(summarySha), counters);
    }

    private ScanResult scan(ImportValidationLifecycleService.AppendSnapshot snapshot, Map<String, String> mapping,
                            ValidationContext context, boolean write, ImportValidationLifecycleService.RunLease initialLease,
                            boolean strictSealed, Consumer<ImportValidationLifecycleService.RunLease> progress) {
        PrefixCursor prefix = new PrefixCursor(snapshot, strictSealed);
        List<RowMetadata> batch = new ArrayList<>(CHUNK_ROWS);
        ImportValidationLifecycleService.RunLease[] current = {initialLease};
        long[] processedRows = {0};
        MessageDigest rowSetDigest = digest();
        rowSetDigest.update(ROW_SET_DOMAIN.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        rowSetDigest.update(new byte[] {0, 0, 0, 1});
        String sourceSha;
        com.ses.importcenter.foundation.ValidationCounterAccumulator.Snapshot counters;
        try (ImportSourceContent content = metadata.openSource(snapshot.jobId())) {
            verifyContent(snapshot, content);
            var result = pipeline.validateMapped(content.stream(), content.originalFileName(),
                    ImportEntity.valueOf(snapshot.entity()), ImportEncoding.valueOf(snapshot.encoding()), mapping,
                    context, validated -> {
                        processedRows[0]++;
                        RowMetadata row = rowMetadata(validated);
                        updateRowSet(rowSetDigest, row);
                        boolean existingPrefix = prefix.compare(row);
                        if (write && !existingPrefix) {
                            batch.add(row);
                            if (batch.size() == CHUNK_ROWS) {
                                lifecycle.appendChunk(current[0], new ValidatedChunk(current[0],
                                        lifecycle.appendSnapshot(current[0]), batch));
                                batch.clear();
                                current[0] = strictSealed
                                        ? lifecycle.renewSealedRecountExact(current[0]) : lifecycle.renew(current[0]);
                                progress.accept(current[0]);
                            }
                        } else if (processedRows[0] % CHUNK_ROWS == 0) {
                            current[0] = strictSealed
                                    ? lifecycle.renewSealedRecountExact(current[0]) : lifecycle.renew(current[0]);
                            progress.accept(current[0]);
                        }
                    });
            prefix.requireExhausted();
            sourceSha = result.source().sourceSha256();
            counters = result.counters();
            if (!MessageDigest.isEqual(snapshot.sourceSha(), HexFormat.of().parseHex(sourceSha))) conflict();
            if (write && !batch.isEmpty()) {
                lifecycle.appendChunk(current[0], new ValidatedChunk(current[0],
                        lifecycle.appendSnapshot(current[0]), batch));
                batch.clear();
            }
        } catch (SesCsvParser.CsvFormatException csvFailure) {
            // #389: 対応表と列が合わない場合は、ファイルが壊れているような文言にしない
            if (csvFailure.reason() == SesCsvParser.CsvFormatException.Reason.HEADER_MAPPING_MISMATCH) {
                throw com.ses.importcenter.foundation.ImportCsvErrorMessages.toBusinessException(csvFailure, 409);
            }
            throw BusinessException.of(409, "error.import.sourceReadFailed");
        } catch (IOException | IllegalArgumentException failure) {
            throw BusinessException.of(409, "error.import.sourceReadFailed");
        }
        return new ScanResult(sourceSha, current[0], counters, processedRows[0],
                HexFormat.of().formatHex(rowSetDigest.digest()));
    }

    private static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private static void updateRowSet(MessageDigest digest, RowMetadata row) {
        digest.update(java.nio.ByteBuffer.allocate(Long.BYTES).putLong(row.sourceRowNumber()).array());
        byte[] commitment = row.rowCommitSha256();
        digest.update(java.nio.ByteBuffer.allocate(Integer.BYTES).putInt(commitment.length).array());
        digest.update(commitment);
    }

    private void verifyContent(ImportValidationLifecycleService.AppendSnapshot snapshot, ImportSourceContent content) {
        if (!content.sha256Hex().equalsIgnoreCase(HexFormat.of().formatHex(snapshot.sourceSha()))
                || content.entity() != ImportEntity.valueOf(snapshot.entity())
                || content.encoding() != ImportEncoding.valueOf(snapshot.encoding())
                || !MessageDigest.isEqual(snapshot.sourceSha(), snapshot.documentSha())) conflict();
    }

    private Map<String, String> loadMapping(ImportValidationLifecycleService.AppendSnapshot snapshot) {
        Mapping mapping = jdbc.query("SELECT canonical_bytes,mapping_sha256 FROM t_import_mapping WHERE tenant_id=? AND id=?",
                rs -> rs.next() ? new Mapping(rs.getBytes(1), rs.getBytes(2)) : null,
                snapshot.context().tenantId(), snapshot.mappingId());
        if (mapping == null || !MessageDigest.isEqual(mapping.sha(), snapshot.mappingSha())
                || !MessageDigest.isEqual(sha256(mapping.bytes()), mapping.sha())) conflict();
        try {
            Map<String, String> decoded = objectMapper.readValue(mapping.bytes(), MAPPING_TYPE);
            if (decoded == null || decoded.isEmpty() || !MessageDigest.isEqual(mapping.bytes(),
                    ImportMetadataService.canonicalMapping(decoded))) conflict();
            ImportEntity entity = ImportEntity.valueOf(snapshot.entity());
            var definition = com.ses.importcenter.foundation.SesImportV1Schema.definition(entity);
            if (!definition.allowedHeaders().containsAll(decoded.values())
                    || decoded.values().stream().distinct().count() != decoded.size()
                    || !decoded.values().containsAll(definition.requiredHeaders())) conflict();
            return Map.copyOf(decoded);
        } catch (IOException | RuntimeException failure) {
            throw BusinessException.of(409, "error.import.mappingSnapshotMismatch");
        }
    }

    private RowMetadata rowMetadata(ValidatedRow validated) {
        TreeSet<String> codes = new TreeSet<>();
        for (ImportFinding finding : validated.findings()) {
            if (!ImportValidationCodebook.isFindingCode(finding.code())) conflict();
            codes.add(finding.code());
        }
        byte[] findingBytes = encodeFindings(validated.findings());
        if (findingBytes.length > 4096) conflict();
        byte[] sourceHash;
        try { sourceHash = HexFormat.of().parseHex(validated.row().metadata().sourceRowHash()); }
        catch (IllegalArgumentException invalidHash) { throw BusinessException.of(409, "error.import.sourceSnapshotMismatch"); }
        byte[] fingerprint = validated.canonicalFingerprint();
        String disposition = codes.isEmpty() ? "ACCEPTED" : "REJECTED";
        byte[] commitment = rowCommit(validated.row().metadata().sourceRowNumber(), sourceHash,
                fingerprint, disposition, findingBytes);
        return new RowMetadata(validated.row().metadata().sourceRowNumber(), sourceHash, fingerprint,
                disposition, findingBytes, commitment);
    }

    static byte[] encodeFindingCodes(Set<String> codes) {
        if (codes == null) throw BusinessException.of(409, "error.import.jobStateConflict");
        return encodeFindings(codes.stream()
                .map(code -> new ImportFinding(0, "", code, "", null)).toList());
    }

    /**
     * findingの保存形式v2（#391）: codeと対象項目の組を保存し、preview・エラーCSVで
     * 「どの項目の何が悪いか」を出せるようにする。旧形式v1（codeだけ）は読取側が互換で読む。
     * 項目名はcanonical名の形（英字始まりの英数字）だけを許し、それ以外は項目なしとして保存する。
     */
    static byte[] encodeFindings(java.util.List<ImportFinding> findings) {
        if (findings == null) throw BusinessException.of(409, "error.import.jobStateConflict");
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bytes);
            writeBytes(out, FINDING_DOMAIN.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            out.writeInt(2);
            TreeSet<String> entries = new TreeSet<>();
            for (ImportFinding finding : findings) {
                if (!ImportValidationCodebook.isFindingCode(finding.code())) {
                    throw BusinessException.of(409, "error.import.jobStateConflict");
                }
                String field = finding.field() != null
                        && finding.field().matches("[A-Za-z][A-Za-z0-9]{0,63}") ? finding.field() : "";
                entries.add(finding.code() + "\u0000" + field);
            }
            out.writeInt(entries.size());
            for (String entry : entries) {
                int split = entry.indexOf(0);
                writeBytes(out, entry.substring(0, split).getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                writeBytes(out, entry.substring(split + 1).getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            }
            out.flush();
            byte[] encoded = bytes.toByteArray();
            if (encoded.length > 4096) throw BusinessException.of(409, "error.import.jobStateConflict");
            return encoded;
        } catch (IOException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static boolean hasValidRowCommit(RowMetadata row) {
        return row != null && MessageDigest.isEqual(row.rowCommitSha256,
                rowCommit(row.sourceRowNumber, row.sourceRowSha256, row.canonicalFingerprint,
                        row.disposition, row.findingCodes));
    }

    private static byte[] rowCommit(long rowNumber, byte[] sourceHash, byte[] canonicalFingerprint,
                                    String disposition, byte[] findingBytes) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bytes);
            writeBytes(out, ROW_COMMIT_DOMAIN.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            out.writeInt(1); out.writeLong(rowNumber);
            writeBytes(out, sourceHash); writeBytes(out, canonicalFingerprint);
            writeBytes(out, disposition.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            writeBytes(out, findingBytes);
            out.flush();
            return sha256(bytes.toByteArray());
        } catch (IOException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static void writeBytes(DataOutputStream out, byte[] value) throws IOException {
        out.writeInt(value.length); out.write(value);
    }

    private static byte[] sha256(byte[] value) {
        try { return MessageDigest.getInstance("SHA-256").digest(value); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private void conflict() { throw BusinessException.of(409, "error.import.jobStateConflict"); }

    private record Mapping(byte[] bytes, byte[] sha) { }
    private record ScanResult(String sourceSha256, ImportValidationLifecycleService.RunLease lease,
                              com.ses.importcenter.foundation.ValidationCounterAccumulator.Snapshot counters,
                              long rowCount, String rowSetSha256) { }

    record AppendCompletion(ImportValidationLifecycleService.RunLease lease, SealCapability capability) { }

    static final class RecountProof {
        private final ImportValidationLifecycleService.RunLease lease;
        private final ImportValidationLifecycleService.AppendSnapshot snapshot;
        private final String sourceSha256, rowSetSha256, summarySha256;
        private final com.ses.importcenter.foundation.ValidationCounterAccumulator.Snapshot counters;
        private RecountProof(ImportValidationLifecycleService.RunLease lease,
                             ImportValidationLifecycleService.AppendSnapshot snapshot, String sourceSha256,
                             String rowSetSha256, String summarySha256,
                             com.ses.importcenter.foundation.ValidationCounterAccumulator.Snapshot counters) {
            this.lease = lease; this.snapshot = snapshot; this.sourceSha256 = sourceSha256;
            this.rowSetSha256 = rowSetSha256; this.summarySha256 = summarySha256; this.counters = counters;
        }
        ImportValidationLifecycleService.RunLease lease() { return lease; }
        ImportValidationLifecycleService.AppendSnapshot snapshot() { return snapshot; }
        String sourceSha256() { return sourceSha256; }
        String rowSetSha256() { return rowSetSha256; }
        String summarySha256() { return summarySha256; }
        com.ses.importcenter.foundation.ValidationCounterAccumulator.Snapshot counters() { return counters; }
    }

    static final class PublishCapability {
        private final ImportValidationLifecycleService.RunLease lease;
        private final String sourceSha256, rowSetSha256, summarySha256;
        private final com.ses.importcenter.foundation.ValidationCounterAccumulator.Snapshot counters;
        private PublishCapability(ImportValidationLifecycleService.RunLease lease,
                                  ImportValidationLifecycleService.AppendSnapshot snapshot, String sourceSha256,
                                  String rowSetSha256, String summarySha256,
                                  com.ses.importcenter.foundation.ValidationCounterAccumulator.Snapshot counters) {
            if (lease == null || snapshot == null || lease.runId() != snapshot.runId()
                    || lease.generation() != snapshot.generation() || lease.jobVersion() != snapshot.jobVersion()
                    || !lease.workerId().equals(snapshot.workerId()) || !lease.tenantId().equals(snapshot.context().tenantId())
                    || lease.jobId() != snapshot.jobId() || !Objects.equals(lease.expiresAt(), snapshot.expiresAt())) {
                throw BusinessException.of(409, "error.import.jobStateConflict");
            }
            this.lease = lease; this.sourceSha256 = sourceSha256; this.rowSetSha256 = rowSetSha256;
            this.summarySha256 = summarySha256; this.counters = counters;
        }
        ImportValidationLifecycleService.RunLease lease() { return lease; }
        String sourceSha256() { return sourceSha256; }
        String rowSetSha256() { return rowSetSha256; }
        String summarySha256() { return summarySha256; }
        com.ses.importcenter.foundation.ValidationCounterAccumulator.Snapshot counters() { return counters; }
    }

    static final class SealCapability {
        private final ImportValidationLifecycleService.RunLease lease;
        private final String tenantId, workerId, sourceCode, entity, schema, encoding, sourceSha256, rowSetSha256;
        private final long jobId, runId, sourceId, sourceVersion, documentId, documentVersionId;
        private final int documentVersionNo, mappingVersion;
        private final Long mappingId;
        private final long generation, jobVersion;
        private final Timestamp expiresAt;
        private final byte[] documentSha, mappingSha, validatorFingerprint;
        private final com.ses.importcenter.foundation.ValidationCounterAccumulator.Snapshot counters;

        private SealCapability(ImportValidationLifecycleService.RunLease lease,
                               ImportValidationLifecycleService.AppendSnapshot snapshot,
                               String sourceSha256, String rowSetSha256,
                               com.ses.importcenter.foundation.ValidationCounterAccumulator.Snapshot counters) {
            this.lease = lease; this.tenantId = snapshot.context().tenantId(); this.jobId = snapshot.jobId();
            this.runId = snapshot.runId(); this.sourceId = snapshot.sourceId(); this.sourceVersion = snapshot.sourceVersion();
            this.sourceCode = snapshot.sourceCode(); this.entity = snapshot.entity(); this.schema = snapshot.schema();
            this.encoding = snapshot.encoding();
            this.documentId = snapshot.documentId(); this.documentVersionId = snapshot.documentVersionId();
            this.documentVersionNo = snapshot.documentVersionNo(); this.mappingId = snapshot.mappingId();
            this.mappingVersion = snapshot.mappingVersion(); this.generation = lease.generation();
            this.jobVersion = lease.jobVersion(); this.workerId = lease.workerId();
            this.sourceSha256 = sourceSha256; this.rowSetSha256 = rowSetSha256;
            this.documentSha = snapshot.documentSha(); this.mappingSha = snapshot.mappingSha();
            this.validatorFingerprint = snapshot.validatorFingerprint(); this.expiresAt = lease.expiresAt();
            this.counters = counters;
            if (!lease.tenantId().equals(tenantId) || lease.jobId() != jobId || lease.runId() != runId
                    || generation != snapshot.generation() || !workerId.equals(snapshot.workerId())) {
                throw BusinessException.of(409, "error.import.jobStateConflict");
            }
        }

        ImportValidationLifecycleService.RunLease lease() { return lease; }
        String tenantId() { return tenantId; }
        long jobId() { return jobId; }
        long runId() { return runId; }
        long generation() { return generation; }
        long jobVersion() { return jobVersion; }
        String workerId() { return workerId; }
        long sourceId() { return sourceId; }
        long sourceVersion() { return sourceVersion; }
        String sourceCode() { return sourceCode; }
        String entity() { return entity; }
        String schema() { return schema; }
        String encoding() { return encoding; }
        long documentId() { return documentId; }
        long documentVersionId() { return documentVersionId; }
        int documentVersionNo() { return documentVersionNo; }
        Long mappingId() { return mappingId; }
        int mappingVersion() { return mappingVersion; }
        Timestamp expiresAt() { return expiresAt == null ? null : (Timestamp) expiresAt.clone(); }
        String sourceSha256() { return sourceSha256; }
        String rowSetSha256() { return rowSetSha256; }
        byte[] documentSha() { return documentSha.clone(); }
        byte[] mappingSha() { return mappingSha.clone(); }
        byte[] validatorFingerprint() { return validatorFingerprint.clone(); }
        com.ses.importcenter.foundation.ValidationCounterAccumulator.Snapshot counters() { return counters; }
    }

    private final class PrefixCursor {
        private final ImportValidationLifecycleService.AppendSnapshot snapshot;
        private final long total;
        private long consumed;
        private long after;
        private List<RowMetadata> page = List.of();
        private int index;

        private final boolean strictSealed;

        private PrefixCursor(ImportValidationLifecycleService.AppendSnapshot snapshot, boolean strictSealed) {
            this.snapshot = snapshot;
            this.strictSealed = strictSealed;
            Long count = jdbc.queryForObject("SELECT COUNT(*) FROM t_import_validation_row WHERE tenant_id=? AND job_id=? AND validation_run_id=?",
                    Long.class, snapshot.context().tenantId(), snapshot.jobId(), snapshot.runId());
            this.total = count == null ? 0 : count;
        }

        private boolean compare(RowMetadata actual) {
            if (consumed >= total) {
                if (strictSealed) conflict();
                return false;
            }
            if (index >= page.size()) loadPage();
            if (page.isEmpty()) conflict();
            RowMetadata expected = page.get(index++);
            if (!matchesPrefixRow(actual, expected)) conflict();
            consumed++;
            after = expected.sourceRowNumber();
            return true;
        }

        private void loadPage() {
            page = jdbc.query("""
                    SELECT source_row_number,source_row_sha256,canonical_fingerprint,disposition,finding_codes,row_commit_sha256
                    FROM t_import_validation_row WHERE tenant_id=? AND job_id=? AND validation_run_id=?
                      AND source_row_number>? ORDER BY source_row_number LIMIT ?
                    """, (rs, row) -> new RowMetadata(rs.getLong(1), rs.getBytes(2), rs.getBytes(3),
                    rs.getString(4), rs.getBytes(5), rs.getBytes(6)), snapshot.context().tenantId(),
                    snapshot.jobId(), snapshot.runId(), after, PREFIX_PAGE_SIZE);
            index = 0;
        }

        private void requireExhausted() {
            if (consumed != total) conflict();
        }
    }

    static final class ValidatedChunk {
        private final ImportValidationLifecycleService.RunLease lease;
        private final ImportValidationLifecycleService.AppendSnapshot snapshot;
        private final List<RowMetadata> rows;

        private ValidatedChunk(ImportValidationLifecycleService.RunLease lease,
                               ImportValidationLifecycleService.AppendSnapshot snapshot, List<RowMetadata> rows) {
            this.lease = lease;
            this.snapshot = snapshot;
            this.rows = List.copyOf(rows);
        }

        ImportValidationLifecycleService.RunLease lease() { return lease; }
        List<RowMetadata> rows() { return rows; }

        boolean matches(ImportValidationLifecycleService.AppendSnapshot expected) {
            return snapshot.context().equals(expected.context())
                    && snapshot.jobId() == expected.jobId()
                    && snapshot.sourceId() == expected.sourceId()
                    && snapshot.sourceVersion() == expected.sourceVersion()
                    && snapshot.sourceCode().equals(expected.sourceCode())
                    && snapshot.entity().equals(expected.entity())
                    && snapshot.schema().equals(expected.schema())
                    && snapshot.encoding().equals(expected.encoding())
                    && snapshot.documentId() == expected.documentId()
                    && snapshot.documentVersionId() == expected.documentVersionId()
                    && snapshot.documentVersionNo() == expected.documentVersionNo()
                    && Objects.equals(snapshot.mappingId(), expected.mappingId())
                    && snapshot.mappingVersion() == expected.mappingVersion()
                    && snapshot.runId() == expected.runId()
                    && snapshot.generation() == expected.generation()
                    && snapshot.jobVersion() == expected.jobVersion()
                    && snapshot.workerId().equals(expected.workerId())
                    && Objects.equals(snapshot.expiresAt(), expected.expiresAt())
                    && MessageDigest.isEqual(snapshot.sourceSha(), expected.sourceSha())
                    && MessageDigest.isEqual(snapshot.documentSha(), expected.documentSha())
                    && MessageDigest.isEqual(snapshot.mappingSha(), expected.mappingSha())
                    && MessageDigest.isEqual(snapshot.validatorFingerprint(), expected.validatorFingerprint());
        }
    }

    static final class RowMetadata {
        private final long sourceRowNumber;
        private final byte[] sourceRowSha256, canonicalFingerprint, findingCodes, rowCommitSha256;
        private final String disposition;

        RowMetadata(long sourceRowNumber, byte[] sourceRowSha256, byte[] canonicalFingerprint,
                    String disposition, byte[] findingCodes, byte[] rowCommitSha256) {
            if (sourceRowNumber < 1 || sourceRowSha256 == null || sourceRowSha256.length != 32
                    || canonicalFingerprint == null || canonicalFingerprint.length != 32
                    || !Set.of("ACCEPTED", "REJECTED").contains(disposition)
                    || findingCodes == null || findingCodes.length > 4096
                    || rowCommitSha256 == null || rowCommitSha256.length != 32) {
                throw BusinessException.of(409, "error.import.jobStateConflict");
            }
            this.sourceRowNumber = sourceRowNumber; this.sourceRowSha256 = sourceRowSha256.clone();
            this.canonicalFingerprint = canonicalFingerprint.clone(); this.disposition = disposition;
            this.findingCodes = findingCodes.clone(); this.rowCommitSha256 = rowCommitSha256.clone();
        }
        long sourceRowNumber() { return sourceRowNumber; }
        byte[] sourceRowSha256() { return sourceRowSha256.clone(); }
        byte[] canonicalFingerprint() { return canonicalFingerprint.clone(); }
        String disposition() { return disposition; }
        byte[] findingCodes() { return findingCodes.clone(); }
        byte[] rowCommitSha256() { return rowCommitSha256.clone(); }

        boolean sameMetadata(RowMetadata other) {
            return sourceRowNumber == other.sourceRowNumber && disposition.equals(other.disposition)
                    && MessageDigest.isEqual(sourceRowSha256, other.sourceRowSha256)
                    && MessageDigest.isEqual(canonicalFingerprint, other.canonicalFingerprint)
                    && MessageDigest.isEqual(findingCodes, other.findingCodes)
                    && MessageDigest.isEqual(rowCommitSha256, other.rowCommitSha256);
        }
    }

    /**
     * 部署前に書き込まれた旧形式v1（codeのみ・fieldなし）のprefix行をappend時に互換比較する（#391）。
     * row_commit_sha256が保存時のv1バイト列と一致し、かつfinding code集合が一致する場合だけ同一prefixとみなす。
     */
    private static boolean matchesPrefixRow(RowMetadata actual, RowMetadata expected) {
        if (actual.sourceRowNumber() != expected.sourceRowNumber()) {
            return false;
        }
        if (actual.sameMetadata(expected)) {
            return true;
        }
        if (!actual.disposition().equals(expected.disposition())
                || !MessageDigest.isEqual(actual.sourceRowSha256(), expected.sourceRowSha256())
                || !MessageDigest.isEqual(actual.canonicalFingerprint(), expected.canonicalFingerprint())
                || !hasValidRowCommit(expected)
                || !isV1Findings(expected.findingCodes())) {
            return false;
        }
        try {
            Set<String> expectedCodes = Set.copyOf(ImportValidationResultService.decodeFindingCodes(expected.findingCodes()));
            Set<String> actualCodes = Set.copyOf(ImportValidationResultService.decodeFindingCodes(actual.findingCodes()));
            return expectedCodes.equals(actualCodes);
        } catch (BusinessException invalid) {
            return false;
        }
    }

    private static boolean isV1Findings(byte[] encoded) {
        if (encoded == null || encoded.length > 4096) {
            return false;
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(encoded))) {
            int len = in.readInt();
            if (len <= 0 || len > 64) {
                return false;
            }
            byte[] domain = new byte[len];
            in.readFully(domain);
            return FINDING_DOMAIN.equals(new String(domain, StandardCharsets.US_ASCII)) && in.readInt() == 1;
        } catch (IOException malformed) {
            return false;
        }
    }
}
