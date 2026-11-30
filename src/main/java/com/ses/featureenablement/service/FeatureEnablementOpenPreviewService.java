package com.ses.featureenablement.service;

import com.ses.common.exception.BusinessException;
import com.ses.config.feature.Feature;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import com.ses.featureenablement.catalog.UnitDefinition;
import com.ses.featureenablement.condition.FeatureConditionRegistry;
import com.ses.featureenablement.condition.FeatureConfigFingerprint;
import com.ses.featureenablement.condition.FeatureConfigurationItem;
import com.ses.featureenablement.condition.FeatureEvaluation;
import com.ses.featureenablement.condition.FeatureEvaluationContext;
import com.ses.featureenablement.condition.FeatureOpeningInformation;
import com.ses.featureenablement.condition.FeatureOpenFingerprint;
import com.ses.featureenablement.config.FeatureEnablementProperties;
import com.ses.featureenablement.evaluation.FeatureEnablementEvaluationResults;
import com.ses.featureenablement.evaluation.SubgateMonitor;
import com.ses.featureenablement.state.FeatureEnablementSnapshot;
import com.ses.featureenablement.state.FeatureEnablementSnapshotLoader;
import com.ses.featureenablement.state.FeatureEnablementStateSource;
import com.ses.featureenablement.state.FeatureEnablementTenant;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 開く前の「内容の確認」（ENT-FE-C1。requirements §2 の D-11）。状態を変えず、確認画面に出す内容（状態・条件の検査の結果・関係する設定の
 * 値）と、その内容の操作の指紋を返す。実行（{@link FeatureEnablementService#open}）は lock の後に同じ規則で計算し直した指紋と照合する。
 *
 * <ul>
 *   <li>memory の snapshot ではなく DB を読み直す（別の instance の変更の直後でも、実行の時と同じ内容を見せる）。</li>
 *   <li>条件は開く遷移の目的（{@code Purpose.OPEN}）で評価する（開く遷移の前提を含む）。外部への検査は評価の前に新しくし、開放単位ごとに
 *       {@link #REMOTE_REFRESH_INTERVAL} に1回まで（それより早ければ最後の結果で評価する）。</li>
 *   <li>行為者は開く操作と同じ（有効な管理者。NF07 は privacy-admin）。総スイッチが閉じていても見られる（条件として出る）。</li>
 *   <li>確かめるたびに、成り立たない条件の code を INFO log に1行残し、その番号（{@code reference}）を返す（{@link
 *       FeatureConditionTrace}。画面は code の代わりに番号を出し、システムの管理担当が log を引く）。</li>
 *   <li>一覧の「条件の検査」に出す最後の結果には、開ける状態の時だけ記録する（開く遷移の前提は、開いた後の条件ではない）。</li>
 * </ul>
 */
@Service
public class FeatureEnablementOpenPreviewService {

    /** 外部への検査をやり直す間隔の下限（開放単位ごと）。 */
    public static final Duration REMOTE_REFRESH_INTERVAL = Duration.ofSeconds(10);

    private final FeatureEnablementActorPolicy actorPolicy;
    private final FeatureConditionRegistry registry;
    private final FeatureEnablementCatalog catalog;
    private final FeatureEnablementSnapshotLoader loader;
    private final FeatureEnablementStateSource stateSource;
    private final FeatureEnablementEvaluationResults results;
    private final FeatureEnablementTenant tenant;
    private final FeatureEnablementProperties properties;
    private final Clock clock;
    /** 副入口の技術の条件（NF07 保持・保全。無ければ副入口を出さない）。 */
    private final SubgateMonitor subgates;
    private final Map<Feature, Instant> lastRemoteRefresh = new ConcurrentHashMap<>();

    /** 副入口の監視を持たない生成（試験のため）。 */
    public FeatureEnablementOpenPreviewService(FeatureEnablementActorPolicy actorPolicy, FeatureConditionRegistry registry,
                                               FeatureEnablementCatalog catalog, FeatureEnablementSnapshotLoader loader,
                                               FeatureEnablementStateSource stateSource,
                                               FeatureEnablementEvaluationResults results, FeatureEnablementTenant tenant,
                                               FeatureEnablementProperties properties, Clock clock) {
        this(actorPolicy, registry, catalog, loader, stateSource, results, tenant, properties, clock, null);
    }

    @Autowired
    public FeatureEnablementOpenPreviewService(FeatureEnablementActorPolicy actorPolicy, FeatureConditionRegistry registry,
                                               FeatureEnablementCatalog catalog, FeatureEnablementSnapshotLoader loader,
                                               FeatureEnablementStateSource stateSource,
                                               FeatureEnablementEvaluationResults results, FeatureEnablementTenant tenant,
                                               FeatureEnablementProperties properties, Clock clock, SubgateMonitor subgates) {
        this.subgates = subgates;
        this.actorPolicy = actorPolicy;
        this.registry = registry;
        this.catalog = catalog;
        this.loader = loader;
        this.stateSource = stateSource;
        this.results = results;
        this.tenant = tenant;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * 確認画面の内容。
     *
     * @param key                  開放単位の key
     * @param parentKey            親の開放単位の key（無ければ null）
     * @param state                開放状態
     * @param version              開放状態の版（行が無ければ {@code -1}。実行の {@code expectedVersion}）
     * @param openable             開く操作を受け付ける状態か（既に開いていれば false）
     * @param allowed              条件が全て成り立ち、今の内容で開けるか
     * @param restartRequired      次の再起動で開くか
     * @param operationFingerprint 操作の指紋（実行の {@code operationFingerprint}）
     * @param evaluation           条件の検査の結果
     * @param settings             関係する設定の今の値（未設定は null。秘密値ではない）
     * @param children             この機能を親に持つ開放単位の key
     * @param configurationRequired 配備の設定の内容を見せ、「この内容で開く」の印を要するか（NF05）
     * @param configuration        配備の設定の内容（秘密値を含まない。無ければ空）
     * @param reference            log の条件の code を追える番号（システムの管理担当に伝える番号）
     * @param information          条件ではない今の状態（個人情報の管理者の人数等。操作の指紋に含めない）
     * @param subgates             この機能の中の操作と、その技術の条件が揃っているか（操作の指紋に含めない）
     */
    public record Preview(String key, String parentKey, String state, int version, boolean openable, boolean allowed,
                          boolean restartRequired, String operationFingerprint,
                          FeatureEnablementQueryService.EvaluationView evaluation, List<FeatureEnablementQueryService.SettingValueView> settings,
                          List<String> children, boolean configurationRequired,
                          List<FeatureConfigurationItem> configuration, String reference,
                          List<FeatureOpeningInformation> information, List<SubgateView> subgates) {
    }

    /** この機能の中の操作（副入口）と、その技術の条件が揃っているか。 */
    public record SubgateView(String code, boolean ready) {
    }

    /** 内容を確かめる（状態を変えない）。 */
    public Preview preview(Feature feature, FeatureEnablementActor actor) {
        if (feature == null) {
            throw BusinessException.of(404, "error.featureEnablement.unknownUnit");
        }
        FeatureEnablementActor checked = actorPolicy.requireActiveAdministrator(actor == null ? null : actor.userId());
        UnitDefinition unit = catalog.unit(feature);
        actorPolicy.requirePrivacyAdminIfRequired(unit.privacyUnit(), checked);
        if (!stateSource.database()) {
            throw BusinessException.of(409, "error.featureEnablement.notDatabaseManaged");
        }
        if (remoteRefreshDue(feature)) {
            registry.refreshRemote(feature);
        }
        FeatureEnablementSnapshot snapshot = loader.load(tenant.tenantId());
        FeatureEvaluationContext context = new FeatureEvaluationContext(tenant.tenantId(),
                FeatureEvaluationContext.businessDate(clock), clock, snapshot, FeatureEvaluationContext.Purpose.OPEN,
                EnumSet.of(feature), false);
        FeatureEvaluation evaluation = registry.evaluate(feature, context);
        // 見せる内容と指紋は、条件と同じ1回の読取りから作った組（作れなければ条件 configuration.unavailable が成り立たない）
        FeatureConfigFingerprint configuration = evaluation.configFingerprint();
        FeatureEnablementSnapshot.UnitView view = snapshot.unit(feature);
        boolean openable = view.state().openable();
        if (openable) {
            results.record(evaluation);
        }
        boolean allowed = openable && evaluation.openingAllowed() && properties.isAllowed()
                && (configuration != null || !FeatureEnablementCatalog.hasConfigFingerprint(feature));
        String reference = FeatureConditionTrace.record("preview", feature,
                allowed ? "ALLOWED" : openable ? "CONDITIONS_UNSATISFIED" : "NOT_OPENABLE", evaluation);
        List<FeatureEnablementQueryService.SettingValueView> settings = new ArrayList<>();
        for (String key : FeatureEnablementCatalog.settingsOf(feature)) {
            settings.add(FeatureEnablementQueryService.SettingValueView.visible(key, snapshot.setting(key).orElse(null)));
        }
        return new Preview(feature.name(), feature.parent().map(Feature::name).orElse(null), view.state().name(),
                view.version(), openable, allowed, unit.restartRequired(),
                FeatureOpenFingerprint.of(catalog, feature, snapshot, evaluation, configuration),
                FeatureEnablementQueryService.evaluationView(evaluation), List.copyOf(settings),
                catalog.children(feature).stream().map(Feature::name).toList(),
                FeatureEnablementCatalog.hasConfigFingerprint(feature),
                evaluation.configuration() == null ? List.of() : evaluation.configuration().items(), reference,
                registry.openingInformation(feature, context), subgates(unit));
    }

    private List<SubgateView> subgates(UnitDefinition unit) {
        return subgates == null ? List.of() : unit.subgates().stream()
                .map(subgate -> new SubgateView(subgate.code(), subgates.ready(subgate))).toList();
    }

    private boolean remoteRefreshDue(Feature feature) {
        Instant now = clock.instant();
        boolean[] due = {false};
        lastRemoteRefresh.compute(feature, (unit, last) -> {
            // 時計が戻った時もやり直す（古い結果を長く使わない）
            if (last == null || now.isBefore(last) || !now.isBefore(last.plus(REMOTE_REFRESH_INTERVAL))) {
                due[0] = true;
                return now;
            }
            return last;
        });
        return due[0];
    }
}
