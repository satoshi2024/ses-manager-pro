package com.ses.featureenablement.condition;

import com.ses.config.feature.Feature;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;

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
                Map.entry("signoff.NF05_SRE_LOAD.missing", FeatureConditionGuide.SIGN_OFF),
                Map.entry("secret.IMPORT_ROW_REFERENCE_HMAC_KEY.missing", FeatureConditionGuide.SECRET_KEY),
                Map.entry("nf05.credential.pepper", FeatureConditionGuide.SECRET_KEY),
                Map.entry("nf05.boundary.publicIdKey", FeatureConditionGuide.SECRET_KEY),
                Map.entry("importCenter.rowReferenceKey.notUsable", FeatureConditionGuide.SECRET_KEY),
                Map.entry(FeatureEnablementCatalog.CODE_NF02_CALENDAR, FeatureConditionGuide.CALENDAR),
                Map.entry(FeatureEnablementCatalog.CODE_NF02_CALENDAR_UNVERIFIABLE,
                        FeatureConditionGuide.CALENDAR_UNVERIFIABLE),
                Map.entry("scheduling.disabled", FeatureConditionGuide.SCHEDULING),
                Map.entry("dualConfirmation.evidenceTypes.outsideAllowed", FeatureConditionGuide.DUAL_EVIDENCE),
                Map.entry(PortalVisibleSinceConditionEvaluator.CODE_UNREADABLE, FeatureConditionGuide.VISIBLE_SINCE),
                Map.entry("importCenter.admission.sourceCodes.missing", FeatureConditionGuide.IMPORT_SOURCES),
                Map.entry("nf05.inbound.configFingerprint.mismatch", FeatureConditionGuide.CONFIGURATION_CHANGED),
                Map.entry("nf05.outbound.configFingerprint.missing", FeatureConditionGuide.CONFIGURATION_CHANGED),
                Map.entry("nf05.inbound.boundTenant.format", FeatureConditionGuide.EXTERNAL_SETTINGS),
                Map.entry("importCenter.permission.otherGroupAllowed[count=2]", FeatureConditionGuide.IMPORT_PERMISSION),
                Map.entry("importCenter.legalEntity.notSingle", FeatureConditionGuide.LEGAL_ENTITY),
                Map.entry("legalEntity.unresolved", FeatureConditionGuide.LEGAL_ENTITY),
                Map.entry(FeatureEnablementCatalog.CODE_NF05_BARRIER_OFF, FeatureConditionGuide.EXTERNAL_STOP),
                Map.entry("barrier.tenantFingerprint.mismatch", FeatureConditionGuide.EXTERNAL_STOP),
                Map.entry("state=STATE_IO_ERROR", FeatureConditionGuide.EXTERNAL_STOP),
                Map.entry("nf05.inbound.allowedClientCidrs.missing", FeatureConditionGuide.EXTERNAL_SETTINGS),
                Map.entry("nf05.outbound.truststore.unverifiable", FeatureConditionGuide.EXTERNAL_SETTINGS),
                Map.entry("decisionBinding.d01.expiresOn.expired", FeatureConditionGuide.PRIVACY_DECISION),
                Map.entry("dsar.dueDaysUnset", FeatureConditionGuide.PRIVACY_DSAR),
                Map.entry("privacyAdmins.insufficient[current=1;required=2]", FeatureConditionGuide.PRIVACY_ADMINISTRATORS),
                Map.entry("privacyAdminGroup.notGrantingPrivacy", FeatureConditionGuide.PRIVACY_ADMINISTRATORS),
                Map.entry("privacyAllow.outsidePrivacyAdmin[custom]", FeatureConditionGuide.PRIVACY_ADMINISTRATORS),
                Map.entry("journal.unreachable", FeatureConditionGuide.JOURNAL),
                Map.entry("evaluator.missing", FeatureConditionGuide.EVALUATOR),
                Map.entry("something.new", FeatureConditionGuide.OTHER));
        expected.forEach((code, guide) -> assertThat(FeatureConditionGuide.of(code)).as(code).isEqualTo(guide));
        assertThat(FeatureConditionGuide.of(null)).isEqualTo(FeatureConditionGuide.OTHER);
        assertThat(FeatureConditionGuide.parentOf("parent.NF02.closed")).isEqualTo(Feature.NF02);
        assertThat(FeatureConditionGuide.parentOf("parent.UNKNOWN.closed")).isNull();
        assertThat(FeatureConditionGuide.parentOf("master.closed")).isNull();
        assertThat(FeatureConditionGuide.keys()).hasSize(FeatureConditionGuide.values().length);
    }

    @Test
    void 閉鎖の理由のcodeは区分になり条件の不成立はCONDITIONになる() {
        assertThat(FeatureConditionGuide.closedReasonKey("MANUAL_OTHER")).isEqualTo("MANUAL_OTHER");
        assertThat(FeatureConditionGuide.closedReasonKey("PARENT_CLOSED")).isEqualTo("PARENT_CLOSED");
        assertThat(FeatureConditionGuide.closedReasonKey("SCHEMA_V204")).isEqualTo("SCHEMA_V204");
        assertThat(FeatureConditionGuide.closedReasonKey("SIGN_OFF_REPLACED_INVALID")).isEqualTo("SIGN_OFF");
        assertThat(FeatureConditionGuide.closedReasonKey("importCenter.admission.complete")).isEqualTo("CONDITION");
        assertThat(FeatureConditionGuide.closedReasonKey(null)).isNull();
        assertThat(FeatureConditionGuide.closedReasonKeys()).containsAll(FeatureEnablementCatalog.MANUAL_CLOSE_REASONS)
                .contains("PARENT_CLOSED", "MASTER_SWITCH_CLOSED", "EVALUATION_UNVERIFIABLE", "SCHEMA_V204", "SIGN_OFF",
                        "CONDITION");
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
        for (String setting : List.of(FeatureEnablementCatalog.SETTING_NF02_VISIBLE_SINCE,
                FeatureEnablementCatalog.SETTING_NF06_SOURCE_CODES)) {
            keys.add("featureEnablement.settingHelp." + setting);
            keys.add("featureEnablement.settingWiden." + setting);
            keys.add("featureEnablement.settingNarrow." + setting);
            keys.add("featureEnablement.setting.label." + setting);
        }
        for (String subgate : List.of("HOLD_START", "REL", "REG")) {
            keys.add("featureEnablement.subgateName." + subgate);
        }
        for (String event : List.of("opened", "openedPendingRestart", "closed", "autoClosed", "adminGranted",
                "settingChanged", "openConditionExpiring", "openConditionLost", "openConditionUnverifiable", "subgateOpened",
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
