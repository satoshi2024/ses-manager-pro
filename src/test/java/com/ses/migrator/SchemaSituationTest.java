package com.ses.migrator;

import com.ses.config.DatabaseChangeMark;
import com.ses.migrator.MigrationMark.State;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * schema の状態ごとの案内（DB 不要。data の有無の証明だけ H2）。「削除」「作り直す」は、失敗した初回の作成で利用者の data が無いと証明できる
 * 時だけ言う。
 */
class SchemaSituationTest {

    private static final SchemaFacts.Objects FULL = new SchemaFacts.Objects(250, 0, 73L, 0L);
    private static final SchemaFacts.Objects ONLY_HISTORY = new SchemaFacts.Objects(1, 0, 0L, 0L);
    private static final SchemaFacts.Objects NOTHING = new SchemaFacts.Objects(0, 0, 0L, 0L);
    private static final MigrationMark FRESH = MigrationMark.begin(MigrationMode.FRESH, null, "203", "");
    private static final MigrationMark UPGRADE = MigrationMark.begin(MigrationMode.UPGRADE, "203", "206", "");
    /** 変更に使った版の image の照合: 全て適用済み。 */
    private static final MigrationPlan COMPLETE = new MigrationPlan("206", "206", List.of(), List.of(), List.of());

    @Test
    void 何も無いschemaだけが初回の作成を始められる() {
        assertThat(SchemaSituation.fresh(new SchemaFacts(NOTHING, false, 0, 0, null, null, true), null).ok()).isTrue();
        for (SchemaFacts.Objects objects : List.of(new SchemaFacts.Objects(1, 0, 0L, 0L), new SchemaFacts.Objects(0, 1, 0L, 0L),
                new SchemaFacts.Objects(0, 0, 1L, 0L), new SchemaFacts.Objects(0, 0, 0L, 1L), new SchemaFacts.Objects(0, 1, null, null))) {
            SchemaSituation situation = SchemaSituation.fresh(new SchemaFacts(objects, false, 0, 0, null, null, false), null);
            assertThat(situation.ok()).as(objects.describe()).isFalse();
            assertKeep(situation);
            assertThat(situation.fix()).contains("接続先");
        }
    }

    /** 作成済みの DB へ誤って fresh を実行しても、削除へ誘わない（業務の data がある）。 */
    @Test
    void 作成済みのschemaでは削除しないことと更新の命令だけを案内する() {
        for (boolean provenNoData : new boolean[]{true, false}) {
            SchemaSituation situation = SchemaSituation.fresh(new SchemaFacts(FULL, true, 205, 0, "203", null, provenNoData), null);

            assertThat(situation.ok()).isFalse();
            assertKeep(situation);
            assertThat(situation.fix()).contains("作成済みです。削除しないでください").contains("--mode=upgrade --from-version=203");
        }
    }

    @Test
    void 失敗した初回の作成で利用者のdataが無いと証明できる時だけ作り直しを案内する() {
        for (SchemaFacts facts : List.of(
                new SchemaFacts(FULL, true, 100, 1, "100", FRESH, true),
                new SchemaFacts(FULL, true, 100, 0, "100", FRESH, true))) {
            for (SchemaSituation situation : List.of(SchemaSituation.fresh(facts, COMPLETE), SchemaSituation.upgrade(facts, COMPLETE),
                    SchemaSituation.verify(facts, MigrationMode.FRESH, COMPLETE))) {
                assertThat(situation.ok()).isFalse();
                assertThat(situation.recreateSchema()).isTrue();
                assertThat(situation.rerunAsIs()).isFalse();
                assertThat(situation.fix()).contains("利用者の data はまだ無いので、schema を削除し").contains("他に実行中の task が無いこと");
            }
        }
        SchemaFacts leftover = new SchemaFacts(ONLY_HISTORY, true, 0, 0, null, null, true);
        assertThat(SchemaSituation.fresh(leftover, COMPLETE).recreateSchema()).as("空の記録の表だけ").isTrue();
        assertThat(SchemaSituation.verify(leftover, MigrationMode.FRESH, COMPLETE).recreateSchema()).isTrue();
        // 証明できない時は、同じ形でも削除を言わない
        for (SchemaFacts facts : List.of(
                new SchemaFacts(FULL, true, 100, 1, "100", FRESH, false),
                new SchemaFacts(FULL, true, 100, 0, "100", FRESH, false),
                new SchemaFacts(FULL, true, 0, 0, null, null, false))) {
            assertKeep(SchemaSituation.fresh(facts, COMPLETE));
        }
    }

