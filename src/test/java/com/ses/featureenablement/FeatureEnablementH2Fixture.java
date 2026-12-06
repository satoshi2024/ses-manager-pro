package com.ses.featureenablement;

import com.ses.config.feature.Feature;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import com.ses.featureenablement.service.FeatureEnablementActor;
import com.ses.featureenablement.service.FeatureEnablementNotifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 機能の開放の H2 試験の行の用意（試験の transaction の中で入れ、rollback で消える）。
 */
public final class FeatureEnablementH2Fixture {

    public static final String TENANT = "default";
    private static final AtomicLong SEQUENCE = new AtomicLong(System.nanoTime() % 1_000_000L);

    private final JdbcTemplate jdbc;
    private final FeatureEnablementCatalog catalog;

    public FeatureEnablementH2Fixture(JdbcTemplate jdbc, FeatureEnablementCatalog catalog) {
        this.jdbc = jdbc;
        this.catalog = catalog;
    }

    /** 有効な管理者を作る。 */
    public FeatureEnablementActor admin() {
        return user("管理者");
    }

    /** 利用者を作る。 */
    public FeatureEnablementActor user(String role) {
        String username = "fe" + SEQUENCE.incrementAndGet() + UUID.randomUUID().toString().substring(0, 6);
        jdbc.update("INSERT INTO sys_user (tenant_id, username, password, real_name, role, status, failed_count, "
                + "deleted_flag) VALUES (?, ?, 'pw', 'FE試験', ?, 1, 0, 0)", TENANT, username, role);
        Long id = jdbc.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
        return com.ses.featureenablement.service.FeatureEnablementActors.of(id, username);
    }

    /** privacy-admin の group に所属させた有効な管理者を作る（NF07 の行為者）。 */
    public FeatureEnablementActor privacyAdmin() {
        FeatureEnablementActor actor = admin();
        List<Long> groups = jdbc.queryForList("SELECT id FROM m_permission_group WHERE tenant_id = ? AND group_key = "
                + "'privacy-admin' AND enabled = 1 AND deleted_flag = 0", Long.class, TENANT);
        if (groups.isEmpty()) {
            jdbc.update("INSERT INTO m_permission_group (tenant_id, group_key, group_name, enabled, deleted_flag) "
                    + "VALUES (?, 'privacy-admin', 'privacy-admin', 1, 0)", TENANT);
            groups = jdbc.queryForList("SELECT id FROM m_permission_group WHERE tenant_id = ? AND group_key = "
                    + "'privacy-admin'", Long.class, TENANT);
        }
        jdbc.update("INSERT INTO t_user_permission_group (tenant_id, user_id, group_id, assigned_by, deleted_flag) "
                + "VALUES (?, ?, ?, 1, 0)", TENANT, actor.userId(), groups.get(0));
        return actor;
    }

    /**
     * 開放単位を条件の評価を経ずに開く（開放状態の行だけを入れる。継続評価・閉鎖の試験用）。NF05 は、開いている行が接続の内容の指紋を
     * 持つ CHECK（V211）のため、仮の指紋を入れる（{@link #configFingerprint} で書き換える）。
     */
    public void openDirectly(Feature feature, FeatureEnablementActor opener) {
        boolean fingerprint = FeatureEnablementCatalog.hasConfigFingerprint(feature);
        jdbc.update("INSERT INTO t_feature_enablement_state (tenant_id, feature_key, state, version, opened_by, opened_at, "
                        + "open_reason, open_condition_summary, config_fingerprint, config_fingerprint_format, updated_at) "
                        + "VALUES (?, ?, 'OPEN', 1, ?, TIMESTAMP '2026-11-20 10:00:00', 'fixture', 'fixture', ?, ?, "
                        + "TIMESTAMP '2026-11-20 10:00:00')",
                TENANT, feature.name(), opener.userId(), fingerprint ? "0".repeat(64) : null,
                fingerprint ? "fixture" : null);
    }

    /** 開いた時に残した配備の設定の指紋を行に書く（NF05 の継続評価・再起動の試験用）。 */
    public void configFingerprint(Feature feature, com.ses.featureenablement.condition.FeatureConfigFingerprint fingerprint) {
        jdbc.update("UPDATE t_feature_enablement_state SET config_fingerprint = ?, config_fingerprint_format = ? "
                + "WHERE tenant_id = ? AND feature_key = ?", fingerprint.value(), fingerprint.format(), TENANT, feature.name());
    }

