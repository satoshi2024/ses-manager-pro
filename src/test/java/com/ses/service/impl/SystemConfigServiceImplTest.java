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
import static org.mockito.ArgumentMatchers.anyString;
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
        assertEquals("error.config.invalidValue.range", rejected.getMessageKey());
        org.junit.jupiter.api.Assertions.assertArrayEquals(new Object[]{"billing.tax-rate", "0", "1"}, rejected.getArgs());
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

    /**
     * #430: コンプライアンス閾値・ルール有効化キー（V53 seed）が未登録で、システム設定画面の
     * 全行一括保存が未知キー400になり他設定まで道連れで失敗していた。seed済み他キーも含め
     * 一括保存が通ること、不正値は項目別に400になることを検証する。
     */
    @Test
    void updateAll_コンプライアンスキーとseed済み他キーを一括保存できる() {
        seed();
        when(mapper.selectById(anyString())).thenReturn(null);

        service.updateAll(List.of(
                new SystemConfig("compliance.max-tier", "2", "上限"),
                new SystemConfig("compliance.rule.tier-exceeded.enabled", "false", "有効化"),
                new SystemConfig("compliance.rule.actual-mismatch.enabled", "true", "有効化"),
                new SystemConfig("compliance.rule.missing-command-person.enabled", "false", "有効化"),
                new SystemConfig("company.name", "テスト会社", "会社名"),
                new SystemConfig("cashflow.alert-months", "6", "先読み月数"),
                new SystemConfig("leave.balance.source", "internal", "残数の正"),
                new SystemConfig("overtime.limit.month-normal", "2700", "月上限"),
                new SystemConfig("overtime.prorate-partial-month", "false", "按分"),
                new SystemConfig("renewal.escalation-days", "30:営業,14:上長", "段階"),
                new SystemConfig("skillsheet.templates", "[]", "様式"),
                new SystemConfig("legal_entity.1.address", "東京都", "法人住所"),
                // #1025: クーリング月数・上限月数も一括保存で未知キーにならない
                new SystemConfig("compliance.cooling-period-months", "3", "クーリング月数"),
                new SystemConfig("compliance.limitation.workplace-months", "36", "事業所単位上限"),
                new SystemConfig("compliance.limitation.organization-months", "36", "個人単位上限")));

        verify(mapper, times(15)).insert(any(SystemConfig.class));
    }

    @Test
    void updateAll_コンプライアンスキーの不正値は400で拒否する() {
        seed();
        // #545: どのキーが不正で何を入力すべきかを項目別のメッセージキーと引数（先頭は設定キー）で返す
        java.util.Map<SystemConfig, java.util.List<Object>> cases = new java.util.LinkedHashMap<>();
        cases.put(new SystemConfig("compliance.max-tier", "-1", "上限"),
                List.of("error.config.invalidValue.range", "compliance.max-tier", "0", "10"));
        cases.put(new SystemConfig("compliance.max-tier", "abc", "上限"),
                List.of("error.config.invalidValue.integer", "compliance.max-tier"));
        cases.put(new SystemConfig("compliance.max-tier", "1.5", "上限"),
                List.of("error.config.invalidValue.integer", "compliance.max-tier"));
        cases.put(new SystemConfig("compliance.rule.direct-command.enabled", "yes", "有効化"),
                List.of("error.config.invalidValue.choice", "compliance.rule.direct-command.enabled", "false / true"));
        cases.put(new SystemConfig("leave.balance.source", "unknown", "残数の正"),
                List.of("error.config.invalidValue.choice", "leave.balance.source", "external / internal"));
        cases.put(new SystemConfig("cashflow.opening-balance", "1,000", "期首残高"),
                List.of("error.config.invalidValue.number", "cashflow.opening-balance"));
        cases.put(new SystemConfig("renewal.escalation-days", "30:部長", "段階"),
                List.of("error.config.invalidValue.escalationDays", "renewal.escalation-days"));
        cases.put(new SystemConfig("accounting.timezone", "Mars/Base", "時刻帯"),
                List.of("error.config.invalidValue.timezone", "accounting.timezone"));
        cases.put(new SystemConfig("skillsheet.templates", "{}", "様式"),
                List.of("error.config.invalidValue.jsonArray", "skillsheet.templates"));
        cases.forEach((invalid, expected) -> {
            com.ses.common.exception.BusinessException rejected = assertThrows(
                    com.ses.common.exception.BusinessException.class,
                    () -> service.updateAll(List.of(invalid)), invalid.getConfigKey());
            assertEquals(400, rejected.getCode());
            assertEquals(expected.get(0), rejected.getMessageKey(), invalid.getConfigValue());
            assertEquals(expected.subList(1, expected.size()), java.util.Arrays.asList(rejected.getArgs()),
                    invalid.getConfigValue());
        });
        verify(mapper, never()).insert(any(SystemConfig.class));
    }

    @Test
    void updateAll_運用状態の動的キーはシステム管理キーとして拒否する() {
        seed();
        com.ses.common.exception.BusinessException rejected = assertThrows(
                com.ses.common.exception.BusinessException.class,
                () -> service.updateAll(List.of(
                        new SystemConfig("accounting.reconciliation.ignore.2026-12", "{}", "無視リスト"))));
        assertEquals(400, rejected.getCode());
        assertEquals("error.config.systemKey", rejected.getMessageKey());
    }

    @Test
    void updateAll_旧クーリング日数キーはシステム管理キーとして拒否する() {
        // #1025: 旧 compliance.cooling-period-days は一覧から外れるため、
        // 既存行が残っていても一括保存に混ざらない。直接送られても拒否する。
        seed();
        com.ses.common.exception.BusinessException rejected = assertThrows(
                com.ses.common.exception.BusinessException.class,
                () -> service.updateAll(List.of(
                        new SystemConfig("compliance.cooling-period-days", "30", "旧クーリング日数"))));
        assertEquals(400, rejected.getCode());
        assertEquals("error.config.systemKey", rejected.getMessageKey());
    }

    @Test
    void put_commissionRate_は百分数のまま受け入れる() {
        seed();
        when(mapper.selectById("commission.rate")).thenReturn(null);

        service.put("commission.rate", "10", "歩合率");
        verify(mapper).insert(any(SystemConfig.class));
        assertEquals("10", service.getString("commission.rate", ""));
    }

    /** #1063: 桁違いの大きな値・意味の無い文字列を保存できて法令チェックや通知が止まらないようにする。 */
    @Test
    void put_上限超過と不正な一覧は400で拒否する() {
        seed();
        when(mapper.selectById(anyString())).thenReturn(null);
        java.util.List<SystemConfig> invalid = java.util.List.of(
                new SystemConfig("compliance.limitation.workplace-months", "99999999", "上限月数"),
                new SystemConfig("compliance.limitation.organization-months", "37", "上限月数"),
                new SystemConfig("compliance.cooling-period-months", "99999999", "クーリング"),
                new SystemConfig("dispatch.margin.deadline-months", "99999999", "期限月数"),
                new SystemConfig("compliance.template.DISPATCH_LEDGER.version", "99999999", "版"),
                new SystemConfig("overtime.limit.month-normal", "99999999", "月上限"),
                new SystemConfig("overtime.limit.exceed-month-count", "7", "回数上限"),
                new SystemConfig("procurement.payment-max-days", "61", "支払期日上限"),
                new SystemConfig("notice.contract-end-days", "99999999", "予告日数"),
                new SystemConfig("cashflow.alert-months", "99999999", "先読み月数"),
                new SystemConfig("retention.risk.bench-warn-days", "99999999", "基準日数"),
                new SystemConfig("renewal.escalation-max-overdue-days", "99999999", "上限日数"),
                new SystemConfig("survey.min-answers", "99999999", "匿名閾値"),
                new SystemConfig("portal.terms.current-version", "-1", "規約版"),
                new SystemConfig("portal.terms.current-version", "abc", "規約版"),
                new SystemConfig("leave.balance.types", "zzz", "残数対象"),
                new SystemConfig("leave.sales-notification.types", "zzz", "通知対象"),
                new SystemConfig("overtime.warning.recipients", "zzz", "通知先"),
                new SystemConfig("notification.webhook-types", "zzz", "転送種別"),
                new SystemConfig("company.invoice-registration-number", "zzz", "登録番号"));
        for (SystemConfig config : invalid) {
            com.ses.common.exception.BusinessException rejected = assertThrows(
                    com.ses.common.exception.BusinessException.class,
                    () -> service.put(config.getConfigKey(), config.getConfigValue(), config.getDescription()),
                    config.getConfigKey() + "=" + config.getConfigValue());
            assertEquals(400, rejected.getCode(), config.getConfigKey());
        }
        verify(mapper, never()).insert(any(SystemConfig.class));

        // 既定値・正規値は通る
        service.put("compliance.limitation.workplace-months", "36", "上限月数");
        service.put("overtime.limit.month-normal", "2700", "月上限");
        service.put("portal.terms.current-version", "2", "規約版");
        service.put("leave.balance.types", "有給,半休", "残数対象");
        service.put("overtime.warning.recipients", "self,manager,hr", "通知先");
        service.put("notification.webhook-types", "CONTRACT_END,PROJECT_URGENT", "転送種別");
        service.put("company.invoice-registration-number", "T9234567890123", "登録番号");
        verify(mapper, times(7)).insert(any(SystemConfig.class));
    }

    @Test
    void updateAll_既存の範囲外値を未変更で再送しても他の設定を保存できる() {
        seed();
        // 範囲を狭める前から残っている範囲外値（上限365に対して9999）
        when(mapper.selectById("notice.contract-end-days"))
                .thenReturn(new SystemConfig("notice.contract-end-days", "9999", "通知日数"));
        when(mapper.selectById("company.name")).thenReturn(null);

        service.updateAll(List.of(
                new SystemConfig("notice.contract-end-days", "9999", "通知日数"),
                new SystemConfig("company.name", "テスト会社", "会社名")));

        verify(mapper).updateById(any(SystemConfig.class));
        verify(mapper).insert(any(SystemConfig.class));
    }

    @Test
    void updateAll_範囲外の既存値を別の範囲外値へ変えると400になる() {
        seed();
        when(mapper.selectById("notice.contract-end-days"))
                .thenReturn(new SystemConfig("notice.contract-end-days", "9999", "通知日数"));

        com.ses.common.exception.BusinessException rejected = assertThrows(
                com.ses.common.exception.BusinessException.class,
                () -> service.updateAll(List.of(
                        new SystemConfig("notice.contract-end-days", "8888", "通知日数"))));
        assertEquals("error.config.invalidValue.range", rejected.getMessageKey());
        verify(mapper, never()).updateById(any(SystemConfig.class));
    }

    /** 自review P2-3: grandfather救済は範囲違反だけ。選択肢違反は未変更でも400。 */
    @Test
    void updateAll_既存の選択肢違反を未変更で再送しても400になる() {
        seed();
        when(mapper.selectById("billing.payment-due-rule"))
                .thenReturn(new SystemConfig("billing.payment-due-rule", "zzz", "支払期限ルール"));

        com.ses.common.exception.BusinessException rejected = assertThrows(
                com.ses.common.exception.BusinessException.class,
                () -> service.updateAll(List.of(
                        new SystemConfig("billing.payment-due-rule", "zzz", "支払期限ルール"))));
        assertEquals("error.config.invalidValue.choice", rejected.getMessageKey());
        verify(mapper, never()).updateById(any(SystemConfig.class));
    }

    /** 自review P2-3: 数値でない既存値（型違反）も未変更では救済しない。 */
    @Test
    void updateAll_既存の数値でない値を未変更で再送しても400になる() {
        seed();
        when(mapper.selectById("notice.contract-end-days"))
                .thenReturn(new SystemConfig("notice.contract-end-days", "abc", "通知日数"));

        com.ses.common.exception.BusinessException rejected = assertThrows(
                com.ses.common.exception.BusinessException.class,
                () -> service.updateAll(List.of(
                        new SystemConfig("notice.contract-end-days", "abc", "通知日数"))));
        assertEquals("error.config.invalidValue.integer", rejected.getMessageKey());
        verify(mapper, never()).updateById(any(SystemConfig.class));
    }

    /** 自review P2-3: 文字列書式違反（登録番号）も未変更では救済しない。 */
    @Test
    void updateAll_既存の書式違反を未変更で再送しても400になる() {
        seed();
        when(mapper.selectById("company.invoice-registration-number"))
                .thenReturn(new SystemConfig(
                        "company.invoice-registration-number", "zzz", "登録番号"));

        com.ses.common.exception.BusinessException rejected = assertThrows(
                com.ses.common.exception.BusinessException.class,
                () -> service.updateAll(List.of(new SystemConfig(
                        "company.invoice-registration-number", "zzz", "登録番号"))));
        assertEquals("error.config.invalidValue.invoiceRegistrationNumber",
                rejected.getMessageKey());
        verify(mapper, never()).updateById(any(SystemConfig.class));
    }

    /** 自review P2-3: 認可キーはgrandfather救済の対象外（未変更の不正値でも400）。 */
    @Test
    void updateAll_認可キーの既存不正値を未変更で再送しても400になる() {
        seed();
        when(mapper.selectById("scope.sales-own-data-only"))
                .thenReturn(new SystemConfig("scope.sales-own-data-only", "yes", "営業データ範囲"));

        com.ses.common.exception.BusinessException rejected = assertThrows(
                com.ses.common.exception.BusinessException.class,
                () -> service.updateAll(List.of(
                        new SystemConfig("scope.sales-own-data-only", "yes", "営業データ範囲"))));
        assertEquals(400, rejected.getCode());
        verify(mapper, never()).updateById(any(SystemConfig.class));
    }

    /** 自review P2-3: max単独の範囲違反は従来どおり未変更なら救済する。 */
    @Test
    void updateAll_既存の上限超過値を未変更で再送すれば保存できる() {
        seed();
        when(mapper.selectById("renewal.escalation-max-overdue-days"))
                .thenReturn(new SystemConfig(
                        "renewal.escalation-max-overdue-days", "9999", "督促上限日数"));
        when(mapper.selectById("company.name")).thenReturn(null);

        service.updateAll(List.of(
                new SystemConfig("renewal.escalation-max-overdue-days", "9999", "督促上限日数"),
                new SystemConfig("company.name", "テスト会社", "会社名")));

        verify(mapper).updateById(any(SystemConfig.class));
        verify(mapper).insert(any(SystemConfig.class));
    }

    /**
     * #1434: V270 seedの面談リマインダー2キーとV265 seedのAI単価2キーがSCHEMAS未登録で、
     * システム設定画面の全行一括保存が未知キー400になり1つも保存できなかった。
     */
    @Test
    void updateAll_面談リマインダーとAI単価を一括保存できる() {
        seed();
        when(mapper.selectById(anyString())).thenReturn(null);

        service.updateAll(List.of(
                new SystemConfig("interview.reminder-day-before-hour", "17", "前日通知時刻"),
                new SystemConfig("interview.reminder-minutes-before", "60", "直前通知"),
                new SystemConfig("ai.price.input-yen-per-million-tokens", "150", "AI入力単価"),
                new SystemConfig("ai.price.output-yen-per-million-tokens", "600", "AI出力単価"),
                new SystemConfig("company.name", "テスト会社", "会社名")));

        verify(mapper, times(5)).insert(any(SystemConfig.class));
    }

    @Test
    void put_面談リマインダーとAI単価の範囲外は400で拒否する() {
        seed();
        when(mapper.selectById(anyString())).thenReturn(null);
        java.util.List<SystemConfig> invalid = java.util.List.of(
                new SystemConfig("interview.reminder-day-before-hour", "24", "前日通知時刻"),
                new SystemConfig("interview.reminder-day-before-hour", "-1", "前日通知時刻"),
                new SystemConfig("interview.reminder-minutes-before", "-1", "直前通知"),
                new SystemConfig("interview.reminder-minutes-before", "10081", "直前通知"),
                new SystemConfig("ai.price.input-yen-per-million-tokens", "-1", "AI入力単価"),
                new SystemConfig("ai.price.output-yen-per-million-tokens", "abc", "AI出力単価"));
        for (SystemConfig config : invalid) {
            com.ses.common.exception.BusinessException rejected = assertThrows(
                    com.ses.common.exception.BusinessException.class,
                    () -> service.put(config.getConfigKey(), config.getConfigValue(), config.getDescription()),
                    config.getConfigKey() + "=" + config.getConfigValue());
            assertEquals(400, rejected.getCode(), config.getConfigKey());
        }
        verify(mapper, never()).insert(any(SystemConfig.class));

        // 境界値は通る（0時・23時、0分、単価0=未設定）
        service.put("interview.reminder-day-before-hour", "0", "前日通知時刻");
        service.put("interview.reminder-day-before-hour", "23", "前日通知時刻");
        service.put("interview.reminder-minutes-before", "0", "直前通知");
        service.put("ai.price.input-yen-per-million-tokens", "0", "AI入力単価");
        verify(mapper, times(4)).insert(any(SystemConfig.class));
    }

    /**
     * #1434の再発防止（#430と同型が3回目）: migrationが m_system_config に入れるキーは、
     * 一覧から隠す旧キー（#230）を除き、全部SCHEMASに登録されていなければならない。
     * 1つでも欠けると全行一括保存が未知キー400で全体失敗する。
     */
    @Test
    void migrationでseedする設定キーは全部SCHEMASに登録されている() throws Exception {
        java.util.Set<String> seeded = new java.util.TreeSet<>();
        java.util.regex.Pattern insert = java.util.regex.Pattern.compile(
                "INSERT(?:\\s+IGNORE)?\\s+INTO\\s+m_system_config\\b[^;]*?VALUES(.*?);",
                java.util.regex.Pattern.CASE_INSENSITIVE | java.util.regex.Pattern.DOTALL);
        java.util.regex.Pattern tuple = java.util.regex.Pattern.compile("\\(\\s*'((?:[^']|'')*)'");
        try (java.util.stream.Stream<java.nio.file.Path> files = java.nio.file.Files.list(
                java.nio.file.Path.of("src/main/resources/db/migration"))) {
            for (java.nio.file.Path file : files.filter(f -> f.toString().endsWith(".sql")).toList()) {
                java.util.regex.Matcher m = insert.matcher(java.nio.file.Files.readString(file));
                while (m.find()) {
                    java.util.regex.Matcher t = tuple.matcher(m.group(1));
                    while (t.find()) {
                        seeded.add(t.group(1).replace("''", "'"));
                    }
                }
            }
        }
        assertTrue(seeded.size() > 80, "seedキーの走査が空振りしていないこと: " + seeded.size());

        java.lang.reflect.Field field = SystemConfigServiceImpl.class.getDeclaredField("SCHEMAS");
        field.setAccessible(true);
        @SuppressWarnings("unchecked")
        java.util.Map<String, ?> schemas = (java.util.Map<String, ?>) field.get(null);

        // 一覧から隠し書込みも拒否する旧キー（#230。SystemConfigApiController.LEGACY_UNUSED_KEYS）
        java.util.Set<String> legacyHidden = java.util.Set.of("ai_enabled", "company_name", "company_email",
                "default_settlement_min", "default_settlement_max");
        java.util.Set<String> missing = new java.util.TreeSet<>(seeded);
        missing.removeAll(legacyHidden);
        missing.removeAll(schemas.keySet());
        assertTrue(missing.isEmpty(),
                "SCHEMAS未登録のseedキーは全行一括保存を未知キー400で止める: " + missing);
    }

    @Test
    void 登録番号の検査用数字は変えた時だけ確かめる() {
        String key = "company.invoice-registration-number";
        seed();
        when(mapper.selectById(key)).thenReturn(new SystemConfig(key, "T1234567890123", "登録番号"));

        com.ses.common.exception.BusinessException rejected = assertThrows(
                com.ses.common.exception.BusinessException.class,
                () -> service.put(key, "T2234567890123", "登録番号"));
        assertEquals("error.config.invalidValue.invoiceRegistrationNumberCheckDigit", rejected.getMessage());

        service.put(key, "T1234567890123", "登録番号");
        service.put(key, "T9234567890123", "登録番号");
        verify(mapper, times(2)).updateById(any(SystemConfig.class));
    }

    @Test
    void 会計年度の開始月は1から12だけ受け付ける() {
        String key = com.ses.common.util.FiscalYears.START_MONTH_KEY;
        seed();
        assertThrows(com.ses.common.exception.BusinessException.class, () -> service.put(key, "0", ""));
        assertThrows(com.ses.common.exception.BusinessException.class, () -> service.put(key, "13", ""));
        service.put(key, "10", "");
        verify(mapper, times(1)).insert(any(SystemConfig.class));
    }
}
