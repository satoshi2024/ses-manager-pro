package com.ses.migrator;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.migrator.UploadsVerification.Extra;
import com.ses.migrator.UploadsVerification.Problem;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** DB の参照と実体の照合の規則（参照の列だけを持つ小さな DB と、一時の directory で確かめる）。SQL と app の provider の一致は別の試験が確かめる。 */
class UploadsVerificationTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Instant NOW = Instant.parse("2026-11-30T03:00:00Z");
    private static final String PERSON = "山田太郎_履歴書.pdf";

    @TempDir
    Path version;

    private final List<String> lines = new ArrayList<>();
    private Connection connection;
    private Runnable settle = () -> {
    };
    private boolean showNames;
    private boolean stop;

    @BeforeEach
    void 参照の表を作る() throws SQLException {
        connection = DriverManager.getConnection("jdbc:h2:mem:uploads-" + UUID.randomUUID() + ";MODE=MySQL");
        sql("CREATE TABLE t_file_security_metadata (id BIGINT PRIMARY KEY, stored_name VARCHAR(255), storage_state VARCHAR(30), deleted_flag INT)");
        sql("CREATE TABLE t_document_version (id BIGINT PRIMARY KEY, storage_key VARCHAR(500), scan_status VARCHAR(30), size_bytes BIGINT, sha256 CHAR(64), "
                + "original_name VARCHAR(500), deleted_flag INT)");
        sql("CREATE TABLE t_contract_document (id BIGINT PRIMARY KEY, pdf_path VARCHAR(500), pdf_sha256 CHAR(64), signed_pdf_path VARCHAR(500), "
                + "signed_pdf_sha256 CHAR(64), certificate_path VARCHAR(500), certificate_sha256 CHAR(64), deleted_flag INT)");
        sql("CREATE TABLE t_engineer (id BIGINT PRIMARY KEY, photo_url VARCHAR(500), deleted_flag INT)");
        sql("CREATE TABLE t_proposal (id BIGINT PRIMARY KEY, skill_sheet_path VARCHAR(500), deleted_flag INT)");
        sql("CREATE TABLE t_project_ingestion (id BIGINT PRIMARY KEY, stored_file_name VARCHAR(255), source_type VARCHAR(10), deleted_flag INT)");
        sql("CREATE TABLE t_resume_ingestion (id BIGINT PRIMARY KEY, stored_file_name VARCHAR(255), status VARCHAR(20), deleted_flag INT)");
        sql("CREATE TABLE t_bp_availability_ingestion (id BIGINT PRIMARY KEY, stored_file_name VARCHAR(255), file_ext VARCHAR(10), deleted_flag INT)");
        sql("CREATE TABLE t_feature_sign_off (id BIGINT PRIMARY KEY, stored_name VARCHAR(255), status VARCHAR(20))");
        sql("CREATE TABLE t_privacy_export_package (id BIGINT PRIMARY KEY, stored_name VARCHAR(255), status VARCHAR(20))");
        for (String directory : List.of("quarantine", "published", "documents/quarantine", "documents/published", "contracts/7", "import-stage-ledger")) {
            create(directory);
        }
    }

    @AfterEach
    void 閉じる() throws SQLException {
        connection.close();
    }

    @Test
    void 全て揃っていれば合格し参照の無い物と隔離の記録だけは記録にとどめる() throws Exception {
        stored(1, "a1.pdf", "PUBLISHED");
        file("published/a1.pdf", "a");
        stored(2, "a2.pdf", "QUARANTINED");
        file("quarantine/a2.pdf", "b");
        stored(3, "a3.pdf", "QUARANTINED");
        stored(4, "contracts/7/document-1.pdf", "PUBLISHED");
        file("contracts/7/document-1.pdf", "pdf");
        sql("INSERT INTO t_contract_document VALUES (1, '/app/uploads/current/contracts/7/document-1.pdf', '" + sha256("pdf") + "', NULL, NULL, NULL, NULL, 0)");
        document(1, "00112233/key-1", 3L, sha256("doc"), 0);
        file("documents/published/00112233/key-1", "doc");
        sql("INSERT INTO t_engineer VALUES (1, 'a1.pdf', 0)");
        sql("INSERT INTO t_proposal VALUES (1, 'legacy.pdf', 0)");
        file("legacy.pdf", "x");
        sql("INSERT INTO t_resume_ingestion VALUES (1, 'gone.pdf', '却下', 0)");
        file("import-stage-ledger/ledger-1", "ignored");
        old(file("published/orphan-old.pdf", "x"));
        file("quarantine/orphan-new.tmp", "x");
        old(file("published/held.pdf", "x"));
        sql("INSERT INTO t_file_security_metadata VALUES (9, 'held.pdf', 'PUBLISHED', 1)");
        document(9, "00112233/key-9", 3L, sha256("doc"), 1);
        old(file("documents/published/00112233/key-9", "doc"));
        old(file("documents/published/00112233/unknown", "doc"));

        JsonNode uploads = run();

        assertThat(failedTitles()).isEmpty();
        assertThat(uploads.path(Extra.OLD.name().toLowerCase(Locale.ROOT)).asLong()).isEqualTo(2);
        assertThat(uploads.path(Extra.RECENT.name().toLowerCase(Locale.ROOT)).asLong()).isEqualTo(1);
        assertThat(uploads.path(Extra.DELETED.name().toLowerCase(Locale.ROOT)).asLong()).isEqualTo(2);
        assertThat(uploads.path(Extra.QUARANTINED_MISSING.name().toLowerCase(Locale.ROOT)).asLong()).isEqualTo(1);
        assertThat(uploads.path("references").asLong()).isEqualTo(8);
        assertThat(uploads.path("hashedBytes").asLong()).isEqualTo(6);
    }

    @Test
    void 無い物と大きさと内容と置き場所の違いを全て見つける() throws Exception {
        // 無い: 公開の記録・文書・契約書・業務の表・署名・開示の package
        stored(1, "m1.pdf", "PUBLISHED");
        document(1, "aa/missing", 3L, sha256("doc"), 0);
        sql("INSERT INTO t_contract_document VALUES (1, '/app/uploads/v3/contracts/7/none.pdf', NULL, '/x/contracts/7/none2.pdf', NULL, "
                + "'contracts/7/none3.pdf', NULL, 0)");
        sql("INSERT INTO t_resume_ingestion VALUES (1, 'r1.pdf', '確定済', 0)");
        sql("INSERT INTO t_project_ingestion VALUES (1, 'p1.eml', 'EML', 0)");
        sql("INSERT INTO t_bp_availability_ingestion VALUES (1, 'b1.eml', 'eml', 0)");
        sql("INSERT INTO t_feature_sign_off VALUES (1, 's1.pdf', 'CONFIRMED')");
        sql("INSERT INTO t_privacy_export_package VALUES (1, 'k1.json', 'APPROVED')");
        sql("INSERT INTO t_engineer VALUES (1, 'e1.png', 0)");
        sql("INSERT INTO t_proposal VALUES (1, 'q1.pdf', 0)");
        // 大きさ・内容
        document(2, "aa/size", 4L, sha256("doc"), 0);
        file("documents/published/aa/size", "doc");
        document(3, "aa/hash", 3L, sha256("doc"), 0);
        file("documents/published/aa/hash", "dox");
        sql("INSERT INTO t_contract_document VALUES (2, '/app/uploads/current/contracts/7/changed.pdf', '" + sha256("a") + "', NULL, NULL, NULL, NULL, 0)");
        file("contracts/7/changed.pdf", "b");
        // 置き場所: 公開の記録が隔離に・隔離の記録が公開に・文書が隔離に・旧い root に
        stored(2, "w1.pdf", "PUBLISHED");
        file("quarantine/w1.pdf", "x");
        stored(3, "w2.pdf", "QUARANTINED");
        file("published/w2.pdf", "x");
        stored(4, "w3.pdf", "REJECTED");
        file("published/w3.pdf", "x");
        stored(5, "w4.pdf", "PUBLISHED");
        file("w4.pdf", "x");
        document(4, "aa/quarantined", 3L, sha256("doc"), 0);
        file("documents/quarantine/aa/quarantined", "doc");

        JsonNode uploads = run();

        assertThat(uploads.path("missing").asLong()).isEqualTo(12);
        assertThat(uploads.path("size").asLong()).isEqualTo(1);
        assertThat(uploads.path("hash").asLong()).isEqualTo(2);
        assertThat(uploads.path("area").asLong()).isEqualTo(5);
        assertThat(uploads.path("name").asLong()).isZero();
        assertThat(failedTitles()).containsExactlyInAnyOrder(Problem.MISSING.label() + "ことが無い", Problem.SIZE.label() + "ことが無い",
                Problem.HASH.label() + "ことが無い", Problem.AREA.label() + "ことが無い");
    }

    /** 保存名が版の directory の外を指す時は、開かない。 */
    @Test
    void 外を指す名前と使えない文字は開かずに誤りとして数える() throws Exception {
        file("published/a.pdf", "x");
        long id = 0;
        for (String name : List.of("../secret", "..", "a/../../b", "/etc/passwd", "a\\b", "C:secret", "a b", ".hidden", "contracts/../a")) {
            stored(++id, name, "PUBLISHED");
        }
        id = 0;
        for (String key : List.of("../x", "aa/../../x", "/aa", "aa//x", "aa/.")) {
            document(++id, key, null, "", 0);
        }
        sql("INSERT INTO t_contract_document VALUES (1, '/app/contracts/7/../../x.pdf', NULL, '/etc/passwd', NULL, 'contracts/x/y.pdf', NULL, 0)");
        sql("INSERT INTO t_proposal VALUES (1, 'sub/x.pdf', 0)");

        JsonNode uploads = run();

        assertThat(uploads.path("name").asLong()).isEqualTo(9 + 5 + 3 + 1);
        assertThat(uploads.path("missing").asLong()).isZero();
    }

    /** 読んだ後に app が消した・移した物は、読み直して数えない。 */
    @Test
    void 読んだ後に変わった物は読み直して数えない() throws Exception {
        stored(1, "deleted.pdf", "PUBLISHED");
        stored(2, "late.pdf", "PUBLISHED");
        stored(3, "state.pdf", "PUBLISHED");
        stored(4, "lost.pdf", "PUBLISHED");
        settle = () -> {
            try {
                sql("UPDATE t_file_security_metadata SET deleted_flag = 1 WHERE id = 1");
                file("published/late.pdf", "x");
                sql("UPDATE t_file_security_metadata SET storage_state = 'QUARANTINED' WHERE id = 3");
                file("quarantine/state.pdf", "x");
            } catch (Exception failure) {
                throw new IllegalStateException(failure);
            }
        };

        assertThat(run().path("missing").asLong()).as("本当に無い物だけ").isEqualTo(1);
    }

    /** 保存名は hash で出し、求められた時だけ出す。元の file 名はどちらでも出さない。 */
    @Test
    void 保存名はhashで出し元のfile名は出さない() throws Exception {
        sql("INSERT INTO t_document_version VALUES (1, 'aa/missing-key', 'CLEAN', 3, '" + sha256("doc") + "', '" + PERSON + "', 0)");
        stored(1, "missing-name.pdf", "PUBLISHED");
        old(file("published/orphan-name.pdf", "x"));

        run();
        String output = String.join("\n", lines);
        assertThat(output).contains(NameSet.shortHash("aa/missing-key")).contains(NameSet.shortHash("published/orphan-name.pdf"))
                .doesNotContain("missing-key").doesNotContain("missing-name").doesNotContain("orphan-name").doesNotContain(PERSON);

        showNames = true;
        run();
        output = String.join("\n", lines);
        assertThat(output).contains("aa/missing-key").contains("missing-name.pdf").contains("published/orphan-name.pdf").doesNotContain(PERSON);
    }

    /** 一覧と読み直しには上限があり、件数は全て数える。1行が長くなり過ぎない。 */
    @Test
    void 件数は全て数え一覧は上限で切る() throws Exception {
        try (var statement = connection.prepareStatement("INSERT INTO t_file_security_metadata VALUES (?, ?, 'PUBLISHED', 0)")) {
            for (int id = 1; id <= 2_500; id++) {
                statement.setLong(1, id);
                statement.setString(2, "missing-" + id + ".pdf");
                statement.addBatch();
            }
            statement.executeBatch();
        }
        stored(2_501, "found.pdf", "PUBLISHED");
        file("published/found.pdf", "x");

        JsonNode uploads = run();

        assertThat(uploads.path("missing").asLong()).isEqualTo(2_500);
        assertThat(uploads.path("references").asLong()).as("頁をまたいで全て読む").isEqualTo(2_501);
        List<JsonNode> listed = MigratorProcess.checks(String.join("\n", lines)).stream()
                .filter(check -> check.path("title").asText().contains("保存名の hash")).toList();
        assertThat(listed.stream().mapToInt(check -> check.path("observed").asText().split(" ").length).sum()).isEqualTo(UploadsVerification.MAX_LISTED);
        assertThat(lines).allSatisfy(line -> assertThat(line.length()).isLessThan(4_000));
    }

    @Test
    void 停止の信号を受けたら途中で終わる() throws Exception {
        stored(1, "a.pdf", "PUBLISHED");
        stop = true;
        assertThatThrownBy(this::run).isInstanceOfSatisfying(MigratorException.class,
                failure -> assertThat(failure.exit()).isEqualTo(MigratorExit.VERIFICATION_FAILED)).hasMessageContaining("停止の信号");
    }

    /** 照合は、file を1つも作らず、変えず、消さない。 */
    @Test
    void 照合は実体を変えない() throws Exception {
        stored(1, "m1.pdf", "PUBLISHED");
        stored(2, "w1.pdf", "PUBLISHED");
        file("quarantine/w1.pdf", "x");
        old(file("published/orphan.pdf", "y"));
        String before = snapshot();
        run();
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void 名前の集合は増やしても取り違えない() {
        NameSet set = new NameSet();
        for (int index = 0; index < 50_000; index++) {
            assertThat(set.add("name-" + index)).isTrue();
        }
        assertThat(set.add("name-7")).isFalse();
        assertThat(set.size()).isEqualTo(50_000);
        AtomicInteger wrong = new AtomicInteger();
        for (int index = 0; index < 60_000; index++) {
            if (set.contains("name-" + index) != index < 50_000) {
                wrong.incrementAndGet();
            }
        }
        assertThat(wrong).hasValue(0);
    }

    @Test
    void 契約書のpathは版のdirectoryの中の決めた形だけを受け付ける() {
        assertThat(UploadsVerification.contractPath("/app/uploads/current/contracts/12/document-1.pdf")).isEqualTo("contracts/12/document-1.pdf");
        assertThat(UploadsVerification.contractPath("./uploads/contracts/12/document-1.pdf")).isEqualTo("contracts/12/document-1.pdf");
        assertThat(UploadsVerification.contractPath(".\\uploads\\contracts\\12\\document-1.pdf")).isEqualTo("contracts/12/document-1.pdf");
        for (String bad : List.of("/app/uploads/x.pdf", "contracts/12/../x.pdf", "contracts/12/a/b.pdf", "contracts/x/y.pdf", "contracts/12/.hidden", "")) {
            assertThat(UploadsVerification.contractPath(bad)).as(bad).isNull();
        }
    }

    private JsonNode run() throws Exception {
        lines.clear();
        MigratorEvidence evidence = new MigratorEvidence(Clock.systemUTC(), new MigratorBuild(true, null, null, null), null, lines::add);
        new UploadsVerification(new UploadReferences(connection), version, Clock.fixed(NOW, ZoneOffset.UTC), showNames, () -> stop, () -> settle.run())
                .run(evidence, UploadsCommands.GROUP);
        String line = evidence.line(MigratorExit.SUCCESS, "x");
        lines.add(line);
        return JSON.readTree(line.substring(MigratorEvidence.PREFIX.length())).path("schema").path("uploads");
    }

    private List<String> failedTitles() {
        return MigratorProcess.checks(String.join("\n", lines)).stream().filter(check -> check.path("ok").isBoolean() && !check.path("ok").asBoolean())
                .map(check -> check.path("title").asText()).toList();
    }

    private void sql(String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private void stored(long id, String name, String state) throws SQLException {
        sql("INSERT INTO t_file_security_metadata VALUES (" + id + ", '" + name + "', '" + state + "', 0)");
    }

    private void document(long id, String key, Long size, String sha256, int deleted) throws SQLException {
        sql("INSERT INTO t_document_version VALUES (" + id + ", '" + key + "', 'CLEAN', " + size + ", '" + sha256 + "', 'original.pdf', " + deleted + ")");
    }

    private void create(String directory) {
        try {
            Files.createDirectories(version.resolve(directory));
        } catch (java.io.IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
    }

    private Path file(String relative, String content) throws Exception {
        Path path = version.resolve(relative);
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
        Files.setLastModifiedTime(path, FileTime.from(NOW.minus(Duration.ofHours(1))));
        return path;
    }

    private static void old(Path path) throws Exception {
        Files.setLastModifiedTime(path, FileTime.from(NOW.minus(Duration.ofHours(25))));
    }

    private String snapshot() throws Exception {
        StringBuilder text = new StringBuilder();
        try (var files = Files.walk(version)) {
            for (Path path : files.sorted().toList()) {
                text.append(version.relativize(path)).append(' ').append(Files.isRegularFile(path) ? Files.readString(path) + Files.getLastModifiedTime(path) : "")
                        .append('\n');
            }
        }
        return text.toString();
    }

    private static String sha256(String content) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8)));
    }
}
