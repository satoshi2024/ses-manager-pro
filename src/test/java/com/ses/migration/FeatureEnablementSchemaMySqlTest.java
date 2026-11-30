package com.ses.migration;

import com.ses.test.MySQLContainer;
import com.ses.test.MySqlConstraintRejections;
import com.ses.test.MySqlTestImages;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * FE-A01・ENT-FE-C1・ENT-FE-C4: 実 MySQL 8.4 の空 DB へ V1 から最新まで適用し、機能の開放の4表の CHECK・一意索引と、追記専用の履歴の
 * trigger が、開いた管理者の記録・NF05 の接続の内容の指紋を DB で強制することを確かめる。V203 の時点で開いていた行と設定の値の V204 での
 * 扱いと、V204 の時点の行（指紋の無い NF05・署名・catalog の行）の V211 での扱いは、別の database に途中の版まで適用した後で確かめる。
 * CHECK の違反（3819）は SQLState が HY000 のため {@link MySqlConstraintRejections} で error code と制約名で判定する。H2 の上での同じ
 * 負例と定義の一致は {@code FeatureEnablementSchemaContractTest} が確かめる。
 */
@Tag("mysql")
@Testcontainers
class FeatureEnablementSchemaMySqlTest {

    @Container
    @SuppressWarnings("resource")
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>(MySqlTestImages.image())
            .withDatabaseName("ses_feature_enablement_schema").withUsername("root").withPassword("ses");

    /** SIGNAL SQLSTATE '45000' の error code。 */
    private static final int SIGNAL = 1644;
    private static final int DUPLICATE = 1062;

    static JdbcTemplate jdbc;

