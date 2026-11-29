package com.ses.featureenablement.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.PageUtils;
import com.ses.config.feature.Feature;
import com.ses.config.feature.FeatureSwitches;
import com.ses.entity.FeatureEnablementEvent;
import com.ses.entity.FeatureEnablementRequest;
import com.ses.entity.FeatureEnablementState;
import com.ses.entity.FeatureSignOffBundle;
import com.ses.entity.FeatureSignOffBundleMember;
import com.ses.featureenablement.catalog.BundleKind;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import com.ses.featureenablement.catalog.KeyRequirement;
import com.ses.featureenablement.catalog.SignOffKind;
import com.ses.featureenablement.catalog.SignOffRequirement;
import com.ses.featureenablement.catalog.UnitDefinition;
import com.ses.featureenablement.condition.FeatureConditionCheck;
import com.ses.featureenablement.condition.FeatureConditionGuide;
import com.ses.featureenablement.condition.FeatureConditionRegistry;
import com.ses.featureenablement.condition.FeatureEvaluation;
import com.ses.featureenablement.condition.FeatureEvaluationContext;
import com.ses.featureenablement.condition.SignOffRequirements;
import com.ses.featureenablement.evaluation.FeatureEnablementEvaluationResults;
import com.ses.featureenablement.state.EnablementState;
import com.ses.featureenablement.state.FeatureEnablementSnapshot;
import com.ses.featureenablement.state.FeatureEnablementSnapshotHolder;
import com.ses.featureenablement.state.FeatureEnablementStateSource;
import com.ses.featureenablement.state.FeatureEnablementTenant;
import com.ses.mapper.FeatureEnablementEventMapper;
import com.ses.mapper.FeatureEnablementStateMapper;
import com.ses.mapper.FeatureSignOffBundleMapper;
import com.ses.mapper.FeatureSignOffBundleMemberMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 画面「機能の開放」の読取り（feature-enablement-console design §15.1・FE-RQ-011）。DB の状態に加えて実効値と閉じている理由を返し、
 * 条件は最後の評価の結果（memory）を出す。「再評価」は1件だけを {@code Purpose.DISPLAY} で評価し、状態を遷移させない（1分に1回まで。
 * review P3-20）。条件と閉鎖の理由には、画面が業務の言葉で出すための区分（{@link FeatureConditionGuide}）を添える（ENT-FE-C1）。応答に
 * 署名者の氏名・元の file 名・保存名・鍵の値・digest の全体を含めない（FE-AC-011-02）。
 */
@Slf4j
@Service
public class FeatureEnablementQueryService {

    /** 画面の再評価の間隔の下限（開放単位ごと）。 */
    public static final Duration DISPLAY_EVALUATION_INTERVAL = Duration.ofMinutes(1);
    /** 一覧の既定の件数と上限（{@link PageUtils#safePage}）。 */
    static final long DEFAULT_PAGE_SIZE = 20L;
    static final long MAX_PAGE_SIZE = 200L;

    private final FeatureEnablementCatalog catalog;
    private final FeatureEnablementSnapshotHolder holder;
    private final FeatureSwitches switches;
    private final FeatureEnablementStateSource stateSource;
    private final FeatureConditionRegistry registry;
    private final FeatureEnablementEvaluationResults results;
    private final FeatureEnablementStateMapper stateMapper;
    private final FeatureEnablementEventMapper eventMapper;
    private final FeatureSignOffBundleMapper bundleMapper;
    private final FeatureSignOffBundleMemberMapper memberMapper;
    private final FeatureEnablementTenant tenant;
    private final Clock clock;
    private final FeatureEnablementActorPolicy actorPolicy;
    /** 閉鎖の警告の件数（拡張点。FE-B01 の NF01 二者確認の DUAL template の件数）。 */
    private final ObjectProvider<FeatureEnablementCloseWarningSource> closeWarningSources;
    private final Map<Feature, Instant> lastDisplayEvaluation = new ConcurrentHashMap<>();

