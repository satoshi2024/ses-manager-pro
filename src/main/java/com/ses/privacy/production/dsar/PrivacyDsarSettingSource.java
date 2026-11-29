package com.ses.privacy.production.dsar;

import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import com.ses.featureenablement.state.FeatureEnablementSnapshot;
import com.ses.featureenablement.state.FeatureEnablementSnapshotHolder;
import com.ses.privacy.production.PrivacyFeatureProperties;

import java.util.Objects;

/**
 * 本人請求（DSAR）の設定の源（ENT-FE-C3）。
 *
 * <ul>
 *   <li>DB の源（{@link Database}。prod）: 画面で管理者が変える設定（{@code nf07.dsar.due-days}・{@code nf07.dsar.package-max-age}・
 *       {@code nf07.dsar.identity-rule-ref}）。読むのは memory の snapshot だけで DB に往復しない。機能の開閉では変わらない（閉じて開き
 *       直しても、進行中の請求が今の値と食い違わない）。</li>
 *   <li>property の源（{@link Property}。dev・test だけ）: {@code privacy.dsar.*}。</li>
 * </ul>
 * 業務の操作は呼出しごとに {@link #current()} を読むため、変更は再起動なしに次の操作から効く。開放の条件は評価に渡された snapshot から
 * {@link #fromSnapshot} で読む（書込みの transaction の中では読み直した snapshot）。
 */
public interface PrivacyDsarSettingSource {

    /** 今の設定（毎回読む）。 */
    PrivacyDsarSettings current();

    /** 評価に使う snapshot の設定（property の源は snapshot を見ない）。 */
    PrivacyDsarSettings fromSnapshot(FeatureEnablementSnapshot snapshot);

    /** 配備の設定の値を返す源（dev・test）。 */
    final class Property implements PrivacyDsarSettingSource {

        private final PrivacyFeatureProperties features;

        public Property(PrivacyFeatureProperties features) {
            this.features = features;
        }

        @Override
        public PrivacyDsarSettings current() {
            PrivacyFeatureProperties.Dsar dsar = features == null ? null : features.getDsar();
            return dsar == null ? PrivacyDsarSettings.NONE
                    : new PrivacyDsarSettings(dsar.getIdentityRuleRef(), dsar.getDueDays(), dsar.getPackageMaxAge());
        }

        @Override
        public PrivacyDsarSettings fromSnapshot(FeatureEnablementSnapshot snapshot) {
            return current();
        }
    }

    /** 画面で変える設定から読む源（prod）。 */
    final class Database implements PrivacyDsarSettingSource {

        private final FeatureEnablementSnapshotHolder holder;

        public Database(FeatureEnablementSnapshotHolder holder) {
            this.holder = Objects.requireNonNull(holder, "holder");
        }

        @Override
        public PrivacyDsarSettings current() {
            return fromSnapshot(holder.get());
        }

        @Override
        public PrivacyDsarSettings fromSnapshot(FeatureEnablementSnapshot snapshot) {
            return snapshot == null ? PrivacyDsarSettings.NONE : new PrivacyDsarSettings(
                    snapshot.setting(FeatureEnablementCatalog.SETTING_NF07_IDENTITY_RULE).orElse(null),
                    PrivacyDsarRules.parseDueDays(
                            snapshot.setting(FeatureEnablementCatalog.SETTING_NF07_DUE_DAYS).orElse(null)),
                    PrivacyDsarRules.parsePackageMaxAge(
                            snapshot.setting(FeatureEnablementCatalog.SETTING_NF07_PACKAGE_MAX_AGE).orElse(null)));
        }
    }
}
