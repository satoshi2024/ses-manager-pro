package com.ses.featureenablement.condition;

import com.ses.config.feature.Feature;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ENT-FE-C1（requirements §2 の D-13）: 画面と通知は条件と閉鎖の理由を業務の言葉で出す。既知の条件の code が意図した区分になり、区分・
 * 閉鎖の理由・開放単位の文言が4言語にあり、文言に開放単位の key や条件の code・開発の文書名が混ざらないことを確かめる。
 */
class FeatureConditionGuideTest {

    private static final List<String> BUNDLES = List.of("messages.properties", "messages_en.properties",
            "messages_ko.properties", "messages_zh_CN.properties");

    @Test
    void 既知の条件のcodeは業務の言葉の区分になる() {
        Map<String, FeatureConditionGuide> expected = Map.ofEntries(
                Map.entry("master.closed", FeatureConditionGuide.MASTER),
                Map.entry("parent.NF02.closed", FeatureConditionGuide.PARENT),
                Map.entry("secret.PRIVACY_JOURNAL_DATASOURCE_URL.missing", FeatureConditionGuide.JOURNAL_SETTINGS),
                Map.entry("secret.SOMETHING_NEW.missing", FeatureConditionGuide.SECRET_KEY),
                Map.entry("secret.IMPORT_ROW_REFERENCE_HMAC_KEY.missing", FeatureConditionGuide.IMPORT_KEY),
                Map.entry("importCenter.rowReferenceKey.notUsable", FeatureConditionGuide.IMPORT_KEY_UNUSABLE),
                Map.entry(FeatureConditionRegistry.CODE_CONFIGURATION_UNAVAILABLE,
                        FeatureConditionGuide.CONFIGURATION_UNAVAILABLE),
                Map.entry("secret.INTEGRATION_HUB_PUBLIC_ID_KEY.missing", FeatureConditionGuide.PUBLIC_ID_KEY),
                Map.entry("nf05.boundary.publicIdKey", FeatureConditionGuide.PUBLIC_ID_KEY),
                Map.entry("secret.INTEGRATION_HUB_CRYPTO_CURRENT_KEY_VERSION.missing", FeatureConditionGuide.CRYPTO_KEY),
                Map.entry("nf05.credential.cryptoKey", FeatureConditionGuide.CRYPTO_KEY),
                Map.entry("secret.INTEGRATION_HUB_CRYPTO_CREDENTIAL_HASH_PEPPER.missing",
                        FeatureConditionGuide.CREDENTIAL_KEY),
                Map.entry("nf05.credential.pepper", FeatureConditionGuide.CREDENTIAL_KEY),
                Map.entry("nf05.credential.pepperReused", FeatureConditionGuide.CREDENTIAL_KEY_REUSED),
                Map.entry("secret.INTEGRATION_HUB_TRUSTSTORE_PATH.missing", FeatureConditionGuide.EXTERNAL_CERTIFICATE),
                Map.entry("nf05.boundary.truststore", FeatureConditionGuide.EXTERNAL_CERTIFICATE),
                Map.entry("secret.INTEGRATION_HUB_TRUSTSTORE_PASSWORD.missing",
                        FeatureConditionGuide.EXTERNAL_CERTIFICATE_PASSWORD),
                Map.entry("nf05.outbound.truststore.unverifiable",
                        FeatureConditionGuide.EXTERNAL_CERTIFICATE_UNREADABLE),
                Map.entry(FeatureEnablementCatalog.CODE_NF02_CALENDAR, FeatureConditionGuide.CALENDAR),
                Map.entry(FeatureEnablementCatalog.CODE_NF02_CALENDAR_UNVERIFIABLE,
                        FeatureConditionGuide.CALENDAR_UNVERIFIABLE),
                Map.entry("scheduling.disabled", FeatureConditionGuide.SCHEDULING),
                Map.entry("dualConfirmation.evidenceTypes.outsideAllowed", FeatureConditionGuide.DUAL_EVIDENCE),
                Map.entry(PortalVisibleSinceConditionEvaluator.CODE_UNREADABLE, FeatureConditionGuide.VISIBLE_SINCE),
                Map.entry("importCenter.admission.sourceCodes.missing", FeatureConditionGuide.IMPORT_SOURCES),
                Map.entry("importCenter.admission.complete", FeatureConditionGuide.IMPORT_SOURCES),
                Map.entry("importCenter.admission.sourceCodes.format", FeatureConditionGuide.IMPORT_SOURCES_FORMAT),
                Map.entry("importCenter.admission.sourceCodes.tooMany", FeatureConditionGuide.IMPORT_SOURCES_LIMIT),
                Map.entry("importCenter.admission.tenantId.format", FeatureConditionGuide.IMPORT_ENVIRONMENT),
                Map.entry("nf05.inbound.configFingerprint.mismatch", FeatureConditionGuide.CONFIGURATION_CHANGED),
                Map.entry("nf05.outbound.configFingerprint.missing", FeatureConditionGuide.CONFIGURATION_MISSING),
                Map.entry("nf05.inbound.boundTenant.format", FeatureConditionGuide.EXTERNAL_ENVIRONMENT),
                Map.entry("nf05.boundary.topology", FeatureConditionGuide.EXTERNAL_TOPOLOGY),
                Map.entry("importCenter.permission.otherGroupAllowed[count=2]",
                        FeatureConditionGuide.IMPORT_PERMISSION_OTHERS),
                Map.entry("importCenter.permission.adminGroup.missing[group=role-admin]",
                        FeatureConditionGuide.IMPORT_PERMISSION_GROUP),
                Map.entry("importCenter.permission.adminGroup.notAllowed[group=privacy-admin]",
                        FeatureConditionGuide.IMPORT_PERMISSION),
                Map.entry("importCenter.permission.adminOnly", FeatureConditionGuide.IMPORT_PERMISSION),
                Map.entry("importCenter.legalEntity.notSingle", FeatureConditionGuide.LEGAL_ENTITY),
                Map.entry("legalEntity.unresolved", FeatureConditionGuide.LEGAL_ENTITY_UNRESOLVED),
                Map.entry("LEGAL_ENTITY_UNRESOLVED", FeatureConditionGuide.LEGAL_ENTITY_UNRESOLVED),
                Map.entry(FeatureEnablementCatalog.CODE_NF05_BARRIER_OFF, FeatureConditionGuide.EXTERNAL_STOP),
                Map.entry("barrier.tenantFingerprint.mismatch", FeatureConditionGuide.EXTERNAL_STOP_RECORD),
                Map.entry("state=STATE_IO_ERROR", FeatureConditionGuide.EXTERNAL_STOP_UNREADABLE),
                Map.entry("nf05.inbound.allowedClientCidrs.missing", FeatureConditionGuide.EXTERNAL_CLIENTS),
                Map.entry("nf05.inbound.allowedClientCidrs.tooWide", FeatureConditionGuide.EXTERNAL_CLIENTS_WIDE),
                Map.entry("nf05.inbound.trustedProxies.missing", FeatureConditionGuide.EXTERNAL_PROXIES),
                Map.entry("nf05.inbound.trustedProxy.tooWide", FeatureConditionGuide.EXTERNAL_PROXIES_WIDE),
                Map.entry("nf05.inbound.trustedProxy.overlap", FeatureConditionGuide.EXTERNAL_PROXIES_OVERLAP),
                Map.entry("nf05.inbound.forwardedHeader", FeatureConditionGuide.EXTERNAL_FORWARDED),
                Map.entry("nf05.outbound.allowedDestinations.missing", FeatureConditionGuide.EXTERNAL_DESTINATIONS),
                Map.entry("nf05.outbound.allowedDestinations.invalid",
                        FeatureConditionGuide.EXTERNAL_DESTINATIONS_INVALID),
                Map.entry("nf05.outbound.providerMode", FeatureConditionGuide.EXTERNAL_SEND_MODE),
                Map.entry("nf05.providerMode.devOnly", FeatureConditionGuide.EXTERNAL_SEND_MODE_TEST),
                Map.entry("nf05.loopbackPorts", FeatureConditionGuide.EXTERNAL_TEST_PORTS),
                Map.entry("nf05.boundary.loopbackPorts", FeatureConditionGuide.EXTERNAL_TEST_PORTS_MISSING),
                Map.entry("nf05.inbound.policy", FeatureConditionGuide.EXTERNAL_SETTINGS),
                Map.entry("dsar.dueDaysUnset", FeatureConditionGuide.PRIVACY_DSAR_DUE_DAYS),
                Map.entry("dsar.packageMaxAgeUnset", FeatureConditionGuide.PRIVACY_DSAR_PACKAGE_MAX_AGE),
                Map.entry("dsar.identityRuleUnset", FeatureConditionGuide.PRIVACY_DSAR_IDENTITY_RULE),
                Map.entry("dsar.prerequisites", FeatureConditionGuide.PRIVACY_DSAR),
                Map.entry("privacyAdmins.insufficient[current=1;required=2]", FeatureConditionGuide.PRIVACY_ADMINISTRATORS),
                Map.entry("privacyAdmins.oidcProviderUnavailable", FeatureConditionGuide.PRIVACY_LOGIN),
                Map.entry("privacyAdmins.unverifiable", FeatureConditionGuide.PRIVACY_ADMINISTRATORS_UNREADABLE),
                Map.entry("privacyAdminGroup.unverifiable", FeatureConditionGuide.PRIVACY_ADMINISTRATORS_UNREADABLE),
                Map.entry("privacyAllow.unverifiable", FeatureConditionGuide.PRIVACY_ADMINISTRATORS_UNREADABLE),
                Map.entry("privacyAdminGroup.notGrantingPrivacy", FeatureConditionGuide.PRIVACY_PERMISSION_GROUP),
                Map.entry("privacyAllow.outsidePrivacyAdmin[custom]", FeatureConditionGuide.PRIVACY_PERMISSION_OTHERS),
                Map.entry("journal.unreachable", FeatureConditionGuide.JOURNAL_UNREADABLE),
                Map.entry("journal.privilege.unverifiable", FeatureConditionGuide.JOURNAL_UNREADABLE),
                Map.entry("journal.privilege.missing:pj_head.INSERT", FeatureConditionGuide.JOURNAL_PERMISSION),
                Map.entry("journal.notConfigured", FeatureConditionGuide.JOURNAL_NOT_CONFIGURED),
                Map.entry("journal.instance.sameServerAsApplication", FeatureConditionGuide.JOURNAL_SAME_SERVER),
                Map.entry("journal.appender", FeatureConditionGuide.JOURNAL),
                Map.entry("dualConfirmation.evidenceTypes.unverifiable", FeatureConditionGuide.DUAL_EVIDENCE_UNREADABLE),
                Map.entry("importCenter.permission.unverifiable", FeatureConditionGuide.IMPORT_PERMISSION_UNREADABLE),
                Map.entry("importCenter.legalEntity.unverifiable", FeatureConditionGuide.LEGAL_ENTITY_UNREADABLE),
                Map.entry("legalEntity.unverifiable", FeatureConditionGuide.LEGAL_ENTITY_UNRESOLVED_UNREADABLE),
                Map.entry("LEGAL_ENTITY_UNVERIFIABLE", FeatureConditionGuide.LEGAL_ENTITY_UNRESOLVED_UNREADABLE),
                Map.entry("evaluator.missing", FeatureConditionGuide.EVALUATOR),
                Map.entry("something.new", FeatureConditionGuide.OTHER));
        expected.forEach((code, guide) -> assertThat(FeatureConditionGuide.of(code)).as(code).isEqualTo(guide));
        assertThat(FeatureConditionGuide.of(null)).isEqualTo(FeatureConditionGuide.OTHER);
        assertThat(FeatureConditionGuide.parentOf("parent.NF02.closed")).isEqualTo(Feature.NF02);
        assertThat(FeatureConditionGuide.parentOf("parent.UNKNOWN.closed")).isNull();
        assertThat(FeatureConditionGuide.parentOf("master.closed")).isNull();
        assertThat(FeatureConditionGuide.keys()).hasSize(FeatureConditionGuide.values().length);
    }