    public FeatureEnablementQueryService(FeatureEnablementCatalog catalog, FeatureEnablementSnapshotHolder holder,
                                         FeatureSwitches switches, FeatureEnablementStateSource stateSource,
                                         FeatureConditionRegistry registry, FeatureEnablementEvaluationResults results,
                                         FeatureEnablementStateMapper stateMapper,
                                         FeatureEnablementEventMapper eventMapper, FeatureSignOffBundleMapper bundleMapper,
                                         FeatureSignOffBundleMemberMapper memberMapper, FeatureEnablementTenant tenant,
                                         Clock clock, FeatureEnablementActorPolicy actorPolicy,
                                         ObjectProvider<FeatureEnablementCloseWarningSource> closeWarningSources) {
        this.closeWarningSources = closeWarningSources;
        this.actorPolicy = actorPolicy;
        this.catalog = catalog;
        this.holder = holder;
        this.switches = switches;
        this.stateSource = stateSource;
        this.registry = registry;
        this.results = results;
        this.stateMapper = stateMapper;
        this.eventMapper = eventMapper;
        this.bundleMapper = bundleMapper;
        this.memberMapper = memberMapper;
        this.tenant = tenant;
        this.clock = clock;
    }

    // ---------------------------------------------------------------- 応答の形（値・氏名を含めない）

    /**
     * 開放単位の一覧の1行。{@code closedReasonKey}・{@code closedReasonGuide} は閉鎖の理由の区分（画面は code でなく文で出す）。
     */
    public record UnitSummary(String key, String displayName, String parentKey, boolean databaseManaged,
                              boolean restartRequired, boolean privacyUnit, String state, String closedReason,
                              String closedReasonKey, String closedReasonGuide, int version, boolean restartPending,
                              LocalDate openUntil, boolean effectiveOpen, List<String> closedReasons,
                              EvaluationView lastEvaluation, Long signOffDaysRemaining) {
    }

    /** 評価の結果（code と成否だけ）。 */
    public record EvaluationView(Instant evaluatedAt, String purpose, int satisfied, int failing, List<CheckView> checks) {
    }

    /**
     * 条件の1件。{@code guide} は業務の言葉の区分（{@link FeatureConditionGuide#key()}）、{@code guideUnit} は文に入れる開放単位の key
     * （親の条件だけ）、{@code guideScreen} は直す画面の key（{@link FeatureConditionGuide#screen()}。画面で直せなければ null）。
     */
    public record CheckView(String code, String category, String scope, String status, boolean temporal,
                            LocalDate validUntil, List<String> detailCodes, String guide, String guideUnit,
                            String guideScreen) {
    }

    /**
     * 開放単位の詳細（{@code version}・{@code state} は DB から読み直した版と状態で、{@code version} は閉鎖の {@code expectedVersion} に
     * 使う。画面が見せている状態（{@code unit.state}。memory の snapshot）と違えば、画面は読み直してから操作させる。{@code closeWarnings} は
     * 閉鎖の確認の dialog に出す警告の件数。design §5.5。{@code reference} は足りない条件・使えない理由がある時の、log の code を追える番号
     * （無ければ null））。
     */
    public record UnitDetail(UnitSummary unit, int version, String state, Opened opened, List<RequiredSignOff> signOffs,
                             List<KeyView> keys, List<SettingValueView> settings, List<String> children,
                             List<String> subgates, List<FeatureEnablementCloseWarningSource.CloseWarning> closeWarnings,
                             String reference) {
    }

    /** 最後に開いた操作（開いた管理者・時刻・理由。一度も開いていなければ null）。 */
    public record Opened(Long openedBy, LocalDateTime openedAt, String reason, boolean restricted) {
    }

    /**
     * 関係する設定の今の値（未設定は null）。{@code restricted} は、個人情報の機能の設定のため値を出さない（個人情報の管理者だけが見られる。
     * {@code set} で設定済みか否かだけを出す）。
     */
    public record SettingValueView(String key, String value, boolean set, boolean restricted) {

        static SettingValueView visible(String key, String value) {
            return new SettingValueView(key, value, value != null && !value.isBlank(), false);
        }

        static SettingValueView restricted(String key, String value) {
            return new SettingValueView(key, null, value != null && !value.isBlank(), true);
        }
    }

    /** 開放単位が要する署名の種別と現在の確認済みの署名（氏名を含めない）。 */
    public record RequiredSignOff(String kindCode, String kindClass, List<String> signerRoles, String conditionSetting,
                                  boolean applicable, String bundleKind, Long signOffId, Integer version,
                                  LocalDate signedOn, LocalDate expiresOn, String status, Long daysRemaining) {
    }

