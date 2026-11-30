package com.ses.migrator;

import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 作業の印の書込み（DB 不要）。履歴表を transaction の中で読んだままの接続が1つあるだけで止まり続けないように、待ちに上限を付け、繰り返し、
 * 書けていないと確かめられた時だけ「書けていない」と言う（実 MySQL の表の lock の待ちは MigratorMySqlTest）。
 */
class MigrationMarkTest {

    private static final String SET = "SET SESSION lock_wait_timeout = ";
    private final List<String> executed = new ArrayList<>();
    private String comment = "";
    private int timeouts;
    private SQLException failure;

    @Test
    void 待ちに上限を付けて書き終わったらこの接続の待ちを元へ戻す() throws Exception {
        MigrationMark.write(connection(), "flyway_schema_history", "SES_MIGRATOR|fresh|APPLYING||203|it's \\ x", () -> false);

        assertThat(executed).containsExactly(SET + "30",
                "ALTER TABLE `flyway_schema_history` COMMENT = 'SES_MIGRATOR|fresh|APPLYING||203|it''s \\\\ x'", SET + "31536000");
        assertThat(MigrationMark.LOCK_WAIT_SECONDS).isEqualTo(30);
    }

    @Test
    void 待ち切れたら3回まで繰り返す() throws Exception {
        timeouts = 2;

        MigrationMark.write(connection(), "flyway_schema_history", "x", () -> false);

        assertThat(executed).filteredOn(sql -> sql.startsWith("ALTER")).hasSize(3);
        assertThat(comment).isEqualTo("x");
    }

    @Test
    void 待ち切れて変わっていないと確かめられた時だけ書けていないと言う() throws Exception {
        timeouts = 3;
        assertThatThrownBy(() -> MigrationMark.write(connection(), "flyway_schema_history", "x", () -> false)).isInstanceOf(MigrationMark.NotWritten.class);
        assertThat(executed).filteredOn(sql -> sql.startsWith("ALTER")).hasSize(MigrationMark.ATTEMPTS);
        assertThat(executed).last().isEqualTo(SET + "31536000");

        // 待ち切れの外の失敗は、書けたかもしれない（繰り返さず、書けていないとも言わない）
        executed.clear();
        timeouts = 0;
        failure = new SQLException("x", "08S01", 0);
        assertThatThrownBy(() -> MigrationMark.write(connection(), "flyway_schema_history", "x", () -> false)).isInstanceOf(SQLException.class)
                .isNotInstanceOf(MigrationMark.NotWritten.class);
        assertThat(executed).filteredOn(sql -> sql.startsWith("ALTER")).hasSize(1);
        failure = null;

        // 書いた後に読み直して違えば失敗。長すぎる comment も書かない
        executed.clear();
        assertThatThrownBy(() -> MigrationMark.write(connection(), "flyway_schema_history", "x".repeat(2_001), () -> false)).as("何も実行していない")
                .isInstanceOfSatisfying(MigrationMark.NotWritten.class, refused -> assertThat(refused.tooLong()).isTrue());
        assertThat(executed).isEmpty();
    }

    /** 繰り返す間に停止の信号を受けたら、繰り返さずに「書けていない」で終わる。 */
    @Test
    void 停止の信号を受けたら繰り返さない() throws Exception {
        timeouts = 3;
        assertThatThrownBy(() -> MigrationMark.write(connection(), "flyway_schema_history", "x", () -> true))
                .isInstanceOfSatisfying(MigrationMark.NotWritten.class, refused -> assertThat(refused.tooLong()).isFalse());
        assertThat(executed).filteredOn(sql -> sql.startsWith("ALTER")).hasSize(1);
    }

    /** 元の comment を印の中に保てる長さか。変更の直前ではなく、検査で見つける。 */
    @Test
    void 元のcommentを保てる長さだけを認める() {
        for (String comment : new String[]{null, "", "x".repeat(1_850), MigrationMark.begin(MigrationMode.FRESH, null, "203", "x".repeat(1_850)).text()}) {
            assertThat(MigrationMark.fits(comment)).isTrue();
            MigrationMark mark = MigrationMark.parse(comment);
            assertThat(MigrationMark.begin(MigrationMode.UPGRADE, "203", "204", mark == null ? comment : mark.original()).applied().text().length())
                    .isLessThanOrEqualTo(2_000);
        }
        assertThat(MigrationMark.fits("x".repeat(1_950))).isFalse();
        assertThat(MigrationMark.fits("x".repeat(2_048))).isFalse();
    }

    private Connection connection() throws SQLException {
        Connection connection = mock(Connection.class);
        when(connection.createStatement()).thenAnswer(created -> {
            Statement statement = mock(Statement.class);
            when(statement.execute(anyString())).thenAnswer(call -> {
                String sql = call.getArgument(0);
                executed.add(sql);
                if (sql.startsWith("ALTER")) {
                    if (failure != null) {
                        throw failure;
                    }
                    if (timeouts > 0) {
                        timeouts--;
                        throw new SQLException("Lock wait timeout exceeded", "HY000", MigrationMark.LOCK_WAIT_TIMEOUT);
                    }
                    String literal = sql.substring(sql.indexOf('\'') + 1, sql.length() - 1);
                    comment = literal.replace("''", "'").replace("\\\\", "\\");
                }
                return false;
            });
            when(statement.executeQuery(anyString())).thenAnswer(call -> result(((String) call.getArgument(0)).contains("lock_wait_timeout")
                    ? "31536000" : comment));
            return statement;
        });
        return connection;
    }

    private static ResultSet result(String value) throws SQLException {
        ResultSetMetaData columns = mock(ResultSetMetaData.class);
        when(columns.getColumnCount()).thenReturn(1);
        ResultSet result = mock(ResultSet.class);
        when(result.getMetaData()).thenReturn(columns);
        when(result.next()).thenReturn(true, false);
        when(result.getString(1)).thenReturn(value);
        return result;
    }
}