    /** 印を書くのはこの製品の移行用の image だけで、初回の作成は必ず印を書く。印の無い失敗の記録は、他の道具・他の製品の跡。 */
    @Test
    void 印の無い失敗の記録では作り直しを案内しない() {
        for (boolean provenNoData : new boolean[]{true, false}) {
            for (SchemaFacts facts : List.of(
                    new SchemaFacts(FULL, true, 100, 1, "100", null, provenNoData),
                    new SchemaFacts(ONLY_HISTORY, true, 0, 1, null, null, provenNoData),
                    new SchemaFacts(new SchemaFacts.Objects(5, 0, 0L, 0L), true, 0, 0, null, null, provenNoData))) {
                assertKeep(SchemaSituation.fresh(facts, COMPLETE));
            }
            SchemaFacts failed = new SchemaFacts(FULL, true, 205, 1, "203", null, provenNoData);
            for (SchemaSituation situation : List.of(SchemaSituation.upgrade(failed, COMPLETE), SchemaSituation.verify(failed, MigrationMode.UPGRADE, COMPLETE))) {
                assertKeep(situation);
                assertThat(situation.fix()).contains("snapshot から DB を戻して");
            }
        }
    }

    /** 強制終了（SIGKILL・memory 不足）では失敗の行が残らない。適用の前に書いた印だけで、途中であることが分かる。 */
    @Test
    void 途中の印がある更新は止めてsnapshotから戻すことを案内する() {
        for (String latest : List.of("203", "205")) {
            SchemaFacts facts = new SchemaFacts(FULL, true, 205, 0, latest, UPGRADE, false);
            for (SchemaSituation situation : List.of(SchemaSituation.upgrade(facts, null), SchemaSituation.fresh(facts, COMPLETE),
                    SchemaSituation.verify(facts, MigrationMode.UPGRADE, new MigrationPlan(latest, "206", List.of("206"), List.of(), List.of())))) {
                assertThat(situation.ok()).isFalse();
                assertKeep(situation);
                assertThat(situation.fix()).contains("前の更新が終わっていません").contains("snapshot から DB を戻して").contains("この schema を削除せず")
                        .contains("他に実行中の task が無いこと");
            }
        }
        assertThat(SchemaSituation.upgrade(new SchemaFacts(FULL, true, 205, 0, "203", null, false), null).ok()).isTrue();
    }

