package com.ses.featureenablement.service;

import com.ses.featureenablement.FeatureEnablementOpening;
import com.ses.config.feature.Feature;
import com.ses.featureenablement.FeatureEnablementH2Fixture;
import com.ses.featureenablement.FeatureEnablementTestConfiguration;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import com.ses.featureenablement.state.FeatureEnablementSnapshotHolder;
import com.ses.service.notification.NotificationOutboxService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;

/**
 * review rb-fe-a1 P2-2: commit の後の通知は、REQUIRES_NEW の新しい transaction で書く（afterCommit の中の REQUIRED は完了済みの
 * transaction に参加し、通知の outbox の即時配信の afterCommit が呼ばれない）。本当に commit する経路を確かめるため、本 class は
 * 試験の transaction を持たず専用の H2 DB を使い、入れた行を {@code @AfterEach} で消す（{@code TestIsolationAuditTest} の allowlist）。
 */
@SpringBootTest(properties = "app.feature-enablement.source=database")
@ActiveProfiles("test")
@Import(FeatureEnablementTestConfiguration.class)
@FeatureEnablementTestConfiguration.AuditLogSpy
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class FeatureEnablementNotificationDeliveryTest {

    private static final String TENANT = FeatureEnablementH2Fixture.TENANT;

    @DynamicPropertySource
    static void isolatedDatabase(DynamicPropertyRegistry registry) {
        String database = "fe_delivery_" + UUID.randomUUID().toString().replace("-", "");
        registry.add("spring.datasource.url", () -> "jdbc:h2:mem:" + database
                + ";DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE;MODE=MySQL");
    }

    @MockitoSpyBean
    private NotificationOutboxService outbox;
    @Autowired
    private FeatureEnablementService service;
    @Autowired
    private FeatureEnablementOpenPreviewService previews;
    @Autowired
    private FeatureEnablementSnapshotHolder holder;
    @Autowired
    private FeatureEnablementCatalog catalog;
    @Autowired
    private FeatureEnablementTestConfiguration.MutableTestClock clock;
    @Autowired
    private JdbcTemplate jdbc;

    private final List<Long> users = new ArrayList<>();
    private FeatureEnablementH2Fixture fixture;

    @BeforeEach
    void setUp() {
        clock.reset();
        fixture = new FeatureEnablementH2Fixture(jdbc, catalog);
    }

    @AfterEach
    void cleanup() {
        jdbc.update("DELETE FROM t_notification_outbox WHERE notification_id IN (SELECT id FROM t_notification "
                + "WHERE type = 'FEATURE_ENABLEMENT')");
        jdbc.update("DELETE FROM t_notification WHERE type = 'FEATURE_ENABLEMENT'");
        jdbc.update("DELETE FROM t_feature_enablement_state WHERE tenant_id = ?", TENANT);
        jdbc.update("DELETE FROM t_feature_enablement_event WHERE tenant_id = ?", TENANT);
        jdbc.update("DELETE FROM t_feature_enablement_generation WHERE tenant_id = ?", TENANT);
        jdbc.update("DELETE FROM t_audit_log WHERE method = 'FEAT_EN'");
        for (Long id : users) {
            jdbc.update("DELETE FROM sys_user WHERE id = ?", id);
        }
        users.clear();
        clock.reset();
        holder.reload();
    }

    @Test
    void commitの後の通知は新しいtransactionで書きoutboxに積み配信はjobに任せる() {
        FeatureEnablementActor opener = admin();
        FeatureEnablementActor other = admin();

        FeatureEnablementOpening.open(previews, service, Feature.NF03, opener);

        for (FeatureEnablementActor admin : List.of(opener, other)) {
            assertThat(count("SELECT COUNT(*) FROM t_notification WHERE type = 'FEATURE_ENABLEMENT' AND recipient_user_id = ?",
                    admin.userId())).as("開いた通知は全ての管理者へ commit される").isEqualTo(1);
            assertThat(count("SELECT COUNT(*) FROM t_notification_outbox WHERE notification_id IN (SELECT id FROM "
                    + "t_notification WHERE type = 'FEATURE_ENABLEMENT' AND recipient_user_id = ?)", admin.userId()))
                    .as("outbox に積まれる").isEqualTo(1);
        }
        // 通知は業務の名前だけを出し、開放単位の key と code を出さない（ENT-FE-C1）
        assertThat(jdbc.queryForObject("SELECT CONCAT(title, '|', message) FROM t_notification WHERE type = "
                + "'FEATURE_ENABLEMENT' AND recipient_user_id = ?", String.class, other.userId()))
                .contains("資格・学習・不足スキルの管理").doesNotContain("NF03").doesNotContain("{0}");
        // 配信は outbox の job（tenant の文脈を持つ）に任せる。通知を書いた thread では配信しない（ENT-AUTH-E4）
        verify(outbox, atLeastOnce()).enqueue(org.mockito.ArgumentMatchers.any());
        verify(outbox, org.mockito.Mockito.never()).dispatchOne(anyLong());
    }

    private FeatureEnablementActor admin() {
        FeatureEnablementActor actor = fixture.admin();
        users.add(actor.userId());
        return actor;
    }

    private long count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Long.class, args);
    }
}
