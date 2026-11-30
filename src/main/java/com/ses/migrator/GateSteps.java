package com.ses.migrator;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;

/** {@link MigrationGate} の DB に触れる処理（業務の DB と保全の記録の DB で同じ）。 */
final class GateSteps {

    /** lock を取った後に読み直す、種類ごとの条件。 */
    interface Extra {
        void check(Connection readOnly) throws MigratorException, SQLException;
    }

    private GateSteps() {
    }

    /**
     * @param mode       命令の形
     * @param scope      事後の確認の範囲（印の形。初回の確認が合格していない DB の更新では {@code fresh} のまま）
     * @param before     検査の時の適用の記録
     * @param markBefore 検査の時の印（確認だけが残った DB の更新と、残りの続きでは、前の変更の印。無ければ {@code null}）
     * @param from       更新の前の版（初回の作成では {@code null}）
     * @param to         この変更で最後に適用する版
     */
    static MigrationGate gate(JdbcTarget target, String user, String password, DatabaseKind kind, MigrationMode mode, MigrationMode scope,
                              String from, String to, MigrationRun.History before, MigrationMark markBefore, MigratorShutdown shutdown, Extra extra) {
        String table = kind.historyTable();
        String[] original = new String[1];
        String origin = origin(markBefore, from);
        return new MigrationGate(shutdown,
                connection -> lockHolder(connection, kind),
                connection -> {
                    recheck(target, user, password, kind, mode, scope, before, markBefore, extra);
                    // 印を書く接続でも読む（元の comment を保つため。印が無ければ今の comment、確認だけが残った印なら印の中の元の comment）
                    String comment = MigrationMark.read(connection, table);
                    if (!Objects.equals(MigrationMark.parse(comment), markBefore)) {
                        throw changedMeanwhile();
                    }
                    original[0] = markBefore == null ? comment : markBefore.original();
                },
                connection -> MigrationMark.write(connection, table, MigrationMark.begin(scope, origin, to, original[0]).text(), shutdown::stopping),
                connection -> {
                    MigrationMark mark = MigrationMark.parse(MigrationMark.read(connection, table));
                    if (mark == null) {
                        throw new SQLException("mark disappeared", "HY000");
                    }
                    MigrationMark.write(connection, table, mark.applied().text(), () -> false);
                });
    }

    /** DB の変更の lock を持つ接続の番号（誰も持っていなければ {@code null}）。 */
    static Long lockHolder(Connection connection, DatabaseKind kind) throws SQLException {
        String holder = MigratorConnections.scalar(connection, "SELECT IS_USED_LOCK('" + kind.lockName() + "')");
        return holder == null ? null : Long.valueOf(holder);
    }

    /** 印に残す、更新の前の版。残りの続きでは前の印のまま（後から、どの版からの更新だったかが分かるように）。 */
    static String origin(MigrationMark markBefore, String from) {
        return markBefore != null && markBefore.state() == MigrationMark.State.APPLYING ? markBefore.from() : from;
    }

    /** 検査から lock までの間に、別の作業が DB を変えていないか（別の読取り専用の接続で読み直す）。 */
    private static void recheck(JdbcTarget target, String user, String password, DatabaseKind kind, MigrationMode mode, MigrationMode scope,
                                MigrationRun.History before, MigrationMark markBefore, Extra extra) throws MigratorException, SQLException {
        Connection connection = null;
        try {
            connection = MigratorConnections.openReadOnly(target, user, password);
            SchemaFacts facts = SchemaFacts.read(connection, kind);
            MigrationRun.History now = MigrationRun.History.read(connection, kind.historyTable());
            if (!unchanged(mode, scope, before, markBefore, now, facts)) {
                throw changedMeanwhile();
            }
            extra.check(connection);
        } finally {
            MigratorConnections.closeQuietly(connection);
        }
    }

    /**
     * 検査の時と同じ状態か（初回の作成では、Flyway が今作った空の適用の記録の表だけが在る。初回の確認が合格していない DB の更新では、利用者の data が
     * 無いことも読み直す。検査から lock までの間に app が起動して止まったことは、印と記録では分からない）。
     */
    static boolean unchanged(MigrationMode mode, MigrationMode scope, MigrationRun.History before, MigrationMark markBefore,
                             MigrationRun.History now, SchemaFacts facts) {
        if (!Objects.equals(facts.mark(), markBefore) || !now.sameRows(before) || !Objects.equals(now.latest(), before.latest())) {
            return false;
        }
        if (mode == MigrationMode.FRESH) {
            return facts.onlyEmptyHistory();
        }
        return scope != MigrationMode.FRESH || facts.provenNoData();
    }

    private static MigratorException changedMeanwhile() {
        return new MigratorException(MigratorExit.TARGET_MISMATCH,
                "検査の後、変更を始める前に、別の作業が DB を変えました。この実行では何も変えていません");
    }
}
