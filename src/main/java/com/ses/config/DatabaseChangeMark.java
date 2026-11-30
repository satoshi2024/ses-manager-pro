package com.ses.config;

import org.flywaydb.core.api.callback.Callback;
import org.flywaydb.core.api.configuration.Configuration;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.regex.Pattern;

/**
 * 移行用の image が、DB の変更の間、適用の記録の表（Flyway の履歴表）の TABLE COMMENT に書く作業の印の読み方。書くのは
 * {@code com.ses.migrator} だけで、app の起動の照合（{@link ProductionSchemaVersionGuard}）と DDL 凍結の callback
 * （{@link ProductionBackupDdlFreezeFlywayCallback}）は、変更の途中の印だけを見て止まる。
 */
public final class DatabaseChangeMark {

    /**
     * 印を書く側（移行用の image）の callback。検査の時の印と、lock を取った後の印が同じことを自分で確かめる（途中の印からの続きを、条件の合う時だけ
     * 認める）ので、「途中なら始めない」の callback は、これがある時は何もしない。
     */
    public interface Writer extends Callback {
    }

    /** 前の変更が途中で終わっている時の message の始まり。 */
    public static final String UNFINISHED_PREFIX = "前の DB の変更が途中で終わっているため migration を始めません";

    /** 印の始まり。 */
    public static final String PREFIX = "SES_MIGRATOR|";
    /** 全ての適用が終わり、事後の確認だけが合格していない印（{@code 形|状態|前の版|後の版|元の comment}）。 */
    private static final Pattern APPLIED = Pattern.compile("SES_MIGRATOR\\|(fresh|upgrade)\\|APPLIED\\|[^|]*\\|[^|]*\\|.*", Pattern.DOTALL);

    private DatabaseChangeMark() {
    }

    /** 変更の途中の印か（読めない印は、最も安全な側の「途中」として扱う）。 */
    public static boolean applying(String comment) {
        return comment != null && comment.startsWith(PREFIX) && !APPLIED.matcher(comment).matches();
    }

    /** 移行用の image 自身の実行か。 */
    static boolean writing(Configuration configuration) {
        Callback[] callbacks = configuration.getCallbacks();
        return callbacks != null && Arrays.stream(callbacks).anyMatch(Writer.class::isInstance);
    }

    /** 前の変更が途中で終わっている時の message。 */
    static String unfinishedMessage() {
        return UNFINISHED_PREFIX + "（適用の記録の表に作業の印があります）。移行用の image の verify で状態を確かめ、その案内に従ってください。"
                + "migration は1件も適用していません";
    }

    /** 表の comment（表が無ければ {@code null}）。 */
    public static String read(Connection connection, String table) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT table_comment FROM information_schema.tables "
                + "WHERE table_schema = DATABASE() AND table_name = ?")) {
            statement.setQueryTimeout(30);
            statement.setString(1, table);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? result.getString(1) : null;
            }
        }
    }
}
