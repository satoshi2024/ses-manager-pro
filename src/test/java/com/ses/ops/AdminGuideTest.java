package com.ses.ops;

import com.ses.config.OidcClientRegistrationConfiguration;
import com.ses.config.OidcSecurityProperties;
import com.ses.config.ProductionSecurityConfigurationValidator;
import com.ses.config.feature.Feature;
import com.ses.privacy.production.PrivacyProductionConfigurationValidator;
import com.ses.service.security.AccountLockService;
import com.ses.service.security.MfaService;
import com.ses.service.security.StepUpService;
import com.ses.service.security.UserActivationPurpose;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 納品物の管理者の手順書（{@code docs/delivery/admin-guide.md}。納品物では {@code manual/admin-guide.md}）が、画面の表示・開放単位の目録・
 * 役割・時間と人数の定数・single sign-on の設定と一致し、開発の用語と repository の path を含まず、納品物の組立てと AWS の手順書から
 * 参照されること。
 */
class AdminGuideTest {

    private static final Path GUIDE = Path.of("docs/delivery/admin-guide.md");
    private static final Path MESSAGES = Path.of("src/main/resources/messages.properties");
    private static final Path TEMPLATES = Path.of("src/main/resources/templates");
    private static final Path SCRIPTS = Path.of("src/main/resources/static/js");
    private static final Path ERROR_CONTROLLER = Path.of("src/main/java/com/ses/controller/CustomErrorController.java");
    private static final Path USER_LIST = Path.of("src/main/resources/templates/user/list.html");
    private static final Path MIGRATIONS = Path.of("src/main/resources/db/migration");
    private static final Path AWS_README = Path.of("infra/aws/README.md");
    private static final Path DELIVERY_README = Path.of("scripts/release/delivery/README.template.md");

    /** ASCII の英数字と {@code _} だけを語の文字とする境目（JDK の版で {@code \b} の意味が変わらないよう、明示する）。 */
    private static final String NOT_AFTER_WORD = "(?<![A-Za-z0-9_])";
    private static final String NOT_BEFORE_WORD = "(?![A-Za-z0-9_])";
    /** 組立てと検査（{@code scripts/release/assemble_delivery.py}・{@code inspect_delivery.py}。どちらも re.ASCII）の開発の用語の式と同じ。 */
    private static final Pattern DEV_TERMS = Pattern.compile("deploy-runbook|" + NOT_AFTER_WORD + "ENT-[A-Z]+-[A-Z0-9]|"
            + NOT_AFTER_WORD + "NF[0-9]{2}" + NOT_BEFORE_WORD + "|" + NOT_AFTER_WORD + "DG-[0-9]|" + NOT_AFTER_WORD + "SRE-[0-9]|"
            + NOT_AFTER_WORD + "DBA-[0-9]|\\.kiro" + NOT_BEFORE_WORD + "|" + NOT_AFTER_WORD + "recheck" + NOT_BEFORE_WORD);
    /** 組立ての repository の path の残りの式（re.ASCII）と同じ。 */
    private static final Pattern LEFTOVER = Pattern.compile(
            "(?<![A-Za-z0-9_/.-])(?:infra|ops|scripts|src|docs|tools|sql|\\.kiro|\\.github)/[A-Za-z0-9_.-]");

    private static final List<String> ROLES = List.of("管理者", "営業", "HR", "マネージャー", "要員");

    @Test
    void 機能の表は機能スイッチの一覧と環境変数と同じである() throws Exception {
        String guide = Files.readString(GUIDE);

        assertThat(guide).contains("### 6.1 " + Feature.values().length + " の機能");
        Matcher rows = Pattern.compile("(?m)^\\| ([^|]+) \\| [^|]+ \\| ([^|]+) \\| `([A-Z0-9_]+)` \\|$")
                .matcher(section(guide, "### 6.1 ", "### 6.2 "));
        Map<String, String> documented = new LinkedHashMap<>();
        Map<String, String> names = new LinkedHashMap<>();
        while (rows.find()) {
            documented.put(rows.group(3), rows.group(2).strip());
            names.put(rows.group(3), rows.group(1).strip());
        }
        Map<String, String> expected = new LinkedHashMap<>();
        for (Feature feature : Feature.values()) {
            expected.put(feature.environmentVariable(), feature.parent()
                    .map(parent -> names.getOrDefault(parent.environmentVariable(), parent.name())).orElse("—"));
        }
        assertThat(documented).as("環境変数・先に ON にする機能").containsExactlyEntriesOf(expected);
    }