    /** NF05 の検査（production の規則と境界の検査）が返す code は、どれも「そのほかの設定」ではない1つの区分を持つ（ENT-FE-C1b）。 */
    @Test
    void NF05の検査が返すcodeはどれも固有の区分を持つ() throws IOException {
        java.util.Set<String> codes = new java.util.TreeSet<>();
        for (String file : List.of("IntegrationHubProductionEnablementPolicy", "IntegrationHubExternalApiProperties")) {
            java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("Violation\\(\\s*\"(nf05\\.[A-Za-z0-9.]+)\"")
                    .matcher(Files.readString(Path.of("src/main/java/com/ses/config/integrationhub", file + ".java"),
                            StandardCharsets.UTF_8));
            while (matcher.find()) {
                codes.add(matcher.group(1));
            }
        }
        assertThat(codes).hasSizeGreaterThanOrEqualTo(20);
        Map<FeatureConditionGuide, java.util.Set<String>> byGuide = new java.util.EnumMap<>(FeatureConditionGuide.class);
        for (String code : codes) {
            assertThat(FeatureConditionGuide.of(code)).as(code).isNotIn(FeatureConditionGuide.EXTERNAL_SETTINGS,
                    FeatureConditionGuide.SECRET_KEY, FeatureConditionGuide.OTHER);
            byGuide.computeIfAbsent(FeatureConditionGuide.of(code), guide -> new java.util.TreeSet<>()).add(code);
        }
        // 1つの文にまとめるのは、直し方が同じもの（inbound と outbound の同じ検査、試験用の方式の2つの検査）だけ（ENT-FE-C2b の P2-2）
        byGuide.values().removeIf(shared -> shared.size() == 1);
        assertThat(byGuide).containsExactlyInAnyOrderEntriesOf(Map.of(
                FeatureConditionGuide.CONFIGURATION_MISSING, java.util.Set.of("nf05.inbound.configFingerprint.missing",
                        "nf05.outbound.configFingerprint.missing"),
                FeatureConditionGuide.CONFIGURATION_CHANGED, java.util.Set.of("nf05.inbound.configFingerprint.mismatch",
                        "nf05.outbound.configFingerprint.mismatch"),
                FeatureConditionGuide.EXTERNAL_ENVIRONMENT, java.util.Set.of("nf05.inbound.boundTenant.format",
                        "nf05.outbound.boundTenant.format"),
                FeatureConditionGuide.EXTERNAL_SEND_MODE_TEST, java.util.Set.of("nf05.providerMode.closedOutbound",
                        "nf05.providerMode.devOnly")));
        for (Feature feature : List.of(Feature.NF05_INBOUND, Feature.NF05_OUTBOUND, Feature.NF06, Feature.NF07_RETENTION,
                Feature.NF07_DSAR)) {
            FeatureEnablementCatalog.standard().unit(feature).keys().forEach(key -> assertThat(FeatureConditionGuide.of(
                    "secret." + key.name() + ".missing")).as(key.name()).isNotEqualTo(FeatureConditionGuide.SECRET_KEY));
        }
    }

