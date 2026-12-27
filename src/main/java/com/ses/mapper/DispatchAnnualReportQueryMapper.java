package com.ses.mapper;

import lombok.Data;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * 事業報告書（様式第11号）の集計用クエリ（#1028）。
 * 母集団は「派遣契約（contract_type='派遣'）で、契約のprofileが対象の
 * 派遣元事業所を指すもの」。関係派遣先の割合だけは事業主単位のため
 * 事業所を問わず全部の派遣契約を数える。
 */
@Mapper
public interface DispatchAnnualReportQueryMapper {

    /** 派遣契約1件（profile・顧客・要員付き）。 */
    @Data
    class ContractRow {
        private Long contractId;
        private String contractNo;
        /** 契約の状態（準備中・稼動中・終了・解約）。 */
        private String contractStatus;
        private Long engineerId;
        private String engineerName;
        private LocalDate birthDate;
        private Long customerId;
        private String customerName;
        private String customerAddress;
        private Integer relatedFlag;
        private LocalDate startDate;
        private LocalDate endDate;
        private LocalDate contractDate;
        private Long workplaceId;
        private String workplaceName;
        private Long workplaceUnitId;
        /** 組織単位の名前（組織単位の登録、無ければ就業事業所の旧い列）。 */
        private String organizationUnit;
        private String classificationCode;
        private String limitationExemptionType;
        private Integer agreementTargetFlag;
        private String healthInsuranceStatus;
        private String pensionInsuranceStatus;
        private String employmentInsuranceStatus;
    }

    String CONTRACT_COLUMNS =
            "SELECT c.id AS contract_id, c.contract_no, c.status AS contract_status, c.engineer_id, "
            + "e.full_name AS engineer_name, "
            + "e.birth_date, c.customer_id, cu.company_name AS customer_name, cu.address AS customer_address, "
            + "cu.related_dispatch_client_flag AS related_flag, c.start_date, c.end_date, c.contract_date, "
            + "p.workplace_id, w.name AS workplace_name, p.workplace_unit_id, "
            + "COALESCE(wu.name, w.organization_unit) AS organization_unit, "
            + "p.business_classification_code AS classification_code, p.limitation_exemption_type, "
            + "p.agreement_target_flag, p.health_insurance_status, p.pension_insurance_status, "
            + "p.employment_insurance_status "
            + "FROM t_contract c "
            + "JOIN t_contract_compliance_profile p ON p.contract_id = c.id "
            + "AND p.tenant_id = #{tenantId} AND p.deleted_flag = 0 "
            + "LEFT JOIN t_engineer e ON e.id = c.engineer_id AND e.tenant_id = #{tenantId} "
            + "LEFT JOIN m_customer cu ON cu.id = c.customer_id "
            + "LEFT JOIN m_workplace w ON w.id = p.workplace_id AND w.tenant_id = #{tenantId} "
            + "LEFT JOIN m_workplace_unit wu ON wu.id = p.workplace_unit_id AND wu.tenant_id = #{tenantId} "
            + "WHERE c.tenant_id = #{tenantId} AND c.contract_type = '派遣' AND c.deleted_flag = 0 ";

    /** 対象事業所の派遣契約（全部。期間の絞り込みは集計側で行う）。 */
    @Select(CONTRACT_COLUMNS + "AND p.dispatch_office_id = #{officeId} ORDER BY c.start_date, c.id")
    List<ContractRow> selectOfficeContracts(@Param("tenantId") String tenantId,
                                            @Param("officeId") Long officeId);

    /**
     * 派遣元事業所が決まっていない派遣契約（profileが無い、または事業所が未設定）。
     * どの事業所の集計にも入らないため、期間に重なるものは不足として出す。
     */
    @Select("SELECT c.id AS contract_id, c.contract_no, c.status AS contract_status, c.engineer_id, "
            + "e.full_name AS engineer_name, c.customer_id, cu.company_name AS customer_name, "
            + "c.start_date, c.end_date "
            + "FROM t_contract c "
            + "LEFT JOIN t_engineer e ON e.id = c.engineer_id AND e.tenant_id = #{tenantId} "
            + "LEFT JOIN m_customer cu ON cu.id = c.customer_id "
            + "WHERE c.tenant_id = #{tenantId} AND c.contract_type = '派遣' AND c.deleted_flag = 0 "
            + "AND NOT EXISTS (SELECT 1 FROM t_contract_compliance_profile p "
            + "  WHERE p.contract_id = c.id AND p.tenant_id = #{tenantId} AND p.deleted_flag = 0 "
            + "  AND p.dispatch_office_id IS NOT NULL) "
            + "ORDER BY c.start_date, c.id")
    List<ContractRow> selectContractsWithoutOffice(@Param("tenantId") String tenantId);

