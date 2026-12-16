package com.ses.featureenablement.service;

import com.ses.common.exception.BusinessException;
import com.ses.config.feature.Feature;
import com.ses.featureenablement.FeatureEnablementH2Fixture;
import com.ses.featureenablement.FeatureEnablementTestConfiguration;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import com.ses.featureenablement.state.FeatureEnablementOverlay;
import com.ses.featureenablement.state.FeatureEnablementSnapshotHolder;
import com.ses.privacy.production.dsar.PrivacyDsarSettingSource;
import com.ses.privacy.production.dsar.PrivacyDsarSettings;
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
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/**
 * 本人請求（DSAR）の設定の変更（ENT-FE-C3）: privacy-admin の管理者1名が、確認・理由・版を付けて変える。使えない値は 400、開いている間は
 * 未設定にできない。行は試験の transaction の中で入れ、rollback で消す。
 */
@SpringBootTest(properties = "app.feature-enablement.source=database")
@ActiveProfiles("test")
@Import(FeatureEnablementTestConfiguration.class)
@FeatureEnablementTestConfiguration.AuditLogSpy
@Transactional
class FeatureEnablementPrivacySettingH2Test {

    private static final String DUE = FeatureEnablementCatalog.SETTING_NF07_DUE_DAYS;
    private static final String AGE = FeatureEnablementCatalog.SETTING_NF07_PACKAGE_MAX_AGE;
    private static final String RULE = FeatureEnablementCatalog.SETTING_NF07_IDENTITY_RULE;
    private static final String PROCEDURE = "本人確認手順書 第3版";
    private static final String REASON = "社内の手順の改訂に合わせるため";

    @Autowired
    private FeatureEnablementSettingChangeService settingChanges;
    @Autowired
    private FeatureEnablementQueryService queries;
    @Autowired
    private PrivacyDsarSettingSource dsarSettings;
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

    private FeatureEnablementH2Fixture fixture;
    private FeatureEnablementActor privacyAdmin;
    private FeatureEnablementActor admin;

    @BeforeEach
    void setUp() {
        clock.reset();
        fixture = new FeatureEnablementH2Fixture(jdbc, catalog);
        admin = fixture.admin();
        privacyAdmin = fixture.privacyAdmin();
    }

    @AfterTransaction
    void restoreSharedState() {
        for (Feature feature : Feature.values()) {
            overlay.open(feature, FeatureEnablementOverlay.AUTO_CLOSE_PENDING);
        }
        holder.reload();
    }

    @Test
    void 設定した値は業務の読取りにそのまま効き日数と期間は決まった書き方にそろう() {
        holder.reload();
        assertThat(dsarSettings.current()).isEqualTo(PrivacyDsarSettings.NONE);
        settingChanges.change(DUE, " 030 ", -1, REASON, true, privacyAdmin);
        settingChanges.change(AGE, "720h", -1, REASON, true, privacyAdmin);
        settingChanges.change(RULE, "  " + PROCEDURE + " ", -1, REASON, true, privacyAdmin);
        holder.reload();
        assertThat(holder.get().setting(DUE)).contains("30");
        assertThat(holder.get().setting(AGE)).contains("30");
        assertThat(holder.get().setting(RULE)).as("手順書の名称は入力した文のまま").contains(PROCEDURE);
        assertThat(dsarSettings.current()).isEqualTo(new PrivacyDsarSettings(PROCEDURE, 30, Duration.ofDays(30)));
        assertThat(jdbc.queryForObject("SELECT reason FROM t_feature_enablement_event WHERE subject_key = ? "
                + "AND event_type = 'CHANGED'", String.class, RULE)).isEqualTo(REASON);
    }

    /**
     * 値と理由は個人情報の管理者だけが見られる（ENT-FE-C2b の micro review の判断 (b)）。全ての管理者に届く通知と、全ての管理者が読める監査には、
     * 設定の名前と設定済みか否かだけを書く。値と理由の全文は履歴の行に残る。
     */
    @Test
    void 通知と監査には値を書かず値の全文は履歴の行に残る() {
        settingChanges.change(RULE, PROCEDURE, -1, REASON, true, privacyAdmin);
        assertThat(FeatureEnablementH2Fixture.notices()).filteredOn(notice -> notice.eventKey().startsWith("settingChanged"))
                .singleElement().satisfies(notice -> {
                    assertThat(notice.eventKey()).isEqualTo("settingChangedPrivate");
                    assertThat(notice.args()).containsExactly(
                            FeatureEnablementNotifier.text("featureEnablement.setting.label." + RULE));
                });
        assertThat(jdbc.queryForList("SELECT before_state, after_state FROM t_audit_log "
                + "WHERE application_code = 'FEATURE_SETTING_CHANGED'")).singleElement().satisfies(row -> {
                    assertThat(row.get("BEFORE_STATE")).isEqualTo("{\"setting\":\"" + RULE + "\",\"set\":false}");
                    assertThat(row.get("AFTER_STATE")).isEqualTo("{\"setting\":\"" + RULE + "\",\"set\":true}");
                });
        assertThat(jdbc.queryForObject("SELECT condition_summary FROM t_feature_enablement_event WHERE subject_key = ? "
                + "AND event_type = 'CHANGED'", String.class, RULE)).contains(PROCEDURE);
    }

