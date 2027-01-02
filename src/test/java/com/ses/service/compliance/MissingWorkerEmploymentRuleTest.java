package com.ses.service.compliance;

import com.ses.dto.compliance.ComplianceFinding;
import com.ses.entity.Contract;
import com.ses.entity.ContractComplianceProfile;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerDispatchEmployment;
import com.ses.service.SystemConfigService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.MessageSource;

import java.time.LocalDate;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * #1021 HK-02: MISSING_WORKER_EMPLOYMENT 指摘の単体試験。
 */
class MissingWorkerEmploymentRuleTest {

    private MissingWorkerEmploymentRule rule;

    @BeforeEach
    void setUp() {
        SystemConfigService config = mock(SystemConfigService.class);
        when(config.getString(any(), eq("true"))).thenReturn("true");
        MessageSource messages = mock(MessageSource.class);
        when(messages.getMessage(any(), any(), any(), any(Locale.class)))
                .thenAnswer(invocation -> {
                    if (invocation.<String>getArgument(0).startsWith("compliance.finding.missingWorkerItem.")
                            || "compliance.finding.itemSeparator".equals(invocation.getArgument(0))) {
                        return invocation.getArgument(2);
                    }
                    Object[] args = invocation.getArgument(1);
                    return "不足: " + (args == null || args.length == 0 ? "" : args[0]);
                });
        rule = new MissingWorkerEmploymentRule(config, messages);
    }

    @org.junit.jupiter.api.Test
    void 不足項目の名前も表示言語で出す_1900() {
        org.springframework.context.support.ResourceBundleMessageSource bundle =
                new org.springframework.context.support.ResourceBundleMessageSource();
        bundle.setBasename("messages");
        bundle.setDefaultEncoding("UTF-8");
        bundle.setFallbackToSystemLocale(false);
        SystemConfigService config = mock(SystemConfigService.class);
        when(config.getString(any(), eq("true"))).thenReturn("true");
        Engineer engineer = engineer();
        engineer.setGender(null);
        org.springframework.context.i18n.LocaleContextHolder.setLocale(Locale.ENGLISH);
        try {
            String message = new MissingWorkerEmploymentRule(config, bundle)
                    .evaluate(dispatchContract(), context(engineer, List.of())).get(0).getMessage();
            org.assertj.core.api.Assertions.assertThat(message).contains("gender", "employment terms")
                    .doesNotContain("性別", "雇用条件", "、").contains("gender, ");
        } finally {
            org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext();
        }
    }

    private Contract dispatchContract() {
        Contract contract = new Contract();
        contract.setId(1L);
        contract.setEngineerId(10L);
        contract.setContractType("派遣");
        contract.setStartDate(LocalDate.of(2026, 4, 1));
        return contract;
    }

    private Engineer engineer() {
        Engineer engineer = new Engineer();
        engineer.setId(10L);
        engineer.setFullName("試験 太郎");
        engineer.setGender("男性");
        engineer.setBirthDate(LocalDate.of(1990, 4, 1));
        engineer.setEmploymentType("正社員");
        return engineer;
    }

    private EngineerDispatchEmployment employment() {
        EngineerDispatchEmployment employment = new EngineerDispatchEmployment();
        employment.setEngineerId(10L);
        employment.setEmploymentTermType(EngineerDispatchEmployment.TERM_INDEFINITE);
        employment.setEmploymentStartDate(LocalDate.of(2020, 4, 1));
        employment.setValidFrom(LocalDate.of(2020, 4, 1));
        return employment;
    }

    private ComplianceRuleContext context(Engineer engineer,
                                          List<EngineerDispatchEmployment> employments) {
        ContractComplianceProfile profile = new ContractComplianceProfile();
        profile.setDispatchPeriodStart(LocalDate.of(2026, 4, 1));
        return ComplianceRuleContext.builder()
                .profile(profile)
                .engineer(engineer)
                .dispatchEmployments(employments)
                .build();
    }

    @Test
    void 雇用条件未登録の派遣契約に指摘が出る() {
        List<ComplianceFinding> findings = rule.evaluate(dispatchContract(),
                context(engineer(), List.of()));
        assertThat(findings).hasSize(1);
        assertThat(findings.get(0).getCode()).isEqualTo("MISSING_WORKER_EMPLOYMENT");
        assertThat(findings.get(0).getMessage()).contains("雇用条件");
    }

    @Test
    void 登録済みなら指摘は出ない() {
        assertThat(rule.evaluate(dispatchContract(),
                context(engineer(), List.of(employment())))).isEmpty();
    }

    @Test
    void 生年月日と性別が空でも指摘が出る() {
        Engineer engineer = engineer();
        engineer.setGender(null);
        engineer.setBirthDate(null);
        List<ComplianceFinding> findings = rule.evaluate(dispatchContract(),
                context(engineer, List.of(employment())));
        assertThat(findings).hasSize(1);
        assertThat(findings.get(0).getMessage()).contains("性別", "生年月日");
        assertThat(findings.get(0).getConditionFingerprint()).contains("GENDER", "BIRTH_DATE");
    }

    @Test
    void 準委任には出ない() {
        Contract contract = dispatchContract();
        contract.setContractType("準委任");
        assertThat(rule.evaluate(contract, context(engineer(), List.of()))).isEmpty();
    }
}
