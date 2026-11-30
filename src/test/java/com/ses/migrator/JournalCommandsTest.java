package com.ses.migrator;

import com.ses.migrator.VerificationChecks.Item;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** 保全の記録の DB（Journal）の命令（DB 不要の経路）。業務の DB の秘密を受け付けず、URL と instance を確かめる。 */
class JournalCommandsTest {

    private static final String APP_UUID = "--app-server-uuid=3e11fa47-71ca-11e1-9e33-c80aa9429562";

    @TempDir
    Path work;

    private final String password = MigratorApplicationTest.secret();
    private int sequence;

    @Test
    void 確認の一覧は手順書のJournalのSQLと同じである() throws Exception {
        String runbook = Files.readString(Path.of(".kiro/specs/production-launch/deploy-runbook.md")).replace("\r\n", "\n");
        String section = runbook.substring(runbook.indexOf("### 3.6 "), runbook.indexOf("## 4. "));
        int start = section.indexOf("```sql\n");
        List<String> documented = new ArrayList<>();
        StringBuilder notes = new StringBuilder();
        for (String line : section.substring(start + 7, section.indexOf("  ```", start)).split("\n")) {
            int comment = line.indexOf("--");
            String code = (comment < 0 ? line : line.substring(0, comment)).strip();
            notes.append(comment < 0 ? "" : line.substring(comment)).append('\n');
            if (!code.isEmpty()) {
                documented.add(code.replace("'privacy_journal'", "DATABASE()").replaceAll(";$", ""));
            }
        }
        List<Item> items = VerificationChecks.load(JournalCommands.CHECKS);

        assertThat(items.stream().map(Item::sql).toList()).isEqualTo(documented);
        for (Item item : items) {
            for (String row : item.expected()) {
                for (String column : row.split(" \\| ")) {
                    assertThat(notes.toString()).as(item.title()).contains(column);
                }
            }
        }
        assertThat(items.get(0).expected()).containsExactly("1 | V1__privacy_journal_core.sql | 1");
        try (var files = Files.list(Path.of("src/main/resources/db/privacy-journal"))) {
            assertThat(files.map(file -> file.getFileName().toString()).toList()).as("変更を足したら一覧の期待も足す")
                    .containsExactly("V1__privacy_journal_core.sql");
        }
        assertThat(items.get(2).freshOnly()).as("記録を始めた後は件数を問わない").isTrue();
        assertThat(items.get(0).freshOnly()).isFalse();
        assertThat(items.get(1).freshOnly()).isFalse();
    }

    @Test
    void 引数と環境変数の誤りは2で終わる() throws Exception {
        assertExit(2, environment(), "journal");
        assertExit(2, environment(), "journal", "migrate");
        assertExit(2, environment(), "journal", "migrate", "--mode=fresh");
        assertExit(2, environment(), "journal", "migrate", "--mode=fresh", "--app-server-uuid=x");
        assertExit(2, environment(), "journal", "migrate", "--mode=upgrade", APP_UUID);
        assertExit(2, environment(), "journal", "verify", "--mode=fresh", "--from-version=1", APP_UUID);
        assertExit(2, environment(), "journal", "verify", "--mode=fresh", "--app-user=x", APP_UUID);
        // 業務の DB の host も要る（server_uuid は snapshot から戻すと変わる）
        for (String host : List.of("", "--app-db-host=user@x")) {
            List<String> args = new ArrayList<>(List.of("journal", "migrate", "--mode=fresh", APP_UUID, "--expect-host=journal.example",
                    "--expect-schema=privacy_journal"));
            if (!host.isEmpty()) {
                args.add(host);
            }
            assertExit(2, environment(), args.toArray(String[]::new));
        }
        // 業務の DB の秘密を、この命令へ渡していれば拒む
        for (String name : List.of(MigratorEnvironment.ADMIN_HASH, MigratorEnvironment.ADMIN_PASSWORD, MigratorEnvironment.APP_PASSWORD)) {
            MigratorProcess.Result result = assertExit(2, with(environment(), name, password), "journal", "migrate", "--mode=fresh", APP_UUID);
            assertThat(result.evidence().path("message").asText()).contains(name);
        }
    }

