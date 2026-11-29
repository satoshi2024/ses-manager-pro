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
        assertThat(FeatureEnablementH2Fixture.notices()).filteredOn(notice -> notice.eventKey().equals("settingChanged"))
                .extracting(notice -> notice.args()[2]).contains(PROCEDURE,
                        FeatureEnablementNotifier.text("featureEnablement.setting.days", "30"));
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
        for (String invalid : List.of("0", "59m", "367", "30日")) {
            assertRejected(() -> settingChanges.preview(AGE, invalid, privacyAdmin), 400,
                    "error.featureEnablement.settingDurationInvalid");
        }
        for (String invalid : List.of("手順書", "あ".repeat(65), "手順書\n第3版", "本人確認手順書（未定）", "手順書 TBD")) {
            assertRejected(() -> settingChanges.preview(RULE, invalid, privacyAdmin), 400,
                    "error.featureEnablement.settingTextInvalid");
        }
        assertRejected(() -> settingChanges.preview(RULE, "手順書‮第3版", privacyAdmin), 400,
                "error.featureEnablement.textInvalidCharacter");
        assertRejected(() -> settingChanges.change(RULE, PROCEDURE, -1, " ", true, privacyAdmin), 400,
                "error.featureEnablement.reasonRequired");
        assertRejected(() -> settingChanges.change(RULE, PROCEDURE, -1, REASON, false, privacyAdmin), 400,
                "error.featureEnablement.acknowledgementRequired");
        assertRejected(() -> settingChanges.change(RULE, PROCEDURE, 0, REASON, true, privacyAdmin), 409,
                "error.featureEnablement.contentChanged");
    }

    @Test
    void 変更の向きは長くする変更と手順書の変更をより目立つ警告にする() {
        assertThat(settingChanges.preview(DUE, "30", privacyAdmin).direction()).isEqualTo("WIDEN");
        settingChanges.change(DUE, "30", -1, REASON, true, privacyAdmin);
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
        fixture.confirmedSignOffs(Feature.NF07_DSAR, java.time.LocalDate.of(2026, 11, 1), java.time.LocalDate.of(2027, 10, 1));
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
