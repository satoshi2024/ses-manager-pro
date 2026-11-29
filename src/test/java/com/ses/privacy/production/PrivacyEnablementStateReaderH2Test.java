package com.ses.privacy.production;

import com.ses.config.feature.Feature;
import com.ses.featureenablement.FeatureEnablementH2Fixture;
import com.ses.featureenablement.FeatureEnablementTestConfiguration;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import com.ses.featureenablement.config.FeatureEnablementProperties;
import com.ses.featureenablement.service.FeatureEnablementActor;
import com.ses.featureenablement.state.FeatureEnablementTenant;
import com.ses.mapper.FeatureEnablementGenerationMapper;
import com.ses.mapper.FeatureEnablementStateMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * FE-C05（feature-enablement-console design §14。J-17）: 管理者の継続性 guard が、NF07 の開放状態と未決の申請を DB から読む。閉じていて
 * 未決の申請も無ければ privacy-admin の人数を判定せず（{@code INACTIVE}）、開いている・未決の申請があれば判定し（{@code ACTIVE}）、
 * 表を読めなければ guard は全て拒否する（{@code UNREADABLE}）。NF07 を DB で管理していなければ従来どおり判定する。
 */
@SpringBootTest(properties = "app.feature-enablement.source=database")
@ActiveProfiles("test")
@Import(FeatureEnablementTestConfiguration.class)
@Transactional
class PrivacyEnablementStateReaderH2Test {

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private FeatureEnablementCatalog catalog;
    @Autowired
    private FeatureEnablementProperties properties;
    @Autowired
    private FeatureEnablementStateMapper stateMapper;
    @Autowired
    private FeatureEnablementGenerationMapper generationMapper;
    @Autowired
    private org.springframework.transaction.PlatformTransactionManager transactionManager;

    private FeatureEnablementH2Fixture fixture;
    private PrivacyEnablementStateReader reader;

    @BeforeEach
    void setUp() {
        fixture = new FeatureEnablementH2Fixture(jdbc, catalog);
        reader = reader(properties, stateMapper, generationMapper);
    }

    @Test
    void NF07が閉じていればINACTIVEで開いていればACTIVE() {
        assertThat(reader.read()).isEqualTo(PrivacyEnablementStateReader.Result.INACTIVE);

        fixture.openDirectly(Feature.NF04, fixture.admin());
        assertThat(reader.read()).as("NF07 以外の開放は数えない").isEqualTo(PrivacyEnablementStateReader.Result.INACTIVE);

        fixture.openDirectly(Feature.NF07_DSAR, fixture.admin());
        assertThat(reader.read()).isEqualTo(PrivacyEnablementStateReader.Result.ACTIVE);
    }

    @Test
    void 申請の行があってもNF07が閉じていればINACTIVEで開いている時だけACTIVE() {
        FeatureEnablementActor requester = fixture.admin();
        jdbc.update("INSERT INTO t_feature_enablement_request (tenant_id, request_type, target_key, status, "
                        + "condition_fingerprint, condition_summary, requested_by, requested_at, expires_at, version) VALUES "
                        + "(?, 'OPEN', 'NF07_RETENTION', 'PENDING', ?, 'fixture', ?, TIMESTAMP '2026-11-23 09:00:00', "
                        + "TIMESTAMP '2026-11-30 09:00:00', 0)", FeatureEnablementH2Fixture.TENANT, "e".repeat(64),
                requester.userId());

        // 開く操作は申請を経ない（ENT-FE-C1）。旧い版で残った申請の行は、管理者の人数の判定に数えない
        assertThat(reader.read()).isEqualTo(PrivacyEnablementStateReader.Result.INACTIVE);
        fixture.openDirectly(Feature.NF07_RETENTION, requester);
        assertThat(reader.read()).isEqualTo(PrivacyEnablementStateReader.Result.ACTIVE);
        jdbc.update("UPDATE t_feature_enablement_state SET state = 'AUTO_CLOSED', closed_reason = 'EVALUATION_UNVERIFIABLE', "
                + "closed_at = TIMESTAMP '2026-11-23 10:00:00' WHERE tenant_id = ? AND feature_key = 'NF07_RETENTION'",
                FeatureEnablementH2Fixture.TENANT);
        assertThat(reader.read()).as("自動で閉じた後は数えない").isEqualTo(PrivacyEnablementStateReader.Result.INACTIVE);
    }

