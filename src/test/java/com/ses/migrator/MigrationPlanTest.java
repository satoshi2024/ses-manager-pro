package com.ses.migrator;

import com.ses.migrator.MigrationPlan.Entry;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationState;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** 更新の前の、適用の記録と製品の JAR の照合。判定と、Flyway の実際の照合（H2）の両方で確かめる。 */
class MigrationPlanTest {

    @TempDir
    Path work;

    // ---- 判定

    @Test
    void 記録が成功だけで続きだけが未適用なら通る() {
        MigrationPlan plan = MigrationPlan.evaluate(List.of(success("1"), success("74.3"), success("203"),
                entry("204", MigrationState.PENDING), entry("205.1", MigrationState.PENDING),
                repeatable(MigrationState.SUCCESS), repeatable(MigrationState.OUTDATED), repeatable(MigrationState.SUPERSEDED),
                repeatable(MigrationState.PENDING)), "203");

        assertThat(plan.problems()).isEmpty();
        assertThat(plan.current()).isEqualTo("203");
        assertThat(plan.latest()).isEqualTo("205.1");
        assertThat(plan.pending()).containsExactly("204", "205.1");
        assertThat(plan.repeatables()).as("これから適用する繰返しの変更").containsExactly(repeatable(MigrationState.PENDING).script());
        assertThat(plan.complete()).isFalse();
    }

    /** 途中の印のまま記録が最後の版まである DB を「終わった」と言うのは、繰返しの変更まで終わっている時だけ。 */
    @Test
    void 全て適用済みと言えるのは未適用の版も繰返しの変更も問題も無い時だけ() {
        Entry admin = new Entry(null, MigrationState.PENDING, AdminInitialPassword.SCRIPT);
        Entry other = new Entry(null, MigrationState.PENDING, "R__other.sql");
        assertThat(MigrationPlan.evaluate(List.of(success("1"), success("203")), null).complete()).isTrue();
        // 初期管理者の変更は、照合に本物の hash を使わないので常に内容が違って見える。成功の記録がある時だけ、終わったと見る
        for (MigrationState applied : List.of(MigrationState.SUCCESS, MigrationState.OUTDATED, MigrationState.SUPERSEDED)) {
            Entry done = new Entry(null, applied, AdminInitialPassword.SCRIPT);
            assertThat(MigrationPlan.evaluate(List.of(success("203"), done, admin), null).complete()).as(applied.name()).isTrue();
            assertThat(MigrationPlan.evaluate(List.of(success("203"), done, admin, other), null).complete()).isFalse();
            assertThat(MigrationPlan.evaluate(List.of(success("203"), new Entry(null, applied, "R__other.sql"), other), null).complete())
                    .as("他の繰返しの変更は、内容が変われば終わっていない").isFalse();
        }
        assertThat(MigrationPlan.evaluate(List.of(success("203"), admin), null).complete())
                .as("一度も成功していない（初回の作成が、その前か途中で切れた）").isFalse();
        assertThat(MigrationPlan.evaluate(List.of(success("203"), other), null).complete()).isFalse();
        assertThat(MigrationPlan.evaluate(List.of(success("203"), entry("204", MigrationState.PENDING)), null).complete()).isFalse();
        assertThat(MigrationPlan.evaluate(List.of(success("203"), entry("204", MigrationState.FAILED)), null).complete()).isFalse();
    }

