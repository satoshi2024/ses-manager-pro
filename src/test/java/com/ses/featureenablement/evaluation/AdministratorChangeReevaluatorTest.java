package com.ses.featureenablement.evaluation;

import com.ses.featureenablement.condition.FeatureEvaluationContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * ENT-UI-D（FE review の P3-12）: 管理者を含む変更の commit の後に、開いている機能を定期の評価と同じ入口で直ちに評価し直す。新しい判定は持たない。
 */
class AdministratorChangeReevaluatorTest {

    private final FeatureEnablementEvaluationService evaluation = mock(FeatureEnablementEvaluationService.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final List<Runnable> queue = new ArrayList<>();
    private final AdministratorChangeReevaluator reevaluator = new AdministratorChangeReevaluator(evaluation, queue::add,
            transactions);

    @AfterEach
    void clear() {
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    @Test
    void 定期の評価と同じ入口で一回だけ評価する() {
        reevaluator.onAdministratorChangeCommitted();
        verifyNoInteractions(evaluation);
        assertThat(queue).hasSize(1);

        queue.remove(0).run();

        verify(evaluation, times(1)).evaluateOpenUnits(FeatureEvaluationContext.Purpose.PERIODIC, false);
        verifyNoInteractions(transactions);
    }

    /** 待っている評価は、後の変更も読む（重ねて待たせない）。評価を始めた後の変更は、読めていないかもしれないので改めて評価する。 */
    @Test
    void 待っている間の通知はまとめ評価を始めた後の通知は改めて評価する() {
        reevaluator.onAdministratorChangeCommitted();
        reevaluator.onAdministratorChangeCommitted();
        assertThat(queue).hasSize(1);

        when(evaluation.evaluateOpenUnits(any(), anyBoolean())).thenAnswer(invocation -> {
            if (queue.isEmpty()) {
                reevaluator.onAdministratorChangeCommitted();
            }
            return java.util.Map.of();
        });
        queue.remove(0).run();
        assertThat(queue).as("評価の途中の変更の分").hasSize(1);
        queue.remove(0).run();

        verify(evaluation, times(2)).evaluateOpenUnits(FeatureEvaluationContext.Purpose.PERIODIC, false);
    }

    /** 評価に失敗しても、変更した人には伝えない（変更は commit 済み）。次の変更では評価し直す（失敗した分は定期の評価が拾う）。 */
    @Test
    void 評価の失敗と受付の拒否は呼出側に伝えず次の通知で評価し直す() {
        when(evaluation.evaluateOpenUnits(any(), anyBoolean())).thenThrow(new IllegalStateException("x"))
                .thenReturn(java.util.Map.of());
        reevaluator.onAdministratorChangeCommitted();
        assertThatCode(() -> queue.remove(0).run()).doesNotThrowAnyException();
        reevaluator.onAdministratorChangeCommitted();
        queue.remove(0).run();
        verify(evaluation, times(2)).evaluateOpenUnits(FeatureEvaluationContext.Purpose.PERIODIC, false);

        List<String> rejected = new ArrayList<>();
        AdministratorChangeReevaluator closed = new AdministratorChangeReevaluator(evaluation, task -> {
            rejected.add("rejected");
            throw new TaskRejectedException("closed");
        }, transactions);
        assertThatCode(closed::onAdministratorChangeCommitted).doesNotThrowAnyException();
        assertThatCode(closed::onAdministratorChangeCommitted).doesNotThrowAnyException();
        assertThat(rejected).as("拒否の後も次の通知で受付を試みる").hasSize(2);
    }

    /**
     * 評価が長引いている間に変更が続いても、待つ thread は1つだけ（共用の executor の thread を、変更の数だけ塞がない）。待っている1つが、
     * その間の変更を全て読む。
     */
    @Test
    void 評価が長引いても待つthreadは一つだけで重ねて評価しない() throws Exception {
        java.util.concurrent.CountDownLatch started = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger running = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger overlapped = new java.util.concurrent.atomic.AtomicInteger();
        when(evaluation.evaluateOpenUnits(any(), anyBoolean())).thenAnswer(invocation -> {
            overlapped.accumulateAndGet(running.incrementAndGet(), Math::max);
            started.countDown();
            release.await(30, java.util.concurrent.TimeUnit.SECONDS);
            running.decrementAndGet();
            return java.util.Map.of();
        });
        java.util.concurrent.ThreadPoolExecutor pool = (java.util.concurrent.ThreadPoolExecutor)
                java.util.concurrent.Executors.newFixedThreadPool(4);
        try {
            AdministratorChangeReevaluator real = new AdministratorChangeReevaluator(evaluation, pool, transactions);
            real.onAdministratorChangeCommitted();
            assertThat(started.await(30, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            for (int i = 0; i < 5; i++) {
                real.onAdministratorChangeCommitted();
                Thread.sleep(50);
            }
            assertThat(pool.getTaskCount()).as("評価中の1つと、待っている1つ").isEqualTo(2);
            release.countDown();
            pool.shutdown();
            assertThat(pool.awaitTermination(30, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        assertThat(overlapped.get()).isEqualTo(1);
        verify(evaluation, times(2)).evaluateOpenUnits(FeatureEvaluationContext.Purpose.PERIODIC, false);
    }

    /**
     * 受付の queue が一杯の時は、変更した要求の thread で実行される（CallerRuns）。そこには commit の終わった transaction の接続がまだ結び付いて
     * おり、そのまま評価すると自動閉鎖の書込みがその transaction に参加して失われるため、transaction の外に出てから評価する。
     */
    @Test
    void 変更した要求のthreadで実行される時は終わったtransactionの外で評価する() {
        when(transactions.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        AdministratorChangeReevaluator callerRuns = new AdministratorChangeReevaluator(evaluation, Runnable::run, transactions);
        TransactionSynchronizationManager.setActualTransactionActive(true);

        callerRuns.onAdministratorChangeCommitted();

        org.mockito.ArgumentCaptor<TransactionDefinition> definition =
                org.mockito.ArgumentCaptor.forClass(TransactionDefinition.class);
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(transactions, evaluation);
        order.verify(transactions).getTransaction(definition.capture());
        order.verify(evaluation).evaluateOpenUnits(FeatureEvaluationContext.Purpose.PERIODIC, false);
        assertThat(definition.getValue().getPropagationBehavior()).isEqualTo(TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
        verify(transactions, never()).rollback(any());
    }
}
