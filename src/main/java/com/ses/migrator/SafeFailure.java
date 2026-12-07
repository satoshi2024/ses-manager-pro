package com.ses.migrator;

import org.flywaydb.core.internal.exception.FlywayMigrateException;
import org.flywaydb.core.internal.sqlscript.FlywaySqlScriptException;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * 例外を log と証拠に出せる文にする。例外の message は接続先・SQL の文・値（初期管理者の hash を含み得る）を含むため一切使わず、
 * 型の名前・SQLSTATE・vendor code・失敗した変更の file 名と行番号だけを使う。
 */
final class SafeFailure {

    private static final int MAX_DEPTH = 12;

    private SafeFailure() {
    }

    /** 型と分類の連なり（外側から）。 */
    static String describe(Throwable failure) {
        List<String> parts = new ArrayList<>();
        Throwable current = failure;
        for (int depth = 0; current != null && depth < MAX_DEPTH; depth++) {
            String part = current.getClass().getSimpleName();
            if (current instanceof SQLException sql) {
                part += "（SQLSTATE " + sql.getSQLState() + "、code " + sql.getErrorCode() + "）";
            }
            if (parts.isEmpty() || !parts.get(parts.size() - 1).equals(part)) {
                parts.add(part);
            }
            current = next(current);
        }
        return String.join(" ← ", parts);
    }

    /** 失敗した変更の file 名（分からなければ {@code null}）。Flyway 11 から例外は {@code DbMigrate} の入れ子ではなく独立の class。 */
    static String failedScript(Throwable failure) {
        FlywayMigrateException migrate = find(failure, FlywayMigrateException.class);
        return migrate == null || migrate.getMigration() == null ? null : migrate.getMigration().getScript();
    }

    /** 失敗した文の行番号（SQL の変更でなければ 0）。 */
    static int failedLine(Throwable failure) {
        FlywaySqlScriptException script = find(failure, FlywaySqlScriptException.class);
        return script == null ? 0 : script.getLineNumber();
    }

    /** 原因の連なりにある {@link SQLException}（無ければ {@code null}）。 */
    static SQLException sql(Throwable failure) {
        return find(failure, SQLException.class);
    }

    /** 接続の失敗を、何を直せばよいかの文にする。 */
    static String connection(Throwable failure) {
        Throwable current = failure;
        for (int depth = 0; current != null && depth < MAX_DEPTH; current = next(current), depth++) {
            String type = current.getClass().getName();
            if (type.startsWith("javax.net.ssl.") || type.startsWith("java.security.cert.")
                    || type.startsWith("sun.security.provider.certpath.") || type.startsWith("sun.security.validator.")
                    || type.equals("java.security.KeyStoreException")
                    || type.equals("java.security.UnrecoverableKeyException")) {
                return "通信の暗号化の検証に失敗しました。DB の証明書を発行した認証局が信頼の一覧（JDK の既定、または "
                        + "trustCertificateKeyStoreUrl の file）に在ること、接続先の host 名が証明書の名前と同じことを確かめてください";
            }
            if (type.equals("java.net.UnknownHostException")) {
                return "DB の host 名を解決できません。接続先の名前と、この task を動かす subnet の DNS を確かめてください";
            }
        }
        SQLException sql = sql(failure);
        if (sql != null && sql.getErrorCode() == 1045) {
            return "DB の利用者名か password が違うか、この接続元からの login が許されていません";
        }
        if (sql != null && (sql.getErrorCode() == 1049 || sql.getErrorCode() == 1044)) {
            return "接続先に指定した schema（database）が無いか、この利用者に見えません。schema と利用者の作成を確かめてください";
        }
        return "DB へ接続できません。DB が起動していること、接続先の host と port、この task と DB の security group、通信の暗号化（TLS）の"
                + "設定を確かめてください";
    }

    private static Throwable next(Throwable current) {
        return current.getCause() == current ? null : current.getCause();
    }

    private static <T extends Throwable> T find(Throwable failure, Class<T> type) {
        Throwable current = failure;
        for (int depth = 0; current != null && depth < MAX_DEPTH; current = next(current), depth++) {
            if (type.isInstance(current)) {
                return type.cast(current);
            }
        }
        return null;
    }
}