    /**
     * 更新の残り（繰返しの変更と確認）だけが終わっていない DB を、snapshot から戻さずに続けさせる（{@link SchemaSituation#CONTINUE}）前提:
     * 繰返しの変更は、途中で切れた後に初めからやり直しても壊れない。繰返しの変更を足す・変える時は、この形を保つ（保てないなら、続けさせる案内を
     * やめる）。
     */
    @Test
    void 繰返しの変更は途中からやり直せる形の3件だけである() throws IOException {
        Map<String, String> scripts = new TreeMap<>();
        for (String location : List.of("db/migration", "db/migration-prod", "db/privacy-journal")) {
            try (Stream<Path> files = Files.list(Path.of("src/main/resources", location))) {
                for (Path file : files.filter(path -> path.getFileName().toString().startsWith("R__")).toList()) {
                    scripts.put(file.getFileName().toString(), Files.readString(file).replaceAll("--[^\\n]*", ""));
                }
            }
        }
        assertThat(scripts.keySet()).containsExactly("R__crm_contact_reconciliation.sql", "R__remove_v2_sample_data.sql", AdminInitialPassword.SCRIPT);
        scripts.forEach((name, sql) -> {
            Matcher created = Pattern.compile("CREATE PROCEDURE (\\w+)").matcher(sql);
            while (created.find()) {
                assertThat(sql.substring(0, created.start())).as(name + ": 作業用の procedure は、残っていても作り直せる")
                        .contains("DROP PROCEDURE IF EXISTS " + created.group(1));
            }
            assertThat(Pattern.compile("(?m)^\\s*(ALTER|CREATE\\s+(TABLE|VIEW|INDEX|TRIGGER)|DROP\\s+(TABLE|VIEW|INDEX|TRIGGER)|RENAME|TRUNCATE)\\b")
                    .matcher(sql).find()).as(name + ": DDL は、有無を確かめて組み立てる文の中だけ").isFalse();
            Matcher inserted = Pattern.compile("(?s)\\bINSERT\\s+INTO\\b(.*?);").matcher(sql);
            while (inserted.find()) {
                assertThat(inserted.group(1)).as(name + ": INSERT は、既に在れば足さない").contains("NOT EXISTS");
            }
        });
        assertThat(scripts.get("R__remove_v2_sample_data.sql")).as("見本の data の削除は、一度成功していれば何もしない")
                .contains("THEN 'ALREADY_APPLIED'").doesNotContain("PROCEDURE", "PREPARE");
        assertThat(scripts.get(AdminInitialPassword.SCRIPT)).as("初期管理者の変更は、1つの UPDATE だけ").containsOnlyOnce("UPDATE sys_user");
    }

