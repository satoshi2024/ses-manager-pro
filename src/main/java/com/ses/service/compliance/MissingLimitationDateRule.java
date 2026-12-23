package com.ses.service.compliance;

import com.ses.dto.compliance.ComplianceFinding;
import com.ses.dto.compliance.LimitationAssessmentDto;
import com.ses.service.SystemConfigService;
import com.ses.entity.Contract;
import com.ses.entity.ContractComplianceProfile;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 抵触日の指摘（#1025 HK-06）。
 * - 未算定: 手入力の抵触日が無い（NULLは「抵触日なし」ではない）。計算した日付を期限に添える。
 * - LIMITATION_DATE_MISMATCH: 手入力が計算（事業所は派遣先の通知、無ければ参考値）より遅い。
 *   直して再実行すると解決済みになる（ComplianceFindingStoreの同期）。
 * - 期間制限の対象外（無期・60歳以上・根拠のある選択）には未算定の指摘を出さない。
 * 判定は LimitationDateService が作った assessment を使う。assessmentが無い旧経路では
 * LimitationDateCalculator の計算だけに落とす。
 */
@Component
public class MissingLimitationDateRule extends AbstractComplianceRule {

    public static final String CODE_WORKPLACE = "MISSING_WORKPLACE_LIMITATION_DATE";
    public static final String CODE_ORGANIZATION = "MISSING_ORGANIZATION_LIMITATION_DATE";
    public static final String CODE_MISMATCH = "LIMITATION_DATE_MISMATCH";

    private final LimitationDateCalculator limitationDateCalculator;

    public MissingLimitationDateRule(SystemConfigService systemConfigService, MessageSource messageSource,
                                     LimitationDateCalculator limitationDateCalculator) {
        super(systemConfigService, messageSource);
        this.limitationDateCalculator = limitationDateCalculator;
    }

    @Override
    public String code() {
        return CODE_WORKPLACE;
    }

    @Override
    public boolean appliesTo(Contract contract) {
        return "派遣".equals(contract.getContractType());
    }

    @Override
    protected List<ComplianceFinding> evaluateEnabled(Contract contract, ComplianceRuleContext context) {
        ContractComplianceProfile profile = context.profile();
        LimitationAssessmentDto assessment = context.limitationAssessment();
        List<ComplianceFinding> findings = new ArrayList<>();
        if (assessment != null) {
            if (assessment.isExempt()) {
                return findings;
            }
            addFindings(findings, context, contract, profile,
                    assessment.getWorkplaceDate(), assessment.getOrganizationDate());
            return findings;
        }
        // 旧経路（assessment未注入のテストslice等）: 対象外の手入力だけでも未算定は出さない。
        if (profile != null
                && LimitationExemptionType.fromCode(profile.getLimitationExemptionType()) != null
                && profile.getLimitationExemptionBasis() != null
                && !profile.getLimitationExemptionBasis().isBlank()) {
            return findings;
        }
        Long workplaceId = profile != null ? profile.getWorkplaceId() : null;
        LimitationDateCalculator.LimitationDates computed = limitationDateCalculator.compute(
                contract.getStartDate(), workplaceId, context.organizationUnit(),
                context.contractChain());
        addFindings(findings, context, contract, profile,
                computed != null ? computed.workplaceDate() : null,
                computed != null ? computed.organizationDate() : null);
        return findings;
    }

    private void addFindings(List<ComplianceFinding> findings, ComplianceRuleContext context,
                             Contract contract, ContractComplianceProfile profile,
                             java.time.LocalDate computedWorkplace,
                             java.time.LocalDate computedOrganization) {
        Long workplaceId = profile != null ? profile.getWorkplaceId() : null;
        if (profile == null || profile.getWorkplaceLimitationDate() == null) {
            String fingerprint = "workplace:" + (workplaceId != null
                    ? workplaceId : contract.getCustomerId());
            findings.add(finding(context, CODE_WORKPLACE, contract.getId(), fingerprint,
                    computedWorkplace));
        } else if (computedWorkplace != null
                && profile.getWorkplaceLimitationDate().isAfter(computedWorkplace)) {
            findings.add(finding(context, CODE_MISMATCH, contract.getId(),
                    "workplace:" + (workplaceId != null ? workplaceId : contract.getCustomerId()),
                    computedWorkplace));
        }
        if (profile == null || profile.getOrganizationLimitationDate() == null) {
            String fingerprint = "org:" + (profile != null && profile.getWorkplaceUnitId() != null
                    ? profile.getWorkplaceUnitId()
                    : (context.organizationUnit() != null ? context.organizationUnit() : "unknown"));
            findings.add(finding(context, CODE_ORGANIZATION, contract.getId(), fingerprint,
                    computedOrganization));
        } else if (computedOrganization != null
                && profile.getOrganizationLimitationDate().isAfter(computedOrganization)) {
            findings.add(finding(context, CODE_MISMATCH, contract.getId(),
                    "org:" + (profile.getWorkplaceUnitId() != null
                            ? profile.getWorkplaceUnitId()
                            : (context.organizationUnit() != null ? context.organizationUnit() : "unknown")),
                    computedOrganization));
        }
    }
}
