package com.ses.service.impl;

import com.ses.entity.SystemConfig;
import com.ses.mapper.SystemConfigMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

/**
 * システム設定サービスの単体テスト（P8 Task8）。
 * 型付きアクセサのデフォルト値・数値変換・put後のキャッシュ更新を検証する。
 */
class SystemConfigServiceImplTest {

    private SystemConfigMapper mapper;
    private SystemConfigServiceImpl service;

    @BeforeEach
    void setUp() {
        mapper = Mockito.mock(SystemConfigMapper.class);
        // NF01 W3-15: 認可キーの全体epoch fence（本testの対象キーは認可キーではないため呼ばれない）
        service = new SystemConfigServiceImpl(mapper, new com.ses.common.security.OutboundUrlGuard(),
                Mockito.mock(com.ses.service.security.epoch.AuthorizationEpochFence.class));
    }

    private void seed(SystemConfig... configs) {
        when(mapper.selectList(isNull())).thenReturn(new ArrayList<>(List.of(configs)));
    }

    private boolean await(CountDownLatch latch) {
        try {
            return latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("テストスレッドが中断された", e);
        }
    }

    @Test
    void getInt_存在すれば数値を返す() {
        seed(new SystemConfig("notice.contract-end-days", "45", "desc"));
        assertEquals(45, service.getInt("notice.contract-end-days", 30));
    }

    @Test
    void getInt_未定義はデフォルトを返す() {
        seed();
        assertEquals(30, service.getInt("notice.contract-end-days", 30));
    }

    @Test
    void getInt_数値でない値はデフォルトを返す() {
        seed(new SystemConfig("bad", "abc", "desc"));
        assertEquals(7, service.getInt("bad", 7));
    }

    @Test
    void getDecimal_小数を返す() {
        seed(new SystemConfig("billing.tax-rate", "0.08", "desc"));
        assertEquals(new BigDecimal("0.08"), service.getDecimal("billing.tax-rate", new BigDecimal("0.10")));
    }

    @Test
    void put_後はキャッシュから新しい値を返す() {
        seed(new SystemConfig("company.name", "Old", "会社名"));
        when(mapper.selectById("company.name")).thenReturn(new SystemConfig("company.name", "Old", "会社名"));

        assertEquals("Old", service.getString("company.name", ""));

        service.put("company.name", "New", "会社名");

        assertEquals("New", service.getString("company.name", ""), "putでキャッシュが更新される");
        verify(mapper).updateById(any(SystemConfig.class));
    }

    @Test
    void put_新規キーはinsertされる() {
        seed();
        when(mapper.selectById("notification.webhook-url")).thenReturn(null);

        service.put("notification.webhook-url", "v", "d");

        verify(mapper).insert(any(SystemConfig.class));
        assertEquals("v", service.getString("notification.webhook-url", "def"));
    }

    @Test
    void put_rollback時は更新前のキャッシュを維持する() {
        seed(new SystemConfig("company.name", "Old", "会社名"));
        when(mapper.selectById("company.name")).thenReturn(new SystemConfig("company.name", "Old", "会社名"));
        assertEquals("Old", service.getString("company.name", ""));

        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.initSynchronization();
        try {
            service.put("company.name", "New", "会社名");
            assertEquals("Old", service.getString("company.name", ""), "commit前は旧値を読む");
            for (TransactionSynchronization synchronization : TransactionSynchronizationManager.getSynchronizations()) {
                synchronization.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
            }
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
        assertEquals("Old", service.getString("company.name", ""), "rollback後もcommit前のキャッシュを維持する");
    }

    @Test
    void put_rollbackは後続commitのキャッシュ値を上書きしない() throws Exception {
        seed(new SystemConfig("company.name", "Old", "会社名"));
        when(mapper.selectById("company.name"))
                .thenReturn(new SystemConfig("company.name", "Old", "会社名"));
        assertEquals("Old", service.getString("company.name", ""));

        CountDownLatch transactionARegistered = new CountDownLatch(1);
        CountDownLatch transactionBCommitted = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            var transactionA = executor.submit(() -> {
                TransactionSynchronizationManager.setActualTransactionActive(true);
                TransactionSynchronizationManager.initSynchronization();
                try {
                    service.put("company.name", "A", "会社名");
                    transactionARegistered.countDown();
                    assertTrue(await(transactionBCommitted));
                    for (TransactionSynchronization synchronization
                            : TransactionSynchronizationManager.getSynchronizations()) {
                        synchronization.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
                    }
                } finally {
                    TransactionSynchronizationManager.clearSynchronization();
                    TransactionSynchronizationManager.setActualTransactionActive(false);
                }
            });
            var transactionB = executor.submit(() -> {
                assertTrue(await(transactionARegistered));
                service.put("company.name", "B", "会社名");
                transactionBCommitted.countDown();
            });
            transactionA.get(10, TimeUnit.SECONDS);
            transactionB.get(10, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }

        assertEquals("B", service.getString("company.name", ""),
                "後続commitのキャッシュを先行rollbackで巻き戻してはいけない");
    }

    @Test
    void put_billingTaxRate_百分数10は拒否し小数0_10は受け入れる() {
        seed();
        when(mapper.selectById("billing.tax-rate")).thenReturn(null);

        com.ses.common.exception.BusinessException rejected = assertThrows(
                com.ses.common.exception.BusinessException.class,
                () -> service.put("billing.tax-rate", "10", "消費税率"));
        assertEquals(400, rejected.getCode());
        assertEquals("error.config.invalidValue", rejected.getMessageKey());
        verify(mapper, never()).insert(any(SystemConfig.class));

        service.put("billing.tax-rate", "0.10", "消費税率");
        verify(mapper).insert(any(SystemConfig.class));
        assertEquals("0.10", service.getString("billing.tax-rate", ""));
    }

    @Test
    void put_未使用の旧キーは未知キーとして拒否する() {
        seed();
        for (String key : java.util.List.of("ai_enabled", "company_name", "company_email",
                "default_settlement_min", "default_settlement_max")) {
            com.ses.common.exception.BusinessException rejected = assertThrows(
                    com.ses.common.exception.BusinessException.class,
                    () -> service.put(key, "x", "旧キー"), key);
            assertEquals("error.config.unknownKey", rejected.getMessageKey(), key);
        }
        verify(mapper, never()).insert(any(SystemConfig.class));
        verify(mapper, never()).updateById(any(SystemConfig.class));
    }

    @Test
    void put_commissionRate_は百分数のまま受け入れる() {
        seed();
        when(mapper.selectById("commission.rate")).thenReturn(null);

        service.put("commission.rate", "10", "歩合率");
        verify(mapper).insert(any(SystemConfig.class));
        assertEquals("10", service.getString("commission.rate", ""));
    }
}