    /**
     * NF07 の検査（{@code PrivacyProductionConfigurationValidator} と Journal の検査）が返す code は、どれも「そのほか」ではない区分を持つ
     * （ENT-FE-C3）。code の一覧は検査の原文から読む（検査を足した時に、区分の無い code を見逃さない）。
     */
    @Test
    void NF07の検査が返すcodeはどれも固有の区分を持つ() throws IOException {
        java.util.Set<String> codes = new java.util.TreeSet<>();
        java.util.regex.Matcher privacy = java.util.regex.Pattern.compile("\"((?:dsar|privacyAdmins|privacyAdminGroup|privacyAllow)"
                + "\\.[A-Za-z]+)").matcher(source("privacy/production/PrivacyProductionConfigurationValidator"));
        while (privacy.find()) {
            codes.add(privacy.group(1));
        }
        java.util.regex.Matcher journal = java.util.regex.Pattern.compile("violations\\.add\\(\"([A-Za-z.]+)")
                .matcher(source("privacy/production/retention/hold/PrivacyJournalStartupVerifier"));
        while (journal.find()) {
            codes.add(journal.group(1).startsWith("journal.") ? journal.group(1) : "journal." + journal.group(1));
        }
        codes.removeAll(List.of("dsar.prerequisites", "privacyAdmins.valid", "privacyAdmins.insufficient"));
        codes.add("privacyAdmins.insufficient[current=1;required=2]");
        assertThat(codes).hasSizeGreaterThanOrEqualTo(25);
        for (String code : codes) {
            assertThat(FeatureConditionGuide.of(code)).as(code).isNotIn(FeatureConditionGuide.PRIVACY_DSAR,
                    FeatureConditionGuide.JOURNAL, FeatureConditionGuide.OTHER);
        }
    }

    private static String source(String path) throws IOException {
        return Files.readString(Path.of("src/main/java/com/ses", path + ".java"), StandardCharsets.UTF_8);
    }