    /** 条件になる鍵（名前と、最後の評価で分かった有無だけ。値は持たない）。 */
    public record KeyView(String name, Boolean present) {
    }

    /** 署名の延長の申請（一覧・応答）。 */
    public record RequestView(long id, String type, String target, String proposedValue, String status, Long requestedBy,
                              boolean mine, LocalDateTime requestedAt, LocalDateTime expiresAt, Long decidedBy,
                              LocalDateTime decidedAt, int version, String conditionSummary, String reason,
                              String decisionReason) {
    }

    /**
     * 履歴の1件（{@code reasonKey}・{@code reasonGuide} は開放単位の履歴の理由の区分、{@code detail} は設定の変更前・変更後の値と、開いた時に
     * 確かめた接続の内容、{@code reason} は管理者が書いた理由。ほかの履歴は条件の要約を返さない）。{@code restricted} は、個人情報の機能の
     * 履歴のため、ある {@code detail}・{@code reason} を出していない（個人情報の管理者だけが見られる）。
     */
    public record EventView(long id, String subjectType, String subjectKey, Long subjectId, String eventType,
                            String fromState, String toState, String reasonCode, String reasonKey, String reasonGuide,
                            String detail, String reason, String actorType, Long actorUserId, Long generation,
                            LocalDateTime occurredAt, boolean restricted) {
    }

    /** 一覧の頁。 */
    public record PageView<T>(List<T> records, long total, long current, long size) {
    }

    /** 署名の組の一覧の1行（member は種別と署名 ID だけ）。 */
    public record BundleView(long id, String bundleKind, String status, int version, Long registeredBy,
                             LocalDateTime registeredAt, Long confirmedBy, LocalDateTime confirmedAt, String endReason,
                             Map<String, Long> members, List<String> carriedOverKinds) {
    }

    /** 目録（画面の選択肢）。 */
    public record CatalogView(List<UnitCatalog> units, List<KindCatalog> kinds, List<BundleCatalog> bundles,
                              List<String> manualCloseReasons, Long actorUserId) {
    }

    public record UnitCatalog(String key, String displayName, String parentKey, List<String> signOffKinds,
                              List<String> keys) {
    }

    public record KindCatalog(String code, String kindClass, int maxValidityDays, List<String> signerRoles,
                              List<String> structuredFields, String bundleKind, boolean privacy, boolean extendable,
                              List<String> requiredBy) {
    }

    public record BundleCatalog(String code, List<String> requiredKinds, List<String> optionalKinds) {
    }

    // ---------------------------------------------------------------- 読取り

    /** 開放単位の一覧（目録の全件。{@link Feature} の順）。 */
    public List<UnitSummary> units(FeatureEnablementActor actor) {
        requireActor(actor);
        FeatureEnablementSnapshot snapshot = holder.get();
        List<UnitSummary> list = new ArrayList<>();
        for (UnitDefinition unit : catalog.units()) {
            list.add(summary(unit, snapshot));
        }
        return list;
    }