    /**
     * 途中の印のまま、記録が最後の版まである（終わりの印だけが書けなかった、または最後の記録の直後に切れた）。変更に使った版の image の確認が、
     * 繰返しの変更まで終わったと確かめられた時だけ合格にする。
     */
    @Test
    void 最後の版まで記録された途中の印は確認で続けられ終わったと確かめられなければ戻す() {
        SchemaFacts facts = new SchemaFacts(FULL, true, 208, 0, "206", UPGRADE, false);
        assertThat(facts.reachedTarget()).isTrue();
        MigrationPlan newer = new MigrationPlan("206", "207", List.of("207"), List.of(), List.of());
        for (SchemaSituation situation : List.of(SchemaSituation.upgrade(facts, newer), SchemaSituation.upgrade(facts, null),
                SchemaSituation.fresh(facts, COMPLETE))) {
            assertKeep(situation);
            assertThat(situation.fix()).contains("verify").contains("snapshot からも戻さず");
        }
        assertThat(SchemaSituation.verify(facts, MigrationMode.UPGRADE, COMPLETE).ok()).isTrue();
        // 繰返しの変更が終わっていない
        SchemaSituation interrupted = SchemaSituation.verify(facts, MigrationMode.UPGRADE,
                new MigrationPlan("206", "206", List.of(), List.of("R__other.sql"), List.of()));
        assertKeep(interrupted);
        assertThat(interrupted.fix()).as("残りは同じ版の image で続けられる（戻させない）").contains("--mode=upgrade --from-version=206")
                .contains("変更に使った版の image と同じ環境変数で").contains("snapshot からも戻さず").contains("他に実行中の task が無いこと");
        // 変更に使った版の image ではない
        SchemaSituation otherImage = SchemaSituation.verify(facts, MigrationMode.UPGRADE,
                new MigrationPlan("206", "207", List.of("207"), List.of(), List.of()));
        assertKeep(otherImage);
        assertThat(otherImage.fix()).contains("変更に使った版の image で verify").contains("snapshot からも戻さず");
        // 失敗の記録があれば、最後の版まであっても終わっていない
        assertThat(SchemaSituation.verify(new SchemaFacts(FULL, true, 208, 1, "206", UPGRADE, false), MigrationMode.UPGRADE, COMPLETE).fix())
                .contains("snapshot から DB を戻して");
        // 初回の作成も同じ（data が無いと証明できるので、終わっていなければ作り直す）
        SchemaFacts fresh = new SchemaFacts(FULL, true, 205, 0, "203", FRESH, true);
        MigrationPlan freshComplete = new MigrationPlan("203", "203", List.of(), List.of(), List.of());
        assertThat(SchemaSituation.verify(fresh, MigrationMode.FRESH, freshComplete).ok()).isTrue();
        assertThat(SchemaSituation.verify(fresh, MigrationMode.FRESH,
                new MigrationPlan("203", "203", List.of(), List.of("R__other.sql"), List.of())).recreateSchema()).isTrue();
    }

    /**
     * 初回の作成が、最後の繰返しの変更（初期管理者の password）の前か途中で切れた。一度も成功していなければ終わっていないので、確認を合格させろと
     * 言い続けずに（合格しない）、作り直しを案内する。
     */
    @Test
    void 最後の繰返しの変更が終わっていない初回の作成は作り直しを案内する() {
        SchemaFacts facts = new SchemaFacts(FULL, true, 204, 0, "203", FRESH, true);
        MigrationPlan admin = new MigrationPlan("203", "203", List.of(), List.of(AdminInitialPassword.SCRIPT), List.of());
        for (SchemaSituation situation : List.of(SchemaSituation.fresh(facts, admin), SchemaSituation.upgrade(facts, admin),
                SchemaSituation.verify(facts, MigrationMode.FRESH, admin))) {
            assertThat(situation.ok()).isFalse();
            assertThat(situation.recreateSchema()).isTrue();
        }
        // data が無いと証明できなければ、削除を言わない
        assertKeep(SchemaSituation.fresh(new SchemaFacts(FULL, true, 204, 0, "203", FRESH, false), admin));
        // 全て記録されていても、確認の内容が不合格なら（途中の印のまま）、作り直し
        MigrationPlan complete = new MigrationPlan("203", "203", List.of(), List.of(), List.of());
        assertThat(SchemaSituation.interrupted(facts, complete, "x").recreateSchema()).isTrue();
    }