    /** 事業主単位の派遣契約（関係派遣先の割合用。事業所を問わない）。 */
    @Select(CONTRACT_COLUMNS + "ORDER BY c.start_date, c.id")
    List<ContractRow> selectAllDispatchContracts(@Param("tenantId") String tenantId);

    /** 作業実績1行。 */
    @Data
    class WorkRecordRow {
        private Long id;
        private Long contractId;
        private Long engineerId;
        private String engineerName;
        private Long customerId;
        private String customerName;
        private Integer relatedFlag;
        private String classificationCode;
        private String workMonth;
        private BigDecimal actualHours;
        private BigDecimal billingAmount;
        private String status;
    }

    /** 対象事業所・対象期間の作業実績（状態を問わない）。 */
    @Select("SELECT wr.id, wr.contract_id, c.engineer_id, e.full_name AS engineer_name, "
            + "c.customer_id, cu.company_name AS customer_name, "
            + "cu.related_dispatch_client_flag AS related_flag, "
            + "p.business_classification_code AS classification_code, "
            + "wr.work_month, wr.actual_hours, wr.billing_amount, wr.status "
            + "FROM t_work_record wr "
            + "JOIN t_contract c ON c.id = wr.contract_id AND c.tenant_id = #{tenantId} "
            + "AND c.contract_type = '派遣' AND c.deleted_flag = 0 "
            + "JOIN t_contract_compliance_profile p ON p.contract_id = c.id "
            + "AND p.tenant_id = #{tenantId} AND p.dispatch_office_id = #{officeId} AND p.deleted_flag = 0 "
            + "LEFT JOIN t_engineer e ON e.id = c.engineer_id AND e.tenant_id = #{tenantId} "
            + "LEFT JOIN m_customer cu ON cu.id = c.customer_id "
            + "WHERE wr.work_month BETWEEN #{fromMonth} AND #{toMonth} "
            + "ORDER BY wr.work_month, c.engineer_id, wr.id")
    List<WorkRecordRow> selectWorkRecords(@Param("tenantId") String tenantId,
                                          @Param("officeId") Long officeId,
                                          @Param("fromMonth") String fromMonth,
                                          @Param("toMonth") String toMonth);

    /** 事業主単位の確定済み作業実績（関係派遣先の割合用）。 */
    @Select("SELECT wr.id, wr.contract_id, c.engineer_id, e.full_name AS engineer_name, "
            + "c.customer_id, cu.company_name AS customer_name, "
            + "cu.related_dispatch_client_flag AS related_flag, "
            + "p.business_classification_code AS classification_code, "
            + "wr.work_month, wr.actual_hours, wr.billing_amount, wr.status "
            + "FROM t_work_record wr "
            + "JOIN t_contract c ON c.id = wr.contract_id AND c.tenant_id = #{tenantId} "
            + "AND c.contract_type = '派遣' AND c.deleted_flag = 0 "
            + "JOIN t_contract_compliance_profile p ON p.contract_id = c.id "
            + "AND p.tenant_id = #{tenantId} AND p.deleted_flag = 0 "
            + "LEFT JOIN t_engineer e ON e.id = c.engineer_id AND e.tenant_id = #{tenantId} "
            + "LEFT JOIN m_customer cu ON cu.id = c.customer_id "
            + "WHERE wr.work_month BETWEEN #{fromMonth} AND #{toMonth} AND wr.status = '確定' "
            + "ORDER BY wr.work_month, c.customer_id, wr.id")
    List<WorkRecordRow> selectAllConfirmedWorkRecords(@Param("tenantId") String tenantId,
                                                      @Param("fromMonth") String fromMonth,
                                                      @Param("toMonth") String toMonth);

    /** 賃金月次1行（契約の業務分類付き）。 */
    @Data
    class WageRow {
        private Long id;
        private Long engineerId;
        private Long contractId;
        private String classificationCode;
        private String targetMonth;
        private BigDecimal wageAmount;
        private BigDecimal laborHours;
    }