    /** 開放単位の詳細。 */
    public UnitDetail unit(String key, FeatureEnablementActor actor) {
        requireActor(actor);
        Feature feature = feature(key);
        UnitDefinition unit = catalog.unit(feature);
        FeatureEnablementSnapshot snapshot = holder.get();
        LocalDate today = FeatureEvaluationContext.businessDate(clock);
        Set<String> applicable = Set.copyOf(SignOffRequirements.applicableKinds(catalog, feature, snapshot.settings()));
        List<RequiredSignOff> signOffs = new ArrayList<>();
        for (SignOffRequirement requirement : unit.signOffs()) {
            SignOffKind kind = catalog.kind(requirement.kindCode()).orElse(null);
            FeatureEnablementSnapshot.ConfirmedSignOff confirmed = snapshot.signOffs().get(requirement.kindCode());
            boolean isApplicable = applicable.contains(requirement.kindCode());
            String status = !isApplicable ? "NOT_APPLICABLE" : confirmed == null ? "MISSING"
                    : confirmed.signedOn().isAfter(today) ? "NOT_YET_SIGNED"
                    : today.isBefore(confirmed.expiresOn()) ? "CONFIRMED" : "EXPIRED";
            signOffs.add(new RequiredSignOff(requirement.kindCode(), kind == null ? null : kind.kindClass().name(),
                    kind == null ? List.of() : kind.signerRoles(), requirement.whenSettingSet(), isApplicable,
                    kind == null ? null : kind.bundleKind(), confirmed == null ? null : confirmed.id(),
                    confirmed == null ? null : confirmed.version(), confirmed == null ? null : confirmed.signedOn(),
                    confirmed == null ? null : confirmed.expiresOn(), status,
                    confirmed == null ? null : ChronoUnit.DAYS.between(today, confirmed.expiresOn())));
        }
        FeatureEvaluation evaluation = results.latest(feature).orElse(null);
        List<KeyView> keys = new ArrayList<>();
        for (KeyRequirement requirement : unit.keys()) {
            keys.add(new KeyView(requirement.name(), keyPresence(evaluation, requirement.name())));
        }
        List<String> children = catalog.children(feature).stream().map(Feature::name).toList();
        boolean restricted = restricted(unit, actor);
        List<SettingValueView> settings = new ArrayList<>();
        for (String settingKey : FeatureEnablementCatalog.settingsOf(feature)) {
            String value = snapshot.setting(settingKey).orElse(null);
            settings.add(restricted ? SettingValueView.restricted(settingKey, value)
                    : SettingValueView.visible(settingKey, value));
        }
        List<String> subgates = unit.subgates().stream().map(subgate -> subgate.code()).toList();
        FeatureEnablementState row = stateMapper.selectByKey(tenant.tenantId(), feature.name());
        UnitSummary summary = summary(unit, snapshot);
        return new UnitDetail(summary, row == null || row.getVersion() == null
                ? FeatureEnablementServiceImpl.VERSION_NONE : row.getVersion(), EnablementState.of(row == null ? null
                : row.getState()).name(),
                row == null || row.getOpenedAt() == null ? null
                        : new Opened(row.getOpenedBy(), row.getOpenedAt(), restricted ? null : row.getOpenReason(),
                                restricted && row.getOpenReason() != null),
                signOffs, keys, List.copyOf(settings), children, subgates, closeWarnings(feature, snapshot),
                reference(summary, feature, evaluation));
    }

    /** 画面に出す条件・理由に足りないものがあれば、その code を log に残して番号を返す。 */
    private static String reference(UnitSummary summary, Feature feature, FeatureEvaluation evaluation) {
        List<FeatureConditionCheck> failing = evaluation == null ? List.of() : evaluation.blocking();
        List<String> reasons = "OPEN".equals(summary.state()) ? summary.closedReasons() : List.of();
        return failing.isEmpty() && reasons.isEmpty() ? null
                : FeatureConditionTrace.record("detail", feature, summary.state(), failing, reasons);
    }

    /**
     * 閉鎖の警告（拡張点の件数。読めない拡張点は飛ばす。閉鎖そのものは妨げない）。親を閉じると開いている子も
     * {@code AUTO_CLOSED(PARENT_CLOSED)} になるため、DB で開いている子の警告も合わせて出す（例: NF01 本体の閉鎖で二者確認の DUAL template
     * の件数。復審 rb-fe-b-656d71b8 の P3-2）。
     */
    private List<FeatureEnablementCloseWarningSource.CloseWarning> closeWarnings(Feature feature,
                                                                               FeatureEnablementSnapshot snapshot) {
        List<FeatureEnablementCloseWarningSource.CloseWarning> warnings = new ArrayList<>(closeWarnings(feature));
        for (Feature child : catalog.children(feature)) {
            if (snapshot.unit(child).state().openLike()) {
                warnings.addAll(closeWarnings(child, snapshot));
            }
        }
        return List.copyOf(warnings);
    }

