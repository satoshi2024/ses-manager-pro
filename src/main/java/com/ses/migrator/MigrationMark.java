package com.ses.migrator;

import com.ses.config.DatabaseChangeMark;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;
import java.util.function.BooleanSupplier;

/**
 * DB の変更が終わっていないことの、DB に残る印。適用の記録の表（Flyway の履歴表）の TABLE COMMENT に書く（独自の表は作らない）。
 *
 * <p>process が強制終了される（SIGKILL・memory 不足・host の喪失）と、途中の変更の失敗の行は残らず、適用の記録の件数だけでは、途中まで
 * 変わった schema と変わっていない schema を見分けられない。変更の前に {@link State#APPLYING} を書き、全ての適用が終わったら
 * {@link State#APPLIED} に替え、事後の確認まで合格したら元の comment へ戻す。</p>
 *
 * <p>comment は適用の記録の行・checksum・app の起動の時の照合の行の比較に影響しない（どれも行だけを見る）。</p>
 *
 * @param from     更新の前の版（初回の作成では空）
 * @param to       この変更で最後に適用する版（適用の記録がここまであれば、版のある変更は全て終わっている）
 * @param original 元の comment（終わったら戻す）
 */
record MigrationMark(MigrationMode mode, State state, String from, String to, String original) {

    /** 変更の段階。 */
    enum State {
        /** 変更の途中。強制終了で残れば、どこまで変わったか分からない。 */
        APPLYING,
        /** 全ての適用が終わり、事後の確認だけが合格していない。 */
        APPLIED
    }

    /** 印を書けなかった（他の接続が表を使っている・停止の信号・長すぎる。どれも、書けていないことを確かめた）。 */
    static final class NotWritten extends SQLException {

        private static final long serialVersionUID = 1L;

        NotWritten(SQLException cause) {
            super("mark not written", cause.getSQLState(), cause.getErrorCode());
        }

        /** comment が長すぎる（何も実行していない）。 */
        NotWritten() {
            super("comment too long", "HY000", TOO_LONG_COMMENT);
        }

        boolean tooLong() {
            return getErrorCode() == TOO_LONG_COMMENT;
        }
    }

    private static final Logger log = LoggerFactory.getLogger(MigrationMark.class);

    /** MySQL の表の comment の上限（2048 文字）に収める長さ。 */
    private static final int MAX_COMMENT = 2_000;
    /** 表の lock を待つ上限（秒）。既定の 1 年のままだと、履歴表を transaction の中で読んだままの接続が1つあるだけで止まり続ける。 */
    static final int LOCK_WAIT_SECONDS = 30;
    /** 待ち切れた時に試す回数。 */
    static final int ATTEMPTS = 3;
    /** MySQL の「lock の待ち切れ」（表の lock も同じ番号）。 */
    static final int LOCK_WAIT_TIMEOUT = 1205;
    /** MySQL の「表の comment が長すぎる」。 */
    static final int TOO_LONG_COMMENT = 1628;

    static MigrationMark begin(MigrationMode mode, String from, String to, String original) {
        return new MigrationMark(mode, State.APPLYING, from == null ? "" : from, to == null ? "" : to, original == null ? "" : original);
    }

    MigrationMark applied() {
        return new MigrationMark(mode, State.APPLIED, from, to, original);
    }

    /** comment に書く形。 */
    String text() {
        return DatabaseChangeMark.PREFIX + mode.word() + "|" + state.name() + "|" + from + "|" + to + "|" + original;
    }

    /** comment を読む（印が無ければ {@code null}）。読めない印は、最も安全な側（更新の途中）として扱う。 */
    static MigrationMark parse(String comment) {
        if (comment == null || !comment.startsWith(DatabaseChangeMark.PREFIX)) {
            return null;
        }
        String[] parts = comment.substring(DatabaseChangeMark.PREFIX.length()).split("\\|", 5);
        for (MigrationMode mode : MigrationMode.values()) {
            for (State state : State.values()) {
                if (parts.length == 5 && parts[0].equals(mode.word()) && parts[1].equals(state.name())) {
                    return new MigrationMark(mode, state, parts[2], parts[3], parts[4]);
                }
            }
        }
        return new MigrationMark(MigrationMode.UPGRADE, State.APPLYING, "", "", "");
    }

    /** 表の comment（表が無ければ {@code null}。表の名前は code の定数だけを渡す）。 */
    static String read(Connection connection, String table) throws SQLException {
        return MigratorConnections.scalar(connection, "SELECT table_comment FROM information_schema.tables "
                + "WHERE table_schema = DATABASE() AND table_name = '" + table + "'");
    }