    @Test
    void 括弧で示した画面の表示は全て実在する() throws Exception {
        String guide = Files.readString(GUIDE);
        String values = String.join("\n", messageValues().values());
        StringBuilder screens = new StringBuilder(Files.readString(ERROR_CONTROLLER));
        for (Path root : List.of(TEMPLATES, SCRIPTS)) {
            try (Stream<Path> files = Files.walk(root)) {
                for (Path file : files.filter(Files::isRegularFile).filter(p -> p.toString().endsWith(".html") || p.toString().endsWith(".js"))
                        .sorted().toList()) {
                    screens.append(Files.readString(file)).append('\n');
                }
            }
        }
        Matcher labels = Pattern.compile("「([^「」]*)」").matcher(guide);
        Set<String> missing = new TreeSet<>();
        int count = 0;
        while (labels.find()) {
            count++;
            String label = labels.group(1);
            List<String> parts = Stream.of(label.split("…")).filter(p -> !p.isBlank()).toList();
            // 「」だけ（括弧の使い方の説明）は表示ではない。
            boolean found = label.isEmpty() || !label.contains("\n") && !parts.isEmpty()
                    && (parts.stream().allMatch(values::contains) || parts.stream().allMatch(p -> screens.indexOf(p) >= 0));
            if (!found) {
                missing.add(label);
            }
        }
        assertThat(count).as("画面の表示を括弧で示している").isGreaterThan(100);
        assertThat(missing).as("画面に無い表示（改行を挟んだ表示を含む）").isEmpty();
    }

    @Test
    void 役割は利用者の画面の選択肢と同じである() throws Exception {
        String userList = Files.readString(USER_LIST);
        String modal = userList.substring(userList.indexOf("id=\"user-role\""));
        modal = modal.substring(0, modal.indexOf("</select>"));
        Matcher options = Pattern.compile("<option value=\"([^\"]+)\"").matcher(modal);
        List<String> choices = new ArrayList<>();
        while (options.find()) {
            choices.add(options.group(1));
        }
        assertThat(choices).as("利用者の登録の画面の「ロール」").containsExactlyElementsOf(ROLES);

        Map<String, String> messages = messageValues();
        assertThat(List.of(messages.get("user.role.admin"), messages.get("user.role.sales"), messages.get("user.role.hr"),
                messages.get("user.role.manager"))).containsExactlyElementsOf(ROLES.subList(0, 4));

        String roles = section(Files.readString(GUIDE), "### 1.2 ", "## 2. ");
        for (String role : ROLES) {
            assertThat(roles).as("1.2 の役割").contains("「" + role + "」");
        }
    }

