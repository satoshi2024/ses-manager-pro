package com.ses.service.ai;

import com.ses.common.exception.BusinessException;
import com.ses.entity.AiArtifactVersion;
import com.ses.entity.AiFeedback;
import com.ses.entity.AiOutcome;
import com.ses.entity.AiRecommendationItem;
import com.ses.entity.AiRecommendationRun;
import com.ses.mapper.AiArtifactVersionMapper;
import com.ses.mapper.AiFeedbackMapper;
import com.ses.mapper.AiOutcomeMapper;
import com.ses.mapper.AiRecommendationItemMapper;
import com.ses.mapper.AiRecommendationRunMapper;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@ActiveProfiles("test")
class AiFeedbackLearningSchemaTest {

    @BeforeEach
    void bindTenant() {
        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId("default");
    }

    @AfterEach
    void clearTenant() {
        com.ses.service.accounting.AccountingTenantContextHolder.clear();
    }

    private static final String HASH =
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    @Autowired
    private DataSource dataSource;
    @Autowired
    private AiArtifactVersionMapper versionMapper;
    @Autowired
    private AiArtifactVersionService versionService;
    @Autowired
    private AiRecommendationRunMapper runMapper;
    @Autowired
    private AiRecommendationItemMapper itemMapper;
    @Autowired
    private AiFeedbackMapper feedbackMapper;
    @Autowired
    private AiOutcomeMapper outcomeMapper;
    @Autowired
    private AiRecommendationRetentionService retentionService;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @AfterEach
    void cleanupFixtures() {
        jdbcTemplate.update("DELETE FROM t_ai_outcome WHERE item_id IN "
                + "(SELECT id FROM t_ai_recommendation_item WHERE run_id IN "
                + "(SELECT id FROM t_ai_recommendation_run WHERE trace_id LIKE 'nf10-%'))");
        jdbcTemplate.update("DELETE FROM t_ai_feedback WHERE item_id IN "
                + "(SELECT id FROM t_ai_recommendation_item WHERE run_id IN "
                + "(SELECT id FROM t_ai_recommendation_run WHERE trace_id LIKE 'nf10-%'))");
        jdbcTemplate.update("DELETE FROM t_ai_recommendation_item WHERE run_id IN "
                + "(SELECT id FROM t_ai_recommendation_run WHERE trace_id LIKE 'nf10-%')");
        jdbcTemplate.update("DELETE FROM t_ai_recommendation_run WHERE trace_id LIKE 'nf10-%'");
        jdbcTemplate.update("DELETE FROM m_ai_artifact_version WHERE use_case LIKE 'T110%'");
    }

    @Test
    void aiRunRecommendationFeedbackOutcomeがtenant境界を持ちrawPrompt列は持たない() throws Exception {
        try (Connection connection = dataSource.getConnection()) {
            DatabaseMetaData meta = connection.getMetaData();
            for (String table : List.of(
                    "M_AI_ARTIFACT_VERSION", "T_AI_RECOMMENDATION_RUN",
                    "T_AI_RECOMMENDATION_ITEM", "T_AI_FEEDBACK",
                    "T_AI_OUTCOME", "T_AI_EVALUATION")) {
                List<String> columns = columnNames(meta, table);
                boolean tenantExpected = !"M_AI_ARTIFACT_VERSION".equalsIgnoreCase(table)
                        && !"T_AI_EVALUATION".equalsIgnoreCase(table);
                assertEquals(tenantExpected,
                        columns.stream().anyMatch(c -> "TENANT_ID".equalsIgnoreCase(c)),
                        table + " のtenant境界が不正です");
                assertTrue(columns.stream().noneMatch(c ->
                                c.equalsIgnoreCase("RAW_PROMPT")
                                        || c.equalsIgnoreCase("REQUEST_PARAMS")
                                        || c.equalsIgnoreCase("PROMPT")),
                        table + " に raw prompt 列がある: " + columns);
            }
        }
    }

