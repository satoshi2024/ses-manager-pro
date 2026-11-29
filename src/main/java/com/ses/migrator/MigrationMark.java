package com.ses.migrator;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;

/**
 * DB の変更が終わっていないことの、DB に残る印。適用の記録の表（Flyway の履歴表）の TABLE COMMENT に書く（独自の表は作らない）。
 *
 * <p>process が強制終了される（SIGKILL・memory 不足・host の喪失）と、途中の変更の失敗の行は残らず、適用の記録の件数だけでは、途中まで
 * 変わった schema と変わっていない schema を見分けられない。変更の前に {@link State#APPLYING} を書き、全ての適用が終わったら
 * {@link State#APPLIED} に替え、事後の確認まで合格したら元の comment へ戻す。印のある schema には、変更の前の検査が変更を始めさせない。</p>
 *
 * <p>comment は適用の記録の行・checksum・app の起動の時の照合に影響しない（どれも行だけを見る）。</p>
 *
 * @param from     更新の前の版（初回の作成では空）
 * @param original 元の comment（終わったら戻す）
 */
record MigrationMark(MigrationMode mode, State state, String from, String original) {

    /** 変更の段階。 */
    enum State {
        /** 変更の途中。強制終了で残れば、どこまで変わったか分からない。 */
        APPLYING,
        /** 全ての適用が終わり、事後の確認だけが合格していない。 */
        APPLIED
    }

    private static final String PREFIX = "SES_MIGRATOR|";
    /** MySQL の表の comment の上限（2048 文字）に印を足せる長さ。 */
    private static final int MAX_ORIGINAL = 1_900;

    static MigrationMark begin(MigrationMode mode, String from, String original) {
        return new MigrationMark(mode, State.APPLYING, from == null ? "" : from, original == null ? "" : original);
    }

    MigrationMark applied() {
        return new MigrationMark(mode, State.APPLIED, from, original);
    }

    /** comment に書く形。 */
    String text() {
        return PREFIX + mode.word() + "|" + state.name() + "|" + from + "|" + original;
    }

    /** comment を読む（印が無ければ {@code null}）。読めない印は、最も安全な側（更新の途中）として扱う。 */
    static MigrationMark parse(String comment) {
        if (comment == null || !comment.startsWith(PREFIX)) {
            return null;
        }
        String[] parts = comment.substring(PREFIX.length()).split("\\|", 4);
        for (MigrationMode mode : MigrationMode.values()) {
            for (State state : State.values()) {
                if (parts.length == 4 && parts[0].equals(mode.word()) && parts[1].equals(state.name())) {
                    return new MigrationMark(mode, state, parts[2], parts[3]);
                }
            }
        }
        return new MigrationMark(MigrationMode.UPGRADE, State.APPLYING, "", "");
    }

    /** 表の comment（表が無ければ {@code null}）。 */
    static String read(Connection connection, String table) throws SQLException {
        return MigratorConnections.scalar(connection, "SELECT table_comment FROM information_schema.tables "
                + "WHERE table_schema = DATABASE() AND table_name = '" + table + "'");
    }

    /** comment を書き、読み直して確かめる（表の名前は code の定数だけを渡す）。 */
    static void write(Connection connection, String table, String comment) throws SQLException {
        if (comment.length() > MAX_ORIGINAL + 100) {
            throw new SQLException("comment too long", "HY000");
        }
        try (Statement statement = connection.createStatement()) {
            statement.execute("ALTER TABLE `" + table + "` COMMENT = '" + comment.replace("\\", "\\\\").replace("'", "''") + "'");
        }
        if (!comment.equals(read(connection, table))) {
            throw new SQLException("comment not written", "HY000");
        }
    }

    /**
     * 事後の確認まで合格した後に、{@link State#APPLIED} の印を消して元の comment へ戻す。DB の変更の lock を持って行う。
     * {@link State#APPLYING} の印は消さない。
     */
    static void clear(JdbcTarget target, String user, String password, DatabaseKind kind) throws MigratorException {
        Connection connection = MigratorConnections.openForMark(target, user, password);
        try {
            if (MigratorConnections.count(connection, "SELECT GET_LOCK('" + kind.lockName() + "', 60)") != 1) {
                throw new SQLException("lock not acquired", "HY000");
            }
            MigrationMark mark = parse(read(connection, kind.historyTable()));
            if (mark != null && mark.state() == State.APPLIED) {
                write(connection, kind.historyTable(), mark.original());
            }
            MigratorConnections.scalar(connection, "SELECT RELEASE_LOCK('" + kind.lockName() + "')");
        } catch (SQLException | RuntimeException failure) {
            throw new MigratorException(MigratorExit.VERIFICATION_FAILED, "事後の確認は合格しましたが、作業の印を消せません（"
                    + SafeFailure.describe(failure) + "）。他の作業が終わってから、verify（保全の記録の DB は journal verify）を実行し直してください");
        } finally {
            MigratorConnections.closeQuietly(connection);
        }
    }

    /** 証拠に出す1語。 */
    String label() {
        return mode.word() + "-" + state.name().toLowerCase(Locale.ROOT);
    }
}
