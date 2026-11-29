package com.ses.featureenablement.service;

import com.ses.common.exception.BusinessException;
import com.ses.config.feature.Feature;
import com.ses.config.feature.FeatureSwitches;
import com.ses.featureenablement.FeatureEnablementH2Fixture;
import com.ses.featureenablement.FeatureEnablementOpening;
import com.ses.featureenablement.FeatureEnablementTestConfiguration;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import com.ses.featureenablement.condition.FeatureConditionCheck;
import com.ses.featureenablement.condition.FeatureConditionEvaluator;
import com.ses.featureenablement.condition.FeatureConditionRegistry;
import com.ses.featureenablement.condition.FeatureConfigFingerprint;
import com.ses.featureenablement.condition.FeatureConfigurationItem;
import com.ses.featureenablement.condition.FeatureEvaluationContext;
import com.ses.featureenablement.condition.FeatureOpenFingerprint;
import com.ses.featureenablement.config.FeatureEnablementProperties;
import com.ses.featureenablement.evaluation.FeatureEnablementEvaluationResults;
import com.ses.featureenablement.state.FeatureEnablementSnapshotHolder;
import com.ses.featureenablement.state.FeatureEnablementSnapshotLoader;
import com.ses.featureenablement.state.FeatureEnablementStateSource;
import com.ses.featureenablement.state.FeatureEnablementTenant;
import com.ses.mapper.FeatureEnablementStateMapper;
import com.ses.service.AuditLogService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.transaction.AfterTransaction;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

/**
 * ENT-FE-C1（feature-enablement-console requirements §2 の D-11、FE-RQ-002・003・013）: 管理者1名が開く・閉じる操作を H2 で確かめる。
 * 「内容の確認」（版と操作の指紋）→ 理由と確認の印を付けた実行、版・指紋の不一致、理由・印なし、総スイッチ、親子、NF05 の開く遷移の
 * 前提、条件の不成立、監査の失敗、通知、閉鎖の版と理由。試験の transaction の中で入れた行だけを読み、rollback で消す
 * （{@code TestIsolationAuditTest}）。commit の後の通知と snapshot の読直しは {@link FeatureEnablementH2Fixture#runAfterCommit()} で同じ
 * transaction の中から呼ぶ。実際の並行は {@code FeatureEnablementConcurrencyMySqlTest}（mysql shard 1）が確かめる。
 */
@SpringBootTest(properties = "app.feature-enablement.source=database")
@ActiveProfiles("test")
@Import(FeatureEnablementTestConfiguration.class)
@Transactional
class FeatureEnablementServiceH2Test {

    private static final LocalDate SIGNED = LocalDate.of(2026, 11, 1);
    private static final LocalDate EXPIRES = LocalDate.of(2027, 11, 1);

    @Autowired
    private FeatureEnablementService service;
    @Autowired
    private FeatureEnablementOpenPreviewService previews;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private FeatureEnablementCatalog catalog;
    @Autowired
    private FeatureEnablementTestConfiguration.MutableTestClock clock;
    @Autowired
    private FeatureEnablementSnapshotHolder holder;
    @Autowired
    private FeatureEnablementSnapshotLoader loader;
    @Autowired
    private FeatureEnablementStateSource stateSource;
    @Autowired
    private FeatureEnablementWriteSupport write;
    @Autowired
    private FeatureEnablementActorPolicy actorPolicy;
    @Autowired
    private FeatureEnablementStateMapper stateMapper;
    @Autowired
    private FeatureSwitches switches;
    @Autowired
    private FeatureEnablementProperties properties;
    @Autowired
    private AuditLogService auditLogService;
    @Autowired
    private org.springframework.transaction.PlatformTransactionManager transactionManager;

    private FeatureEnablementH2Fixture fixture;
    private FeatureEnablementActor admin;
    private FeatureEnablementActor other;

    @BeforeEach
    void setUp() {
        clock.reset();
        fixture = new FeatureEnablementH2Fixture(jdbc, catalog);
        admin = fixture.admin();
        other = fixture.admin();
    }

    @AfterTransaction
    void restoreSharedState() {
        properties.setAllowed(true);
        clock.reset();
        holder.reload();
    }