    /**
     * comment を書き、読み直して確かめる（表の名前は code の定数だけを渡す）。表の lock の待ちに上限を付け、待ち切れたら繰り返す。
     *
     * @param stopping 繰り返す前に見る、止めてよいか（停止の信号。終わりの印では常に {@code false}）
     * @throws NotWritten 書けていないことを確かめられた時（それ以外の失敗は、書けたかもしれない）
     */
    static void write(Connection connection, String table, String comment, BooleanSupplier stopping) throws SQLException {
        if (comment.length() > MAX_COMMENT) {
            throw new NotWritten();
        }
        String before = read(connection, table);
        String session = MigratorConnections.scalar(connection, "SELECT @@SESSION.lock_wait_timeout");
        try {
            alter(connection, table, comment, stopping);
        } catch (SQLException failure) {
            if (failure.getErrorCode() == LOCK_WAIT_TIMEOUT && before != null && before.equals(read(connection, table))) {
                throw new NotWritten(failure);
            }
            throw failure;
        } finally {
            // この接続は、この後の補償の DDL にも使われる。待ちの上限を元へ戻す
            restoreLockWait(connection, session);
        }
        if (!comment.equals(read(connection, table))) {
            throw new SQLException("comment not written", "HY000");
        }
    }

    private static void alter(Connection connection, String table, String comment, BooleanSupplier stopping) throws SQLException {
        String sql = "ALTER TABLE `" + table + "` COMMENT = '" + comment.replace("\\", "\\\\").replace("'", "''") + "'";
        try (Statement statement = connection.createStatement()) {
            statement.execute("SET SESSION lock_wait_timeout = " + LOCK_WAIT_SECONDS);
            for (int attempt = 1; ; attempt++) {
                try {
                    statement.execute(sql);
                    return;
                } catch (SQLException failure) {
                    if (failure.getErrorCode() != LOCK_WAIT_TIMEOUT || attempt >= ATTEMPTS || stopping.getAsBoolean()) {
                        throw failure;
                    }
                    log.warn("適用の記録の表を他の接続が使っているため、作業の印を書けません（{} / {} 回目）。繰り返します", attempt, ATTEMPTS);
                }
            }
        }
    }

    private static void restoreLockWait(Connection connection, String seconds) {
        if (seconds == null || !seconds.matches("[0-9]{1,9}")) {
            return;
        }
        try (Statement statement = connection.createStatement()) {
            statement.execute("SET SESSION lock_wait_timeout = " + seconds);
        } catch (SQLException ignored) {
            // 接続の失敗は、次の文が失敗として扱う
        }
    }

    /**
     * 事後の確認まで合格した後に、確認の時に見た印を消して元の comment へ戻す。DB の変更の lock を持ち、印が確認の時のままの時だけ書く。
     *
     * @param seen 確認の時に見た印
     */
    static void clear(JdbcTarget target, String user, String password, DatabaseKind kind, MigrationMark seen) throws MigratorException {
        Connection connection = MigratorConnections.openForMark(target, user, password);
        try {
            if (MigratorConnections.count(connection, "SELECT GET_LOCK('" + kind.lockName() + "', 60)") != 1) {
                throw new SQLException("lock not acquired", "HY000");
            }
            MigrationMark now = parse(read(connection, kind.historyTable()));
            if (now != null) {
                if (!now.equals(seen)) {
                    throw new SQLException("mark changed", "HY000");
                }
                write(connection, kind.historyTable(), seen.original(), () -> false);
            }
            MigratorConnections.scalar(connection, "SELECT RELEASE_LOCK('" + kind.lockName() + "')");
        } catch (SQLException | RuntimeException failure) {
            throw new MigratorException(MigratorExit.VERIFICATION_FAILED, "事後の確認は合格しましたが、作業の印を消せません（"
                    + SafeFailure.describe(failure) + "）。他の作業と、適用の記録の表を使っている接続が終わってから、verify（保全の記録の DB は "
                    + "journal verify）を実行し直してください");
        } finally {
            MigratorConnections.closeQuietly(connection);
        }
    }

    /** この comment の表に、作業の印を書けるか（元の comment を印の中に保つため、長すぎると書けない）。 */
    static boolean fits(String comment) {
        MigrationMark mark = parse(comment);
        return begin(MigrationMode.UPGRADE, "0".repeat(40), "0".repeat(40), mark == null ? comment : mark.original()).applied().text().length()
                <= MAX_COMMENT;
    }

    /** 証拠に出す1語。 */
    String label() {
        return mode.word() + "-" + state.name().toLowerCase(Locale.ROOT);
    }
}
