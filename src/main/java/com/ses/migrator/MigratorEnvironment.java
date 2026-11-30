package com.ses.migrator;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 環境変数。値を使う名前を決め、それ以外で動きを変え得る名前（Flyway・Spring・JVM・起動用の launcher・log）を1つでも見つければ
 * {@link MigratorExit#USAGE} で拒む。Flyway の {@code envVars()} は使わない（未知の {@code FLYWAY_*} が設定 file の値を黙って
 * 上書きするのを防ぐ）。message に値を出さない。
 *
 * <p>接続するつもりの host と schema は環境変数ではなく引数（{@code --expect-host}・{@code --expect-schema}）で受ける。接続の URL と同じ
 * task definition に書くと、丸ごと貼り間違えた時に両方が一緒に間違い、照合の意味が無くなるため。</p>
 */
final class MigratorEnvironment {

    static final String URL = "FLYWAY_URL";
    static final String USER = "FLYWAY_USER";
    static final String PASSWORD = "FLYWAY_PASSWORD";
    /** 初期管理者の password の BCrypt の hash。{@link #ADMIN_PASSWORD} とはどちらか一方だけ。 */
    static final String ADMIN_HASH = "FLYWAY_PLACEHOLDERS_ADMIN_INITIAL_PASSWORD_HASH";
    /** 初期管理者の password の平文（Secrets Manager から渡す）。 */
    static final String ADMIN_PASSWORD = "ADMIN_INITIAL_PASSWORD";
    /** app 用の DB の利用者（{@code uploads verify} だけ。app の secret と同じ）。 */
    static final String APP_USER = "APP_DB_USERNAME";
    /** app 用の DB の利用者の password（{@code --app-user} を渡した時と、{@code uploads verify}）。 */
    static final String APP_PASSWORD = "APP_DB_PASSWORD";
    /** RDS の master の利用者（{@code db accounts}・{@code journal accounts} だけ。RDS が管理する secret の {@code username}）。 */
    static final String MASTER_USER = "DB_MASTER_USERNAME";
    /** RDS の master の password（同じ secret の {@code password}）。 */
    static final String MASTER_PASSWORD = "DB_MASTER_PASSWORD";
    /** DB の変更に使う利用者を作る時の password（{@code db accounts create}・{@code journal accounts create} だけ）。 */
    static final String MIGRATOR_PASSWORD = "MIGRATOR_DB_PASSWORD";
    /** 実行した image の digest（任意。image の中からは確かめられないので、証拠に「検証できない値」として写すだけ）。 */
    static final String IMAGE_DIGEST = "SES_MIGRATOR_IMAGE_DIGEST";

    /** 接続に使う名前。 */
    static final Set<String> CONNECTION = Set.of(URL, USER, PASSWORD);
    /** 接続の password の下限（短い値は、出力から消す処理が証拠の行まで壊すため）。 */
    static final int MIN_PASSWORD_LENGTH = 12;

    private static final Set<String> KNOWN =
            Set.of(URL, USER, PASSWORD, ADMIN_HASH, ADMIN_PASSWORD, APP_USER, APP_PASSWORD, MASTER_USER, MASTER_PASSWORD, MIGRATOR_PASSWORD,
                    IMAGE_DIGEST);
    private static final Set<String> ALWAYS_ACCEPTED = Set.of(IMAGE_DIGEST);

    /** 在るだけで拒む名前（JVM と起動用の launcher が、main の前に読むものと、引数へ移した名前）。 */
    private static final Set<String> REFUSED_NAMES = Set.of("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS", "CLASSPATH",
            "EXPECTED_DB_HOST", "EXPECTED_SCHEMA");
    /** 在るだけで拒む接頭辞。{@code FLYWAY_} は受け付ける名前だけを除く。 */
    private static final List<String> REFUSED_PREFIXES = List.of("FLYWAY_", "SPRING_", "LOADER_", "LOGGING_", "LOGBACK_");

    private final Map<String, String> values;

    private MigratorEnvironment(Map<String, String> values) {
        this.values = Map.copyOf(values);
    }

    /**
     * @param accepted 命令が使う名前（{@link #KNOWN} の一部）。命令が使わない既知の名前も拒む（別の命令の秘密を渡していないかを
     *                 確かめさせる）
     */
    static MigratorEnvironment checked(Map<String, String> values, Set<String> accepted) throws MigratorException {
        Set<String> refused = new TreeSet<>();
        for (String name : values.keySet()) {
            if (accepted.contains(name) || ALWAYS_ACCEPTED.contains(name)) {
                continue;
            }
            // launcher は loader.path・loader_path・LOADER_PATH のどれも読む。大文字と「_」に揃えて比べる
            String normalized = name.toUpperCase(Locale.ROOT).replace('.', '_').replace('-', '_');
            if (KNOWN.contains(normalized) || REFUSED_NAMES.contains(normalized)
                    || REFUSED_PREFIXES.stream().anyMatch(normalized::startsWith)) {
                refused.add(name);
            }
        }
        if (!refused.isEmpty()) {
            throw new MigratorException(MigratorExit.USAGE, "この命令で使わない環境変数があります。task definition から外してください: "
                    + String.join("・", refused) + (refused.stream().anyMatch(name -> name.startsWith("EXPECTED_"))
                    ? "（接続するつもりの DB は、引数 --expect-host と --expect-schema で渡します）" : ""));
        }
        return new MigratorEnvironment(values);
    }

    /** 必須の値。前後の空白・改行を含む値も拒む（貼付けの誤りで別の値にしない）。 */
    String required(String name) throws MigratorException {
        String value = values.get(name);
        if (value == null || value.isBlank()) {
            throw new MigratorException(MigratorExit.USAGE, "環境変数 " + name + " が必要です");
        }
        if (!value.equals(value.strip())) {
            throw new MigratorException(MigratorExit.USAGE, "環境変数 " + name + " の前後に空白か改行があります");
        }
        return value;
    }

    /** 接続の password。{@value #MIN_PASSWORD_LENGTH} 文字以上。 */
    String requiredPassword(String name) throws MigratorException {
        String value = required(name);
        if (value.length() < MIN_PASSWORD_LENGTH) {
            throw new MigratorException(MigratorExit.USAGE, "環境変数 " + name + " が短すぎます。DB の利用者の password は "
                    + MIN_PASSWORD_LENGTH + " 文字以上の、無作為に生成した値にしてください");
        }
        return value;
    }

    /** 任意の値。空（空白だけを含む）は無いものとして扱う。 */
    String optional(String name) {
        String value = values.get(name);
        return value == null || value.isBlank() ? null : value;
    }
}