    /**
     * 対象期間の賃金月次。母集団の決め方はマージン率等の情報提供（#1027）と同じ。
     * 契約を指定した行はその契約が対象事業所の派遣契約のときだけ、指定しない行は
     * 同じ月にその事業所で確定済みの派遣実績がある人だけ。
     */
    @Select("SELECT w.id, w.engineer_id, w.contract_id, "
            + "p.business_classification_code AS classification_code, "
            + "w.target_month, w.wage_amount, w.labor_hours "
            + "FROM t_dispatch_wage_monthly w "
            + "LEFT JOIN t_contract_compliance_profile p ON p.contract_id = w.contract_id "
            + "AND p.tenant_id = #{tenantId} AND p.deleted_flag = 0 "
            + "WHERE w.tenant_id = #{tenantId} AND w.deleted_flag = 0 "
            + "AND w.target_month BETWEEN #{fromMonth} AND #{toMonth} "
            + "AND ("
            + "  (w.contract_id IS NOT NULL AND EXISTS ("
            + "    SELECT 1 FROM t_contract c "
            + "    JOIN t_contract_compliance_profile p2 ON p2.contract_id = c.id "
            + "    WHERE c.id = w.contract_id AND c.tenant_id = #{tenantId} "
            + "    AND c.contract_type = '派遣' AND c.deleted_flag = 0 "
            + "    AND p2.tenant_id = #{tenantId} AND p2.dispatch_office_id = #{officeId} "
            + "    AND p2.deleted_flag = 0))"
            + "  OR (w.contract_id IS NULL AND EXISTS ("
            + "    SELECT 1 FROM t_work_record wr "
            + "    JOIN t_contract c ON c.id = wr.contract_id "
            + "    JOIN t_contract_compliance_profile p3 ON p3.contract_id = c.id "
            + "    WHERE c.engineer_id = w.engineer_id AND wr.work_month = w.target_month "
            + "    AND wr.status = '確定' AND c.tenant_id = #{tenantId} "
            + "    AND c.contract_type = '派遣' AND c.deleted_flag = 0 "
            + "    AND p3.tenant_id = #{tenantId} AND p3.dispatch_office_id = #{officeId} "
            + "    AND p3.deleted_flag = 0))"
            + ") ORDER BY w.target_month, w.engineer_id, w.id")
    List<WageRow> selectWages(@Param("tenantId") String tenantId,
                              @Param("officeId") Long officeId,
                              @Param("fromMonth") String fromMonth,
                              @Param("toMonth") String toMonth);

    /** 記録（訓練・相談・雇用安定措置）の共通行。訂正・取消の解決は集計側で行う。 */
    @Data
    class RecordRow {
        private Long id;
        private Long contractId;
        private Long workerId;
        private String workerName;
        private String eventId;
        private String eventType;
        private String supersedesEventId;
        private LocalDate recordDate;
        private Integer minutes;
        private String content;
        private String method;
        private Integer paidFlag;
        private Integer freeFlag;
        private String category;
        private Integer atHiringFlag;
        private LocalDate requestedOn;
        private String recordKind;
        private LocalDate hearingOn;
        private String measureType;
        private LocalDate implementedOn;
        private Integer clientAccepted;
        private String expectedPeriodBand;
        private String outcome;
    }

    /** 教育訓練の記録（全部。有効な行の解決は集計側）。 */
    @Select("SELECT t.id, t.contract_id, t.worker_id, e.full_name AS worker_name, t.event_id, "
            + "t.event_type, t.supersedes_event_id, t.training_date AS record_date, t.minutes, "
            + "t.content, t.method, t.paid_flag, t.free_flag, t.category, t.at_hiring_flag "
            + "FROM t_training_history t "
            + "LEFT JOIN t_engineer e ON e.id = t.worker_id AND e.tenant_id = #{tenantId} "
            + "WHERE t.tenant_id = #{tenantId} AND t.deleted_flag = 0 ORDER BY t.id")
    List<RecordRow> selectTrainings(@Param("tenantId") String tenantId);

    /** キャリアコンサルティングの記録（全部）。 */
    @Select("SELECT t.id, t.contract_id, t.worker_id, e.full_name AS worker_name, t.event_id, "
            + "t.event_type, t.supersedes_event_id, t.consulting_date AS record_date, "
            + "t.requested_on, t.content "
            + "FROM t_career_consulting_history t "
            + "LEFT JOIN t_engineer e ON e.id = t.worker_id AND e.tenant_id = #{tenantId} "
            + "WHERE t.tenant_id = #{tenantId} AND t.deleted_flag = 0 ORDER BY t.id")
    List<RecordRow> selectConsultings(@Param("tenantId") String tenantId);

    /** 雇用安定措置の記録（全部）。 */
    @Select("SELECT t.id, t.contract_id, t.worker_id, e.full_name AS worker_name, t.event_id, "
            + "t.event_type, t.supersedes_event_id, t.record_kind, t.hearing_on, t.measure_type, "
            + "t.implemented_on, t.client_accepted, t.expected_period_band, t.outcome, t.action AS content "
            + "FROM t_employment_stability_history t "
            + "LEFT JOIN t_engineer e ON e.id = t.worker_id AND e.tenant_id = #{tenantId} "
            + "WHERE t.tenant_id = #{tenantId} AND t.deleted_flag = 0 ORDER BY t.id")
    List<RecordRow> selectStability(@Param("tenantId") String tenantId);
}
