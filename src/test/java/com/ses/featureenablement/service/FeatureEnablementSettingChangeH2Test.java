package com.ses.featureenablement.service;

import com.ses.common.exception.BusinessException;
import com.ses.config.feature.Feature;
import com.ses.featureenablement.FeatureEnablementH2Fixture;
import com.ses.featureenablement.FeatureEnablementOpening;
import com.ses.featureenablement.FeatureEnablementTestConfiguration;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import com.ses.featureenablement.config.FeatureEnablementProperties;
import com.ses.featureenablement.evaluation.FeatureEnablementEvaluationService;
import com.ses.featureenablement.condition.FeatureEvaluationContext;
import com.ses.featureenablement.state.FeatureEnablementOverlay;
import com.ses.featureenablement.state.FeatureEnablementSnapshotHolder;
import com.ses.featureenablement.state.FeatureEnablementStateSource;
import com.ses.service.AuditLogService;
import com.ses.service.servicedesk.PortalServiceRequestVisibilityPolicy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.transaction.AfterTransaction;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

/**
 * ENT-FE-C1（feature-enablement-console requirements §2 の D-14、FE-RQ-010・FE-AC-010-01/02）: NF02 の公開範囲（visible-since）の変更は
 * 管理者1名が画面で行う。
 *
 * <ul>
 *   <li>変更前・変更後の値を確かめて（広げる変更か狭める変更か）変える。次の判定から新しい範囲になり、未設定へも戻せる。</li>
 *   <li>値の形の違いは 400、同じ値は 409、確認の印なしは 400、版の不一致は 409、総スイッチが閉なら 409、管理者以外は 403。</li>
 *   <li>変更前・変更後の値を履歴・監査・全ての管理者への通知に残す。監査の失敗は rollback。</li>
 *   <li>顧客ポータルの内容の確認に今の値を出し、確かめた後に設定が変わると開かない。</li>
 * </ul>
 * 行は試験の transaction の中で入れ、rollback で消す。
 */
@SpringBootTest(properties = "app.feature-enablement.source=database")
@ActiveProfiles("test")
@Import(FeatureEnablementTestConfiguration.class)
@Transactional
class FeatureEnablementSettingChangeH2Test {

    private static final String KEY = FeatureEnablementCatalog.SETTING_NF02_VISIBLE_SINCE;
    private static final String CODES = FeatureEnablementCatalog.SETTING_NF06_SOURCE_CODES;
    private static final String V1 = "2027-04-01T00:00:00+09:00";
    private static final String REASON = "顧客への案内に合わせるため";
    private static final String V2 = "2027-05-01T00:00:00+09:00";

