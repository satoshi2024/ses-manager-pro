package com.ses.service.compliance;

import com.ses.entity.Contract;
import com.ses.entity.ContractComplianceProfile;
import com.ses.entity.Engineer;
import com.ses.service.SystemConfigService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.MessageSource;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** #1081 BP要員の派遣指摘と、#1083 就業事業所未設定の指摘。 */
class BpWorkerDispatchAndWorkplaceRuleTest {

    private SystemConfigService config;
    private MessageSource messages;

    @BeforeEach
    void setUp() {
        config = mock(SystemConfigService.class);
        when(config.getString(any(), eq("true"))).thenReturn("true");
        messages = mock(MessageSource.class);
        when(messages.getMessage(any(), any(), any(), any(Locale.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
    }

    private Contract dispatchContract() {
        Contract contract = new Contract();
        contract.setId(1L);
        contract.setEngineerId(10L);
        contract.setContractType("派遣");
        return contract;
    }

    private Engineer engineer(String employmentType) {
        Engineer engineer = new Engineer();
        engineer.setId(10L);
        engineer.setEmploymentType(employmentType);
        return engineer;
    }

    @Test
    void BP要員の派遣契約に指摘が出る() {
        BpWorkerDispatchRule rule = new BpWorkerDispatchRule(config, messages);
        ComplianceRuleContext context = ComplianceRuleContext.builder()
                .engineer(engineer("BP")).build();

        assertThat(rule.evaluate(dispatchContract(), context))
                .extracting(f -> f.getCode()).containsExactly("BP_WORKER_DISPATCH");
    }

    @Test
    void 自社雇用の要員と準委任にはBP指摘が出ない() {
        BpWorkerDispatchRule rule = new BpWorkerDispatchRule(config, messages);
        assertThat(rule.evaluate(dispatchContract(), ComplianceRuleContext.builder()
                .engineer(engineer("正社員")).build())).isEmpty();

        Contract quasi = dispatchContract();
        quasi.setContractType("準委任");
        assertThat(rule.evaluate(quasi, ComplianceRuleContext.builder()
                .engineer(engineer("BP")).build())).isEmpty();
    }

    @Test
    void 就業事業所が空なら指摘が出て設定済みなら消える() {
        MissingWorkplaceRule rule = new MissingWorkplaceRule(config, messages);

        assertThat(rule.evaluate(dispatchContract(),
                ComplianceRuleContext.builder().build()))
                .extracting(f -> f.getCode()).containsExactly("WORKPLACE_MISSING");

        ContractComplianceProfile profile = new ContractComplianceProfile();
        assertThat(rule.evaluate(dispatchContract(), ComplianceRuleContext.builder()
                .profile(profile).build()))
                .extracting(f -> f.getCode()).containsExactly("WORKPLACE_MISSING");

        profile.setWorkplaceId(20L);
        assertThat(rule.evaluate(dispatchContract(), ComplianceRuleContext.builder()
                .profile(profile).build())).isEmpty();
    }

    @Test
    void 準委任には就業事業所の指摘が出ない() {
        MissingWorkplaceRule rule = new MissingWorkplaceRule(config, messages);
        Contract quasi = dispatchContract();
        quasi.setContractType("準委任");
        assertThat(rule.evaluate(quasi, ComplianceRuleContext.builder().build())).isEmpty();
    }
}
