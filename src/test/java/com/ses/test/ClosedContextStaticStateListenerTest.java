package com.ses.test;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.config.GlobalConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.mapping.SqlCommandType;
import org.apache.ibatis.builder.StaticSqlSource;
import org.apache.ibatis.session.defaults.DefaultSqlSessionFactory;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.support.SpringFactoriesLoader;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.test.context.TestExecutionListener;

import javax.sql.DataSource;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** 閉じたものだけを外し、使用中のものを残すこと。既定の listener として登録されていること。 */
class ClosedContextStaticStateListenerTest {

    @Test
    void 閉じたmeterRegistryだけをMicrometerの全体の登録から外す() {
        SimpleMeterRegistry open = new SimpleMeterRegistry();
        SimpleMeterRegistry closed = new SimpleMeterRegistry();
        try {
            Metrics.addRegistry(open);
            Metrics.addRegistry(closed);
            closed.close();

            ClosedContextStaticStateListener.removeClosedMeterRegistries();

            assertThat(Metrics.globalRegistry.getRegistries()).contains(open).doesNotContain(closed);
        } finally {
            Metrics.removeRegistry(open);
            Metrics.removeRegistry(closed);
            open.close();
        }
    }

    @Test
    void 接続poolが閉じたMyBatisPlusの設定だけを外し包まれたpoolも見分ける() {
        Map<String, GlobalConfig> configs = new HashMap<>();
        try (HikariDataSource open = new HikariDataSource()) {
            HikariDataSource closed = new HikariDataSource();
            closed.close();
            configs.put("open", config(open));
            configs.put("openWrapped", config(new DelegatingDataSource(open)));
            configs.put("closed", config(closed));
            configs.put("closedWrapped", config(new DelegatingDataSource(new DelegatingDataSource(closed))));
            configs.put("noFactory", new GlobalConfig());

            ClosedContextStaticStateListener.removeClosedGlobalConfigs(configs);
        }
        assertThat(configs).containsOnlyKeys("open", "openWrapped", "noFactory");
    }

    @Test
    void 接続poolが閉じた設定の件数の文だけを外す() {
        Map<String, MappedStatement> statements = new HashMap<>();
        try (HikariDataSource open = new HikariDataSource()) {
            HikariDataSource closed = new HikariDataSource();
            closed.close();
            statements.put("open", statement(open));
            statements.put("closed", statement(new DelegatingDataSource(closed)));

            ClosedContextStaticStateListener.removeClosedCountStatements(statements);
        }
        assertThat(statements).containsOnlyKeys("open");
    }

    @Test
    void MyBatisPlusの登録の場所が今の版でも読める() {
        assertThat(ClosedContextStaticStateListener.globalConfigs()).isNotNull();
        assertThat(ClosedContextStaticStateListener.countStatements()).isNotNull();
    }

    @Test
    void 既定のlistenerとして登録されDirtiesContextの後に動く() {
        // 任意の依存が無くて作れない既定の listener は、Spring の TestContext と同じく飛ばす
        assertThat(SpringFactoriesLoader.forDefaultResourceLocation()
                .load(TestExecutionListener.class, (type, name, failure) -> { }))
                .hasAtLeastOneElementOfType(ClosedContextStaticStateListener.class);
        // after 系は order の逆順: 小さい方が後
        assertThat(new ClosedContextStaticStateListener().getOrder()).isLessThan(ContainerBoundContextCloseListener.ORDER);
    }

    private static MybatisConfiguration configuration(DataSource dataSource) {
        return new MybatisConfiguration(new Environment("test", new JdbcTransactionFactory(), dataSource));
    }

    private static MappedStatement statement(DataSource dataSource) {
        MybatisConfiguration configuration = configuration(dataSource);
        return new MappedStatement.Builder(configuration, "test.select_COUNT",
                new StaticSqlSource(configuration, "SELECT 1"), SqlCommandType.SELECT).build();
    }

    private static GlobalConfig config(DataSource dataSource) {
        GlobalConfig config = new GlobalConfig();
        config.setSqlSessionFactory(new DefaultSqlSessionFactory(configuration(dataSource)));
        return config;
    }
}
