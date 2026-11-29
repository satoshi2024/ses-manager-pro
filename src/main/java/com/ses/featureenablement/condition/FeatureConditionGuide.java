package com.ses.featureenablement.condition;

import com.ses.config.feature.Feature;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * 条件の code を、画面と通知で使う業務の言葉の区分へ直す（ENT-FE-C1。requirements §2 の D-13。画面に内部の code を出さない）。区分ごとに
 * 「条件の名前」「何が足りないか」「誰が何をすればよいか」の文を4言語の bundle（{@code featureEnablement.conditionLabel.}・
 * {@code conditionMissing.}・{@code conditionAction.} の後に {@link #key()}）に持つ。
 *
 * <p>評価器が新しい code を足した時は、ここへ区分を足す（どれにも当たらない code は {@link #OTHER}）。
 * {@code FeatureConditionGuideTest} が既知の code の区分と、区分の文の有無を確かめる。</p>
 */
public enum FeatureConditionGuide {

    MASTER("master", "master."),
    PARENT("parent", "parent."),
    SIGN_OFF("signOff", "signoff."),
    /** 全社共通の暦を照会できない（{@link #CALENDAR} より先に判定する）。 */
    CALENDAR_UNVERIFIABLE("calendarUnverifiable", "calendar.companyWide.unverifiable"),
    CALENDAR("calendar", "calendar."),
    SCHEDULING("scheduling", "scheduling."),
    DUAL_EVIDENCE("dualEvidence", "dualConfirmation."),
    VISIBLE_SINCE("visibleSince", "setting.visibleSince."),
    SECRET_KEY("secretKey", "secret.", "nf05.credential.", "nf05.boundary.publicIdKey", "importCenter.rowReferenceKey."),
    IMPORT_SOURCES("importSources", "importCenter.admission."),
    IMPORT_PERMISSION("importPermission", "importCenter.permission."),
    LEGAL_ENTITY("legalEntity", "importCenter.legalEntity.", "legalEntity."),
    EXTERNAL_STOP("externalStop", "barrier.", "state="),
    /** 開いた時から配備の設定が変わった（{@link #EXTERNAL_SETTINGS} より先に判定する）。 */
    CONFIGURATION_CHANGED("configurationChanged", "nf05.inbound.configFingerprint.", "nf05.outbound.configFingerprint."),
    EXTERNAL_SETTINGS("externalSettings", "nf05."),
    PRIVACY_DECISION("privacyDecision", "decisionBinding."),
    PRIVACY_DSAR("privacyDsar", "dsar."),
    PRIVACY_ADMINISTRATORS("privacyAdministrators", "privacyAdmins.", "privacyAdminGroup.", "privacyAllow."),
    JOURNAL("journal", "journal."),
    EVALUATOR("evaluator", "evaluator."),
    OTHER("other");

    /** 閉鎖の理由の区分（{@code featureEnablement.closedReason.} の後に続く）のうち、条件の不成立によるもの。 */
    public static final String REASON_CONDITION = "CONDITION";
    /** 署名に依る閉鎖（取消し・差替え・失効・欠落）の区分。 */
    public static final String REASON_SIGN_OFF = "SIGN_OFF";
    /** system の閉鎖の理由の code のうち、そのまま区分にするもの。 */
    private static final Set<String> SYSTEM_REASONS = Set.of("PARENT_CLOSED", "MASTER_SWITCH_CLOSED",
            "EVALUATION_UNVERIFIABLE", "SCHEMA_V204");

    private final String key;
    private final List<String> prefixes;

    FeatureConditionGuide(String key, String... prefixes) {
        this.key = key;
        this.prefixes = List.of(prefixes);
    }

    /** 文言の key の末尾。 */
    public String key() {
        return key;
    }

    /** 条件の code の区分（当たらなければ {@link #OTHER}）。 */
    public static FeatureConditionGuide of(String code) {
        if (code != null) {
            for (FeatureConditionGuide guide : values()) {
                for (String prefix : guide.prefixes) {
                    if (code.startsWith(prefix)) {
                        return guide;
                    }
                }
            }
        }
        return OTHER;
    }

    /** 親の条件の code（{@code parent.<key>.<成否>}）が指す開放単位（それ以外は null）。 */
    public static Feature parentOf(String code) {
        if (code == null || !code.startsWith("parent.")) {
            return null;
        }
        String[] parts = code.split("\\.");
        for (Feature feature : Feature.values()) {
            if (parts.length > 1 && feature.name().equals(parts[1])) {
                return feature;
            }
        }
        return null;
    }

    /** 閉鎖の理由の code の区分（{@code featureEnablement.closedReason.} の後に続く値。null・空は null）。 */
    public static String closedReasonKey(String reasonCode) {
        if (reasonCode == null || reasonCode.isBlank()) {
            return null;
        }
        if (SYSTEM_REASONS.contains(reasonCode)
                || FeatureEnablementCatalog.MANUAL_CLOSE_REASONS.contains(reasonCode)) {
            return reasonCode;
        }
        return reasonCode.startsWith("SIGN_OFF_") ? REASON_SIGN_OFF : REASON_CONDITION;
    }

    /** 閉鎖の理由の区分の値域（画面と通知の文言の網羅の検査に使う）。 */
    public static Set<String> closedReasonKeys() {
        Set<String> keys = new TreeSet<>(SYSTEM_REASONS);
        keys.addAll(FeatureEnablementCatalog.MANUAL_CLOSE_REASONS);
        keys.add(REASON_SIGN_OFF);
        keys.add(REASON_CONDITION);
        return keys;
    }

    /** 条件の区分の文言の key の値域。 */
    public static Set<String> keys() {
        Set<String> keys = new TreeSet<>();
        for (FeatureConditionGuide guide : values()) {
            keys.add(guide.key);
        }
        return keys;
    }
}