    @Test
    void 同一useCaseのACTIVEは2件作れない() {
        String useCase = uniqueUseCase();
        versionMapper.insert(shadow(useCase, "ACTIVE"));
        AiArtifactVersion second = shadow(useCase, "ACTIVE");
        assertThrows(DataIntegrityViolationException.class, () -> versionMapper.insert(second));
    }

    @Test
    @Tag("mysql")
    void 同時昇格は片方だけ成功しACTIVEは1つ() throws Exception {
        String useCase = uniqueUseCase();
        AiArtifactVersion baseline = shadow(useCase, "ACTIVE");
        versionMapper.insert(baseline);
        AiArtifactVersion first = shadow(useCase, "SHADOW");
        AiArtifactVersion second = shadow(useCase, "SHADOW");
        versionMapper.insert(first);
        versionMapper.insert(second);

        // 2 つの昇格を、どちらも旧 ACTIVE を読んだ後に、その行の CAS で競わせる。片方が読む前に他方が commit まで終えると、順に 2 回
        // 昇格したことになり、どちらも成功する（CI の mysql shard 1、seed 180635985267 で起きた）。そこで別の接続が旧 ACTIVE の行を
        // FOR UPDATE で押さえ、2 つの昇格がその行の更新で待っているのを見てから放す（読むだけの SELECT は、押さえた行でも待たない）
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger success = new AtomicInteger();
        AtomicInteger conflict = new AtomicInteger();
        try (Connection holder = dataSource.getConnection()) {
            assertEquals("H2", holder.getMetaData().getDatabaseProductName(),
                    "待ちは H2 の INFORMATION_SCHEMA.SESSIONS.BLOCKER_ID で見る");
            holder.setAutoCommit(false);
            List<Future<?>> futures = new ArrayList<>();
            try {
                long holderSession;
                try (PreparedStatement lock = holder.prepareStatement(
                        "SELECT status_version FROM m_ai_artifact_version WHERE id = ? FOR UPDATE");
                     PreparedStatement session = holder.prepareStatement("SELECT SESSION_ID()")) {
                    lock.setLong(1, baseline.getId());
                    try (ResultSet rs = lock.executeQuery()) {
                        assertTrue(rs.next(), "旧 ACTIVE の行を押さえられない");
                    }
                    try (ResultSet rs = session.executeQuery()) {
                        assertTrue(rs.next());
                        holderSession = rs.getLong(1);
                    }
                }
                for (Long id : List.of(first.getId(), second.getId())) {
                    futures.add(pool.submit(() -> {
                        ready.countDown();
                        go.await();
                        try {
                            versionService.promoteToActive(id);
                            success.incrementAndGet();
                        } catch (BusinessException ex) {
                            assertEquals(409, ex.getCode());
                            conflict.incrementAndGet();
                        }
                        return null;
                    }));
                }
                assertTrue(ready.await(5, TimeUnit.SECONDS));
                go.countDown();
                awaitBlockedBy(holder, holderSession, 2, futures);
            } finally {
                // 押さえた行は変えていない。放すと、待っていた片方が CAS に勝ち、もう片方は変わった status_version で 0 件になる
                holder.rollback();
                holder.setAutoCommit(true);
            }
            for (Future<?> future : futures) {
                future.get(10, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(1, success.get(), "成功は1件");
        assertEquals(1, conflict.get(), "競合失敗は1件");
        Long activeCount = versionMapper.selectCount(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<AiArtifactVersion>()
                        .eq(AiArtifactVersion::getUseCase, useCase)
                        .eq(AiArtifactVersion::getStatus, "ACTIVE"));
        assertEquals(1L, activeCount);
    }

    @Test
    void traceからitem_feedback_outcomeへ貫通する() {
        AiArtifactVersion version = versionMapper.selectOne(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<AiArtifactVersion>()
                        .eq(AiArtifactVersion::getUseCase, "MATCHING")
                        .eq(AiArtifactVersion::getStatus, "ACTIVE")
                        .last("LIMIT 1"));
        assertNotNull(version);

        String traceId = ("nf10-" + UUID.randomUUID()).substring(0, 36);
        AiRecommendationRun run = new AiRecommendationRun();
        run.setTenantId("default");
        run.setTraceId(traceId);
        run.setUseCase("MATCHING");
        run.setArtifactVersionId(version.getId());
        run.setInputHash(HASH);
        run.setRedactedSummaryJson("{\"skills\":[\"Java\"]}");
        run.setCostJpy(0);
        run.setStatus("SUCCEEDED");
        run.setStatusVersion(0);
        runMapper.insert(run);

        AiRecommendationItem item = new AiRecommendationItem();
        item.setTenantId("default");
        item.setRunId(run.getId());
        item.setRankNo(1);
        item.setTargetType("ENGINEER");
        item.setTargetId(1L);
        item.setSelectedFlag(1);
        itemMapper.insert(item);

        AiFeedback feedback = new AiFeedback();
        feedback.setTenantId("default");
        feedback.setItemId(item.getId());
        feedback.setDecision("ACCEPT");
        feedback.setReasonCode("SKILL_MISMATCH");
        feedbackMapper.insert(feedback);

        AiOutcome outcome = new AiOutcome();
        outcome.setTenantId("default");
        outcome.setItemId(item.getId());
        outcome.setOutcomeType("WIN");
        outcome.setSourceType("PROPOSAL");
        outcome.setSourceId(99L);
        outcome.setOccurredAt(LocalDateTime.now());
        outcomeMapper.insert(outcome);

        AiRecommendationRun loaded = runMapper.selectOne(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<AiRecommendationRun>()
                        .eq(AiRecommendationRun::getTraceId, traceId));
        assertEquals(version.getId(), loaded.getArtifactVersionId());
        assertEquals(item.getId(), itemMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<AiRecommendationItem>()
                        .eq(AiRecommendationItem::getRunId, loaded.getId())).get(0).getId());
        assertEquals("ACCEPT", feedbackMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<AiFeedback>()
                        .eq(AiFeedback::getItemId, item.getId())).get(0).getDecision());
        assertEquals("WIN", outcomeMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<AiOutcome>()
                        .eq(AiOutcome::getItemId, item.getId())).get(0).getOutcomeType());
    }

