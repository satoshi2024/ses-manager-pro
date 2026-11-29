package com.ses.migrator;

import java.sql.Connection;
import java.sql.SQLException;

/**
 * 変更の間、専用の接続で持つ名前付き lock（保全の記録の DB。業務の DB では既存の callback が DDL の lock を持つ）。
 * process が落ちた・接続が切れた時は MySQL が返す。
 */
final class MigratorLock implements AutoCloseable {

    private final Connection connection;
    private final String name;
    private final long connectionId;

    private MigratorLock(Connection connection, String name, long connectionId) {
        this.connection = connection;
        this.name = name;
        this.connectionId = connectionId;
    }

    /** lock を持つ接続の番号。 */
    long connectionId() {
        return connectionId;
    }

    /** 待たずに取る。取れなければ {@link MigratorExit#LOCKED}。 */
    static MigratorLock acquire(JdbcTarget target, String user, String password, String name) throws MigratorException {
        Connection connection = MigratorConnections.openForMark(target, user, password);
        try {
            if (MigratorConnections.count(connection, "SELECT GET_LOCK('" + name + "', 0)") == 1) {
                return new MigratorLock(connection, name, MigratorConnections.count(connection, "SELECT CONNECTION_ID()"));
            }
        } catch (SQLException | RuntimeException failure) {
            MigratorConnections.closeQuietly(connection);
            throw new MigratorException(MigratorExit.CONNECTION_FAILED,
                    "DB の変更の lock を確かめられません（" + SafeFailure.describe(failure) + "）。何も変えていません");
        }
        MigratorConnections.closeQuietly(connection);
        throw new MigratorException(MigratorExit.LOCKED,
                "別の DB の変更の作業が動いています。終わってから、その結果を確かめてください。この実行では何も変えていません");
    }

    @Override
    public void close() {
        try {
            MigratorConnections.scalar(connection, "SELECT RELEASE_LOCK('" + name + "')");
        } catch (SQLException | RuntimeException ignored) {
            // 接続を閉じれば MySQL が返す
        } finally {
            MigratorConnections.closeQuietly(connection);
        }
    }
}
