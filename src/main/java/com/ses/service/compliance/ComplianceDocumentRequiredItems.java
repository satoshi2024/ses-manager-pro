package com.ses.service.compliance;

import com.ses.entity.ContractComplianceSnapshot;
import com.ses.entity.ContractComplianceWorkerSnapshot;
import com.ses.entity.EngineerDispatchEmployment;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * 法定帳票の必須項目（#1024の3帳票と、#1023の派遣元管理台帳21項目）。
 * 必須の項目が空なら本番用を作らず、不足した項目名を出す。プレビューは作れる。
 * 値が無い項目を推測で埋めない。待遇明示書（#1026）は対象外。
 * 台帳の記録（苦情・訓練・相談・雇用安定措置）が無いことは不足にしない
 * （該当なし・未実施として出す）。
 *
 * <p>返すのは文言keyの列で、エラー表示時に利用者の言語の項目名へ解決する
 * （SafeErrorPolicy）。項目名の日本語は法令の言い方を正とする。</p>
 */
public final class ComplianceDocumentRequiredItems {

    private ComplianceDocumentRequiredItems() {
    }

    /** 不足している必須項目の文言key（重複なし、帳票の並び順）。 */
    public static List<String> missing(String documentType, ContractComplianceSnapshot s,
                                       ContractComplianceWorkerSnapshot worker,
                                       String engineerName) {
        LinkedHashSet<String> missing = new LinkedHashSet<>();
        if (s == null) {
            missing.add("cpp.title");
            return List.copyOf(missing);
        }
        boolean notice = ComplianceDocumentGenerator.TYPE_DISPATCH_NOTICE.equals(documentType);
        boolean employment = ComplianceDocumentGenerator.TYPE_EMPLOYMENT_CONDITIONS.equals(documentType);
        boolean individual = ComplianceDocumentGenerator.TYPE_INDIVIDUAL_CONTRACT.equals(documentType);
        boolean ledger = ComplianceDocumentGenerator.TYPE_DISPATCH_LEDGER.equals(documentType);
        if (!notice && !employment && !individual && !ledger) {
            return List.of();
        }
        if (ledger) {
            return missingLedger(s, worker, engineerName);
        }

        if (individual) {
            require(missing, "doc.contractNo", s.getContractNo());
            if (s.getContractDate() == null) {
                missing.add("doc.contractDate");
            }
        }
        // 当事者（派遣先の会社名と就業場所は分けて出す）
        require(missing, "doc.customerName", s.getCustomerName());
        require(missing, "doc.party.name", s.getPartyName());
        require(missing, "doc.party.address", s.getPartyAddress());
        require(missing, "doc.party.representative", s.getPartyRepresentative());
        require(missing, "doc.dispatchOfficeName", s.getDispatchOfficeName());
        require(missing, "doc.dispatchLicenseNumber", s.getDispatchLicenseNumber());
        require(missing, "doc.workplaceName", s.getWorkplaceName());
        require(missing, "doc.workplaceAddress", s.getWorkplaceAddress());
        require(missing, "doc.workplacePhone", s.getWorkplacePhone());
        require(missing, "doc.organizationUnit", s.getOrganizationUnit());
        require(missing, "doc.organizationHeadTitle", s.getOrganizationHeadTitle());

        // 派遣労働者（通知書・明示書）
        if (notice || employment) {
            String workerName = worker != null && !isBlank(worker.getWorkerName())
                    ? worker.getWorkerName() : engineerName;
            require(missing, "doc.workerName", workerName);
        }
        if (notice) {
            if (worker == null) {
                missing.add("doc.workerGender");
                missing.add("doc.workerAgeBand");
                missing.add("doc.workerEmploymentTerm");
                missing.add("doc.workerOver60");
            } else {
                require(missing, "doc.workerGender", worker.getGender());
                require(missing, "doc.workerAgeBand", worker.getAgeBand());
                require(missing, "doc.workerEmploymentTerm", worker.getEmploymentTermType());
                if (worker.getEmploymentFrom() == null) {
                    missing.add("doc.workerEmploymentPeriod");
                }
                if (EngineerDispatchEmployment.TERM_FIXED_TERM.equals(worker.getEmploymentTermType())
                        && worker.getEmploymentTo() == null) {
                    missing.add("doc.workerEmploymentPeriod");
                }
                if (worker.getAgeOver60Flag() == null) {
                    missing.add("doc.workerOver60");
                }
            }
            if (s.getAgreementTargetFlag() == null) {
                missing.add("cpp.agreementTargetFlag");
            }
        }

        // 業務・期間
        require(missing, "cpp.workDescription", s.getWorkDescription());
        if (employment || individual) {
            require(missing, "cpp.responsibilityLevel", s.getResponsibilityLevel());
            require(missing, "cpp.responsibilityDetail", s.getResponsibilityDetail());
            if (s.getStatutoryJobFlag() == null) {
                missing.add("cpp.statutoryJobFlag");
            } else if (Integer.valueOf(1).equals(s.getStatutoryJobFlag())) {
                require(missing, "cpp.statutoryJobReference", s.getStatutoryJobReference());
            }
        }
        if (s.getDispatchFrom() == null || s.getDispatchTo() == null) {
            missing.add("doc.period");
        }
        if (individual && s.getDispatchHeadcount() == null) {
            missing.add("cpp.dispatchHeadcount");
        }

        // 就業時間・休憩・時間外
        if (s.getWorkStartMinute() == null) {
            missing.add("cpp.workStartMinute");
        }
        if (s.getWorkEndMinute() == null) {
            missing.add("cpp.workEndMinute");
        }
        if (isBlank(s.getBreakDetailsSnapshot())
                || ("なし".equals(s.getBreakDetailsSnapshot().trim()) && workSpanMinutes(s) > 360)) {
            missing.add("doc.breakDetails");
        }
        require(missing, "cpp.workDayCode", s.getWorkDayCode());
        if (employment || individual) {
            require(missing, "cpp.holidayCalendarCode", s.getHolidayCalendarCode());
        }
        if (s.getOvertimeDailyLimit() == null) {
            missing.add("cpp.overtimeDailyLimit");
        }
        if (s.getOvertimeMonthlyLimit() == null) {
            missing.add("cpp.overtimeMonthlyLimit");
        }
        if (s.getOvertimeYearlyLimit() == null) {
            missing.add("cpp.overtimeYearlyLimit");
        }

        // 指揮命令者・責任者（部署・役職・氏名・電話）
        require(missing, "cpp.commandPersonName", s.getCommandPersonName());
        require(missing, "cpp.commandPersonDepartment", s.getCommandPersonDepartment());
        require(missing, "cpp.commandPersonTitle", s.getCommandPersonTitle());
        require(missing, "cpp.clientResponsibleName", s.getClientResponsibleName());
        require(missing, "cpp.clientResponsibleDepartment", s.getClientResponsibleDepartment());
        require(missing, "cpp.clientResponsibleTitle", s.getClientResponsibleTitle());
        require(missing, "cpp.clientResponsiblePhone", s.getClientResponsiblePhone());
        require(missing, "cpp.dispatchResponsibleName", s.getDispatchResponsibleName());
        require(missing, "cpp.dispatchResponsibleDepartment", s.getDispatchResponsibleDepartment());
        require(missing, "cpp.dispatchResponsibleTitle", s.getDispatchResponsibleTitle());
        require(missing, "cpp.dispatchResponsiblePhone", s.getDispatchResponsiblePhone());

        if (employment || individual) {
            // 安全衛生・苦情・解除時措置・紛争防止
            require(missing, "cpp.safetyResponsibilityDetail", s.getSafetyResponsibilityDetail());
            require(missing, "cpp.safetyRuleReference", s.getSafetyRuleReference());
            require(missing, "cpp.sourceComplaintContactName", s.getSourceComplaintContactName());
            require(missing, "cpp.sourceComplaintContactDepartment",
                    s.getSourceComplaintContactDepartment());
            require(missing, "cpp.sourceComplaintContactTitle", s.getSourceComplaintContactTitle());
            require(missing, "cpp.sourceComplaintContactPhone", s.getSourceComplaintContactPhone());
            require(missing, "cpp.clientComplaintContactName", s.getClientComplaintContactName());
            require(missing, "cpp.clientComplaintContactDepartment",
                    s.getClientComplaintContactDepartment());
            require(missing, "cpp.clientComplaintContactTitle", s.getClientComplaintContactTitle());
            require(missing, "cpp.clientComplaintContactPhone", s.getClientComplaintContactPhone());
            require(missing, "cpp.complaintHandlingDetail", s.getComplaintHandlingDetail());
            require(missing, "cpp.contractTerminationStabilityDetail",
                    s.getContractTerminationStabilityDetail());
            require(missing, "cpp.disputePreventionDetail", s.getDisputePreventionDetail());

            // 料金・福利厚生・待遇（通知書には出さない）
            if (s.getDispatchFeeAmount() == null) {
                missing.add("cpp.dispatchFeeAmount");
            }
            require(missing, "cpp.dispatchFeeBasis", s.getDispatchFeeBasis());
            require(missing, "cpp.dispatchFeeCurrency", s.getDispatchFeeCurrency());
            require(missing, "cpp.benefitsDetail", s.getBenefitsDetail());
            if (s.getBenefitsProvidedFlag() == null) {
                missing.add("cpp.benefitsProvidedFlag");
            }
            if (s.getAgreementTargetFlag() == null) {
                missing.add("cpp.agreementTargetFlag");
            }
            if (!TreatmentScheme.isKnown(s.getTreatmentScheme())) {
                missing.add("cpp.treatmentScheme");
            }
            require(missing, "cpp.employmentStabilityPreference",
                    s.getEmploymentStabilityPreference());

            // 抵触日（対象外なら理由の根拠）
            if (isExempt(s, worker)) {
                require(missing, "cpp.limitationExemptionBasis", s.getLimitationExemptionBasis());
            } else {
                if (s.getWorkplaceLimitationDate() == null) {
                    missing.add("cpp.workplaceLimitationDate");
                }
                if (s.getOrganizationLimitationDate() == null) {
                    missing.add("cpp.organizationLimitationDate");
                }
            }
        }

        if (individual) {
            if (s.getAgreementTargetOnlyFlag() == null) {
                missing.add("cpp.agreementTargetOnlyFlag");
            }
            if (s.getIndefiniteOrOver60OnlyFlag() == null) {
                missing.add("cpp.indefiniteOrOver60OnlyFlag");
            }
        }

        // 保険3種（届出の有無と、無ければ理由）
        if (notice || employment) {
            requireInsurance(missing, "cpp.healthInsuranceStatus",
                    worker != null ? worker.getHealthInsuranceStatus() : s.getHealthInsuranceStatus(),
                    worker != null ? worker.getHealthInsuranceMissingReason()
                            : s.getHealthInsuranceMissingReason());
            requireInsurance(missing, "cpp.pensionInsuranceStatus",
                    worker != null ? worker.getPensionInsuranceStatus() : s.getPensionInsuranceStatus(),
                    worker != null ? worker.getPensionInsuranceMissingReason()
                            : s.getPensionInsuranceMissingReason());
            requireInsurance(missing, "cpp.employmentInsuranceStatus",
                    worker != null ? worker.getEmploymentInsuranceStatus()
                            : s.getEmploymentInsuranceStatus(),
                    worker != null ? worker.getEmploymentInsuranceMissingReason()
                            : s.getEmploymentInsuranceMissingReason());
        }

        if (notice) {
            require(missing, "doc.notificationDifference", s.getNotificationDifferenceDetail());
        }
        return List.copyOf(new ArrayList<>(missing));
    }

