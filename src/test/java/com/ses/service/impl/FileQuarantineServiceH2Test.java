package com.ses.service.impl;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.ses.common.enums.FileKind;
import com.ses.common.exception.BusinessException;
import com.ses.dto.file.QuarantineRescanResult;
import com.ses.dto.file.QuarantineTargetsDto;
import com.ses.dto.file.QuarantinedFileDto;
import com.ses.service.FileQuarantineService;
import com.ses.service.notification.NotificationMessageText;
import com.ses.service.security.FileScanResult;
import com.ses.service.security.FileScanner;
import com.ses.test.TenantTestSecurity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.MessageSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;

/**
 * ENT-UI-A 4: 隔離中の file の一覧と再検査。tenant の境界、汎用の経路で扱わない種別（開示 package と、撤去した署名の文書の古い行）を出さない・操作させない
 * こと、検査中（upload の直後）を対象にしないこと、実際の保存の service での公開、監査と通知、件数の上限を確かめる。file は試験専用の
 * 一時 directory に置き、行は rollback で消す。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class FileQuarantineServiceH2Test {

    @TempDir
    static Path uploads;

    @DynamicPropertySource
    static void uploadRoot(DynamicPropertyRegistry registry) {
        registry.add("app.upload.base-path", () -> uploads.toString());
    }

    @Autowired
    private FileQuarantineService service;
    @MockitoSpyBean
    private FileScanner scanner;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private MessageSource messageSource;

    private long uploader;

    @BeforeEach
    void setUp() throws IOException {
        TenantTestSecurity.bindAs(1L, "admin", "default", "管理者");
        Files.createDirectories(uploads.resolve("quarantine"));
        jdbc.update("DELETE FROM t_file_security_metadata");
        String username = "entui-" + System.nanoTime();
        jdbc.update("INSERT INTO sys_user (username, password, real_name, role, status, tenant_id, deleted_flag) "
                + "VALUES (?, 'x', '上げた人', '営業', 1, 'default', 0)", username);
        Long id = jdbc.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
        uploader = id == null ? 0L : id;
    }

    @AfterEach
    void tearDown() {
        TenantTestSecurity.clear();
    }

    @Test
    void 一覧は設定tenantの公開されていない汎用の種別だけを出し名前と内容を出さない() {
        long unavailable = file(FileKind.SKILL_SHEET, "pdf", "QUARANTINED", "UNAVAILABLE", 60, "default");
        long infected = file(FileKind.PHOTO, "png", "QUARANTINED", "INFECTED", 60, "default");
        long waiting = file(FileKind.PROJECT_EMAIL, "txt", "QUARANTINED", "PENDING", 60, "default");
        long checking = file(FileKind.PROJECT_EMAIL, "txt", "QUARANTINED", "PENDING", 0, "default");
        file(FileKind.PHOTO, "png", "PUBLISHED", "CLEAN", 60, "default");
        file(FileKind.PRIVACY_EXPORT, "json", "QUARANTINED", "UNAVAILABLE", 60, "default");
        // 撤去した機能の開放の署名の文書の古い行（enum に無い種別名のまま残る）
        file("FEATURE_SIGN_OFF", "pdf", "QUARANTINED", "UNAVAILABLE", 60, "default");
        file(FileKind.SKILL_SHEET, "pdf", "QUARANTINED", "UNAVAILABLE", 60, "tenant-other");
        jdbc.update("UPDATE t_file_security_metadata SET deleted_flag = 1 WHERE id = ?",
                file(FileKind.SKILL_SHEET, "pdf", "QUARANTINED", "UNAVAILABLE", 60, "default"));

        IPage<QuarantinedFileDto> page = service.page(1, 20, null, null);

        assertThat(page.getRecords()).extracting(QuarantinedFileDto::getId)
                .containsExactly(checking, waiting, infected, unavailable);
        assertThat(page.getRecords()).extracting(QuarantinedFileDto::getStatus)
                .containsExactly("CHECKING", "WAITING", "INFECTED", "UNAVAILABLE");
        assertThat(page.getRecords()).extracting(QuarantinedFileDto::isRescannable)
                .containsExactly(false, true, true, true);
        assertThat(page.getRecords().get(3)).satisfies(row -> {
            assertThat(row.getExtension()).isEqualTo("pdf");
            assertThat(row.getUploaderName()).isEqualTo("上げた人");
        });
        assertThat(service.summary()).satisfies(summary -> {
            assertThat(summary.total()).isEqualTo(4);
            assertThat(summary.rescannable()).isEqualTo(2);
            assertThat(summary.infected()).isEqualTo(1);
        });
        assertThat(service.page(1, 20, "WAITING", null).getRecords()).extracting(QuarantinedFileDto::getId)
                .containsExactly(waiting);
        assertThat(service.page(1, 20, "CHECKING", null).getRecords()).extracting(QuarantinedFileDto::getId)
                .containsExactly(checking);
        assertThat(service.page(1, 20, null, "PHOTO").getRecords()).extracting(QuarantinedFileDto::getId)
                .containsExactly(infected);
        assertThat(service.page(1, 20, null, "PRIVACY_EXPORT").getTotal()).as("種別を指定しても出さない").isZero();
        assertThat(service.page(0, 100000, null, null).getSize()).isEqualTo(100);
        assertThatThrownBy(() -> service.page(1, 20, "PUBLISHED", null)).isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getMessageKey()).isEqualTo("error.fileQuarantine.statusInvalid"));
        QuarantineTargetsDto targets = service.targets();
        assertThat(targets.ids()).as("古い順。ウイルスの疑いと検査中は含めない").containsExactly(unavailable, waiting);
        assertThat(targets.remaining()).isZero();
    }

    @Test
    void 安全と確認できたfileは公開され監査と本人への通知が残る() {
        long id = file(FileKind.PROJECT_EMAIL, "txt", "QUARANTINED", "UNAVAILABLE", 60, "default");
        String name = storedName(id);

        List<QuarantineRescanResult> results = service.rescan(List.of(id, id));

        assertThat(results).containsExactly(new QuarantineRescanResult(id, "CLEAN"));
        assertThat(uploads.resolve("published").resolve(name)).exists();
        assertThat(uploads.resolve("quarantine").resolve(name)).doesNotExist();
        assertThat(jdbc.queryForObject("SELECT storage_state FROM t_file_security_metadata WHERE id = ?", String.class, id))
                .isEqualTo("PUBLISHED");
        assertThat(audits(id)).containsExactly("FILE_RESCAN_REQUESTED", "FILE_RESCAN_CLEAN");
        // #1230: 題名・本文ともkey形式で保存し、表示時に閲覧者の言語で解決する
        List<Map<String, Object>> notices = jdbc.queryForList(
                "SELECT title, message FROM t_notification WHERE recipient_user_id = ? AND type = 'FILE_RESCAN'",
                uploader);
        assertThat(notices).hasSize(1);
        String storedTitle = (String) notices.get(0).get("title");
        String storedMessage = (String) notices.get(0).get("message");
        assertThat(storedTitle).isEqualTo(
                NotificationMessageText.keyForm("fileQuarantine.notice.clean.title"));
        assertThat(storedMessage).isEqualTo(
                NotificationMessageText.keyForm("fileQuarantine.notice.clean.message"));
        assertThat(NotificationMessageText.resolveTitle("FILE_RESCAN", storedTitle, messageSource,
                Locale.JAPANESE, storedTitle)).isEqualTo("上げたファイルの検査が終わりました");
        assertThat(NotificationMessageText.resolve(storedMessage, messageSource,
                Locale.JAPANESE, storedMessage))
                .isEqualTo("検査できなかったファイルを再検査し、安全と確認できました。"
                        + "登録が完了していない場合は、画面からもう一度上げてください。");
        // もう公開されているので対象外
        assertThat(service.rescan(List.of(id))).containsExactly(new QuarantineRescanResult(id, "SKIPPED"));
    }

    @Test
    void ウイルスの疑いのあるfileは隔離したままで1件の失敗は残りを止めない() throws IOException {
        long infected = file(FileKind.PROJECT_EMAIL, "txt", "QUARANTINED", "UNAVAILABLE", 60, "default");
        // 検査用の感染の文字列を file に書くと、手元のウイルス対策が file ごと持ち去る（結果が環境で変わる）ため、検査の結果だけを差し替える
        Path infectedFile = uploads.resolve("quarantine").resolve(storedName(infected));
        doReturn(FileScanResult.infected("test")).when(scanner).scan(eq(infectedFile), any());
        long missing = file(FileKind.PROJECT_EMAIL, "txt", "QUARANTINED", "UNAVAILABLE", 60, "default");
        Files.delete(uploads.resolve("quarantine").resolve(storedName(missing)));
        long clean = file(FileKind.PROJECT_EMAIL, "txt", "QUARANTINED", "PENDING", 60, "default");

        List<QuarantineRescanResult> results = service.rescan(List.of(infected, missing, clean));

        assertThat(results).containsExactly(new QuarantineRescanResult(infected, "INFECTED"),
                new QuarantineRescanResult(missing, "MISSING"), new QuarantineRescanResult(clean, "CLEAN"));
        assertThat(uploads.resolve("quarantine").resolve(storedName(infected))).exists();
        assertThat(uploads.resolve("published").resolve(storedName(infected))).doesNotExist();
        assertThat(audits(infected)).containsExactly("FILE_RESCAN_REQUESTED", "FILE_RESCAN_NOT_CLEAN");
        assertThat(audits(missing)).containsExactly("FILE_RESCAN_REQUESTED", "FILE_RESCAN_NOT_CLEAN");
    }

    @Test
    void 検査中と汎用の経路で扱わない種別と他tenantの行は再検査しない() {
        long checking = file(FileKind.PROJECT_EMAIL, "txt", "QUARANTINED", "PENDING", 0, "default");
        long dsar = file(FileKind.PRIVACY_EXPORT, "json", "QUARANTINED", "UNAVAILABLE", 60, "default");
        long signOff = file("FEATURE_SIGN_OFF", "pdf", "QUARANTINED", "UNAVAILABLE", 60, "default");
        long other = file(FileKind.PROJECT_EMAIL, "txt", "QUARANTINED", "UNAVAILABLE", 60, "tenant-other");

        List<QuarantineRescanResult> results = service.rescan(List.of(checking, dsar, signOff, other, -1L));

        assertThat(results).allSatisfy(result -> assertThat(result.outcome()).isEqualTo("SKIPPED")).hasSize(5);
        for (long id : new long[]{checking, dsar, signOff, other}) {
            assertThat(uploads.resolve("quarantine").resolve(storedName(id))).exists();
            assertThat(audits(id)).isEmpty();
        }
    }

    /**
     * 開示 package の行がある保存名は、metadata の種別が汎用でも再検査で開かない（{@code assertRescanAllowed}）。file の実体は同じ名前で
     * 隔離の directory にあり、package の行の無い同じ内容の file は公開される（実体が無いために公開されないのではない。大文字小文字を
     * 区別する file system でも成立する）。
     */
    @Test
    void 開示packageとして登録された保存名は種別が汎用でも再検査で公開しない() {
        long control = file(FileKind.PROJECT_EMAIL, "txt", "QUARANTINED", "UNAVAILABLE", 60, "default");
        long id = file(FileKind.PROJECT_EMAIL, "txt", "QUARANTINED", "UNAVAILABLE", 60, "default");
        String requestNo = "ENTUIB-" + System.nanoTime();
        jdbc.update("INSERT INTO t_privacy_request (tenant_id, request_no, request_type, status, channel, received_at, "
                + "intake_ticket_ref, created_by) VALUES ('default', ?, 'ACCESS', 'REQUESTED', 'EMAIL', CURRENT_TIMESTAMP, "
                + "'TICKET-1', 1)", requestNo);
        jdbc.update("INSERT INTO t_privacy_export_package (tenant_id, request_id, stored_name, content_sha256, size_bytes, "
                + "status, purge_after, created_by) SELECT 'default', id, ?, ?, 9, 'DRAFT', CURRENT_TIMESTAMP, 1 "
                + "FROM t_privacy_request WHERE request_no = ?", storedName(id), "c".repeat(64), requestNo);

        assertThat(service.rescan(List.of(id, control))).containsExactly(
                new QuarantineRescanResult(id, "FAILED"), new QuarantineRescanResult(control, "CLEAN"));

        assertThat(uploads.resolve("quarantine").resolve(storedName(id))).exists();
        assertThat(uploads.resolve("published").resolve(storedName(id))).doesNotExist();
    }

    @Test
    void 選んでいない要求と多すぎる要求を拒む() {
        for (List<Long> empty : java.util.Arrays.asList(null, List.<Long>of(), java.util.Collections.<Long>singletonList(null))) {
            assertThatThrownBy(() -> service.rescan(empty)).isInstanceOfSatisfying(BusinessException.class,
                    e -> assertThat(e.getMessageKey()).isEqualTo("error.fileQuarantine.nothingSelected"));
        }
        List<Long> tooMany = java.util.stream.LongStream.rangeClosed(1, 11).boxed().toList();
        assertThatThrownBy(() -> service.rescan(tooMany)).isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getMessageKey()).isEqualTo("error.fileQuarantine.tooMany"));
    }

    @Test
    void 全件の対象は上限までを返し残りの件数を示す() {
        for (int i = 0; i < FileQuarantineService.MAX_TARGETS + 3; i++) {
            row(FileKind.PROJECT_EMAIL.name(), UUID.randomUUID() + ".txt", "QUARANTINED", "UNAVAILABLE", 60, "default");
        }
        QuarantineTargetsDto targets = service.targets();
        assertThat(targets.ids()).hasSize(FileQuarantineService.MAX_TARGETS);
        assertThat(targets.remaining()).isEqualTo(3);
    }

    @Test
    void 一覧と再検査で扱わない種別は開示packageと撤去した署名の文書である() {
        assertThat(FileQuarantineServiceImpl.dedicatedKinds()).containsExactlyInAnyOrder("PRIVACY_EXPORT", "FEATURE_SIGN_OFF");
    }

    /** metadata の行と、隔離の directory の実体を作る。{@code minutesAgo} は upload からの経過（行の時刻は JVM の時刻帯）。 */
    private long file(FileKind kind, String extension, String state, String scan, int minutesAgo, String tenant) {
        return file(kind.name(), extension, state, scan, minutesAgo, tenant);
    }

    /** 種別の名前で作る（enum に無い、撤去した種別の古い行）。 */
    private long file(String kind, String extension, String state, String scan, int minutesAgo, String tenant) {
        String name = UUID.randomUUID().toString().replace("-", "") + "." + extension;
        try {
            Path directory = uploads.resolve("PUBLISHED".equals(state) ? "published" : "quarantine");
            Files.createDirectories(directory);
            Files.writeString(directory.resolve(name), "safe text");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return row(kind, name, state, scan, minutesAgo, tenant);
    }

    private long row(String kind, String name, String state, String scan, int minutesAgo, String tenant) {
        jdbc.update("INSERT INTO t_file_security_metadata (tenant_id, stored_name, file_kind, storage_state, scan_status, "
                        + "created_by, created_at, deleted_flag) VALUES (?, ?, ?, ?, ?, ?, ?, 0)", tenant, name, kind, state,
                scan, uploader, Timestamp.valueOf(LocalDateTime.now().minusMinutes(minutesAgo)));
        Long id = jdbc.queryForObject("SELECT id FROM t_file_security_metadata WHERE tenant_id = ? AND stored_name = ?",
                Long.class, tenant, name);
        return id == null ? 0L : id;
    }

    private String storedName(long id) {
        return jdbc.queryForObject("SELECT stored_name FROM t_file_security_metadata WHERE id = ?", String.class, id);
    }

    private List<String> audits(long id) {
        return jdbc.queryForList("SELECT application_code FROM t_audit_log WHERE uri = ? AND method = 'FILE_SCAN' "
                + "ORDER BY id", String.class, "/api/file-quarantine/" + id + "/rescan");
    }
}