    /** 更新の残り（繰返しの変更と確認）だけが終わっていない DB は、同じ版の image の時だけ続けてよい。 */
    @Test
    void 更新の残りだけが終わっていないDBは同じ版のimageの時だけ続けられる() {
        SchemaFacts facts = new SchemaFacts(FULL, true, 208, 0, "206", UPGRADE, false);
        assertThat(SchemaSituation.upgrade(facts, COMPLETE).ok()).isTrue();
        assertThat(SchemaSituation.upgrade(facts, new MigrationPlan("206", "206", List.of(), List.of("R__other.sql"), List.of())).ok()).isTrue();
        // 確認の内容が不合格なら、確認を合格させろと言い続けずに、続きを案内する
        assertThat(SchemaSituation.interrupted(facts, COMPLETE, "x").fix()).contains("--mode=upgrade --from-version=206");
        for (MigrationPlan other : new MigrationPlan[]{null, new MigrationPlan("206", "207", List.of("207"), List.of(), List.of()),
                new MigrationPlan("206", "206", List.of(), List.of(), List.of("内容が違う"))}) {
            assertThat(SchemaSituation.continuable(facts, other)).isFalse();
            assertThat(SchemaSituation.upgrade(facts, other).ok()).isFalse();
        }
        for (SchemaFacts other : List.of(new SchemaFacts(FULL, true, 208, 1, "206", UPGRADE, false), new SchemaFacts(FULL, true, 207, 0, "205", UPGRADE, false),
                new SchemaFacts(FULL, true, 208, 0, "206", UPGRADE.applied(), false),
                new SchemaFacts(FULL, true, 208, 0, "206", MigrationMark.begin(MigrationMode.FRESH, null, "206", ""), true),
                new SchemaFacts(FULL, true, 208, 0, "206", null, false))) {
            assertThat(SchemaSituation.continuable(other, COMPLETE)).isFalse();
        }
    }

    /** 初回の確認を、同じ版の image の更新（適用 0 件。弱い確認）で通り抜けさせない。新しい版の image で続けた時も、初回の範囲で確かめる。 */
    @Test
    void 初回の確認は更新では通り抜けられない() {
        MigrationPlan newer = new MigrationPlan("203", "204", List.of("204"), List.of(), List.of());
        MigrationPlan same = new MigrationPlan("203", "203", List.of(), List.of(), List.of());
        for (MigrationMark mark : List.of(FRESH.applied(), MigrationMark.begin(MigrationMode.UPGRADE, "202", "203", "").applied())) {
            SchemaFacts facts = new SchemaFacts(FULL, true, 205, 0, "203", mark, true);
            for (MigrationPlan none : new MigrationPlan[]{same, null}) {
                SchemaSituation refused = SchemaSituation.upgrade(facts, none);
                assertKeep(refused);
                assertThat(refused.fix()).contains("verify").contains("snapshot からも戻さず");
            }
            assertThat(SchemaSituation.upgrade(facts, newer).ok()).isTrue();
            assertThat(SchemaSituation.scope(facts, MigrationMode.UPGRADE))
                    .isEqualTo(mark.mode() == MigrationMode.FRESH ? MigrationMode.FRESH : MigrationMode.UPGRADE);
        }
        assertThat(SchemaSituation.scope(new SchemaFacts(FULL, true, 205, 0, "203", FRESH.applied(), false), MigrationMode.UPGRADE))
                .as("app を起動した後（業務の data がある）").isEqualTo(MigrationMode.UPGRADE);
        assertThat(SchemaSituation.scope(new SchemaFacts(FULL, true, 205, 0, "203", null, true), MigrationMode.UPGRADE)).isEqualTo(MigrationMode.UPGRADE);
        assertThat(SchemaSituation.scope(new SchemaFacts(NOTHING, false, 0, 0, null, null, true), MigrationMode.FRESH)).isEqualTo(MigrationMode.FRESH);
    }

