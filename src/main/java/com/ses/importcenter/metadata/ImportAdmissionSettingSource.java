package com.ses.importcenter.metadata;

import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import com.ses.featureenablement.state.FeatureEnablementSnapshot;
import com.ses.featureenablement.state.FeatureEnablementSnapshotHolder;
import com.ses.featureenablement.state.FeatureEnablementTenant;

import java.util.List;
import java.util.Objects;

/**
 * NF-06 の取込元の許可の名単の源（ENT-FE-C2）。
 *
 * <ul>
 *   <li>DB の源（{@link Database}。prod）: 画面で管理者が変える設定
 *       {@link FeatureEnablementCatalog#SETTING_NF06_SOURCE_CODES}（カンマ区切り）。読むのは memory の snapshot だけで DB に往復しない。
 *       未設定・読めなければ空の名単（{@link ImportAdmissionPolicy#evaluate} が拒否する。fail-closed）。</li>
 *   <li>property の源（{@link Property}。dev・test だけ）: {@code app.import-center.admission.source-codes}
 *       （{@link ImportAdmissionProperties}）。</li>
 * </ul>
 * tenant はどちらの源でも設定の tenant（{@link FeatureEnablementTenant}）で、要求の tenant と一致しなければ port が拒否する。
 * {@link ApprovedSourceImportAdmissionPort} は要求ごとに {@link #current()} を読むため、名単の変更は再起動なしに次の要求から効く。
 * 開放の条件（{@code ImportCenterEnablementConditions}）は評価に使う snapshot から {@link #fromSnapshot} で読む。
 */
public interface ImportAdmissionSettingSource {

    /** 今の名単の評価（毎回読む）。 */
    ImportAdmissionPolicy.Evaluation current();

    /** 評価に使う snapshot の名単の評価（property の源は snapshot を見ない）。 */
    ImportAdmissionPolicy.Evaluation fromSnapshot(FeatureEnablementSnapshot snapshot);

    /** 配備の設定の値を返す源（dev・test）。 */
    final class Property implements ImportAdmissionSettingSource {

        private final ImportAdmissionProperties properties;
        private final FeatureEnablementTenant tenant;

        public Property(ImportAdmissionProperties properties, FeatureEnablementTenant tenant) {
            this.properties = properties == null ? new ImportAdmissionProperties() : properties;
            this.tenant = Objects.requireNonNull(tenant, "tenant");
        }

        @Override
        public ImportAdmissionPolicy.Evaluation current() {
            return ImportAdmissionPolicy.evaluate(tenant.tenantId(), properties.getSourceCodes());
        }

        @Override
        public ImportAdmissionPolicy.Evaluation fromSnapshot(FeatureEnablementSnapshot snapshot) {
            return current();
        }
    }

    /** 画面で変える設定から読む源（prod）。 */
    final class Database implements ImportAdmissionSettingSource {

        private final FeatureEnablementSnapshotHolder holder;
        private final FeatureEnablementTenant tenant;

        public Database(FeatureEnablementSnapshotHolder holder, FeatureEnablementTenant tenant) {
            this.holder = Objects.requireNonNull(holder, "holder");
            this.tenant = Objects.requireNonNull(tenant, "tenant");
        }

        @Override
        public ImportAdmissionPolicy.Evaluation current() {
            return fromSnapshot(holder.get());
        }

        @Override
        public ImportAdmissionPolicy.Evaluation fromSnapshot(FeatureEnablementSnapshot snapshot) {
            List<String> codes = snapshot == null ? List.of() : ImportAdmissionPolicy.split(
                    snapshot.setting(FeatureEnablementCatalog.SETTING_NF06_SOURCE_CODES).orElse(null));
            return ImportAdmissionPolicy.evaluate(tenant.tenantId(), codes);
        }
    }
}