    /**
     * 確かめられなかった条件の文は、条件の不成立（「〜が足りない」）の文と分ける。確かめられない code が不成立の code と同じ区分になると、
     * 画面が、確かめていないことを足りないと言ってしまう（ENT-FE-C3。鍵の有無と評価器の有無だけは、どちらの時も同じ文でよい）。
     */
    @Test
    void 確かめられない条件の区分は条件の不成立の区分と分かれている() {
        List<String> unverifiable = List.of("privacyAdmins.unverifiable", "privacyAdminGroup.unverifiable",
                "privacyAllow.unverifiable", "journal.unreachable", "journal.timeout", "journal.unverifiable",
                "journal.verifier.unverifiable", "journal.privilege.unverifiable", "journal.schema.unverifiable",
                "journal.instance.unverifiable", "journal.instance.serverUuid.unverifiable",
                "journal.flyway.history.unverifiable", "journal.projection.unverifiable", "state=STATE_IO_ERROR",
                FeatureEnablementCatalog.CODE_NF02_CALENDAR_UNVERIFIABLE, "dualConfirmation.evidenceTypes.unverifiable",
                "importCenter.permission.unverifiable", "importCenter.legalEntity.unverifiable", "legalEntity.unverifiable",
                "nf05.outbound.truststore.unverifiable");
        List<String> unsatisfied = List.of("privacyAdmins.insufficient[current=1;required=2]",
                "privacyAdmins.oidcProviderUnavailable", "privacyAdminGroup.notGrantingPrivacy",
                "privacyAllow.outsidePrivacyAdmin[custom]", "journal.notConfigured", "journal.privilege.missing:pj_head.INSERT",
                "journal.schema.databaseMismatch", "journal.instance.readOnly", "journal.instance.sameServerAsApplication",
                "journal.flyway.pending:1", "journal.projection.journalIdMismatch", FeatureEnablementCatalog.CODE_NF02_CALENDAR,
                "dualConfirmation.evidenceTypes.outsideAllowed", "importCenter.permission.adminGroup.missing[group=role-admin]",
                "importCenter.permission.otherGroupAllowed[count=1]", "importCenter.legalEntity.notSingle",
                "legalEntity.unresolved", "nf05.boundary.truststore");
        java.util.Set<FeatureConditionGuide> missing = java.util.EnumSet.noneOf(FeatureConditionGuide.class);
        unsatisfied.forEach(code -> missing.add(FeatureConditionGuide.of(code)));
        for (String code : unverifiable) {
            assertThat(FeatureEnablementCatalog.isUnverifiableCode(code)).as(code).isTrue();
            assertThat(missing).as(code).doesNotContain(FeatureConditionGuide.of(code));
            assertThat(FeatureConditionGuide.of(code)).as(code).isNotIn(FeatureConditionGuide.OTHER);
        }
    }

    /**
     * 画面の経路: {@code feature-enablement.js} の条件の文は、確かめられなかった条件でも区分ごとの文（{@code conditionMissing}・
     * {@code conditionAction}）を出し、その後に確かめ直し方を足す（一律の文に置き換えない。ENT-FE-C3）。
     */
    @Test
    void 画面は確かめられない条件にも区分ごとの文を出して確かめ直し方を足す() throws IOException {
        String script = Files.readString(Path.of("src/main/resources/static/js/modules/feature-enablement.js"),
                StandardCharsets.UTF_8);
        int start = script.indexOf("function conditionText(group)");
        assertThat(start).isPositive();
        String body = script.substring(start, script.indexOf("\n    }\n", start));
        assertThat(body.split("return ", -1)).as("文を返すのは1箇所だけ（状態で別の文に分かれない）").hasSize(2);
        assertThat(body).contains("missing: t('featureEnablement.conditionMissing.' + group.guide, name)")
                .contains("t('featureEnablement.conditionAction.' + group.guide, name, screen)")
                .containsPattern("group\\.status === 'UNVERIFIABLE' \\? action \\+ ' ' \\+ "
                        + "t\\('featureEnablement\\.condition\\.unverifiableAction'\\) : action");
        assertThat(script).as("条件の文はこの関数だけで作る").containsOnlyOnce("featureEnablement.conditionMissing.")
                .containsOnlyOnce("featureEnablement.conditionAction.");
        for (String bundle : BUNDLES) {
            Properties messages = load(bundle);
            assertThat(messages.getProperty("featureEnablement.condition.unverifiableAction")).as(bundle).isNotBlank();
            assertThat(messages.getProperty("featureEnablement.condition.unverifiable")).as(bundle + ": 一律の文は無い").isNull();
        }
    }

    /**
     * ENT-FE-C4: 画面の script が原文のまま使う文言の key は、4言語の全てにある（key が欠けると key の名前がそのまま画面に出る。連結して
     * 作る key は {@code ComposedMessageKeyCoverageTest}、template の key は {@code FeatureEnablementTemplateRenderingTest}）。
     */
    @Test
    void 画面のscriptが原文のまま使う文言のkeyは4言語の全てにある() throws IOException {
        String script = Files.readString(Path.of("src/main/resources/static/js/modules/feature-enablement.js"),
                StandardCharsets.UTF_8);
        Matcher literal = Pattern.compile("'((?:featureEnablement|error\\.featureEnablement)\\.[\\w.-]*\\w)'")
                .matcher(script);
        Set<String> keys = new TreeSet<>();
        while (literal.find()) {
            keys.add(literal.group(1));
        }
        assertThat(keys).hasSizeGreaterThan(50)
                .contains("featureEnablement.settingInProgress.nf07.dsar.identity-rule-ref");
        for (String bundle : BUNDLES) {
            assertThat(load(bundle).stringPropertyNames()).as(bundle).containsAll(keys);
        }
    }

