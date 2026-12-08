package com.ses.migrator;

import com.ses.common.jdbc.ConnectorJUrl;

import java.net.URI;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 接続先（{@code FLYWAY_URL}）。引数で受けた、接続するつもりの host（と port）・schema と一致することを確かめる。
 *
 * <p>URL は決めた形だけを受け付ける（fail-closed）。Connector/J の接続の属性は多く、SQL の文を log や例外へ出すもの
 * （{@code dumpQueriesOnException}・{@code profileSQL}・{@code logger}…）、文を作り替えるもの（{@code queryInterceptors}）、server の
 * 設定を session だけ変えて検査を空にするもの（{@code sessionVariables}）、複数の文を許すもの（{@code allowMultiQueries}）、
 * TLS の検証を弱めるものがあるため、許す名前と値だけを並べる。{@code sslMode=VERIFY_IDENTITY} は必須で、緩める手段は作らない。
 * driver は属性の値を URL decode する（「%」と「+」）ため、どちらの文字も使わせない（検査した値と driver が使う値を同じにする）。
 * URL・利用者名・値は message に出さない。</p>
 */
record JdbcTarget(String url, String host, String schema, String trustStorePassword) {

    static final String EXPECT_HOST = "expect-host";
    static final String EXPECT_SCHEMA = "expect-schema";
    static final String REQUIRED_SSL_MODE = "VERIFY_IDENTITY";
    private static final int DEFAULT_PORT = 3306;

    private static final String HOST_NAME = "[A-Za-z0-9](?:[A-Za-z0-9.-]*[A-Za-z0-9])?";
    /** host は1つだけ・認証情報なし・fragment なし・符号化なし。 */
    private static final Pattern URL = Pattern.compile(
            "jdbc:mysql://(" + HOST_NAME + ")(?::([0-9]{1,5}))?/([A-Za-z0-9_]{1,64})\\?([A-Za-z0-9_=&.:/~-]+)");
    private static final Pattern HOST = Pattern.compile("(" + HOST_NAME + ")(?::([0-9]{1,5}))?");
    private static final Pattern SCHEMA = Pattern.compile("[A-Za-z0-9_]{1,64}");
    private static final Set<String> SYSTEM_SCHEMAS = Set.of("mysql", "sys", "information_schema", "performance_schema");

    private static final String SSL_MODE = "sslMode";
    private static final String TRUST_STORE = "trustCertificateKeyStoreUrl";
    private static final String TRUST_STORE_TYPE = "trustCertificateKeyStoreType";
    private static final String TRUST_STORE_PASSWORD = "trustCertificateKeyStorePassword";

    /** 許す属性と値（名前の大文字小文字も一致させる）。 */
    private static final Map<String, Predicate<String>> ALLOWED = Map.of(
            SSL_MODE, REQUIRED_SSL_MODE::equals,
            TRUST_STORE, value -> value.startsWith("file:/"),
            TRUST_STORE_TYPE, Set.of("PKCS12", "JKS")::contains,
            TRUST_STORE_PASSWORD, value -> !value.isEmpty(),
            "serverTimezone", "Asia/Tokyo"::equals,
            "connectionTimeZone", "Asia/Tokyo"::equals,
            "useUnicode", "true"::equals,
            "characterEncoding", value -> Set.of("utf-8", "utf8").contains(value.toLowerCase(Locale.ROOT)),
            "connectTimeout", value -> value.matches("[1-9][0-9]{3,4}"),
            "tcpKeepAlive", "true"::equals);

    /** 命令の引数と環境変数から。 */
    static JdbcTarget of(MigratorContext context) throws MigratorException {
        String host = context.arguments().required(EXPECT_HOST);
        String schema = context.arguments().required(EXPECT_SCHEMA);
        JdbcTarget target = parse(context.environment().required(MigratorEnvironment.URL), host, schema);
        context.redactor().register(target.trustStorePassword());
        return target;
    }

