package com.ses.service.compliance;

import com.ses.dto.compliance.ComplianceFinding;
import com.ses.entity.ClientTreatmentInfo;
import com.ses.entity.Contract;
import com.ses.entity.ContractComplianceProfile;
import com.ses.entity.LaborAgreement;
import com.ses.service.SystemConfigService;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * 均等・均衡待遇の指摘（#1026）。
 * - 期限切れ・無効な協定を使う派遣契約
 * - 一般賃金の年度が前年度の協定を使う派遣契約（注意。金額の自動比較はしない）
 * - 派遣の開始日を迎えても派遣先からの待遇情報が無い契約
 *   （登録すると解決する）
 * - 派遣の開始日を迎えても派遣時の待遇明示書を渡していない契約
 */
@Component
public class TreatmentComplianceRule extends AbstractComplianceRule {

    public static final String CODE_AGREEMENT_EXPIRED = "LABOR_AGREEMENT_EXPIRED";
    public static final String CODE_WAGE_YEAR_STALE = "LABOR_AGREEMENT_WAGE_YEAR_STALE";
    public static final String CODE_WAGE_BELOW = "LABOR_AGREEMENT_WAGE_BELOW";
    public static final String CODE_CLIENT_INFO_MISSING = "CLIENT_TREATMENT_INFO_MISSING";
    public static final String CODE_STATEMENT_MISSING = "DISPATCH_TREATMENT_STATEMENT_MISSING";

    public TreatmentComplianceRule(SystemConfigService systemConfigService, MessageSource messageSource) {
        super(systemConfigService, messageSource);
    }

    @Override
    public String code() {
        return "TREATMENT_COMPLIANCE";
    }

    @Override
    public boolean appliesTo(Contract contract) {
        return "派遣".equals(contract.getContractType());
    }

    @Override
    protected List<ComplianceFinding> evaluateEnabled(Contract contract, ComplianceRuleContext context) {
        List<ComplianceFinding> findings = new ArrayList<>();
        LocalDate today = LocalDate.now();
        ContractComplianceProfile profile = context.profile();
        LaborAgreement agreement = context.laborAgreement();

        if (profile != null && profile.getLaborAgreementId() != null) {
            if (agreement == null
                    || !LaborAgreement.STATUS_ACTIVE.equals(agreement.getStatus())
                    || agreement.getValidTo() == null
                    || agreement.getValidTo().isBefore(today)) {
                findings.add(finding(context, CODE_AGREEMENT_EXPIRED, contract.getId(),
                        "AGREEMENT:" + profile.getLaborAgreementId(),
                        agreement == null ? null : agreement.getValidTo()));
            } else {
                addWageYearFinding(findings, contract, context, agreement, today);
            }
        }

        LocalDate dispatchStart = profile != null && profile.getDispatchPeriodStart() != null
                ? profile.getDispatchPeriodStart() : contract.getStartDate();
        if (dispatchStart != null && !dispatchStart.isAfter(today)) {
            List<ClientTreatmentInfo> infos = context.clientTreatmentInfos();
            if (infos == null || infos.isEmpty()) {
                findings.add(finding(context, CODE_CLIENT_INFO_MISSING, contract.getId(),
                        "CLIENT_TREATMENT_INFO", dispatchStart));
            }
            boolean delivered = context.deliveries().stream()
                    .anyMatch(d -> ComplianceDocumentGenerator.TYPE_DISPATCH_TREATMENT
                            .equals(d.getDocumentType())
                            && "DELIVERED".equals(d.getDeliveryStatus()));
            if (!delivered) {
                findings.add(finding(context, CODE_STATEMENT_MISSING, contract.getId(),
                        "DOC:" + ComplianceDocumentGenerator.TYPE_DISPATCH_TREATMENT, dispatchStart));
            }
        }
        return findings;
    }

    /**
     * 一般賃金の年度の指摘（#1519）。協定の年度の欄ではなく年度ごとの確認の記録で決める。
     * 今の年度が未確認（確認書が無い場合を含む）なら確認を、下回ると記録されていれば締結し直しを促す。
     * 次の年度を下回ると分かったときは、4月1日を待たずに出す。期限は適用の前日の3月31日。
     */
    private void addWageYearFinding(List<ComplianceFinding> findings, Contract contract,
                                    ComplianceRuleContext context, LaborAgreement agreement, LocalDate today) {
        int currentYear = TreatmentAccess.currentFiscalYear(today);
        LaborAgreementWageYear.Status current = LaborAgreementWageYear.statusOf(
                agreement, context.laborAgreementWageChecks(), currentYear);
        LocalDate nextApril1 = LaborAgreementWageYear.nextApril1(today);
        if (current == LaborAgreementWageYear.Status.BELOW) {
            findings.add(finding(context, CODE_WAGE_BELOW, contract.getId(),
                    "AGREEMENT:" + agreement.getId() + ":" + currentYear,
                    LocalDate.of(currentYear, 3, 31), String.valueOf(currentYear)));
        } else if (current != LaborAgreementWageYear.Status.CONFIRMED) {
            findings.add(finding(context, CODE_WAGE_YEAR_STALE, contract.getId(),
                    "AGREEMENT:" + agreement.getId() + ":" + currentYear,
                    LocalDate.of(currentYear, 4, 1), String.valueOf(currentYear)));
        }
        if (current != LaborAgreementWageYear.Status.BELOW
                && LaborAgreementWageYear.spansNextApril1(agreement, today)
                && LaborAgreementWageYear.statusOf(agreement, context.laborAgreementWageChecks(),
                        nextApril1.getYear()) == LaborAgreementWageYear.Status.BELOW) {
            findings.add(finding(context, CODE_WAGE_BELOW, contract.getId(),
                    "AGREEMENT:" + agreement.getId() + ":" + nextApril1.getYear(),
                    nextApril1.minusDays(1), String.valueOf(nextApril1.getYear())));
        }
    }
}
