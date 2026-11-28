package com.ses.test;

import java.util.function.UnaryOperator;

/**
 * 実MySQL test（Testcontainers）が起動するMySQL imageの唯一の定義。
 *
 * <p>本番DBは MySQL 8.4 LTS とする（MySQL 8.0 のcommunity supportは2026-04-30で終了）。既定値は本番と同じ系列の
 * MySQL {@value #DEFAULT_VERSION} を <b>digest で固定</b>した {@value #DEFAULT_IMAGE} で、CIは何も指定せずに既定値で実行する。
 * 実行ごとに版が変わると、MySQL側の挙動変化とアプリ側の変更を切り分けられなくなるため、浮動tag（{@code 8.4}・{@code lts}）も
 * patch 版までの tag だけの指定も使わない。
 *
 * <p>tag ではなく digest で固定する理由（利用者の決定 2026-11-28）: Docker Hub の tag {@code 8.4.13} は 2026-11-24 に
 * 8.4.13.1（安全上の修正の版）の build へ付け替えられた（index digest {@code sha256:8c233bad33d5…}）。tag だけの指定では、毎回
 * pull する CI の MySQL shard が付け替えの後の build で走り、digest で固定していた backup の結合試験（
 * {@code ops/backup/tests/docker-compose.integration.yml}）や手元の cache の image と別の build になっていた。既定の digest は
 * その compose と同じ manifest list（index）の digest（2026-11-03 の build。{@code mysqld Ver 8.4.13}）で、
 * {@code MySqlTestImagesTest} が2か所の一致を確かめる。CI の証拠 step は pull した image の digest がこの値でなければ失敗する。
 * 本番の exact 版（8.4.13 か 8.4.13.1 か）は DBA-4 の決定事項で、決まったらこの既定値と compose の digest を同時に替える。
 *
 * <p>既定値の表記は {@code mysql@sha256:…}（tag 無し）。Testcontainers 1.20.6 の {@code DockerImageName} は tag と digest の両方を
 * 付けた表記（{@code mysql:8.4.13@sha256:…}）を不正な image 名として拒否するため（{@code "mysql:8.4.13 is not a valid Docker image
 * name"}）。Docker・compose へ渡す file では両方を付けた {@link #DEFAULT_IMAGE_WITH_TAG} の表記を使う（digest が優先される）。
 *
 * <p>8.4のimageを持たない端末（8.0系だけを保持するローカルRunnerなど）は、次の優先順で上書きできる。
 * <ol>
 *   <li>system property {@value #IMAGE_PROPERTY}（例: {@code -Dses.test.mysql.image=mysql:8.0.36}。
 *       Maven Surefire はコマンドラインの {@code -D} をforkしたtest JVMへ引き継ぐ）</li>
 *   <li>環境変数 {@value #IMAGE_ENV}（{@code scripts/verify-like-ci.*} のように {@code -D} を足せない経路向け）</li>
 *   <li>既定値 {@value #DEFAULT_IMAGE}（MySQL {@value #DEFAULT_VERSION}）</li>
 * </ol>
 * 空文字・空白だけの値は未指定として扱う（{@code -Dses.test.mysql.image=} のような空展開で起動失敗させないため）。
 *
 * <p>本番fresh-install test（{@code FlywayProdFreshInstallMySqlTest}）だけは、従来の
 * {@value #FRESH_INSTALL_IMAGE_PROPERTY} を最優先の別名として受け付ける（{@link #freshInstallImage()}）。
 * deploy runbookが「本番の版で検証する」手順としてこのpropertyを記載しているため。指定が無ければ
 * {@link #image()} と同じ解決になる。
 *
 * <p>8.0系へ戻して得た結果は8.0での回帰確認にすぎず、8.4上での証拠にはならない。8.4の証拠はCIの既定値runで取る。
 *
 * <p>上書きする値も、repository名が {@code mysql} のimage（tag か digest だけ違うもの）にすること。Testcontainers 1.20.6 の
 * {@code MySQLContainer(String)} は起動前に {@code assertCompatibleWith("mysql")} を行うため、registry付きのmirror名
 * （例: {@code registry.local/mysql:8.4.13}）は互換性検査で拒否される。mirrorが必要になったら、この class に
 * {@code DockerImageName.parse(...).asCompatibleSubstituteFor("mysql")} を返すAPIを足して全testをそこへ寄せる
 * （test側で {@code asCompatibleSubstituteFor} を使うことは {@code MySqlTestImagesTest} が禁じている）。
 *
 * <p>containerは {@code new MySQLContainer<>(MySqlTestImages.image())}（または本classの戻り値だけを代入した変数）で作ること。
 * image名のliteral・連結・{@code DockerImageName}・無引数constructor（1.20.6 では {@code mysql:5.7.34}）は
 * {@code MySqlTestImagesTest} が {@code src/test/java} の構造検査で検出する。
 */