    @Test
    void URLの検査は業務のDBと同じで接続の前に拒む() throws Exception {
        for (String url : List.of("jdbc:mysql://journal.example/privacy_journal",
                "jdbc:mysql://journal.example/privacy_journal?x=1#sslMode=VERIFY_IDENTITY",
                "jdbc:mysql://journal.example/privacy_journal?sslMode=VERIFY_IDENTITY#",
                "jdbc:mysql://journal.example,b.example/privacy_journal?sslMode=VERIFY_IDENTITY",
                "jdbc:mysql://journal.example/privacy_journal?sslMode=REQUIRED",
                "jdbc:mysql://journal.example/privacy_journal?sslMode=VERIFY_IDENTITY&autoReconnect=true")) {
            assertExit(2, with(environment(), MigratorEnvironment.URL, url), "journal", "migrate", "--mode=fresh", APP_UUID);
        }
        assertExit(3, environment(), "journal", "migrate", "--mode=fresh", APP_UUID, "--app-db-host=app-db.example", "--expect-host=app-db.example",
                "--expect-schema=privacy_journal");
        assertExit(3, environment(), "journal", "verify", "--mode=fresh", APP_UUID, "--app-db-host=app-db.example", "--expect-host=journal.example",
                "--expect-schema=ses_manager_db");
        // 業務の DB と同じ host は、port や大文字小文字が違っても拒む
        for (String same : List.of("journal.example", "JOURNAL.example:3307")) {
            MigratorProcess.Result result = assertExit(3, environment(), "journal", "migrate", "--mode=fresh", APP_UUID, "--app-db-host=" + same,
                    "--expect-host=journal.example", "--expect-schema=privacy_journal");
            assertThat(result.evidence().path("message").asText()).contains("業務の DB の host と同じ");
        }
    }

    @Test
    void 接続できない時は8で終わる() throws Exception {
        int closed;
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            closed = socket.getLocalPort();
        }
        Map<String, String> environment = with(environment(), MigratorEnvironment.URL,
                "jdbc:mysql://127.0.0.1:" + closed + "/privacy_journal?sslMode=VERIFY_IDENTITY");
        String[] expect = {APP_UUID, "--app-db-host=app-db.example", "--expect-host=127.0.0.1:" + closed, "--expect-schema=privacy_journal"};
        assertExit(8, environment, "journal", "migrate", "--mode=fresh", expect[0], expect[1], expect[2], expect[3]);
        assertExit(8, environment, "journal", "verify", "--mode=upgrade", expect[0], expect[1], expect[2], expect[3]);
    }

    private Map<String, String> environment() {
        Map<String, String> environment = new LinkedHashMap<>();
        environment.put(MigratorEnvironment.URL, "jdbc:mysql://journal.example/privacy_journal?sslMode=VERIFY_IDENTITY");
        environment.put(MigratorEnvironment.USER, "journal_migrator");
        environment.put(MigratorEnvironment.PASSWORD, password);
        return environment;
    }

    private static Map<String, String> with(Map<String, String> environment, String name, String value) {
        Map<String, String> copy = new LinkedHashMap<>(environment);
        copy.put(name, value);
        return copy;
    }

    private MigratorProcess.Result assertExit(int expected, Map<String, String> environment, String... args)
            throws IOException, InterruptedException {
        MigratorProcess.Result result = new MigratorProcess(work.resolve("run-" + sequence++)).env(environment).run(
                // 接続先の引数は、試験が書いていなければ足す
                Arrays.stream(args).anyMatch(argument -> argument.startsWith("--expect-")) ? args : Stream.concat(Arrays.stream(args),
                        Stream.of("--expect-host=journal.example", "--expect-schema=privacy_journal", "--app-db-host=app-db.example"))
                        .toArray(String[]::new));
        assertThat(result.exitCode()).as(String.join(" ", args) + "\n" + result.output()).isEqualTo(expected);
        assertThat(result.evidence().path("exitCode").asInt()).isEqualTo(expected);
        MigratorApplicationTest.assertNoSecret(result.output(), password);
        assertThat(result.output()).doesNotContain(" DEBUG ", "\tat ", "runbook", ".kiro", "NF07");
        return result;
    }
}
