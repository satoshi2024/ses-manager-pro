package com.ses.common.jdbc;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

class MySqlConnectionRulesTest {

    private static final String HOST = "jdbc:mysql://ses-db.abc.ap-northeast-1.rds.amazonaws.com:3306/ses_manager_db";
    private static final String URL = HOST + "?sslMode=VERIFY_IDENTITY&trustCertificateKeyStoreUrl=file:/app/rds-ca/rds-ca.p12"
            + "&trustCertificateKeyStoreType=PKCS12&trustCertificateKeyStorePassword=changeit&useUnicode=true&characterEncoding=utf-8"
            + "&serverTimezone=Asia/Tokyo";

    @ParameterizedTest
    @ValueSource(strings = {"", "&connectTimeout=10000", "&socketTimeout=60000", "&tcpKeepAlive=true", "&rewriteBatchedStatements=true",
            "&cachePrepStmts=true", "&allowMultiQueries=false", "&autoReconnect=no", "&allowPublicKeyRetrieval=false", "&useSSL=true"})
    void 暗号化と証明書の検証のある接続は通す(String extra) {
        assertThat(violations(URL + extra)).isEmpty();
        assertThat(violations(HOST.replace(":3306", "") + "?sslmode=verify_identity" + extra)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "?serverTimezone=Asia/Tokyo", "?sslMode=DISABLED", "?sslMode=PREFERRED", "?sslMode=REQUIRED", "?sslMode=VERIFY_CA",
            "?sslMode=", "?useSSL=true", "?useSSL=true&requireSSL=true&verifyServerCertificate=true", "?sslMode=VERIFY_IDENTITY&sslMode=DISABLED"})
    void sslModeがVERIFY_IDENTITYでなければ拒む(String query) {
        assertThat(violations(HOST + query)).contains("sslMode");
    }

    @ParameterizedTest
    @CsvSource({"useSSL=false, usessl", "requireSSL=false, requiressl", "verifyServerCertificate=false, verifyservercertificate",
            "allowPublicKeyRetrieval=true, allowpublickeyretrieval", "allowPublicKeyRetrieval=yes, allowpublickeyretrieval",
            "ALLOWPUBLICKEYRETRIEVAL=TRUE, allowpublickeyretrieval", "allowMultiQueries=true, allowmultiqueries",
            "allow%4DultiQueries=tr%75e, allowmultiqueries", "autoReconnect=true, autoreconnect",
            "autoReconnectForPools=true, autoreconnectforpools", "allowLoadLocalInfile=true, allowloadlocalinfile",
            "allowUrlInLocalInfile=true, allowurlinlocalinfile", "allowLoadLocalInfileInPath=/tmp, allowloadlocalinfileinpath",
            "autoDeserialize=true, autodeserialize", "sessionVariables=sql_mode='', sessionvariables",
            "queryInterceptors=x.Y, queryinterceptors", "exceptionInterceptors=x.Y, exceptioninterceptors",
            "connectionLifecycleInterceptors=x.Y, connectionlifecycleinterceptors", "socketFactory=x.Y, socketfactory",
            "socksProxyHost=proxy.example, socksproxyhost", "authenticationPlugins=x.Y, authenticationplugins",
            "defaultAuthenticationPlugin=mysql_clear_password, defaultauthenticationplugin",
            "serverRSAPublicKeyFile=/tmp/key, serverrsapublickeyfile", "logger=x.Y, logger", "profileSQL=true, profilesql",
            "dumpQueriesOnException=true, dumpqueriesonexception", "createDatabaseIfNotExist=true, createdatabaseifnotexist",
            "trustCertificateKeyStoreUrl=http://example/x.p12, trustcertificatekeystoreurl",
            "clientCertificateKeyStoreUrl=http://example/x.p12, clientcertificatekeystoreurl",
            "user=root, credentials", "password=x, credentials", "p%61ssword1=x, credentials"})
    void 検証を弱める属性と余分なことをさせる属性を拒む(String parameter, String violation) {
        String url = parameter.startsWith("trust") ? HOST + "?sslMode=VERIFY_IDENTITY&" + parameter : URL + "&" + parameter;
        assertThat(violations(url)).contains(violation);
    }

