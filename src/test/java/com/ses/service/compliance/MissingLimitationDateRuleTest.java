package com.ses.service.compliance;

import com.ses.dto.compliance.ComplianceFinding;
import com.ses.dto.compliance.LimitationAssessmentDto;
import com.ses.entity.Contract;
import com.ses.entity.ContractComplianceProfile;
import com.ses.mapper.ComplianceFindingMapper;
import com.ses.service.SystemConfigService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * 抵触日の指摘（#1025 HK-06）: 対象外に未算定を出さない・不一致・再実行での解決と日付更新。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class MissingLimitationDateRuleTest {

    @Mock
    private SystemConfigService systemConfigService;
    @Mock
    private MessageSource messageSource;
    @Mock
    private LimitationDateCalculator calculator;
    @Mock
    private ComplianceFindingMapper findingMapper;

    private MissingLimitationDateRule rule;

    @BeforeEach
    void setUp() {
        LocaleContextHolder.setLocale(Locale.JAPANESE);
        lenient().when(systemConfigService.getString(anyString(), eq("true"))).thenReturn("true");
        lenient().when(messageSource.getMessage(anyString(), any(), anyString(), any())).thenReturn("msg");
        rule = new MissingLimitationDateRule(systemConfigService, messageSource, calculator);
    }

    private Contract contract() {
        Contract contract = new Contract();
        contract.setId(2L);
        contract.setEngineerId(200L);
        contract.setCustomerId(1L);
        contract.setContractType("派遣");
        contract.setStartDate(LocalDate.parse("2026-12-01"));
        contract.setEndDate(LocalDate.parse("2027-11-30"));
        return contract;
    }

    private ContractComplianceProfile profile() {
        ContractComplianceProfile profile = new ContractComplianceProfile();
        profile.setContractId(2L);
        profile.setWorkplaceId(100L);
        profile.setWorkplaceUnitId(10L);
        return profile;
    }

    private ComplianceRuleContext context(ContractComplianceProfile profile,
                                          LimitationAssessmentDto assessment) {
        return ComplianceRuleContext.builder()
                .profile(profile)
                .organizationUnit("開発部")
                .limitationAssessment(assessment)
                .build();
    }

    private LimitationAssessmentDto assessment() {
        LimitationAssessmentDto assessment = new LimitationAssessmentDto();
        assessment.setDispatch(true);
        assessment.setWorkplaceDate(LocalDate.parse("2028-10-01"));
        assessment.setWorkplaceSource(LimitationDateService.SOURCE_NOTICE);
        assessment.setOrganizationDate(LocalDate.parse("2029-12-01"));
        return assessment;
    }

    @Test
    void 対象外の人には未算定の指摘が出ない() {
        LimitationAssessmentDto exempt = assessment();
        exempt.setExempt(true);
        exempt.setExemptionType("INDEFINITE_EMPLOYMENT");
        exempt.setExemptionLabel("無期雇用");
        assertThat(rule.evaluate(contract(), context(profile(), exempt))).isEmpty();
    }

    @Test
    void 手入力が計算より遅いと不一致の指摘が出て直すと出なくなる() {
        ContractComplianceProfile profile = profile();
        profile.setWorkplaceLimitationDate(LocalDate.parse("2028-10-01"));
        profile.setOrganizationLimitationDate(LocalDate.parse("2030-01-01"));
        List<ComplianceFinding> findings = rule.evaluate(contract(), context(profile, assessment()));
        assertThat(findings).extracting(ComplianceFinding::getCode)
                .containsExactly("LIMITATION_DATE_MISMATCH");
        assertThat(findings.get(0).getDueDate()).isEqualTo(LocalDate.parse("2029-12-01"));

        profile.setOrganizationLimitationDate(LocalDate.parse("2029-12-01"));
        assertThat(rule.evaluate(contract(), context(profile, assessment()))).isEmpty();
    }

    @Test
    void 再実行で指摘の日付が新しい計算に変わり直すと解決済みになる() {
        ContractComplianceProfile profile = profile();
        profile.setWorkplaceLimitationDate(LocalDate.parse("2028-10-01"));
        profile.setOrganizationLimitationDate(LocalDate.parse("2030-01-01"));

        List<com.ses.entity.ComplianceFinding> stored = new ArrayList<>();
        lenient().when(findingMapper.selectList(any())).thenAnswer(invocation -> new ArrayList<>(stored));
        lenient().when(findingMapper.insert(any(com.ses.entity.ComplianceFinding.class)))
                .thenAnswer(invocation -> {
                    stored.add(invocation.getArgument(0));
                    return 1;
                });
        lenient().when(findingMapper.updateById(any(com.ses.entity.ComplianceFinding.class))).thenReturn(1);
        ComplianceFindingStore store = new ComplianceFindingStore(findingMapper);

        store.sync(2L, rule.evaluate(contract(), context(profile, assessment())));
        assertThat(stored).hasSize(1);
        assertThat(stored.get(0).getStatus()).isEqualTo("OPEN");
        assertThat(stored.get(0).getDueDate()).isEqualTo(LocalDate.parse("2029-12-01"));

        // 計算が変わって再実行すると、同じ指摘の日付が新しい計算に変わる
        LimitationAssessmentDto recalculated = assessment();
        recalculated.setOrganizationDate(LocalDate.parse("2029-06-01"));
        store.sync(2L, rule.evaluate(contract(), context(profile, recalculated)));
        assertThat(stored).hasSize(1);
        assertThat(stored.get(0).getDueDate()).isEqualTo(LocalDate.parse("2029-06-01"));

        // 手入力を直して再実行すると解決済みになる
        profile.setOrganizationLimitationDate(LocalDate.parse("2029-06-01"));
        store.sync(2L, rule.evaluate(contract(), context(profile, recalculated)));
        assertThat(stored.get(0).getStatus()).isEqualTo("RESOLVED");
    }

    @Test
    void 未算定の指摘には計算した日付が期限として付く() {
        List<ComplianceFinding> findings = rule.evaluate(contract(), context(profile(), assessment()));
        assertThat(findings).extracting(ComplianceFinding::getCode)
                .containsExactlyInAnyOrder("MISSING_WORKPLACE_LIMITATION_DATE",
                        "MISSING_ORGANIZATION_LIMITATION_DATE");
        assertThat(findings).extracting(ComplianceFinding::getDueDate)
                .containsExactlyInAnyOrder(LocalDate.parse("2028-10-01"), LocalDate.parse("2029-12-01"));
        when(systemConfigService.getString(anyString(), eq("true"))).thenReturn("true");
    }
}
