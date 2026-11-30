package com.ses.migrator;

/**
 * schema の状態から、企業の IT に何と言うかを決める（DB に触れない）。
 *
 * <p>「削除」「作り直す」は、失敗した初回の作成で、利用者の data が無いと証明できる時だけ言う。確かめられない時は、削除せず・再実行せず、
 * snapshot から戻すか製品の提供元へ送る側に倒す（動いている業務の DB を消させないため）。</p>
 *
 * <p>更新の版のある変更が最後まで記録された後（残りは繰返しの変更と確認だけ）に切れた時だけは、同じ版の image で続けさせる。記録の行がある変更は
 * 完了しており（変更の実行と記録は同じ接続の同じ transaction）、繰返しの変更は3件とも、途中からでもやり直せる: 作業用の procedure は
 * {@code DROP PROCEDURE IF EXISTS} で始まり、DDL は information_schema で有無を確かめ、INSERT は {@code NOT EXISTS}、UPDATE は初期の状態の時だけ、
 * 見本の data の削除は DML だけで、成功の記録があれば何もしない。戻すより続ける方が、後の手順（uploads の復元等）の誤りが入らず安全である。</p>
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
    static final String RESTORE = "前の更新が終わっていません（途中で切れた可能性があります）。" + NO_OTHER_TASK + "この schema を削除せず、同じ命令も他の版からの"
            + "更新も実行せず、作業の前に取った snapshot から DB を戻してください";
    /** 保全の記録の DB の正本は、snapshot の後に増えていれば戻せない。 */
    static final String JOURNAL_RESTORE = "前の更新が終わっていません（途中で切れた可能性があります）。" + NO_OTHER_TASK + "この schema を削除せず、同じ命令も他の版から"
            + "の更新も実行しないでください。snapshot から戻す前に、app の全ての task が止まっていたことと、作業の前の snapshot の後に保全の記録が増えていないこと"
            + "（作業の証拠の schema.journalBefore と schema.journalAfter が同じ）を確かめてください。増えている・確かめられない（証拠が無い・空）時は戻さずに、"
            + "証拠の行を製品の提供元へ送ってください";
    static final String VERIFY_FIRST = "DB の変更は終わっていますが、事後の確認がまだ合格していません。この schema を削除せず、snapshot からも戻さず、"
            + "変更に使った版の image で verify（保全の記録の DB は journal verify）を合格させてください。--mode は、初回の作成の後で app をまだ起動して"
            + "いなければ fresh、それ以外は upgrade です";
    static final String UNKNOWN = "初回の作成が終わっていませんが、利用者の data が無いことを確かめられません。この schema を削除せず、"
            + "証拠の行を製品の提供元へ送ってください";
    /** 更新の残り（繰返しの変更と確認）を、同じ版の image で続ける。 */
    static final String CONTINUE = "前の更新の、版のある変更は全て適用済みで、残り（繰返しの変更と確認）が終わっていません。" + NO_OTHER_TASK
            + "この schema を削除せず、snapshot からも戻さず、変更に使った版の image と同じ環境変数で、--mode=upgrade --from-version=";
    private static final String CONTINUE_STEPS = " の更新をもう一度実行してください（残りだけを続けます。残りの変更は、途中からでもやり直せます）";

    /** {@code fresh}: 初回の作成を始めてよいか。 */
    static SchemaSituation fresh(SchemaFacts facts, MigrationPlan plan) {
        String observed = facts.objects().describe() + (facts.historyTable() ? "、適用の記録 成功 " + facts.applied() + " 件・失敗 "
                + facts.failed() + " 件" + (facts.latest() == null ? "" : "・最新の版 " + facts.latest()) : "")
                + (facts.mark() == null ? "" : "、作業の印 " + facts.mark().label());
        if (facts.objects().total() == 0) {
            return new SchemaSituation(true, observed, null, false, true);
        }
        SchemaSituation unfinished = unfinished(facts, plan);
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
     * {@code upgrade}: 更新を始めてよいか。
     * <ul>
     *   <li>適用が全て終わり、確認だけが合格していない DB からは、<b>未適用の変更を持つ新しい版の image の時だけ</b>始めてよい（確認の誤りを直すのに
     *       新しい変更が要る時に、進めなくならないようにする）。同じ版の image では、確認を先に合格させる（更新の確認で、初回の確認を
     *       通り抜けさせない）。</li>
     *   <li>版のある変更が最後まで記録された更新の途中からは、同じ版の image の時だけ続けてよい。</li>
     * </ul>
     */
    static SchemaSituation upgrade(SchemaFacts facts, MigrationPlan plan) {
        MigrationMark mark = facts.mark();
        if (mark != null && mark.state() == MigrationMark.State.APPLIED && facts.failed() == 0) {
            return plan == null || plan.pending().isEmpty() ? keep("作業の印 " + mark.label(), VERIFY_FIRST)
                    : new SchemaSituation(true, "適用は終わっている（前の変更の事後の確認は合格していない。この更新の後に全体を確かめる）", null, false, true);
        }
        if (continuable(facts, plan)) {
            return new SchemaSituation(true, "前の更新の版のある変更は全て適用済み（残りの繰返しの変更と確認を続ける）", null, false, true);
        }
        return unfinished(facts, plan);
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
        SchemaSituation unfinished = unfinished(facts, plan);
        if (!unfinished.ok()) {
            if (!VERIFY_FIRST.equals(unfinished.fix())
                    || mark.state() == MigrationMark.State.APPLYING && (plan == null || !plan.complete())) {
                return unfinished;
            }
            SchemaSituation wrongMode = mode(facts, mode, unfinished.observed());
            if (wrongMode != null) {
                return wrongMode;
            }
        }
        if (plan != null && plan.problems().isEmpty() && !plan.pending().isEmpty()) {
            return keep("未適用 " + plan.pending().size() + " 件（途中で切れた跡は無い）", "この版の変更がまだ適用されていません。途中で切れた跡は無いので、この schema を"
                    + "削除せず、snapshot からも戻さず、手順書の「更新」のとおりに、app を全て止めて snapshot を取ってから、--mode=upgrade --from-version="
                    + plan.current() + " の更新を実行してください");
        }
        return new SchemaSituation(true, mark == null ? "終わっている" : "作業の印 " + mark.label() + "（適用は終わっている）", null, false, true);
    }

    /** 確認の形が、印の変更と app の起動の有無に合うか（合えば {@code null}）。弱い確認で初回の作成の印を消さない。 */
    private static SchemaSituation mode(SchemaFacts facts, MigrationMode mode, String observed) {
        MigrationMode expected = scope(facts, MigrationMode.UPGRADE);
        if (mode == expected) {
            return null;
        }
        return keep(observed, "この DB の確認は、この schema を削除せず、--mode=" + expected.word() + " で実行してください（初回の作成の後で app をまだ起動して"
                + "いない時だけ fresh）");
    }

    /**
     * 事後の確認の範囲。初回の作成の確認がまだ合格しておらず、app も動いていない DB では、新しい版の image で更新を続けた時も、初回の確認
     * （{@code fresh}）を全て行う。
     */
    static MigrationMode scope(SchemaFacts facts, MigrationMode mode) {
        return mode == MigrationMode.FRESH || facts.mark() != null && facts.mark().mode() == MigrationMode.FRESH && facts.provenNoData()
                ? MigrationMode.FRESH : MigrationMode.UPGRADE;
    }

    private static SchemaSituation keep(String observed, String fix) {
        return new SchemaSituation(false, observed, fix, false, false);
    }

    /** 前の変更（初回の作成・更新）が終わっているか。 */
    static SchemaSituation unfinished(SchemaFacts facts, MigrationPlan plan) {
        MigrationMark mark = facts.mark();
        if (mark == null && facts.failed() == 0) {
            return new SchemaSituation(true, "終わっている", null, false, true);
        }
        String observed = (mark == null ? "" : "作業の印 " + mark.label()) + (mark != null && facts.failed() > 0 ? "、" : "")
                + (facts.failed() > 0 ? "失敗の記録 " + facts.failed() + " 件" : "");
        if (mark != null && facts.failed() == 0 && (mark.state() == MigrationMark.State.APPLIED || facts.reachedTarget())) {
            // 版のある変更は最後まで記録されている。変更に使った版の image で、繰返しの変更が終わっていないと分かれば、途中
            boolean incomplete = mark.state() == MigrationMark.State.APPLYING && plan != null && mark.to().equals(plan.latest()) && !plan.complete();
            return incomplete ? interrupted(facts, plan, observed) : keep(observed, VERIFY_FIRST);
        }
        return interrupted(facts, plan, observed);
    }

    /**
     * 途中で終わっている。作り直しは、<b>本当の初回の作成</b>の印（更新の前の版が無い）があり、利用者の data が無いと証明できる時だけ。初回の確認が
     * 合格していない DB の更新（印の形は初回のままだが、更新の前の版がある）は戻す: その DB は長く置かれ得て、証明は表の全てを見ないが、更新の前の
     * snapshot は必ずある。更新は、残りが繰返しの変更と確認だけで、変更に使った版の image の時だけ続けさせ、それ以外は戻す。
     */
    static SchemaSituation interrupted(SchemaFacts facts, MigrationPlan plan, String observed) {
        MigrationMark mark = facts.mark();
        // 印が無く失敗の記録だけがあるのは、印を書かない他の道具の跡（別の製品の schema の取違えを含む）。作り直しを案内しない
        if (mark == null || mark.mode() == MigrationMode.UPGRADE || !mark.from().isEmpty()) {
            return keep(observed, continuable(facts, plan) ? continuation(mark)
                    : facts.kind() == DatabaseKind.JOURNAL ? JOURNAL_RESTORE : RESTORE);
        }
        return facts.provenNoData() ? new SchemaSituation(false, observed, RECREATE, true, false) : keep(observed, UNKNOWN);
    }

    /** 更新の残りを、同じ版の image で続ける案内。 */
    static String continuation(MigrationMark mark) {
        return CONTINUE + mark.to() + CONTINUE_STEPS;
    }

    /** 更新の途中の印で、版のある変更が最後まで記録され、変更に使った版の image（内容も一致）で、残りが繰返しの変更と確認だけ。 */
    static boolean continuable(SchemaFacts facts, MigrationPlan plan) {
        MigrationMark mark = facts.mark();
        return mark != null && mark.mode() == MigrationMode.UPGRADE && mark.state() == MigrationMark.State.APPLYING && facts.reachedTarget()
                && plan != null && plan.problems().isEmpty() && plan.pending().isEmpty() && mark.to().equals(plan.latest());
    }
}