    @Test
    void 個人情報の管理者でない管理者には設定の名前と設定済みか否かまでを見せる() {
        settingChanges.change(RULE, PROCEDURE, -1, REASON, true, privacyAdmin);
        fixture.openDirectly(Feature.NF07_DSAR, privacyAdmin);
        fixture.openDirectly(Feature.NF03, privacyAdmin);
        holder.reload();

        FeatureEnablementSettingChangeService.SettingView hidden = setting(RULE, admin);
        assertThat(hidden.value()).isNull();
        assertThat(hidden.set()).isTrue();
        assertThat(hidden.restricted()).isTrue();
        assertThat(hidden.version()).isZero();
        assertThat(setting(DUE, admin).set()).isFalse();
        assertThat(setting(DUE, admin).restricted()).isTrue();
        assertThat(setting(FeatureEnablementCatalog.SETTING_NF02_VISIBLE_SINCE, admin).restricted())
                .as("個人情報の機能でない設定は従来どおり").isFalse();
        assertThat(setting(RULE, privacyAdmin).value()).isEqualTo(PROCEDURE);
        assertThat(setting(RULE, privacyAdmin).restricted()).isFalse();

        FeatureEnablementQueryService.UnitDetail unit = queries.unit("NF07_DSAR", admin);
        assertThat(unit.settings()).extracting(FeatureEnablementQueryService.SettingValueView::value).containsOnlyNulls();
        assertThat(unit.settings()).extracting(FeatureEnablementQueryService.SettingValueView::set)
                .containsExactlyInAnyOrder(false, false, true);
        assertThat(unit.opened().reason()).isNull();
        assertThat(unit.opened().restricted()).isTrue();
        assertThat(queries.unit("NF07_DSAR", privacyAdmin).opened().reason()).isEqualTo("fixture");
        assertThat(queries.unit("NF07_DSAR", privacyAdmin).settings())
                .extracting(FeatureEnablementQueryService.SettingValueView::value).contains(PROCEDURE);
        assertThat(queries.unit("NF03", admin).opened().reason()).as("個人情報の機能でない機能は従来どおり").isEqualTo("fixture");
    }

    @Test
    void 個人情報の機能の履歴は個人情報の管理者でなければ値と理由を出さない() {
        settingChanges.change(RULE, PROCEDURE, -1, REASON, true, privacyAdmin);
        jdbc.update("INSERT INTO t_feature_enablement_event (tenant_id, subject_type, subject_key, event_type, reason, "
                + "actor_type, actor_user_id, generation, occurred_at) VALUES ('default', 'FEATURE', 'NF07_RETENTION', 'OPENED', "
                + "'保全の運用を始めるため', 'HUMAN', ?, 97, TIMESTAMP '2026-11-23 10:00:00')", privacyAdmin.userId());
        jdbc.update("INSERT INTO t_feature_enablement_event (tenant_id, subject_type, subject_key, event_type, reason_code, "
                + "actor_type, generation, occurred_at) VALUES ('default', 'FEATURE', 'NF07_RETENTION', 'AUTO_CLOSED', "
                + "'journal.notConfigured', 'SYSTEM', 98, TIMESTAMP '2026-11-23 10:00:00')");

        FeatureEnablementQueryService.EventView changed = event("CHANGED", admin);
        assertThat(changed.subjectKey()).isEqualTo(RULE);
        assertThat(changed.detail()).isNull();
        assertThat(changed.reason()).isNull();
        assertThat(changed.restricted()).isTrue();
        assertThat(changed.actorUserId()).as("誰がいつ変えたかは見せる").isEqualTo(privacyAdmin.userId());
        assertThat(event("OPENED", admin).reason()).isNull();
        assertThat(event("OPENED", admin).restricted()).isTrue();
        FeatureEnablementQueryService.EventView closed = event("AUTO_CLOSED", admin);
        assertThat(closed.reasonKey()).as("閉じた理由の区分は全ての管理者に要る").isEqualTo("CONDITION");
        assertThat(closed.restricted()).as("隠した内容が無ければ印を付けない").isFalse();

        assertThat(event("CHANGED", privacyAdmin).detail()).contains(PROCEDURE);
        assertThat(event("CHANGED", privacyAdmin).reason()).isEqualTo(REASON);
        assertThat(event("CHANGED", privacyAdmin).restricted()).isFalse();
        assertThat(event("OPENED", privacyAdmin).reason()).isEqualTo("保全の運用を始めるため");
    }

