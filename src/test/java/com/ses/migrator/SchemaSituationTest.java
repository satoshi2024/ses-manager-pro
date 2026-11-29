package com.ses.migrator;

import com.ses.migrator.MigrationMark.State;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * schema の状態ごとの案内（DB 不要）。「削除」「作り直す」は、失敗した初回の作成で利用者の data が無いと証明できる時だけ言う。
 */
class SchemaSituationTest {

    private static final SchemaFacts.Objects FULL = new SchemaFacts.Objects(250, 0, 73L, 0L);
    private static final SchemaFacts.Objects ONLY_HISTORY = new SchemaFacts.Objects(1, 0, 0L, 0L);
    private static final SchemaFacts.Objects NOTHING = new SchemaFacts.Objects(0, 0, 0L, 0L);

    @Test
    void 何も無いschemaだけが初回の作成を始められる() {
        assertThat(SchemaSituation.fresh(new SchemaFacts(NOTHING, false, 0, 0, null, null, true)).ok()).isTrue();
        for (SchemaFacts.Objects objects : List.of(new SchemaFacts.Objects(1, 0, 0L, 0L), new SchemaFacts.Objects(0, 1, 0L, 0L),
                new SchemaFacts.Objects(0, 0, 1L, 0L), new SchemaFacts.Objects(0, 0, 0L, 1L), new SchemaFacts.Objects(0, 1, null, null))) {
            SchemaSituation situation = SchemaSituation.fresh(new SchemaFacts(objects, false, 0, 0, null, null, false));
            assertThat(situation.ok()).as(objects.describe()).isFalse();
            assertKeep(situation);
            assertThat(situation.fix()).contains("接続先");
        }
    }

    /** 作成済みの DB へ誤って fresh を実行しても、削除へ誘わない（業務の data がある）。 */
    @Test
    void 作成済みのschemaでは削除しないことと更新の命令だけを案内する() {
        for (boolean provenNoData : new boolean[]{true, false}) {
            SchemaSituation situation = SchemaSituation.fresh(new SchemaFacts(FULL, true, 205, 0, "203", null, provenNoData));

            assertThat(situation.ok()).isFalse();
            assertKeep(situation);
            assertThat(situation.fix()).contains("作成済みです。削除しないでください").contains("--mode=upgrade --from-version=203");
        }
    }

    @Test
    void 失敗した初回の作成で利用者のdataが無いと証明できる時だけ作り直しを案内する() {
        MigrationMark fresh = MigrationMark.begin(MigrationMode.FRESH, null, "");
        for (SchemaFacts facts : List.of(
                new SchemaFacts(FULL, true, 100, 1, "100", fresh, true),
                new SchemaFacts(FULL, true, 100, 0, "100", fresh, true),
                new SchemaFacts(FULL, true, 100, 1, "100", null, true))) {
            SchemaSituation situation = SchemaSituation.fresh(facts);
            assertThat(situation.ok()).isFalse();
            assertThat(situation.recreateSchema()).isTrue();
            assertThat(situation.rerunAsIs()).isFalse();
            assertThat(situation.fix()).contains("利用者の data はまだ無いので、schema を削除し");
        }
        SchemaSituation leftover = SchemaSituation.fresh(new SchemaFacts(ONLY_HISTORY, true, 0, 0, null, null, true));
        assertThat(leftover.recreateSchema()).as("空の記録の表だけ").isTrue();
        // 証明できない時は、同じ形でも削除を言わない
        for (SchemaFacts facts : List.of(
                new SchemaFacts(FULL, true, 100, 1, "100", fresh, false),
                new SchemaFacts(FULL, true, 100, 0, "100", fresh, false),
                new SchemaFacts(FULL, true, 100, 1, "100", null, false),
                new SchemaFacts(FULL, true, 0, 0, null, null, false))) {
            assertKeep(SchemaSituation.fresh(facts));
        }
    }