    /** 1つの開放単位の閉鎖の警告。 */
    private List<FeatureEnablementCloseWarningSource.CloseWarning> closeWarnings(Feature feature) {
        if (closeWarningSources == null) {
            return List.of();
        }
        List<FeatureEnablementCloseWarningSource.CloseWarning> warnings = new ArrayList<>();
        closeWarningSources.orderedStream().filter(source -> source.features().contains(feature)).forEach(source -> {
            try {
                for (FeatureEnablementCloseWarningSource.CloseWarning warning : source.closeWarnings(feature)) {
                    if (warning != null && warning.count() > 0) {
                        warnings.add(warning);
                    }
                }
            } catch (RuntimeException e) {
                log.warn("[機能の開放] 閉鎖の警告の件数を読めません（警告を出さずに続けます）: feature={} source={} exceptionClass={}",
                        feature.name(), source.getClass().getSimpleName(), e.getClass().getSimpleName());
            }
        });
        return List.copyOf(warnings);
    }

    /**
     * その場で1件を評価する（{@code Purpose.DISPLAY}。結果を返して最後の評価として記録するだけで、状態を遷移させない）。開放単位ごとに
     * {@link #DISPLAY_EVALUATION_INTERVAL} に1回まで（それより早ければ 429）。
     */
    public EvaluationView evaluate(String key, FeatureEnablementActor actor) {
        requireActor(actor);
        Feature feature = feature(key);
        Instant now = clock.instant();
        boolean[] allowed = {false};
        lastDisplayEvaluation.compute(feature, (unit, last) -> {
            if (last == null || !now.isBefore(last.plus(DISPLAY_EVALUATION_INTERVAL))) {
                allowed[0] = true;
                return now;
            }
            return last;
        });
        if (!allowed[0]) {
            throw BusinessException.of(429, "error.featureEnablement.evaluateTooSoon");
        }
        FeatureEvaluation evaluation = registry.evaluate(feature, new FeatureEvaluationContext(tenant.tenantId(),
                FeatureEvaluationContext.businessDate(clock), clock, holder.get(), FeatureEvaluationContext.Purpose.DISPLAY,
                Set.of(feature), true));
        results.record(evaluation);
        return evaluationView(evaluation);
    }

    /** 履歴（新しい順。subject の種類・key・期間で絞る）。 */
    public PageView<EventView> events(long current, long size, String subjectType, String subjectKey, LocalDate from,
                                      LocalDate to, FeatureEnablementActor actor) {
        requireActor(actor);
        Page<FeatureEnablementEvent> page = PageUtils.safePage(current, size, DEFAULT_PAGE_SIZE, MAX_PAGE_SIZE);
        LambdaQueryWrapper<FeatureEnablementEvent> wrapper = new LambdaQueryWrapper<FeatureEnablementEvent>()
                .eq(FeatureEnablementEvent::getTenantId, tenant.tenantId())
                .eq(subjectType != null && !subjectType.isBlank(), FeatureEnablementEvent::getSubjectType,
                        subjectType == null ? null : subjectType.trim())
                .eq(subjectKey != null && !subjectKey.isBlank(), FeatureEnablementEvent::getSubjectKey,
                        subjectKey == null ? null : subjectKey.trim())
                .ge(from != null, FeatureEnablementEvent::getOccurredAt, from == null ? null : from.atStartOfDay())
                .lt(to != null, FeatureEnablementEvent::getOccurredAt, to == null ? null : to.plusDays(1).atStartOfDay())
                .orderByDesc(FeatureEnablementEvent::getId);
        Page<FeatureEnablementEvent> result = eventMapper.selectPage(page, wrapper);
        boolean privacyAdmin = actorPolicy.isPrivacyAdmin(actor);
        return new PageView<>(result.getRecords().stream()
                .map(event -> eventView(event, !privacyAdmin && privacyEvent(event))).toList(),
                result.getTotal(), result.getCurrent(), result.getSize());
    }

    /** 署名の組の一覧（新しい順。member は種別と署名 ID だけ）。 */
    public List<BundleView> bundles(FeatureEnablementActor actor) {
        requireActor(actor);
        List<BundleView> list = new ArrayList<>();
        for (FeatureSignOffBundle bundle : bundleMapper.selectList(new LambdaQueryWrapper<FeatureSignOffBundle>()
                .eq(FeatureSignOffBundle::getTenantId, tenant.tenantId()).orderByDesc(FeatureSignOffBundle::getId)
                .last("LIMIT 100"))) {
            Map<String, Long> members = new LinkedHashMap<>();
            List<String> carried = new ArrayList<>();
            for (FeatureSignOffBundleMember member : memberMapper.selectByBundle(bundle.getId())) {
                members.put(member.getKindCode(), member.getSignOffId());
                if (Integer.valueOf(1).equals(member.getCarriedOver())) {
                    carried.add(member.getKindCode());
                }
            }
            list.add(new BundleView(bundle.getId(), bundle.getBundleKind(), bundle.getStatus(),
                    bundle.getVersion() == null ? 0 : bundle.getVersion(), bundle.getRegisteredBy(),
                    bundle.getRegisteredAt(), bundle.getConfirmedBy(), bundle.getConfirmedAt(), bundle.getEndReason(),
                    members, carried));
        }
        return list;
    }