    /** 変更の状態の判定が不合格なら、その案内を、内容の不合格から作る「途中で切れている」の案内で覆わない。 */
    @Test
    void 別の版のimageや確認の形の違いの案内は内容の不合格で覆われない() {
        MigrationPlan newer = new MigrationPlan("206", "207", List.of("207"), List.of(), List.of());
        List<MigratorEvidence.Check> content = List.of(new MigratorEvidence.Check("after", "schema の内容", "x", false, "", null));
        SchemaFacts upgrade = new SchemaFacts(FULL, true, 208, 0, "206", UPGRADE, false);
        SchemaFacts fresh = new SchemaFacts(FULL, true, 208, 0, "206", MigrationMark.begin(MigrationMode.FRESH, null, "206", ""), true);
        for (SchemaFacts facts : List.of(upgrade, fresh)) {
            MigrationMode right = facts == fresh ? MigrationMode.FRESH : MigrationMode.UPGRADE;
            MigrationMode wrong = facts == fresh ? MigrationMode.UPGRADE : MigrationMode.FRESH;
            // 別の版の image
            SchemaSituation otherImage = SchemaSituation.verify(facts, right, newer);
            assertThat(otherImage.fix()).contains("変更に使った版の image で verify");
            assertThat(DatabaseChecks.interruption(otherImage, content, facts, newer)).isNull();
            // 確認の形の違い
            SchemaSituation wrongMode = SchemaSituation.verify(facts, wrong, COMPLETE);
            assertThat(wrongMode.fix()).contains("--mode=" + right.word());
            assertThat(DatabaseChecks.interruption(wrongMode, content, facts, COMPLETE)).isNull();
            // 状態は合格で、内容だけが不合格: 途中で切れている
            SchemaSituation ok = SchemaSituation.verify(facts, right, COMPLETE);
            assertThat(ok.ok()).isTrue();
            SchemaSituation interrupted = DatabaseChecks.interruption(ok, content, facts, COMPLETE);
            assertThat(interrupted.recreateSchema()).isEqualTo(facts == fresh);
            assertThat(interrupted.fix()).contains(facts == fresh ? "schema を削除し" : "--mode=upgrade --from-version=206");
            // 接続先・権限・server の設定・状態だけの不合格では替えない（全て合格でも）
            List<MigratorEvidence.Check> environment = new ArrayList<>();
            for (String group : List.of("対象の DB", "DB の利用者", "DB の設定", "他の作業", "app の停止", "schema の状態")) {
                environment.add(new MigratorEvidence.Check("after", group, "x", false, "", null));
            }
            assertThat(DatabaseChecks.interruption(ok, environment, facts, COMPLETE)).isNull();
            assertThat(DatabaseChecks.interruption(ok, List.of(), facts, COMPLETE)).isNull();
        }
        // 適用が終わった印では替えない（確認を直して合格させる）
        SchemaFacts applied = new SchemaFacts(FULL, true, 208, 0, "206", UPGRADE.applied(), false);
        assertThat(DatabaseChecks.interruption(SchemaSituation.verify(applied, MigrationMode.UPGRADE, COMPLETE), content, applied, COMPLETE)).isNull();
    }

    /** 初回の確認が合格していない DB の更新の途中（印の形は初回のまま、更新の前の版がある）: data が無いように見えても、作り直さずに戻す。 */
    @Test
    void 初回の確認が合格していないDBの更新の途中は作り直さずsnapshotから戻す() {
        MigrationMark continued = MigrationMark.begin(MigrationMode.FRESH, "203", "206", "");
        for (SchemaFacts facts : List.of(new SchemaFacts(FULL, true, 205, 0, "204", continued, true), new SchemaFacts(FULL, true, 205, 1, "204", continued, true),
                new SchemaFacts(FULL, true, 208, 0, "206", continued, true))) {
            MigrationPlan incomplete = new MigrationPlan(facts.latest(), "206", List.of(), List.of("R__other.sql"), List.of());
            for (SchemaSituation situation : List.of(SchemaSituation.fresh(facts, incomplete), SchemaSituation.upgrade(facts, incomplete),
                    SchemaSituation.verify(facts, MigrationMode.FRESH, incomplete), SchemaSituation.interrupted(facts, incomplete, "x"))) {
                assertKeep(situation);
                assertThat(situation.fix()).contains("snapshot から DB を戻して");
            }
        }
        assertThat(SchemaSituation.interrupted(new SchemaFacts(FULL, true, 100, 0, "100", FRESH, true), null, "x").recreateSchema())
                .as("本当の初回の作成（更新の前の版が無い）").isTrue();
    }