    /** 強制終了（SIGKILL・memory 不足）では失敗の行が残らない。適用の前に書いた印だけで、途中であることが分かる。 */
    @Test
    void 途中の印がある更新は止めてsnapshotから戻すことを案内する() {
        for (String latest : List.of("203", "205")) {
            SchemaFacts facts = new SchemaFacts(FULL, true, 205, 0, latest, MigrationMark.begin(MigrationMode.UPGRADE, "203", ""), false);
            for (SchemaSituation situation : List.of(SchemaSituation.unfinished(facts), SchemaSituation.fresh(facts))) {
                assertThat(situation.ok()).isFalse();
                assertKeep(situation);
                assertThat(situation.fix()).contains("前の更新が終わっていません").contains("snapshot から DB を戻して").contains("この schema を削除せず");
            }
        }
        SchemaFacts failed = new SchemaFacts(FULL, true, 205, 1, "203", null, false);
        assertThat(SchemaSituation.unfinished(failed).fix()).contains("snapshot から DB を戻して");
        assertThat(SchemaSituation.unfinished(new SchemaFacts(FULL, true, 205, 0, "203", null, false)).ok()).isTrue();
    }

    /** 適用は全て終わり、事後の確認だけが合格していない。snapshot から戻すと、その後の業務の data を失うので、戻させない。 */
    @Test
    void 適用が終わった印では確認の合格を求めsnapshotから戻させない() {
        for (MigrationMode mode : MigrationMode.values()) {
            SchemaFacts facts = new SchemaFacts(FULL, true, 206, 0, "204", new MigrationMark(mode, State.APPLIED, "203", ""), false);
            SchemaSituation situation = SchemaSituation.unfinished(facts);

            assertThat(situation.ok()).as("合格するまで次の更新を始めない").isFalse();
            assertKeep(situation);
            assertThat(situation.fix()).contains("verify").contains("snapshot からも戻さず");
        }
    }

    @Test
    void 印は書いた形のまま読め元のcommentを保ち読めない印は最も安全な側になる() {
        for (MigrationMode mode : MigrationMode.values()) {
            for (String original : List.of("", "運用の注記 'x' | y \\ z", "a|b|c|d|e")) {
                MigrationMark mark = MigrationMark.begin(mode, mode == MigrationMode.UPGRADE ? "74.3" : null, original);
                assertThat(MigrationMark.parse(mark.text())).isEqualTo(mark);
                assertThat(MigrationMark.parse(mark.applied().text())).isEqualTo(mark.applied());
                assertThat(mark.applied().original()).isEqualTo(original);
                assertThat(mark.applied().state()).isEqualTo(State.APPLIED);
            }
        }
        for (String none : new String[]{null, "", "運用の注記", "ses_migrator|fresh|APPLYING||"}) {
            assertThat(MigrationMark.parse(none)).as("印が無い").isNull();
        }
        for (String broken : List.of("SES_MIGRATOR|", "SES_MIGRATOR|fresh", "SES_MIGRATOR|other|APPLYING|1|", "SES_MIGRATOR|fresh|DONE|1|")) {
            MigrationMark mark = MigrationMark.parse(broken);
            assertThat(mark.state()).as(broken).isEqualTo(State.APPLYING);
            assertThat(mark.mode()).as("削除を案内しない側").isEqualTo(MigrationMode.UPGRADE);
        }
    }

    /** 見る権限の無い物を 0 と書かない。 */
    @Test
    void 権限が無く見えない物は件数にも題名にも合否にも入れない() {
        assertThat(new SchemaFacts.Objects(6, 0, null, null).describe()).isEqualTo("table 6、view 0");
        assertThat(FULL.describe()).isEqualTo("table 250、view 0、trigger 73、routine 0").doesNotContain("event");
        assertThat(DatabaseKind.APPLICATION.seen()).isEqualTo("table・view・trigger・routine");
        assertThat(DatabaseKind.APPLICATION.unseen()).isEqualTo("event");
        assertThat(DatabaseKind.JOURNAL.seen()).isEqualTo("table・view");
        assertThat(DatabaseKind.JOURNAL.unseen()).contains("trigger", "routine", "event");
        List<String> lines = new ArrayList<>();
        MigratorEvidence evidence = new MigratorEvidence(java.time.Clock.systemUTC(), new MigratorBuild(true, null, null, null), null, lines::add);
        evidence.observe("schema の状態", "確かめていない物", "event");
        assertThat(lines).singleElement().asString().contains("\"ok\":null");
        assertThat(evidence.passedChecks()).isZero();
    }

    private static void assertKeep(SchemaSituation situation) {
        assertThat(situation.ok()).isFalse();
        assertThat(situation.recreateSchema()).isFalse();
        assertThat(situation.rerunAsIs()).isFalse();
        assertThat(situation.fix()).as("削除・作り直しへ誘わない")
                .containsAnyOf("削除しないでください", "削除せず").doesNotContain("schema を削除し、", "作り直し");
    }
}
