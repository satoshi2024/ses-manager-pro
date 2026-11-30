package com.ses.migrator;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.migrator.UploadsVerification.Extra;
import com.ses.migrator.UploadsVerification.Problem;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** DB の参照と実体の照合の規則（migration と H2 の schema から作った DB と、一時の directory で確かめる）。SQL と app の provider の一致は別の試験が確かめる。 */
class UploadsVerificationTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Instant NOW = Instant.parse("2026-11-30T03:00:00Z");
    private static final String PERSON = "山田太郎_履歴書.pdf";

    @TempDir
    Path version;

    private static UploadsTestDatabase database;

    private final List<String> lines = new ArrayList<>();
    private Runnable settle = () -> {
    };
    private boolean showNames;
    private boolean stop;

    @BeforeAll
    static void 参照の表を実際のschemaから作る() throws Exception {
        database = UploadsTestDatabase.create();
    }

    @AfterAll
    static void 閉じる() throws Exception {
        database.close();
    }

    @BeforeEach
    void 版のdirectoryを作る() {
        for (String directory : List.of("quarantine", "published", "documents/quarantine", "documents/published", "contracts/7", "import-stage-ledger")) {
            create(directory);
        }
    }

    @AfterEach
    void 入れた行を戻す() throws SQLException {
        database.rollback();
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
        database.contract(1, "/app/uploads/current/contracts/7/document-1.pdf", sha256("pdf"), null, null);
        document(1, "00112233/key-1", 3L, sha256("doc"), 0);
        file("documents/published/00112233/key-1", "doc");
        database.engineer(1, "a1.pdf");
        database.proposal(1, "legacy.pdf");
        file("legacy.pdf", "x");
        database.resume(1, "gone.pdf", "却下");
        database.signOff(1, "signed.pdf", 4, sha256("sign"));
        stored(5, "signed.pdf", "PUBLISHED");
        file("published/signed.pdf", "sign");
        database.privacyPackage(1, "package.json", 4, sha256("dsar"));
        stored(6, "package.json", "PUBLISHED");
        file("published/package.json", "dsar");
        file("import-stage-ledger/ledger-1", "ignored");
        old(file("published/orphan-old.pdf", "x"));
        file("quarantine/orphan-new.tmp", "x");
        old(file("published/held.pdf", "x"));
        database.stored(9, "held.pdf", "PUBLISHED", 1);
        document(9, "00112233/key-9", 3L, sha256("doc"), 1);
        old(file("documents/published/00112233/key-9", "doc"));
        old(file("documents/published/00112233/unknown", "doc"));

        JsonNode uploads = run();

        assertThat(failedTitles()).isEmpty();
        assertThat(uploads.path(Extra.OLD.name().toLowerCase(Locale.ROOT)).asLong()).isEqualTo(2);
        assertThat(uploads.path(Extra.RECENT.name().toLowerCase(Locale.ROOT)).asLong()).isEqualTo(1);
        assertThat(uploads.path(Extra.DELETED.name().toLowerCase(Locale.ROOT)).asLong()).isEqualTo(2);
        assertThat(uploads.path(Extra.QUARANTINED_MISSING.name().toLowerCase(Locale.ROOT)).asLong()).isEqualTo(1);
        assertThat(uploads.path("references").asLong()).isEqualTo(12);
        assertThat(uploads.path("hashedBytes").asLong()).as("契約書・文書・署名・開示の package").isEqualTo(3 + 3 + 4 + 4);
    }

    @Test
    void 無い物と大きさと内容と置き場所の違いを全て見つける() throws Exception {
        // 無い: 公開の記録・文書・契約書・業務の表・署名・開示の package
        stored(1, "m1.pdf", "PUBLISHED");
        document(1, "aa/missing", 3L, sha256("doc"), 0);
        database.contract(1, "/app/uploads/v3/contracts/7/none.pdf", null, "/x/contracts/7/none2.pdf", "contracts/7/none3.pdf");
        database.resume(1, "r1.pdf", "確定済");
        database.project(1, "p1.eml");
        database.availability(1, "b1.eml");
        database.signOff(1, "s1.pdf", 4, sha256("sign"));
        database.privacyPackage(1, "k1.json", 4, sha256("dsar"));
        database.engineer(1, "e1.png");
        database.proposal(1, "q1.pdf");
        // 大きさ・内容
        document(2, "aa/size", 4L, sha256("doc"), 0);
        file("documents/published/aa/size", "doc");
        document(3, "aa/hash", 3L, sha256("doc"), 0);
        file("documents/published/aa/hash", "dox");
        database.contract(2, "/app/uploads/current/contracts/7/changed.pdf", sha256("a"), null, null);
        file("contracts/7/changed.pdf", "b");
        // 機能の開放の署名と開示の package: 隔離・公開の記録が在っても、切り詰め・置き換えを見つける
        database.signOff(2, "s2.pdf", 4, sha256("sign"));
        stored(11, "s2.pdf", "PUBLISHED");
        file("published/s2.pdf", "sig");
        database.signOff(3, "s3.pdf", 4, sha256("sign"));
        stored(12, "s3.pdf", "PUBLISHED");
        file("published/s3.pdf", "sigX");
        database.privacyPackage(2, "k2.json", 4, sha256("dsar"));
        stored(13, "k2.json", "PUBLISHED");
        file("published/k2.json", "dsaX");
        database.privacyPackage(3, "k3.json", 4, sha256("dsar"));
        stored(14, "k3.json", "PUBLISHED");
        file("published/k3.json", "dsar+");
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
        assertThat(uploads.path("size").asLong()).as("文書・署名・開示の package").isEqualTo(3);
        assertThat(uploads.path("hash").asLong()).as("文書・契約書・署名・開示の package").isEqualTo(4);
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
        database.contract(1, "/app/contracts/7/../../x.pdf", null, "/etc/passwd", "contracts/x/y.pdf");
        database.proposal(1, "sub/x.pdf");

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
                database.sql("UPDATE t_file_security_metadata SET deleted_flag = 1 WHERE id = 1");
                file("published/late.pdf", "x");
                database.sql("UPDATE t_file_security_metadata SET storage_state = 'QUARANTINED' WHERE id = 3");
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
        database.document(1, "aa/missing-key", 3L, sha256("doc"), PERSON, 0);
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
        try (var statement = database.connection().prepareStatement(
                "INSERT INTO t_file_security_metadata (id, stored_name, file_kind, storage_state) VALUES (?, ?, 'SKILL_SHEET', 'PUBLISHED')")) {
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

    /** 後の版で無くなる表（機能の開放の署名）が無い DB では、失敗にせずに飛ばし、対象なしと残す。他の表が無ければ、読めないとして止まる。 */
    @Test
    void 無くなった表は対象なしと残して飛ばし他の表が無ければ止まる() throws Exception {
        try (UploadsTestDatabase other = UploadsTestDatabase.create()) {
            other.sql("DROP TABLE t_feature_sign_off CASCADE");
            UploadReferences references = new UploadReferences(other.connection());
            MigratorEvidence evidence = new MigratorEvidence(Clock.systemUTC(), new MigratorBuild(true, null, null, null), null, lines::add);
            new UploadsVerification(references, version, Clock.fixed(NOW, ZoneOffset.UTC), false, () -> false, () -> {
            }).run(evidence, UploadsCommands.GROUP);
            assertThat(evidence.failedChecks()).isEmpty();
            assertThat(references.missing()).containsExactly(UploadReferences.Kind.SIGN_OFF);
            assertThat(MigratorProcess.checks(String.join("\n", lines))).anySatisfy(check -> {
                assertThat(check.path("title").asText()).isEqualTo("対象なし（この版の DB に表が無い参照）");
                assertThat(check.path("ok").isNull()).isTrue();
                assertThat(check.path("observed").asText()).isEqualTo("sign_off");
            });

            other.sql("DROP TABLE t_file_security_metadata CASCADE");
            assertThatThrownBy(() -> new UploadReferences(other.connection()).live(UploadReferences.Kind.STORED, reference -> {
            })).isInstanceOf(SQLException.class);
        }
        assertThat(run()).isNotNull();
        assertThat(lines).noneMatch(line -> line.contains("対象なし"));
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
        new UploadsVerification(new UploadReferences(database.connection()), version, Clock.fixed(NOW, ZoneOffset.UTC), showNames, () -> stop, () -> settle.run())
                .run(evidence, UploadsCommands.GROUP);
        String line = evidence.line(MigratorExit.SUCCESS, "x");
        lines.add(line);
        return JSON.readTree(line.substring(MigratorEvidence.PREFIX.length())).path("schema").path("uploads");
    }

    private List<String> failedTitles() {
        return MigratorProcess.checks(String.join("\n", lines)).stream().filter(check -> check.path("ok").isBoolean() && !check.path("ok").asBoolean())
                .map(check -> check.path("title").asText()).toList();
    }

    private void stored(long id, String name, String state) throws SQLException {
        database.stored(id, name, state, 0);
    }

    private void document(long id, String key, Long size, String sha256, int deleted) throws SQLException {
        database.document(id, key, size, sha256, "original.pdf", deleted);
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