    /**
     * NF05 の条件の文は「何が・どこを・誰が」を1つずつ持つ: 名前と「何が足りないか」は区分ごとに違い、直す設定の名前（「」で括る）を文で
     * 指す。取込元のコードの説明は、先に名単へ登録し、開いた後に取込センターで登録する順番を書く（閉じている間は取込センターを開けない。
     * ENT-FE-C2b の P2-1・P2-2）。
     */
    @Test
    void NF05の条件の文は区分ごとに違い直す設定の名前を指し名単の説明は実際にできる順番を書く() throws IOException {
        Properties ja = load("messages.properties");
        for (String kind : List.of("Label", "Missing")) {
            for (String bundle : BUNDLES) {
                Properties messages = load(bundle);
                List<String> texts = new ArrayList<>();
                for (FeatureConditionGuide guide : FeatureConditionGuide.values()) {
                    if (guide.name().startsWith("EXTERNAL_") || guide.name().startsWith("IMPORT_")
                            || guide.name().startsWith("PRIVACY_") || guide.name().startsWith("JOURNAL")) {
                        texts.add(messages.getProperty("featureEnablement.condition" + kind + "." + guide.key()));
                    }
                }
                assertThat(texts).as(bundle + ": " + kind).doesNotHaveDuplicates();
            }
        }
        for (FeatureConditionGuide guide : FeatureConditionGuide.values()) {
            if (guide.name().startsWith("EXTERNAL_") && guide != FeatureConditionGuide.EXTERNAL_SETTINGS
                    && !guide.name().startsWith("EXTERNAL_STOP")) {
                assertThat(ja.getProperty("featureEnablement.conditionAction." + guide.key())).as(guide.name())
                        .startsWith("システムの管理担当に、接続の設定の「").contains("」").endsWith("依頼してください。");
            }
        }
        String help = ja.getProperty("featureEnablement.settingHelp." + FeatureEnablementCatalog.SETTING_NF06_SOURCE_CODES);
        assertThat(help).contains("先にここで決めて登録").contains("この機能を開いた後に、取込センターで、同じコードで")
                .doesNotContain("登録した時に決めた値");
        assertThat(help.indexOf("先にここで")).isLessThan(help.indexOf("開いた後に"));
        for (Map.Entry<String, List<String>> wrong : Map.of("messages_en.properties", List.of("value set when"),
                "messages_ko.properties", List.of("등록할 때 정한 값"), "messages_zh_CN.properties",
                List.of("登记来源系统时设定的值")).entrySet()) {
            String text = load(wrong.getKey()).getProperty("featureEnablement.settingHelp."
                    + FeatureEnablementCatalog.SETTING_NF06_SOURCE_CODES);
            assertThat(text).as(wrong.getKey()).doesNotContain(wrong.getValue().get(0));
        }
    }

    /**
     * 案内が指してよい画面（{@link FeatureConditionScreen}）と、実在する template・URL・menu の link・画面の題。tab を指す時は tab の id と名前
     * （画面全体を指す時は null）。
     */
    private record Screen(String template, String controller, String path, String link, String titleKey, String elementId,
                          String labelKey) {
    }

    private static Screen tab(String elementId, String labelKey) {
        return new Screen("feature-enablement/list", "FeatureEnablementPageController", "/feature-enablement",
                "/feature-enablement", "featureEnablement.title", elementId, labelKey);
    }

    private static final Map<FeatureConditionScreen, Screen> SCREENS = Map.of(
            FeatureConditionScreen.UNITS, tab("fe-units-tab", "featureEnablement.tab.units"),
            FeatureConditionScreen.SETTINGS, tab("fe-settings-tab", "featureEnablement.tab.settings"),
            FeatureConditionScreen.WORK_CALENDAR, new Screen("work-calendar/list", "WorkCalendarPageController",
                    "/work-calendar", "/work-calendar", "workCalendar.title", null, null),
            FeatureConditionScreen.ORGANIZATION, new Screen("organization/list", "OrganizationPageController",
                    "/organization", "/organization", "organization.title", null, null),
            FeatureConditionScreen.PERMISSION_GROUPS, new Screen("user/list", "UserPageController", "/user", "/user/list",
                    "user.title", "permission-groups-tab", "permissionGroup.tab"));

    /** 許可表の画面は実在する（template・URL・menu の link・tab の id があり、文の画面の名前は画面の題と tab の名前そのもの）。 */
    @Test
    void 案内が指す画面は実在するtemplateとURLとtabだけ() throws IOException {
        assertThat(SCREENS.keySet()).as("画面を足した時は、この許可表に実在する path を書く")
                .containsExactlyInAnyOrder(FeatureConditionScreen.values());
        String sidebar = Files.readString(Path.of("src/main/resources/templates/layout/sidebar.html"), StandardCharsets.UTF_8);
        for (Map.Entry<FeatureConditionScreen, Screen> entry : SCREENS.entrySet()) {
            Screen screen = entry.getValue();
            String name = entry.getKey().name();
            String template = Files.readString(Path.of("src/main/resources/templates", screen.template() + ".html"),
                    StandardCharsets.UTF_8);
            assertThat(template).as(name + ": 画面の題").contains("#{" + screen.titleKey() + "}");
            assertThat(sidebar).as(name + ": menu の link").contains("@{" + screen.link() + "}");
            String controller = source("controller/page/" + screen.controller());
            assertThat(controller).as(name).contains("\"" + screen.path() + "\"")
                    .contains("\"" + screen.template() + "\"");
            if (!screen.link().equals(screen.path())) {
                assertThat(controller).as(name).contains("\"" + screen.link().substring(screen.path().length()) + "\"");
            }
            if (screen.elementId() != null) {
                assertThat(tabButton(template, screen.elementId())).as(name + ": tab の名前")
                        .contains("#{" + screen.labelKey() + "}");
            }
            for (String bundle : BUNDLES) {
                Properties messages = load(bundle);
                String text = messages.getProperty("featureEnablement.screen." + entry.getKey().key());
                assertThat(text).as(bundle + ": " + name + " の画面の名前")
                        .containsPattern(quoted(messages.getProperty(screen.titleKey())));
                if (screen.labelKey() != null) {
                    assertThat(text).as(bundle + ": " + name + " の tab の名前")
                            .containsPattern(quoted(messages.getProperty(screen.labelKey())));
                }
            }
        }
    }