    /** 管理者の人数・設定コードの有効な時間・再確認・ログインの停止・回復コードの後の制限は、code の定数と同じ数を書く。 */
    @Test
    void 人数と時間はcodeの定数と同じである() throws Exception {
        String guide = Files.readString(GUIDE);
        String roles = section(guide, "### 1.2 ", "## 2. ");
        assertThat(roles).contains("| 日常の管理者 | 「ロール」が「管理者」の口座。**" + constant("MIN_DAILY_ADMINISTRATORS") + " 名以上** |")
                .contains("**ちょうど " + (constant("BREAK_GLASS_ADMINISTRATORS") == 1 ? "1 つ" : "?") + "**")
                .contains("「管理者（標準）」か「個人情報の管理（管理者だけ）」の人。**" + PrivacyProductionConfigurationValidator.MIN_PRIVACY_ADMINISTRATORS + " 名以上**");
        assertThat(section(guide, "### 3.5 ", "## 4. ")).contains("日常の管理者が " + constant("MIN_DAILY_ADMINISTRATORS") + " 名を")
                .contains("が " + constant("BREAK_GLASS_ADMINISTRATORS") + " 件を")
                .contains("個人情報の管理者が " + PrivacyProductionConfigurationValidator.MIN_PRIVACY_ADMINISTRATORS + " 名")
                .contains("15 分を過ぎていると".replace("15", String.valueOf(StepUpService.WINDOW.toMinutes())));

        Map<String, String> messages = messageValues();
        String codes = section(guide, "### 5.1 ", "### 5.2 ");
        for (UserActivationPurpose purpose : UserActivationPurpose.values()) {
            String button = messages.get("user.security.purpose." + purpose.name());
            assertThat(button).as("設定コードの発行のボタン " + purpose).isNotBlank();
            String row = codes.lines().filter(line -> line.startsWith("| ") && line.contains("「" + button + "」")).findFirst().orElse("");
            assertThat(row).as("5.1 の表の " + button).contains("| " + purpose.lifetime().toHours() + " 時間 |");
        }
        assertThat(section(guide, "### 2.6 ", "### 2.7 "))
                .contains("コードは " + UserActivationPurpose.INITIAL.lifetime().toHours() + " 時間有効");
        assertThat(codes).contains(MfaService.RECOVERY_ENROLLMENT_RESTRICTION.toHours() + " 時間は確認コードの再入力が要る操作");
        assertThat(section(guide, "### 5.2 ", "### 5.3 "))
                .contains("パスワードを " + AccountLockService.MAX_FAILED + " 回誤ると、その口座のログインは " + AccountLockService.LOCK_MINUTES + " 分止まります");
        com.ses.config.PersistentSessionProperties sessions = new com.ses.config.PersistentSessionProperties();
        assertThat(guide).as("操作しない時間（#1527）").contains("| 画面がログインの画面に戻る | " + sessions.getIdleTimeoutMinutes()
                + " 分操作しないと、ログインは切れます（パスワードの方式では、「管理者」でない人は "
                + sessions.getEmployeeIdleTimeoutMinutes() / 60 + " 時間）。続けて使っていても、ログインから "
                + sessions.getMaxLifetimeHours() + " 時間で切れます。");
        // 5.5: 確認コードを省略できる日数・ロールと、見分け方の監査のコード（#1527）
        com.ses.config.RememberedDeviceProperties remembered = new com.ses.config.RememberedDeviceProperties();
        assertThat(section(guide, "### 5.5 ", "## 6. "))
                .contains(String.join("・", remembered.getRoles()) + "は、ログインの時の")
                .contains("- " + remembered.getDays() + " 日は、最後に確認コードを入れてログインした時から数えます。")
                .contains("`LOGIN_SUCCESS_REMEMBERED_DEVICE`").contains("`RememberedDeviceEnabled` を `false`");
    }

    /**
     * 8.1.4（対象外の明細を含む請求書の既存仕訳の直し方。#1682）: 振替額は対象外の額の全額とは限らない。返還の仕訳が修正前で
     * 非課税計上なら、その対象外の分は既に非課税の行から引かれているため、振替額 = 対象外の額 − 非課税で返還計上された対象外の額
     * になる（返還が修正後で対象外計上・返還が無い場合は差し引く分は無い）。「返還の有無を問わず全額を振り替える」と書くと
     * 非課税の残りが過少になるため、返還の税区分の確認と差引の式を書き、誤った全額振替の文言を書かないことを守る。
     */
    @Test
    void 対象外の既存仕訳の直し方は返還の税区分の確認と差引の振替額を書く() throws Exception {
        String section = section(Files.readString(GUIDE), "### 8.1.4 ", "## 8.2 ");
        assertThat(section).doesNotContain("返還が済んでいるかどうかは問いません")
                .doesNotContain("対象外の額の全額です");
        String compact = section.replaceAll("\\s+", "");
        // 返還の仕訳の税区分を確かめる手順があること
        assertThat(compact).containsPattern("返還[^。]{0,40}税区分[^。]{0,40}(確かめ|確認)");
        // 振替額の差引の式（非課税で返還計上された対象外の分を引く）があること
        assertThat(compact).containsPattern(
                "(非課税で[^。]{0,20}返還|非課税として[^。]{0,20}返還|非課税の行[^。]{0,20}返還"
                        + "|返還[^。]{0,30}非課税で計上|返還[^。]{0,30}非課税として計上)"
                        + "[^。]{0,80}(差し引|引いた|−|－)"
                        + "|対象外の額[^。]{0,10}(−|－)[^。]{0,20}非課税[^。]{0,20}返還");
    }