    /** 目録（種別・類・上限・役割・構造化された値の項目・組。画面の選択肢）。 */
    public CatalogView catalog(FeatureEnablementActor actor) {
        requireActor(actor);
        List<UnitCatalog> units = new ArrayList<>();
        for (UnitDefinition unit : catalog.units()) {
            units.add(new UnitCatalog(unit.feature().name(), unit.feature().displayName(),
                    unit.feature().parent().map(Feature::name).orElse(null),
                    unit.signOffs().stream().map(SignOffRequirement::kindCode).toList(),
                    unit.keys().stream().map(KeyRequirement::name).toList()));
        }
        List<KindCatalog> kinds = new ArrayList<>();
        for (SignOffKind kind : catalog.kinds()) {
            kinds.add(new KindCatalog(kind.code(), kind.kindClass().name(), kind.kindClass().maxValidityDays(),
                    kind.signerRoles(), kind.structuredFields(), kind.bundleKind(), kind.privacy(),
                    kind.kindClass().extendable(), catalog.unitsRequiring(kind.code()).stream().map(Feature::name).toList()));
        }
        List<BundleCatalog> bundles = new ArrayList<>();
        for (BundleKind bundle : catalog.bundleKinds()) {
            bundles.add(new BundleCatalog(bundle.code(), bundle.requiredMembers(), bundle.optionalMembers()));
        }
        return new CatalogView(units, kinds, bundles, FeatureEnablementCatalog.MANUAL_CLOSE_REASONS, actor.userId());
    }

    /** 署名の延長の申請の応答の形。 */
    public RequestView view(FeatureEnablementRequest request, FeatureEnablementActor actor) {
        requireActor(actor);
        return requestView(request, actor);
    }

    // ---------------------------------------------------------------- helper

    private UnitSummary summary(UnitDefinition unit, FeatureEnablementSnapshot snapshot) {
        Feature feature = unit.feature();
        boolean managed = stateSource.database();
        FeatureEnablementSnapshot.UnitView view = snapshot.unit(feature);
        boolean effective = switches.isEnabled(feature);
        LocalDate openUntil = managed && !LocalDate.MIN.equals(view.openUntil()) && !LocalDate.MAX.equals(view.openUntil())
                ? view.openUntil() : null;
        Long daysRemaining = openUntil == null ? null
                : ChronoUnit.DAYS.between(FeatureEvaluationContext.businessDate(clock), openUntil);
        String closedReasonKey = FeatureConditionGuide.closedReasonKey(view.closedReason());
        return new UnitSummary(feature.name(), feature.displayName(), feature.parent().map(Feature::name).orElse(null),
                managed, unit.restartRequired(), unit.privacyUnit(), view.state().name(), view.closedReason(),
                closedReasonKey, reasonGuide(closedReasonKey, view.closedReason()),
                view.version(), view.restartPending(), openUntil, effective,
                effective ? List.of() : switches.closedReasons(feature),
                results.latest(feature).map(FeatureEnablementQueryService::evaluationView).orElse(null), daysRemaining);
    }

    /** 理由の文に続ける条件の区分（条件の名前を続けない理由は null）。 */
    private static String reasonGuide(String reasonKey, String reasonCode) {
        FeatureConditionGuide condition = FeatureConditionGuide.reasonCondition(reasonKey, reasonCode);
        return condition == null ? null : condition.key();
    }

    private static Boolean keyPresence(FeatureEvaluation evaluation, String name) {
        if (evaluation == null) {
            return null;
        }
        String prefix = "secret." + name + ".";
        for (FeatureConditionCheck check : evaluation.checks()) {
            if (check.code().startsWith(prefix)) {
                return check.code().equals(prefix + "present") ? Boolean.TRUE
                        : check.status() == FeatureConditionCheck.Status.UNVERIFIABLE ? null : Boolean.FALSE;
            }
        }
        return null;
    }