    @ParameterizedTest
    @ValueSource(strings = {"jdbc:mysql://root:x@ses-db:3306/ses?sslMode=VERIFY_IDENTITY", "jdbc:mysql://ses@ses-db/ses?sslMode=VERIFY_IDENTITY",
            "jdbc:mysql://h1:3306,h2:3306/ses?sslMode=VERIFY_IDENTITY", "jdbc:mysql://[h1,h2]/ses?sslMode=VERIFY_IDENTITY",
            "jdbc:mysql://address=(host=h1)(port=3306)/ses?sslMode=VERIFY_IDENTITY", "jdbc:mysql://(host=h1,user=root)/ses?sslMode=VERIFY_IDENTITY",
            "jdbc:mysql:loadbalance://h1,h2/ses?sslMode=VERIFY_IDENTITY", "jdbc:mysql:replication://h1,h2/ses?sslMode=VERIFY_IDENTITY",
            "jdbc:mysql+srv://db.example/ses?sslMode=VERIFY_IDENTITY", "jdbc:mysqlx://h1/ses?sslMode=VERIFY_IDENTITY"})
    void hostが1つの形でなければ拒む(String url) {
        assertThat(violations(url)).contains("host");
    }

    @Test
    void fragmentの後ろのsslModeを検査だけが読むことは無い() {
        assertThat(violations(HOST + "#?sslMode=VERIFY_IDENTITY")).contains("fragment");
        assertThat(violations(URL + "#x")).contains("fragment");
    }

    @Test
    void 変換と設定の一括と後から重ねる属性でも迂回できない() {
        assertThat(violations(URL + "&useConfigs=coldFusion")).isNotEmpty();
        assertThat(violations(URL + "&propertiesTransform=x.Y")).isNotEmpty();
        for (String[] property : List.of(new String[]{"sslMode", "DISABLED"}, new String[]{"sslmode", "PREFERRED"},
                new String[]{"allowPublicKeyRetrieval", "true"}, new String[]{"autoReconnect", "true"}, new String[]{"dnsSrv", "true"})) {
            Properties info = new Properties();
            info.setProperty(property[0], property[1]);
            assertThat(MySqlConnectionRules.violations(URL, info)).as(property[0]).isNotEmpty();
        }
    }

    /** 起動の前の読取りと backup の書込み静止の pool は URL だけで接続する。data-source-properties にだけ書いた検証では足りない。 */
    @Test
    void data_source_propertiesだけに書いた検証の設定では通さない() {
        Properties info = new Properties();
        info.setProperty("sslMode", "VERIFY_IDENTITY");
        assertThat(MySqlConnectionRules.violations(HOST, info)).containsExactly("sslMode");
        assertThat(MySqlConnectionRules.violations(URL, info)).isEmpty();
        // URL の弱い属性を、data-source-properties で打ち消しても通さない
        Properties off = new Properties();
        off.setProperty("allowPublicKeyRetrieval", "false");
        assertThat(MySqlConnectionRules.violations(URL + "&allowPublicKeyRetrieval=true", off)).contains("allowpublickeyretrieval");
    }

    @Test
    void MySQLのURLでなければ対象外と分かる() {
        assertThat(violations("jdbc:h2:mem:x;MODE=MySQL")).containsExactly(MySqlConnectionRules.NOT_MYSQL);
        for (String space : List.of(" ", "\t", "\n")) {
            assertThat(violations(space + "jdbc:mysqlx://h1/ses?sslMode=VERIFY_IDENTITY")).as("空白の後の MySQL の書き方は対象").doesNotContain(
                    MySqlConnectionRules.NOT_MYSQL);
        }
    }

    @Test
    void 違反にURLと値を含めない() {
        String text = String.join(" ", violations("jdbc:mysql://root:SecretValue1@ses-db.example/ses?password=SecretValue2&sessionVariables=SecretValue3"));
        assertThat(text).doesNotContain("SecretValue").doesNotContain("ses-db.example").doesNotContain("root");
    }

    private static List<String> violations(String url) {
        return MySqlConnectionRules.violations(url, new Properties());
    }
}