    /** tab の button の要素（開始 tag から閉じ tag まで）。 */
    private static String tabButton(String template, String elementId) {
        java.util.regex.Matcher button = java.util.regex.Pattern.compile("<button[^>]*id=\"" + elementId
                + "\".*?</button>", java.util.regex.Pattern.DOTALL).matcher(template);
        assertThat(button.find()).as("tab の button " + elementId).isTrue();
        return button.group();
    }

    /** 括弧か引用符に囲まれた名前そのもの（名前の一部が一致するだけのものを認めない）。 */
    private static String quoted(String name) {
        assertThat(name).isNotBlank();
        return "[「\"]" + java.util.regex.Pattern.quote(name) + "[」\"]";
    }

    /**
     * 企業の管理者の画面（ENT-UI）で直せる条件は、その画面を指す（ENT-UI-D）。法人の決まっていない記録は、番号を割り当てる画面の案内に従う。
     */
    @Test
    void 企業の管理者の画面で直せる条件はその画面を指す() throws IOException {
        assertThat(FeatureConditionGuide.CALENDAR.screen()).isEqualTo(FeatureConditionScreen.WORK_CALENDAR);
        assertThat(FeatureConditionGuide.LEGAL_ENTITY.screen()).isEqualTo(FeatureConditionScreen.ORGANIZATION);
        assertThat(FeatureConditionGuide.LEGAL_ENTITY_UNRESOLVED.screen()).isEqualTo(FeatureConditionScreen.ORGANIZATION);
        assertThat(FeatureConditionGuide.PRIVACY_ADMINISTRATORS.screen()).isEqualTo(FeatureConditionScreen.PERMISSION_GROUPS);
        for (String bundle : BUNDLES) {
            Properties messages = load(bundle);
            // 割り当てるグループの名前は、割当ての画面に出る名前（後の補足の括弧を除く）と同じ
            String group = messages.getProperty("permissionGroup.name.privacyAdmin").replaceAll("\\s*[（(].*$", "");
            assertThat(messages.getProperty("featureEnablement.conditionAction.privacyAdministrators")).as(bundle)
                    .containsPattern(quoted(group));
            for (String operator : List.of("システムの管理担当", "system operator", "시스템 관리 담당자", "系统管理负责人")) {
                for (FeatureConditionGuide guide : List.of(FeatureConditionGuide.CALENDAR, FeatureConditionGuide.LEGAL_ENTITY,
                        FeatureConditionGuide.LEGAL_ENTITY_UNRESOLVED, FeatureConditionGuide.PRIVACY_ADMINISTRATORS)) {
                    assertThat(messages.getProperty("featureEnablement.conditionAction." + guide.key()))
                            .as(bundle + ": " + guide + " は管理者が画面で直す").doesNotContain(operator);
                }
            }
        }
    }

    /** zh: 会社の休日は、条件の文も画面の名前と同じ「休息日」と呼ぶ（祝日の「节假日」は別の言葉。ENT-UI-D review の P3-6）。 */
    @Test
    void zhの会社の休日は画面の名前と同じ休息日と呼ぶ() throws IOException {
        Properties messages = load("messages_zh_CN.properties");
        assertThat(messages.getProperty("workCalendar.title")).isEqualTo("休息日设置");
        for (String key : List.of("conditionLabel.calendar", "conditionMissing.calendar", "conditionAction.calendar",
                "conditionLabel.calendarUnverifiable", "conditionMissing.calendarUnverifiable", "unitImpact.NF02")) {
            assertThat(messages.getProperty("featureEnablement." + key)).as(key).contains("休息日");
        }
        for (String key : messages.stringPropertyNames()) {
            if (key.startsWith("featureEnablement.")) {
                assertThat(messages.getProperty(key)).as(key).doesNotContain("假日");
            }
        }
    }

    /**
     * 個人情報の管理者の呼び方は1つだけ（ENT-UI-D）: 条件の文と、権限グループの割当ての画面の人数の文が、4言語とも同じ言葉を使う（旧い呼び方
     * 「個人情報の管理の担当」等は、どの文にも残さない）。
     */
    @Test
    void 個人情報の管理者の呼び方は4言語とも1つだけ() throws IOException {
        Map<String, String> term = Map.of("messages.properties", "個人情報の管理者", "messages_en.properties",
                "privacy administrators", "messages_ko.properties", "개인정보 관리자", "messages_zh_CN.properties", "个人信息管理员");
        List<String> old = List.of("個人情報の管理の担当", "personal information administrators", "personal information managers",
                "개인정보 관리 담당", "个人信息管理负责人");
        for (String bundle : BUNDLES) {
            Properties messages = load(bundle);
            for (String key : List.of("featureEnablement.conditionLabel.privacyAdministrators",
                    "featureEnablement.information.privacyAdministrators", "permissionGroup.privacy.count",
                    "permissionGroup.privacy.unverifiable", "permissionGroup.privacy.unavailable",
                    "permissionGroup.privacy.idpUnregistered")) {
                assertThat(messages.getProperty(key)).as(bundle + ": " + key).containsIgnoringCase(term.get(bundle));
            }
            for (String key : messages.stringPropertyNames()) {
                for (String word : old) {
                    assertThat(messages.getProperty(key).toLowerCase(java.util.Locale.ROOT)).as(bundle + ": " + key)
                            .doesNotContain(word);
                }
            }
        }
    }