    @Test
    void システムの設定の表のキーは実在する() throws Exception {
        String seeds;
        try (Stream<Path> files = Files.list(MIGRATIONS)) {
            seeds = files.filter(p -> p.toString().endsWith(".sql")).sorted().map(AdminGuideTest::read).collect(Collectors.joining("\n"));
        }
        Matcher keys = Pattern.compile("(?m)^\\| `([a-z][a-z0-9.-]+)` \\|").matcher(section(Files.readString(GUIDE), "## 7. ", "## 8. "));
        int count = 0;
        while (keys.find()) {
            count++;
            assertThat(seeds).as("設定のキー " + keys.group(1)).contains("'" + keys.group(1) + "'");
        }
        assertThat(count).isGreaterThan(5);
    }

    @Test
    void 開発の用語とrepositoryのpathと内部の宛先と秘密を含まない() throws Exception {
        assertThat(DEV_TERMS.matcher("機能NF05を（ENT-AUTH-F1）手順はrecheckで番号DBA-4の").results().count()).as("日本語の隣の用語").isEqualTo(4);
        assertThat(DEV_TERMS.matcher("機能NF050を ANF05 rechecked x.kirocode").find()).isFalse();
        assertThat(LEFTOVER.matcher("手順はdocs/delivery/x.md").find()).as("日本語の直後の path").isTrue();

        String guide = Files.readString(GUIDE);
        assertThat(DEV_TERMS.matcher(guide).results().map(m -> m.group()).toList()).as("開発の用語").isEmpty();
        assertThat(LEFTOVER.matcher(guide).results().map(m -> m.group()).toList()).as("repository の path").isEmpty();
        assertThat(guide).doesNotContain("/api/").doesNotContain("admin123").doesNotContain("github").doesNotContain("GitHub")
                .doesNotContain("\r").doesNotStartWith(String.valueOf((char) 0xFEFF));
        byte[] raw = Files.readAllBytes(GUIDE);
        assertThat(new String(raw, StandardCharsets.UTF_8).getBytes(StandardCharsets.UTF_8)).as("UTF-8").isEqualTo(raw);
    }

    @Test
    void 納品物に入りAWSの手順書から参照される() throws Exception {
        assertThat(Files.readString(Path.of("scripts/release/assemble_delivery.py")))
                .contains("(\"docs/delivery/admin-guide.md\", \"manual/admin-guide.md\", \"document\"),")
                .contains("(\"docs/delivery/admin-guide.md\", \"manual/admin-guide.md\"),")
                .contains("(\"manual/\", ");
        assertThat(Files.readString(Path.of("scripts/release/inspect_delivery.py"))).contains("\"manual/admin-guide.md\"");
        String steps = section(Files.readString(DELIVERY_README), "## 2. 最初にすること", "## 3. ").replaceAll("\\s+", "");
        assertThat(steps).as("IdP の登録は AWS に作る前")
                .contains("loginの方式を`OIDC`にする時は、AWSに作る前に、`manual/admin-guide.md`（管理者の手順書）の4.1の値で、IdPにclientを登録する")
                .contains("`manual/admin-guide.md`（管理者の手順書）に従う");

        String aws = Files.readString(AWS_README);
        assertThat(section(aws, "### 3.7 ", "### 3.8 ")).contains("管理者の手順書（`docs/delivery/admin-guide.md`）の 2 章");
        String guide = Files.readString(GUIDE);
        assertThat(guide).startsWith("# 管理者の手順書").contains("製品の手順書");
        // 版上げの手順書への参照は、納品物に実際に入る path を指す
        assertThat(guide).contains("納品物の `cloudformation/upgrade.md`（以下、版上げの手順書）");
        assertThat(Files.readString(Path.of("scripts/release/assemble_delivery.py")))
                .contains("(\"infra/aws/upgrade.md\", \"cloudformation/upgrade.md\", \"document\"),");
        // AWS の手順書の 7.8 が「緊急の口座の準備」を指す。準備の期間（2 つの方式）と、その後（5.4）の受け皿がある
        assertThat(section(guide, "### 2.5 ", "### 2.6 ")).contains("**緊急の口座の準備**");
        assertThat(section(guide, "### 2.6 ", "### 2.7 ")).contains("**緊急の口座の準備**");
        assertThat(section(guide, "### 5.4 ", "## 6. ")).contains("**緊急の口座の準備（準備の期間の後）**");
    }