    @Autowired
    private FeatureEnablementSettingChangeService settingChanges;
    @Autowired
    private FeatureEnablementService service;
    @Autowired
    private FeatureEnablementOpenPreviewService previews;
    @Autowired
    private FeatureEnablementWriteSupport write;
    @Autowired
    private FeatureEnablementActorPolicy actorPolicy;
    @Autowired
    private com.ses.mapper.FeatureEnablementSettingMapper settingMapper;
    @Autowired
    private com.ses.mapper.FeatureEnablementStateMapper stateMapper;
    @Autowired
    private FeatureEnablementEvaluationService evaluation;
    @Autowired
    private FeatureEnablementStateSource stateSource;
    @Autowired
    private FeatureEnablementProperties properties;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private FeatureEnablementCatalog catalog;
    @Autowired
    private FeatureEnablementSnapshotHolder holder;
    @Autowired
    private FeatureEnablementOverlay overlay;
    @Autowired
    private FeatureEnablementTestConfiguration.MutableTestClock clock;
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
        for (Feature feature : Feature.values()) {
            overlay.open(feature, FeatureEnablementOverlay.AUTO_CLOSE_PENDING);
        }
        holder.reload();
    }

    @Test
    void 管理者1名が値を確かめて変えると次の判定から新しい範囲になり変更前後の値を履歴と監査と通知に残し未設定へも戻せる() {
        PortalServiceRequestVisibilityPolicy policy = new PortalServiceRequestVisibilityPolicy(stateSource);
        holder.reload();
        assertThat(policy.visibleSince()).as("変える前は未設定（portal 起票だけ）").isEmpty();
        assertThat(settingChanges.settings(admin)).extracting(FeatureEnablementSettingChangeService.SettingView::key)
                .containsExactly(KEY, CODES, FeatureEnablementCatalog.SETTING_NF07_DUE_DAYS,
                        FeatureEnablementCatalog.SETTING_NF07_IDENTITY_RULE,
                        FeatureEnablementCatalog.SETTING_NF07_PACKAGE_MAX_AGE);
        assertThat(settingChanges.settings(admin).get(0)).satisfies(view -> {
            assertThat(view.key()).isEqualTo(KEY);
            assertThat(view.kind()).isEqualTo("DATETIME");
            assertThat(view.value()).isNull();
            assertThat(view.version()).as("行の無い設定の版").isEqualTo(-1);
            assertThat(view.unitKey()).isEqualTo("NF02_CUSTOMER_PORTAL");
            assertThat(view.effective()).isTrue();
        });

        FeatureEnablementSettingChangeService.ChangePreview preview = settingChanges.preview(KEY, " " + V1 + " ", admin);
        assertThat(preview.before()).isNull();
        assertThat(preview.after()).as("正規化した値").isEqualTo(V1);
        assertThat(preview.version()).isEqualTo(-1);
        assertThat(preview.direction()).as("未設定からの変更は広げる変更").isEqualTo("WIDEN");
        assertThat(fixture.countEvents("SETTING", "CHANGED")).as("確認は変えない").isZero();

        FeatureEnablementSettingChangeService.SettingView changed = settingChanges.change(KEY, V1, -1, REASON, true, admin);

        assertThat(changed.value()).isEqualTo(V1);
        assertThat(changed.version()).isZero();
        Map<String, Object> row = jdbc.queryForMap("SELECT setting_value, version, changed_by, changed_at "
                + "FROM t_feature_enablement_setting WHERE tenant_id = 'default' AND setting_key = ?", KEY);
        assertThat(row).containsEntry("SETTING_VALUE", V1).containsEntry("CHANGED_BY", admin.userId());
        assertThat(row.get("CHANGED_AT")).isNotNull();
        assertThat(jdbc.queryForObject("SELECT condition_summary FROM t_feature_enablement_event WHERE tenant_id = 'default' "
                + "AND subject_type = 'SETTING' AND event_type = 'CHANGED'", String.class))
                .isEqualTo("{\"before\":null,\"after\":\"" + V1 + "\"}");
        assertThat(jdbc.queryForObject("SELECT reason FROM t_feature_enablement_event WHERE tenant_id = 'default' "
                + "AND subject_type = 'SETTING' AND event_type = 'CHANGED'", String.class)).as("理由は履歴の列に残す")
                .isEqualTo(REASON);
        assertThat(jdbc.queryForMap("SELECT before_state, after_state FROM t_audit_log WHERE application_code = "
                + "'FEATURE_SETTING_REASON' AND method = 'FEAT_EN'")).as("理由も監査に残す")
                .containsEntry("BEFORE_STATE", "{\"setting\":\"" + KEY + "\",\"part\":\"1/1\"}")
                .containsEntry("AFTER_STATE", REASON);
        assertThat(jdbc.queryForMap("SELECT before_state, after_state FROM t_audit_log WHERE application_code = "
                + "'FEATURE_SETTING_CHANGED' AND method = 'FEAT_EN'"))
                .containsEntry("BEFORE_STATE", "{\"setting\":\"" + KEY + "\",\"value\":null}")
                .containsEntry("AFTER_STATE", "{\"setting\":\"" + KEY + "\",\"value\":\"" + V1 + "\"}");
        for (FeatureEnablementActor recipient : List.of(admin, other)) {
            assertThat(FeatureEnablementH2Fixture.countNotices(recipient.userId(), "settingChanged")).isEqualTo(1);
        }
        assertThat(FeatureEnablementH2Fixture.notices()).filteredOn(notice -> notice.eventKey().equals("settingChanged"))
                .singleElement().satisfies(notice -> assertThat(notice.args()[2]).as("変更後の値（日本時間の読める形）")
                        .isEqualTo(FeatureEnablementNotifier.text("featureEnablement.setting.jst", "2027-04-01 00:00")))
                .satisfies(notice -> assertThat(notice.args()[3]).as("理由").isEqualTo(REASON));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_feature_enablement_request WHERE tenant_id = 'default'",
                Long.class)).as("申請の行を作らない").isZero();
        holder.reload();
        assertThat(policy.visibleSince()).as("変えた後の次の判定から新しい範囲").contains(OffsetDateTime.parse(V1));

        // 別の管理者が狭める（日時を後にする）。続けて未設定へ戻す
        assertThat(settingChanges.preview(KEY, V2, other).direction()).isEqualTo("NARROW");
        assertThat(settingChanges.change(KEY, V2, 0, REASON, true, other).version()).isEqualTo(1);
        assertThat(settingChanges.preview(KEY, V1, other).direction()).as("日時を前にすると広げる変更").isEqualTo("WIDEN");
        assertThat(settingChanges.preview(KEY, "", other).direction()).isEqualTo("NARROW");
        assertThat(settingChanges.change(KEY, "", 1, REASON, true, admin).value()).isNull();
        assertThat(jdbc.queryForObject("SELECT setting_value FROM t_feature_enablement_setting WHERE tenant_id = 'default' "
                + "AND setting_key = ?", String.class, KEY)).isNull();
        holder.reload();
        assertThat(policy.visibleSince()).isEmpty();
        assertThat(fixture.countEvents("SETTING", "CHANGED")).isEqualTo(3);
    }

    @Test
    void 形の違う値と同じ値と印なしと版の不一致と総スイッチと管理者以外は拒み行を書かない() {
        assertRejected(() -> settingChanges.change(KEY, "2027-04-01T00:00:00", -1, REASON, true, admin), 400,
                "error.featureEnablement.settingValueInvalid");
        assertRejected(() -> settingChanges.preview(KEY, "2027-04-01", admin), 400,
                "error.featureEnablement.settingValueInvalid");
        assertRejected(() -> settingChanges.change(KEY, "1".repeat(101), -1, REASON, true, admin), 400,
                "error.featureEnablement.settingValueInvalid");
        assertRejected(() -> settingChanges.change(KEY, "", -1, REASON, true, admin), 409, "error.featureEnablement.settingUnchanged");
        assertRejected(() -> settingChanges.change(KEY, V1, -1, REASON, false, admin), 400,
                "error.featureEnablement.acknowledgementRequired");
        assertRejected(() -> settingChanges.change(KEY, V1, 0, REASON, true, admin), 409, "error.featureEnablement.contentChanged");
        // 理由は必須で500文字まで
        assertRejected(() -> settingChanges.change(KEY, V1, -1, " ", true, admin), 400, "error.featureEnablement.reasonRequired");
        assertRejected(() -> settingChanges.change(KEY, V1, -1, null, true, admin), 400,
                "error.featureEnablement.reasonRequired");
        assertRejected(() -> settingChanges.change(KEY, V1, -1, "あ".repeat(501), true, admin), 400,
                "error.featureEnablement.reasonTooLong");
        // DB が扱えない年を portal の照会へ渡さない（年の範囲。ENT-FE-C1b の P3-3）
        for (String year : List.of("+999999999-12-31T23:59:59+09:00", "1999-12-31T23:59:59+09:00",
                "2101-01-01T00:00:00+09:00", "-0001-01-01T00:00:00Z")) {
            assertRejected(() -> settingChanges.change(KEY, year, -1, REASON, true, admin), 400,
                    "error.featureEnablement.settingValueInvalid");
            assertThat(FeatureEnablementSettingRules.readable(year)).as(year).isFalse();
        }
        for (String year : List.of("2000-01-01T00:00:00+09:00", "2100-12-31T23:59:59+09:00")) {
            assertThat(settingChanges.preview(KEY, year, admin).after()).isEqualTo(year);
        }
        // 値と理由の使えない文字（零幅・双方向・制御文字。P3-2）
        for (String invalid : List.of(V1 + "\u200B", "\u202E" + V1, V1 + "\u0000")) {
            assertRejected(() -> settingChanges.preview(KEY, invalid, admin), 400,
                    "error.featureEnablement.textInvalidCharacter");
        }
        assertRejected(() -> settingChanges.change(KEY, V1, -1, "理由\u2069", true, admin), 400,
                "error.featureEnablement.textInvalidCharacter");
        // 変更の規則が無い key は変えられない
        for (String key : List.of("nf02.other", "nf07.dsar.other")) {
            assertRejected(() -> settingChanges.change(key, V1, -1, REASON, true, admin), 400,
                    "error.featureEnablement.settingUnknown");
        }
        FeatureEnablementActor sales = fixture.user("営業");
        assertRejected(() -> settingChanges.change(KEY, V1, -1, REASON, true, sales), 403,
                FeatureEnablementActorPolicy.ACTOR_NOT_ALLOWED);
        assertRejected(() -> settingChanges.preview(KEY, V1, sales), 403, FeatureEnablementActorPolicy.ACTOR_NOT_ALLOWED);
        properties.setAllowed(false);
        assertRejected(() -> settingChanges.change(KEY, V1, -1, REASON, true, admin), 409, "error.featureEnablement.masterClosed");
        properties.setAllowed(true);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_feature_enablement_setting WHERE tenant_id = 'default'",
                Long.class)).isZero();

        settingChanges.change(KEY, V1, -1, REASON, true, admin);
        // 同じ時点（offset の書き方だけが違う）は同じ値
        assertRejected(() -> settingChanges.change(KEY, "2027-03-31T15:00:00Z", 0, REASON, true, admin), 409,
                "error.featureEnablement.settingUnchanged");
        assertRejected(() -> settingChanges.change(KEY, V1, 0, REASON, true, admin), 409, "error.featureEnablement.settingUnchanged");
        assertRejected(() -> settingChanges.change(KEY, V2, -1, REASON, true, other), 409, "error.featureEnablement.contentChanged");
    }

    /** ENT-FE-C2: NF06 の取り込みを許す元のシステムの名単（追加・削除・正規化・空・51件・不正な code）。 */
    @Test
    void 取込元の名単を追加し減らし正規化し不正な値と51件を拒む() {
        FeatureEnablementSettingChangeService.ChangePreview first = settingChanges.preview(CODES, "SFA_2\n crm-legacy ,\n", admin);
        assertThat(first.after()).as("小文字にそろえ重複と空を除いて昇順").isEqualTo("crm-legacy,sfa_2");
        assertThat(first.direction()).isEqualTo("WIDEN");
        assertThat(first.unitKey()).isEqualTo("NF06");
        settingChanges.change(CODES, "SFA_2,crm-legacy,CRM-legacy", -1, REASON, true, admin);
        assertThat(settingChanges.settings(admin).get(1)).satisfies(view -> {
            assertThat(view.kind()).isEqualTo("CODE_LIST");
            assertThat(view.value()).isEqualTo("crm-legacy,sfa_2");
            assertThat(view.version()).isZero();
        });
        holder.reload();
        assertThat(holder.get().setting(CODES)).contains("crm-legacy,sfa_2");

        // 追加は広げる変更、削除は狭める変更、入替えは広げる変更、順序と大小だけの違いは同じ値
        assertThat(settingChanges.preview(CODES, "crm-legacy,sfa_2,new", admin).direction()).isEqualTo("WIDEN");
        assertThat(settingChanges.preview(CODES, "crm-legacy", admin).direction()).isEqualTo("NARROW");
        assertThat(settingChanges.preview(CODES, "other", admin).direction()).isEqualTo("WIDEN");
        assertRejected(() -> settingChanges.change(CODES, "sfa_2,CRM-LEGACY", 0, REASON, true, admin), 409,
                "error.featureEnablement.settingUnchanged");
        settingChanges.change(CODES, "crm-legacy", 0, REASON, true, other);
        assertThat(jdbc.queryForObject("SELECT condition_summary FROM t_feature_enablement_event WHERE subject_key = ? "
                + "ORDER BY id DESC LIMIT 1", String.class, CODES)).isEqualTo("{\"before\":\"crm-legacy,sfa_2\",\"after\":"
                + "\"crm-legacy\"}");
        assertThat(FeatureEnablementH2Fixture.notices()).filteredOn(notice -> notice.eventKey().equals("settingChanged"))
                .last().satisfies(notice -> {
                    assertThat(notice.args()[1]).isEqualTo("crm-legacy, sfa_2 (2)");
                    assertThat(notice.args()[2]).isEqualTo("crm-legacy (1)");
                });

        for (String invalid : List.of("9crm", "crm legacy", "crm;sfa", "取引", "a" + "b".repeat(64))) {
            assertRejected(() -> settingChanges.change(CODES, "crm-legacy," + invalid, 1, REASON, true, admin), 400,
                    "error.featureEnablement.settingCodeInvalid");
        }
        String fifty = String.join(",", java.util.stream.IntStream.rangeClosed(1, 50).mapToObj(i -> "src-" + i).toList());
        assertRejected(() -> settingChanges.change(CODES, fifty + ",src-51", 1, REASON, true, admin), 400,
                "error.featureEnablement.settingTooManyCodes");
        assertThat(settingChanges.change(CODES, fifty, 1, REASON, true, admin).version()).isEqualTo(2);
        // NF06 が閉じている間は空（未設定）に戻せる
        assertThat(settingChanges.preview(CODES, "", admin).direction()).isEqualTo("NARROW");
        assertThat(settingChanges.change(CODES, "", 2, REASON, true, admin).value()).isNull();
    }

    /** 開いている間に名単を空にする変更は、確認でも実行でも拒む（減らす・増やすのはできる）。 */
    @Test
    void 開いている間は取込元の名単を空にできない() {
        settingChanges.change(CODES, "crm-legacy,sfa_2", -1, REASON, true, admin);
        fixture.openDirectly(Feature.NF06, admin);
        assertRejected(() -> settingChanges.preview(CODES, "", admin), 409,
                "error.featureEnablement.settingRequiredWhileOpen");
        assertRejected(() -> settingChanges.change(CODES, " , ", 0, REASON, true, admin), 409,
                "error.featureEnablement.settingRequiredWhileOpen");
        assertThat(settingChanges.change(CODES, "crm-legacy", 0, REASON, true, admin).value()).isEqualTo("crm-legacy");
        // 公開範囲は、開いている間も未設定へ戻せる（最も狭い範囲）
        fixture.openDirectly(Feature.NF02, admin);
        fixture.openDirectly(Feature.NF02_CUSTOMER_PORTAL, admin);
        settingChanges.change(KEY, V1, -1, REASON, true, admin);
        assertThat(settingChanges.change(KEY, "", 0, REASON, true, admin).value()).isNull();
    }

    /** 長い理由は、履歴・監査（複数の行に分けて全文）に残し、通知には先頭だけを出す。長い名単の履歴は増減を複数の行に全て残す。 */
    @Test
    void 長い理由と名単は列の幅に収めて残す() throws Exception {
        String reason = "\"引用符\"と改行\nを含む理由".repeat(25) + "終";
        String stored = reason.replace('\n', ' ');
        settingChanges.change(KEY, V1, -1, reason, true, admin);
        assertThat(jdbc.queryForObject("SELECT reason FROM t_feature_enablement_event WHERE subject_type = 'SETTING'",
                String.class)).as("履歴は改行も含めて全文").isEqualTo(reason);
        List<String> parts = jdbc.queryForList("SELECT after_state FROM t_audit_log WHERE application_code = "
                + "'FEATURE_SETTING_REASON' ORDER BY id", String.class);
        assertThat(String.join("", parts)).isEqualTo(stored);
        assertThat(parts).hasSizeGreaterThan(1).allSatisfy(part -> assertThat(part).hasSizeLessThanOrEqualTo(255));
        assertThat(FeatureEnablementH2Fixture.notices()).filteredOn(notice -> notice.eventKey().equals("settingChanged"))
                .singleElement().satisfies(notice -> assertThat(String.valueOf(notice.args()[3])).hasSize(101).endsWith("…"));

        String longCodes = String.join(",", java.util.stream.IntStream.rangeClosed(10, 59)
                .mapToObj(i -> "a" + "b".repeat(61) + i).toList());
        String replaced = longCodes.replace("ab", "cb");
        assertThat(longCodes).hasSize(50 * 64 + 49);
        // 1行に入る変更は変更前・変更後、入らない名単は増減を全て複数の行に残す（要約にしない。ENT-FE-C2b の P3-7）
        assertThat(FeatureEnablementSettingChangeService.eventDetails("crm", "crm,sfa"))
                .containsExactly("{\"before\":\"crm\",\"after\":\"crm,sfa\"}");
        for (String[] change : new String[][]{{null, longCodes}, {longCodes, replaced}, {longCodes, longCodes + ",x"},
                {longCodes, null}}) {
            List<String> rows = FeatureEnablementSettingChangeService.eventDetails(change[0], change[1]);
            java.util.Set<String> codes = new java.util.TreeSet<>(FeatureEnablementSettingRules.codes(change[0]));
            for (int i = 0; i < rows.size(); i++) {
                assertThat(rows.get(i)).hasSizeLessThanOrEqualTo(2000);
                com.fasterxml.jackson.databind.JsonNode detail =
                        new com.fasterxml.jackson.databind.ObjectMapper().readTree(rows.get(i));
                assertThat(detail.get("part").asInt()).isEqualTo(i + 1);
                assertThat(detail.get("parts").asInt()).isEqualTo(rows.size());
                detail.path("items").path("removed").forEach(code -> codes.remove(code.asText()));
                detail.path("items").path("added").forEach(code -> codes.add(code.asText()));
            }
            assertThat(codes).as("変更前の名単と増減から変更後を復元できる")
                    .isEqualTo(FeatureEnablementSettingRules.codes(change[1]));
        }
        // 最初の登録（50件）は CHANGED と、その続きの CHANGED_DETAIL の行になり、理由は最初の行だけが持つ
        settingChanges.change(CODES, longCodes, -1, "名単の登録のため", true, admin);
        List<Map<String, Object>> events = jdbc.queryForList("SELECT event_type, reason, condition_summary, correlation_id FROM "
                + "t_feature_enablement_event WHERE subject_key = ? ORDER BY id", CODES);
        assertThat(events).hasSizeGreaterThan(1);
        assertThat(events).extracting(event -> event.get("EVENT_TYPE")).startsWith("CHANGED", "CHANGED_DETAIL")
                .containsOnlyOnce("CHANGED");
        assertThat(events).extracting(event -> event.get("REASON")).startsWith("名単の登録のため", null)
                .containsOnlyOnce("名単の登録のため");
        assertThat(events).extracting(event -> event.get("CORRELATION_ID")).containsOnly(events.get(0).get("CORRELATION_ID"));
        java.util.Set<String> restored = new java.util.TreeSet<>();
        for (Map<String, Object> event : events) {
            new com.fasterxml.jackson.databind.ObjectMapper().readTree(String.valueOf(event.get("CONDITION_SUMMARY")))
                    .path("items").path("added").forEach(code -> restored.add(code.asText()));
        }
        assertThat(restored).isEqualTo(FeatureEnablementSettingRules.codes(longCodes));
    }

    /** ENT-FE-C1b（P3-4）: property の源では、変える前の確認も変更も 409（書いても動きが変わらない）。 */
    @Test
    void propertyの源では設定の確認も変更も拒む() {
        FeatureEnablementStateSource propertySource = org.mockito.Mockito.mock(FeatureEnablementStateSource.class);
        FeatureEnablementSettingChangeService local = new FeatureEnablementSettingChangeService(write, actorPolicy,
                settingMapper, stateMapper, com.ses.featureenablement.state.FeatureEnablementTenant.fixed("default"),
                properties, propertySource, catalog);
        assertRejected(() -> local.preview(KEY, V1, admin), 409, "error.featureEnablement.notDatabaseManaged");
        assertRejected(() -> local.change(KEY, V1, -1, REASON, true, admin), 409,
                "error.featureEnablement.notDatabaseManaged");
        assertThat(local.settings(admin)).allSatisfy(view -> assertThat(view.effective()).isFalse());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_feature_enablement_setting WHERE tenant_id = 'default'",
                Long.class)).isZero();
    }

    @Test
    void 監査を書けなければ設定の変更のtransactionはrollbackになる() {
        doThrow(new IllegalStateException("audit")).when(auditLogService).recordDomainEventRequired(any());
        assertThat(catchThrowableOfType(() -> settingChanges.change(KEY, V1, -1, REASON, true, admin), IllegalStateException.class))
                .isNotNull();
        org.springframework.transaction.TransactionStatus status = transactionManager.getTransaction(
                new org.springframework.transaction.support.DefaultTransactionDefinition());
        assertThat(status.isRollbackOnly()).isTrue();
        transactionManager.commit(status);
    }

    /** 顧客ポータルの内容の確認は今の公開範囲を出し、確かめた後に設定が変わると開かない（操作の指紋に値を含む）。 */
    @Test
    void 顧客ポータルは確かめた後に公開範囲が変わると開かず確かめ直せば開ける() {
        fixture.openDirectly(Feature.NF02, admin);
        settingChanges.change(KEY, V1, -1, REASON, true, admin);
        FeatureEnablementOpenPreviewService.Preview preview = previews.preview(Feature.NF02_CUSTOMER_PORTAL, admin);
        assertThat(preview.settings()).singleElement().satisfies(setting -> {
            assertThat(setting.key()).isEqualTo(KEY);
            assertThat(setting.value()).isEqualTo(V1);
        });

        settingChanges.change(KEY, V2, 0, REASON, true, other);
        assertThat(service.open(Feature.NF02_CUSTOMER_PORTAL, FeatureEnablementOpening.command(preview), admin).outcome())
                .isEqualTo(FeatureEnablementOpenResult.Outcome.CONTENT_CHANGED);
        assertThat(fixture.state(Feature.NF02_CUSTOMER_PORTAL)).isEqualTo("CLOSED");
        FeatureEnablementOpening.open(previews, service, Feature.NF02_CUSTOMER_PORTAL, admin);
        assertThat(fixture.state(Feature.NF02_CUSTOMER_PORTAL)).isEqualTo("OPEN");
    }

    /** 解釈できない値（DB を直接変えた等）になれば、顧客ポータルだけが定期の評価で自動閉鎖する（親の NF02 は開いたまま。D-4）。 */
    @Test
    void 公開範囲を解釈できなくなると顧客ポータルだけが自動閉鎖する() {
        fixture.openDirectly(Feature.NF02, admin);
        fixture.openDirectly(Feature.NF02_CUSTOMER_PORTAL, admin);
        fixture.settingDirectly(KEY, "2027-04-01", admin);

        evaluation.evaluateOpenUnits(FeatureEvaluationContext.Purpose.PERIODIC, false);

        assertThat(fixture.state(Feature.NF02_CUSTOMER_PORTAL)).isEqualTo("AUTO_CLOSED");
        assertThat(fixture.closedReason(Feature.NF02_CUSTOMER_PORTAL)).isEqualTo("setting.visibleSince.unreadable");
        assertThat(fixture.state(Feature.NF02)).isEqualTo("OPEN");
    }

    @Test
    void 監査の本文は長い値をSHA256にし引用符と制御文字で壊れず列の幅に収まる() {
        String longValue = "S".repeat(4000);
        String state = FeatureEnablementSettingChangeService.auditState("nf06.import-admission.source-codes", longValue);
        assertThat(state).contains("\"sha256:").hasSizeLessThanOrEqualTo(255);
        assertThat(FeatureEnablementSettingChangeService.auditState(KEY, "a\"b\\c\nd"))
                .isEqualTo("{\"setting\":\"" + KEY + "\",\"value\":\"a\\\"b\\\\c d\"}");
        assertThat(FeatureEnablementSettingChangeService.auditState("nf06.import-admission.source-codes",
                "\"".repeat(120))).as("escape で伸びる値も列の幅に収まる").hasSizeLessThanOrEqualTo(255);
    }

    // ---------------------------------------------------------------- helper

    private static void assertRejected(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, int code, String key) {
        BusinessException rejected = catchThrowableOfType(call, BusinessException.class);
        assertThat(rejected).as(key).isNotNull();
        assertThat(rejected.getCode()).isEqualTo(code);
        assertThat(rejected.getMessageKey()).isEqualTo(key);
    }
}