    @Test
    void outcomeの同一冪等キーは拒否する() {
        AiArtifactVersion version = versionMapper.selectOne(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<AiArtifactVersion>()
                        .eq(AiArtifactVersion::getUseCase, "MATCHING")
                        .eq(AiArtifactVersion::getStatus, "ACTIVE")
                        .last("LIMIT 1"));
        AiRecommendationRun run = new AiRecommendationRun();
        run.setTenantId("default");
        run.setTraceId(("nf10-" + UUID.randomUUID()).substring(0, 36));
        run.setUseCase("MATCHING");
        run.setArtifactVersionId(version.getId());
        run.setInputHash(HASH);
        run.setStatus("SUCCEEDED");
        run.setStatusVersion(0);
        runMapper.insert(run);
        AiRecommendationItem item = new AiRecommendationItem();
        item.setTenantId("default");
        item.setRunId(run.getId());
        item.setRankNo(1);
        item.setTargetType("ENGINEER");
        item.setTargetId(2L);
        itemMapper.insert(item);

        AiOutcome first = new AiOutcome();
        first.setTenantId("default");
        first.setItemId(item.getId());
        first.setOutcomeType("WIN");
        first.setSourceType("PROPOSAL");
        first.setSourceId(7L);
        first.setOccurredAt(LocalDateTime.now());
        outcomeMapper.insert(first);

        AiOutcome duplicate = new AiOutcome();
        duplicate.setTenantId("default");
        duplicate.setItemId(item.getId());
        duplicate.setOutcomeType("WIN");
        duplicate.setSourceType("PROPOSAL");
        duplicate.setSourceId(7L);
        duplicate.setOccurredAt(LocalDateTime.now());
        assertThrows(DataIntegrityViolationException.class, () -> outcomeMapper.insert(duplicate));
    }