public final class MySqlTestImages {

    /** test全体のMySQL imageを上書きするsystem property。 */
    public static final String IMAGE_PROPERTY = "ses.test.mysql.image";

    /** {@link #IMAGE_PROPERTY} が無いときに参照する環境変数。 */
    public static final String IMAGE_ENV = "SES_TEST_MYSQL_IMAGE";

    /** 本番fresh-install testだけが参照する従来のsystem property（最優先の別名）。 */
    public static final String FRESH_INSTALL_IMAGE_PROPERTY = "ses.flyway.fresh-install.mysql-image";

    /** 既定imageの MySQL の版（既定imageは digest で指定するため、版はここに書く。表示と照合に使う）。 */
    public static final String DEFAULT_VERSION = "8.4.13";

    /**
     * 既定image。本番と同じ MySQL 8.4 LTS の {@value #DEFAULT_VERSION} を manifest list（index）の digest で固定する。
     * CI の証拠 step は sed でこの1行を読む（定義は1行に書く）。
     */
    public static final String DEFAULT_IMAGE = "mysql@sha256:a81d043930e51745522bd5c430961cf8286f0a23f0a9a2a6e0108f7ea71b0902";

    /** 既定imageの digest（{@code sha256:} から）。 */
    public static final String DEFAULT_DIGEST = DEFAULT_IMAGE.substring(DEFAULT_IMAGE.indexOf('@') + 1);

    /**
     * Docker・compose へ渡す file での既定imageの表記（tag と digest の両方。digest が優先され、tag は版を読む人のため）。
     * Testcontainers へは渡さない（{@code DockerImageName} が拒否する）。
     */
    public static final String DEFAULT_IMAGE_WITH_TAG = "mysql:" + DEFAULT_VERSION + "@" + DEFAULT_DIGEST;

    private MySqlTestImages() {
    }

    /** 実MySQL testが使うimage名を返す。 */
    public static String image() {
        return resolve(System::getProperty, System::getenv);
    }

    /** 本番fresh-install testが使うimage名を返す（{@value #FRESH_INSTALL_IMAGE_PROPERTY} が最優先）。 */
    public static String freshInstallImage() {
        return resolveFreshInstall(System::getProperty, System::getenv);
    }

    static String resolve(UnaryOperator<String> properties, UnaryOperator<String> environment) {
        String fromProperty = trimToNull(properties.apply(IMAGE_PROPERTY));
        if (fromProperty != null) {
            return fromProperty;
        }
        String fromEnvironment = trimToNull(environment.apply(IMAGE_ENV));
        return fromEnvironment != null ? fromEnvironment : DEFAULT_IMAGE;
    }

    static String resolveFreshInstall(UnaryOperator<String> properties, UnaryOperator<String> environment) {
        String alias = trimToNull(properties.apply(FRESH_INSTALL_IMAGE_PROPERTY));
        return alias != null ? alias : resolve(properties, environment);
    }

    /**
     * image名が Testcontainers の {@code MySQLContainer(String)} に渡せる表記かを Docker 無しで確かめる（渡せなければ
     * {@link IllegalArgumentException}・{@link IllegalStateException}）。{@code MySQLContainer} が起動の前に行う image 名の検査と
     * {@code mysql} との互換性の検査と同じ。{@code MySqlTestImagesTest} が既定値の表記の確認に使う（{@code DockerImageName} を
     * 使うのはこの class だけ）。
     */
    static void assertUsableByTestcontainers(String image) {
        org.testcontainers.utility.DockerImageName parsed = org.testcontainers.utility.DockerImageName.parse(image);
        parsed.assertValid();
        parsed.assertCompatibleWith(org.testcontainers.utility.DockerImageName.parse("mysql"));
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
