package com.ses.featureenablement.condition;

import com.ses.config.feature.Feature;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 条件の code を、画面と通知で使う業務の言葉の区分へ直す（ENT-FE-C1。requirements §2 の D-13。画面に内部の code を出さない）。区分ごとに
 * 「条件の名前」「何が足りないか」「誰が何をすればよいか」の文を4言語の bundle（{@code featureEnablement.conditionLabel.}・
 * {@code conditionMissing.}・{@code conditionAction.} の後に {@link #key()}）に持つ。
 *
 * <ul>
 *   <li>区分は条件の code とほぼ1対1にする（NF05・NF06・NF07 の細かい設定も1つずつ。どれが足りないかが画面で分かる。ENT-FE-C1b・C3）。
 *       評価器が新しい code を足した時は、ここへ区分を足す（どれにも当たらない code は {@link #OTHER}）。</li>
 *   <li>確かめられなかった条件（{@code UNVERIFIABLE}）も同じ区分の文を出し、その後に「少し待って…」を足す（画面）。文が食い違わないよう、
 *       確かめられない code は、条件の不成立の code と区分を分ける（{@code FeatureConditionGuideTest}）。</li>
 *   <li>「誰が何をすればよいか」は、画面で直せる時だけ {@link #screen()} の画面を指す（文の {@code {1}}）。画面で直せない条件は
 *       {@code null} で、文は「システムの管理担当に」依頼・連絡する形にし、存在しない画面や、直らない操作を指さない。画面を新しく作った
 *       時に直すのは、この表の画面と4言語の文だけ（{@code FeatureConditionGuideTest}）。</li>
 * </ul>
 */
public enum FeatureConditionGuide {

    MASTER("master", null, "master."),
    PARENT("parent", FeatureConditionScreen.UNITS, "parent."),
    /** 全社共通の暦を照会できない（{@link #CALENDAR} より先に判定する）。 */
    CALENDAR_UNVERIFIABLE("calendarUnverifiable", null, "calendar.companyWide.unverifiable"),
    CALENDAR("calendar", FeatureConditionScreen.WORK_CALENDAR, "calendar."),
    SCHEDULING("scheduling", null, "scheduling."),
    /**
     * 使えない種類の証跡を持つ template・task。旧い版・無効な版の template も案件の作成で選べるため、使われていない版も数える
     * （{@code LifecycleTemplateTaskMapper#countEvidenceTypesOutsideAllowed}）。画面で保存し直しても新しい版ができるだけで旧い版は
     * 残るので、画面の操作を案内しない。
     */
    DUAL_EVIDENCE_UNREADABLE("dualEvidenceUnreadable", null, "dualConfirmation.evidenceTypes.unverifiable"),
    DUAL_EVIDENCE("dualEvidence", null, "dualConfirmation."),
    VISIBLE_SINCE("visibleSince", FeatureConditionScreen.SETTINGS, "setting.visibleSince."),
    // NF05 の鍵と証明書
    PUBLIC_ID_KEY("publicIdKey", null, "secret.INTEGRATION_HUB_PUBLIC_ID_KEY.", "nf05.boundary.publicIdKey"),
    CRYPTO_KEY("cryptoKey", null, "secret.INTEGRATION_HUB_CRYPTO_CURRENT_KEY_VERSION.", "nf05.credential.cryptoKey"),
    CREDENTIAL_KEY_REUSED("credentialKeyReused", null, "nf05.credential.pepperReused"),
    CREDENTIAL_KEY("credentialKey", null, "secret.INTEGRATION_HUB_CRYPTO_CREDENTIAL_HASH_PEPPER.", "nf05.credential.pepper"),
    EXTERNAL_CERTIFICATE("externalCertificate", null, "secret.INTEGRATION_HUB_TRUSTSTORE_PATH.", "nf05.boundary.truststore"),
    EXTERNAL_CERTIFICATE_PASSWORD("externalCertificatePassword", null, "secret.INTEGRATION_HUB_TRUSTSTORE_PASSWORD."),
    EXTERNAL_CERTIFICATE_UNREADABLE("externalCertificateUnreadable", null, "nf05.outbound.truststore."),
    // NF06
    IMPORT_KEY("importKey", null, "secret.IMPORT_ROW_REFERENCE_HMAC_KEY."),
    IMPORT_KEY_UNUSABLE("importKeyUnusable", null, "importCenter.rowReferenceKey."),
    IMPORT_IDENTITY_KEY_UNREADABLE("importIdentityKeyUnreadable", null, "importCenter.identityKey.unverifiable"),
    IMPORT_IDENTITY_KEY("importIdentityKey", null, "importCenter.identityKey."),
    // NF07 の保全の記録の保存先（Journal）の接続の設定と鍵
    JOURNAL_SETTINGS("journalSettings", null, "secret.PRIVACY_JOURNAL_"),
    SECRET_KEY("secretKey", null, "secret.", "nf05.credential."),
    IMPORT_SOURCES_FORMAT("importSourcesFormat", FeatureConditionScreen.SETTINGS, "importCenter.admission.sourceCodes.format"),
    IMPORT_SOURCES_LIMIT("importSourcesLimit", FeatureConditionScreen.SETTINGS, "importCenter.admission.sourceCodes.tooMany"),
    IMPORT_ENVIRONMENT("importEnvironment", null, "importCenter.admission.tenantId."),
    IMPORT_SOURCES("importSources", FeatureConditionScreen.SETTINGS, "importCenter.admission."),
    // グループの権限の行・有効かどうかを変える画面は無い（権限グループの割当ての画面は、利用者への割当てだけ）
    IMPORT_PERMISSION_OTHERS("importPermissionOthers", null, "importCenter.permission.otherGroupAllowed"),
    IMPORT_PERMISSION_GROUP("importPermissionGroup", null, "importCenter.permission.adminGroup.missing"),
    IMPORT_PERMISSION_UNREADABLE("importPermissionUnreadable", null, "importCenter.permission.unverifiable"),
    IMPORT_PERMISSION("importPermission", null, "importCenter.permission."),
    LEGAL_ENTITY_UNREADABLE("legalEntityUnreadable", null, "importCenter.legalEntity.unverifiable"),
    LEGAL_ENTITY("legalEntity", FeatureConditionScreen.ORGANIZATION, "importCenter.legalEntity."),
    LEGAL_ENTITY_UNRESOLVED_UNREADABLE("legalEntityUnresolvedUnreadable", null, "legalEntity.unverifiable",
            "LEGAL_ENTITY_UNVERIFIABLE"),
    /** 番号の無い記録の件数と扱いは、組織管理の「全ての組織に法人を割り当てる」の件数の確認に出る。 */
    LEGAL_ENTITY_UNRESOLVED("legalEntityUnresolved", FeatureConditionScreen.ORGANIZATION, "legalEntity.", "LEGAL_ENTITY_"),
    // NF05 の接続の設定
    EXTERNAL_STOP_RECORD("externalStopRecord", null, "barrier.tenantFingerprint"),
    EXTERNAL_STOP("externalStop", null, "barrier."),
    EXTERNAL_STOP_UNREADABLE("externalStopUnreadable", null, "state="),
    /** 開いた時の接続の内容の記録が無い・その後に変わった（{@link #EXTERNAL_SETTINGS} より先に判定する）。 */
    CONFIGURATION_MISSING("configurationMissing", FeatureConditionScreen.UNITS, "nf05.inbound.configFingerprint.missing",
            "nf05.outbound.configFingerprint.missing"),
    CONFIGURATION_CHANGED("configurationChanged", FeatureConditionScreen.UNITS, "nf05.inbound.configFingerprint.",
            "nf05.outbound.configFingerprint."),
    EXTERNAL_CLIENTS("externalClients", null, "nf05.inbound.allowedClientCidrs.missing"),
    EXTERNAL_CLIENTS_WIDE("externalClientsWide", null, "nf05.inbound.allowedClientCidrs."),
    EXTERNAL_PROXIES("externalProxies", null, "nf05.inbound.trustedProxies."),
    EXTERNAL_PROXIES_OVERLAP("externalProxiesOverlap", null, "nf05.inbound.trustedProxy.overlap"),
    EXTERNAL_PROXIES_WIDE("externalProxiesWide", null, "nf05.inbound.trustedProxy."),
    EXTERNAL_FORWARDED("externalForwarded", null, "nf05.inbound.forwardedHeader"),
    EXTERNAL_DESTINATIONS("externalDestinations", null, "nf05.outbound.allowedDestinations.missing"),
    EXTERNAL_DESTINATIONS_INVALID("externalDestinationsInvalid", null, "nf05.outbound.allowedDestinations."),
    EXTERNAL_SEND_MODE("externalSendMode", null, "nf05.outbound.providerMode"),
    EXTERNAL_SEND_MODE_TEST("externalSendModeTest", null, "nf05.providerMode."),
    EXTERNAL_TEST_PORTS("externalTestPorts", null, "nf05.loopbackPorts"),
    EXTERNAL_TEST_PORTS_MISSING("externalTestPortsMissing", null, "nf05.boundary.loopbackPorts"),
    EXTERNAL_TOPOLOGY("externalTopology", null, "nf05.boundary.topology"),
    EXTERNAL_ENVIRONMENT("externalEnvironment", null, "nf05.inbound.boundTenant.", "nf05.outbound.boundTenant."),
    EXTERNAL_SETTINGS("externalSettings", null, "nf05."),
    // NF07 の本人請求の設定（個人情報の管理者が画面で入れる）と、本人の記録の検索元
    PRIVACY_DSAR_DUE_DAYS("dsarDueDays", FeatureConditionScreen.SETTINGS, "dsar.dueDays"),
    PRIVACY_DSAR_PACKAGE_MAX_AGE("dsarPackageMaxAge", FeatureConditionScreen.SETTINGS, "dsar.packageMaxAge"),
    PRIVACY_DSAR_IDENTITY_RULE("dsarIdentityRule", FeatureConditionScreen.SETTINGS, "dsar.identityRule"),
    PRIVACY_DSAR_PROVIDERS("dsarProviders", null, "dsar.providers"),
    PRIVACY_DSAR("privacyDsar", null, "dsar."),
    // NF07 の個人情報の管理者（利用者への割当ては画面で直せる。グループの権限の行・有効かどうかを変える画面は無い）
    PRIVACY_ADMINISTRATORS_UNREADABLE("privacyAdministratorsUnreadable", null, "privacyAdmins.unverifiable",
            "privacyAdminGroup.unverifiable", "privacyAllow.unverifiable"),
    PRIVACY_LOGIN("privacyLogin", null, "privacyAdmins.oidcProviderUnavailable"),
    PRIVACY_ADMINISTRATORS("privacyAdministrators", FeatureConditionScreen.PERMISSION_GROUPS, "privacyAdmins."),
    PRIVACY_PERMISSION_GROUP("privacyPermissionGroup", null, "privacyAdminGroup."),
    PRIVACY_PERMISSION_OTHERS("privacyPermissionOthers", null, "privacyAllow."),
    // NF07 の保全の記録の保存先（Journal）。直し方（誰が何を直すか）ごとに分ける
    JOURNAL_UNREADABLE("journalUnreadable", null, "journal.unreachable", "journal.timeout", "journal.verifier.unverifiable",
            "journal.unverifiable", "journal.instance.unverifiable", "journal.instance.serverUuid.unverifiable",
            "journal.privilege.unverifiable", "journal.schema.unverifiable", "journal.flyway.history.unverifiable",
            "journal.projection.unverifiable"),
    JOURNAL_NOT_CONFIGURED("journalNotConfigured", null, "journal.notConfigured"),
    JOURNAL_SAME_SERVER("journalSameServer", null, "journal.instance.sameServerAsApplication"),
    JOURNAL_READ_ONLY("journalReadOnly", null, "journal.instance.readOnly", "journal.instance.superReadOnly"),
    JOURNAL_PERMISSION("journalPermission", null, "journal.privilege."),
    JOURNAL_DURABILITY("journalDurability", null, "journal.durability."),
    /** 接続の設定が違う・別の保存先につながっている（{@link #JOURNAL_SCHEMA} より先に判定する）。 */
    JOURNAL_CONNECTION("journalConnection", null, "journal.contract.", "journal.session.", "journal.instance.",
            "journal.schema.databaseMismatch", "journal.projection."),
    JOURNAL_SCHEMA("journalSchema", null, "journal.schema.", "journal.flyway."),
    JOURNAL("journal", null, "journal."),
    /** 確認画面に出す接続の内容を作れない（開く操作・内容の確認だけ）。 */
    CONFIGURATION_UNAVAILABLE("configurationUnavailable", null, "configuration."),
    EVALUATOR("evaluator", null, "evaluator."),
    OTHER("other", null);

    /** 閉鎖の理由の区分（{@code featureEnablement.closedReason.} の後に続く）のうち、条件の不成立によるもの（条件の名前を続ける）。 */
    public static final String REASON_CONDITION = "CONDITION";
    /** 条件の不成立だが、どの条件かの記録が無いもの。 */
    public static final String REASON_CONDITION_UNKNOWN = "CONDITION_UNKNOWN";
    /** 条件を確かめられなかった・確かめられるようになった（閉鎖ではない履歴。条件の名前を続ける）。 */
    public static final String REASON_UNVERIFIABLE = "UNVERIFIABLE";
    public static final String REASON_RECOVERED = "RECOVERED";
    /** 起動の時に条件を確かめられなかった（条件の名前を続ける）。 */
    public static final String REASON_BOOT_UNVERIFIABLE = "BOOT_UNVERIFIABLE";
    /** 起動の時に状態を読めなかった。 */
    public static final String REASON_BOOT_READ_FAILED = "BOOT_READ_FAILED";
    /** 再起動の後の反映を書けなかった。 */
    public static final String REASON_RESTART_NOT_APPLIED = "RESTART_NOT_APPLIED";
    /** 起動の時に開いている状態ではなかった・起動の時の安全の検査で止めた。 */
    public static final String REASON_BOOT_STATE = "BOOT_STATE";
    public static final String REASON_BOOT_SAFETY = "BOOT_SAFETY";
    /** 条件の名前を続ける区分。 */
    private static final Set<String> WITH_CONDITION = Set.of(REASON_CONDITION, REASON_UNVERIFIABLE, REASON_RECOVERED,
            REASON_BOOT_UNVERIFIABLE);
    /** 閉鎖ではない履歴の区分。 */
    private static final Set<String> EVENT_REASONS = Set.of(REASON_UNVERIFIABLE, REASON_RECOVERED,
            REASON_BOOT_UNVERIFIABLE, REASON_BOOT_READ_FAILED);
    /** system の閉鎖の理由の code のうち、そのまま区分にするもの。 */
    private static final Set<String> SYSTEM_REASONS = Set.of("PARENT_CLOSED", "MASTER_SWITCH_CLOSED",
            "EVALUATION_UNVERIFIABLE", "SCHEMA_V204");
    /** system の閉鎖の理由の code → 区分（条件の code ではないもの）。 */
    private static final Map<String, String> SYSTEM_REASON_CODES = Map.of(
            "CONDITION_UNSATISFIED", REASON_CONDITION_UNKNOWN,
            "NF05_RESTART_NOT_APPLIED", REASON_RESTART_NOT_APPLIED,
            "NF05_BOOT_READ_FAILED", REASON_BOOT_READ_FAILED,
            "nf05.boot.safetyNet", REASON_BOOT_SAFETY);

    private final String key;
    private final FeatureConditionScreen screen;
    private final List<String> prefixes;

    FeatureConditionGuide(String key, FeatureConditionScreen screen, String... prefixes) {
        this.key = key;
        this.screen = screen;
        this.prefixes = List.of(prefixes);
    }

    /** 文言の key の末尾。 */
    public String key() {
        return key;
    }

    /** 直す画面（文の {@code {1}} に入る名前。画面で直せない条件は null）。 */
    public FeatureConditionScreen screen() {
        return screen;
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
        if (SYSTEM_REASON_CODES.containsKey(reasonCode)) {
            return SYSTEM_REASON_CODES.get(reasonCode);
        }
        if (reasonCode.startsWith("state.")) {
            return REASON_BOOT_STATE;
        }
        // 撤去した署名に依る閉鎖（古い履歴の行だけ。ENT-FE-C4）は、条件の名前を続けない
        return reasonCode.startsWith("SIGN_OFF_") ? REASON_CONDITION_UNKNOWN : REASON_CONDITION;
    }

    /**
     * 履歴の理由の区分。閉鎖ではない事象（条件を確かめられなかった・確かめられるようになった・起動の時に読めなかった等）は、閉鎖の理由と
     * 分ける（「足りなくなったため」と出さない。ENT-FE-C1b の P3-9）。
     */
    public static String eventReasonKey(String eventType, String reasonCode) {
        if (eventType != null) {
            switch (eventType) {
                case "EVALUATION_UNVERIFIABLE":
                    return REASON_UNVERIFIABLE;
                case "EVALUATION_RECOVERED":
                    return REASON_RECOVERED;
                case "BOOT_UNVERIFIABLE":
                    return REASON_BOOT_UNVERIFIABLE;
                case "BOOT_READ_FAILED":
                    return REASON_BOOT_READ_FAILED;
                default:
                    break;
            }
        }
        return closedReasonKey(reasonCode);
    }

    /** 理由の区分に続ける条件の区分（条件の名前を続けない区分・理由の code が無い時は null）。 */
    public static FeatureConditionGuide reasonCondition(String reasonKey, String reasonCode) {
        return reasonKey != null && reasonCode != null && !reasonCode.isBlank() && WITH_CONDITION.contains(reasonKey)
                ? of(reasonCode) : null;
    }

    /** 閉鎖と履歴の理由の区分の値域（画面と通知の文言の網羅の検査に使う）。 */
    public static Set<String> closedReasonKeys() {
        Set<String> keys = new TreeSet<>(SYSTEM_REASONS);
        keys.addAll(FeatureEnablementCatalog.MANUAL_CLOSE_REASONS);
        keys.addAll(SYSTEM_REASON_CODES.values());
        keys.addAll(EVENT_REASONS);
        keys.add(REASON_BOOT_STATE);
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
