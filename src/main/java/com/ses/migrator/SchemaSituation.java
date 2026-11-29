package com.ses.migrator;

/**
 * schema の状態から、企業の IT に何と言うかを決める（DB に触れない）。
 *
 * <p>「削除」「作り直す」は、失敗した初回の作成で、利用者の data が無いと証明できる時だけ言う。確かめられない時は、削除せず・再実行せず、
 * snapshot から戻すか製品の提供元へ送る側に倒す（動いている業務の DB を消させないため）。</p>
 *
 * @param ok             変更を始めてよいか・合格か
 * @param observed       実測
 * @param fix            直し方（証拠の項目に出す）
 * @param recreateSchema 空で作り直してよいか
 * @param rerunAsIs      作り直しも復元もせずに、理由を直した後で同じ命令を実行してよいか
 */
record SchemaSituation(boolean ok, String observed, String fix, boolean recreateSchema, boolean rerunAsIs) {

    private static final String NO_OTHER_TASK = "他に実行中の task が無いことを確かめてください。";
    private static final String RECREATE_STEPS = "schema を削除し、同じ文字集合と照合順序で空で作り直してから、--mode=fresh を実行してください";

    static final String RECREATE = "前の初回の作成が終わっていません。" + NO_OTHER_TASK + "利用者の data はまだ無いので、" + RECREATE_STEPS;
    static final String RECREATE_EMPTY = "初回の作成が、変更を始める前に終わった跡（空の適用の記録の表）だけがあります。" + NO_OTHER_TASK
            + "利用者の data は無いので、" + RECREATE_STEPS;
    static final String RESTORE = "前の更新が終わっていません（途中で切れた可能性があります）。この schema を削除せず、同じ命令も他の版からの更新も"
            + "実行せず、作業の前に取った snapshot から DB を戻してください";
    static final String VERIFY_FIRST = "DB の変更は終わっていますが、事後の確認がまだ合格していません。この schema を削除せず、snapshot からも戻さず、"
            + "変更に使った版の image で verify（保全の記録の DB は journal verify）を合格させてください。--mode は、初回の作成の後で app をまだ起動して"
            + "いなければ fresh、それ以外は upgrade です";
    static final String UNKNOWN = "初回の作成が終わっていませんが、利用者の data が無いことを確かめられません。この schema を削除せず、"
            + "証拠の行を製品の提供元へ送ってください";

    /** {@code fresh}: 初回の作成を始めてよいか。 */
    static SchemaSituation fresh(SchemaFacts facts) {
        String observed = facts.objects().describe() + (facts.historyTable() ? "、適用の記録 成功 " + facts.applied() + " 件・失敗 "
                + facts.failed() + " 件" + (facts.latest() == null ? "" : "・最新の版 " + facts.latest()) : "")
                + (facts.mark() == null ? "" : "、作業の印 " + facts.mark().label());
        if (facts.objects().total() == 0) {
            return new SchemaSituation(true, observed, null, false, true);
        }
        SchemaSituation unfinished = unfinished(facts);
        if (!unfinished.ok()) {
            return new SchemaSituation(false, observed, unfinished.fix(), unfinished.recreateSchema(), false);
        }
        if (facts.onlyEmptyHistory()) {
            return new SchemaSituation(false, observed, RECREATE_EMPTY, true, false);
        }
        if (facts.historyTable() && facts.applied() > 0) {
            return new SchemaSituation(false, observed, "この schema は作成済みです。削除しないでください（業務の data があります）。"
                    + "新しい版にする時は --mode=upgrade --from-version=" + facts.latest() + " を使います。接続先の誤りでないことも確かめてください",
                    false, false);
        }
        return new SchemaSituation(false, observed, "この schema には、この製品の適用の記録に無い物があります。削除しないでください。"
                + "接続先（host・schema）の誤りでないことを確かめ、初回の作成には空の schema を指定してください", false, false);
    }

    /**
     * {@code upgrade}: 更新を始めてよいか。前の変更の適用が全て終わっていて、確認だけが合格していない DB からは始めてよい（壊れない。この更新の
     * 後の確認が全体を確かめる。確認の誤りを直すのに新しい変更が要る時に、進めなくならないようにする）。
     */
    static SchemaSituation upgrade(SchemaFacts facts) {
        if (facts.mark() != null && facts.mark().state() == MigrationMark.State.APPLIED && facts.failed() == 0) {
            return new SchemaSituation(true, "適用は終わっている（前の変更の事後の確認は合格していない。この更新の後に全体を確かめる）", null, false, true);
        }
        return unfinished(facts);
    }