    /** 開放状態の行の版（行が無ければ -1。開く・閉じる操作の expectedVersion）。 */
    public int stateVersion(Feature feature) {
        List<Integer> versions = jdbc.queryForList("SELECT version FROM t_feature_enablement_state WHERE tenant_id = ? "
                + "AND feature_key = ?", Integer.class, TENANT, feature.name());
        return versions.isEmpty() ? -1 : versions.get(0);
    }

    /** 設定の行（変えた管理者は id）を直接入れる。 */
    public void settingDirectly(String key, String value, FeatureEnablementActor actor) {
        jdbc.update("INSERT INTO t_feature_enablement_setting (tenant_id, setting_key, setting_value, version, changed_by, "
                + "changed_at) VALUES (?, ?, ?, 0, ?, TIMESTAMP '2026-11-20 10:00:00')", TENANT, key, value, actor.userId());
    }

    /** 開放状態（行が無ければ CLOSED）。 */
    public String state(Feature feature) {
        List<String> states = jdbc.queryForList("SELECT state FROM t_feature_enablement_state WHERE tenant_id = ? "
                + "AND feature_key = ?", String.class, TENANT, feature.name());
        return states.isEmpty() ? "CLOSED" : states.get(0);
    }

    public String closedReason(Feature feature) {
        return jdbc.queryForObject("SELECT closed_reason FROM t_feature_enablement_state WHERE tenant_id = ? "
                + "AND feature_key = ?", String.class, TENANT, feature.name());
    }

    public long countAudit(String applicationCode) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM t_audit_log WHERE application_code = ? AND method = 'FEAT_EN'",
                Long.class, applicationCode);
    }

    public long countEvents(String subjectType, String eventType) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM t_feature_enablement_event WHERE tenant_id = ? "
                + "AND subject_type = ? AND event_type = ?", Long.class, TENANT, subjectType, eventType);
    }

    /**
     * 試験の transaction に登録された、commit の後に送る通知（{@code FeatureEnablementNotifier.AfterCommitDelivery}）。通知は commit の
     * 後に REQUIRES_NEW の新しい transaction で書くため、試験の transaction の中では送らずに登録の内容（事象・宛先・引数）を確かめる
     * （実際の送付と outbox の即時配信は {@code FeatureEnablementNotificationDeliveryTest} が commit する専用 DB で確かめる）。
     */
    public static List<FeatureEnablementNotifier.Notice> notices() {
        List<FeatureEnablementNotifier.Notice> notices = new java.util.ArrayList<>();
        for (TransactionSynchronization synchronization : TransactionSynchronizationManager.getSynchronizations()) {
            if (synchronization instanceof FeatureEnablementNotifier.AfterCommitDelivery delivery) {
                notices.add(delivery.notice());
            }
        }
        return notices;
    }

    /** 利用者へ登録された、事象の通知の件数。 */
    public static long countNotices(Long userId, String eventKey) {
        return notices().stream()
                .filter(notice -> notice.eventKey().equals(eventKey) && notice.recipients().contains(userId))
                .count();
    }

    /**
     * 試験の transaction に登録された afterCommit を呼ぶ（試験の transaction は commit しないため、commit の後の snapshot の読直しを
     * 同じ transaction の中で確かめる）。本機能の部品が登録したものだけを1回ずつ呼ぶ（MyBatis・接続の後始末の登録には
     * 触れない。rollback では afterCommit は呼ばれないため二重にならない）。通知は REQUIRES_NEW で共有の DB に commit するため呼ばず、
     * {@link #notices()} で確かめる。
     */
    public static void runAfterCommit() {
        for (TransactionSynchronization synchronization : TransactionSynchronizationManager.getSynchronizations()) {
            if (synchronization.getClass().getName().startsWith("com.ses.featureenablement.")
                    && !(synchronization instanceof FeatureEnablementNotifier.AfterCommitDelivery)
                    && INVOKED.add(synchronization)) {
                synchronization.afterCommit();
            }
        }
    }

    private static final java.util.Set<TransactionSynchronization> INVOKED =
            java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());
}