    /**
     * 緊急の口座: 「緊急の手続」の tab（起票・承認・終了と一覧）と、登録し直し（二人の確認・設定コードの時間）を画面の名前で書き、緊急の入口の
     * 緊急の口座の画面の印（盾は出る・ごみ箱は出ない）を画面と同じに書く。AWS の手順書の 7.8 は 5.4 の「緊急の手続」を指す。
     *
     * <p>登録し直しは、シングルサインオンの方式でも同じ画面で行う（利用者の決定 2026-12-08）。企業に渡す文書は、緊急の口座の登録し直しを
     * 「製品の提供元へ連絡」にしない（提供元は企業の AWS にも DB にも入れない）。</p>
     */
    @Test
    void 緊急の手続の章は画面の名前と登録し直しの時間をcodeと同じに書きAWSの手順書から指される() throws Exception {
        String guide = Files.readString(GUIDE);
        Map<String, String> messages = messageValues();
        String tab = messages.get("breakGlass.tab");
        String reset = messages.get("breakGlass.reset.title");
        String emergency = section(guide, "### 5.4 ", "## 6. ");
        assertThat(emergency).doesNotContain("提供元").doesNotContain("この画面から登録し直せません");
        assertThat(section(guide, "### 5.3 ", "### 5.4 ")).doesNotContain("提供元");
        assertThat(section(guide, "### 2.5 ", "### 2.6 ")).contains("5.4 の「" + reset + "」").doesNotContain("準備の期間にしかできません");
        assertThat(emergency).contains("**" + reset + "**（どちらの方式でも）").contains("渡された URL を開きます")
                .contains("`https://<PublicHostName>/activate`");
        assertThat(emergency).contains("「" + tab + "」の tab")
                .contains("「" + reset + "」").contains("「" + messages.get("breakGlass.create.button") + "」")
                .contains("「" + messages.get("breakGlass.approve.button") + "」").contains("「" + messages.get("breakGlass.close.button") + "」")
                .contains("「" + messages.get("breakGlass.cancel.button") + "」").contains("「" + messages.get("breakGlass.reset.submit") + "」")
                .contains("コードは " + UserActivationPurpose.BREAK_GLASS_RESET.lifetime().toHours() + " 時間有効")
                .contains("認証アプリの登録の解除（盾の印）").contains("利用者の削除のごみ箱の印も");
        for (String column : List.of("status", "requestedBy", "approvedBy", "reason", "until", "actions")) {
            assertThat(emergency).as("一覧の列 " + column).contains("「" + messages.get("breakGlass.col." + column) + "」");
        }
        assertThat(section(guide, "## 3. ", "### 3.1 ")).contains("「" + tab + "」");
        assertThat(section(guide, "### 5.3 ", "### 5.4 ")).contains("「" + reset + "」").doesNotContain("この版の画面では登録し直せません");
        // 2.6 の 5: 緊急の口座の保持者がするのは、本人の手順（3・4）。発行（1・2）は管理者が 1 で済ませている
        assertThat(section(guide, "### 2.6 ", "### 2.7 ")).contains("緊急の口座の保持者も、3・4 のとおりに").doesNotContain("1〜4 のとおりに");

        String aws = Files.readString(AWS_README);
        String section78 = section(aws, "### 7.8 ", "## 8. ");
        assertThat(section78).contains("製品の手順書の 5.4 の「" + tab + "」").contains("盾の印が出て、削除のごみ箱の印は出ません")
                .contains("「" + reset + "」").contains("`OIDC` でも `LOCAL` でも").doesNotContain("提供元")
                .contains("`OIDC` なら 2.5 の 4、`LOCAL` なら 2.6 の 5").contains("「緊急の口座の準備（準備の期間の後）」");
        // 7.6: 外部システムとの 2 つの機能は、parameter を変えた後に起動し直す（版上げの手順書が「README の 7.6 のとおり起動し直します」と指す）
        assertThat(section(aws, "### 7.6 ", "### 7.7 ")).contains("7.1 の 1 と 3 で起動し直します")
                .contains("受信と同じく 7.1 の 1 と 3 で起動し直します").doesNotContain("画面「機能の開放」");
    }

