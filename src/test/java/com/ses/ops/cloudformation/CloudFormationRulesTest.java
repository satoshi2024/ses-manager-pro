package com.ses.ops.cloudformation;

import com.ses.config.EmergencyAccessMode;
import com.ses.config.ProductionSecurityConfigurationValidator;
import com.ses.config.forwarded.ForwardedHeaderProductionValidator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static com.ses.ops.cloudformation.CfnFixtures.bootstrap;
import static com.ses.ops.cloudformation.CfnFixtures.emergency;
import static com.ses.ops.cloudformation.CfnFixtures.local;
import static com.ses.ops.cloudformation.CfnFixtures.steady;
import static com.ses.ops.cloudformation.CfnFixtures.with;
import static com.ses.ops.cloudformation.CfnTemplate.asMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * template の {@code Rules}（作成・更新の前の assertion）と parameter の制約が、正しい組を通し、誤った組を拒むこと。
 * CloudFormation の評価の代わりに、Rules の関数だけを評価する小さい部品（{@link CfnStack#ruleViolations()}）を使う。
 */
class CloudFormationRulesTest {

    @Test
    void 正しい組は通る() {
        for (Map<String, String> parameters : List.of(bootstrap(), steady(), with(steady(), "SchedulerEnabled", "true", "DesiredCount", "1"),
                with(bootstrap(), "DesiredCount", "1"), local(bootstrap()), local(steady()),
                with(steady(), emergency()), with(local(steady()), emergency()))) {
            assertThat(CfnFixtures.app(parameters).ruleViolations()).isEmpty();
            assertThat(CfnFixtures.app(parameters).parameterProblems()).isEmpty();
        }
        assertThat(CfnFixtures.data(Map.of()).ruleViolations()).isEmpty();
        assertThat(CfnFixtures.data(Map.of()).parameterProblems()).isEmpty();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "BreakGlassUsernames=emergency1|BreakGlassUsernames を空",
            "BootstrapExpiresAt=|BootstrapExpiresAt に期限",
            "SchedulerEnabled=true|SchedulerEnabled を false",
            "PrivacyTrustAnchorFile=/app/privacy-trust/trust.json;PrivacyTrustMaxDocumentAge=7d|PrivacyTrustAnchorFile を空",
            "BootstrapClientCidr=|BootstrapClientCidr に作業する端末の範囲",
            "ClientCidr=203.0.113.0/24;ClientCidr2=203.0.113.0/24|別々の範囲",
            "ClientCidr2=203.0.113.0/24;ClientCidr3=203.0.113.0/24|別々の範囲",
            "MailEnabled=true;MailFrom=ses@example.com|SmtpHost を書いて",
            "MailEnabled=true;SmtpHost=smtp.example.com|MailFrom を書いて",
            "FreeeEnabled=true;FreeeRedirectUri=https://ses.example.com/f|FreeeClientId を書いて",
            "FreeeEnabled=true;FreeeClientId=client|FreeeRedirectUri を書いて",
            "CalendarGoogleEnabled=true;CalendarGoogleRedirectUri=https://ses.example.com/g|CalendarGoogleClientId を書いて",
            "CalendarGoogleEnabled=true;CalendarGoogleClientId=g|CalendarGoogleRedirectUri を書いて",
            "CalendarMicrosoftEnabled=true;CalendarMicrosoftRedirectUri=https://ses.example.com/m|CalendarMicrosoftClientId を書いて",
            "CalendarMicrosoftEnabled=true;CalendarMicrosoftClientId=m|CalendarMicrosoftRedirectUri を書いて",
            "ClamavProxyServer=proxy.example.com|両方を書くか、両方を空",
            "ClamavProxyPort=3128|両方を書くか、両方を空",
            "AppSubnetA=subnet-0a1b00000000000a1|ALB の subnet と app の subnet は、別の物",
            "AppSubnetB=subnet-0a1b00000000000b2|ALB の subnet と app の subnet は、別の物"})
    void 初回の準備の間の誤った組は拒む(String changes, String message) {
        assertThat(CfnFixtures.app(changed(bootstrap(), changes)).ruleViolations()).hasSize(1).first().asString().contains(message);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "BreakGlassUsernames=|BreakGlassUsernames に緊急用の管理者",
            "ClientCidr=|ClientCidr に利用者の範囲",
            "ClientCidr=203.0.113.0/24;ClientCidr3=203.0.113.0/24|別々の範囲",
            "BootstrapExpiresAt=2026-12-01T18:00:00+09:00|BootstrapExpiresAt を空",
            "PrivacyTrustAnchorFile=/app/privacy-trust/trust.json|両方を書くか、両方を空",
            "PrivacyTrustMaxDocumentAge=7d|両方を書くか、両方を空",
            "FreeeEnabled=true;FreeeClientId=client|FreeeRedirectUri を書いて",
            "AppSubnetB=subnet-0a3b00000000000a1|AppSubnetA と AppSubnetB は、別の AZ"})
    void 通常の運用の誤った組は拒む(String changes, String message) {
        assertThat(CfnFixtures.app(changed(steady(), changes)).ruleViolations()).hasSize(1).first().asString().contains(message);
    }

    /** ALB の 2 つの subnet が同じ AZ だと、もう片方の AZ の app に届かないことも一緒に示す。 */
    @Test
    void ALBの2つのsubnetが同じAZの組は拒む() {
        assertThat(CfnFixtures.app(with(steady(), "AlbSubnetB", CfnFixtures.DB_A)).ruleViolations()).hasSize(2)
                .anyMatch(text -> text.contains("AlbSubnetA と AlbSubnetB は、別の AZ")).anyMatch(text -> text.contains("ALB の subnet と同じ AZ"));
    }

    @Test
    void 段階と合わない組は1つの規則でまとめて示す() {
        // Bootstrap のつもりの値のまま Steady にした・その逆
        assertThat(CfnFixtures.app(with(bootstrap(), "Phase", "Steady")).ruleViolations()).hasSize(3);
        assertThat(CfnFixtures.app(with(steady(), "Phase", "Bootstrap", "SchedulerEnabled", "true")).ruleViolations()).hasSize(4);
    }

    @Test
    void 別のVPCのsubnetは拒む() {
        CfnStack app = CfnFixtures.app(steady());
        app.awsAttribute(CfnFixtures.APP_B, "VpcId", "vpc-0bbbbbbbbbbbbbbbb");
        assertThat(app.ruleViolations()).hasSize(1).first().asString().contains("VpcId に選んだ VPC");

        CfnStack data = CfnFixtures.data(Map.of());
        data.awsAttribute(CfnFixtures.DB_A, "VpcId", "vpc-0bbbbbbbbbbbbbbbb");
        assertThat(data.ruleViolations()).hasSize(1).first().asString().contains("VpcId に選んだ VPC");
        assertThat(CfnFixtures.data(Map.of("DbSubnetB", CfnFixtures.DB_A)).ruleViolations()).hasSize(1).first().asString().contains("別の AZ");
        assertThat(CfnFixtures.data(Map.of("AppSubnetB", CfnFixtures.APP_A)).ruleViolations()).hasSize(1).first().asString().contains("別の AZ");
    }

    /** ALB の AZ に無い AZ の app は、入口から届かず不健康のままになる。app の subnet は、EFS の口がある 10-data の物だけ。 */
    @Test
    void appのAZはALBのAZに含まれ10dataのsubnetだけを使う() {
        for (String subnet : List.of(CfnFixtures.APP_A, CfnFixtures.APP_B)) {
            CfnStack stack = CfnFixtures.app(steady());
            stack.awsAttribute(subnet, "AvailabilityZone", "ap-northeast-1d");
            assertThat(stack.ruleViolations()).hasSize(1).first().asString().contains("ALB の subnet と同じ AZ");
        }
        // A と B の AZ の組合せが ALB と逆でも、両方の AZ に ALB があるので受け付ける
        CfnStack crossed = CfnFixtures.app(steady());
        crossed.awsAttribute(CfnFixtures.APP_A, "AvailabilityZone", "ap-northeast-1c");
        crossed.awsAttribute(CfnFixtures.APP_B, "AvailabilityZone", "ap-northeast-1a");
        assertThat(crossed.ruleViolations()).isEmpty();
        CfnStack other = CfnFixtures.app(with(steady(), "AppSubnetA", CfnFixtures.DB_A));
        assertThat(other.ruleViolations()).isEmpty();
        assertThatThrownBy(() -> other.properties("Service")).as("10-data と違う subnet は、出力が無いので作れない").hasMessageContaining("export");
    }

    /** ALB の Scheme は、変えると target group が 2 つの ALB に付くことになり失敗する。 */
    @Test
    void 作った後に変えられないparameterは説明に書く() {
        Map<String, Object> app = CfnTemplate.load("30-app").section("Parameters");
        Map<String, Object> data = CfnTemplate.load("10-data").section("Parameters");
        for (String name : List.of("VpcId", "AppSubnetA", "AppSubnetB")) {
            assertThat(String.valueOf(asMap(data.get(name)).get("Description"))).as(name).contains("作った後は変え");
        }
        assertThat(String.valueOf(asMap(app.get("AlbScheme")).get("Description"))).contains("作った後は変えられません").doesNotContain("変えると ALB が作り直し");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "AppImageDigest|latest", "AppImageDigest|sha256:ABC", "MigratorImageDigest|1.0.0", "ClamavImageDigest|sha256:",
            "PublicHostName|https://ses.example.com", "PublicHostName|SES.example.com", "PublicHostName|localhost",
            "CertificateArn|arn:aws:iam::123456789012:server-certificate/x",
            "DesiredCount|2", "Phase|Prod", "SchedulerEnabled|yes",
            "BootstrapExpiresAt|2026-12-01 18:00", "BootstrapExpiresAt|2026-12-01T18:00:00", "BootstrapExpiresAt|tomorrow",
            "BreakGlassUsernames|one,two", "BreakGlassUsernames|one,two,three", "BreakGlassUsernames|one, two", "BreakGlassUsernames|same,same",
            "BreakGlassUsernames|one,", "BreakGlassUsernames|admin", "BreakGlassUsernames|Admin", "BreakGlassUsernames|' one'",
            "AlbSubnetCidrs|0.0.0.0/0", "AlbSubnetCidrs|10.0.0.0/8", "AlbSubnetCidrs|127.0.0.1/32", "AlbSubnetCidrs|203.0.113.0/24",
            "AlbSubnetCidrs|10.80.0.0/24, 10.80.1.0/24", "AlbSubnetCidrs|10.80.0.0/24,", "AlbSubnetCidrs|10.80.0.0/28",
            "OidcIssuerUri|http://login.example.com", "OidcIssuerUri|https://user:pass@login.example.com", "OidcTokenUri|https://a b.example.com",
            "OidcAcceptedMfaAmr|pwd", "OidcAcceptedMfaAmr|mfa,PWD", "OidcAcceptedMfaAmr|otp,wia,mfa", "OidcAcceptedMfaAcr|0",
            "OidcAcceptedMfaAcr|1,0", "MetricsScraperUsername|admin", "MetricsScraperUsername|Admin", "MetricsScraperCidr|0.0.0.0/0",
            "ClientCidr|0.0.0.0/1", "ClientCidr|any",
            "BootstrapClientCidr|0.0.0.0/0", "BootstrapClientCidr|10.0.0.0/8", "BootstrapClientCidr|203.0.113.0/23", "BootstrapClientCidr|any", "SmtpPort|0", "ClamavPrivateMirror|database.clamav.net",
            "ClamavPrivateMirror|https://Mirror.CLAMAV.net", "ClamavMaxSignatureAgeHours|0", "ClamavMaxSignatureAgeHours|169",
            "PrivacyTrustAnchorFile|/app/config/trust.json", "PrivacyTrustAnchorFile|/app/privacy-trust/../config/x", "PrivacyTrustMaxDocumentAge|30",
            "QuiesceDisabledTicket|chg-1", "TaskSize|Small", "AlbScheme|public", "ForwardedHeaderRuleAction|ALLOW", "FreeeRedirectUri|http://ses.example.com/f",
            "LoginMode|''", "LoginMode|oidc", "LoginMode|SAML", "RememberedDeviceEnabled|''", "RememberedDeviceEnabled|no", "EmergencyAccessTicket|ab", "EmergencyAccessTicket|CHG 1234", "EmergencyAccessTicket|CHG-1234?",
            "EmergencyAccessTicket|abcdefghijabcdefghijabcdefghijabcdefghijabcdefghijabcde", "EmergencyAccessExpiresAt|2026-12-01T18:00:00Z",
            "EmergencyAccessExpiresAt|2026-12-01T18:00:00+00:00", "EmergencyAccessExpiresAt|2026-12-01 18:00:00+09:00", "EmergencyAccessExpiresAt|2026-12-01T18+09:00",
            "EmergencyAccessExpiresAt|2026-12-01T18:00:00.1234567890+09:00", "EmergencyAccessExpiresAt|tomorrow"})
    void 誤った形のparameterは拒む(String name, String value) {
        Map<String, Object> definition = asMap(CfnTemplate.load("30-app").section("Parameters").get(name));

        assertThat(CfnStack.parameterProblem(definition, value)).as("%s=%s", name, value).isNotNull();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "BootstrapExpiresAt|2026-12-01T18:00:00+09:00", "BootstrapExpiresAt|2026-12-01T09:00:00Z", "BreakGlassUsernames|a.b_c-d", "BreakGlassUsernames|emergency-admin",
            "AlbSubnetCidrs|10.0.0.0/24", "AlbSubnetCidrs|100.64.0.0/20,172.31.0.0/16,192.168.10.0/27", "OidcAcceptedMfaAmr|mfa,otp,hwk",
            "OidcAcceptedMfaAcr|10", "OidcAcceptedMfaAcr|https://example.com/acr/mfa", "MetricsScraperUsername|administrator-metrics",
            "ClamavPrivateMirror|https://mirror.example.com", "ClamavMaxSignatureAgeHours|1", "ClamavMaxSignatureAgeHours|99",
            "ClamavMaxSignatureAgeHours|168", "OidcIssuerUri|https://login.example.com", "OidcIssuerUri|https://login.example.com:8443/a/b/",
            "PublicHostName|ses.internal.example.com", "ClientCidr|10.0.0.0/8", "ClientCidr|''",
            "BootstrapClientCidr|203.0.113.10/32", "BootstrapClientCidr|203.0.113.0/24", "OidcIssuerUri|''", "OidcUserInfoUri|''", "LoginMode|OIDC",
            "LoginMode|LOCAL", "EmergencyAccessTicket|''", "EmergencyAccessTicket|CHG-1234", "EmergencyAccessTicket|INC#12/a:b.c_d",
            "EmergencyAccessTicket|abcdefghijabcdefghijabcdefghijabcdefghijabcdefghijabcd", "EmergencyAccessExpiresAt|''",
            "EmergencyAccessExpiresAt|2026-12-01T18:00+09:00", "EmergencyAccessExpiresAt|2026-12-01T18:00:00+09:00",
            "EmergencyAccessExpiresAt|2026-12-01T18:00:00.123456789+09:00"})
    void 正しい形のparameterは通る(String name, String value) {
        Map<String, Object> definition = asMap(CfnTemplate.load("30-app").section("Parameters").get(name));

        assertThat(CfnStack.parameterProblem(definition, value)).as("%s=%s", name, value).isNull();
    }

    @ParameterizedTest
    @CsvSource({"10.80.0.0/16,true", "172.31.0.0/21,true", "192.168.0.0/16,true", "100.64.0.0/20,true",
            "8.8.0.0/16,false", "10.0.0.0/8,false", "10.0.0.0/22,false", "10.0.0.1/16,false", "172.32.0.0/16,false", "198.19.0.0/16,false"})
    void networkの範囲は信頼してよい範囲だけでsubnetを切れる(String cidr, boolean accepted) {
        Map<String, Object> definition = asMap(CfnTemplate.load("00-network").section("Parameters").get("VpcCidr"));

        assertThat(CfnStack.parameterProblem(definition, cidr) == null).isEqualTo(accepted);
        if (accepted) {
            CfnStack network = CfnFixtures.network(Map.of("VpcCidr", cidr));
            network.template().resources().keySet().stream().filter(network::created).forEach(network::properties);
            String trusted = String.valueOf(asMap(network.outputs().get("AlbSubnetCidrs")).get("Value"));
            // 出力をそのまま 30-app に写せて、app の起動時の検査も通る
            assertThat(CfnFixtures.app(with(steady(), "AlbSubnetCidrs", trusted)).parameterProblems()).isEmpty();
            assertThat(trustedProxyProblems(trusted)).isEmpty();
        }
    }

    /** 信頼する範囲・IdP の URL・多要素の値は、app の起動時の検査が通す値だけを parameter が通す（原本は code の側）。 */
    @Test
    void parameterの制約はappの起動時の検査と矛盾しない() {
        assertThat(trustedProxyProblems("10.80.0.0/24,10.80.1.0/24")).isEmpty();
        assertThat(trustedProxyProblems("203.0.113.0/24")).as("検査の呼出しが働いている").isNotEmpty();
        Map<String, Object> parameters = CfnTemplate.load("30-app").section("Parameters");
        @SuppressWarnings("unchecked")
        Set<String> amr = (Set<String>) ReflectionTestUtils.getField(ProductionSecurityConfigurationValidator.class, "NON_MULTI_FACTOR_AMR");
        @SuppressWarnings("unchecked")
        Set<String> acr = (Set<String>) ReflectionTestUtils.getField(ProductionSecurityConfigurationValidator.class, "NON_MULTI_FACTOR_ACR");
        assertThat(amr).isNotEmpty().allSatisfy(value -> {
            assertThat(CfnStack.parameterProblem(asMap(parameters.get("OidcAcceptedMfaAmr")), value)).as(value).isNotNull();
            assertThat(CfnStack.parameterProblem(asMap(parameters.get("OidcAcceptedMfaAmr")), "mfa," + value + ",otp")).as(value).isNotNull();
        });
        assertThat(acr).isNotEmpty().allSatisfy(value ->
                assertThat(CfnStack.parameterProblem(asMap(parameters.get("OidcAcceptedMfaAcr")), value)).as(value).isNotNull());
    }

    /** login の方式: OIDC は IdP の 5 つの URL が全て要り、LOCAL は Oidc で始まる 7 つを全て空にする。方式に既定は無い。 */
    @Test
    void loginの方式とIdPの項目の組を確かめる() {
        assertThat(asMap(CfnTemplate.load("30-app").section("Parameters").get("LoginMode"))).doesNotContainKey("Default")
                .containsEntry("AllowedValues", List.of("OIDC", "LOCAL"));
        for (String name : List.of("OidcIssuerUri", "OidcAuthorizationUri", "OidcTokenUri", "OidcJwkSetUri", "OidcUserInfoUri")) {
            assertThat(CfnFixtures.app(with(steady(), name, "")).ruleViolations()).as(name).hasSize(1).first().asString().contains("5 つの URL");
        }
        for (String name : CfnFixtures.OIDC_PARAMETERS) {
            String value = name.startsWith("OidcAcceptedMfa") ? "mfa" : "https://login.example.com";
            assertThat(CfnFixtures.app(with(local(steady()), name, value)).ruleViolations()).as(name).hasSize(1).first().asString()
                    .contains("7 つの parameter を全て空");
        }
        // OIDC の組のまま LOCAL にしても、IdP の値は app に渡らない（その前に template が拒む）
        assertThat(CfnFixtures.app(with(steady(), "LoginMode", "LOCAL")).ruleViolations()).hasSize(1);
        assertThat(CfnFixtures.app(with(local(bootstrap()), "LoginMode", "OIDC")).ruleViolations()).hasSize(1).first().asString().contains("5 つの URL");
    }

    /** 緊急の入口: 期限と変更の番号は両方か、どちらも空。初回の準備の間は開けない。形は app の起動時の検査と同じ。 */
    @Test
    void 緊急の入口の2つのparameterは両方か空でSteadyの時だけ() {
        String[] open = emergency();
        assertThat(CfnFixtures.app(with(steady(), open[0], open[1])).ruleViolations()).hasSize(1).first().asString().contains("両方を書くか、両方を空");
        assertThat(CfnFixtures.app(with(steady(), open[2], open[3])).ruleViolations()).hasSize(1).first().asString().contains("両方を書くか、両方を空");
        assertThat(CfnFixtures.app(with(bootstrap(), open)).ruleViolations()).hasSize(1).first().asString().contains("Phase が Bootstrap の間は、EmergencyAccess");
        assertThat(CfnFixtures.app(with(steady(), open)).ruleViolations()).isEmpty();
        Map<String, Object> parameters = CfnTemplate.load("30-app").section("Parameters");
        Pattern ticket = (Pattern) ReflectionTestUtils.getField(EmergencyAccessMode.class, "TICKET_PATTERN");
        for (String value : List.of("ab", "abc", "CHG-1234", "INC#12/a:b.c_d", "a".repeat(EmergencyAccessMode.MAX_TICKET_LENGTH),
                "a".repeat(EmergencyAccessMode.MAX_TICKET_LENGTH + 1), "CHG 1", "CHG-1234!", "日本")) {
            assertThat(CfnStack.parameterProblem(asMap(parameters.get("EmergencyAccessTicket")), value) == null).as(value)
                    .isEqualTo(ticket.matcher(value).matches());
        }
        // 期限: CloudFormation が通す形は、app が読める（OffsetDateTime.parse）日本時間の時刻と同じ。打ち間違いは作成・更新の前に拒む
        Map<String, Object> expires = asMap(parameters.get("EmergencyAccessExpiresAt"));
        for (String value : List.of("2026-01-31T18:00:00+09:00", "2026-01-31T18:00+09:00", "2026-12-31T23:59:59+09:00", "2026-01-01T00:00:00+09:00",
                "2026-10-09T09:09:09+09:00", "2026-01-31T18:00:00.5+09:00", "2026-01-31T18:00:00.123456789+09:00", "2028-02-29T12:00+09:00",
                "2026-01-31T19:59:59+09:00", "2026-11-30T20:30+09:00",
                // 不正
                "2026-13-01T18:00:00+09:00", "2026-00-10T18:00:00+09:00", "2026-01-32T18:00:00+09:00", "2026-01-00T18:00:00+09:00",
                "2026-01-40T18:00:00+09:00", "2026-01-31T24:00:00+09:00", "2026-01-31T30:00:00+09:00", "2026-01-31T18:60:00+09:00",
                "2026-01-31T18:00:60+09:00", "2026-01-31T18:00:00.1234567890+09:00", "2026-1-31T18:00:00+09:00", "2026-01-31 18:00:00+09:00",
                "2026-01-31T18+09:00", "2026-01-31T18:00:00", "2026-01-31T09:00:00Z", "2026-01-31T18:00:00+08:00", "2026-01-31T18:00:00-09:00",
                "26-01-31T18:00:00+09:00", " 2026-01-31T18:00:00+09:00", "2026-01-31T18:00:00+09:00\n")) {
            assertThat(CfnStack.parameterProblem(expires, value) == null).as(value).isEqualTo(readsAsJapanTime(value));
        }
        // 月ごとの日数は形では見ない（CloudFormation は通し、app の起動が拒む。README 7.8 の 2 の 1 行で、作業の前に確かめる）
        for (String value : List.of("2026-02-30T18:00:00+09:00", "2026-04-31T18:00:00+09:00", "2027-02-29T18:00:00+09:00")) {
            assertThat(CfnStack.parameterProblem(expires, value)).as(value).isNull();
            assertThat(readsAsJapanTime(value)).as(value).isFalse();
        }
        assertThat(CfnStack.parameterProblem(expires, "")).isNull();
    }

    /** app（{@code EmergencyAccessMode}）が読める日本時間（+09:00）の時刻で、前後に空白が無いか（app は空白を除いて読むが、CloudFormation では書かせない）。 */
    private static boolean readsAsJapanTime(String value) {
        try {
            return value.equals(value.strip()) && OffsetDateTime.parse(value).getOffset().equals(ZoneOffset.ofHours(9));
        } catch (DateTimeParseException refused) {
            return false;
        }
    }

    /** 作成の前に拒む規則は、どれか 1 つの組で実際に拒む（条件が決して成り立たない規則が無い）。 */
    @Test
    void 全てのassertionが実際に拒む組を持つ() {
        List<String> observed = new ArrayList<>();
        for (Map<String, String> wrong : List.of(with(steady(), "Phase", "Bootstrap", "SchedulerEnabled", "true", "PrivacyTrustAnchorFile",
                        "/app/privacy-trust/trust.json", "ClientCidr2", "0.0.0.0/0", "ClamavProxyPort", "3128", "MailEnabled", "true", "FreeeEnabled", "true",
                        "CalendarGoogleEnabled", "true", "CalendarMicrosoftEnabled", "true",
                        "AlbSubnetB", CfnFixtures.ALB_A, "AppSubnetA", CfnFixtures.ALB_A, "AppSubnetB", CfnFixtures.ALB_A),
                with(bootstrap(), "Phase", "Steady"),
                // 追加の機能と準備の task
                with(bootstrap(), "EnablePartnerInbound", "true", "EnablePartnerOutbound", "true", "DatabaseAdminRotate", "app"),
                with(steady(), "EnablePartnerInbound", "true", "PartnerCidr", "203.0.113.64/28", "PartnerCidr2", "203.0.113.64/28"),
                // login の方式と、緊急の入口
                with(steady(), "OidcIssuerUri", "", "EmergencyAccessTicket", "CHG-1"),
                with(local(bootstrap()), "OidcAcceptedMfaAmr", "mfa", "EmergencyAccessTicket", "CHG-1", "EmergencyAccessExpiresAt", "2030-01-01T00:00:00+09:00"))) {
            CfnStack stack = CfnFixtures.app(wrong);
            stack.awsAttribute(CfnFixtures.ALB_A, "VpcId", "vpc-0bbbbbbbbbbbbbbbb");
            observed.addAll(stack.ruleViolations());
        }
        CfnStack outside = CfnFixtures.app(steady());
        List.of(CfnFixtures.APP_A, CfnFixtures.APP_B).forEach(subnet -> outside.awsAttribute(subnet, "AvailabilityZone", "ap-northeast-1d"));
        observed.addAll(outside.ruleViolations());
        List<String> all = new ArrayList<>();
        CfnTemplate.load("30-app").section("Rules").values().forEach(rule -> CfnTemplate.asList(asMap(rule).get("Assertions"))
                .forEach(assertion -> all.add(String.valueOf(asMap(assertion).get("AssertDescription")))));
        assertThat(observed).containsAll(all);
    }

    /** 追加の機能と準備・点検の task を全て使う組も通る。範囲や送信先の形の誤りは parameter の形で拒む。 */
    @Test
    void 追加の機能の正しい組は通り誤った形は拒む() {
        for (Map<String, String> parameters : List.of(CfnFixtures.everything(steady()), with(CfnFixtures.everything(steady()), "DatabaseAdminRotate", "migrator"),
                with(steady(), CfnFixtures.PARTNER_OUTBOUND), with(bootstrap(), CfnFixtures.HOLD_JOURNAL), with(bootstrap(), CfnFixtures.DATA_IMPORT))) {
            CfnStack stack = CfnFixtures.app(parameters);
            assertThat(stack.parameterProblems()).as(parameters.toString()).isEmpty();
            assertThat(stack.ruleViolations()).as(parameters.toString()).isEmpty();
        }
        Map<String, Object> definitions = CfnTemplate.load("30-app").section("Parameters");
        for (String[] wrong : new String[][]{{"PartnerCidr", "0.0.0.0/0"}, {"PartnerCidr", "10.0.0.0/8"}, {"PartnerCidr", "203.0.113.64"},
                {"PartnerDestinations", "api.example.com"}, {"PartnerDestinations", "api.example.com:8443"}, {"PartnerDestinations", "API.example.com:443"},
                {"PartnerDestinations", "api.example.com:443, b.example.com:443"}, {"PartnerDestinations", "10.0.0.1:443"},
                {"PartnerTruststoreFile", "/app/privacy-trust/a.p12"}, {"PartnerTruststoreFile", "/app/integration-trust/../a.p12"},
                {"PartnerInboundProviders", "a b"}, {"HoldJournalStackName", "aws-journal"}, {"HoldJournalStackName", "j"},
                {"DatabaseAdminRotate", "master"}}) {
            assertThat(CfnStack.parameterProblem(asMap(definitions.get(wrong[0])), wrong[1])).as(String.join("=", wrong)).isNotNull();
        }
        Map<String, Object> journal = CfnTemplate.load("15-hold-journal").section("Parameters");
        assertThat(CfnStack.parameterProblem(asMap(journal.get("DbMaxAllocatedStorageGiB")), "21")).isNotNull();
        // 保全の記録の DB の subnet の規則も、実際に拒む
        CfnStack sameZone = CfnFixtures.journal(Map.of("DbSubnetB", CfnFixtures.DB_A));
        CfnStack otherVpc = CfnFixtures.journal(Map.of());
        otherVpc.awsAttribute(CfnFixtures.DB_A, "VpcId", "vpc-0bbbbbbbbbbbbbbbb");
        List<String> observed = new ArrayList<>(sameZone.ruleViolations());
        observed.addAll(otherVpc.ruleViolations());
        List<String> all = new ArrayList<>();
        CfnTemplate.load("15-hold-journal").section("Rules").values().forEach(rule -> CfnTemplate.asList(asMap(rule).get("Assertions"))
                .forEach(assertion -> all.add(String.valueOf(asMap(assertion).get("AssertDescription")))));
        assertThat(observed).containsAll(all);
        assertThat(CfnFixtures.journal(Map.of()).ruleViolations()).isEmpty();
    }

    /** app の起動時の検査（prod）が、転送ヘッダーを信頼する範囲について返す誤り。 */
    private static List<String> trustedProxyProblems(String cidrs) {
        return ReflectionTestUtils.invokeMethod(ForwardedHeaderProductionValidator.class, "check", "framework", List.of(cidrs.split(",")));
    }

    private static Map<String, String> changed(Map<String, String> parameters, String changes) {
        List<String> pairs = new ArrayList<>();
        for (String change : changes.split(";")) {
            pairs.add(change.substring(0, change.indexOf('=')));
            pairs.add(change.substring(change.indexOf('=') + 1));
        }
        return with(parameters, pairs.toArray(new String[0]));
    }
}
