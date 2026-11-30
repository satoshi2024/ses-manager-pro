package com.ses.migrator;

import com.ses.backup.quiesce.BackupQuiesceRunningInstances;
import com.ses.migrator.VerificationChecks.Item;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 事後の確認の一覧（DB 不要）。原本は {@code migrator/verify-checks.sql} で、配備の手順書 §3.4 の SQL と文・順序・期待の値が一致する
 * （片方だけを変えると失敗する）。
 */
class VerificationChecksTest {

    private static final Pattern SCALAR = Pattern.compile("^'?([0-9][0-9.]*)'?");

    @Test
    void 一覧は配備の手順書の確認のSQLと文も順序も期待の値も同じである() throws Exception {
        List<Documented> documented = documented();
        List<Item> items = VerificationChecks.load(VerificationChecks.RESOURCE);
        List<MigrationVersion> versions = versions();

        assertThat(items.stream().map(item -> normalize(item.sql())).toList())
                .as("事後の確認の一覧（src/main/resources/migrator/verify-checks.sql）と配備の手順書 §3.4 の SQL の文と順序。"
                        + "片方を変えたら、もう片方も同じ変更で直す")
                .isEqualTo(documented.stream().map(Documented::sql).toList());
        int scalars = 0;
        for (int index = 0; index < items.size(); index++) {
            Item item = items.get(index);
            Documented document = documented.get(index);
            if (item.recordOnly()) {
                continue;
            }
            Matcher scalar = SCALAR.matcher(document.trailing());
            if (scalar.find()) {
                scalars++;
                assertThat(item.expected()).as(item.title()).hasSize(1);
                String expected = item.expected().get(0);
                if (expected.equals("{latest}")) {
                    assertThat(scalar.group(1)).as(item.title()).isEqualTo(versions.get(versions.size() - 1).getVersion());
                } else if (expected.equals("{versioned}")) {
                    assertThat(scalar.group(1)).as(item.title()).isEqualTo(String.valueOf(versions.size()));
                } else {
                    assertThat(expected).as(item.title()).isEqualTo(scalar.group(1));
                }
            } else if (document.trailing().startsWith("全て0")) {
                assertThat(item.expected()).as(item.title()).hasSize(1);
                assertThat(item.expected().get(0).split(" \\| ")).as(item.title()).containsOnly("0");
            } else {
                for (String row : item.expected()) {
                    for (String column : row.split(" \\| ")) {
                        if (!column.startsWith("~")) {
                            assertThat(document.trailing() + "\n" + document.following()).as(item.title()).contains(column);
                        }
                    }
                }
            }
        }
        assertThat(scalars).as("期待の値を数で照合した項目").isGreaterThanOrEqualTo(35);
    }

    @Test
    void 記録だけの項目は最後の1つで値を隠すのは利用者の一覧だけである() {
        List<Item> items = VerificationChecks.load(VerificationChecks.RESOURCE);

        assertThat(items.stream().filter(Item::recordOnly).map(Item::title)).containsExactly("表ごとの trigger の件数");
        assertThat(items.stream().filter(Item::masked).map(Item::sql)).singleElement().asString().contains("LEFT(password, 7)");
        assertThat(items.stream().filter(Item::distinct)).singleElement().satisfies(item ->
                assertThat(item.sql()).contains("version IS NULL"));
        assertThat(items.stream().filter(item -> !item.masked()).map(Item::sql))
                .as("password の列の値を出力する項目は値を隠す").noneMatch(sql -> sql.matches("(?s)SELECT [^()]*password.*FROM.*"));
        assertThat(items.stream().filter(item -> item.appliesTo(MigrationMode.UPGRADE)).count()).isBetween(20L, 40L);
        assertThat(items).allMatch(item -> item.appliesTo(MigrationMode.FRESH));
    }

    @Test
    void 題名は業務の言葉で内部の番号や文書名を含まない() {
        Pattern internal = Pattern.compile("NF-?[0-9]|\\bV[0-9]{2,}|RB-|DBA-|§|runbook|\\.kiro|B0|F1|F2|epoch");
        for (Item item : VerificationChecks.load(VerificationChecks.RESOURCE)) {
            assertThat(internal.matcher(item.title()).find()).as(item.title()).isFalse();
        }
        assertThat(VerificationChecks.load(VerificationChecks.RESOURCE).stream().map(Item::title).distinct().count()).isEqualTo(VerificationChecks.load(VerificationChecks.RESOURCE).size());
    }

