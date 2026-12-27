package com.ses.service.compliance;

import com.ses.entity.ContractComplianceProfile;
import com.ses.entity.DocumentDelivery;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerDispatchEmployment;
import com.ses.entity.ClientTreatmentInfo;
import com.ses.entity.LaborAgreement;
import com.ses.entity.WorkRecordDaily;

import java.util.List;

/**
 * rule評価の読み取り専用context（純データ）。
 * 既存4 ruleに必要なBP tier、新ruleに必要なprofile/delivery/work record/契約chainを保持する。
 * organizationUnitは就業事業所マスタ（m_workplace.organization_unit）からengineが解決する。
 * サービス依存は各ruleが自前で注入する（AbstractComplianceRule）。
 */
public class ComplianceRuleContext {

    /** 既存4 rule用のBP支払階層（maxLayer） */
    private final int maxLayer;
    private final ContractComplianceProfile profile;
    private final List<DocumentDelivery> deliveries;
    private final List<WorkRecordDaily> workRecordDailies;
    private final List<LimitationDateCalculator.ChainContract> contractChain;
    private final String organizationUnit;
    /** 派遣労働者（氏名・性別・生年月日）。MISSING_WORKER_EMPLOYMENT 用（#1021）。 */
    private final Engineer engineer;
    /** 要員の雇用条件の履歴（派遣期間に有効な行は rule 側で選ぶ）。 */
    private final List<EngineerDispatchEmployment> dispatchEmployments;
    /** 契約が選択した労使協定（#1026）。 */
    private final LaborAgreement laborAgreement;

    /** 使う労使協定の一般賃金の年度ごとの確認（#1519）。 */
    private final List<com.ses.entity.LaborAgreementWageCheck> laborAgreementWageChecks;
    /** 派遣先からの待遇情報（#1026）。 */
    private final List<ClientTreatmentInfo> clientTreatmentInfos;
    /** 抵触日の判定（#1025）。未注入の経路ではnull。 */
    private final com.ses.dto.compliance.LimitationAssessmentDto limitationAssessment;

    /** 最後に交付した派遣先通知書の worker snapshot（#1518）。交付が無ければnull。 */
    private final com.ses.entity.ContractComplianceWorkerSnapshot deliveredNoticeWorker;

    private ComplianceRuleContext(Builder builder) {
        this.maxLayer = builder.maxLayer;
        this.profile = builder.profile;
        this.deliveries = builder.deliveries;
        this.workRecordDailies = builder.workRecordDailies;
        this.contractChain = builder.contractChain;
        this.organizationUnit = builder.organizationUnit;
        this.engineer = builder.engineer;
        this.dispatchEmployments = builder.dispatchEmployments;
        this.laborAgreement = builder.laborAgreement;
        this.laborAgreementWageChecks = List.copyOf(builder.laborAgreementWageChecks);
        this.clientTreatmentInfos = builder.clientTreatmentInfos;
        this.limitationAssessment = builder.limitationAssessment;
        this.deliveredNoticeWorker = builder.deliveredNoticeWorker;
    }

    public int maxLayer() {
        return maxLayer;
    }

    public ContractComplianceProfile profile() {
        return profile;
    }

    public List<DocumentDelivery> deliveries() {
        return deliveries;
    }

    public List<WorkRecordDaily> workRecordDailies() {
        return workRecordDailies;
    }

    public List<LimitationDateCalculator.ChainContract> contractChain() {
        return contractChain;
    }

    public String organizationUnit() {
        return organizationUnit;
    }

    public Engineer engineer() {
        return engineer;
    }

    public List<EngineerDispatchEmployment> dispatchEmployments() {
        return dispatchEmployments;
    }

    public LaborAgreement laborAgreement() {
        return laborAgreement;
    }

    public List<com.ses.entity.LaborAgreementWageCheck> laborAgreementWageChecks() {
        return laborAgreementWageChecks;
    }

    public List<ClientTreatmentInfo> clientTreatmentInfos() {
        return clientTreatmentInfos;
    }

    public com.ses.dto.compliance.LimitationAssessmentDto limitationAssessment() {
        return limitationAssessment;
    }

    public com.ses.entity.ContractComplianceWorkerSnapshot deliveredNoticeWorker() {
        return deliveredNoticeWorker;
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private int maxLayer;
        private ContractComplianceProfile profile;
        private List<DocumentDelivery> deliveries = List.of();
        private List<WorkRecordDaily> workRecordDailies = List.of();
        private List<LimitationDateCalculator.ChainContract> contractChain = List.of();
        private String organizationUnit;
        private Engineer engineer;
        private List<EngineerDispatchEmployment> dispatchEmployments = List.of();
        private LaborAgreement laborAgreement;
        private List<com.ses.entity.LaborAgreementWageCheck> laborAgreementWageChecks = List.of();
        private List<ClientTreatmentInfo> clientTreatmentInfos = List.of();
        private com.ses.dto.compliance.LimitationAssessmentDto limitationAssessment;
        private com.ses.entity.ContractComplianceWorkerSnapshot deliveredNoticeWorker;

        public Builder deliveredNoticeWorker(
                com.ses.entity.ContractComplianceWorkerSnapshot deliveredNoticeWorker) {
            this.deliveredNoticeWorker = deliveredNoticeWorker;
            return this;
        }

        public Builder maxLayer(int maxLayer) {
            this.maxLayer = maxLayer;
            return this;
        }

        public Builder profile(ContractComplianceProfile profile) {
            this.profile = profile;
            return this;
        }

        public Builder deliveries(List<DocumentDelivery> deliveries) {
            this.deliveries = deliveries == null ? List.of() : deliveries;
            return this;
        }

        public Builder workRecordDailies(List<WorkRecordDaily> workRecordDailies) {
            this.workRecordDailies = workRecordDailies == null ? List.of() : workRecordDailies;
            return this;
        }

        public Builder contractChain(List<LimitationDateCalculator.ChainContract> contractChain) {
            this.contractChain = contractChain == null ? List.of() : contractChain;
            return this;
        }

        public Builder organizationUnit(String organizationUnit) {
            this.organizationUnit = organizationUnit;
            return this;
        }

        public Builder engineer(Engineer engineer) {
            this.engineer = engineer;
            return this;
        }

        public Builder dispatchEmployments(List<EngineerDispatchEmployment> dispatchEmployments) {
            this.dispatchEmployments = dispatchEmployments == null ? List.of() : dispatchEmployments;
            return this;
        }

        public Builder laborAgreementWageChecks(
                List<com.ses.entity.LaborAgreementWageCheck> laborAgreementWageChecks) {
            this.laborAgreementWageChecks =
                    laborAgreementWageChecks == null ? List.of() : laborAgreementWageChecks;
            return this;
        }

        public Builder laborAgreement(LaborAgreement laborAgreement) {
            this.laborAgreement = laborAgreement;
            return this;
        }

        public Builder clientTreatmentInfos(List<ClientTreatmentInfo> clientTreatmentInfos) {
            this.clientTreatmentInfos = clientTreatmentInfos == null ? List.of() : clientTreatmentInfos;
            return this;
        }

        public Builder limitationAssessment(com.ses.dto.compliance.LimitationAssessmentDto limitationAssessment) {
            this.limitationAssessment = limitationAssessment;
            return this;
        }

        public ComplianceRuleContext build() {
            return new ComplianceRuleContext(this);
        }
    }
}