    /**
     * 台帳21項目のうち、値が無ければ本番用を作らない項目（#1023）。
     * 記録の有無（項目12・18〜21）と紹介予定派遣（項目13、行わない）は不足にしない。
     */
    private static List<String> missingLedger(ContractComplianceSnapshot s,
                                              ContractComplianceWorkerSnapshot worker,
                                              String engineerName) {
        LinkedHashSet<String> missing = new LinkedHashSet<>();
        // 冒頭と項目5〜7: 派遣元事業所・許可番号・派遣先・事業所・組織単位
        require(missing, "doc.party.name", s.getPartyName());
        require(missing, "doc.dispatchOfficeName", s.getDispatchOfficeName());
        require(missing, "doc.dispatchLicenseNumber", s.getDispatchLicenseNumber());
        require(missing, "doc.customerName", s.getCustomerName());
        require(missing, "doc.workplaceName", s.getWorkplaceName());
        require(missing, "doc.workplaceAddress", s.getWorkplaceAddress());
        if (isBlank(s.getOrganizationUnit()) && isBlank(s.getWorkplaceDepartment())) {
            missing.add("doc.organizationUnit");
        }
        // 項目1〜4: 氏名・協定対象・無期／有期と契約期間・60歳以上
        String workerName = worker != null && !isBlank(worker.getWorkerName())
                ? worker.getWorkerName() : engineerName;
        require(missing, "doc.workerName", workerName);
        if (s.getAgreementTargetFlag() == null) {
            missing.add("cpp.agreementTargetFlag");
        }
        if (worker == null) {
            missing.add("doc.workerEmploymentTerm");
            missing.add("doc.workerOver60");
        } else {
            require(missing, "doc.workerEmploymentTerm", worker.getEmploymentTermType());
            if (EngineerDispatchEmployment.TERM_FIXED_TERM.equals(worker.getEmploymentTermType())
                    && (worker.getEmploymentFrom() == null || worker.getEmploymentTo() == null)) {
                missing.add("doc.workerEmploymentPeriod");
            }
            if (worker.getAgeOver60Flag() == null) {
                missing.add("doc.workerOver60");
            }
        }
        // 項目8〜11: 期間・就業日・始業終業・休憩・業務・責任の程度
        if (s.getDispatchFrom() == null || s.getDispatchTo() == null) {
            missing.add("doc.period");
        }
        require(missing, "cpp.workDayCode", s.getWorkDayCode());
        if (s.getWorkStartMinute() == null) {
            missing.add("cpp.workStartMinute");
        }
        if (s.getWorkEndMinute() == null) {
            missing.add("cpp.workEndMinute");
        }
        if (isBlank(s.getBreakDetailsSnapshot())
                || ("なし".equals(s.getBreakDetailsSnapshot().trim()) && workSpanMinutes(s) > 360)) {
            missing.add("doc.breakDetails");
        }
        require(missing, "cpp.workDescription", s.getWorkDescription());
        if (s.getStatutoryJobFlag() == null) {
            missing.add("cpp.statutoryJobFlag");
        } else if (Integer.valueOf(1).equals(s.getStatutoryJobFlag())) {
            require(missing, "cpp.statutoryJobReference", s.getStatutoryJobReference());
        }
        require(missing, "cpp.responsibilityLevel", s.getResponsibilityLevel());
        require(missing, "cpp.responsibilityDetail", s.getResponsibilityDetail());
        // 指揮命令者の役職と、派遣先の苦情の申出先の電話（ほかの帳票と同じく必須。#1272 HB-47）
        require(missing, "cpp.commandPersonTitle", s.getCommandPersonTitle());
        require(missing, "cpp.clientComplaintContactPhone", s.getClientComplaintContactPhone());
        // 項目14: 両責任者（部署・役職・氏名・電話）
        require(missing, "cpp.dispatchResponsibleName", s.getDispatchResponsibleName());
        require(missing, "cpp.dispatchResponsibleDepartment", s.getDispatchResponsibleDepartment());
        require(missing, "cpp.dispatchResponsibleTitle", s.getDispatchResponsibleTitle());
        require(missing, "cpp.dispatchResponsiblePhone", s.getDispatchResponsiblePhone());
        require(missing, "cpp.clientResponsibleName", s.getClientResponsibleName());
        require(missing, "cpp.clientResponsibleDepartment", s.getClientResponsibleDepartment());
        require(missing, "cpp.clientResponsibleTitle", s.getClientResponsibleTitle());
        require(missing, "cpp.clientResponsiblePhone", s.getClientResponsiblePhone());
        // 項目15: 時間外（日・月・年）と就業日以外の就業の定め
        if (s.getOvertimeDailyLimit() == null) {
            missing.add("cpp.overtimeDailyLimit");
        }
        if (s.getOvertimeMonthlyLimit() == null) {
            missing.add("cpp.overtimeMonthlyLimit");
        }
        if (s.getOvertimeYearlyLimit() == null) {
            missing.add("cpp.overtimeYearlyLimit");
        }
        require(missing, "cpp.holidayWorkDetail", s.getHolidayWorkDetail());
        // 項目16: 対象外なら根拠、対象なら抵触日
        if (isExempt(s, worker)) {
            if (LimitationExemptionType.fromCode(s.getLimitationExemptionType()) != null) {
                require(missing, "cpp.limitationExemptionBasis", s.getLimitationExemptionBasis());
            }
        } else {
            if (s.getWorkplaceLimitationDate() == null) {
                missing.add("cpp.workplaceLimitationDate");
            }
            if (s.getOrganizationLimitationDate() == null) {
                missing.add("cpp.organizationLimitationDate");
            }
        }
        // 項目17: 保険3種（届出の有無と、無ければ理由）
        requireInsurance(missing, "cpp.healthInsuranceStatus",
                worker != null ? worker.getHealthInsuranceStatus() : s.getHealthInsuranceStatus(),
                worker != null ? worker.getHealthInsuranceMissingReason()
                        : s.getHealthInsuranceMissingReason());
        requireInsurance(missing, "cpp.pensionInsuranceStatus",
                worker != null ? worker.getPensionInsuranceStatus() : s.getPensionInsuranceStatus(),
                worker != null ? worker.getPensionInsuranceMissingReason()
                        : s.getPensionInsuranceMissingReason());
        requireInsurance(missing, "cpp.employmentInsuranceStatus",
                worker != null ? worker.getEmploymentInsuranceStatus()
                        : s.getEmploymentInsuranceStatus(),
                worker != null ? worker.getEmploymentInsuranceMissingReason()
                        : s.getEmploymentInsuranceMissingReason());
        return List.copyOf(new ArrayList<>(missing));
    }

