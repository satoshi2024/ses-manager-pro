package com.ses.featureenablement.evaluation;

import com.ses.featureenablement.condition.FeatureEvaluationContext;
import com.ses.service.security.AdministratorChangeListener;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 管理者を含む変更（権限グループの割当て・停止・削除・役割・退社）の commit の後に、開いている機能の条件を直ちに評価し直す（ENT-UI-D。FE review の
 * P3-12）。個人情報の管理者が足りなくなっていれば、定期の評価（5分）を待たずに NF07 が閉じる。
 *
 * <ul>
 *   <li>判定は持たない。定期の評価と同じ入口（{@link FeatureEnablementEvaluationService#evaluateOpenUnits}）を呼ぶだけで、条件・閉じ方・
 *       監査・通知は定期の評価と同じ。</li>
 *   <li>commit の後に別の thread で行う。評価は世代の行を lock するため、変更の transaction の中では行わない（lock の順を変えない）。変更した人の
 *       応答は評価を待たない。</li>
 *   <li>待っている評価が1つあれば重ねない（その評価が後の変更も読む）。評価を始めた後の変更は、改めて評価する。評価が長引いても、この部品が
 *       塞ぐ thread は、評価中の1つと待つ1つだけ。</li>
 *   <li>thread は取込の解析・通知と共用の {@code taskExecutor}（core 4・queue 200）。AI の応答を待つ取込などで混んでいる間は queue で待つため、
 *       「直ちに」は最善の努力で、遅くとも定期の評価（5分）が閉じる。受付が一杯の時は、変更した要求の thread で評価する。</li>
 *   <li>失敗しても変更の結果には影響しない（変更は commit 済み）。失敗した分は定期の評価が拾う。</li>
 *   <li>継続性の guard が判定する本番だけの部品（guard も NF07 の評価器も本番だけで働く）。</li>
 * </ul>
 */
@Slf4j
@Component
@Profile("prod")
public class AdministratorChangeReevaluator implements AdministratorChangeListener {

    private final FeatureEnablementEvaluationService evaluation;
    private final Executor executor;
    private final TransactionOperations outsideTransaction;
    private final AtomicBoolean waiting = new AtomicBoolean();

    public AdministratorChangeReevaluator(FeatureEnablementEvaluationService evaluation,
                                          @Qualifier("taskExecutor") Executor executor,
                                          PlatformTransactionManager transactionManager) {
        this.evaluation = Objects.requireNonNull(evaluation, "evaluation");
        this.executor = Objects.requireNonNull(executor, "executor");
        TransactionTemplate template = new TransactionTemplate(Objects.requireNonNull(transactionManager, "transactionManager"));
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
        this.outsideTransaction = template;
    }

    @Override
    public void onAdministratorChangeCommitted() {
        if (!waiting.compareAndSet(false, true)) {
            return;
        }
        try {
            executor.execute(this::reevaluate);
        } catch (RuntimeException e) {
            waiting.set(false);
            log.warn("[機能の開放] 管理者の変更の後の評価を始められません（定期の評価に任せます）: "
                    + "errorCode=FEATURE_ENABLEMENT_EVALUATION_FAILED exceptionClass={}", e.getClass().getSimpleName());
        }
    }

    private synchronized void reevaluate() {
        // この後の変更は、この評価が読まないかもしれないので、改めて受け付ける（前の評価を待っている間は、待っている1つにまとめる）
        waiting.set(false);
        try {
            if (TransactionSynchronizationManager.isActualTransactionActive()) {
                // 受付が一杯で、変更した要求の thread で実行された（CallerRuns）。commit の終わった transaction がまだ結び付いており、そのまま
                // 評価すると自動閉鎖の書込みがそこへ参加して失われる
                outsideTransaction.executeWithoutResult(status -> evaluate());
            } else {
                evaluate();
            }
        } catch (RuntimeException e) {
            log.warn("[機能の開放] 管理者の変更の後の評価に失敗しました（定期の評価に任せます）: "
                    + "errorCode=FEATURE_ENABLEMENT_EVALUATION_FAILED exceptionClass={}", e.getClass().getSimpleName());
        }
    }

    private void evaluate() {
        evaluation.evaluateOpenUnits(FeatureEvaluationContext.Purpose.PERIODIC, false);
    }
}