    @Test
    void 保存期限超過のredactedSummaryはpurgeされrunは残る() {
        AiArtifactVersion version = versionMapper.selectOne(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<AiArtifactVersion>()
                        .eq(AiArtifactVersion::getUseCase, "CHAT")
                        .eq(AiArtifactVersion::getStatus, "ACTIVE")
                        .last("LIMIT 1"));
        AiRecommendationRun run = new AiRecommendationRun();
        run.setTenantId("default");
        run.setTraceId(("nf10-" + UUID.randomUUID()).substring(0, 36));
        run.setUseCase("CHAT");
        run.setArtifactVersionId(version.getId());
        run.setInputHash(HASH);
        run.setRedactedSummaryJson("{\"ok\":true}");
        run.setStatus("SUCCEEDED");
        run.setStatusVersion(0);
        runMapper.insert(run);
        LocalDateTime ancient = LocalDateTime.now().minusDays(800);
        try (Connection connection = dataSource.getConnection();
             PreparedStatement ps = connection.prepareStatement(
                     "UPDATE t_ai_recommendation_run SET created_at = ? WHERE id = ?")) {
            ps.setObject(1, ancient);
            ps.setLong(2, run.getId());
            assertEquals(1, ps.executeUpdate());
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }

        int purged = retentionService.purgeExpiredRedactedSummaries(LocalDateTime.now());
        assertTrue(purged >= 1);
        AiRecommendationRun loaded = runMapper.selectById(run.getId());
        assertNotNull(loaded);
        assertNull(loaded.getRedactedSummaryJson());
    }

    /**
     * holder の session が押さえた行を、count 個の session が待つまで待つ。H2 の既定の lock の待ち時間（約 2 秒）より短い 1.5 秒で
     * 諦める（先に待ち始めた昇格が、待ちの上限で落ちる前に放せるように）。待つ前に終わった昇格があれば、その結果を出して止める。
     */
    private static void awaitBlockedBy(Connection holder, long holderSession, int count, List<Future<?>> futures)
            throws Exception {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1500);
        int blocked = 0;
        try (PreparedStatement waiting = holder.prepareStatement(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID = ?")) {
            waiting.setLong(1, holderSession);
            while (System.nanoTime() < deadline) {
                for (Future<?> future : futures) {
                    if (future.isDone()) {
                        future.get();
                        throw new AssertionError("昇格が、旧 ACTIVE の行の更新で待たずに終わった");
                    }
                }
                try (ResultSet rs = waiting.executeQuery()) {
                    rs.next();
                    blocked = rs.getInt(1);
                }
                if (blocked == count) {
                    return;
                }
                Thread.sleep(5);
            }
        }
        throw new AssertionError("旧 ACTIVE の行の更新で待つ昇格が " + count + " つにならない（" + blocked + " つ）");
    }

    private static String uniqueUseCase() {
        return "T110" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    }

    private static AiArtifactVersion shadow(String useCase, String status) {
        AiArtifactVersion version = new AiArtifactVersion();
        version.setUseCase(useCase);
        version.setProvider("mock");
        version.setModelName("fixture");
        version.setPromptVersion("t110");
        version.setRuleVersion("mock");
        version.setConfigHash(HASH);
        version.setStatus(status);
        version.setStatusVersion(0);
        return version;
    }

    private static List<String> columnNames(DatabaseMetaData meta, String table) throws Exception {
        List<String> columns = new ArrayList<>();
        try (ResultSet rs = meta.getColumns(null, null, table, null)) {
            while (rs.next()) {
                columns.add(rs.getString("COLUMN_NAME"));
            }
        }
        if (columns.isEmpty()) {
            try (ResultSet rs = meta.getColumns(null, null, table.toLowerCase(), null)) {
                while (rs.next()) {
                    columns.add(rs.getString("COLUMN_NAME"));
                }
            }
        }
        assertTrue(!columns.isEmpty(), table + " の列が取れない");
        return columns;
    }
}