    /** 保全の記録の DB を戻す案内は、どの命令でも「snapshot の後に記録が増えていないこと」を条件にする（増えた記録は、戻すと失われる）。 */
    @Test
    void 保全の記録のDBを戻す案内は記録が増えていないことを条件にする() {
        for (SchemaFacts facts : List.of(new SchemaFacts(FULL, true, 2, 1, "1", UPGRADE, false, DatabaseKind.JOURNAL),
                new SchemaFacts(FULL, true, 2, 1, "1", null, false, DatabaseKind.JOURNAL),
                new SchemaFacts(FULL, true, 1, 0, "1", UPGRADE, false, DatabaseKind.JOURNAL))) {
            for (SchemaSituation situation : List.of(SchemaSituation.fresh(facts, null), SchemaSituation.upgrade(facts, null),
                    SchemaSituation.verify(facts, MigrationMode.UPGRADE, null), SchemaSituation.interrupted(facts, null, "x"))) {
                assertKeep(situation);
                assertThat(situation.fix()).contains("保全の記録が増えていないこと").contains("増えている・確かめられない").contains("戻さずに")
                        .contains("app の全ての task が止まっていたこと").doesNotContain("作業の前に取った snapshot から DB を戻して");
            }
        }
        SchemaFacts application = new SchemaFacts(FULL, true, 2, 1, "1", UPGRADE, false);
        assertThat(SchemaSituation.interrupted(application, null, "x").fix()).isEqualTo(SchemaSituation.RESTORE);
    }

    /** 適用は全て終わり、事後の確認だけが合格していない。snapshot から戻すと、その後の業務の data を失うので、戻させない。 */
    @Test
    void 適用が終わった印では確認の合格を求めsnapshotから戻させず更新は続けられる() {
        for (MigrationMode mode : MigrationMode.values()) {
            SchemaFacts facts = new SchemaFacts(FULL, true, 206, 0, "204", new MigrationMark(mode, State.APPLIED, "203", "204", ""), false);
            SchemaSituation fresh = SchemaSituation.fresh(facts, COMPLETE);
            assertKeep(fresh);
            assertThat(fresh.fix()).contains("verify").contains("snapshot からも戻さず");

            // 確認の誤りを直すのに新しい変更が要る時に、進めなくならないようにする
            MigrationPlan next = new MigrationPlan("204", "205", List.of("205"), List.of(), List.of());
            SchemaSituation upgrade = SchemaSituation.upgrade(facts, next);
            assertThat(upgrade.ok()).isTrue();
            assertThat(upgrade.observed()).contains("事後の確認は合格していない");
            assertThat(SchemaSituation.upgrade(new SchemaFacts(FULL, true, 206, 1, "204", facts.mark(), false), next).ok())
                    .as("失敗の記録があれば続けない").isFalse();
            // 新しい版の image の確認は、まだ適用していないと言う
            SchemaSituation newer = SchemaSituation.verify(facts, MigrationMode.UPGRADE, new MigrationPlan("204", "205", List.of("205"), List.of(), List.of()));
            assertKeep(newer);
            assertThat(newer.fix()).contains("--mode=upgrade --from-version=204").contains("snapshot からも戻さず");
        }
    }

