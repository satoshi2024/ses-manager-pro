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
     * @param before 検査の時の適用の記録
     * @param from   更新の前の版（初回の作成では {@code null}）
     */
    static MigrationGate gate(JdbcTarget target, String user, String password, DatabaseKind kind, MigrationMode mode, String from,
                              MigrationRun.History before, MigratorShutdown shutdown, Extra extra) {
        String table = kind.historyTable();
        String[] original = new String[1];
        return new MigrationGate(shutdown,
                connection -> {
                    recheck(target, user, password, kind, mode, before, extra);
                    original[0] = MigrationMark.read(connection, table);
                    if (MigrationMark.parse(original[0]) != null) {
                        throw changedMeanwhile();
                    }
                },
                connection -> MigrationMark.write(connection, table, MigrationMark.begin(mode, from, original[0]).text()),
                connection -> {
                    MigrationMark mark = MigrationMark.parse(MigrationMark.read(connection, table));
                    if (mark == null) {
                        throw new SQLException("mark disappeared", "HY000");
                    }
                    MigrationMark.write(connection, table, mark.applied().text());
                });
    }

    /** 検査から lock までの間に、別の作業が DB を変えていないか（別の読取り専用の接続で読み直す）。 */
    private static void recheck(JdbcTarget target, String user, String password, DatabaseKind kind, MigrationMode mode,
                                MigrationRun.History before, Extra extra) throws MigratorException, SQLException {
        Connection connection = null;
        try {
            connection = MigratorConnections.openReadOnly(target, user, password);
            SchemaFacts facts = SchemaFacts.read(connection, kind);
            MigrationRun.History now = MigrationRun.History.read(connection, kind.historyTable());
            if (!unchanged(mode, before, now, facts)) {
                throw changedMeanwhile();
            }
            extra.check(connection);
        } finally {
            MigratorConnections.closeQuietly(connection);
        }
    }

    /** 検査の時と同じ状態か（初回の作成では、Flyway が今作った空の適用の記録の表だけが在る）。 */
    static boolean unchanged(MigrationMode mode, MigrationRun.History before, MigrationRun.History now, SchemaFacts facts) {
        if (facts.mark() != null || !now.sameRows(before) || !Objects.equals(now.latest(), before.latest())) {
            return false;
        }
        return mode == MigrationMode.UPGRADE || facts.objects().total() == 1 && facts.historyTable();
    }

    private static MigratorException changedMeanwhile() {
        return new MigratorException(MigratorExit.TARGET_MISMATCH,
                "検査の後、変更を始める前に、別の作業が DB を変えました。この実行では何も変えていません");
    }
}