    /**
     * 「誰が何をすればよいか」は、直す画面を持つ区分だけが画面を指し（文の {@code {1}}）、画面の名前を文に直接書かない。画面で直せない区分は
     * システムの管理担当を案内する（存在しない画面・直らない操作を指さない。ENT-FE-C1b の P2-1）。
     */
    @Test
    void 案内の文は画面の名前を直接書かず画面で直せない条件はシステムの管理担当を案内する() throws IOException {
        Map<String, List<String>> screenWords = Map.of("messages.properties", List.of("画面", "タブ", "メニュー"),
                "messages_en.properties", List.of("screen", " tab", "menu", "page"),
                "messages_ko.properties", List.of("화면", "탭", "메뉴"),
                "messages_zh_CN.properties", List.of("画面", "页面", "菜单", "标签页"));
        Map<String, String> operator = Map.of("messages.properties", "システムの管理担当", "messages_en.properties",
                "system operator", "messages_ko.properties", "시스템 관리 담당자", "messages_zh_CN.properties", "系统管理负责人");
        for (String bundle : BUNDLES) {
            Properties messages = load(bundle);
            for (FeatureConditionGuide guide : FeatureConditionGuide.values()) {
                String action = messages.getProperty("featureEnablement.conditionAction." + guide.key());
                String missing = messages.getProperty("featureEnablement.conditionMissing." + guide.key());
                String where = bundle + ": " + guide;
                assertThat(action.contains("{1}")).as(where + " は画面を持つ時だけ {1} で指す").isEqualTo(guide.screen() != null);
                for (String word : screenWords.get(bundle)) {
                    assertThat(action.toLowerCase(java.util.Locale.ROOT)).as(where + " は画面の名前を直接書かない")
                            .doesNotContain(word);
                    assertThat(missing.toLowerCase(java.util.Locale.ROOT)).as(where).doesNotContain(word);
                }
                assertThat(missing).as(where).doesNotContain("{1}");
                if (guide.screen() == null) {
                    assertThat(action).as(where + " は画面で直せない").containsIgnoringCase(operator.get(bundle));
                }
            }
        }
        // 画面で直らない条件は、画面を指さない: 権限グループの割当ての画面は利用者への割当てだけで、グループの権限の行・有効か・グループ
        // そのものは変えられない。手続きのテンプレートは、保存し直しても旧い版が残る
        assertThat(List.of(FeatureConditionGuide.IMPORT_PERMISSION, FeatureConditionGuide.IMPORT_PERMISSION_GROUP,
                FeatureConditionGuide.IMPORT_PERMISSION_OTHERS, FeatureConditionGuide.PRIVACY_PERMISSION_GROUP,
                FeatureConditionGuide.PRIVACY_PERMISSION_OTHERS, FeatureConditionGuide.PRIVACY_LOGIN,
                FeatureConditionGuide.CALENDAR_UNVERIFIABLE, FeatureConditionGuide.LEGAL_ENTITY_UNREADABLE,
                FeatureConditionGuide.PRIVACY_ADMINISTRATORS_UNREADABLE,
                FeatureConditionGuide.DUAL_EVIDENCE)).allSatisfy(guide -> assertThat(guide.screen()).isNull());
    }

    @Test
    void 閉鎖の理由のcodeは区分になり条件の不成立はCONDITIONになる() {
        assertThat(FeatureConditionGuide.closedReasonKey("MANUAL_OTHER")).isEqualTo("MANUAL_OTHER");
        assertThat(FeatureConditionGuide.closedReasonKey("PARENT_CLOSED")).isEqualTo("PARENT_CLOSED");
        assertThat(FeatureConditionGuide.closedReasonKey("SCHEMA_V204")).isEqualTo("SCHEMA_V204");
        // 撤去した署名に依る閉鎖の古い履歴（ENT-FE-C4。署名の文言は無い）
        assertThat(FeatureConditionGuide.closedReasonKey("SIGN_OFF_REPLACED_INVALID")).isEqualTo("CONDITION_UNKNOWN");
        assertThat(FeatureConditionGuide.closedReasonKeys()).doesNotContain("SIGN_OFF");
        assertThat(FeatureConditionGuide.closedReasonKey("importCenter.admission.complete")).isEqualTo("CONDITION");
        assertThat(FeatureConditionGuide.closedReasonKey(null)).isNull();
        // 条件の code ではない理由を「次の条件が足りなくなった」にしない（ENT-FE-C1b の P3-9）
        assertThat(FeatureConditionGuide.closedReasonKey("CONDITION_UNSATISFIED")).isEqualTo("CONDITION_UNKNOWN");
        assertThat(FeatureConditionGuide.closedReasonKey(
                com.ses.featureenablement.nf05.IntegrationHubBootDecisionRecorder.RESTART_NOT_APPLIED))
                .isEqualTo("RESTART_NOT_APPLIED");
        assertThat(FeatureConditionGuide.closedReasonKey("state.NONE")).isEqualTo("BOOT_STATE");
        assertThat(FeatureConditionGuide.closedReasonKey("nf05.boot.safetyNet")).isEqualTo("BOOT_SAFETY");
        assertThat(FeatureConditionGuide.closedReasonKey("LEGAL_ENTITY_UNRESOLVED")).isEqualTo("CONDITION");
        assertThat(FeatureConditionGuide.eventReasonKey("EVALUATION_UNVERIFIABLE", "legalEntity.unverifiable"))
                .isEqualTo("UNVERIFIABLE");
        assertThat(FeatureConditionGuide.eventReasonKey("EVALUATION_RECOVERED", "legalEntity.unverifiable"))
                .isEqualTo("RECOVERED");
        assertThat(FeatureConditionGuide.eventReasonKey("BOOT_UNVERIFIABLE", "LEGAL_ENTITY_UNVERIFIABLE"))
                .isEqualTo("BOOT_UNVERIFIABLE");
        assertThat(FeatureConditionGuide.eventReasonKey("BOOT_READ_FAILED", "NF05_BOOT_READ_FAILED"))
                .isEqualTo("BOOT_READ_FAILED");
        assertThat(FeatureConditionGuide.eventReasonKey("AUTO_CLOSED", "PARENT_CLOSED")).isEqualTo("PARENT_CLOSED");
        assertThat(FeatureConditionGuide.eventReasonKey("OPENED", null)).isNull();
        for (String withCondition : List.of("CONDITION", "UNVERIFIABLE", "RECOVERED", "BOOT_UNVERIFIABLE")) {
            assertThat(FeatureConditionGuide.reasonCondition(withCondition, "legalEntity.unverifiable")).as(withCondition)
                    .isEqualTo(FeatureConditionGuide.LEGAL_ENTITY_UNRESOLVED_UNREADABLE);
        }
        for (String without : List.of("PARENT_CLOSED", "CONDITION_UNKNOWN", "RESTART_NOT_APPLIED", "BOOT_READ_FAILED")) {
            assertThat(FeatureConditionGuide.reasonCondition(without, "legalEntity.unverifiable")).as(without).isNull();
        }
        assertThat(FeatureConditionGuide.reasonCondition("CONDITION", null)).isNull();
        assertThat(FeatureConditionGuide.closedReasonKeys()).containsAll(FeatureEnablementCatalog.MANUAL_CLOSE_REASONS)
                .contains("PARENT_CLOSED", "MASTER_SWITCH_CLOSED", "EVALUATION_UNVERIFIABLE", "SCHEMA_V204",
                        "CONDITION", "CONDITION_UNKNOWN");
    }