    /** 4.1 の IdP に登録する値は、OIDC の client の登録（code）と同じ。PKCE（S256）を常に送り、二段階認証の値の既定も同じ。 */
    @Test
    void シングルサインオンの章はIdPに登録する値とPKCEと二段階認証の値をcodeと同じに書く() throws Exception {
        OidcSecurityProperties properties = new OidcSecurityProperties();
        properties.setEnabled(true);
        properties.setIssuerUri("https://idp.example.com");
        properties.setAuthorizationUri("https://idp.example.com/authorize");
        properties.setTokenUri("https://idp.example.com/token");
        properties.setJwkSetUri("https://idp.example.com/jwks");
        properties.setUserInfoUri("https://idp.example.com/userinfo");
        properties.setClientId("guide-client");
        properties.setClientSecret("guide-secret");
        Method factory = OidcClientRegistrationConfiguration.class.getDeclaredMethod("oidcClientRegistrationRepository", OidcSecurityProperties.class);
        factory.setAccessible(true);
        ClientRegistrationRepository repository = (ClientRegistrationRepository) factory.invoke(new OidcClientRegistrationConfiguration(), properties);
        ClientRegistration registration = repository.findByRegistrationId(properties.getProviderRegistrationId());
        assertThat(registration).isNotNull();
        assertThat(registration.getClientSettings().isRequireProofKey()).as("PKCE を常に送る").isTrue();
        assertThat(registration.getAuthorizationGrantType()).isEqualTo(AuthorizationGrantType.AUTHORIZATION_CODE);
        assertThat(registration.getClientAuthenticationMethod()).isEqualTo(ClientAuthenticationMethod.CLIENT_SECRET_BASIC);

        String guide = Files.readString(GUIDE);
        String table = section(guide, "### 4.1 ", "### 4.2 ");
        String redirect = registration.getRedirectUri().replace("{baseUrl}", "https://<PublicHostName>")
                .replace("{registrationId}", registration.getRegistrationId());
        assertThat(table).contains("| redirect URI（ログインの戻り先） | `" + redirect + "` |")
                .contains("| scope | " + registration.getScopes().stream().map(s -> "`" + s + "`").collect(Collectors.joining("・")) + " |")
                .contains("| 許す流れ | authorization code |").contains("client secret basic");
        assertThat(registration.getScopes()).containsExactly("openid", "profile", "email");

        String compact = table.replaceAll("\\s+", "");
        assertThat(compact).contains("PKCE（方式は`S256`）").contains("`plain`に固定している時は、`S256`にするか、指定なし（任意）にします")
                .contains("知らない値（parameter）を拒む設定の時や、IdPの前にWAF").contains("実際のIdPを相手に1度ログインが成立することを確かめます")
                .contains("この登録は、AWSの手順書でAWSに作る前に行います");
        // 既定の値（集合。並びは比べない）
        Set<String> defaults = new TreeSet<>(new OidcSecurityProperties().getAcceptedMfaAmr());
        Matcher guideDefaults = Pattern.compile("`OidcAcceptedMfaAmr`に入れた値（空なら((?:`[a-z0-9]+`・?)+)）").matcher(compact);
        assertThat(guideDefaults.find()).as("4.1 の amr の既定").isTrue();
        assertThat(new TreeSet<>(List.of(guideDefaults.group(1).replace("`", "").split("・")))).isEqualTo(defaults);
        assertThat(compact).contains("`OidcAcceptedMfaAcr`に入れた値");
        assertThat(new OidcSecurityProperties().getAcceptedMfaAcr()).as("acr の既定は空").isEmpty();

        String troubles = section(guide, "## 9. ", "## 付録 A");
        assertThat(troubles).contains("IdP の登録を終えた後の最初のログインが成立しない").contains("`plain`")
                .contains("`OidcAcceptedMfaAmr`・`OidcAcceptedMfaAcr`").contains("`amr` か `acr`");
        Matcher awsDefaults = Pattern.compile("\\| `OidcAcceptedMfaAmr` \\| 空 \\| [^|]*空なら既定（`([a-z0-9,]+)`）").matcher(Files.readString(AWS_README));
        assertThat(awsDefaults.find()).as("AWS の手順書の amr の既定").isTrue();
        assertThat(new TreeSet<>(List.of(awsDefaults.group(1).split(",")))).isEqualTo(defaults);
    }

