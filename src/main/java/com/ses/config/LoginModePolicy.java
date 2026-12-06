package com.ses.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;

/**
 * ログインの方式（{@link LoginMode}）の唯一の読み口（ENT-AUTH-F1 裁定1）。
 *
 * <ul>
 *   <li>prod は {@code LOGIN_MODE} が必須で、{@code app.security.oidc.enabled}・{@code local-login-enabled} は {@code application-prod.yml}
 *       が方式から導く。{@code OIDC_ENABLED}・{@code LOCAL_LOGIN_ENABLED} を配備の設定で与えると起動を拒む（半端な設定の防止。
 *       {@link #configurationProblems}）。</li>
 *   <li>dev・test は方式を設定しなくてよい（今までどおり2つの真偽で決まる）。設定した時は prod と同じく読む。</li>
 * </ul>
 */
@Component
public class LoginModePolicy {

    /** 方式から導く値（配備の設定で与えてはならない）。正規化した名前（英数字だけ・大文字）。 */
    static final Set<String> DERIVED_KEYS = Set.of("OIDCENABLED", "LOCALLOGINENABLED", "APPSECURITYOIDCENABLED",
            "APPSECURITYOIDCLOCALLOGINENABLED");
    /** 方式から導く表（application-prod.yml の {@code app.security.login-modes}）の正規化した接頭辞。 */
    static final String DERIVED_TABLE_PREFIX = "APPSECURITYLOGINMODES";
    /** LOCAL で残してよい OIDC の名前（tenant は全ての照合の正本）。 */
    static final Set<String> LOCAL_ALLOWED_OIDC_KEYS = Set.of("OIDCTENANTID", "APPSECURITYOIDCTENANTID",
            "APPSECURITYOIDCBREAKGLASSUSERNAMES", "APPSECURITYOIDCBREAKGLASSLOGINENABLED");
    private static final String JSON_VARIABLE = "SPRINGAPPLICATIONJSON";
    /** 方式の名前の正規形（{@code LOGIN_MODE} と {@code app.security.login-mode}）。 */
    static final Set<String> MODE_KEYS = Set.of("LOGINMODE", "APPSECURITYLOGINMODE");
    private static final ObjectMapper JSON = new ObjectMapper();

    private final Environment environment;
    private final Supplier<Map<String, String>> systemEnvironment;
    private final Supplier<Properties> systemProperties;

    @Autowired
    public LoginModePolicy(Environment environment) {
        this(environment, System::getenv, System::getProperties);
    }

    /** 試験用（環境変数と system property を差し替える）。 */
    public LoginModePolicy(Environment environment, Supplier<Map<String, String>> systemEnvironment,
                           Supplier<Properties> systemProperties) {
        this.environment = Objects.requireNonNull(environment, "environment");
        this.systemEnvironment = systemEnvironment;
        this.systemProperties = systemProperties;
    }

    /** 方式（設定が無い・正確でなければ null）。 */
    public LoginMode mode() {
        return LoginMode.parse(environment.getProperty(LoginMode.PROPERTY));
    }

    /** LOCAL の方式か。 */
    public boolean isLocal() {
        return mode() == LoginMode.LOCAL;
    }

    /** prod の LOCAL の方式か（全員が local の login で、管理の変更に直前の確認が要る。ENT-AUTH-F1 裁定7）。 */
    public boolean isLocalProduction() {
        return isProduction() && isLocal();
    }

    /** prod の profile か（{@code Environment.acceptsProfiles}）。 */
    public boolean isProduction() {
        return environment.acceptsProfiles(Profiles.of("prod"));
    }

