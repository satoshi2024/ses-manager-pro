package com.ses.service.scheduler;

import com.ses.service.compliance.ComplianceRuleEngine;
import org.junit.jupiter.api.Test;

import java.util.function.Consumer;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #1222: rule実行は管理者の「ルール再実行」だけでなく夜間にも1回走る。
 * tenantごとに実行し、1 tenantの失敗で他を止めないrunnerを使う。
 */
class ComplianceRuleSchedulerTest {

    @Test
    void 夜間実行はtenantごとに全active契約のruleを実行する() {
        ComplianceRuleEngine engine = mock(ComplianceRuleEngine.class);
        TenantAwareBatchRunner runner = mock(TenantAwareBatchRunner.class);
        when(engine.runActiveContracts()).thenReturn(new ComplianceRuleEngine.RunResult(3, 1, 1, 1));
        doAnswer(invocation -> {
            Consumer<String> task = invocation.getArgument(0);
            task.accept("default");
            return null;
        }).when(runner).runContinuingOnFailure(any());

        new ComplianceRuleScheduler(engine, runner).runRulesNightly();

        verify(runner).runContinuingOnFailure(any());
        verify(engine).runActiveContracts();
    }
}