    @Test
    void 更新の後に業務のdataで変わる項目は初回だけの確認にする() {
        for (Item item : VerificationChecks.load(VerificationChecks.RESOURCE)) {
            boolean structure = item.sql().contains("information_schema.") || item.sql().contains("FROM flyway_schema_history")
                    || item.sql().contains("password IN ('admin123'");
            if (!structure) {
                assertThat(item.freshOnly()).as(item.title()).isTrue();
            }
        }
    }

    /** 更新の前の「app が止まっている」の判定は、配備の手順書 §2 の4（信号表）と同じ条件である。 */
    @Test
    void appの停止の判定は手順書の信号表の条件と同じである() throws Exception {
        String runbook = normalize(Files.readString(Path.of(".kiro/specs/production-launch/deploy-runbook.md")));
        assertThat(runbook).contains("FROM " + BackupQuiesceRunningInstances.TABLE + " WHERE status <> 'STOPPED';")
                .contains("行がある場合は beat_age_seconds が " + BackupQuiesceRunningInstances.DEAD_SECONDS + " を超えるまで待つ")
                .contains("TIMESTAMPDIFF(SECOND, last_beat_at, UTC_TIMESTAMP(6)) AS beat_age_seconds");
        assertThat(BackupQuiesceRunningInstances.COUNT_SQL).contains("WHERE status <> 'STOPPED'")
                .contains("TIMESTAMPDIFF(SECOND, last_beat_at, UTC_TIMESTAMP(6)) <= " + BackupQuiesceRunningInstances.DEAD_SECONDS);
    }

    @Test
    void 実測の比較は列と行と順序と置換えを見る() {
        Item rows = item("-- @expect a | 1\n-- @expect b | NULL");
        assertThat(rows.matches(List.of(List.of("a", "1"), Arrays.asList("b", null)), Map.of())).isTrue();
        assertThat(rows.matches(List.of(Arrays.asList("b", null), List.of("a", "1")), Map.of())).as("順序").isFalse();
        assertThat(rows.matches(List.of(List.of("a", "1")), Map.of())).as("不足").isFalse();
        assertThat(rows.matches(List.of(List.of("a", "1"), Arrays.asList("b", null), List.of("c", "1")), Map.of())).as("余分").isFalse();
        assertThat(rows.matches(List.of(List.of("a", "1"), List.of("b", "NULL")), Map.of())).as("文字の NULL").isFalse();
        assertThat(rows.matches(List.of(List.of("a", "1", "x"), Arrays.asList("b", null)), Map.of())).as("列の数").isFalse();
        assertThat(rows.matches(List.of(), Map.of())).isFalse();

        Item latest = item("-- @expect {latest}");
        assertThat(latest.matches(List.of(List.of("203")), Map.of("latest", "203"))).isTrue();
        assertThat(latest.matches(List.of(List.of("202")), Map.of("latest", "203"))).isFalse();
        assertThat(latest.matches(List.of(List.of("203")), Map.of())).as("置換えの値が無い").isFalse();

        Item regex = item("-- @expect ~[a-c]+(x|y) | 1");
        assertThat(regex.matches(List.of(List.of("abcy", "1")), Map.of())).isTrue();
        assertThat(regex.matches(List.of(List.of("abcz", "1")), Map.of())).isFalse();
        assertThat(regex.matches(List.of(Arrays.asList(null, "1")), Map.of())).isFalse();

        Item distinct = item("-- @expect a\n-- @expect b\n-- @distinct");
        assertThat(distinct.matches(List.of(List.of("a"), List.of("a"), List.of("b")), Map.of())).isTrue();
        assertThat(distinct.matches(List.of(List.of("a"), List.of("c")), Map.of())).isFalse();

        assertThat(item("-- @expect a\n-- @fix 直し方 です").fix()).isEqualTo("直し方 です");
        assertThat(item("-- @expect a").fix()).isNull();
        assertThat(VerificationChecks.load(VerificationChecks.RESOURCE)).filteredOn(check -> check.title().equals("作業用の procedure が残っていない"))
                .singleElement().satisfies(check -> assertThat(check.fix()).contains("__ses_").contains("DROP PROCEDURE"));
        Item masked = item("-- @expect a\n-- @mask");
        assertThat(masked.observed(List.of(List.of("secret-value")))).isEqualTo("1 行（値は出力しない）");
        assertThat(rows.observed(List.of(List.of("a", "1"), Arrays.asList("b", null)))).isEqualTo("a | 1 / b | NULL");
        assertThat(rows.observed(List.of())).isEqualTo("（0 行）");
    }