    @Test
    void 表を読めなければUNREADABLEでpropertyの源ならNOT_DATABASE_MANAGED() {
        FeatureEnablementStateMapper broken = mock(FeatureEnablementStateMapper.class);
        when(broken.selectByTenant(any())).thenThrow(new IllegalStateException("io"));
        assertThat(reader(properties, broken, generationMapper).read())
                .isEqualTo(PrivacyEnablementStateReader.Result.UNREADABLE);

        FeatureEnablementProperties propertyManaged = new FeatureEnablementProperties();
        assertThat(reader(propertyManaged, stateMapper, generationMapper).read())
                .isEqualTo(PrivacyEnablementStateReader.Result.NOT_DATABASE_MANAGED);
    }

    /** ENT-FE-C3（C1 の P3-5）: transaction の中では、開放状態を読む前に、開く操作と同じ世代の行を lock する（値は変えない）。 */
    @Test
    void transactionの中では開放状態を読む前に世代の行をlockし行が無ければ作り値は変えない() {
        FeatureEnablementGenerationMapper generations = mock(FeatureEnablementGenerationMapper.class);
        FeatureEnablementStateMapper states = mock(FeatureEnablementStateMapper.class);
        reader(properties, states, generations).read();
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(generations, states);
        order.verify(generations).lockRow(org.mockito.ArgumentMatchers.eq(FeatureEnablementH2Fixture.TENANT), any());
        order.verify(states).selectByTenant(FeatureEnablementH2Fixture.TENANT);

        jdbc.update("DELETE FROM t_feature_enablement_generation WHERE tenant_id = ?", FeatureEnablementH2Fixture.TENANT);
        assertThat(reader.read()).isEqualTo(PrivacyEnablementStateReader.Result.INACTIVE);
        assertThat(generationMapper.selectGeneration(FeatureEnablementH2Fixture.TENANT)).isZero();
        jdbc.update("UPDATE t_feature_enablement_generation SET generation = 7 WHERE tenant_id = ?",
                FeatureEnablementH2Fixture.TENANT);
        reader.read();
        assertThat(generationMapper.selectGeneration(FeatureEnablementH2Fixture.TENANT)).isEqualTo(7L);
    }

    /** lock を取れなければ判定できないもの（guard は全て拒否する）とし、transaction の外では lock せずに読む。 */
    @Test
    void lockを取れなければUNREADABLEでtransactionの外ではlockしない() {
        FeatureEnablementGenerationMapper broken = mock(FeatureEnablementGenerationMapper.class);
        when(broken.lockRow(any(), any())).thenThrow(new org.springframework.dao.CannotAcquireLockException("timeout"));
        // 呼出側は理由なしの 409 にするので、log に固定の code と例外の種類だけを残す（例外の文は出さない。ENT-FE-C3b の P3-1）
        ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(
                PrivacyEnablementStateReader.class);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender =
                new ch.qos.logback.core.read.ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            assertThat(reader(properties, stateMapper, broken).read()).isEqualTo(PrivacyEnablementStateReader.Result.UNREADABLE);
        } finally {
            logger.detachAppender(appender);
        }
        assertThat(appender.list).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(ch.qos.logback.classic.Level.WARN);
            assertThat(event.getFormattedMessage()).contains("errorCode=" + PrivacyEnablementStateReader.LOG_CODE_UNREADABLE)
                    .contains("exceptionClass=CannotAcquireLockException").doesNotContain("timeout");
        });

        org.springframework.transaction.support.TransactionTemplate suspended =
                new org.springframework.transaction.support.TransactionTemplate(transactionManager);
        suspended.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
        FeatureEnablementGenerationMapper generations = mock(FeatureEnablementGenerationMapper.class);
        FeatureEnablementStateMapper states = mock(FeatureEnablementStateMapper.class);
        suspended.executeWithoutResult(status -> assertThat(reader(properties, states, generations).read())
                .isEqualTo(PrivacyEnablementStateReader.Result.INACTIVE));
        org.mockito.Mockito.verifyNoInteractions(generations);
    }

    private static PrivacyEnablementStateReader reader(FeatureEnablementProperties properties,
                                                       FeatureEnablementStateMapper states,
                                                       FeatureEnablementGenerationMapper generations) {
        return new PrivacyEnablementStateReader(properties, states, generations,
                FeatureEnablementTenant.fixed(FeatureEnablementH2Fixture.TENANT), java.time.Clock.systemUTC());
    }
}