    /** 区分・閉鎖の理由・開放単位・副入口の文言が4言語にあり、内部の代号（開放単位の key・条件の code・開発の文書名）を含まない。 */
    @Test
    void 文言は4言語にあり開放単位のkeyと条件のcodeと開発の文書名を含まない() throws IOException {
        List<String> keys = new ArrayList<>();
        for (String guide : FeatureConditionGuide.keys()) {
            keys.add("featureEnablement.conditionLabel." + guide);
            keys.add("featureEnablement.conditionMissing." + guide);
            keys.add("featureEnablement.conditionAction." + guide);
        }
        FeatureConditionGuide.closedReasonKeys().forEach(reason -> keys.add("featureEnablement.closedReason." + reason));
        for (Feature feature : Feature.values()) {
            keys.add("featureEnablement.unitName." + feature.name());
            keys.add("featureEnablement.unitAbout." + feature.name());
            keys.add("featureEnablement.unitImpact." + feature.name());
        }
        // 接続の内容の項目・設定の説明と警告も同じ（ENT-FE-C2。「admission」「approval」も出さない）
        com.ses.config.integrationhub.IntegrationHubConfigurationItems.keys()
                .forEach(item -> keys.add("featureEnablement.configItem." + item));
        for (String setting : com.ses.featureenablement.service.FeatureEnablementSettingRules.keys()) {
            keys.add("featureEnablement.settingHelp." + setting);
            keys.add("featureEnablement.settingWiden." + setting);
            keys.add("featureEnablement.settingNarrow." + setting);
            keys.add("featureEnablement.setting.label." + setting);
        }
        for (String subgate : List.of("HOLD_START", "REL", "REG")) {
            keys.add("featureEnablement.subgateName." + subgate);
        }
        for (FeatureConditionScreen screen : FeatureConditionScreen.values()) {
            keys.add("featureEnablement.screen." + screen.key());
        }
        // 確認画面の今の状態と、個人情報の管理者でない管理者に出す文（ENT-FE-C3）
        com.ses.privacy.production.PrivacyProductionConfigurationValidator.INFORMATION_KEYS
                .forEach(information -> keys.add("featureEnablement.information." + information));
        keys.addAll(List.of("featureEnablement.detail.information", "featureEnablement.subgateReady",
                "featureEnablement.subgateNotReady", "featureEnablement.setting.restrictedSet",
                "featureEnablement.setting.restrictedUnset", "featureEnablement.event.restricted"));
        for (String event : List.of("opened", "openedPendingRestart", "closed", "autoClosed", "adminGranted",
                "settingChanged", "settingChangedPrivate", "openConditionExpiring", "openConditionLost", "openConditionUnverifiable", "subgateOpened",
                "subgateClosed")) {
            keys.add("featureEnablement.notice." + event + ".title");
            keys.add("featureEnablement.notice." + event + ".message");
        }
        List<String> forbidden = List.of("NF0", "NF1", "D-0", "DG-", "deploy-runbook", ".kiro", "FEATURE_", "bundle",
                "digest", "barrier", "snapshot", "OPEN_", "SIGN_OFF", "admission", "approval");
        for (String bundle : BUNDLES) {
            Properties messages = load(bundle);
            for (String key : keys) {
                String message = messages.getProperty(key);
                assertThat(message).as(bundle + ": " + key).isNotBlank();
                for (String word : forbidden) {
                    assertThat(message).as(bundle + ": " + key).doesNotContain(word);
                }
            }
        }
        // 日本語の正本の名前（利用者の決定。2026-11-29）
        Properties ja = load("messages.properties");
        assertThat(ja.getProperty("featureEnablement.unitName.NF02")).isEqualTo("お問い合わせ管理と顧客満足度");
        assertThat(ja.getProperty("featureEnablement.unitName.NF03")).isEqualTo("資格・学習・不足スキルの管理");
        assertThat(ja.getProperty("featureEnablement.unitName.NF07_DSAR")).isEqualTo("本人からの開示・訂正・削除の請求");
        assertThat(ja.getProperty("featureEnablement.subgateName.REG")).isEqualTo("保存期間の規則の登録");
    }

    private static Properties load(String bundle) throws IOException {
        Properties properties = new Properties();
        try (Reader reader = new InputStreamReader(FeatureConditionGuideTest.class.getResourceAsStream("/" + bundle),
                StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        return properties;
    }
}
