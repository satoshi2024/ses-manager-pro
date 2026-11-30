package com.ses.featureenablement.service;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.config.feature.Feature;
import com.ses.entity.FeatureEnablementState;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import com.ses.featureenablement.catalog.UnitDefinition;
import com.ses.featureenablement.condition.FeatureConditionRegistry;
import com.ses.featureenablement.condition.FeatureConfigFingerprint;
import com.ses.featureenablement.condition.FeatureEvaluation;
import com.ses.featureenablement.condition.FeatureEvaluationContext;
import com.ses.featureenablement.condition.FeatureOpenFingerprint;
import com.ses.featureenablement.config.FeatureEnablementProperties;
import com.ses.featureenablement.state.EnablementState;
import com.ses.featureenablement.state.FeatureEnablementSnapshot;
import com.ses.featureenablement.state.FeatureEnablementStateSource;
import com.ses.mapper.FeatureEnablementStateMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 機能の開放の操作（開く・閉じる・自動閉鎖。feature-enablement-console requirements §2 の D-11、ENT-FE-C1）。
 *
 * <ul>
 *   <li>全て READ COMMITTED（条件の評価で他の表の最新の commit を読むため。{@code WriterIsolationPolicyTest}）。</li>
 *   <li>世代の行を最初に lock し、同じ transaction の中で読み直した状態で条件を評価・指紋を計算する（review P2-3）。</li>
 *   <li>開く順序: 行為者と総スイッチ → 外部への検査（lock の前）→ 世代の行の lock → 読直し → 状態 → 条件の評価
 *       → 版と操作の指紋の照合 → 条件の成否 → 開放状態の行 → 履歴 {@code OPENED}・監査 {@code FEATURE_OPENED}（監査の失敗は全体を
 *       rollback）→ commit の後に全ての管理者へ通知。版・指紋の不一致と条件の不成立は結果の値で返す（状態は変えない）。
 *       条件は開く遷移の目的（{@code Purpose.OPEN}）で評価し、開く遷移の前提（NF05 outbound の {@code barrier.offRecorded}）も含む。
 *       NF05 は OPEN_PENDING_RESTART にし、確認画面に出した接続の内容の指紋（{@code config_fingerprint}）を行に残す（以後、配備の
 *       設定と合わなければ自動で閉じる。ENT-FE-C2）。確かめた内容そのもの（秘密でない値）は、{@code OPENED} に続く履歴
 *       {@code OPENED_CONFIGURATION}（1行以上）に残す（ENT-FE-C2b）。</li>
 *   <li>閉鎖は管理者1名で版と理由の区分（code）が必須、自由記述の理由は任意。子を AUTO_CLOSED(PARENT_CLOSED) にし、全ての管理者へ通知
 *       する。</li>
 *   <li>開いた・閉じた理由は履歴の行（{@code t_feature_enablement_event.reason}）と監査に残る（開放状態の {@code open_reason} は最後の
 *       1回だけ）。条件・状態のために開くのを拒んだ時（結果の値と 409）は、成り立たない条件・状態の code を INFO log に1行残す
 *       （{@link FeatureConditionTrace}。画面はその時だけ番号を出す）。入力の誤り（400）と権限の不足（403）には残さない。</li>
 *   <li>NF07 の行為者は privacy-admin（{@link FeatureEnablementActorPolicy#PRIVACY_ADMIN_RULE_ENABLED}）。権限の規則で、二人目の確認では
 *       ない。閉鎖の hook は {@link FeatureEnablementClosureHook}。</li>
 * </ul>
 */
@Service
public class FeatureEnablementServiceImpl implements FeatureEnablementService {

    /** 閉鎖の理由の code の形（{@code closed_reason} は VARCHAR(64)。自由記述は書かない）。 */
    static final Pattern REASON_CODE = Pattern.compile("^[A-Z][A-Z0-9_]{0,63}$");
    /** 開いた時に確かめた接続の内容の履歴（{@code OPENED} と同じ操作の行。NF05 だけ）。 */
    public static final String EVENT_OPENED_CONFIGURATION = "OPENED_CONFIGURATION";
    /** 行の無い開放単位・設定の版（{@code FeatureEnablementSnapshot.UnitView} の CLOSED と同じ）。 */
    public static final int VERSION_NONE = -1;

    private final FeatureEnablementWriteSupport write;
    private final FeatureEnablementActorPolicy actorPolicy;
    private final FeatureConditionRegistry registry;
    private final FeatureEnablementCatalog catalog;
    private final FeatureEnablementStateMapper stateMapper;
    private final FeatureEnablementStateSource stateSource;
    private final FeatureEnablementProperties properties;

    public FeatureEnablementServiceImpl(FeatureEnablementWriteSupport write, FeatureEnablementActorPolicy actorPolicy,
                                        FeatureConditionRegistry registry, FeatureEnablementCatalog catalog,
                                        FeatureEnablementStateMapper stateMapper,
                                        FeatureEnablementStateSource stateSource,
                                        FeatureEnablementProperties properties) {
        this.write = write;
        this.actorPolicy = actorPolicy;
        this.registry = registry;
        this.catalog = catalog;
        this.stateMapper = stateMapper;
        this.stateSource = stateSource;
        this.properties = properties;
    }

    @Override
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public FeatureEnablementOpenResult open(Feature feature, FeatureEnablementOpenCommand command,
                                            FeatureEnablementActor actor) {
        requireFeature(feature);
        FeatureEnablementActor checked = actorPolicy.requireActiveAdministrator(actor == null ? null : actor.userId());
        UnitDefinition unit = catalog.unit(feature);
        actorPolicy.requirePrivacyAdminIfRequired(unit.privacyUnit(), checked);
        requireDatabaseSource(feature);
        requireMasterAllowed(feature);
        String reason = FeatureEnablementText.requiredReason(command == null ? null : command.reason());
        if (!command.acknowledged()) {
            throw BusinessException.of(400, "error.featureEnablement.acknowledgementRequired");
        }
        boolean configured = FeatureEnablementCatalog.hasConfigFingerprint(feature);
        if (configured && !command.configurationAcknowledged()) {
            throw BusinessException.of(400, "error.featureEnablement.configurationNotAcknowledged");
        }
        if (command.operationFingerprint() == null || command.operationFingerprint().isBlank()) {
            throw BusinessException.of(400, "error.featureEnablement.previewRequired");
        }
        // 外部への検査は世代の行の lock の前に行い、lock の中では最後の結果を読む（review rb-fe-c P2-6）
        registry.refreshRemote(feature);

        FeatureEnablementWriteSupport.WriteContext context = write.begin(FeatureEnablementWriteSupport.Actor.of(checked));
        write.lockStates(context, lineage(feature));
        FeatureEnablementSnapshot snapshot = context.reread();
        FeatureEnablementSnapshot.UnitView before = snapshot.unit(feature);
        if (!before.state().openable()) {
            FeatureConditionTrace.record("open", feature, "STATE_NOT_OPENABLE", List.of(),
                    List.of("state." + before.state().name()));
            throw BusinessException.of(409, "error.featureEnablement.stateNotOpenable");
        }
        FeatureEvaluationContext evaluationContext = new FeatureEvaluationContext(context.tenantId(), context.today(),
                write.clock(), snapshot, FeatureEvaluationContext.Purpose.OPEN, EnumSet.of(feature), false);
        FeatureEvaluation evaluation = registry.evaluate(feature, evaluationContext);
        // 配備の設定の指紋（NF05）。lock の前の refreshRemote で読んだ同じ byte 列から、条件・内容と一緒に1回で作った値を、操作の指紋の照合と
        // 行に残す値に使う（作れなければ条件 configuration.unavailable が成り立たず開かない）
        FeatureConfigFingerprint configuration = evaluation.configFingerprint();
        if (before.version() != command.expectedVersion()
                || !FeatureOpenFingerprint.of(catalog, feature, snapshot, evaluation, configuration)
                        .equals(command.operationFingerprint())) {
            // 画面で確かめた内容と違う（状態は変えない）
            write.finish(context);
            return FeatureEnablementOpenResult.contentChanged(FeatureConditionTrace.record("open", feature,
                    FeatureEnablementOpenResult.Outcome.CONTENT_CHANGED.name(), evaluation));
        }
        if (!evaluation.openingAllowed() || (configured && configuration == null)) {
            write.finish(context);
            return FeatureEnablementOpenResult.unsatisfied(evaluation.blocking(), FeatureConditionTrace.record("open",
                    feature, FeatureEnablementOpenResult.Outcome.CONDITIONS_UNSATISFIED.name(), evaluation));
        }

        String newState = unit.restartRequired() ? EnablementState.OPEN_PENDING_RESTART.name()
                : EnablementState.OPEN.name();
        FeatureEnablementState row = write.lockState(context, feature);
        Long rowId;
        int version;
        if (row == null) {
            FeatureEnablementState created = new FeatureEnablementState();
            created.setTenantId(context.tenantId());
            created.setFeatureKey(feature.name());
            created.setState(newState);
            created.setVersion(0);
            created.setOpenedBy(checked.userId());
            created.setOpenedAt(context.now());
            created.setOpenReason(reason);
            created.setOpenConditionSummary(evaluation.summary());
            created.setConfigFingerprint(configuration == null ? null : configuration.value());
            created.setConfigFingerprintFormat(configuration == null ? null : configuration.format());
            created.setUpdatedAt(context.now());
            stateMapper.insert(created);
            rowId = created.getId();
            version = 0;
        } else {
            version = row.getVersion() + 1;
            UpdateWrapper<FeatureEnablementState> update = new UpdateWrapper<>();
            update.eq("id", row.getId()).eq("version", row.getVersion())
                    .set("state", newState).set("opened_by", checked.userId()).set("opened_at", context.now())
                    .set("open_reason", reason).set("open_condition_summary", evaluation.summary())
                    .set("config_fingerprint", configuration == null ? null : configuration.value())
                    .set("config_fingerprint_format", configuration == null ? null : configuration.format())
                    .set("restart_applied_at", null).set("closed_reason", null)
                    .set("closed_by", null).set("closed_at", null).set("unverifiable_since", null)
                    .set("unverifiable_reason", null).set("version", version).set("updated_at", context.now());
            if (stateMapper.update(null, update) != 1) {
                FeatureConditionTrace.record("open", feature, "CONCURRENT_CHANGE", List.of(), List.of("state.version"));
                throw BusinessException.of(409, "error.featureEnablement.concurrentChange");
            }
            rowId = row.getId();
        }
        write.event(context, "FEATURE", feature.name(), rowId, "OPENED", before.state().name(), newState, null,
                evaluation.summary(), reason);
        if (evaluation.configuration() != null) {
            // 何を確かめて開いたかを、後で配備の記録に頼らずに分かるように残す（秘密値・path を含まない。長ければ複数の行）
            for (String detail : FeatureEnablementEventDetail.configuration(evaluation.configuration().items())) {
                write.event(context, "FEATURE", feature.name(), rowId, EVENT_OPENED_CONFIGURATION, null, null, null, detail);
            }
        }
        write.audit(context, "FEATURE_OPENED", rowId,
                "{\"feature\":\"" + feature.name() + "\",\"state\":\"" + before.state().name() + "\"}",
                // 個人情報の機能の操作の指紋は、設定の値の SHA-256 から作るため監査に書かない（監査は全ての管理者が読める。値の候補が少なく、
                // 総当たりで分かる）。照合は書込みの transaction の中で済んでいる
                "{\"feature\":\"" + feature.name() + "\",\"state\":\"" + newState + (unit.privacyUnit() ? ""
                        : "\",\"operation\":\"" + command.operationFingerprint()) + (configuration == null ? ""
                        : "\",\"config\":\"" + configuration.value()) + "\"}");
        write.auditReason(context, "FEATURE_OPENED_REASON", rowId, feature, "feature", feature.name(), reason);
        context.markChanged(feature);
        write.finish(context);
        write.notifier().notifyAdministrators(unit.restartRequired() ? "openedPendingRestart" : "opened",
                new Object[]{feature}, "FEATURE_ENABLEMENT:OPENED:" + feature.name() + ":" + context.correlationId(),
                List.of());
        return FeatureEnablementOpenResult.openedAs(newState, version);
    }

    @Override
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public void close(Feature feature, int expectedVersion, String reason, String note, FeatureEnablementActor actor) {
        requireFeature(feature);
        FeatureEnablementActor checked = actorPolicy.requireActiveAdministrator(actor == null ? null : actor.userId());
        actorPolicy.requirePrivacyAdminIfRequired(catalog.unit(feature).privacyUnit(), checked);
        String reasonCode = requiredReasonCode(reason);
        if (!FeatureEnablementCatalog.MANUAL_CLOSE_REASONS.contains(reasonCode)) {
            throw BusinessException.of(400, "error.featureEnablement.reasonCodeInvalid");
        }
        String noteText = FeatureEnablementText.optionalReason(note);
        FeatureEnablementWriteSupport.WriteContext context = write.begin(FeatureEnablementWriteSupport.Actor.of(checked));
        Set<Feature> affected = EnumSet.of(feature);
        affected.addAll(catalog.children(feature));
        write.lockStates(context, affected);
        FeatureEnablementSnapshot.UnitView current = context.reread().unit(feature);
        if (!current.state().openLike()) {
            throw BusinessException.of(409, "error.featureEnablement.stateNotOpen");
        }
        if (current.version() != expectedVersion) {
            throw BusinessException.of(409, "error.featureEnablement.contentChanged");
        }
        if (!write.closeUnit(context, feature, reasonCode, checked.userId(), noteText)) {
            throw BusinessException.of(409, "error.featureEnablement.stateNotOpen");
        }
        write.finish(context);
        write.notifier().notifyAdministrators("closed", new Object[]{feature},
                "FEATURE_ENABLEMENT:CLOSED:" + feature.name() + ":" + context.correlationId(), List.of());
    }

    @Override
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public boolean autoClose(Feature feature, String reasonCode, boolean startup) {
        requireFeature(feature);
        FeatureEnablementWriteSupport.WriteContext context = write.begin(startup
                ? FeatureEnablementWriteSupport.Actor.startupSystem() : FeatureEnablementWriteSupport.Actor.scheduler());
        Set<Feature> affected = EnumSet.of(feature);
        affected.addAll(catalog.children(feature));
        write.lockStates(context, affected);
        boolean closed = write.closeUnit(context, feature, reasonCode, null);
        write.finish(context);
        // 自動閉鎖の通知は closeUnit が開放単位ごとに登録する
        return closed;
    }

    // ---------------------------------------------------------------- helper

    /** DB の源で開閉している時だけ開く（property の源では、書いても動きは変わらない）。 */
    private void requireDatabaseSource(Feature feature) {
        if (stateSource == null || !stateSource.database()) {
            FeatureConditionTrace.record("open", feature, "NOT_DATABASE_MANAGED", List.of(), List.of("source.property"));
            throw BusinessException.of(409, "error.featureEnablement.notDatabaseManaged");
        }
    }

    private void requireMasterAllowed(Feature feature) {
        if (properties == null || !properties.isAllowed()) {
            FeatureConditionTrace.record("open", feature, "MASTER_CLOSED", List.of(), List.of("master.closed"));
            throw BusinessException.of(409, "error.featureEnablement.masterClosed");
        }
    }

    private static Set<Feature> lineage(Feature feature) {
        Set<Feature> lineage = EnumSet.of(feature);
        for (Feature current = feature; current.parent().isPresent(); current = current.parent().get()) {
            lineage.add(current.parent().get());
        }
        return lineage;
    }

    private static void requireFeature(Feature feature) {
        if (feature == null) {
            throw BusinessException.of(400, "error.featureEnablement.unknownUnit");
        }
    }

    /** 閉鎖の理由の code（必須。{@code closed_reason} は code の列で、自由記述を書かない）。 */
    static String requiredReasonCode(String reason) {
        if (reason == null || reason.isBlank()) {
            throw BusinessException.of(400, "error.featureEnablement.reasonRequired");
        }
        String code = reason.trim();
        if (!REASON_CODE.matcher(code).matches()) {
            throw BusinessException.of(400, "error.featureEnablement.reasonCodeInvalid");
        }
        return code;
    }
}
