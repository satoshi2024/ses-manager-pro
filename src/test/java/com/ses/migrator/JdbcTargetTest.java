package com.ses.migrator;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/** 接続先の URL の検査（DB 不要）。決めた形だけを受け付け、期待の host・schema との不一致を接続の前に拒む。 */
class JdbcTargetTest {

    private static final String HOST = "ses-db.abc123.ap-northeast-1.rds.amazonaws.com";
    private static final String BASE = "jdbc:mysql://" + HOST + ":3306/ses_manager_db";
    private static final String GOOD = BASE + "?sslMode=VERIFY_IDENTITY";

    @TempDir
    Path work;

    @Test
    void 決めた形のURLは期待と一致すれば通る() throws Exception {
        Path store = Files.writeString(work.resolve("ca.p12"), "x");
        JdbcTarget target = JdbcTarget.parse(GOOD + "&useUnicode=true&characterEncoding=utf-8&serverTimezone=Asia/Tokyo"
                + "&connectTimeout=10000&tcpKeepAlive=true&trustCertificateKeyStoreUrl=" + store.toUri().toString().replace("%7E", "~")
                + "&trustCertificateKeyStoreType=PKCS12&trustCertificateKeyStorePassword=changeit", HOST, "ses_manager_db");

        assertThat(target.host()).isEqualTo(HOST);
        assertThat(target.schema()).isEqualTo("ses_manager_db");
        assertThat(target.trustStorePassword()).isEqualTo("changeit");
        assertThat(target.toString()).doesNotContain(HOST, "changeit");
        assertThat(JdbcTarget.parse("jdbc:mysql://" + HOST.toUpperCase() + "/ses_manager_db?sslMode=VERIFY_IDENTITY", HOST,
                "ses_manager_db").url()).as("port の省略と host の大文字は同じ接続先").contains("VERIFY_IDENTITY");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            // sslMode の欠落・弱い値・大文字小文字の違い
            "", "?sslMode=REQUIRED", "?sslMode=PREFERRED", "?sslMode=DISABLED", "?sslMode=VERIFY_CA", "?sslMode=verify_identity",
            "?sslmode=VERIFY_IDENTITY", "?useSSL=true", "?sslMode=",
            // 検査の後に効く値を変える書き方
            "?sslMode=VERIFY_IDENTITY#x", "?x=1#?sslMode=VERIFY_IDENTITY", "?sslMode=VERIFY_IDENTITY&sslMode=DISABLED",
            "?sslMode=VERIFY%5FIDENTITY", "?sslMode=VERIFY_IDENTITY&%61utoReconnect=true", "?sslMode=VERIFY_IDENTITY&",
            "?sslMode=VERIFY_IDENTITY& autoReconnect=true",
            // driver は値を URL decode する（「+」は空白になる）。検査した値と driver が使う値を同じにするため使わせない
            "?sslMode=VERIFY_IDENTITY&trustCertificateKeyStoreUrl=file:/a+b.p12",
            "?sslMode=VERIFY_IDENTITY&trustCertificateKeyStoreUrl=file:/ca.p12&trustCertificateKeyStorePassword=a+b",
            // 許さない属性
            "?sslMode=VERIFY_IDENTITY&autoReconnect=true", "?sslMode=VERIFY_IDENTITY&allowMultiQueries=true",
            "?sslMode=VERIFY_IDENTITY&user=root", "?sslMode=VERIFY_IDENTITY&password=x", "?sslMode=VERIFY_IDENTITY&useSSL=false",
            "?sslMode=VERIFY_IDENTITY&requireSSL=false", "?sslMode=VERIFY_IDENTITY&verifyServerCertificate=false",
            "?sslMode=VERIFY_IDENTITY&sessionVariables=sql_mode", "?sslMode=VERIFY_IDENTITY&forceConnectionTimeZoneToSession=true",
            "?sslMode=VERIFY_IDENTITY&dumpQueriesOnException=true", "?sslMode=VERIFY_IDENTITY&profileSQL=true",
            "?sslMode=VERIFY_IDENTITY&logger=com.mysql.cj.log.StandardLogger", "?sslMode=VERIFY_IDENTITY&traceProtocol=true",
            "?sslMode=VERIFY_IDENTITY&queryInterceptors=x.Y", "?sslMode=VERIFY_IDENTITY&useConfigs=maxPerformance",
            "?sslMode=VERIFY_IDENTITY&propertiesTransform=x.Y", "?sslMode=VERIFY_IDENTITY&allowLoadLocalInfile=true",
            "?sslMode=VERIFY_IDENTITY&socketTimeout=1000", "?sslMode=VERIFY_IDENTITY&allowPublicKeyRetrieval=true",
            "?sslMode=VERIFY_IDENTITY&serverTimezone=UTC", "?sslMode=VERIFY_IDENTITY&connectTimeout=0",
            // CA の file
            "?sslMode=VERIFY_IDENTITY&trustCertificateKeyStoreUrl=file:/no/such/file.p12",
            "?sslMode=VERIFY_IDENTITY&trustCertificateKeyStoreUrl=http://example.com/ca.p12",
            "?sslMode=VERIFY_IDENTITY&trustCertificateKeyStoreType=PKCS12",
            "?sslMode=VERIFY_IDENTITY&trustCertificateKeyStorePassword=changeit"})
    void 弱い通信や許さない属性のURLは終了code2で拒む(String query) {
        assertRejected(BASE + query, MigratorExit.USAGE);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "jdbc:mysql://a.example,b.example/ses_manager_db?sslMode=VERIFY_IDENTITY",
            "jdbc:mysql://user@a.example/ses_manager_db?sslMode=VERIFY_IDENTITY",
            "jdbc:mysql://user:secret-value@a.example/ses_manager_db?sslMode=VERIFY_IDENTITY",
            "jdbc:mysql://(host=a.example,port=3306)/ses_manager_db?sslMode=VERIFY_IDENTITY",
            "jdbc:mysql://address=(host=a.example)/ses_manager_db?sslMode=VERIFY_IDENTITY",
            "jdbc:mysql:loadbalance://a.example/ses_manager_db?sslMode=VERIFY_IDENTITY",
            "jdbc:mysql:replication://a.example/ses_manager_db?sslMode=VERIFY_IDENTITY",
            "jdbc:mysql+srv://a.example/ses_manager_db?sslMode=VERIFY_IDENTITY",
            "mysqlx://a.example/ses_manager_db?sslMode=VERIFY_IDENTITY",
            "jdbc:h2:mem:x", "jdbc:mysql:///ses_manager_db?sslMode=VERIFY_IDENTITY",
            "jdbc:mysql://a.example/?sslMode=VERIFY_IDENTITY", "jdbc:mysql://a.example/a/b?sslMode=VERIFY_IDENTITY",
            "jdbc:mysql://a.example:x/ses_manager_db?sslMode=VERIFY_IDENTITY", " " + GOOD, GOOD + "\n", "x"})
    void 複数のhostや認証情報を含むURLは終了code2で拒み値を出さない(String url) {
        assertRejected(url, MigratorExit.USAGE);
    }

    @Test
    void 期待のhostやschemaと違えば終了code3で拒む() {
        assertThat(failure(GOOD, "other.example", "ses_manager_db").exit()).isEqualTo(MigratorExit.TARGET_MISMATCH);
        assertThat(failure(GOOD, HOST, "ses_manager_db2").exit()).isEqualTo(MigratorExit.TARGET_MISMATCH);
        assertThat(failure(GOOD, HOST, "SES_MANAGER_DB").exit()).isEqualTo(MigratorExit.TARGET_MISMATCH);
        // port も比べる（省けば 3306）
        assertThat(failure(GOOD, HOST + ":3307", "ses_manager_db").exit()).isEqualTo(MigratorExit.TARGET_MISMATCH);
        assertThat(failure(GOOD.replace(":3306", ":3307"), HOST, "ses_manager_db").exit()).isEqualTo(MigratorExit.TARGET_MISMATCH);
        assertThat(failure(GOOD.replace(":3306", ":3307"), HOST + ":3307", "ses_manager_db")).isNull();
        assertThat(failure(GOOD.replace(":3306", ""), HOST + ":3306", "ses_manager_db")).isNull();
        // 期待の値が別の host の先頭や末尾に含まれるだけでは一致しない
        assertThat(failure("jdbc:mysql://" + HOST + ".evil.example/ses_manager_db?sslMode=VERIFY_IDENTITY", HOST, "ses_manager_db")
                .exit()).isEqualTo(MigratorExit.TARGET_MISMATCH);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "host:", "host:x", "host:123456", "user@host", "host/db", "a b", "-host", "host,other", "jdbc:mysql://host"})
    void 期待のhostの形の誤りは終了code2で拒む(String expected) {
        assertThat(failure(GOOD, expected, "ses_manager_db").exit()).isEqualTo(MigratorExit.USAGE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "mysql", "sys", "information_schema", "PERFORMANCE_SCHEMA", "a-b", "a.b", "a b", "`a`"})
    void 期待のschemaの形の誤りとsystemのschemaは終了code2で拒む(String expected) {
        assertThat(failure(GOOD, HOST, expected).exit()).isEqualTo(MigratorExit.USAGE);
    }

    private static void assertRejected(String url, MigratorExit exit) {
        MigratorException failure = failure(url, HOST, "ses_manager_db");
        assertThat(failure).as(url).isNotNull();
        assertThat(failure.exit()).as(url).isEqualTo(exit);
        assertThat(failure.getMessage()).doesNotContain("secret-value", HOST, "a.example");
    }

    @Test
    void hostの名前だけを比べる形に揃える() {
        assertThat(JdbcTarget.hostName("DB.Example:3307")).isEqualTo("db.example");
        assertThat(JdbcTarget.hostName("db.example")).isEqualTo("db.example");
        assertThat(JdbcTarget.hostName("user@db.example")).isNull();
    }

    private static MigratorException failure(String url, String host, String schema) {
        return catchThrowableOfType(() -> JdbcTarget.parse(url, host, schema), MigratorException.class);
    }
}
