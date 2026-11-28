package com.ses.config.feature;

import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.ToString;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 段階公開する機能の機能スイッチ（app.features.*）。
 *
 * <p>既定は全てOFF。この値が開閉に効くのは property の源（dev・test。{@code app.feature-enablement.source=properties}）
 * だけで、{@code FEATURE_NF01_ENABLED} 等の環境変数で1機能ずつONにする。本番（DB の源）は画面「機能の開放」で開閉し、
 * これらの環境変数が配備の設定にあると起動を中止する（{@code FeatureEnablementProductionValidator}）。
 * 値は起動時に一度だけ読み込むため、切替にはアプリの再起動が必要である。
 * 真偽値として解釈できない値（例: {@code ture}）はbind時に失敗し、アプリは起動しない（OFFへは倒さない）。
 * 子スイッチ（{@code nf02-customer-portal} 等）は設定値であり、実効値は親との論理積で
 * {@link FeatureSwitches#isEnabled} が決める。
 * 運用手順は {@code .kiro/specs/production-launch/feature-switches.md} を参照。
 */
@Data
@Component
@ConfigurationProperties(prefix = "app.features")
public class FeatureSwitchProperties {

    /** NF-01 ライフサイクル管理・退社ゲート。 */
    private Toggle nf01 = new Toggle();

    /**
     * NF-01の子: 二者確認の提出・確認（{@code app.features.nf01-dual-confirmation.enabled}）。
     * prodでONにする場合のPrivacy署名の記録 {@code app.features.nf01-dual-confirmation.privacy-sign-off-ref} も持つ。
     */
    private DualConfirmationToggle nf01DualConfirmation = new DualConfirmationToggle();

    /** NF-02 カスタマーサクセス・サービスデスク（内部画面）。 */
    private Toggle nf02 = new Toggle();

    /**
     * NF-02の子: 顧客ポータルの問い合わせ（{@code app.features.nf02-customer-portal.enabled}）。
     * 公開開始時刻 {@code app.features.nf02-customer-portal.visible-since} も持つ。
     */
    private CustomerPortalToggle nf02CustomerPortal = new CustomerPortalToggle();

    /** NF-03 資格・学習・スキルギャップ。 */
    private Toggle nf03 = new Toggle();

    /** NF-03の子: 資格番号の入力（{@code app.features.nf03-certification-pii.enabled}）。 */
    private Toggle nf03CertificationPii = new Toggle();

    /** NF-04 要員PWAシェル（Service Worker・manifest）。日次入力queueと下書き復元は対象外。 */
    private Toggle nf04 = new Toggle();

    /** NF-06 データ移行・取込センター（API。画面はW3-12で追加）。 */
    private Toggle nf06 = new Toggle();

    /** NF-10 定期管理レポート。 */
    private Toggle nf10 = new Toggle();

    /**
     * NF-07 の設定値（{@code privacy.*}。保持・保全は {@code privacy.retention}、DSAR は {@code privacy.dsar}）。
     * {@code app.features.*} としてはbindしない（getter/setterを持たせず、
     * 別名を作らない）。Spring contextでは同じ {@link com.ses.privacy.production.PrivacyFeatureProperties} beanを
     * {@link #usePrivacyFeatureProperties} で受け取る。Spring管理外で {@code new} した場合は既定OFFの値を持つ。
     */
    @lombok.Getter(lombok.AccessLevel.NONE)
    @lombok.Setter(lombok.AccessLevel.NONE)
    private com.ses.privacy.production.PrivacyFeatureProperties privacy =
            new com.ses.privacy.production.PrivacyFeatureProperties();

    /** NF-07 の設定値の正本（{@code privacy.*} のbind結果）を受け取る。null は既定OFFとして扱う。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void usePrivacyFeatureProperties(com.ses.privacy.production.PrivacyFeatureProperties privacyProperties) {
        this.privacy = privacyProperties == null
                ? new com.ses.privacy.production.PrivacyFeatureProperties() : privacyProperties;
    }

    /**
     * NF-05 の設定値（{@code integration.hub.public-api.enabled}・{@code integration.hub.external-transport.enabled}。
     * feature-enablement-console design §3.4）。{@code app.features.*} としてはbindしない。Spring contextでは
     * {@link com.ses.config.integrationhub.IntegrationHubExternalApiProperties} beanを {@link #useIntegrationHubProperties}
     * で受け取り、その値をそのまま読み書きする。Spring管理外で {@code new} した場合は既定OFFの値を持つ。
     */
    @lombok.Getter(lombok.AccessLevel.NONE)
    @lombok.Setter(lombok.AccessLevel.NONE)
    private com.ses.config.integrationhub.IntegrationHubExternalApiProperties integrationHub;

    @lombok.Getter(lombok.AccessLevel.NONE)
    @lombok.Setter(lombok.AccessLevel.NONE)
    private final Toggle nf05InboundFallback = new Toggle();

    @lombok.Getter(lombok.AccessLevel.NONE)
    @lombok.Setter(lombok.AccessLevel.NONE)
    private final Toggle nf05OutboundFallback = new Toggle();

    /** NF-05 の設定値の正本（{@code integration.hub.*} のbind結果）を受け取る。null は既定OFFとして扱う。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void useIntegrationHubProperties(
            com.ses.config.integrationhub.IntegrationHubExternalApiProperties integrationHubProperties) {
        this.integrationHub = integrationHubProperties;
    }

    /**
     * 機能に対応する設定値（親子の論理積を取る前の値）。機能を追加したらここへcaseを追加する
     * （switch式が網羅的でないとcompileできないため、登録漏れはbuildで検出される）。
     */
    public Toggle toggle(Feature feature) {
        return switch (feature) {
            case NF01 -> nf01;
            case NF01_DUAL_CONFIRMATION -> nf01DualConfirmation;
            case NF02 -> nf02;
            case NF02_CUSTOMER_PORTAL -> nf02CustomerPortal;
            case NF03 -> nf03;
            case NF03_CERTIFICATION_PII -> nf03CertificationPii;
            case NF04 -> nf04;
            case NF05_INBOUND -> integrationHub == null ? nf05InboundFallback
                    : new IntegrationHubToggle(() -> integrationHub.getPublicApi().getEnabled(),
                    value -> integrationHub.getPublicApi().setEnabled(value));
            case NF05_OUTBOUND -> integrationHub == null ? nf05OutboundFallback
                    : new IntegrationHubToggle(() -> integrationHub.getExternalTransport().getEnabled(),
                    value -> integrationHub.getExternalTransport().setEnabled(value));
            case NF06 -> nf06;
            case NF07_RETENTION -> privacy.getRetention();
            case NF07_DSAR -> privacy.getDsar();
            case NF10 -> nf10;
        };
    }

    @Data
    public static class Toggle {
        /** 既定OFF。明示的にtrueを設定した機能だけを公開する。 */
        private boolean enabled = false;
    }

    /**
     * 二者確認の子スイッチ。ON/OFFに加えて、prodでONにする根拠となるPrivacy署名の記録を持つ。
     *
     * <p>{@code privacySignOffRef} は業務comment（{@code business_comment}・{@code decision_comment}）の保存期間と
     * 削除・匿名化経路についてPrivacyが署名した決定の参照（例: review文書のID）。dev・test の property の源でだけ使い、値の妥当性は
     * 機能の開放の条件（{@code LifecycleDualConfirmationEnablementConditions}）が判定する。prod の源は DB で、署名は画面で
     * 登録・確認し、この property（{@code FEATURE_NF01_DUAL_CONFIRMATION_PRIVACY_SIGN_OFF_REF}）を設定すると起動しない
     * （{@code FeatureEnablementProductionValidator}。FE-B01）。本classは保持だけを行う。</p>
     */
    @Data
    @EqualsAndHashCode(callSuper = true)
    @ToString(callSuper = true)
    public static class DualConfirmationToggle extends Toggle {
        /** Privacy署名の参照（property の源の条件の評価だけに使う。開閉は {@code enabled} のまま）。 */
        private String privacySignOffRef;
    }

    /**
     * 顧客ポータルの問い合わせの子スイッチ。ON/OFFに加えて、portalへ出してよい問い合わせの範囲を持つ。
     *
     * <p>{@code visibleSince} はoffset付きISO-8601（例: {@code 2027-04-01T00:00:00+09:00}）。未設定・空なら
     * portalから起票された問い合わせだけをportalへ出す（社内で登録した問い合わせを出さないfail-closed）。
     * 解釈は {@code com.ses.service.servicedesk.PortalServiceRequestVisibilityPolicy} が行い、不正な値は起動失敗になる。
     */
    @Data
    @EqualsAndHashCode(callSuper = true)
    @ToString(callSuper = true)
    public static class CustomerPortalToggle extends Toggle {
        /** 公開開始時刻。この時刻以降に作成された問い合わせは、起票経路にかかわらずportalへ出す。 */
        private String visibleSince;
    }

    /**
     * NF-05 の設定値（{@code integration.hub.*.enabled}）を読み書きする Toggle。値の正本は
     * {@link com.ses.config.integrationhub.IntegrationHubExternalApiProperties} で、本 class は値を持たない（未設定の null は OFF）。
     */
    static final class IntegrationHubToggle extends Toggle {
        private final java.util.function.Supplier<Boolean> reader;
        private final java.util.function.Consumer<Boolean> writer;

        IntegrationHubToggle(java.util.function.Supplier<Boolean> reader, java.util.function.Consumer<Boolean> writer) {
            this.reader = reader;
            this.writer = writer;
        }

        @Override
        public boolean isEnabled() {
            return Boolean.TRUE.equals(reader.get());
        }

        @Override
        public void setEnabled(boolean enabled) {
            writer.accept(enabled);
        }

        @Override
        public boolean equals(Object other) {
            return this == other;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(this);
        }

        @Override
        public String toString() {
            return "IntegrationHubToggle(enabled=" + isEnabled() + ")";
        }
    }
}