    /** 期間制限の対象外か（理由コード、または無期・60歳以上の自動判定）。 */
    static boolean isExempt(ContractComplianceSnapshot s,
                            ContractComplianceWorkerSnapshot worker) {
        if (LimitationExemptionType.fromCode(s.getLimitationExemptionType()) != null) {
            return true;
        }
        return worker != null
                && (Integer.valueOf(1).equals(worker.getIndefiniteWorkerFlag())
                || Integer.valueOf(1).equals(worker.getAgeOver60Flag()));
    }

    private static void requireInsurance(LinkedHashSet<String> missing, String labelKey,
                                         String status, String missingReason) {
        if (!InsuranceSubmissionStatus.isKnown(status)) {
            // 自由入力の旧値は提出済みとも未提出とも決めず、選び直しを求める。
            missing.add(labelKey);
            return;
        }
        if (InsuranceSubmissionStatus.NOT_SUBMITTED.equals(status) && isBlank(missingReason)) {
            missing.add(labelKey);
        }
    }

    private static int workSpanMinutes(ContractComplianceSnapshot s) {
        if (s.getWorkStartMinute() == null || s.getWorkEndMinute() == null) {
            return 0;
        }
        if (Integer.valueOf(1).equals(s.getWorkSpanNextDayFlag())) {
            return s.getWorkEndMinute() + 1440 - s.getWorkStartMinute();
        }
        int span = s.getWorkEndMinute() - s.getWorkStartMinute();
        return span <= 0 ? span + 1440 : span;
    }

    private static void require(LinkedHashSet<String> missing, String labelKey, String value) {
        if (isBlank(value)) {
            missing.add(labelKey);
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