    /** 8.1.4: 修正前に計上された返還は対象外の分も非課税の行に入るため、直す額からその分を引く（PR #1701 低1）。 */
    @Test
    void 対象外の既存仕訳の直す額は非課税行で計上済みの返還分を引く() throws Exception {
        String section = section(Files.readString(GUIDE), "### 8.1.4 ", "## 8.2 ");
        assertThat(section)
                .contains("直す額 ＝ 元の請求書の対象外の額 − 非課税の行として計上済みの返還の対象外の額")
                .contains("返還が修正前に計上された場合: 振替の前は非課税の残りが 15,000 円、対象外の残りが 0 円です。"
                        + "直す額は 20,000 円 − 5,000 円 ＝ 15,000 円です")
                .contains("返還が修正後に計上された場合: 振替の前は非課税の残りが 20,000 円、対象外の残りが −5,000 円です。"
                        + "直す額は 20,000 円です")
                .contains("非課税の残りが 0 円、対象外の残りが 15,000 円になります")
                .doesNotContain("返還が済んでいるかどうかは問いません");
    }

    private static int constant(String name) throws ReflectiveOperationException {
        Field field = ProductionSecurityConfigurationValidator.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.getInt(null);
    }

    private static String section(String text, String start, String end) {
        // 見出しは行頭で探す（#### 7. のような下位見出しや本文中の参照を章と誤認しない）
        int from = text.indexOf("\n" + start);
        from = from >= 0 ? from + 1 : text.indexOf(start);
        assertThat(from).as(start).isNotNegative();
        int to = text.indexOf(end, from + start.length());
        assertThat(to).as(end).isGreaterThan(from);
        return text.substring(from, to);
    }

    /** {@code messages.properties} の値（行の最初の {@code =} の後ろを、escape を解かずにそのまま）。 */
    private static Map<String, String> messageValues() throws IOException {
        Map<String, String> values = new LinkedHashMap<>();
        for (String line : Files.readAllLines(MESSAGES, StandardCharsets.UTF_8)) {
            int eq = line.indexOf('=');
            if (!line.startsWith("#") && eq > 0) {
                values.put(line.substring(0, eq).strip(), line.substring(eq + 1));
            }
        }
        return values;
    }

    private static String read(Path path) {
        try {
            return Files.readString(path);
        } catch (IOException e) {
            throw new IllegalStateException(path.toString(), e);
        }
    }
}
