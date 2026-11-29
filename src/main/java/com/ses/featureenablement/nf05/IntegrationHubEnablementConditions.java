package com.ses.featureenablement.nf05;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.ses.config.feature.Feature;
import com.ses.config.integrationhub.IntegrationHubConfigurationItems;
import com.ses.config.integrationhub.IntegrationHubEnablementDecision;
import com.ses.config.integrationhub.IntegrationHubExternalApiProperties;
import com.ses.entity.AuditLog;
import com.ses.entity.SystemConfig;
import com.ses.featureenablement.condition.FeatureConditionCheck;
import com.ses.featureenablement.condition.FeatureConditionEvaluator;
import com.ses.featureenablement.condition.FeatureConfigFingerprint;
import com.ses.featureenablement.condition.FeatureConfigurationItem;
import com.ses.featureenablement.condition.FeatureEvaluationContext;
import com.ses.featureenablement.state.FeatureEnablementSnapshot;
import com.ses.mapper.AuditLogMapper;
import com.ses.mapper.SystemConfigMapper;
import com.ses.service.security.LegalEntityReadinessService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * NF05 inbound・outbound の固有の評価器（feature-enablement-console design §9.4・§9.5、requirements §6.8・6.9。FE-D05）。開く操作と
 * 起動時・定期の評価で、起動の前の読取りと同じ純粋な関数（{@link IntegrationHubEnablementDecision#specificChecks}）を mapper と snapshot
 * で作った入力で呼ぶ（判定の写しを持たない）。総スイッチ・鍵は共通の評価器が判定する。
 *
 * <ul>
 *   <li>境界と指紋の検査（{@code nf05.*}）: 開いた時に開放状態の行へ残した指紋（snapshot の開放状態。ENT-FE-C2）と、今の配備の設定から
 *       計算した値を照合する。無い・合わなければ {@code nf05.<方向>.configFingerprint.missing}・{@code .mismatch}（その方向を閉じる。
 *       配備の設定を戻すか、画面で内容を確かめて開き直す）。開く操作では照合せず、{@link #configFingerprint} の値を行に残す。</li>
 *   <li>outbound の barrier: 継続の条件は行の tenant の指紋（{@code barrier.tenantFingerprint}。phase は問わない。{@code QUARANTINING}・
 *       {@code ON} でも成り立つ）。開放の遷移の前提（{@code barrier.offRecorded}）は開く操作だけ（{@code OPEN_TRANSITION}）。行・監査を
 *       読めなければ {@code state=STATE_IO_ERROR}（評価できない類）。OFF の監査の照会は {@code reference_type='NF05'} を付けて
 *       {@code idx_auditlog_reference} を使う（review P3-N8）。</li>
 *   <li>truststore: 外部への検査を許す評価だけ file を読み、lock を持つ transaction の中（{@code remoteChecksAllowed=false}）は最後に読んだ
 *       内容を使う（無ければ {@code nf05.outbound.truststore.unverifiable}。review P3-20）。</li>
 *   <li>法人の未解決（{@code legalEntity.unresolved}。判定できなければ {@code legalEntity.unverifiable}）。</li>
 * </ul>
 */
@Component
public class IntegrationHubEnablementConditions implements FeatureConditionEvaluator {

    public static final String CODE_LEGAL_ENTITY = "legalEntity.resolved";
    public static final String CODE_LEGAL_ENTITY_UNRESOLVED = "legalEntity.unresolved";
    public static final String CODE_LEGAL_ENTITY_UNVERIFIABLE = "legalEntity.unverifiable";

    private final IntegrationHubExternalApiProperties properties;
    private final Environment environment;
    private final SystemConfigMapper configs;
    private final AuditLogMapper audits;
    private final ObjectProvider<LegalEntityReadinessService> readiness;
    /** 最後に読んだ truststore（lock を持つ transaction の中の評価が使う）。 */
    private volatile IntegrationHubEnablementDecision.TruststoreRead lastTruststore =
            IntegrationHubEnablementDecision.TruststoreRead.notAttempted();

    public IntegrationHubEnablementConditions(IntegrationHubExternalApiProperties properties, Environment environment,
                                              SystemConfigMapper configs, AuditLogMapper audits,
                                              ObjectProvider<LegalEntityReadinessService> readiness) {
        this.properties = properties;
        this.environment = environment;
        this.configs = configs;
        this.audits = audits;
        this.readiness = readiness;
    }

    @Override
    public Set<Feature> features() {
        return Set.of(Feature.NF05_INBOUND, Feature.NF05_OUTBOUND);
    }

    /**
     * 開く操作の世代の行の lock の前に truststore を読み直す（lock の中の評価は最後の結果を読む。review rb-fe-c P2-6）。
     * outbound だけ。
     */
    @Override
    public void refreshRemote(Feature feature) {
        if (feature == Feature.NF05_OUTBOUND) {
            truststore(true);
        }
    }

    @Override
    public List<FeatureConditionCheck> evaluate(Feature feature, FeatureEvaluationContext context) {
        boolean outbound = feature == Feature.NF05_OUTBOUND;
        IntegrationHubEnablementDecision.BarrierRead barrier = outbound ? readBarrier()
                : IntegrationHubEnablementDecision.BarrierRead.unreadable();
        Boolean offAudit = outbound && context.purpose().judgesOpenTransition() ? readOffAudit() : null;
        IntegrationHubEnablementDecision.TruststoreRead truststore = outbound ? truststore(context.remoteChecksAllowed())
                : IntegrationHubEnablementDecision.TruststoreRead.notAttempted();
        IntegrationHubEnablementDecision.BootInputs inputs = new IntegrationHubEnablementDecision.BootInputs(
                context.tenantId(), context.businessDate(), context.snapshot().masterAllowed(),
                direction(Feature.NF05_INBOUND, context), direction(Feature.NF05_OUTBOUND, context), barrier, offAudit, false,
                properties, environment, truststore);
        List<FeatureConditionCheck> checks = new ArrayList<>(
                IntegrationHubEnablementDecision.specificChecks(feature, inputs, context.purpose()));
        checks.add(legalEntity(context));
        return checks;
    }

    @Override
    public Optional<FeatureConfigFingerprint> configFingerprint(Feature feature, FeatureEvaluationContext context) {
        return IntegrationHubEnablementDecision.currentFingerprint(feature, properties, truststoreContent(feature, context));
    }

    @Override
    public List<FeatureConfigurationItem> configuration(Feature feature, FeatureEvaluationContext context) {
        return IntegrationHubConfigurationItems.items(feature, properties, truststoreContent(feature, context));
    }

    /** outbound の truststore の byte 列（読めていなければ null。inbound は使わない）。 */
    private byte[] truststoreContent(Feature feature, FeatureEvaluationContext context) {
        return feature == Feature.NF05_OUTBOUND ? truststore(context.remoteChecksAllowed()).content() : null;
    }

    /** 開放状態と、開いた時に残した指紋。 */
    private static IntegrationHubEnablementDecision.DirectionState direction(Feature feature,
                                                                             FeatureEvaluationContext context) {
        FeatureEnablementSnapshot.UnitView unit = context.snapshot().unit(feature);
        return new IntegrationHubEnablementDecision.DirectionState(unit.state().name(), unit.version(), false,
                unit.configFingerprintFormat(), unit.configFingerprint());
    }

    private IntegrationHubEnablementDecision.BarrierRead readBarrier() {
        try {
            SystemConfig row = configs.selectById(IntegrationHubEnablementDecision.BARRIER_CONFIG_KEY);
            return new IntegrationHubEnablementDecision.BarrierRead(true, row == null ? null : row.getConfigValue());
        } catch (RuntimeException e) {
            return IntegrationHubEnablementDecision.BarrierRead.unreadable();
        }
    }

    private Boolean readOffAudit() {
        try {
            Long count = audits.selectCount(new QueryWrapper<AuditLog>()
                    .eq("reference_type", IntegrationHubEnablementDecision.AUDIT_REFERENCE_TYPE)
                    .eq("reference_id", 0L)
                    .eq("application_code", IntegrationHubEnablementDecision.OFF_AUDIT_CODE));
            return count != null && count > 0;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private IntegrationHubEnablementDecision.TruststoreRead truststore(boolean remoteChecksAllowed) {
        if (!remoteChecksAllowed) {
            return lastTruststore;
        }
        IntegrationHubEnablementDecision.TruststoreRead read = new IntegrationHubEnablementDecision.TruststoreRead(true,
                IntegrationHubEnablementDecision.readTruststore(properties.getExternalTransport().getTruststorePath()));
        lastTruststore = read;
        return read;
    }

    /**
     * 法人の未解決。{@code LegalEntityReadinessService} は約20本の照会のため、結果を {@value #LEGAL_ENTITY_CACHE_SECONDS} 秒だけ両方向で
     * 共用する（定期の評価の1回の2方向・画面の再評価・開く操作（世代の lock の中）で照会を繰り返さない。review rb-fe-d P3-4）。
     * 判定できなかった結果は持たない（次の評価で照会し直す）。開く変更は次の起動で反映し、起動の後の反映が port を開く前に照会し直す
     * ため、開く操作で古い結果を使っても未解決のまま開くことは無い。
     */
    private FeatureConditionCheck legalEntity(FeatureEvaluationContext context) {
        java.time.Instant now = context.clock().instant();
        LegalEntityResult cached = legalEntityCache;
        if (cached != null && now.isBefore(cached.until())) {
            return cached.check();
        }
        LegalEntityReadinessService service = readiness == null ? null : readiness.getIfAvailable();
        if (service == null) {
            return FeatureConditionCheck.unverifiable(CODE_LEGAL_ENTITY_UNVERIFIABLE, FeatureConditionCheck.Category.AUTO);
        }
        FeatureConditionCheck check;
        try {
            check = service.isReady()
                    ? FeatureConditionCheck.satisfied(CODE_LEGAL_ENTITY, FeatureConditionCheck.Category.AUTO, null)
                    : FeatureConditionCheck.unsatisfied(CODE_LEGAL_ENTITY_UNRESOLVED, FeatureConditionCheck.Category.AUTO,
                    false);
        } catch (RuntimeException e) {
            return FeatureConditionCheck.unverifiable(CODE_LEGAL_ENTITY_UNVERIFIABLE, FeatureConditionCheck.Category.AUTO);
        }
        legalEntityCache = new LegalEntityResult(check, now.plusSeconds(LEGAL_ENTITY_CACHE_SECONDS));
        return check;
    }

    /** 法人の未解決の結果を共用する秒数。 */
    static final long LEGAL_ENTITY_CACHE_SECONDS = 60;

    private record LegalEntityResult(FeatureConditionCheck check, java.time.Instant until) {
    }

    private volatile LegalEntityResult legalEntityCache;
}
