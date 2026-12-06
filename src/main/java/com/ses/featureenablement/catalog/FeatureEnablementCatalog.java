package com.ses.featureenablement.catalog;

import com.ses.config.feature.Feature;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 機能の開放の目録（feature-enablement-console design §4.1。code の正本で、文書は requirements §6）。
 *
 * <p>開放単位ごとに、親・再起動の要否・NF07 の印・条件になる鍵・固有の評価器の要否・開放の時だけの条件と開放の遷移の前提の code・
 * 副入口・出処を持つ。値（鍵）は持たない。{@code database} の源（prod の既定）では全 13 件の開放単位を DB の開放状態で開閉する
 * （FE-E02）。総スイッチ・親と、開放単位ごとの技術の条件だけで開閉する（requirements §2 の D-12）。</p>
 */
public final class FeatureEnablementCatalog {

    /** NF02 の公開範囲の設定の key（{@code t_feature_enablement_setting.setting_key}）。 */
    public static final String SETTING_NF02_VISIBLE_SINCE = "nf02-customer-portal.visible-since";
    /** NF06 の取り込みを許す元のシステムの名単の設定の key（カンマ区切りの source code）。 */
    public static final String SETTING_NF06_SOURCE_CODES = "nf06.import-admission.source-codes";
    /** 本人請求への回答の日数の設定の key（受付日からの暦日数）。 */
    public static final String SETTING_NF07_DUE_DAYS = "nf07.dsar.due-days";
    /** 本人に開示する資料を保存する期間の設定の key。 */
    public static final String SETTING_NF07_PACKAGE_MAX_AGE = "nf07.dsar.package-max-age";
    /** 本人確認の手順書の名称と版の設定の key。 */
    public static final String SETTING_NF07_IDENTITY_RULE = "nf07.dsar.identity-rule-ref";
    /** NF02 の全社共通カレンダー（開放の時だけの条件。D-9）。評価器は {@code WorkCalendarConditionEvaluator}（FE-A11）。 */
    public static final String CODE_NF02_CALENDAR = "calendar.companyWide";
    /**
     * NF02 の暦を照会できない時の code（評価できない類。開放の時だけの条件のまま扱い、照会の失敗で NF02 を自動閉鎖しない。D-9。
     * 開く操作では評価できない条件として 409）。
     */
    public static final String CODE_NF02_CALENDAR_UNVERIFIABLE = "calendar.companyWide.unverifiable";
    /** NF05 outbound の barrier の OFF の記録（開放の遷移の前提）。評価器は {@code IntegrationHubEnablementConditions}（FE-D05）。 */
    public static final String CODE_NF05_BARRIER_OFF = "barrier.offRecorded";

    /**
     * 手動の閉鎖の理由の区分（{@code closed_reason} に入る。system の理由（{@code PARENT_CLOSED}・{@code MASTER_SWITCH_CLOSED} 等）と
     * 混ざらないよう {@code MANUAL_} で始まる値だけ。画面は選択肢で出す。review rb-fe-a1 P3-4）。
     */
    public static final List<String> MANUAL_CLOSE_REASONS = List.of("MANUAL_OWNER_DECISION", "MANUAL_SECURITY_INCIDENT",
            "MANUAL_CONDITION_DOUBT", "MANUAL_OPERATION_ERROR", "MANUAL_VERIFICATION", "MANUAL_OTHER");

    /**
     * 「評価できない類」の code（design §4.2。review P2-1）。既存の検査が照会の失敗を違反 code に変えて返す場合も、registry が
     * {@code UNVERIFIABLE} に直す。{@code *.unverifiable}、{@code *.unverifiable[...]}、{@code journal.unreachable}、
     * {@code journal.timeout}、{@code evaluator.*}、{@code state=STATE_IO_ERROR}。
     */
    private static final List<Pattern> UNVERIFIABLE_CODES = List.of(
            Pattern.compile("^[A-Za-z0-9_.\\-]+\\.unverifiable(\\[[^\\]]*])?$"),
            Pattern.compile("^journal\\.(unreachable|timeout)(\\[[^\\]]*])?$"),
            Pattern.compile("^evaluator\\.[A-Za-z0-9_.\\-]+(\\[[^\\]]*])?$"),
            Pattern.compile("^state=STATE_IO_ERROR$"));

    private final Map<Feature, UnitDefinition> units;

    private FeatureEnablementCatalog(Map<Feature, UnitDefinition> units) {
        this.units = Collections.unmodifiableMap(new EnumMap<>(units));
    }

    /** 全ての開放単位（{@link Feature} の順）。 */
    public Collection<UnitDefinition> units() {
        return units.values();
    }

    /** 開放単位の行（目録に無い開放単位は無い。{@code FeatureEnablementCatalogCoverageTest}）。 */
    public UnitDefinition unit(Feature feature) {
        UnitDefinition unit = units.get(Objects.requireNonNull(feature, "feature"));
        if (unit == null) {
            throw new IllegalArgumentException("目録に無い開放単位: " + feature.name());
        }
        return unit;
    }

