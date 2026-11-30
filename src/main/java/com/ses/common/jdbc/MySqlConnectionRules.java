package com.ses.common.jdbc;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 本番の業務の DB へ接続する JDBC URL の規則。通信の暗号化と接続先の証明書の検証（{@code sslMode=VERIFY_IDENTITY}）を求め、それを空にする・
 * server や driver へ余分なことをさせる設定を拒む。文字列だけでなく、Connector/J が URL と data-source-properties から展開した後の有効な属性
 * （{@link ConnectorJUrl#effectiveProperties}）で判定する（percent 符号化・{@code useConfigs}・{@code propertiesTransform} で迂回させない）。
 * 違反は決めた語と Connector/J の属性名だけで返し、URL と値を返さない。
 */
public final class MySqlConnectionRules {

    /** Connector/J が受け付けない URL（試験の H2 等）。この規則の対象ではない。 */
    public static final String NOT_MYSQL = "notMysql";

    private static final String SSL_MODE = "sslmode";
    private static final String REQUIRED_SSL_MODE = "VERIFY_IDENTITY";

    private static final Pattern MYSQL_LIKE = Pattern.compile("(?i)\\s*jdbc:(?:mysql|mariadb)");
    /** host は1つ・認証情報なし・{@code address=(...)} の形でない。 */
    private static final Pattern AUTHORITY = Pattern.compile(
            "(?i)jdbc:mysql://(?:[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?|\\[[0-9a-f:.]+])(?::[0-9]{1,5})?(?:/([^/?#]*))?(?:\\?(.*))?", Pattern.DOTALL);

    /** 有効（{@code false}・{@code no} 以外）なら拒む属性。 */
    private static final Set<String> FORBIDDEN_WHEN_ENABLED = Set.of("allowpublickeyretrieval", "allowmultiqueries", "autoreconnect",
            "autoreconnectforpools", "allowloadlocalinfile", "allowurlinlocalinfile", "autodeserialize", "profilesql",
            "dumpqueriesonexception", "logslowqueries", "autogeneratetestcasescript", "dnssrv", "createdatabaseifnotexist");
    /** 無効（{@code true}・{@code yes} 以外）なら拒む属性（{@code sslMode} の前の書き方）。 */
    private static final Set<String> FORBIDDEN_WHEN_DISABLED = Set.of("usessl", "requiressl", "verifyservercertificate");
    /** 在るだけで拒む属性（値に関係なく）。 */
    private static final Set<String> FORBIDDEN = Set.of("sessionvariables", "queryinterceptors", "exceptioninterceptors",
            "connectionlifecycleinterceptors", "socketfactory", "socksproxyhost", "propertiestransform", "useconfigs",
            "allowloadlocalinfileinpath", "authenticationplugins", "defaultauthenticationplugin", "disabledauthenticationplugins",
            "serverrsapublickeyfile", "logger", "profilereventhandler", "serverconfigcachefactory");
    /** URL に書かせない利用者と password（{@code spring.datasource.username}・{@code password} だけで渡す）。 */
    private static final Pattern CREDENTIAL = Pattern.compile("user|password[0-9]?");
    private static final Set<String> KEY_STORES = Set.of("trustcertificatekeystoreurl", "clientcertificatekeystoreurl");

    private MySqlConnectionRules() {
    }

    /**
     * 違反の一覧（空なら適合）。MySQL の URL でなければ {@link #NOT_MYSQL} だけを返す。
     *
     * <p><b>URL だけでも、data-source-properties を重ねた後でも、どちらも適合する時だけ通す。</b>業務の pool は重ねた後の属性で接続するが、
     * 起動の前の読取りと backup の書込み静止の pool は URL だけを使う。{@code sslMode} を data-source-properties にだけ書くと、そちらの接続が
     * 証明書を検証せずに利用者名と password を送る。</p>
     *
     * @param driverInfo Hikari が driver へ渡す data-source-properties（利用者と password を除く）
     */
    public static List<String> violations(String url, Properties driverInfo) {
        Set<String> violations = new TreeSet<>(judge(url, new Properties()));
        violations.addAll(judge(url, driverInfo));
        return List.copyOf(violations);
    }

    private static List<String> judge(String url, Properties driverInfo) {
        ConnectorJUrl kind = ConnectorJUrl.inspect(url, driverInfo);
        if (kind == ConnectorJUrl.NOT_CONNECTOR_J) {
            // MySQL の書き方なのに driver が受け付けない形（jdbc:mysqlx: 等）は、対象外ではなく host の違反にする
            return MYSQL_LIKE.matcher(url).lookingAt() ? List.of("host") : List.of(NOT_MYSQL);
        }
        Set<String> violations = new TreeSet<>();
        Matcher shape = AUTHORITY.matcher(url);
        if (!shape.matches()) {
            violations.add("host");
        } else {
            credentials(shape.group(2), violations);
        }
        if (url.indexOf('#') >= 0) {
            // driver は「#」から後ろを捨てる。後ろに書いた sslMode を検査だけが読むことが無いように、在るだけで拒む
            violations.add("fragment");
        }
        if (kind == ConnectorJUrl.MULTIPLE_HOSTS) {
            violations.add("multipleHosts");
            return List.copyOf(violations);
        }
        Map<String, String> effective = kind == ConnectorJUrl.SINGLE_HOST
                ? ConnectorJUrl.effectiveProperties(url, driverInfo).properties() : null;
        if (effective == null) {
            violations.add("unparsable");
            return List.copyOf(violations);
        }
        // driver は data-source-properties の名前の大文字小文字を揃えないため、同じ属性が別の書き方で2つ残り得る。1つでも違えば拒む
        boolean verified = false;
        boolean weakened = false;
        for (Map.Entry<String, String> property : effective.entrySet()) {
            String name = property.getKey() == null ? "" : property.getKey().toLowerCase(Locale.ROOT);
            String value = property.getValue() == null ? "" : property.getValue().strip();
            if (name.equals(SSL_MODE)) {
                boolean required = REQUIRED_SSL_MODE.equalsIgnoreCase(value);
                verified |= required;
                weakened |= !required;
            }
            if (FORBIDDEN.contains(name) || FORBIDDEN_WHEN_ENABLED.contains(name) && !off(value)
                    || FORBIDDEN_WHEN_DISABLED.contains(name) && !on(value)
                    || KEY_STORES.contains(name) && !value.startsWith("file:")) {
                violations.add(name);
            }
        }
        if (!verified || weakened) {
            violations.add("sslMode");
        }
        return List.copyOf(violations);
    }

    private static void credentials(String query, Set<String> violations) {
        for (String pair : query == null ? new String[0] : query.split("&")) {
            String name = pair.contains("=") ? pair.substring(0, pair.indexOf('=')) : pair;
            try {
                name = URLDecoder.decode(name, StandardCharsets.UTF_8);
            } catch (IllegalArgumentException malformed) {
                violations.add("unparsable");
            }
            if (CREDENTIAL.matcher(name.strip().toLowerCase(Locale.ROOT)).matches()) {
                violations.add("credentials");
            }
        }
    }

    private static boolean off(String value) {
        return value.equalsIgnoreCase("false") || value.equalsIgnoreCase("no");
    }

    private static boolean on(String value) {
        return value.equalsIgnoreCase("true") || value.equalsIgnoreCase("yes");
    }
}