    /**
     * 事後の確認: 変更が途中で終わっておらず、この製品の版まで適用されているか。強制終了の後に、まず状態を知るための命令でもあるので、
     * 次にすることを状態ごとに言う。
     *
     * @param plan 記録と製品の JAR の照合（適用の記録の表が無ければ {@code null}）
     */
    static SchemaSituation verify(SchemaFacts facts, MigrationMode mode, MigrationPlan plan) {
        MigrationMark mark = facts.mark();
        if (facts.objects().total() == 0) {
            return keep("何も無い", "この schema は空です。DB の変更は始まっていません。接続先の誤りでないことを確かめ、初回の作成は --mode=fresh で実行してください");
        }
        if (facts.onlyEmptyHistory()) {
            return new SchemaSituation(false, "空の適用の記録の表だけがある", RECREATE_EMPTY, true, false);
        }
        SchemaSituation unfinished = unfinished(facts);
        if (!unfinished.ok()) {
            if (!VERIFY_FIRST.equals(unfinished.fix())) {
                return unfinished;
            }
            if (mark.state() == MigrationMark.State.APPLYING && (plan == null || !plan.complete())) {
                // 版のある変更は最後まで記録されているが、繰返しの変更まで終わったと言えない（または、変更に使った版の image でない）
                return plan != null && !mark.to().equals(plan.latest()) ? unfinished : interrupted(facts, unfinished.observed());
            }
            SchemaSituation wrongMode = mode(facts, mode, unfinished.observed());
            if (wrongMode != null) {
                return wrongMode;
            }
        }
        if (plan != null && plan.problems().isEmpty() && !plan.pending().isEmpty()) {
            return keep("未適用 " + plan.pending().size() + " 件（途中で切れた跡は無い）", "この版の変更がまだ適用されていません。途中で切れた跡は無いので、この schema を"
                    + "削除せず、snapshot からも戻さず、--mode=upgrade --from-version=" + plan.current() + " の更新を実行してください");
        }
        return new SchemaSituation(true, mark == null ? "終わっている" : "作業の印 " + mark.label() + "（適用は終わっている）", null, false, true);
    }

    /** 確認の形が、印の変更と app の起動の有無に合うか（合えば {@code null}）。弱い確認で初回の作成の印を消さない。 */
    private static SchemaSituation mode(SchemaFacts facts, MigrationMode mode, String observed) {
        MigrationMode expected = facts.mark().mode() == MigrationMode.FRESH && facts.provenNoData() ? MigrationMode.FRESH : MigrationMode.UPGRADE;
        if (mode == expected) {
            return null;
        }
        return keep(observed, "この DB の確認は、この schema を削除せず、--mode=" + expected.word() + " で実行してください（初回の作成の後で app をまだ起動して"
                + "いない時だけ fresh）");
    }

    private static SchemaSituation keep(String observed, String fix) {
        return new SchemaSituation(false, observed, fix, false, false);
    }

    /** 前の変更（初回の作成・更新）が終わっているか。 */
    static SchemaSituation unfinished(SchemaFacts facts) {
        MigrationMark mark = facts.mark();
        if (mark == null && facts.failed() == 0) {
            return new SchemaSituation(true, "終わっている", null, false, true);
        }
        String observed = (mark == null ? "" : "作業の印 " + mark.label()) + (mark != null && facts.failed() > 0 ? "、" : "")
                + (facts.failed() > 0 ? "失敗の記録 " + facts.failed() + " 件" : "");
        if (mark != null && facts.failed() == 0 && (mark.state() == MigrationMark.State.APPLIED || facts.reachedTarget())) {
            return keep(observed, VERIFY_FIRST);
        }
        return interrupted(facts, observed);
    }

    /** 途中で終わっている。作り直しは、初回の作成の印があり、利用者の data が無いと証明できる時だけ。 */
    private static SchemaSituation interrupted(SchemaFacts facts, String observed) {
        MigrationMark mark = facts.mark();
        // 印が無く失敗の記録だけがあるのは、印を書かない他の道具の跡（別の製品の schema の取違えを含む）。作り直しを案内しない
        if (mark == null || mark.mode() == MigrationMode.UPGRADE) {
            return keep(observed, RESTORE);
        }
        return facts.provenNoData() ? new SchemaSituation(false, observed, RECREATE, true, false) : keep(observed, UNKNOWN);
    }
}