    /** 開放単位の子（親の閉鎖で自動閉鎖する。design §5.5）。 */
    public List<Feature> children(Feature parent) {
        List<Feature> children = new ArrayList<>();
        for (Feature feature : Feature.values()) {
            if (feature.parent().filter(parent::equals).isPresent()) {
                children.add(feature);
            }
        }
        return List.copyOf(children);
    }

    /**
     * 開放単位に関係する設定の key（確認画面に今の値を出し、操作の指紋に値を含める。ENT-FE-C1）。
     */
    public static List<String> settingsOf(Feature feature) {
        return switch (feature) {
            case NF02_CUSTOMER_PORTAL -> List.of(SETTING_NF02_VISIBLE_SINCE);
            case NF06 -> List.of(SETTING_NF06_SOURCE_CODES);
            case NF07_DSAR -> List.of(SETTING_NF07_DUE_DAYS, SETTING_NF07_PACKAGE_MAX_AGE, SETTING_NF07_IDENTITY_RULE);
            default -> List.of();
        };
    }

    /**
     * 配備の設定の指紋を持つ開放単位か（NF05。開く操作が開放状態の行に残し、以後の評価が今の設定と照合する。確認画面に設定の内容を出し、
     * 「この内容で開く」の印を要する。ENT-FE-C2）。
     */
    public static boolean hasConfigFingerprint(Feature feature) {
        return feature == Feature.NF05_INBOUND || feature == Feature.NF05_OUTBOUND;
    }