    /**
     * prod の起動を拒む方式の設定の誤り（値は出さず、変数の名前だけ）。
     *
     * @param oidcEnabled       OIDC の実効値
     * @param localLoginEnabled 通常の local login の実効値
     */
    public List<String> configurationProblems(boolean oidcEnabled, boolean localLoginEnabled) {
        List<String> problems = new ArrayList<>();
        LoginMode mode = mode();
        if (mode == null) {
            problems.add("ログインの方式 " + LoginMode.VARIABLE + "（" + LoginMode.PROPERTY + "）に OIDC か LOCAL を正確に設定してください");
        }
        Set<String> derived = new TreeSet<>();
        Set<String> oidcInLocal = new TreeSet<>();
        for (String name : configuredNames()) {
            String key = nameKey(name);
            if (DERIVED_KEYS.contains(key) || key.startsWith(DERIVED_TABLE_PREFIX)) {
                derived.add(name);
            }
            if (mode == LoginMode.LOCAL && (key.startsWith("OIDC") || key.startsWith("APPSECURITYOIDC"))
                    && !LOCAL_ALLOWED_OIDC_KEYS.contains(key) && !DERIVED_KEYS.contains(key)) {
                oidcInLocal.add(name);
            }
        }
        if (!derived.isEmpty()) {
            problems.add("OIDC と local のログインの有効・無効はログインの方式（" + LoginMode.VARIABLE + "）から決まります。配備の設定から外してください: "
                    + String.join(",", derived));
        }
        if (!oidcInLocal.isEmpty()) {
            problems.add("ログインの方式が LOCAL の時は OIDC の設定（OIDC_TENANT_ID を除く）を置かないでください: " + String.join(",", oidcInLocal));
        }
        Set<String> aliases = modeAliases();
        if (!aliases.isEmpty()) {
            problems.add("ログインの方式は環境変数 " + LoginMode.VARIABLE + " だけで与えてください（別の綴り・SPRING_APPLICATION_JSON・system property では"
                    + "与えない。配備の照合が見るのは " + LoginMode.VARIABLE + " だけです）: " + String.join(",", aliases));
        }
        if (mode != null && (oidcEnabled != (mode == LoginMode.OIDC) || localLoginEnabled != (mode == LoginMode.LOCAL))) {
            problems.add("ログインの方式（" + mode + "）と OIDC・local のログインの実効値が食い違っています（他の出処で上書きしないでください）");
        }
        return problems;
    }

    /**
     * 方式の別名（ENT-AUTH-F1b P3-5）: 環境変数は {@code LOGIN_MODE} の綴りだけを受け、正規名 {@code APP_SECURITY_LOGIN_MODE} 等の別の綴りと、
     * system property・{@code SPRING_APPLICATION_JSON} の方式の名前（{@code LOGIN_MODE}・{@code app.security.login-mode}）は拒む。
     */
    private Set<String> modeAliases() {
        Set<String> aliases = new TreeSet<>();
        Map<String, String> env = systemEnvironment == null ? null : systemEnvironment.get();
        if (env != null) {
            for (Map.Entry<String, String> entry : env.entrySet()) {
                String key = nameKey(entry.getKey());
                if (MODE_KEYS.contains(key) && !LoginMode.VARIABLE.equals(entry.getKey())) {
                    aliases.add(entry.getKey());
                }
                if (JSON_VARIABLE.equals(key) && entry.getValue() != null) {
                    jsonKeys(entry.getValue()).stream().filter(name -> MODE_KEYS.contains(nameKey(name))).forEach(aliases::add);
                }
            }
        }
        Properties props = systemProperties == null ? null : systemProperties.get();
        if (props != null) {
            for (String name : props.stringPropertyNames()) {
                if (MODE_KEYS.contains(nameKey(name))) {
                    aliases.add(name);
                }
                if (JSON_VARIABLE.equals(nameKey(name)) && props.getProperty(name) != null) {
                    jsonKeys(props.getProperty(name)).stream().filter(key -> MODE_KEYS.contains(nameKey(key))).forEach(aliases::add);
                }
            }
        }
        return aliases;
    }

    /** 配備の設定の名前（環境変数・system property・SPRING_APPLICATION_JSON の key）。 */
    private Set<String> configuredNames() {
        Set<String> names = new TreeSet<>();
        Map<String, String> env = systemEnvironment == null ? null : systemEnvironment.get();
        if (env != null) {
            names.addAll(env.keySet());
            env.forEach((name, value) -> {
                if (JSON_VARIABLE.equals(nameKey(name)) && value != null) {
                    names.addAll(jsonKeys(value));
                }
            });
        }
        Properties props = systemProperties == null ? null : systemProperties.get();
        if (props != null) {
            for (String name : props.stringPropertyNames()) {
                names.add(name);
                if (JSON_VARIABLE.equals(nameKey(name)) && props.getProperty(name) != null) {
                    names.addAll(jsonKeys(props.getProperty(name)));
                }
            }
        }
        return names;
    }

    /** 名前の正規化（大文字にして英数字以外を除く。{@code validate-task-definition.ps1} の NameKey と同じ）。 */
    static String nameKey(String name) {
        return name == null ? "" : name.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
    }

    private static List<String> jsonKeys(String json) {
        List<String> keys = new ArrayList<>();
        try {
            collect(JSON.readTree(json), "", keys);
        } catch (Exception e) {
            return List.of();
        }
        return keys;
    }

    private static void collect(JsonNode node, String prefix, List<String> keys) {
        if (node != null && node.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> field = fields.next();
                collect(field.getValue(), prefix.isEmpty() ? field.getKey() : prefix + "." + field.getKey(), keys);
            }
        } else if (!prefix.isEmpty()) {
            keys.add(prefix);
        }
    }
}
