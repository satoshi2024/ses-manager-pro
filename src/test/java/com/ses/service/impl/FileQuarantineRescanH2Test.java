package com.ses.service.impl;

import com.ses.common.enums.FileKind;
import com.ses.common.exception.BusinessException;
import com.ses.dto.file.QuarantineRescanResult;
import com.ses.dto.file.QuarantinedFileDto;
import com.ses.service.FileQuarantineService;
import com.ses.service.FileStorageService;
import com.ses.service.security.FileScanResult;
import com.ses.service.security.FileScanner;
import com.ses.test.TenantTestSecurity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.stubbing.Answer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * ENT-UI-B P2-6・P3-14・P3-15: 再検査の競合と、処理できない行・検査の停止の扱い。検査の替身の中で「同時に動いた別の再検査」の
 * 結果を書き、判定の前後が入れ替わっても、ウイルスの疑いのある file を公開したままにしないことを確かめる。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class FileQuarantineRescanH2Test {

    @TempDir
    static Path uploads;

    @DynamicPropertySource
    static void uploadRoot(DynamicPropertyRegistry registry) {
        registry.add("app.upload.base-path", () -> uploads.toString());
    }

    @MockBean
    private FileScanner scanner;
    @Autowired
    private FileStorageService storage;
    @Autowired
    private FileQuarantineService service;
    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() throws IOException {
        TenantTestSecurity.bindAs(1L, "admin", "default", "管理者");
        Files.createDirectories(uploads.resolve("quarantine"));
        Files.createDirectories(uploads.resolve("published"));
        jdbc.update("DELETE FROM t_file_security_metadata");
    }

    @AfterEach
    void tearDown() {
        TenantTestSecurity.clear();
    }

    /** 先の再検査が安全として公開した後で、後の再検査（新しい定義）がウイルスと判定したら、隔離へ戻して誰も開けなくする。 */
    @Test
    void 先に公開された後のウイルスの判定は隔離へ戻す() {
        long id = file("UNAVAILABLE");
        String name = storedName(id);
        scan(invocation -> {
            publishedByOther(id, name);
            return FileScanResult.infected("new-definition");
        });

        assertThat(storage.rescan(name)).isFalse();

        assertThat(state(id)).isEqualTo("QUARANTINED/INFECTED");
        assertThat(uploads.resolve("published").resolve(name)).doesNotExist();
        assertThat(uploads.resolve("quarantine").resolve(name)).exists();
        assertThatThrownBy(() -> storage.load(name)).isInstanceOf(BusinessException.class);
    }

    /** 逆順: 後に始まった再検査がウイルスと判定して書いた後で、先に始まった再検査（古い定義）の「安全」が届いても公開しない。 */
    @Test
    void 先にウイルスと判定された後の安全の判定は公開しない() {
        long id = file("UNAVAILABLE");
        String name = storedName(id);
        scan(invocation -> {
            infectedByOther(id);
            return FileScanResult.clean("old-definition");
        });

        assertConflict(name);

        assertThat(state(id)).isEqualTo("QUARANTINED/INFECTED");
        assertThat(uploads.resolve("published").resolve(name)).doesNotExist();
        assertThat(uploads.resolve("quarantine").resolve(name)).exists();
    }

    /** どちらもウイルスの疑いの行から始めた時も、間に書かれたウイルスの判定を上書きしない。 */
    @Test
    void ウイルスの疑いの行の再検査の間に再び判定されたら公開しない() {
        long id = file("INFECTED");
        jdbc.update("UPDATE t_file_security_metadata SET scanned_at = ? WHERE id = ?",
                Timestamp.valueOf(LocalDateTime.now().minusHours(1).withNano(0)), id);
        String name = storedName(id);
        scan(invocation -> {
            infectedByOther(id);
            return FileScanResult.clean("old-definition");
        });

        assertConflict(name);
        assertThat(state(id)).isEqualTo("QUARANTINED/INFECTED");
    }

    @Test
    void 検査できなかった判定は公開済みの行を隔離へ戻さない() {
        long id = file("UNAVAILABLE");
        String name = storedName(id);
        scan(invocation -> {
            publishedByOther(id, name);
            return FileScanResult.unavailable("scanner connection failed");
        });

        assertConflict(name);

        assertThat(state(id)).isEqualTo("PUBLISHED/CLEAN");
        assertThat(uploads.resolve("published").resolve(name)).exists();
    }

    @Test
    void 検査できなかった判定の後の安全の判定と疑いの行の安全の判定は公開する() {
        long unavailable = file("PENDING");
        String first = storedName(unavailable);
        scan(invocation -> {
            jdbc.update("UPDATE t_file_security_metadata SET scan_status = 'UNAVAILABLE', scanned_at = ? WHERE id = ?",
                    Timestamp.valueOf(LocalDateTime.now().withNano(0)), unavailable);
            return FileScanResult.clean("v1");
        });
        assertThat(storage.rescan(first)).isTrue();
        assertThat(state(unavailable)).isEqualTo("PUBLISHED/CLEAN");

        long infected = file("INFECTED");
        scan(invocation -> FileScanResult.clean("fixed-definition"));
        assertThat(storage.rescan(storedName(infected))).as("誤検知の定義が直った").isTrue();
        assertThat(state(infected)).isEqualTo("PUBLISHED/CLEAN");
    }

    /** P3-14: 既知の種別でない行（契約書の移行の登録。保存名に / を含む）は再検査できない。対象にも「全て」の件数にも含めない。 */
    @Test
    void 既知の種別でない行は再検査の対象にしない() {
        jdbc.update("INSERT INTO t_file_security_metadata (tenant_id, stored_name, file_kind, storage_state, scan_status, "
                + "created_at, deleted_flag) VALUES ('default', 'contracts/12/x.pdf', 'CONTRACT_DOCUMENT', 'QUARANTINED', "
                + "'UNAVAILABLE', ?, 0)", Timestamp.valueOf(LocalDateTime.now().minusHours(1)));
        Long id = jdbc.queryForObject("SELECT id FROM t_file_security_metadata WHERE file_kind = 'CONTRACT_DOCUMENT'", Long.class);

        assertThat(service.page(1, 20, null, null).getRecords()).singleElement().satisfies(row -> {
            assertThat(row.getId()).isEqualTo(id);
            assertThat(row.isRescannable()).isFalse();
        });
        assertThat(service.summary().rescannable()).isZero();
        assertThat(service.targets().ids()).isEmpty();
        assertThat(service.rescan(List.of(id))).containsExactly(new QuarantineRescanResult(id, "SKIPPED"));
    }

    /** P3-14: 処理できない行（実体が無い）が対象の先頭に居続けて、後の行が上限からあふれ続けないようにする。 */
    @Test
    void 再検査できなかった行は次の全件の対象の最後へ回る() throws IOException {
        long missing = file("UNAVAILABLE");
        Files.delete(uploads.resolve("quarantine").resolve(storedName(missing)));
        long second = file("UNAVAILABLE");
        long third = file("PENDING");
        assertThat(service.targets().ids()).containsExactly(missing, second, third);

        assertThat(service.rescan(List.of(missing))).containsExactly(new QuarantineRescanResult(missing, "MISSING"));

        assertThat(service.targets().ids()).containsExactly(second, third, missing);
        assertThat(state(missing)).isEqualTo("QUARANTINED/UNAVAILABLE");
    }

    /** P3-14: 同時の別の再検査が先に終わった時は「処理できない」ではなく、競合として示す。 */
    @Test
    void 競合は処理の失敗と分けて示す() {
        long id = file("UNAVAILABLE");
        String name = storedName(id);
        scan(invocation -> {
            publishedByOther(id, name);
            return FileScanResult.unavailable("file validation failed");
        });

        assertThat(service.rescan(List.of(id))).containsExactly(new QuarantineRescanResult(id, "CONFLICT"));
    }

    /** P3-15: 検査の engine が使えないと分かったら、残りは検査も監査もせずに返す（全件の操作もここで止める）。 */
    @Test
    void 検査が使えないと分かったら残りを検査しない() {
        long first = file("UNAVAILABLE");
        long second = file("UNAVAILABLE");
        scan(invocation -> FileScanResult.unavailable("scanner connection failed"));

        assertThat(service.rescan(List.of(first, second))).containsExactly(
                new QuarantineRescanResult(first, "ENGINE_UNAVAILABLE"), new QuarantineRescanResult(second, "NOT_RUN"));

        assertThat(audits(first)).isEqualTo(2);
        assertThat(audits(second)).isZero();
        assertThat(scannedAt(second)).isNull();
    }

    /** P3-15: file の側の問題（大きさ・内容と拡張子の不一致）で検査できない時は、残りを続ける。 */
    @Test
    void fileの側の問題では残りを続ける() throws IOException {
        long empty = file("UNAVAILABLE");
        Files.writeString(uploads.resolve("quarantine").resolve(storedName(empty)), "");
        long clean = file("UNAVAILABLE");
        scan(invocation -> FileScanResult.clean("v1"));

        assertThat(service.rescan(List.of(empty, clean))).containsExactly(
                new QuarantineRescanResult(empty, "UNAVAILABLE"), new QuarantineRescanResult(clean, "CLEAN"));
    }

    /** P3-15: 1回の要求の時間の上限を過ぎたら、残りは検査せずに返す（画面が続きを送る）。 */
    @Test
    void 時間の上限を過ぎたら残りを検査しない() {
        long first = file("UNAVAILABLE");
        long second = file("UNAVAILABLE");
        FileQuarantineServiceImpl target = org.springframework.test.util.AopTestUtils.getUltimateTargetObject(service);
        java.util.concurrent.atomic.AtomicLong nanos = new java.util.concurrent.atomic.AtomicLong();
        java.util.function.LongSupplier original = (java.util.function.LongSupplier)
                org.springframework.test.util.ReflectionTestUtils.getField(target, "nanoTime");
        org.springframework.test.util.ReflectionTestUtils.setField(target, "nanoTime",
                (java.util.function.LongSupplier) nanos::get);
        try {
            scan(invocation -> {
                nanos.addAndGet(java.util.concurrent.TimeUnit.SECONDS.toNanos(21));
                return FileScanResult.clean("v1");
            });
            assertThat(service.rescan(List.of(first, second))).containsExactly(
                    new QuarantineRescanResult(first, "CLEAN"), new QuarantineRescanResult(second, "NOT_RUN"));
        } finally {
            org.springframework.test.util.ReflectionTestUtils.setField(target, "nanoTime", original);
        }
    }

    /** P3-14: 一覧は、消す必要がある時に担当へ伝える番号（ID）を持つ（保存名・元の名前は出さない）。 */
    @Test
    void 一覧は担当へ伝える番号を持ち保存名を持たない() {
        long id = file("INFECTED");

        List<QuarantinedFileDto> rows = service.page(1, 20, "INFECTED", null).getRecords();

        assertThat(rows).singleElement().satisfies(row -> assertThat(row.getId()).isEqualTo(id));
        assertThat(java.util.Arrays.stream(QuarantinedFileDto.class.getDeclaredFields()).map(java.lang.reflect.Field::getName))
                .doesNotContain("storedName", "originalName");
    }

    private void scan(Answer<FileScanResult> answer) {
        when(scanner.scan(any(), any())).thenAnswer(answer);
    }

    private void assertConflict(String name) {
        assertThatThrownBy(() -> storage.rescan(name)).isInstanceOfSatisfying(BusinessException.class, e -> {
            assertThat(e.getCode()).isEqualTo(409);
            assertThat(e.getMessageKey()).isEqualTo("error.file.rescanConflict");
        });
    }

    /** 同時に動いた別の再検査が、安全として公開した。 */
    private void publishedByOther(long id, String name) throws IOException {
        Files.move(uploads.resolve("quarantine").resolve(name), uploads.resolve("published").resolve(name));
        jdbc.update("UPDATE t_file_security_metadata SET storage_state = 'PUBLISHED', scan_status = 'CLEAN', scanned_at = ? "
                + "WHERE id = ?", Timestamp.valueOf(LocalDateTime.now().withNano(0)), id);
    }

    /** 同時に動いた別の再検査が、ウイルスの疑いと判定した。 */
    private void infectedByOther(long id) {
        jdbc.update("UPDATE t_file_security_metadata SET storage_state = 'QUARANTINED', scan_status = 'INFECTED', "
                + "scanned_at = ? WHERE id = ?", Timestamp.valueOf(LocalDateTime.now().withNano(0)), id);
    }

    private long file(String scan) {
        String name = UUID.randomUUID().toString().replace("-", "") + ".txt";
        try {
            Files.writeString(uploads.resolve("quarantine").resolve(name), "safe text");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        jdbc.update("INSERT INTO t_file_security_metadata (tenant_id, stored_name, file_kind, storage_state, scan_status, "
                + "created_at, deleted_flag) VALUES ('default', ?, ?, 'QUARANTINED', ?, ?, 0)", name,
                FileKind.PROJECT_EMAIL.name(), scan, Timestamp.valueOf(LocalDateTime.now().minusHours(1)));
        Long id = jdbc.queryForObject("SELECT id FROM t_file_security_metadata WHERE stored_name = ?", Long.class, name);
        return id == null ? 0L : id;
    }

    private String storedName(long id) {
        return jdbc.queryForObject("SELECT stored_name FROM t_file_security_metadata WHERE id = ?", String.class, id);
    }

    private String state(long id) {
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT storage_state, scan_status FROM t_file_security_metadata WHERE id = ?", id);
        return row.get("storage_state") + "/" + row.get("scan_status");
    }

    private Object scannedAt(long id) {
        return jdbc.queryForMap("SELECT scanned_at FROM t_file_security_metadata WHERE id = ?", id).get("scanned_at");
    }

    private int audits(long id) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM t_audit_log WHERE uri = ? AND method = 'FILE_SCAN'",
                Integer.class, "/api/file-quarantine/" + id + "/rescan");
        return count == null ? 0 : count;
    }
}