    static EvaluationView evaluationView(FeatureEvaluation evaluation) {
        List<CheckView> checks = evaluation.checks().stream().map(FeatureEnablementQueryService::checkView).toList();
        int satisfied = (int) evaluation.checks().stream().filter(FeatureConditionCheck::passing).count();
        return new EvaluationView(evaluation.evaluatedAt(), evaluation.purpose().name(), satisfied,
                evaluation.checks().size() - satisfied, checks);
    }

    /** 条件の1件（業務の言葉の区分を添える）。 */
    public static CheckView checkView(FeatureConditionCheck check) {
        Feature parent = FeatureConditionGuide.parentOf(check.code());
        FeatureConditionGuide guide = FeatureConditionGuide.of(check.code());
        return new CheckView(check.code(), check.category().name(), check.scope().name(), check.status().name(),
                check.temporal(), check.validUntil(), check.detailCodes(), guide.key(),
                parent == null ? null : parent.name(), guide.screen() == null ? null : guide.screen().key());
    }

    private static RequestView requestView(FeatureEnablementRequest request, FeatureEnablementActor actor) {
        return new RequestView(request.getId(), request.getRequestType(), request.getTargetKey(),
                request.getProposedValue(), request.getStatus(), request.getRequestedBy(),
                Objects.equals(request.getRequestedBy(), actor.userId()), request.getRequestedAt(), request.getExpiresAt(),
                request.getDecidedBy(), request.getDecidedAt(), request.getVersion() == null ? 0 : request.getVersion(),
                request.getConditionSummary(), request.getReason(), request.getDecisionReason());
    }

    /** 個人情報の機能の値・開いた時の内容を、個人情報の管理者でない管理者に出さないか（設定の名前と設定済みか否かまで）。 */
    private boolean restricted(UnitDefinition unit, FeatureEnablementActor actor) {
        return unit.privacyUnit() && !actorPolicy.isPrivacyAdmin(actor);
    }

    /** 個人情報の機能（開放単位・設定）の履歴か。 */
    private boolean privacyEvent(FeatureEnablementEvent event) {
        for (UnitDefinition unit : catalog.units()) {
            if (unit.privacyUnit() && (unit.feature().name().equals(event.getSubjectKey())
                    || FeatureEnablementCatalog.settingsOf(unit.feature()).contains(event.getSubjectKey()))) {
                return true;
            }
        }
        return false;
    }

    private static EventView eventView(FeatureEnablementEvent event, boolean restricted) {
        String detail = "SETTING".equals(event.getSubjectType())
                || FeatureEnablementServiceImpl.EVENT_OPENED_CONFIGURATION.equals(event.getEventType())
                ? event.getConditionSummary() : null;
        boolean feature = "FEATURE".equals(event.getSubjectType());
        String reasonKey = feature
                ? FeatureConditionGuide.eventReasonKey(event.getEventType(), event.getReasonCode()) : null;
        return new EventView(event.getId(), event.getSubjectType(), event.getSubjectKey(), event.getSubjectId(),
                event.getEventType(), event.getFromState(), event.getToState(), event.getReasonCode(),
                reasonKey, reasonGuide(reasonKey, event.getReasonCode()),
                restricted ? null : detail, restricted ? null : event.getReason(),
                event.getActorType(), event.getActorUserId(), event.getGeneration(), event.getOccurredAt(),
                restricted && (detail != null || event.getReason() != null));
    }

    private Feature feature(String key) {
        Feature feature = featureOrNull(key);
        if (feature == null || catalog.units().stream().noneMatch(unit -> unit.feature() == feature)) {
            throw BusinessException.of(404, "error.featureEnablement.unknownUnit");
        }
        return feature;
    }

    private static Feature featureOrNull(String key) {
        if (key == null) {
            return null;
        }
        try {
            return Feature.valueOf(key.trim());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static void requireActor(FeatureEnablementActor actor) {
        if (actor == null) {
            throw BusinessException.of(403, FeatureEnablementActorPolicy.ACTOR_NOT_ALLOWED);
        }
    }
}