    /**
     * URL を調べ、期待と照合する。URL と期待の値の形の誤りは {@link MigratorExit#USAGE}、期待との不一致は
     * {@link MigratorExit#TARGET_MISMATCH}。
     *
     * @param expectHost {@code host} か {@code host:port}（port を省くと 3306）
     */
    static JdbcTarget parse(String url, String expectHost, String expectSchema) throws MigratorException {
        Matcher expected = HOST.matcher(expectHost);
        if (!expected.matches()) {
            throw usage("--" + EXPECT_HOST + " は DB の host 名（3306 でなければ host:port）だけを書きます（利用者・空白を含めない）");
        }
        if (!SCHEMA.matcher(expectSchema).matches() || SYSTEM_SCHEMAS.contains(expectSchema.toLowerCase(Locale.ROOT))) {
            throw usage("--" + EXPECT_SCHEMA + " は接続する schema の名前だけを書きます");
        }
        Matcher matcher = URL.matcher(url);
        if (!matcher.matches()) {
            throw usage(MigratorEnvironment.URL + " の形が違います。jdbc:mysql://<host>:3306/<schema>?sslMode=VERIFY_IDENTITY の形で書きます"
                    + "（host は1つ。URL の中の利用者・password、「#」「%」「+」「,」「(」、空白は使えません）");
        }
        Map<String, String> parameters = parameters(matcher.group(4));
        if (!REQUIRED_SSL_MODE.equals(parameters.get(SSL_MODE))) {
            throw usage(MigratorEnvironment.URL + " に sslMode=VERIFY_IDENTITY が必要です（通信の暗号化と接続先の証明書の検証。弱い値は使えません）");
        }
        String trustStore = parameters.get(TRUST_STORE);
        if (trustStore == null && (parameters.containsKey(TRUST_STORE_TYPE) || parameters.containsKey(TRUST_STORE_PASSWORD))) {
            throw usage(MigratorEnvironment.URL + " の " + TRUST_STORE + " がありません");
        }
        if (trustStore != null && !readableFile(trustStore)) {
            throw usage(MigratorEnvironment.URL + " の " + TRUST_STORE + " の file がありません（image の中の path を file:/ で書きます）");
        }
        // driver 自身の解析でも、host が1つの通常の接続で、TLS の検証が有効なままであることを確かめる
        Properties none = new Properties();
        if (ConnectorJUrl.inspect(url, none) != ConnectorJUrl.SINGLE_HOST) {
            throw usage(MigratorEnvironment.URL + " は host が1つの MySQL の接続でなければなりません");
        }
        ConnectorJUrl.Effective effective = ConnectorJUrl.effectiveProperties(url, none);
        if (!effective.connectorJ() || effective.properties() == null
                || !REQUIRED_SSL_MODE.equals(effective.properties().get(SSL_MODE))) {
            throw usage(MigratorEnvironment.URL + " の sslMode を確かめられません");
        }
        if (!matcher.group(1).equalsIgnoreCase(expected.group(1)) || port(matcher.group(2)) != port(expected.group(2))) {
            throw new MigratorException(MigratorExit.TARGET_MISMATCH, MigratorEnvironment.URL + " の host か port が --"
                    + EXPECT_HOST + " と違います。接続先を確かめてください（DB には接続していません）");
        }
        if (!matcher.group(3).equals(expectSchema)) {
            throw new MigratorException(MigratorExit.TARGET_MISMATCH, MigratorEnvironment.URL + " の schema が --"
                    + EXPECT_SCHEMA + " と違います。接続先を確かめてください（DB には接続していません）");
        }
        return new JdbcTarget(url, expected.group(1), expectSchema, parameters.get(TRUST_STORE_PASSWORD));
    }

    /**
     * 同じ schema・同じ接続の設定（TLS の検証を含む）のまま、host だけを替えた接続先（DB を戻した後に、名前を変えて残した古い instance と比べる時）。
     *
     * @param option     引数の名前（message に出す）
     * @param hostOption {@code host} か {@code host:port}（port を省くと 3306）
     */
    JdbcTarget withHost(String option, String hostOption) throws MigratorException {
        Matcher other = HOST.matcher(hostOption);
        if (!other.matches()) {
            throw usage("--" + option + " は DB の host 名（3306 でなければ host:port）だけを書きます（利用者・空白を含めない）");
        }
        if (other.group(1).equalsIgnoreCase(host) && port(other.group(2)) == port()) {
            throw usage("--" + option + " が --" + EXPECT_HOST + " と同じです。比べる、もう1つの DB の host 名を書きます");
        }
        Matcher matcher = URL.matcher(url);
        if (!matcher.matches()) {
            throw new IllegalStateException("確かめた接続先の形が変わりました");
        }
        int end = matcher.group(2) == null ? matcher.end(1) : matcher.end(2);
        String replaced = "jdbc:mysql://" + other.group(1) + (other.group(2) == null ? "" : ":" + other.group(2)) + url.substring(end);
        return new JdbcTarget(replaced, other.group(1), schema, trustStorePassword);
    }

    /** 接続する port。 */
    int port() {
        Matcher matcher = URL.matcher(url);
        return port(matcher.matches() ? matcher.group(2) : null);
    }

    /** schema を選ばない接続（schema を作る前の master の接続だけ）。 */
    String serverUrl() {
        return url.replaceFirst("/" + schema + "\\?", "/?");
    }

    /** {@code host} か {@code host:port} の host（形が違えば {@code null}）。 */
    static String hostName(String text) {
        Matcher matcher = HOST.matcher(text);
        return matcher.matches() ? matcher.group(1).toLowerCase(Locale.ROOT) : null;
    }

    private static int port(String text) {
        return text == null ? DEFAULT_PORT : Integer.parseInt(text);
    }

    private static Map<String, String> parameters(String query) throws MigratorException {
        Map<String, String> parameters = new LinkedHashMap<>();
        Set<String> seen = new HashSet<>();
        for (String pair : query.split("&", -1)) {
            int equals = pair.indexOf('=');
            String name = equals < 0 ? pair : pair.substring(0, equals);
            Predicate<String> rule = ALLOWED.get(name);
            if (equals < 0 || rule == null) {
                // 名前は URL の一部で、書き間違いの値が混じり得るため出さない
                throw usage(MigratorEnvironment.URL + " に、この命令が受け付けない接続の設定があります。使えるのは "
                        + String.join("・", new TreeSet<>(ALLOWED.keySet())) + " だけです");
            }
            if (!seen.add(name)) {
                throw usage(MigratorEnvironment.URL + " に " + name + " が2回あります");
            }
            String value = pair.substring(equals + 1);
            if (!rule.test(value)) {
                throw usage(MigratorEnvironment.URL + " の " + name + " に使えない値があります");
            }
            parameters.put(name, value);
        }
        return parameters;
    }

    private static boolean readableFile(String location) {
        try {
            Path path = Path.of(URI.create(location));
            return Files.isRegularFile(path) && Files.isReadable(path);
        } catch (IllegalArgumentException | FileSystemNotFoundException | SecurityException invalid) {
            return false;
        }
    }

    /** 接続先の値を出力へ混ぜない。 */
    @Override
    public String toString() {
        return "JdbcTarget";
    }

    private static MigratorException usage(String message) {
        return new MigratorException(MigratorExit.USAGE, message);
    }
}