    /** #384: 最後の変更・履歴の行為者・最後に開いた管理者は、内部の利用者IDでなく表示名で返す。 */
    @Test
    void 行為者は表示名で返し削除済みも名前を出し他tenantの名前は出さない() {
        settingChanges.change(RULE, PROCEDURE, -1, REASON, true, privacyAdmin);
        fixture.openDirectly(Feature.NF03, privacyAdmin);
        String expected = privacyAdmin.username() + "（FE試験）";

        FeatureEnablementSettingChangeService.SettingView view = setting(RULE, admin);
        assertThat(view.changedByName()).as("最後の変更は利用者名（氏名）").isEqualTo(expected);
        assertThat(view.changedByDeleted()).isFalse();
        assertThat(event("CHANGED", admin).actorName()).as("履歴の行為者も表示名").isEqualTo(expected);
        assertThat(queries.unit("NF03", admin).opened().openedByName()).as("最後に開いた管理者も表示名").isEqualTo(expected);

        // 削除済みの利用者も、誰が変えたか確かめられるよう名前と削除済みの印を返す
        jdbc.update("UPDATE sys_user SET deleted_flag = 1 WHERE id = ?", privacyAdmin.userId());
        assertThat(setting(RULE, admin).changedByName()).isEqualTo(expected);
        assertThat(setting(RULE, admin).changedByDeleted()).isTrue();
        assertThat(event("CHANGED", admin).actorDeleted()).isTrue();
        assertThat(queries.unit("NF03", admin).opened().openedByDeleted()).isTrue();

        // 他 tenant の利用者が変えたことになっている行は、その名前を出さない（画面は不明と出す）
        jdbc.update("INSERT INTO sys_user (tenant_id, username, password, real_name, role, status, failed_count, "
                + "deleted_flag) VALUES ('other-tenant', 'other-admin', 'pw', '他tenantの氏名', '管理者', 1, 0, 0)");
        Long otherId = jdbc.queryForObject("SELECT id FROM sys_user WHERE username = 'other-admin'", Long.class);
        jdbc.update("UPDATE t_feature_enablement_setting SET changed_by = ? WHERE setting_key = ?", otherId, RULE);
        jdbc.update("UPDATE t_feature_enablement_event SET actor_user_id = ? WHERE subject_key = ?", otherId, RULE);
        assertThat(setting(RULE, admin).changedByName()).isNull();
        assertThat(event("CHANGED", admin).actorName()).isNull();
    }

    private FeatureEnablementSettingChangeService.SettingView setting(String key, FeatureEnablementActor actor) {
        return settingChanges.settings(actor).stream().filter(view -> view.key().equals(key)).findFirst().orElseThrow();
    }

    private FeatureEnablementQueryService.EventView event(String type, FeatureEnablementActor actor) {
        return queries.events(1, 50, null, null, null, null, actor).records().stream()
                .filter(view -> view.eventType().equals(type)).findFirst().orElseThrow();
    }

