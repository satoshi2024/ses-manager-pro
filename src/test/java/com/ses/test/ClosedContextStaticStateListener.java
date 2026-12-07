package com.ses.test;

import com.baomidou.mybatisplus.core.config.GlobalConfig;
import com.baomidou.mybatisplus.core.toolkit.GlobalConfigUtils;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.test.context.TestContext;
import org.springframework.test.context.support.AbstractTestExecutionListener;
import org.springframework.util.ReflectionUtils;

import javax.sql.DataSource;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Map;

/**
 * 閉じた Spring テストコンテキストを、library の static な登録から外す。
 *
 * <p>本番は 1 つの context が JVM と同じ寿命なので問題にならないが、試験では {@code @DirtiesContext} や context の cache の
 * 追出しで閉じた context が、次の 2 つから参照されて JVM の終わりまで残る（1つ約 40MB。heap dump の参照の経路で確かめた）。
 * fast の suite は 200 を超える context を作るため、実行順（random）によって {@code Java heap space} で落ちた。</p>
 * <ul>
 * <li>Micrometer の {@link Metrics#globalRegistry}: Spring Boot は context の終わりに registry を閉じるが、ここからは外さない。
 *     gauge の関数 → Bean → BeanFactory → context と辿れる。</li>
 * <li>MyBatis-Plus の {@code GlobalConfigUtils.GLOBAL_CONFIG}: SqlSessionFactory → 設定 → mapper の文と interceptor の Bean。
 *     外す API が無い。</li>
 * </ul>
 *
 * <p>MyBatis-Plus 3.5.7（Spring Boot 3.5 の時の版）では {@code PaginationInnerInterceptor.countMsCache}（件数の SQL の文の cache）も static で、
 * 最初に使った context の設定ごと持ち続けたので、ここで外していた。3.5.19 では interceptor の instance の field になり、
 * interceptor の Bean と一緒に context ごと解放されるので外す物が無い（ENT-BOOT42）。static に戻ると
 * {@link #countStatementCacheIsStatic()} が真になり、{@code ClosedContextStaticStateListenerTest} が落ちる。</p>
 *
 * <p>閉じたものだけを外す（registry が閉じている・接続 pool が閉じている）。cache に残る使用中の context には触れない。
 * {@code META-INF/spring.factories} で既定の listener として登録している。</p>
 */
public class ClosedContextStaticStateListener extends AbstractTestExecutionListener {

    /** after 系は order の逆順。{@code @DirtiesContext}（3000）と {@link ContainerBoundContextCloseListener} が閉じた後に動く。 */
    public static final int ORDER = ContainerBoundContextCloseListener.ORDER - 1;

    @Override
    public int getOrder() {
        return ORDER;
    }

    @Override
    public void afterTestClass(TestContext testContext) {
        removeClosedMeterRegistries();
        removeClosedGlobalConfigs(globalConfigs());
    }

    static void removeClosedMeterRegistries() {
        for (MeterRegistry registry : List.copyOf(Metrics.globalRegistry.getRegistries())) {
            if (registry.isClosed()) {
                Metrics.removeRegistry(registry);
            }
        }
    }

    static void removeClosedGlobalConfigs(Map<String, GlobalConfig> configs) {
        configs.values().removeIf(config -> config.getSqlSessionFactory() != null
                && isClosed(config.getSqlSessionFactory().getConfiguration()));
    }

    private static boolean isClosed(Configuration configuration) {
        Environment environment = configuration.getEnvironment();
        DataSource dataSource = environment == null ? null : environment.getDataSource();
        while (dataSource instanceof DelegatingDataSource delegating) {
            dataSource = delegating.getTargetDataSource();
        }
        return dataSource instanceof HikariDataSource hikari && hikari.isClosed();
    }

    static Map<String, GlobalConfig> globalConfigs() {
        return staticMap(GlobalConfigUtils.class, "GLOBAL_CONFIG");
    }

    /** 件数の文の cache が static か。field が無くなった時も、版の変化を見直すために落とす。 */
    static boolean countStatementCacheIsStatic() {
        return Modifier.isStatic(field(PaginationInnerInterceptor.class, "countMsCache").getModifiers());
    }

    @SuppressWarnings("unchecked")
    private static <V> Map<String, V> staticMap(Class<?> type, String name) {
        Field field = field(type, name);
        if (!Modifier.isStatic(field.getModifiers())) {
            throw new IllegalStateException(type.getSimpleName() + "." + name + " が static でない。MyBatis-Plus の版を変えた時はこの listener を見直す");
        }
        ReflectionUtils.makeAccessible(field);
        return (Map<String, V>) ReflectionUtils.getField(field, null);
    }

    private static Field field(Class<?> type, String name) {
        Field field = ReflectionUtils.findField(type, name);
        if (field == null) {
            throw new IllegalStateException(type.getSimpleName() + "." + name + " が無い。MyBatis-Plus の版を変えた時はこの listener を見直す");
        }
        return field;
    }
}
