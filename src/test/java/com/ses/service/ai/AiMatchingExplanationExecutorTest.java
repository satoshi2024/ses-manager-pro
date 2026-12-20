package com.ses.service.ai;

import com.ses.config.AiConfig;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #724 AI-06 マッチングAI説明の全体締切りとcache。
 * providerが遅延しても締切り＋数秒以内にempty（規則の理由へ倒す）で返ることを固定する。
 */
class AiMatchingExplanationExecutorTest {

    private static AiConfig config(long deadlineMs, long cacheTtlSeconds) {
        AiConfig config = new AiConfig();
        config.getMatchingExplanation().setDeadlineMs(deadlineMs);
        config.getMatchingExplanation().setCacheTtlSeconds(cacheTtlSeconds);
        return config;
    }

    @Test
    void provider遅延でも締切り以内にemptyで返る() {
        AiMatchingExplanationExecutor executor = new AiMatchingExplanationExecutor(config(300, 3600));
        long started = System.nanoTime();
        Optional<String> result = executor.explain("key-slow", executor.newDeadline(), () -> {
            try {
                Thread.sleep(10_000);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            return "late";
        });
        long elapsedMs = (System.nanoTime() - started) / 1_000_000;
        assertTrue(result.isEmpty());
        assertTrue(elapsedMs < 3_000, "締切り300ms＋数秒以内に返ること: " + elapsedMs + "ms");
    }

    @Test
    void 締切りを過ぎた候補はAIを呼ばない() {
        AiMatchingExplanationExecutor executor = new AiMatchingExplanationExecutor(config(1, 3600));
        AiMatchingExplanationExecutor.Deadline deadline = executor.newDeadline();
        AtomicInteger calls = new AtomicInteger();
        // 締切り経過を確実にする
        long waitUntil = System.nanoTime() + 50_000_000L;
        while (System.nanoTime() < waitUntil) {
            Thread.onSpinWait();
        }
        Optional<String> result = executor.explain("key-expired", deadline, () -> {
            calls.incrementAndGet();
            return "x";
        });
        assertTrue(result.isEmpty());
        assertEquals(0, calls.get());
    }

    @Test
    void cache命中でAIを再呼出ししない() {
        AiMatchingExplanationExecutor executor = new AiMatchingExplanationExecutor(config(5_000, 3600));
        AtomicInteger calls = new AtomicInteger();
        java.util.function.Supplier<String> ai = () -> "説明" + calls.incrementAndGet();
        assertEquals(Optional.of("説明1"),
                executor.explain("key-cache", executor.newDeadline(), ai));
        assertEquals(Optional.of("説明1"),
                executor.explain("key-cache", executor.newDeadline(), ai));
        assertEquals(1, calls.get());
    }

    @Test
    void cache無効では毎回呼ぶ() {
        AiMatchingExplanationExecutor executor = new AiMatchingExplanationExecutor(config(5_000, 0));
        AtomicInteger calls = new AtomicInteger();
        java.util.function.Supplier<String> ai = () -> "説明" + calls.incrementAndGet();
        executor.explain("key-nocache", executor.newDeadline(), ai);
        executor.explain("key-nocache", executor.newDeadline(), ai);
        assertEquals(2, calls.get());
    }

    @Test
    void cacheKeyはtenant法人と入力で分かれる() {
        Map<String, Object> fields = Map.of("engineer.initialName", "T.Y", "ruleScore.total", 80);
        String base = AiMatchingExplanationExecutor.cacheKey("tenant-a", 7L, 1L, 2L, null, fields);
        assertEquals(base, AiMatchingExplanationExecutor.cacheKey("tenant-a", 7L, 1L, 2L, null, fields));
        assertNotEquals(base, AiMatchingExplanationExecutor.cacheKey("tenant-b", 7L, 1L, 2L, null, fields));
        assertNotEquals(base, AiMatchingExplanationExecutor.cacheKey("tenant-a", 8L, 1L, 2L, null, fields));
        assertNotEquals(base, AiMatchingExplanationExecutor.cacheKey("tenant-a", 7L, 9L, 2L, null, fields));
        assertNotEquals(base, AiMatchingExplanationExecutor.cacheKey("tenant-a", 7L, 1L, 2L, null,
                Map.of("engineer.initialName", "T.Y", "ruleScore.total", 81)));
    }

    @Test
    void 規則の理由には説明なしの印と内訳が入る() {
        String reason = AiMatchingExplanationExecutor.ruleFallbackReason(Map.of(
                "ruleScore.mustCoverage", 0.75, "ruleScore.priceScore", 20, "ruleScore.dateScore", 10));
        assertTrue(reason.contains(AiMatchingExplanationExecutor.NO_AI_EXPLANATION_MARKER), reason);
        assertTrue(reason.contains("75%"), reason);
        assertEquals("Java,Spring", AiMatchingExplanationExecutor.ruleFallbackSellingPoints(
                Map.of("engineerSkill.skillName", "Java,Spring")));
    }

    @Test
    void 既定は締切り15秒説明5件() {
        AiConfig config = new AiConfig();
        assertEquals(15_000, config.getMatchingExplanation().getDeadlineMs());
        assertEquals(5, new AiMatchingExplanationExecutor(config).maxExplanations());
    }

    @Test
    void 締切り超過でも呼出しは割り込まれず完了してcacheに入る() throws Exception {
        AiMatchingExplanationExecutor executor = new AiMatchingExplanationExecutor(config(100, 3600));
        AtomicInteger calls = new AtomicInteger();
        java.util.concurrent.atomic.AtomicBoolean interrupted = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.function.Supplier<String> ai = () -> {
            calls.incrementAndGet();
            try {
                Thread.sleep(600);
            } catch (InterruptedException ex) {
                interrupted.set(true);
                Thread.currentThread().interrupt();
            }
            return "遅い説明";
        };
        assertTrue(executor.explain("key-late", executor.newDeadline(), ai).isEmpty());
        // 呼出し（600ms）の完了を待つ。途中でexplainを呼ぶと別呼出しになるため待つだけにする
        Thread.sleep(1_200);
        Optional<String> cached = executor.explain("key-late", executor.newDeadline(), ai);
        assertEquals(Optional.of("遅い説明"), cached);
        assertEquals(1, calls.get());
        assertEquals(false, interrupted.get());
    }

    @Test
    void 並行submitで5件が締切り内にそろう() {
        // #816 逐次では1件600ms×5件=3秒で締切り2秒に入らない。並行なら入る。
        AiMatchingExplanationExecutor executor = new AiMatchingExplanationExecutor(config(2_000, 3600));
        AiMatchingExplanationExecutor.Deadline deadline = executor.newDeadline();
        java.util.List<AiMatchingExplanationExecutor.ExplanationHandle> handles = new java.util.ArrayList<>();
        for (int i = 0; i < 5; i++) {
            int index = i;
            handles.add(executor.submit("key-parallel-" + i, deadline, () -> {
                try {
                    Thread.sleep(600);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
                return "説明" + index;
            }));
        }
        for (int i = 0; i < 5; i++) {
            assertEquals(Optional.of("説明" + i), executor.await(handles.get(i), deadline));
        }
    }

    @Test
    void 締切りで付かなかった候補は再送抑止期間内は送り直さない() throws Exception {
        // #817 遅い呼出しが失敗に終わった場合、開き直しても再送しない。
        AiMatchingExplanationExecutor executor = new AiMatchingExplanationExecutor(config(100, 3600));
        AtomicInteger calls = new AtomicInteger();
        java.util.function.Supplier<String> ai = () -> {
            calls.incrementAndGet();
            try {
                Thread.sleep(400);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            throw new IllegalStateException("provider error");
        };
        assertTrue(executor.explain("key-suppress", executor.newDeadline(), ai).isEmpty());
        Thread.sleep(800);
        assertTrue(executor.explain("key-suppress", executor.newDeadline(), ai).isEmpty());
        assertEquals(1, calls.get());
    }

    @Test
    void 送信中の同じ候補は二重送信しない() throws Exception {
        // #817 1回目が送信中のうちに再実行しても同じ呼出しを共有する。
        AiMatchingExplanationExecutor executor = new AiMatchingExplanationExecutor(config(5_000, 3600));
        AtomicInteger calls = new AtomicInteger();
        java.util.function.Supplier<String> ai = () -> {
            calls.incrementAndGet();
            try {
                Thread.sleep(500);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            return "説明";
        };
        var first = executor.submit("key-inflight", executor.newDeadline(), ai);
        var second = executor.submit("key-inflight", executor.newDeadline(), ai);
        assertEquals(Optional.of("説明"), executor.await(first, executor.newDeadline()));
        assertEquals(Optional.of("説明"), executor.await(second, executor.newDeadline()));
        assertEquals(1, calls.get());
    }

    @Test
    void 短い締切りの待ち打ち切りが共有先の結果を取り消さない() {
        // #817レビュー指摘: A(100ms)が締切りで戻っても、B(5s)は説明を受け取れる。
        AiMatchingExplanationExecutor executor = new AiMatchingExplanationExecutor(config(5_000, 3600));
        AtomicInteger calls = new AtomicInteger();
        java.util.function.Supplier<String> ai = () -> {
            calls.incrementAndGet();
            try {
                Thread.sleep(500);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            return "説明";
        };
        AiConfig shortConfig = config(100, 3600);
        var shortDeadline = new AiMatchingExplanationExecutor(shortConfig).newDeadline();
        var first = executor.submit("key-shared", executor.newDeadline(), ai);
        var second = executor.submit("key-shared", executor.newDeadline(), ai);
        assertTrue(executor.await(first, shortDeadline).isEmpty());
        assertEquals(Optional.of("説明"), executor.await(second, executor.newDeadline()));
        assertEquals(1, calls.get());
    }

    @Test
    void 即時失敗を繰り返しても送信中と再送抑止が際限なく増えない() throws Exception {
        // #817レビュー指摘: 登録前に完了する呼出しで完了済みFutureが残らないこと、
        // 再送抑止表がcache上限（ここでは10）を超えないこと。
        AiConfig cfg = config(5_000, 3600);
        cfg.getMatchingExplanation().setCacheMaxEntries(10);
        AiMatchingExplanationExecutor executor = new AiMatchingExplanationExecutor(cfg);
        for (int i = 0; i < 200; i++) {
            String key = "key-fail-" + i;
            try {
                executor.explain(key, executor.newDeadline(),
                        () -> { throw new IllegalStateException("provider error"); });
            } catch (IllegalStateException expected) {
                // 即時失敗
            }
        }
        var inFlightField = AiMatchingExplanationExecutor.class.getDeclaredField("inFlight");
        inFlightField.setAccessible(true);
        var suppressedField = AiMatchingExplanationExecutor.class.getDeclaredField("retrySuppressedUntil");
        suppressedField.setAccessible(true);
        assertEquals(0, ((java.util.Map<?, ?>) inFlightField.get(executor)).size());
        assertTrue(((java.util.Map<?, ?>) suppressedField.get(executor)).size() <= 10);
    }
}
