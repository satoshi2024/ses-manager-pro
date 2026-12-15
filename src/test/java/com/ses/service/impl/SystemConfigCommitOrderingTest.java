package com.ses.service.impl;

import com.ses.entity.SystemConfig;
import com.ses.mapper.SystemConfigMapper;
import com.ses.service.SystemConfigService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.Ordered;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 二つのcommit後callbackが逆順に実行されても最新設定を再読込することを検証する。 */
@SpringBootTest
@ActiveProfiles("test")
class SystemConfigCommitOrderingTest {

    @Autowired
    private SystemConfigService systemConfigService;

    @Autowired
    private SystemConfigMapper systemConfigMapper;

    @Autowired
    private PlatformTransactionManager transactionManager;

    /**
     * 基線既存の陳腐化（PR #663 本次起因ではない）: 旧キー {@code company_name} は #230 で未知キーとして
     * 書込みが拒否されるようになったため、現行の {@code company.name}（SCHEMAS の文字列キー、V9 seed）を使う。
     * 共有DBの設定を変えるので、実行前の行を控えてそのまま戻す（順序に依らない）。
     */
    private static final String KEY = "company.name";

    private SystemConfig original;

    @BeforeEach
    void captureFixture() {
        original = systemConfigMapper.selectById(KEY);
    }

    @AfterEach
    void restoreFixture() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> systemConfigService.put(KEY,
                original != null ? original.getConfigValue() : "SES Manager Pro",
                original != null ? original.getDescription() : "会社名（請求書用）"));
    }

    private boolean await(CountDownLatch latch) {
        try {
            return latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("テストスレッドが中断された", e);
        }
    }

    @Test
    void 二つのcommit後callbackが逆順でも最新DB値をcacheへ再読込する() throws Exception {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.executeWithoutResult(status -> systemConfigService.put(KEY, "Old", "会社名"));
        assertEquals("Old", systemConfigMapper.selectById(KEY).getConfigValue());
        assertEquals("Old", systemConfigService.getString(KEY, ""));

        CountDownLatch transactionAAfterCommitPaused = new CountDownLatch(1);
        CountDownLatch releaseTransactionA = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            var transactionA = executor.submit(() -> template.executeWithoutResult(status -> {
                // AのDB commit後、service callbackより先に停止する。Bはこの間にcommitできる。
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public int getOrder() {
                        return Ordered.HIGHEST_PRECEDENCE;
                    }

                    @Override
                    public void afterCommit() {
                        transactionAAfterCommitPaused.countDown();
                        assertTrue(await(releaseTransactionA));
                    }
                });
                systemConfigService.put(KEY, "A", "会社名");
            }));
            assertTrue(await(transactionAAfterCommitPaused));

            var transactionB = executor.submit(() ->
                    template.executeWithoutResult(status -> systemConfigService.put(KEY, "B", "会社名")));
            transactionB.get(15, TimeUnit.SECONDS);
            assertEquals("B", systemConfigMapper.selectById(KEY).getConfigValue(),
                    "Bのcommit後はDBがBである");

            releaseTransactionA.countDown();
            transactionA.get(15, TimeUnit.SECONDS);
        } finally {
            releaseTransactionA.countDown();
            executor.shutdownNow();
        }

        assertEquals("B", systemConfigMapper.selectById(KEY).getConfigValue());
        assertEquals("B", systemConfigService.getString(KEY, ""),
                "逆順callback後もcache missから最新DB値を読む");
    }

    @Test
    void cache失効callback実行中の読み取りはデフォルト値へフォールバックしない() throws Exception {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.executeWithoutResult(status -> systemConfigService.put(KEY, "Before", "会社名"));
        assertEquals("Before", systemConfigService.getString(KEY, "DEFAULT"));

        CountDownLatch callbackEntered = new CountDownLatch(1);
        CountDownLatch releaseCallback = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            var transaction = executor.submit(() -> template.executeWithoutResult(status -> {
                systemConfigService.put(KEY, "After", "会社名");
                // service callbackの後に実行され、callback連鎖を一時停止する。
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        callbackEntered.countDown();
                        assertTrue(await(releaseCallback));
                    }
                });
            }));

            assertTrue(await(callbackEntered));
            var reader = executor.submit(() -> systemConfigService.getString(KEY, "DEFAULT"));
            assertEquals("After", reader.get(10, TimeUnit.SECONDS),
                    "cache失効の中間状態を外部へ公開せずDBの最新値を返す");

            releaseCallback.countDown();
            transaction.get(15, TimeUnit.SECONDS);
        } finally {
            releaseCallback.countDown();
            executor.shutdownNow();
        }
    }
}
