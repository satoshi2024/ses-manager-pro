package com.ses.mapper;

import lombok.Data;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * マージン率等の集計用クエリ（#1027）。
 * 母集団は「派遣契約（contract_type='派遣'）で、契約のprofileが対象の
 * 派遣元事業所を指すもの」だけ。準委任・請負と別の事業所は混ざらない。
 */
@Mapper
public interface DispatchMarginQueryMapper {

    /** 作業実績の1行（確定済み・未確定とも）。 */
    @Data
    class WorkRecordRow {
        private Long id;
        private Long contractId;
        private Long engineerId;
        private String engineerName;
        private Long customerId;
        private String workMonth;
        private BigDecimal actualHours;
        private BigDecimal billingAmount;
        private String status;
    }

    /** 対象事業所・対象期間の派遣の作業実績（状態を問わない）。 */
    @Select("SELECT wr.id, wr.contract_id, c.engineer_id, e.full_name AS engineer_name, "
            + "c.customer_id, wr.work_month, wr.actual_hours, wr.billing_amount, wr.status "
            + "FROM t_work_record wr "
            + "JOIN t_contract c ON c.id = wr.contract_id AND c.tenant_id = #{tenantId} "
            + "AND c.contract_type = '派遣' AND c.deleted_flag = 0 "
            + "JOIN t_contract_compliance_profile p ON p.contract_id = c.id "
            + "AND p.tenant_id = #{tenantId} AND p.dispatch_office_id = #{officeId} AND p.deleted_flag = 0 "
            + "LEFT JOIN t_engineer e ON e.id = c.engineer_id AND e.tenant_id = #{tenantId} "
            + "WHERE wr.work_month BETWEEN #{fromMonth} AND #{toMonth} "
            + "ORDER BY wr.work_month, c.engineer_id, wr.id")
    List<WorkRecordRow> selectWorkRecords(@Param("tenantId") String tenantId,
                                          @Param("officeId") Long officeId,
                                          @Param("fromMonth") String fromMonth,
                                          @Param("toMonth") String toMonth);

    /**
     * 対象期間の賃金月次。契約を指定した行はその契約が対象事業所の派遣契約の
     * ときだけ、契約を指定しない行は同じ月にその事業所で確定済みの派遣実績が
     * ある人だけを母集団に入れる（別の事業所の賃金を混ぜない）。
     */
    @Select("SELECT w.id, w.engineer_id, w.contract_id, w.target_month, w.wage_amount, "
            + "w.labor_hours, w.source "
            + "FROM t_dispatch_wage_monthly w "
            + "WHERE w.tenant_id = #{tenantId} AND w.deleted_flag = 0 "
            + "AND w.target_month BETWEEN #{fromMonth} AND #{toMonth} "
            + "AND ("
            + "  (w.contract_id IS NOT NULL AND EXISTS ("
            + "    SELECT 1 FROM t_contract c "
            + "    JOIN t_contract_compliance_profile p ON p.contract_id = c.id "
            + "    WHERE c.id = w.contract_id AND c.tenant_id = #{tenantId} "
            + "    AND c.contract_type = '派遣' AND c.deleted_flag = 0 "
            + "    AND p.tenant_id = #{tenantId} AND p.dispatch_office_id = #{officeId} "
            + "    AND p.deleted_flag = 0))"
            + "  OR (w.contract_id IS NULL AND EXISTS ("
            + "    SELECT 1 FROM t_work_record wr "
            + "    JOIN t_contract c ON c.id = wr.contract_id "
            + "    JOIN t_contract_compliance_profile p ON p.contract_id = c.id "
            + "    WHERE c.engineer_id = w.engineer_id AND wr.work_month = w.target_month "
            + "    AND wr.status = '確定' AND c.tenant_id = #{tenantId} "
            + "    AND c.contract_type = '派遣' AND c.deleted_flag = 0 "
            + "    AND p.tenant_id = #{tenantId} AND p.dispatch_office_id = #{officeId} "
            + "    AND p.deleted_flag = 0))"
            + ") ORDER BY w.target_month, w.engineer_id, w.id")
    List<WageRow> selectWages(@Param("tenantId") String tenantId,
                              @Param("officeId") Long officeId,
                              @Param("fromMonth") String fromMonth,
                              @Param("toMonth") String toMonth);

    /** 賃金月次の1行。 */
    @Data
    class WageRow {
        private Long id;
        private Long engineerId;
        private Long contractId;
        private String targetMonth;
        private BigDecimal wageAmount;
        private BigDecimal laborHours;
        private String source;
    }

    /** 基準日に派遣契約が続いている人の数（対象事業所）。 */
    @Select("SELECT COUNT(DISTINCT c.engineer_id) FROM t_contract c "
            + "JOIN t_contract_compliance_profile p ON p.contract_id = c.id "
            + "WHERE c.tenant_id = #{tenantId} AND c.contract_type = '派遣' AND c.deleted_flag = 0 "
            + "AND p.tenant_id = #{tenantId} AND p.dispatch_office_id = #{officeId} AND p.deleted_flag = 0 "
            + "AND c.start_date <= #{asOf} AND (c.end_date IS NULL OR c.end_date >= #{asOf})")
    int countWorkersAsOf(@Param("tenantId") String tenantId,
                         @Param("officeId") Long officeId,
                         @Param("asOf") LocalDate asOf);
}