    /** 初回の作成の印は、app をまだ起動していなければ厳しい確認（fresh）だけで消す。起動した後は upgrade（fresh は業務の data で合格しない）。 */
    @Test
    void 確認の形は印の変更とappの起動の有無に合う時だけ受け付ける() {
        MigrationPlan plan = new MigrationPlan("203", "203", List.of(), List.of(), List.of());
        for (MigrationMark mark : List.of(FRESH.applied(), UPGRADE.applied())) {
            for (boolean unused : new boolean[]{true, false}) {
                MigrationMode expected = mark.mode() == MigrationMode.FRESH && unused ? MigrationMode.FRESH : MigrationMode.UPGRADE;
                SchemaFacts facts = new SchemaFacts(FULL, true, 205, 0, "203", mark, unused);
                for (MigrationMode mode : MigrationMode.values()) {
                    SchemaSituation situation = SchemaSituation.verify(facts, mode, plan);
                    assertThat(situation.ok()).as(mark.label() + " " + unused + " " + mode).isEqualTo(mode == expected);
                    if (mode != expected) {
                        assertKeep(situation);
                        assertThat(situation.fix()).contains("--mode=" + expected.word());
                    }
                }
            }
        }
        // 印が無ければ、形は問わない
        for (MigrationMode mode : MigrationMode.values()) {
            assertThat(SchemaSituation.verify(new SchemaFacts(FULL, true, 205, 0, "203", null, false), mode, plan).ok()).isTrue();
        }
    }

    /** 強制終了の後に、まず確認を実行した時: 始まっていない状態も言い分ける。 */
    @Test
    void 確認は変更が始まっていない状態も言い分ける() {
        SchemaSituation nothing = SchemaSituation.verify(new SchemaFacts(NOTHING, false, 0, 0, null, null, true), MigrationMode.FRESH, null);
        assertThat(nothing.ok()).isFalse();
        assertThat(nothing.recreateSchema()).isFalse();
        assertThat(nothing.fix()).contains("空です").contains("--mode=fresh");
        SchemaSituation pending = SchemaSituation.verify(new SchemaFacts(FULL, true, 205, 0, "203", null, false), MigrationMode.UPGRADE,
                new MigrationPlan("203", "206", List.of("204", "206"), List.of(), List.of()));
        assertKeep(pending);
        assertThat(pending.fix()).contains("途中で切れた跡は無い").contains("--from-version=203").contains("snapshot からも戻さず")
                .as("先に snapshot を取る").contains("app を全て止めて snapshot を取ってから");
        // 記録の照合が合わない時は、この案内を出さない（照合の不合格が別に出る）
        assertThat(SchemaSituation.verify(new SchemaFacts(FULL, true, 205, 0, "203", null, false), MigrationMode.UPGRADE,
                new MigrationPlan("203", "206", List.of("206"), List.of(), List.of("x"))).ok()).isTrue();
    }

    @Test
    void 印は書いた形のまま読め元のcommentを保ち読めない印は最も安全な側になる() {
        for (MigrationMode mode : MigrationMode.values()) {
            for (String original : List.of("", "運用の注記 'x' | y \\ z", "a|b|c|d|e")) {
                MigrationMark mark = MigrationMark.begin(mode, mode == MigrationMode.UPGRADE ? "74.3" : null, "204", original);
                assertThat(MigrationMark.parse(mark.text())).isEqualTo(mark);
                assertThat(MigrationMark.parse(mark.applied().text())).isEqualTo(mark.applied());
                assertThat(mark.applied().original()).isEqualTo(original);
                assertThat(mark.applied().to()).isEqualTo("204");
                assertThat(mark.applied().state()).isEqualTo(State.APPLIED);
                // app の起動の照合と DDL 凍結の callback が読む形（途中の印だけで止まる）
                assertThat(DatabaseChangeMark.applying(mark.text())).isTrue();
                assertThat(DatabaseChangeMark.applying(mark.applied().text())).isFalse();
            }
        }
        for (String none : new String[]{null, "", "運用の注記", "ses_migrator|fresh|APPLYING|||"}) {
            assertThat(MigrationMark.parse(none)).as("印が無い").isNull();
            assertThat(DatabaseChangeMark.applying(none)).isFalse();
        }
        for (String broken : List.of("SES_MIGRATOR|", "SES_MIGRATOR|fresh", "SES_MIGRATOR|other|APPLYING|1|2|", "SES_MIGRATOR|fresh|DONE|1|2|",
                "SES_MIGRATOR|fresh|APPLIED|1", "SES_MIGRATOR|other|APPLIED|1|2|")) {
            MigrationMark mark = MigrationMark.parse(broken);
            assertThat(mark.state()).as(broken).isEqualTo(State.APPLYING);
            assertThat(mark.mode()).as("削除を案内しない側").isEqualTo(MigrationMode.UPGRADE);
            assertThat(DatabaseChangeMark.applying(broken)).as("起動しない側").isTrue();
        }
    }