    /** 「評価できない類」の code か（design §4.2）。 */
    public static boolean isUnverifiableCode(String code) {
        if (code == null) {
            return false;
        }
        for (Pattern pattern : UNVERIFIABLE_CODES) {
            if (pattern.matcher(code).matches()) {
                return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- 正本

    /**
     * 本番の目録（全 13 件。NF08 は含めない。D-6）。出処の「RB」は {@code deploy-runbook.md}、「FS」は {@code feature-switches.md}。
     */
    public static FeatureEnablementCatalog standard() {
        Builder b = new Builder();

        // NF01 本体（requirements §6.1）
        b.unit(Feature.NF01, false, false, false, List.of(), List.of("FS 4.2"));

        // NF01 二者確認（§6.2）。証跡種別の検査は LifecycleDualConfirmationEnablementConditions（FE-B01）
        b.unit(Feature.NF01_DUAL_CONFIRMATION, false, false, true, List.of(), List.of("FS 4.9・4.9.5"));

        // NF02 本体（§6.3）。全社共通カレンダーは開放の時だけの条件（D-9）。評価器は FE-A11
        b.unit(Feature.NF02, false, false, true, List.of(),
                List.of("ServiceSlaCalculator.findCalendarForScope の4段目", "FS 4.3"));
        b.openOnly(Feature.NF02, CODE_NF02_CALENDAR);
        b.openOnly(Feature.NF02, CODE_NF02_CALENDAR_UNVERIFIABLE);

        // NF02 顧客ポータルの問い合わせ（§6.4）。公開範囲の値の形の検査は PortalVisibleSinceConditionEvaluator
        b.unit(Feature.NF02_CUSTOMER_PORTAL, false, false, false, List.of(), List.of("FS 4.3.1"));

        // NF03 本体（§6.5）。資格番号の暗号鍵は常時（起動時に必須）で条件にしない
        b.unit(Feature.NF03, false, false, false, List.of(), List.of("FS 4.6"));

        // NF03 資格番号（§6.6）
        b.unit(Feature.NF03_CERTIFICATION_PII, false, false, false, List.of(), List.of("FS 4.6"));

        // NF04（§6.7）。PWA_CONTEXT_SECRET は常時
        b.unit(Feature.NF04, false, false, false, List.of(), List.of("FS 4.4"));

        // NF05 inbound（§6.8）。開くのは次の起動。評価器は IntegrationHubEnablementConditions（FE-D05。評価できない類の code は
        // state=STATE_IO_ERROR・nf05.outbound.truststore.unverifiable・legalEntity.unverifiable）
        List<KeyRequirement> nf05Keys = List.of(
                new KeyRequirement("INTEGRATION_HUB_PUBLIC_ID_KEY", "integration.hub.public-api.public-id-key"),
                new KeyRequirement("INTEGRATION_HUB_CRYPTO_CURRENT_KEY_VERSION", "integration.hub.crypto.current-key-version"),
                new KeyRequirement("INTEGRATION_HUB_CRYPTO_CREDENTIAL_HASH_PEPPER",
                        "integration.hub.crypto.credential-hash-pepper"));
        b.unit(Feature.NF05_INBOUND, true, false, true, nf05Keys,
                List.of("IntegrationHubProductionEnablementPolicy（credential・inbound・指紋の検査）",
                        "IntegrationHubExternalApiProperties.validateBoundaries", "RB §1.0 の NF05", "FS 4.10"));

        // NF05 outbound（§6.9）。barrier の OFF の記録は開放の遷移の前提
        List<KeyRequirement> outboundKeys = new ArrayList<>(nf05Keys);
        outboundKeys.add(new KeyRequirement("INTEGRATION_HUB_TRUSTSTORE_PATH",
                "integration.hub.external-transport.truststore-path"));
        outboundKeys.add(new KeyRequirement("INTEGRATION_HUB_TRUSTSTORE_PASSWORD",
                "integration.hub.external-transport.truststore-password"));
        b.unit(Feature.NF05_OUTBOUND, true, false, true, outboundKeys,
                List.of("IntegrationHubProductionEnablementPolicy（credential・outbound・指紋の検査）",
                        "IntegrationHubOutboundStartupBarrier", "RB §1.7 B「NF05 outbound の OFF の記録」", "FS 4.10"));
        b.openTransition(Feature.NF05_OUTBOUND, CODE_NF05_BARRIER_OFF);

        // NF06（§6.10）。評価器は ImportCenterEnablementConditions（FE-B02）
        b.unit(Feature.NF06, false, false, true,
                List.of(new KeyRequirement("IMPORT_ROW_REFERENCE_HMAC_KEY", "app.import-center.row-reference.hmac-key")),
                List.of("ImportAdmissionPolicy.evaluate・ImportSourceRowReference.state", "FS 4.8"));

        // NF07 保持・保全（§6.11）。評価器は PrivacyProductionConfigurationValidator（prod だけ。FE-C05）。副入口（hold の開始・解除、保存
        // 期間の規則の登録と有効化）は、それぞれの入口の技術の条件だけで要求ごとに開閉する（ENT-FE-C3）
        List<KeyRequirement> journalKeys = List.of(
                new KeyRequirement("PRIVACY_JOURNAL_DATASOURCE_URL", "privacy.journal.datasource.url"),
                new KeyRequirement("PRIVACY_JOURNAL_DATASOURCE_USERNAME", "privacy.journal.datasource.username"),
                new KeyRequirement("PRIVACY_JOURNAL_DATASOURCE_PASSWORD", "privacy.journal.datasource.password"),
                new KeyRequirement("PRIVACY_JOURNAL_JOURNALID", "privacy.journal.journal-id"));
        b.unit(Feature.NF07_RETENTION, false, true, true, journalKeys,
                List.of("PrivacyProductionConfigurationValidator.validate", "PrivacyJournalStartupVerifier.enforce",
                        "FS 4.7.2 の表の 2〜4・6"));
        for (String code : List.of("HOLD_START", "REL", "REG")) {
            b.subgate(new Subgate(code, Feature.NF07_RETENTION));
        }

        // NF07 本人請求（§6.12）。期限日数・開示の保存期間・本人確認の手順書は画面で変える設定
        b.unit(Feature.NF07_DSAR, false, true, true, List.of(),
                List.of("PrivacyProductionConfigurationValidator.validateDsarPrerequisites", "FS 4.7.2 の表の 2〜5"));

        // NF10（§6.13）。scheduler 無効は警告だけ（ADVISORY。評価器は SchedulingConditionEvaluator。FE-A11）
        b.unit(Feature.NF10, false, false, false, List.of(), List.of("FS 4.5"));

        return b.build();
    }

    /** 目録の組立て。 */
    private static final class Builder {

        private final Map<Feature, UnitDefinition> units = new EnumMap<>(Feature.class);

        void unit(Feature feature, boolean restartRequired, boolean privacyUnit, boolean specificEvaluatorRequired,
                  List<KeyRequirement> keys, List<String> sources) {
            units.put(feature, new UnitDefinition(feature, restartRequired, privacyUnit, keys,
                    specificEvaluatorRequired, Set.of(), Set.of(), List.of(), sources));
        }

        void openOnly(Feature feature, String code) {
            UnitDefinition unit = units.get(feature);
            Set<String> codes = new LinkedHashSet<>(unit.openOnlyCodes());
            codes.add(code);
            replace(unit, codes, unit.openTransitionCodes(), unit.subgates());
        }

        void openTransition(Feature feature, String code) {
            UnitDefinition unit = units.get(feature);
            Set<String> codes = new LinkedHashSet<>(unit.openTransitionCodes());
            codes.add(code);
            replace(unit, unit.openOnlyCodes(), codes, unit.subgates());
        }

        void subgate(Subgate subgate) {
            UnitDefinition unit = units.get(subgate.unit());
            List<Subgate> subgates = new ArrayList<>(unit.subgates());
            subgates.add(subgate);
            replace(unit, unit.openOnlyCodes(), unit.openTransitionCodes(), subgates);
        }

        private void replace(UnitDefinition unit, Set<String> openOnly, Set<String> openTransition,
                             List<Subgate> subgates) {
            units.put(unit.feature(), new UnitDefinition(unit.feature(), unit.restartRequired(), unit.privacyUnit(),
                    unit.keys(), unit.specificEvaluatorRequired(), openOnly, openTransition, subgates,
                    unit.sources()));
        }

        FeatureEnablementCatalog build() {
            return new FeatureEnablementCatalog(units);
        }
    }
}