    // ---------------------------------------------------------------- 開く

    @Test
    void 管理者1名が内容を確かめて開け実効値はcommitの後の読直しで開き監査と履歴は1件ずつで申請の行を作らない() {
        FeatureEnablementOpenPreviewService.Preview preview = previews.preview(Feature.NF10, admin);
        assertThat(preview.version()).as("行の無い開放単位の版").isEqualTo(-1);
        assertThat(preview.openable()).isTrue();
        assertThat(preview.allowed()).isTrue();
        assertThat(preview.restartRequired()).isFalse();
        assertThat(preview.operationFingerprint()).matches("[0-9a-f]{64}");
        assertThat(fixture.countEvents("FEATURE", "OPENED")).as("確認は状態を変えない").isZero();

        FeatureEnablementOpenResult result = service.open(Feature.NF10, new FeatureEnablementOpenCommand(preview.version(),
                preview.operationFingerprint(), "  月次の報告を自動にするため  ", true), admin);

        assertThat(result.opened()).isTrue();
        assertThat(result.state()).isEqualTo("OPEN");
        assertThat(result.version()).isZero();
        Map<String, Object> row = row(Feature.NF10);
        assertThat(row).containsEntry("STATE", "OPEN").containsEntry("OPENED_BY", admin.userId())
                .containsEntry("OPEN_REASON", "月次の報告を自動にするため").containsEntry("VERSION", 0);
        assertThat(row.get("OPENED_AT")).isNotNull();
        assertThat(String.valueOf(row.get("OPEN_CONDITION_SUMMARY"))).contains("master.allowed=SATISFIED")
                .doesNotContain(admin.username());
        assertThat(row.get("CONFIG_FINGERPRINT")).isNull();
        assertThat(jdbc.queryForMap("SELECT from_state, to_state, actor_user_id, reason_code FROM "
                + "t_feature_enablement_event WHERE tenant_id = 'default' AND event_type = 'OPENED'"))
                .containsEntry("FROM_STATE", "CLOSED").containsEntry("TO_STATE", "OPEN")
                .containsEntry("ACTOR_USER_ID", admin.userId()).containsEntry("REASON_CODE", null);
        assertThat(fixture.countAudit("FEATURE_OPENED")).isEqualTo(1);
        assertThat(String.valueOf(jdbc.queryForObject("SELECT CONCAT(before_state, after_state) FROM t_audit_log "
                + "WHERE application_code = 'FEATURE_OPENED' AND method = 'FEAT_EN'", String.class)))
                .as("監査に自由記述の理由を入れない").contains(preview.operationFingerprint()).doesNotContain("月次の報告");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_feature_enablement_request WHERE tenant_id = 'default'",
                Long.class)).as("申請の行を作らない").isZero();
        assertThat(switches.isEnabled(Feature.NF10)).as("commit の前は差し替えない").isFalse();
        FeatureEnablementH2Fixture.runAfterCommit();
        assertThat(switches.isEnabled(Feature.NF10)).as("commit の後の読直しで開く").isTrue();
        for (FeatureEnablementActor recipient : List.of(admin, other)) {
            assertThat(FeatureEnablementH2Fixture.countNotices(recipient.userId(), "opened")).as("全ての管理者へ通知")
                    .isEqualTo(1);
        }

        // 開いている間の実行は 409（内容の確認は「開ける状態ではない」を返す）
        assertConflict(() -> service.open(Feature.NF10, FeatureEnablementOpening.command(preview), other),
                "error.featureEnablement.stateNotOpenable");
        assertThat(previews.preview(Feature.NF10, other)).satisfies(again -> {
            assertThat(again.openable()).isFalse();
            assertThat(again.allowed()).isFalse();
            assertThat(again.version()).isZero();
        });
    }

    @Test
    void 版か操作の指紋が違えば開かず最新の内容を確かめれば開ける() {
        FeatureEnablementOpenPreviewService.Preview preview = previews.preview(Feature.NF10, admin);
        for (FeatureEnablementOpenCommand stale : List.of(
                new FeatureEnablementOpenCommand(0, preview.operationFingerprint(), "版が違う", true),
                new FeatureEnablementOpenCommand(-1, "0".repeat(64), "指紋が違う", true))) {
            FeatureEnablementOpenResult result = service.open(Feature.NF10, stale, admin);
            assertThat(result.outcome()).as(stale.reason()).isEqualTo(FeatureEnablementOpenResult.Outcome.CONTENT_CHANGED);
        }
        assertThat(fixture.state(Feature.NF10)).isEqualTo("CLOSED");
        assertThat(fixture.stateVersion(Feature.NF10)).isEqualTo(-1);

        // 別の開放単位の内容の指紋では開けない
        assertThat(service.open(Feature.NF10, FeatureEnablementOpening.command(previews.preview(Feature.NF03, admin)), admin)
                .outcome()).isEqualTo(FeatureEnablementOpenResult.Outcome.CONTENT_CHANGED);

        // 確かめた後に別の管理者が開いて閉じた（版が進んだ）→ 開かない。確かめ直せば開ける
        FeatureEnablementOpening.open(previews, service, Feature.NF10, other);
        service.close(Feature.NF10, fixture.stateVersion(Feature.NF10), "MANUAL_OPERATION_ERROR", other);
        assertThat(service.open(Feature.NF10, FeatureEnablementOpening.command(preview), admin).outcome())
                .isEqualTo(FeatureEnablementOpenResult.Outcome.CONTENT_CHANGED);
        assertThat(fixture.state(Feature.NF10)).isEqualTo("MANUALLY_CLOSED");
        FeatureEnablementOpenResult reopened = FeatureEnablementOpening.open(previews, service, Feature.NF10, admin);
        assertThat(reopened.version()).as("開き直すと版が進む").isEqualTo(2);
        assertThat(row(Feature.NF10)).containsEntry("OPENED_BY", admin.userId()).containsEntry("CLOSED_REASON", null)
                .containsEntry("CLOSED_BY", null);
        assertThat(fixture.countAudit("FEATURE_OPENED")).isEqualTo(2);
    }

    @Test
    void 理由と確認の印と内容の確認の無い操作は400で管理者以外は403() {
        FeatureEnablementOpenPreviewService.Preview preview = previews.preview(Feature.NF10, admin);
        String fingerprint = preview.operationFingerprint();
        assertBadRequest(new FeatureEnablementOpenCommand(-1, fingerprint, null, true), "error.featureEnablement.reasonRequired");
        assertBadRequest(new FeatureEnablementOpenCommand(-1, fingerprint, "  ", true), "error.featureEnablement.reasonRequired");
        assertBadRequest(new FeatureEnablementOpenCommand(-1, fingerprint, "あ".repeat(501), true),
                "error.featureEnablement.reasonTooLong");
        assertBadRequest(new FeatureEnablementOpenCommand(-1, fingerprint, "理由", false),
                "error.featureEnablement.acknowledgementRequired");
        assertBadRequest(new FeatureEnablementOpenCommand(-1, " ", "理由", true), "error.featureEnablement.previewRequired");
        assertBadRequest(null, "error.featureEnablement.reasonRequired");
        assertThat(fixture.state(Feature.NF10)).isEqualTo("CLOSED");
        // 500 文字ちょうどは受け付ける
        assertThat(service.open(Feature.NF10, new FeatureEnablementOpenCommand(-1, fingerprint, "あ".repeat(500), true), admin)
                .opened()).isTrue();

        FeatureEnablementActor sales = fixture.user("営業");
        for (org.assertj.core.api.ThrowableAssert.ThrowingCallable call : List.<org.assertj.core.api.ThrowableAssert.ThrowingCallable>of(
                () -> previews.preview(Feature.NF03, sales),
                () -> service.open(Feature.NF03, FeatureEnablementOpening.command(previews.preview(Feature.NF03, admin)), sales),
                () -> service.close(Feature.NF10, 0, "MANUAL_OTHER", sales))) {
            BusinessException denied = catchThrowableOfType(call, BusinessException.class);
            assertThat(denied).isNotNull();
            assertThat(denied.getCode()).isEqualTo(403);
        }
        assertThat(fixture.state(Feature.NF03)).isEqualTo("CLOSED");
    }

    @Test
    void 総スイッチが閉じていれば開く操作は409で内容の確認は開けないと返す() {
        FeatureEnablementOpenCommand command = FeatureEnablementOpening.command(previews.preview(Feature.NF10, admin));
        properties.setAllowed(false);
        try {
            assertConflict(() -> service.open(Feature.NF10, command, admin), "error.featureEnablement.masterClosed");
            assertThat(previews.preview(Feature.NF10, admin).allowed()).isFalse();
        } finally {
            properties.setAllowed(true);
        }
        assertThat(fixture.state(Feature.NF10)).isEqualTo("CLOSED");
        assertThat(fixture.countAudit("FEATURE_OPENED")).isZero();
    }

    @Test
    void 子は親が開いていなければ開けず親を開いた後は確かめ直して開く() {
        FeatureEnablementOpenPreviewService.Preview before = previews.preview(Feature.NF03_CERTIFICATION_PII, admin);
        assertThat(before.parentKey()).isEqualTo("NF03");
        assertThat(before.allowed()).isFalse();
        FeatureEnablementOpenResult closedParent = service.open(Feature.NF03_CERTIFICATION_PII,
                FeatureEnablementOpening.command(before), admin);
        assertThat(closedParent.outcome()).isEqualTo(FeatureEnablementOpenResult.Outcome.CONDITIONS_UNSATISFIED);
        assertThat(closedParent.failing()).extracting(FeatureConditionCheck::code).containsExactly("parent.NF03.closed");

        FeatureEnablementOpening.open(previews, service, Feature.NF03, admin);
        assertThat(service.open(Feature.NF03_CERTIFICATION_PII, FeatureEnablementOpening.command(before), admin).outcome())
                .as("親の状態が変わった後に、前の確認の内容では開かない")
                .isEqualTo(FeatureEnablementOpenResult.Outcome.CONTENT_CHANGED);
        FeatureEnablementOpening.open(previews, service, Feature.NF03_CERTIFICATION_PII, admin);
        assertThat(fixture.state(Feature.NF03_CERTIFICATION_PII)).isEqualTo("OPEN");
    }

    @Test
    void 条件が成り立たなければ開かず成り立たない条件を返しNF07はprivacy_adminだけ() {
        // 試験の目録の NF04 は署名を要する（署名の基盤の試験用）
        FeatureEnablementOpenResult missing = FeatureEnablementOpening.attempt(previews, service, Feature.NF04, admin);
        assertThat(missing.outcome()).isEqualTo(FeatureEnablementOpenResult.Outcome.CONDITIONS_UNSATISFIED);
        assertThat(missing.failing()).extracting(FeatureConditionCheck::code).contains("signoff.NF04_SRE.missing");
        assertThat(fixture.stateVersion(Feature.NF04)).as("行を作らない").isEqualTo(-1);

        // 固有の評価器を要する開放単位は評価器が無ければ開けない（FE-AC-001-02）。評価器が prod だけにある NF07 本人請求で確かめる。
        // NF07 を開閉できるのは privacy-admin の管理者だけ（権限の規則）
        fixture.confirmedSignOffs(Feature.NF07_DSAR, SIGNED, EXPIRES);
        assertForbidden(() -> previews.preview(Feature.NF07_DSAR, admin));
        assertForbidden(() -> service.open(Feature.NF07_DSAR, new FeatureEnablementOpenCommand(-1, "0".repeat(64), "理由",
                true), admin));
        FeatureEnablementActor privacyAdmin = privacyAdmin();
        FeatureEnablementOpenResult noEvaluator = FeatureEnablementOpening.attempt(previews, service, Feature.NF07_DSAR,
                privacyAdmin);
        assertThat(noEvaluator.failing()).extracting(FeatureConditionCheck::code)
                .containsExactly(FeatureConditionRegistry.CODE_EVALUATOR_MISSING);
        assertThat(fixture.state(Feature.NF07_DSAR)).isEqualTo("CLOSED");
    }

    /**
     * NF05 outbound の開く遷移の前提（{@code barrier.offRecorded}）は開く操作で必ず判定する（REQUEST・APPROVAL を OPEN に統合しても
     * 漏れない）。成り立てば次の再起動で反映する状態（{@code OPEN_PENDING_RESTART}）になり、実効値は閉のまま。
     */
    @Test
    void NF05_outboundは停止の記録が無ければ開かず成り立てば次の再起動で開く状態になる() {
        AtomicReference<FeatureConditionCheck.Status> barrier =
                new AtomicReference<>(FeatureConditionCheck.Status.UNSATISFIED);
        AtomicReference<FeatureConfigFingerprint> configuration = new AtomicReference<>(
                new FeatureConfigFingerprint("nf05-integration-hub-outbound-v2", "a".repeat(64)));
        FeatureConditionEvaluator evaluator = new FeatureConditionEvaluator() {
            @Override
            public Set<Feature> features() {
                return Set.of(Feature.NF05_OUTBOUND);
            }

            @Override
            public List<FeatureConditionCheck> evaluate(Feature feature, FeatureEvaluationContext context) {
                return List.of(new FeatureConditionCheck(FeatureEnablementCatalog.CODE_NF05_BARRIER_OFF,
                        FeatureConditionCheck.Category.AUTO, null, barrier.get(), false, null, List.of()));
            }

            @Override
            public java.util.Optional<FeatureConfigFingerprint> configFingerprint(Feature feature,
                                                                                 FeatureEvaluationContext context) {
                return java.util.Optional.ofNullable(configuration.get());
            }

            @Override
            public List<FeatureConfigurationItem> configuration(Feature feature, FeatureEvaluationContext context) {
                return List.of(new FeatureConfigurationItem("destinations", List.of("hooks.partner-a.example:443")));
            }
        };
        // 前提だけを見るため、固有の評価器1つだけの registry で組み立てる（NF05 の鍵・接続の内容は別の試験が確かめる）
        FeatureConditionRegistry registry = new FeatureConditionRegistry(catalog, List.of(evaluator));
        FeatureEnablementServiceImpl local = new FeatureEnablementServiceImpl(write, actorPolicy, registry, catalog,
                stateMapper, properties);
        FeatureEnablementOpenPreviewService localPreviews = new FeatureEnablementOpenPreviewService(actorPolicy, registry,
                catalog, loader, stateSource, new FeatureEnablementEvaluationResults(),
                FeatureEnablementTenant.fixed(FeatureEnablementH2Fixture.TENANT), properties, clock);

        FeatureEnablementOpenPreviewService.Preview preview = localPreviews.preview(Feature.NF05_OUTBOUND, admin);
        assertThat(preview.restartRequired()).isTrue();
        assertThat(preview.allowed()).isFalse();
        FeatureEnablementOpenResult blocked = local.open(Feature.NF05_OUTBOUND, FeatureEnablementOpening.command(preview),
                admin);
        assertThat(blocked.outcome()).isEqualTo(FeatureEnablementOpenResult.Outcome.CONDITIONS_UNSATISFIED);
        assertThat(blocked.failing()).extracting(FeatureConditionCheck::code)
                .containsExactly(FeatureEnablementCatalog.CODE_NF05_BARRIER_OFF);
        assertThat(fixture.state(Feature.NF05_OUTBOUND)).isEqualTo("CLOSED");

        barrier.set(FeatureConditionCheck.Status.SATISFIED);
        FeatureEnablementOpenPreviewService.Preview satisfied = localPreviews.preview(Feature.NF05_OUTBOUND, admin);
        assertThat(satisfied.allowed()).isTrue();
        assertThat(satisfied.configurationRequired()).as("接続の内容を出し「この内容で開く」の印を要する").isTrue();
        assertThat(satisfied.configuration()).containsExactly(new FeatureConfigurationItem("destinations",
                List.of("hooks.partner-a.example:443")));
        // 「この内容で開く」の印が無ければ 400
        BusinessException notAcknowledged = catchThrowableOfType(() -> local.open(Feature.NF05_OUTBOUND,
                new FeatureEnablementOpenCommand(satisfied.version(), satisfied.operationFingerprint(), "理由", true), admin),
                BusinessException.class);
        assertThat(notAcknowledged.getCode()).isEqualTo(400);
        assertThat(notAcknowledged.getMessageKey()).isEqualTo("error.featureEnablement.configurationNotAcknowledged");
        // 確かめた後に接続の内容が変われば（truststore の差替え等）開かない
        FeatureConfigFingerprint reviewed = configuration.get();
        configuration.set(new FeatureConfigFingerprint("nf05-integration-hub-outbound-v2", "b".repeat(64)));
        assertThat(local.open(Feature.NF05_OUTBOUND, FeatureEnablementOpening.command(satisfied), admin).outcome())
                .isEqualTo(FeatureEnablementOpenResult.Outcome.CONTENT_CHANGED);
        // 指紋を計算できなければ、条件が成り立っていても開かない（画面でも開けない）
        configuration.set(null);
        FeatureEnablementOpenPreviewService.Preview noFingerprint = localPreviews.preview(Feature.NF05_OUTBOUND, admin);
        assertThat(noFingerprint.allowed()).isFalse();
        assertThat(local.open(Feature.NF05_OUTBOUND, FeatureEnablementOpening.command(noFingerprint), admin).outcome())
                .isEqualTo(FeatureEnablementOpenResult.Outcome.CONDITIONS_UNSATISFIED);
        assertThat(fixture.state(Feature.NF05_OUTBOUND)).isEqualTo("CLOSED");
        configuration.set(reviewed);

        FeatureEnablementOpenResult opened = local.open(Feature.NF05_OUTBOUND,
                FeatureEnablementOpening.command(localPreviews.preview(Feature.NF05_OUTBOUND, admin)), admin);
        assertThat(opened.state()).isEqualTo("OPEN_PENDING_RESTART");
        assertThat(jdbc.queryForMap("SELECT config_fingerprint, config_fingerprint_format FROM t_feature_enablement_state "
                + "WHERE tenant_id = 'default' AND feature_key = 'NF05_OUTBOUND'"))
                .containsEntry("CONFIG_FINGERPRINT", "a".repeat(64))
                .containsEntry("CONFIG_FINGERPRINT_FORMAT", "nf05-integration-hub-outbound-v2");
        assertThat(jdbc.queryForObject("SELECT after_state FROM t_audit_log WHERE application_code = 'FEATURE_OPENED' "
                + "AND after_state LIKE '%NF05_OUTBOUND%'", String.class)).contains("\"config\":\"" + "a".repeat(64) + "\"")
                .hasSizeLessThanOrEqualTo(255);
        assertThat(fixture.state(Feature.NF05_OUTBOUND)).isEqualTo("OPEN_PENDING_RESTART");
        FeatureEnablementH2Fixture.runAfterCommit();
        assertThat(switches.isEnabled(Feature.NF05_OUTBOUND)).as("次の再起動まで実効値は閉").isFalse();
        assertThat(FeatureEnablementH2Fixture.countNotices(other.userId(), "openedPendingRestart")).isEqualTo(1);
    }

    @Test
    void 監査を書けなければ開く操作のtransactionはrollbackになる() {
        FeatureEnablementOpenCommand command = FeatureEnablementOpening.command(previews.preview(Feature.NF10, admin));
        doThrow(new IllegalStateException("audit")).when(auditLogService).recordDomainEventRequired(any());

        assertThat(catchThrowableOfType(() -> service.open(Feature.NF10, command, admin), IllegalStateException.class))
                .isNotNull();

        // 試験の transaction に参加した開く操作の transaction が rollback-only にした（commit されない。実 commit は MySQL の試験）
        org.springframework.transaction.TransactionStatus status = transactionManager.getTransaction(
                new org.springframework.transaction.support.DefaultTransactionDefinition());
        assertThat(status.isRollbackOnly()).isTrue();
        transactionManager.commit(status);
        assertThat(FeatureEnablementH2Fixture.countNotices(other.userId(), "opened")).as("通知を登録しない").isZero();
    }

    /** 世代の lock の直後の失効の先行の閉鎖は、開く操作が結果の値で拒む時も commit される（例外にしない）。 */
    @Test
    void 開く操作の最初に失効した開放単位を自動閉鎖し開く操作を拒んでもその閉鎖は残る() {
        fixture.confirmedSignOffs(Feature.NF04, SIGNED, EXPIRES);
        jdbc.update("UPDATE t_feature_sign_off SET expires_on = ? WHERE tenant_id = 'default' AND kind_code = 'NF04_SRE'",
                LocalDate.of(2026, 11, 25));
        FeatureEnablementOpening.open(previews, service, Feature.NF04, admin);
        clock.advance(Duration.ofDays(3));

        FeatureEnablementOpenResult rejected = service.open(Feature.NF10, new FeatureEnablementOpenCommand(-1,
                "0".repeat(64), "指紋が違う", true), admin);

        assertThat(rejected.outcome()).isEqualTo(FeatureEnablementOpenResult.Outcome.CONTENT_CHANGED);
        assertThat(fixture.state(Feature.NF04)).isEqualTo("AUTO_CLOSED");
        assertThat(fixture.closedReason(Feature.NF04)).isEqualTo("SIGN_OFF_EXPIRED");
        assertThat(fixture.countAudit("FEATURE_AUTO_CLOSED")).isEqualTo(1);
    }

    /** 画面の内容の確認と実行は同じ規則の指紋を使う（評価・状態から計算し直した値と一致する）。 */
    @Test
    void 内容の確認の指紋は読み直した状態と評価から計算し直した値と一致する() {
        FeatureEnablementOpening.open(previews, service, Feature.NF03, admin);
        FeatureEnablementOpenPreviewService.Preview preview = previews.preview(Feature.NF03_CERTIFICATION_PII, admin);
        List<FeatureConditionCheck> checks = preview.evaluation().checks().stream()
                .map(check -> new FeatureConditionCheck(check.code(),
                        FeatureConditionCheck.Category.valueOf(check.category()),
                        FeatureConditionCheck.Scope.valueOf(check.scope()),
                        FeatureConditionCheck.Status.valueOf(check.status()), check.temporal(), check.validUntil(),
                        check.detailCodes())).toList();
        assertThat(preview.operationFingerprint()).isEqualTo(FeatureOpenFingerprint.of(catalog,
                Feature.NF03_CERTIFICATION_PII, loader.load(FeatureEnablementH2Fixture.TENANT),
                new com.ses.featureenablement.condition.FeatureEvaluation(Feature.NF03_CERTIFICATION_PII,
                        FeatureEvaluationContext.Purpose.OPEN, checks, clock.instant())));
        assertThat(preview.evaluation().purpose()).isEqualTo("OPEN");
        assertThat(preview.evaluation().checks()).filteredOn(check -> check.code().startsWith("parent."))
                .singleElement().satisfies(check -> {
                    assertThat(check.guide()).isEqualTo("parent");
                    assertThat(check.guideUnit()).isEqualTo("NF03");
                });
    }

    // ---------------------------------------------------------------- 閉じる

    @Test
    void 閉鎖は版と目録の理由の区分が必須で全ての管理者へ通知し子を自動閉鎖し開き直しても子は閉じたまま() {
        FeatureEnablementOpening.open(previews, service, Feature.NF03, admin);
        FeatureEnablementOpening.open(previews, service, Feature.NF03_CERTIFICATION_PII, admin);
        int version = fixture.stateVersion(Feature.NF03);

        assertConflict(() -> service.close(Feature.NF03, version + 1, "MANUAL_SECURITY_INCIDENT", other),
                "error.featureEnablement.contentChanged");
        assertConflict(() -> service.close(Feature.NF03, -1, "MANUAL_SECURITY_INCIDENT", other),
                "error.featureEnablement.contentChanged");
        // 閉鎖の理由は目録の区分だけ（自由記述と system の理由の code を書かせない。review rb-fe-a1 P3-4）
        for (String reason : new String[]{"誤って開いた", "SIGN_OFF_REVOKED", "", null}) {
            BusinessException invalid = catchThrowableOfType(() -> service.close(Feature.NF03, version, reason, other),
                    BusinessException.class);
            assertThat(invalid.getCode()).as(String.valueOf(reason)).isEqualTo(400);
        }
        assertThat(fixture.state(Feature.NF03)).isEqualTo("OPEN");

        service.close(Feature.NF03, version, "MANUAL_SECURITY_INCIDENT", other);

        assertThat(fixture.state(Feature.NF03)).isEqualTo("MANUALLY_CLOSED");
        assertThat(fixture.closedReason(Feature.NF03)).isEqualTo("MANUAL_SECURITY_INCIDENT");
        assertThat(row(Feature.NF03)).containsEntry("CLOSED_BY", other.userId());
        assertThat(fixture.state(Feature.NF03_CERTIFICATION_PII)).isEqualTo("AUTO_CLOSED");
        assertThat(fixture.closedReason(Feature.NF03_CERTIFICATION_PII)).isEqualTo("PARENT_CLOSED");
        FeatureEnablementH2Fixture.runAfterCommit();
        assertThat(FeatureEnablementH2Fixture.countNotices(admin.userId(), "closed")).as("手動の閉鎖は全ての管理者へ")
                .isEqualTo(1);
        assertConflict(() -> service.close(Feature.NF03, fixture.stateVersion(Feature.NF03), "MANUAL_OTHER", other),
                "error.featureEnablement.stateNotOpen");
        assertConflict(() -> service.close(Feature.NF10, -1, "MANUAL_OTHER", other), "error.featureEnablement.stateNotOpen");

        FeatureEnablementOpening.open(previews, service, Feature.NF03, admin);
        assertThat(fixture.state(Feature.NF03)).isEqualTo("OPEN");
        assertThat(fixture.state(Feature.NF03_CERTIFICATION_PII)).as("子は開き直すまで閉じたまま").isEqualTo("AUTO_CLOSED");
    }

    // ---------------------------------------------------------------- helper

    private void assertBadRequest(FeatureEnablementOpenCommand command, String messageKey) {
        BusinessException rejected = catchThrowableOfType(() -> service.open(Feature.NF10, command, admin),
                BusinessException.class);
        assertThat(rejected).as(messageKey).isNotNull();
        assertThat(rejected.getCode()).isEqualTo(400);
        assertThat(rejected.getMessageKey()).isEqualTo(messageKey);
    }

    private static void assertConflict(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, String messageKey) {
        BusinessException conflict = catchThrowableOfType(call, BusinessException.class);
        assertThat(conflict).as(messageKey).isNotNull();
        assertThat(conflict.getCode()).isEqualTo(409);
        assertThat(conflict.getMessageKey()).isEqualTo(messageKey);
    }

    private static void assertForbidden(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        BusinessException forbidden = catchThrowableOfType(call, BusinessException.class);
        assertThat(forbidden).isNotNull();
        assertThat(forbidden.getCode()).isEqualTo(403);
        assertThat(forbidden.getMessageKey()).isEqualTo(FeatureEnablementActorPolicy.ACTOR_NOT_ALLOWED);
    }

    /** privacy-admin group に所属させた有効な管理者（NF07 の行為者。{@code FeatureSignOffBundleH2Test} と同じ形）。 */
    private FeatureEnablementActor privacyAdmin() {
        FeatureEnablementActor actor = fixture.admin();
        Long group = jdbc.queryForList("SELECT id FROM m_permission_group WHERE tenant_id = ? AND group_key = "
                + "'privacy-admin' AND enabled = 1 AND deleted_flag = 0", Long.class, FeatureEnablementH2Fixture.TENANT)
                .stream().findFirst().orElse(null);
        if (group == null) {
            jdbc.update("INSERT INTO m_permission_group (tenant_id, group_key, group_name, enabled, deleted_flag) "
                    + "VALUES (?, 'privacy-admin', 'privacy-admin', 1, 0)", FeatureEnablementH2Fixture.TENANT);
            group = jdbc.queryForObject("SELECT id FROM m_permission_group WHERE tenant_id = ? AND group_key = "
                    + "'privacy-admin'", Long.class, FeatureEnablementH2Fixture.TENANT);
        }
        jdbc.update("INSERT INTO t_user_permission_group (tenant_id, user_id, group_id, assigned_by, deleted_flag) "
                + "VALUES (?, ?, ?, 1, 0)", FeatureEnablementH2Fixture.TENANT, actor.userId(), group);
        return actor;
    }

    private Map<String, Object> row(Feature feature) {
        return jdbc.queryForMap("SELECT * FROM t_feature_enablement_state WHERE tenant_id = 'default' AND feature_key = ?",
                feature.name());
    }
}