    @Test
    void 個人情報の管理者でない管理者は確かめることも変えることもできない() {
        for (String key : List.of(DUE, AGE, RULE)) {
            String value = key.equals(RULE) ? PROCEDURE : "30";
            assertRejected(() -> settingChanges.preview(key, value, admin), 403, FeatureEnablementActorPolicy.ACTOR_NOT_ALLOWED);
            assertRejected(() -> settingChanges.change(key, value, -1, REASON, true, admin), 403,
                    FeatureEnablementActorPolicy.ACTOR_NOT_ALLOWED);
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_feature_enablement_setting WHERE setting_key LIKE 'nf07.%'",
                Long.class)).isZero();
    }

    @Test
    void 使えない値は400で値を直さず理由と確認の印と版の規則はほかの設定と同じ() {
        for (String invalid : List.of("0", "367", "14日", "1.5", "abc")) {
            assertRejected(() -> settingChanges.preview(DUE, invalid, privacyAdmin), 400,
                    "error.featureEnablement.settingDaysInvalid");
        }
        // 画面で編集できない書き方（1時間単位でない期間）は受け付けない（編集の欄が空になり、未設定に戻す操作と取り違える。P3-8）
        for (String invalid : List.of("0", "59m", "367", "30日", "PT90M", "90m", "PT1H30M", "PT1H1S")) {
            assertRejected(() -> settingChanges.preview(AGE, invalid, privacyAdmin), 400,
                    "error.featureEnablement.settingDurationInvalid");
        }
        for (String invalid : List.of("手順書", "あ".repeat(65), "手順書\n第3版", "本人確認手順書（未定）", "手順書 TBD")) {
            assertRejected(() -> settingChanges.preview(RULE, invalid, privacyAdmin), 400,
                    "error.featureEnablement.settingTextInvalid");
        }
        assertRejected(() -> settingChanges.preview(RULE, "手順書‮第3版", privacyAdmin), 400,
                "error.featureEnablement.textInvalidCharacter");
        for (String invisible : List.of("\u3164\u3164\u3164\u3164", "手順書\u3164第3版", "\u115F\u1160\uFFA0\u2800手順書")) {
            assertRejected(() -> settingChanges.preview(RULE, invisible, privacyAdmin), 400,
                    "error.featureEnablement.settingTextInvalid");
        }
        assertRejected(() -> settingChanges.change(RULE, PROCEDURE, -1, " ", true, privacyAdmin), 400,
                "error.featureEnablement.reasonRequired");
        assertRejected(() -> settingChanges.change(RULE, PROCEDURE, -1, REASON, false, privacyAdmin), 400,
                "error.featureEnablement.acknowledgementRequired");
        assertRejected(() -> settingChanges.change(RULE, PROCEDURE, 0, REASON, true, privacyAdmin), 409,
                "error.featureEnablement.contentChanged");
    }

    @Test
    void 変更の向きは長くする変更と手順書の変更をより目立つ警告にする() {
        assertThat(settingChanges.preview(DUE, "30", privacyAdmin).direction()).as("初めての設定").isEqualTo("SET");
        assertThat(settingChanges.preview(AGE, "30", privacyAdmin).direction()).isEqualTo("SET");
        assertThat(settingChanges.preview(RULE, PROCEDURE, privacyAdmin).direction()).isEqualTo("SET");
        settingChanges.change(DUE, "30", -1, REASON, true, privacyAdmin);
        assertThat(settingChanges.preview(DUE, "", privacyAdmin).direction()).as("未設定に戻す").isEqualTo("CLEAR");
        assertThat(settingChanges.preview(DUE, "31", privacyAdmin).direction()).isEqualTo("WIDEN");
        assertThat(settingChanges.preview(DUE, "29", privacyAdmin).direction()).isEqualTo("NARROW");
        assertRejected(() -> settingChanges.preview(DUE, "030", privacyAdmin), 409, "error.featureEnablement.settingUnchanged");
        settingChanges.change(AGE, "30", -1, REASON, true, privacyAdmin);
        assertThat(settingChanges.preview(AGE, "12h", privacyAdmin).direction()).isEqualTo("NARROW");
        assertThat(settingChanges.preview(AGE, "31", privacyAdmin).direction()).isEqualTo("WIDEN");
        assertRejected(() -> settingChanges.preview(AGE, "720h", privacyAdmin), 409, "error.featureEnablement.settingUnchanged");
        settingChanges.change(RULE, PROCEDURE, -1, REASON, true, privacyAdmin);
        assertThat(settingChanges.preview(RULE, "本人確認手順書 第4版", privacyAdmin).direction()).isEqualTo("WIDEN");
        assertRejected(() -> settingChanges.preview(RULE, PROCEDURE, privacyAdmin), 409,
                "error.featureEnablement.settingUnchanged");
    }

    @Test
    void 本人請求が開いている間はどの設定も空にできず閉じている間は空に戻せる() {
        settingChanges.change(DUE, "30", -1, REASON, true, privacyAdmin);
        settingChanges.change(AGE, "30", -1, REASON, true, privacyAdmin);
        settingChanges.change(RULE, PROCEDURE, -1, REASON, true, privacyAdmin);
        fixture.openDirectly(Feature.NF07_DSAR, privacyAdmin);
        for (String key : List.of(DUE, AGE, RULE)) {
            assertRejected(() -> settingChanges.preview(key, " ", privacyAdmin), 409,
                    "error.featureEnablement.settingRequiredWhileOpen");
            assertRejected(() -> settingChanges.change(key, null, 0, REASON, true, privacyAdmin), 409,
                    "error.featureEnablement.settingRequiredWhileOpen");
        }
        jdbc.update("UPDATE t_feature_enablement_state SET state = 'MANUALLY_CLOSED', closed_reason = 'MANUAL_OTHER', "
                + "closed_by = ?, closed_at = TIMESTAMP '2026-11-21 10:00:00' WHERE feature_key = 'NF07_DSAR'",
                privacyAdmin.userId());
        for (String key : List.of(DUE, AGE, RULE)) {
            assertThat(settingChanges.change(key, null, 0, REASON, true, privacyAdmin).value()).isNull();
        }
    }

    private static void assertRejected(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, int code, String key) {
        BusinessException error = catchThrowableOfType(call, BusinessException.class);
        assertThat(error).isNotNull();
        assertThat(error.getCode()).isEqualTo(code);
        assertThat(error.getMessageKey()).isEqualTo(key);
    }
}