    /**
     * 初回の作成の途中（V1〜V185）では、初回の login の前を示す列がまだ無い。その時も、初期管理者が公開されている初期の password のままで、
     * app が動いていなければ、利用者の data は無い。
     */
    @Test
    void 利用者のdataが無いことは列の無い途中の版でも証明できる() throws Exception {
        for (boolean column : new boolean[]{false, true}) {
            String type = column ? ", password_change_required INT" : "";
            assertThat(noData(null, null)).as("利用者の表がまだ無い").isTrue();
            assertThat(noData("CREATE TABLE sys_user (username VARCHAR(50), password VARCHAR(100)" + type + ")", null)).isTrue();
            assertThat(noData("CREATE TABLE sys_user (username VARCHAR(50), password VARCHAR(100)" + type + ")",
                    "INSERT INTO sys_user (username, password) VALUES ('admin', 'admin123')")).as("列 " + column).isTrue();
            assertThat(noData("CREATE TABLE sys_user (username VARCHAR(50), password VARCHAR(100)" + type + ")",
                    "INSERT INTO sys_user (username, password) VALUES ('admin', '$2a$10$x')")).as("初期管理者が変わった・列 " + column)
                    .isEqualTo(false);
            assertThat(noData("CREATE TABLE sys_user (username VARCHAR(50), password VARCHAR(100)" + type + ")",
                    "INSERT INTO sys_user (username, password) VALUES ('admin', 'admin123'), ('user1', 'x')")).as("他の利用者").isFalse();
            assertThat(noData("CREATE TABLE sys_backup_quiesce_instance (instance_id INT)",
                    "INSERT INTO sys_backup_quiesce_instance VALUES (1)")).as("app が動いた").isFalse();
        }
        assertThat(noData("CREATE TABLE sys_user (username VARCHAR(50), password VARCHAR(100), password_change_required INT)",
                "INSERT INTO sys_user VALUES ('admin', '$2a$10$x', 1)")).as("初回の login の前").isTrue();
        assertThat(noData("CREATE TABLE sys_user (username VARCHAR(50), password VARCHAR(100), password_change_required INT)",
                "INSERT INTO sys_user VALUES ('admin', '$2a$10$x', 0)")).as("初回の login の後").isFalse();
        assertThat(noData("CREATE TABLE sys_user (other INT)", "INSERT INTO sys_user VALUES (1)")).as("読めなければ証明できない").isFalse();
    }

    private static boolean noData(String create, String insert) throws Exception {
        String name = "facts_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection connection = DriverManager.getConnection("jdbc:h2:mem:" + name + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;"
                + "CASE_INSENSITIVE_IDENTIFIERS=TRUE;INIT=CREATE SCHEMA IF NOT EXISTS " + name + "\\;SET SCHEMA " + name);
             Statement statement = connection.createStatement()) {
            if (create != null) {
                statement.execute(create);
            }
            if (insert != null) {
                statement.execute(insert);
            }
            return SchemaFacts.noData(connection, DatabaseKind.APPLICATION);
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
        MigratorEvidence evidence = new MigratorEvidence(Clock.systemUTC(), new MigratorBuild(true, null, null, null), null, lines::add);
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
