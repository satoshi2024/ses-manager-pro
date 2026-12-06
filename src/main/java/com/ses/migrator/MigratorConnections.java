package com.ses.migrator;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/**
 * 検査と確認に使う接続。読取り専用で開く（{@code setReadOnly(true)} は server の session を読取り専用にし、検査が誤って書いても server が
 * 拒む）。例外は作業の印と lock の接続（{@link #openForMark}）だけ。変更を行う接続は Flyway（{@link FlywayJob}）が別に開く。
 */
final class MigratorConnections {

    private static final String DRIVER = "com.mysql.cj.jdbc.Driver";
    private static final int CONNECT_TIMEOUT_MILLIS = 10_000;
    private static final int QUERY_TIMEOUT_SECONDS = 90;

    private MigratorConnections() {
    }

    /** 読取り専用で接続する。失敗は {@link MigratorExit#CONNECTION_FAILED}。 */
    static Connection openReadOnly(JdbcTarget target, String user, String password) throws MigratorException {
        return open(target, user, password, true);
    }

    /** 作業の印（{@link MigrationMark}）を消す・変更の間の lock を持つための接続。待合いで止まり続けないように上限を付ける。 */
    static Connection openForMark(JdbcTarget target, String user, String password) throws MigratorException {
        return open(target, user, password, false);
    }

    /** RDS の master の接続（schema を選ばない）。利用者と schema を作る命令と、その確認だけが使う。 */
    static Connection openServer(JdbcTarget target, String user, String password, boolean readOnly) throws MigratorException {
        return open(target.serverUrl(), user, password, readOnly);
    }

    private static Connection open(JdbcTarget target, String user, String password, boolean readOnly) throws MigratorException {
        return open(target.url(), user, password, readOnly);
    }

    private static Connection open(String url, String user, String password, boolean readOnly) throws MigratorException {
        Properties properties = new Properties();
        properties.setProperty("user", user);
        properties.setProperty("password", password);
        properties.setProperty("connectTimeout", String.valueOf(CONNECT_TIMEOUT_MILLIS));
        Connection connection = null;
        try {
            Class.forName(DRIVER);
            connection = DriverManager.getConnection(url, properties);
            if (readOnly) {
                connection.setReadOnly(true);
            } else {
                try (Statement statement = connection.createStatement()) {
                    statement.execute("SET SESSION lock_wait_timeout = 30, SESSION wait_timeout = " + FlywayJob.SESSION_WAIT_TIMEOUT_SECONDS);
                }
            }
            return connection;
        } catch (SQLException failure) {
            closeQuietly(connection);
            throw new MigratorException(MigratorExit.CONNECTION_FAILED,
                    SafeFailure.connection(failure) + "（" + SafeFailure.describe(failure) + "）");
        } catch (ClassNotFoundException | LinkageError missing) {
            throw new MigratorException(MigratorExit.CONNECTION_FAILED, "MySQL の driver を読み込めません（製品の JAR が壊れています）");
        }
    }

    static void closeQuietly(Connection connection) {
        if (connection == null) {
            return;
        }
        try {
            connection.close();
        } catch (SQLException ignored) {
            // 読取りだけの接続。閉じられなくても process の終わりで切れる
        }
    }

    /** 全ての行を文字列で読む（{@code NULL} は {@code null}）。 */
    static List<List<String>> rows(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
            try (ResultSet result = statement.executeQuery(sql)) {
                ResultSetMetaData columns = result.getMetaData();
                List<List<String>> rows = new ArrayList<>();
                while (result.next()) {
                    List<String> row = new ArrayList<>();
                    for (int column = 1; column <= columns.getColumnCount(); column++) {
                        row.add(result.getString(column));
                    }
                    rows.add(row);
                }
                return rows;
            }
        }
    }

    /** 1行1列の値（行が無ければ {@code null}）。 */
    static String scalar(Connection connection, String sql) throws SQLException {
        List<List<String>> rows = rows(connection, sql);
        return rows.isEmpty() ? null : rows.get(0).get(0);
    }

    static long count(Connection connection, String sql) throws SQLException {
        String value = scalar(connection, sql);
        return value == null ? 0 : Long.parseLong(value);
    }
}
