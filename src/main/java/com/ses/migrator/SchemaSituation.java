package com.ses.migrator;

/**
 * schema の状態から、企業の IT に何と言うかを決める（DB に触れない）。
 *
 * <p>「削除」「作り直す」は、失敗した初回の作成で、利用者の data が無いと証明できる時だけ言う。確かめられない時は、削除せず・再実行せず、
 * snapshot から戻すか製品の提供元へ送る側に倒す（動いている業務の DB を消させないため）。</p>
 *
 * @param ok             変更を始めてよいか
 * @param observed       実測
 * @param fix            直し方（証拠の項目に出す）
 * @param recreateSchema 空で作り直してよいか
 * @param rerunAsIs      作り直しも復元もせずに、理由を直した後で同じ命令を実行してよいか
 */
record SchemaSituation(boolean ok, String observed, String fix, boolean recreateSchema, boolean rerunAsIs) {

    static final String RECREATE = "前の初回の作成が終わっていません。他に実行中の task が無いことを確かめてください。利用者の data はまだ無いので、schema を削除し、同じ文字集合と照合順序で空で"
            + "作り直してから、--mode=fresh を実行してください";
    static final String RESTORE = "前の更新が終わっていません（途中で切れた可能性があります）。この schema を削除せず、同じ命令も他の版からの更新も"
            + "実行せず、作業の前に取った snapshot から DB を戻してください";
    static final String VERIFY_FIRST = "DB の変更は終わっていますが、事後の確認がまだ合格していません。この schema を削除せず、snapshot からも戻さず、"
            + "変更に使った版の image で verify（保全の記録の DB は journal verify）を合格させてください";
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
        if (facts.historyTable() && facts.applied() == 0 && facts.failed() == 0 && facts.provenNoData()) {
            return new SchemaSituation(false, observed, "前の初回の作成が、変更を始める前に終わった跡（空の適用の記録の表）だけがあります。"
                    + "他に実行中の task が無いことを確かめてください。利用者の data は無いので、schema を削除し、同じ文字集合と照合順序で空で作り直してから、--mode=fresh を実行してください", true, false);
        }
        if (facts.historyTable() && facts.applied() > 0) {
            return new SchemaSituation(false, observed, "この schema は作成済みです。削除しないでください（業務の data があります）。"
                    + "新しい版にする時は --mode=upgrade --from-version=" + facts.latest() + " を使います。接続先の誤りでないことも確かめてください",
                    false, false);
        }
        return new SchemaSituation(false, observed, "この schema には、この製品の適用の記録に無い物があります。削除しないでください。"
                + "接続先（host・schema）の誤りでないことを確かめ、初回の作成には空の schema を指定してください", false, false);
    }

    /** 前の変更（初回の作成・更新）が終わっているか。終わっていなければ、更新も事後の確認の合格も認めない。 */
    static SchemaSituation unfinished(SchemaFacts facts) {
        MigrationMark mark = facts.mark();
        if (mark == null && facts.failed() == 0) {
            return new SchemaSituation(true, "終わっている", null, false, true);
        }
        String observed = mark == null ? "失敗の記録 " + facts.failed() + " 件" : "作業の印 " + mark.label();
        if (mark != null && mark.state() == MigrationMark.State.APPLIED && facts.failed() == 0) {
            return new SchemaSituation(false, observed, VERIFY_FIRST, false, false);
        }
        if (mark != null && mark.mode() == MigrationMode.UPGRADE) {
            return new SchemaSituation(false, observed, RESTORE, false, false);
        }
        if (facts.provenNoData()) {
            return new SchemaSituation(false, observed, RECREATE, true, false);
        }
        // 印が無く失敗の記録だけがある（印を書かない道具の更新の失敗）か、初回の作成の印があるのに data が無いと確かめられない
        return new SchemaSituation(false, observed, mark == null ? RESTORE : UNKNOWN, false, false);
    }
}