    @Test
    void 何も適用するものが無い更新も通る() {
        MigrationPlan plan = MigrationPlan.evaluate(List.of(success("1"), success("203")), "203");

        assertThat(plan.problems()).isEmpty();
        assertThat(plan.pending()).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(value = MigrationState.class, names = {"SUCCESS", "PENDING"}, mode = EnumSource.Mode.EXCLUDE)
    void 成功と未適用の外の状態の版は1件でも拒む(MigrationState state) {
        assertThat(MigrationPlan.evaluate(List.of(success("1"), entry("2", state), success("203")), "203").problems())
                .as(state.name()).isNotEmpty();
    }

    @ParameterizedTest
    @EnumSource(value = MigrationState.class, names = {"SUCCESS", "PENDING", "OUTDATED", "SUPERSEDED"}, mode = EnumSource.Mode.EXCLUDE)
    void 繰返しの変更も想定の外の状態を拒む(MigrationState state) {
        assertThat(MigrationPlan.evaluate(List.of(success("203"), repeatable(state)), "203").problems()).as(state.name()).isNotEmpty();
    }

    @Test
    void 抜けと版の違いと空の記録と空のJARを拒む() {
        assertThat(MigrationPlan.evaluate(List.of(success("1"), entry("2", MigrationState.PENDING), success("203")), "203").problems())
                .as("適用済みの最新より前の未適用").isNotEmpty();
        assertThat(MigrationPlan.evaluate(List.of(success("1"), success("203")), "202").problems())
                .as("DB の方が新しい: 途中で切れた更新の可能性があるので、値を書き換えて続けさせない").singleElement().asString()
                .contains("203").contains("途中で切れた").contains("--from-version を書き換えて続けず");
        assertThat(MigrationPlan.evaluate(List.of(success("1"), success("203")), "204").problems())
                .singleElement().asString().contains("古いです").doesNotContain("書き換え");
        assertThat(MigrationPlan.evaluate(List.of(success("74.3")), "74.30").problems()).isNotEmpty();
        assertThat(MigrationPlan.evaluate(List.of(entry("1", MigrationState.PENDING)), "1").problems())
                .anyMatch(text -> text.contains("適用の記録がありません"));
        assertThat(MigrationPlan.evaluate(List.of(), "1").problems()).isNotEmpty();
        List<Entry> many = new ArrayList<>(List.of(success("203")));
        for (int version = 1; version <= 30; version++) {
            many.add(entry(String.valueOf(version), MigrationState.FAILED));
        }
        assertThat(MigrationPlan.evaluate(many, "203").problems()).hasSize(11).last().asString().isEqualTo("ほか 20 件");
    }

    // ---- Flyway の実際の照合（H2）

    @Test
    void 実際の記録と照合する() throws Exception {
        Path artifact = location("artifact", Map.of("V1__a.sql", "CREATE TABLE a (id INT)", "V2__b.sql", "CREATE TABLE b (id INT)",
                "R__view.sql", "SELECT 1"));
        String url = "jdbc:h2:mem:migrator-plan-" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1";
        flyway(url, artifact, false).migrate();

        assertThat(MigrationPlan.read(flyway(url, artifact, true), "2").problems()).as("同じ JAR").isEmpty();
        assertThat(MigrationPlan.read(flyway(url, artifact, true), "1").problems()).as("版の違い").isNotEmpty();

        Path newer = location("newer", Map.of("V1__a.sql", "CREATE TABLE a (id INT)", "V2__b.sql", "CREATE TABLE b (id INT)",
                "V3__c.sql", "CREATE TABLE c (id INT)", "R__view.sql", "SELECT 2"));
        MigrationPlan next = MigrationPlan.read(flyway(url, newer, true), "2");
        assertThat(next.problems()).as("続きの変更と、内容の変わった繰返しの変更").isEmpty();
        assertThat(next.pending()).containsExactly("3");

        Path changed = location("changed", Map.of("V1__a.sql", "CREATE TABLE a (id INT, x INT)", "V2__b.sql",
                "CREATE TABLE b (id INT)", "R__view.sql", "SELECT 1"));
        assertThat(MigrationPlan.read(flyway(url, changed, true), "2").problems()).as("適用済みの変更の内容の違い")
                .singleElement().asString().contains("内容が、この製品の JAR と違います").contains("版 1");

        Path gap = location("gap", Map.of("V1__a.sql", "CREATE TABLE a (id INT)", "V1_5__gap.sql", "CREATE TABLE g (id INT)",
                "V2__b.sql", "CREATE TABLE b (id INT)", "R__view.sql", "SELECT 1"));
        assertThat(MigrationPlan.read(flyway(url, gap, true), "2").problems()).as("抜け").isNotEmpty();

        Path older = location("older", Map.of("V1__a.sql", "CREATE TABLE a (id INT)", "R__view.sql", "SELECT 1"));
        assertThat(MigrationPlan.read(flyway(url, older, true), "2").problems()).as("DB が JAR より新しい")
                .anyMatch(text -> text.contains("この製品の JAR に無い変更"));

        Path broken = location("broken", Map.of("V1__a.sql", "CREATE TABLE a (id INT)", "V2__b.sql", "CREATE TABLE b (id INT)",
                "V3__bad.sql", "CREATE TABL x (id INT)", "R__view.sql", "SELECT 1"));
        try {
            flyway(url, broken, false).migrate();
        } catch (RuntimeException expected) {
            assertThat(SafeFailure.failedScript(expected)).isEqualTo("V3__bad.sql");
            assertThat(SafeFailure.describe(expected)).doesNotContain("TABL x");
        }
        assertThat(MigrationPlan.read(flyway(url, newer, true), "2").problems()).as("失敗の記録")
                .anyMatch(text -> text.startsWith("失敗した変更の記録が残っています（版 3）"));
    }

    private Path location(String name, Map<String, String> scripts) throws IOException {
        Path directory = Files.createDirectories(work.resolve(name));
        for (Map.Entry<String, String> script : scripts.entrySet()) {
            Files.writeString(directory.resolve(script.getKey()), script.getValue() + ";\n");
        }
        return directory;
    }

    private static Flyway flyway(String url, Path location, boolean inspection) {
        FluentConfiguration configuration = Flyway.configure().dataSource(url, "sa", "")
                .locations("filesystem:" + location);
        return (inspection ? configuration.ignoreMigrationPatterns("*:pending") : configuration).load();
    }

    private static Entry success(String version) {
        return entry(version, MigrationState.SUCCESS);
    }

    private static Entry entry(String version, MigrationState state) {
        return new Entry(version, state, "V" + version + "__x.sql");
    }

    private static Entry repeatable(MigrationState state) {
        return new Entry(null, state, "R__x.sql");
    }
}