    @BeforeAll
    static void migrate() {
        DriverManagerDataSource source = new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(),
                MYSQL.getPassword());
        jdbc = new JdbcTemplate(source);
        Flyway.configure().dataSource(source).locations("classpath:db/migration").load().migrate();
    }

    @Test
    void V211まで適用され4表とtrigger2件だけが残る() {
        for (String version : new String[]{"203", "204", "211"}) {
            assertThat(jdbc.queryForObject("SELECT success FROM flyway_schema_history WHERE version = ?", Integer.class,
                    version)).isEqualTo(1);
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() "
                + "AND table_name LIKE 't\\_feature\\_%'", Integer.class)).isEqualTo(4);
        assertThat(jdbc.queryForList("SELECT trigger_name FROM information_schema.triggers WHERE trigger_schema = DATABASE() "
                + "AND event_object_table LIKE 't\\_feature\\_%' ORDER BY trigger_name", String.class))
                .containsExactly("trg_fe_event_no_delete", "trg_fe_event_no_update");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM m_pii_data_element WHERE data_element_id LIKE 'FEATURE\\_SIGN\\_OFF%'",
                Integer.class)).as("新規導入では catalog の2行を残さない").isZero();
    }

    /**
     * review rb-fe-a1 P3-11: MySQL 8.4 の既定（{@code restrict_fk_on_non_standard_key=ON}）の下で V203 の複合 FK を適用でき、V211 の後は
     * 機能の開放の表に FK が残らない。8.0 の image で流す回帰の確認では変数が無いため、版が 8.4 以上の時だけ変数を確かめる（skip しない）。
     */
    @Test
    void MySQL84の非標準keyへのFKの制限の下で適用され機能の開放の表にFKが残らない() {
        String version = jdbc.queryForObject("SELECT VERSION()", String.class);
        String[] parts = version.split("[.-]");
        int major = Integer.parseInt(parts[0]);
        int minor = Integer.parseInt(parts[1]);
        if (major > 8 || (major == 8 && minor >= 4)) {
            assertThat(jdbc.queryForObject("SELECT @@GLOBAL.restrict_fk_on_non_standard_key", Integer.class))
                    .as("8.4 の既定は ON（%s）", version).isEqualTo(1);
        }
        assertThat(jdbc.queryForList("SELECT constraint_name FROM information_schema.referential_constraints "
                + "WHERE constraint_schema = DATABASE() AND (table_name LIKE 't\\_feature\\_%' "
                + "OR referenced_table_name LIKE 't\\_feature\\_%')", String.class)).isEmpty();
    }

    @Test
    void 開いている行は開いた管理者と時刻が要りNF05以外は再起動待ちにできずNF05は接続の内容の指紋が要る() {
        String tenant = tenant();
        MySqlConstraintRejections.assertRejectedBy(() -> state(tenant, "NF01", "OPEN", null, true),
                MySqlConstraintRejections.CHECK_VIOLATION, "ck_fe_state_open");
        MySqlConstraintRejections.assertRejectedBy(() -> state(tenant, "NF01", "OPEN", 10L, false),
                MySqlConstraintRejections.CHECK_VIOLATION, "ck_fe_state_open");
        MySqlConstraintRejections.assertRejectedBy(() -> state(tenant, "NF02", "OPEN_PENDING_RESTART", 10L, true),
                MySqlConstraintRejections.CHECK_VIOLATION, "ck_fe_state_restart");
        assertThat(state(tenant, "NF01", "OPEN", 10L, true)).isEqualTo(1);
        for (String feature : new String[]{"NF05_INBOUND", "NF05_OUTBOUND"}) {
            for (String opened : new String[]{"OPEN", "OPEN_PENDING_RESTART"}) {
                for (String[] missing : new String[][]{{null, null}, {"a".repeat(64), null},
                        {null, "nf05-integration-hub-inbound-v2"}}) {
                    MySqlConstraintRejections.assertRejectedBy(() -> fingerprintedState(tenant, feature, opened, missing[0],
                            missing[1]), MySqlConstraintRejections.CHECK_VIOLATION, "ck_fe_state_fingerprint");
                }
            }
            assertThat(fingerprintedState(tenant, feature, "OPEN_PENDING_RESTART", "a".repeat(64),
                    "nf05-integration-hub-inbound-v2")).isEqualTo(1);
        }
        MySqlConstraintRejections.assertRejectedBy(() -> state(tenant, "NF01", "OPEN", 20L, true), DUPLICATE, "uk_fe_state");
    }

    @Test
    void 設定の行は変えた管理者1名を持ちkeyはCHECKの値だけ() {
        String tenant = tenant();
        assertThat(setting(tenant, "nf02-customer-portal.visible-since", "2027-04-01T00:00:00+09:00")).isEqualTo(1);
        assertThat(setting(tenant, "nf06.import-admission.source-codes", "S".repeat(4000))).isEqualTo(1);
        MySqlConstraintRejections.assertRejectedBy(() -> setting(tenant, "nf02.other", null),
                MySqlConstraintRejections.CHECK_VIOLATION, "ck_fe_setting_key");
        MySqlConstraintRejections.assertRejectedBy(() -> setting(tenant, "nf02-customer-portal.visible-since", null),
                DUPLICATE, "uk_fe_setting");
    }

    /**
     * ENT-FE-C1: V203 の時点で開いていた行（OPEN・OPEN_PENDING_RESTART）は引き継がず、履歴に {@code AUTO_CLOSED}（{@code SCHEMA_V204}）を
     * 残して tenant の世代を1つ上げる。閉じている行は履歴を足さない。設定の値・版・変えた管理者と時刻は移る。
     */
    @Test
    void V204は開いていた行を履歴へ残して世代を上げ設定の値を移す() {
        String database = "ses_fe_v203_" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.execute("CREATE DATABASE " + database + " CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        DriverManagerDataSource source = new DriverManagerDataSource(MYSQL.getJdbcUrl().replace(
                "/ses_feature_enablement_schema", "/" + database), MYSQL.getUsername(), MYSQL.getPassword());
        JdbcTemplate old = new JdbcTemplate(source);
        Flyway.configure().dataSource(source).locations("classpath:db/migration").target("203").load().migrate();
        old.update("INSERT INTO t_feature_enablement_generation (tenant_id, generation, updated_at) VALUES "
                + "('tenant-a', 7, NOW(6)), ('tenant-b', 3, NOW(6)), ('tenant-c', 5, NOW(6))");
        for (String[] row : new String[][]{{"tenant-a", "NF04", "OPEN"}, {"tenant-a", "NF05_INBOUND", "OPEN_PENDING_RESTART"},
                {"tenant-a", "NF10", "AUTO_CLOSED"}, {"tenant-b", "NF01", "OPEN"}}) {
            old.update("INSERT INTO t_feature_enablement_request (tenant_id, request_type, target_key, status, "
                    + "condition_fingerprint, condition_summary, requested_by, requested_at, expires_at, decided_by, decided_at) "
                    + "VALUES (?, 'OPEN', ?, 'APPROVED', ?, 'ok', 10, NOW(6), NOW(6), 20, NOW(6))", row[0], row[1],
                    "0".repeat(64));
            Long request = old.queryForObject("SELECT MAX(id) FROM t_feature_enablement_request", Long.class);
            boolean closed = "AUTO_CLOSED".equals(row[2]);
            old.update("INSERT INTO t_feature_enablement_state (tenant_id, feature_key, state, version, open_request_id, "
                    + "opened_by, approved_by, opened_at, closed_reason, closed_at, updated_at) VALUES (?, ?, ?, 4, ?, 10, 20, "
                    + "NOW(6), ?, ?, NOW(6))", row[0], row[1], row[2], request, closed ? "PARENT_CLOSED" : null,
                    closed ? java.time.LocalDateTime.now() : null);
        }
        old.update("INSERT INTO t_feature_enablement_request (tenant_id, request_type, target_key, proposed_value, status, "
                + "condition_fingerprint, condition_summary, requested_by, requested_at, expires_at, decided_by, decided_at) "
                + "VALUES ('tenant-a', 'SETTING_CHANGE', 'nf02-customer-portal.visible-since', '2027-04-01T00:00:00+09:00', "
                + "'APPROVED', ?, 'ok', 10, NOW(6), NOW(6), 20, NOW(6))", "0".repeat(64));
        Long settingRequest = old.queryForObject("SELECT MAX(id) FROM t_feature_enablement_request", Long.class);
        old.update("INSERT INTO t_feature_enablement_setting (tenant_id, setting_key, setting_value, version, request_id, "
                + "requested_by, approved_by, approved_at) VALUES ('tenant-a', 'nf02-customer-portal.visible-since', "
                + "'2027-04-01T00:00:00+09:00', 3, ?, 10, 20, '2026-11-20 10:00:00')", settingRequest);
        long requests = old.queryForObject("SELECT COUNT(*) FROM t_feature_enablement_request", Long.class);

        Flyway.configure().dataSource(source).locations("classpath:db/migration").target("204").load().migrate();

        assertThat(old.queryForObject("SELECT COUNT(*) FROM t_feature_enablement_state", Long.class))
                .as("開放状態の行は引き継がない（行の無い開放単位は CLOSED）").isZero();
        assertThat(old.queryForList("SELECT CONCAT_WS('|', tenant_id, subject_type, subject_key, event_type, from_state, "
                + "to_state, reason_code, actor_type, generation) FROM t_feature_enablement_event ORDER BY tenant_id, "
                + "subject_key", String.class)).containsExactly(
                "tenant-a|FEATURE|NF04|AUTO_CLOSED|OPEN|AUTO_CLOSED|SCHEMA_V204|SYSTEM|8",
                "tenant-a|FEATURE|NF05_INBOUND|AUTO_CLOSED|OPEN_PENDING_RESTART|AUTO_CLOSED|SCHEMA_V204|SYSTEM|8",
                "tenant-b|FEATURE|NF01|AUTO_CLOSED|OPEN|AUTO_CLOSED|SCHEMA_V204|SYSTEM|4");
        assertThat(old.queryForObject("SELECT COUNT(*) FROM t_feature_enablement_event WHERE reason IS NOT NULL", Long.class))
                .as("V204 が残す履歴に管理者の理由は無い").isZero();
        assertThat(old.queryForList("SELECT CONCAT_WS('|', tenant_id, generation) FROM t_feature_enablement_generation "
                + "ORDER BY tenant_id", String.class)).containsExactly("tenant-a|8", "tenant-b|4", "tenant-c|5");
        assertThat(old.queryForList("SELECT CONCAT_WS('|', tenant_id, setting_key, setting_value, version, changed_by, "
                + "DATE_FORMAT(changed_at, '%Y-%m-%d %H:%i:%s')) FROM t_feature_enablement_setting", String.class))
                .containsExactly("tenant-a|nf02-customer-portal.visible-since|2027-04-01T00:00:00+09:00|3|20|"
                        + "2026-11-20 10:00:00");
        assertThat(old.queryForObject("SELECT COUNT(*) FROM t_feature_enablement_request", Long.class))
                .as("申請の行は触らない").isEqualTo(requests);
        assertThat(old.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() "
                + "AND table_name LIKE 't\\_feature\\_%'", Integer.class)).as("旧い設定の表を残さない").isEqualTo(9);
        assertThat(old.queryForObject("SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema = DATABASE() "
                + "AND event_object_table LIKE 't\\_feature\\_%'", Integer.class)).isEqualTo(6);
        jdbc.execute("DROP DATABASE " + database);
    }

    /**
     * ENT-FE-C4: V204 の時点の行の V211 での扱い。指紋の無いまま開いている NF05 だけを閉じ（履歴・世代・版）、指紋のある NF05 と
     * 他の機能は変えない。署名・申請の行（追記専用の2表の行を含む）は表ごと消える。catalog の2行は、保全が有効な element と、保全の
     * 記録の書込みが途中の tenant では残す（解除済みの保全と、別の element の保全では残さない）。履歴の行は消えない。
     */
    @Test
    void V211は指紋の無いNF05だけを閉じ署名の行があっても表を消しcatalogは保全中のtenantだけ残す() {
        String database = "ses_fe_v204_" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.execute("CREATE DATABASE " + database + " CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        DriverManagerDataSource source = new DriverManagerDataSource(MYSQL.getJdbcUrl().replace(
                "/ses_feature_enablement_schema", "/" + database), MYSQL.getUsername(), MYSQL.getPassword());
        JdbcTemplate old = new JdbcTemplate(source);
        Flyway.configure().dataSource(source).locations("classpath:db/migration").target("204").load().migrate();
        old.update("INSERT INTO t_feature_enablement_generation (tenant_id, generation, updated_at) VALUES "
                + "('tenant-a', 7, NOW(6)), ('tenant-b', 3, NOW(6)), ('tenant-c', 5, NOW(6))");
        for (String[] row : new String[][]{{"tenant-a", "NF05_INBOUND", "OPEN", null, null},
                {"tenant-a", "NF05_OUTBOUND", "OPEN_PENDING_RESTART", "a", null}, {"tenant-a", "NF10", "OPEN", null, null},
                {"tenant-b", "NF05_INBOUND", "OPEN", null, "v2"}, {"tenant-c", "NF05_OUTBOUND", "OPEN", "a", "v2"},
                {"tenant-d", "NF05_INBOUND", "OPEN", null, null}}) {
            old.update("INSERT INTO t_feature_enablement_state (tenant_id, feature_key, state, version, opened_by, opened_at, "
                    + "config_fingerprint, config_fingerprint_format, unverifiable_since, unverifiable_reason, updated_at) "
                    + "VALUES (?, ?, ?, 4, 10, NOW(6), ?, ?, NOW(6), 'x', NOW(6))", row[0], row[1], row[2],
                    row[3] == null ? null : row[3].repeat(64), row[4]);
        }
        old.update("INSERT INTO t_feature_enablement_event (tenant_id, subject_type, subject_key, event_type, actor_type, "
                + "generation, occurred_at) VALUES ('tenant-a', 'SIGN_OFF', 'NF04_SRE', 'CONFIRMED', 'USER', 7, NOW(6))");
        // 署名・組・member・延長・申請に1行ずつ（追記専用の trigger と FK があっても消える）
        old.update("INSERT INTO t_feature_enablement_request (tenant_id, request_type, target_key, status, "
                + "condition_fingerprint, condition_summary, requested_by, requested_at, expires_at, decided_by, decided_at) "
                + "VALUES ('tenant-a', 'SIGN_OFF_EXTENSION', 'signoff:1', 'APPROVED', ?, 'ok', 30, NOW(6), NOW(6), 40, NOW(6))",
                "0".repeat(64));
        Long request = old.queryForObject("SELECT MAX(id) FROM t_feature_enablement_request", Long.class);
        old.update("INSERT INTO t_feature_sign_off (tenant_id, kind_code, reference, signer_role, signer_name, signed_on, "
                + "expires_on, kind_class, content_sha256, size_bytes, stored_name, status, registered_by, registered_at, "
                + "confirmed_by, confirmed_at) VALUES ('tenant-a', 'NF04_SRE', 'REF-1', 'SRE', '署名者', '2026-11-20', "
                + "'2027-11-20', 'EVIDENCE', ?, 10, 'x.pdf', 'CONFIRMED', 10, NOW(6), 20, NOW(6))", "a".repeat(64));
        Long signOff = old.queryForObject("SELECT MAX(id) FROM t_feature_sign_off", Long.class);
        old.update("INSERT INTO t_feature_sign_off_extension (tenant_id, sign_off_id, request_id, old_expires_on, "
                + "new_expires_on, requested_by, confirmed_by, confirmed_at) VALUES ('tenant-a', ?, ?, '2027-11-20', "
                + "'2028-11-20', 30, 40, NOW(6))", signOff, request);
        old.update("INSERT INTO t_feature_sign_off_bundle (tenant_id, bundle_kind, status, registered_by, registered_at) "
                + "VALUES ('tenant-a', 'B', 'REGISTERED', 10, NOW(6))");
        Long bundle = old.queryForObject("SELECT MAX(id) FROM t_feature_sign_off_bundle", Long.class);
        old.update("INSERT INTO t_feature_sign_off_bundle_member (bundle_id, tenant_id, kind_code, sign_off_id, carried_over) "
                + "VALUES (?, 'tenant-a', 'NF04_SRE', ?, 0)", bundle, signOff);
        // catalog の2行を tenant ごとに置き、保全の状態を変える
        String[] elements = {"FEATURE_SIGN_OFF_SIGNER_NAME", "FEATURE_SIGN_OFF_DOCUMENT"};
        for (String tenant : new String[]{"free", "held", "released", "other", "pending"}) {
            for (String element : elements) {
                old.update("INSERT INTO m_pii_data_element (tenant_id, data_element_id, storage_kind, storage_ref, "
                        + "subject_attribution) VALUES (?, ?, 'DB_COLUMN', 't_feature_sign_off.x', 'NOT_ATTRIBUTABLE')", tenant,
                        element);
            }
        }
        hold(old, "held", elements[1], "ACTIVE");
        hold(old, "released", elements[1], "RELEASED");
        hold(old, "other", "ENGINEER_PHOTO", "ACTIVE");
        old.update("INSERT INTO t_privacy_projection_state (tenant_id, journal_id, engaged_at, pending_command_id, pending_since) "
                + "VALUES ('pending', 'J', NOW(6), 'C', NOW(6)), ('free', 'J', NOW(6), NULL, NULL)");
        long others = old.queryForObject("SELECT COUNT(*) FROM m_pii_data_element WHERE data_element_id NOT LIKE "
                + "'FEATURE\\_SIGN\\_OFF%'", Long.class);

        Flyway.configure().dataSource(source).locations("classpath:db/migration").target("211").load().migrate();

        assertThat(old.queryForList("SELECT CONCAT_WS('|', tenant_id, feature_key, state, version, COALESCE(closed_reason, "
                + "'-'), closed_at IS NOT NULL, unverifiable_since IS NULL) FROM t_feature_enablement_state "
                + "ORDER BY tenant_id, feature_key", String.class)).containsExactly(
                "tenant-a|NF05_INBOUND|AUTO_CLOSED|5|nf05.inbound.configFingerprint.missing|1|1",
                "tenant-a|NF05_OUTBOUND|AUTO_CLOSED|5|nf05.outbound.configFingerprint.missing|1|1",
                "tenant-a|NF10|OPEN|4|-|0|0",
                "tenant-b|NF05_INBOUND|AUTO_CLOSED|5|nf05.inbound.configFingerprint.missing|1|1",
                "tenant-c|NF05_OUTBOUND|OPEN|4|-|0|0",
                "tenant-d|NF05_INBOUND|AUTO_CLOSED|5|nf05.inbound.configFingerprint.missing|1|1");
        assertThat(old.queryForList("SELECT CONCAT_WS('|', tenant_id, subject_key, event_type, COALESCE(from_state, '-'), "
                + "COALESCE(reason_code, '-'), actor_type, generation) FROM t_feature_enablement_event ORDER BY tenant_id, "
                + "subject_key", String.class)).containsExactly(
                "tenant-a|NF04_SRE|CONFIRMED|-|-|USER|7",
                "tenant-a|NF05_INBOUND|AUTO_CLOSED|OPEN|nf05.inbound.configFingerprint.missing|SYSTEM|8",
                "tenant-a|NF05_OUTBOUND|AUTO_CLOSED|OPEN_PENDING_RESTART|nf05.outbound.configFingerprint.missing|SYSTEM|8",
                "tenant-b|NF05_INBOUND|AUTO_CLOSED|OPEN|nf05.inbound.configFingerprint.missing|SYSTEM|4",
                "tenant-d|NF05_INBOUND|AUTO_CLOSED|OPEN|nf05.inbound.configFingerprint.missing|SYSTEM|1");
        assertThat(old.queryForList("SELECT CONCAT_WS('|', tenant_id, generation) FROM t_feature_enablement_generation "
                + "ORDER BY tenant_id", String.class)).containsExactly("tenant-a|8", "tenant-b|4", "tenant-c|5", "tenant-d|1");
        assertThat(old.queryForList("SELECT table_name FROM information_schema.tables WHERE table_schema = DATABASE() "
                + "AND table_name LIKE 't\\_feature\\_%' ORDER BY table_name", String.class)).containsExactly(
                "t_feature_enablement_event", "t_feature_enablement_generation", "t_feature_enablement_setting",
                "t_feature_enablement_state");
        assertThat(old.queryForList("SELECT CONCAT_WS('|', tenant_id, data_element_id) FROM m_pii_data_element WHERE "
                + "data_element_id LIKE 'FEATURE\\_SIGN\\_OFF%' ORDER BY tenant_id, data_element_id", String.class))
                .as("保全中の element と、保全の記録の書込みが途中の tenant だけ残す").containsExactly(
                "held|FEATURE_SIGN_OFF_DOCUMENT", "pending|FEATURE_SIGN_OFF_DOCUMENT", "pending|FEATURE_SIGN_OFF_SIGNER_NAME");
        assertThat(old.queryForObject("SELECT COUNT(*) FROM m_pii_data_element WHERE data_element_id NOT LIKE "
                + "'FEATURE\\_SIGN\\_OFF%'", Long.class)).as("ほかの catalog の行に触れない").isEqualTo(others);
        jdbc.execute("DROP DATABASE " + database);
    }

    private static void hold(JdbcTemplate target, String tenant, String element, String status) {
        target.update("INSERT INTO t_legal_hold (tenant_id, hold_id, target_type, data_element_id, status, reason_code, "
                + "reason_hash, ticket_ref, requested_by, requested_at, journal_revision, journal_event_hash, released_at) "
                + "VALUES (?, ?, 'DATA_ELEMENT', ?, ?, 'R', ?, 'T', 1, NOW(6), 1, ?, ?)", tenant, UUID.randomUUID().toString(),
                element, status, "a".repeat(64), "b".repeat(64),
                "RELEASED".equals(status) ? java.time.LocalDateTime.now() : null);
    }

    @Test
    void 履歴は追記専用で更新と削除がtriggerで拒否される() {
        String tenant = tenant();
        jdbc.update("INSERT INTO t_feature_enablement_event (tenant_id, subject_type, subject_key, event_type, actor_type, "
                + "generation, occurred_at, reason) VALUES (?, 'FEATURE', 'NF01', 'OPENED', 'USER', 1, NOW(6), ?)", tenant,
                "理".repeat(500));
        // ENT-FE-C1b: V204 で足した理由の列も追記専用（書き換えられない）
        MySqlConstraintRejections.assertRejectedBy(() -> jdbc.update("UPDATE t_feature_enablement_event SET reason = 'X' "
                + "WHERE tenant_id = ?", tenant), SIGNAL, "t_feature_enablement_event is append-only");
        MySqlConstraintRejections.assertRejectedBy(() -> jdbc.update("UPDATE t_feature_enablement_event SET reason_code = 'X' "
                + "WHERE tenant_id = ?", tenant), SIGNAL, "t_feature_enablement_event is append-only");
        MySqlConstraintRejections.assertRejectedBy(() -> jdbc.update("DELETE FROM t_feature_enablement_event "
                + "WHERE tenant_id = ?", tenant), SIGNAL, "t_feature_enablement_event is append-only");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_feature_enablement_event WHERE tenant_id = ?", Integer.class,
                tenant)).isEqualTo(1);
    }

    // ---------------------------------------------------------------- helper

    private static String tenant() {
        return "fe-" + UUID.randomUUID();
    }

    private static int state(String tenant, String feature, String value, Long openedBy, boolean openedAt) {
        return jdbc.update("INSERT INTO t_feature_enablement_state (tenant_id, feature_key, state, opened_by, opened_at, "
                + "updated_at) VALUES (?, ?, ?, ?, ?, NOW(6))", tenant, feature, value, openedBy,
                openedAt ? java.time.LocalDateTime.now() : null);
    }

    private static int fingerprintedState(String tenant, String feature, String value, String fingerprint, String format) {
        return jdbc.update("INSERT INTO t_feature_enablement_state (tenant_id, feature_key, state, opened_by, opened_at, "
                + "config_fingerprint, config_fingerprint_format, updated_at) VALUES (?, ?, ?, 10, NOW(6), ?, ?, NOW(6))", tenant,
                feature, value, fingerprint, format);
    }

    private static int setting(String tenant, String key, String value) {
        return jdbc.update("INSERT INTO t_feature_enablement_setting (tenant_id, setting_key, setting_value, changed_by, "
                + "changed_at) VALUES (?, ?, ?, 10, NOW(6))", tenant, key, value);
    }
}