    @Test
    void 初期管理者の項目は平文と弱いcostのhashを不合格にする() {
        Item admin = VerificationChecks.load(VerificationChecks.RESOURCE).stream().filter(Item::masked).findFirst().orElseThrow();
        assertThat(admin.matches(List.of(Arrays.asList("admin", "$2a$10$", "1", "0", null)), Map.of())).isTrue();
        assertThat(admin.matches(List.of(Arrays.asList("admin", "admin12", "1", "0", null)), Map.of())).isFalse();
        assertThat(admin.matches(List.of(Arrays.asList("admin", "$2a$09$", "1", "0", null)), Map.of())).isFalse();
        assertThat(admin.matches(List.of(Arrays.asList("admin", "$2a$10$", "0", "0", null)), Map.of())).isFalse();
        assertThat(admin.matches(List.of(Arrays.asList("admin", "$2a$10$", "1", "0", null),
                Arrays.asList("r3_user", "$2a$10$", "1", "0", null)), Map.of())).as("他の利用者").isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "", "-- @title a\n-- @scope always\nSELECT 1;", "-- @title a\n-- @expect 1\nSELECT 1;",
            "-- @title a\n-- @scope always\n-- @expect 1\n-- @record\nSELECT 1;", "-- @title a\n-- @scope sometimes\n-- @expect 1\nSELECT 1;",
            "-- @title a\n-- @scope always\n-- @expect 1\n-- @skip\nSELECT 1;", "-- @title a\n-- @scope always\n-- @expect 1\nDELETE FROM x;",
            "-- @title a\n-- @scope always\n-- @expect 1\nSELECT 1; DELETE FROM x;", "-- @title a\n-- @scope always\n-- @expect 1\nSELECT 1",
            "-- @title a\n-- @title b\n-- @scope always\n-- @expect 1\nSELECT 1;", "SELECT 1;", "-- @scope always\nSELECT 1;",
            "-- @title \n-- @scope always\n-- @expect 1\nSELECT 1;"})
    void 形の違う一覧は読まずに失敗する(String text) {
        assertThatThrownBy(() -> VerificationChecks.parse(text)).isInstanceOf(IllegalStateException.class);
    }

    private static Item item(String directives) {
        return VerificationChecks.parse("-- @title t\n-- @scope always\n" + directives + "\nSELECT 1;").get(0);
    }

    /** 手順書の SQL の文1つ（{@code trailing} は文の終わりの注釈、{@code following} は次の文までの注釈の行）。 */
    private record Documented(String sql, String trailing, String following) {
    }

    private static List<Documented> documented() throws Exception {
        String runbook = Files.readString(Path.of(".kiro/specs/production-launch/deploy-runbook.md")).replace("\r\n", "\n");
        String section = runbook.substring(runbook.indexOf("### 3.4 "), runbook.indexOf("### 3.5 "));
        int start = section.indexOf("```sql\n");
        String block = section.substring(start + "```sql\n".length(), section.indexOf("\n```", start));
        List<Documented> documented = new ArrayList<>();
        StringBuilder sql = new StringBuilder();
        for (String line : block.split("\n")) {
            int comment = line.indexOf("--");
            String code = (comment < 0 ? line : line.substring(0, comment)).strip();
            String note = comment < 0 ? "" : line.substring(comment + 2).strip();
            if (code.isEmpty()) {
                if (!documented.isEmpty() && sql.isEmpty()) {
                    Documented last = documented.remove(documented.size() - 1);
                    documented.add(new Documented(last.sql(), last.trailing(), last.following() + "\n" + note));
                }
                continue;
            }
            sql.append(sql.isEmpty() ? "" : " ").append(code);
            if (code.endsWith(";")) {
                documented.add(new Documented(normalize(sql.substring(0, sql.length() - 1)), note, ""));
                sql.setLength(0);
            }
        }
        assertThat(sql.toString()).as("手順書の SQL の文が終わっていない").isEmpty();
        return documented;
    }

    /** 製品の JAR に入る版（SQL と Java）。 */
    private static List<MigrationVersion> versions() throws Exception {
        Pattern name = Pattern.compile("^V([0-9]+(?:_[0-9]+)*)__.+\\.(?:sql|java)$");
        List<MigrationVersion> versions = new ArrayList<>();
        for (Path root : List.of(Path.of("src/main/resources/db/migration"), Path.of("src/main/java/db/migration"))) {
            try (var files = Files.list(root)) {
                for (Path file : files.toList()) {
                    Matcher matcher = name.matcher(file.getFileName().toString());
                    if (matcher.matches()) {
                        versions.add(MigrationVersion.fromVersion(matcher.group(1).replace('_', '.')));
                    }
                }
            }
        }
        versions.sort(null);
        return versions;
    }

    private static String normalize(String sql) {
        return sql.replaceAll("\\s+", " ").strip();
    }
}
