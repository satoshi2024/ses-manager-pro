package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.toolkit.Constants;
import com.ses.dto.analytics.ContractDateRangeDto;
import com.ses.entity.Contract;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Collection;

/**
 * 契約マッパー
 */
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.dto.contract.ContractListDto;
import com.ses.dto.contract.ContractDraftStatusDto;
import com.ses.dto.contract.RenewalCalendarItemDto;
import com.ses.dto.accounting.ManagementAccountingContractRow;
import java.time.LocalDate;

@Mapper
public interface ContractMapper extends BaseMapper<Contract> {

    /** 契約と関連する要員・案件・営業のownershipをSQL境界で固定する。 */
    String CONTRACT_REFERENCE_OWNERSHIP_C = ""
            + " AND EXISTS (SELECT 1 FROM t_engineer e WHERE e.id = c.engineer_id"
            + " AND e.tenant_id IS NOT NULL AND e.tenant_id = #{tenantId} AND e.deleted_flag = 0)"
            + " AND EXISTS (SELECT 1 FROM t_project p WHERE p.id = c.project_id"
            + " AND p.customer_id = c.customer_id AND p.deleted_flag = 0"
            + " AND (p.created_by IS NULL OR EXISTS (SELECT 1 FROM sys_user pu"
            + " WHERE pu.id = p.created_by AND pu.tenant_id IS NOT NULL"
            + " AND pu.tenant_id = #{tenantId} AND pu.deleted_flag = 0)))"
            + " AND (c.sales_user_id IS NULL OR EXISTS (SELECT 1 FROM sys_user su"
            + " WHERE su.id = c.sales_user_id AND su.tenant_id IS NOT NULL"
            + " AND su.tenant_id = #{tenantId} AND su.deleted_flag = 0)) ";

    String CONTRACT_REFERENCE_OWNERSHIP_CT = ""
            + " AND EXISTS (SELECT 1 FROM t_engineer e WHERE e.id = ct.engineer_id"
            + " AND e.tenant_id IS NOT NULL AND e.tenant_id = #{tenantId} AND e.deleted_flag = 0)"
            + " AND EXISTS (SELECT 1 FROM t_project p WHERE p.id = ct.project_id"
            + " AND p.customer_id = ct.customer_id AND p.deleted_flag = 0"
            + " AND (p.created_by IS NULL OR EXISTS (SELECT 1 FROM sys_user pu"
            + " WHERE pu.id = p.created_by AND pu.tenant_id IS NOT NULL"
            + " AND pu.tenant_id = #{tenantId} AND pu.deleted_flag = 0)))"
            + " AND (ct.sales_user_id IS NULL OR EXISTS (SELECT 1 FROM sys_user su"
            + " WHERE su.id = ct.sales_user_id AND su.tenant_id IS NOT NULL"
            + " AND su.tenant_id = #{tenantId} AND su.deleted_flag = 0)) ";

    String CONTRACT_REFERENCE_OWNERSHIP_UNQUALIFIED = ""
            + " AND EXISTS (SELECT 1 FROM t_engineer e WHERE e.id = engineer_id"
            + " AND e.tenant_id IS NOT NULL AND e.tenant_id = #{tenantId} AND e.deleted_flag = 0)"
            + " AND EXISTS (SELECT 1 FROM t_project p WHERE p.id = project_id"
            + " AND p.customer_id = customer_id AND p.deleted_flag = 0"
            + " AND (p.created_by IS NULL OR EXISTS (SELECT 1 FROM sys_user pu"
            + " WHERE pu.id = p.created_by AND pu.tenant_id IS NOT NULL"
            + " AND pu.tenant_id = #{tenantId} AND pu.deleted_flag = 0)))"
            + " AND (sales_user_id IS NULL OR EXISTS (SELECT 1 FROM sys_user su"
            + " WHERE su.id = sales_user_id AND su.tenant_id IS NOT NULL"
            + " AND su.tenant_id = #{tenantId} AND su.deleted_flag = 0)) ";

    /** 組織scopeの関連行は要員・連携ユーザー・所属のtenantを全て一致させる。 */
    String TENANT_LINK_ORGANIZATION_OWNERSHIP = ""
            + " AND l.tenant_id IS NOT NULL AND l.tenant_id = #{tenantId}"
            + " AND EXISTS (SELECT 1 FROM sys_user lu WHERE lu.id = l.sys_user_id"
            + " AND lu.tenant_id IS NOT NULL AND lu.tenant_id = #{tenantId} AND lu.deleted_flag = 0)"
            + " AND uo.tenant_id IS NOT NULL AND uo.tenant_id = #{tenantId}"
            + " AND uo.user_id = l.sys_user_id ";

    /** 任意の検索条件を保ったまま、契約・顧客のownershipをSQL境界で強制する。 */
    @Select("<script>SELECT c.* FROM t_contract c "
            + "WHERE c.tenant_id IS NOT NULL AND c.tenant_id = #{tenantId} "
            + "AND c.deleted_flag = 0 "
            + "AND EXISTS (SELECT 1 FROM m_customer mc WHERE mc.id = c.customer_id "
            + "AND mc.tenant_id = #{tenantId} AND mc.deleted_flag = 0) "
            + CONTRACT_REFERENCE_OWNERSHIP_C
            + "<if test='ew != null and ew.nonEmptyOfWhere'>AND ${ew.sqlSegment}</if></script>")
    List<Contract> selectListForTenant(@org.apache.ibatis.annotations.Param(Constants.WRAPPER) Wrapper<Contract> wrapper,
                                       @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    /** 検索結果のページングも同じownership SQLを通す。 */
    @Select("<script>SELECT c.* FROM t_contract c "
            + "WHERE c.tenant_id IS NOT NULL AND c.tenant_id = #{tenantId} "
            + "AND c.deleted_flag = 0 "
            + "AND EXISTS (SELECT 1 FROM m_customer mc WHERE mc.id = c.customer_id "
            + "AND mc.tenant_id = #{tenantId} AND mc.deleted_flag = 0) "
            + CONTRACT_REFERENCE_OWNERSHIP_C
            + "<if test='ew != null and ew.nonEmptyOfWhere'>AND ${ew.sqlSegment}</if></script>")
    Page<Contract> selectPageForTenant(Page<Contract> page,
                                       @org.apache.ibatis.annotations.Param(Constants.WRAPPER) Wrapper<Contract> wrapper,
                                       @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    /** export上限確認も同じtenant ownershipを数える。 */
    @Select("<script>SELECT COUNT(*) FROM t_contract c "
            + "WHERE c.tenant_id IS NOT NULL AND c.tenant_id = #{tenantId} "
            + "AND c.deleted_flag = 0 "
            + "AND EXISTS (SELECT 1 FROM m_customer mc WHERE mc.id = c.customer_id "
            + "AND mc.tenant_id = #{tenantId} AND mc.deleted_flag = 0) "
            + CONTRACT_REFERENCE_OWNERSHIP_C
            + "<if test='ew != null and ew.nonEmptyOfWhere'>AND ${ew.sqlSegment}</if></script>")
    long selectCountForTenant(@org.apache.ibatis.annotations.Param(Constants.WRAPPER) Wrapper<Contract> wrapper,
                              @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    /** 月次snapshotの契約母集団を顧客ownershipへ限定する。 */
    @Select("<script>SELECT c.* FROM t_contract c JOIN m_customer mc ON mc.id = c.customer_id "
            + "AND mc.tenant_id = #{tenantId} AND mc.deleted_flag = 0 "
            + "WHERE c.tenant_id IS NOT NULL AND c.tenant_id = #{tenantId} AND c.deleted_flag = 0 "
            + CONTRACT_REFERENCE_OWNERSHIP_C
            + "<choose><when test='ids != null and ids.size() > 0'>AND c.id IN "
            + "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + "</when><otherwise>AND 1 = 0</otherwise></choose></script>")
    List<Contract> selectByIdsForTenant(@org.apache.ibatis.annotations.Param("ids") Collection<Long> ids,
                                        @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    /**
     * コンプライアンス期限通知専用: 契約行そのものの存在（同一tenant・未削除）だけを見る。
     * 顧客・要員・案件・担当営業のownership（論理削除等）で絞らない。関連行が消えただけで
     * 稼動中契約の指摘を「契約削除済み」として閉じたり、通知を落としたりしないため。
     * 通常画面・通常業務の取得には使わないこと（ownership境界を迂回する）。
     */
    @Select("<script>SELECT c.* FROM t_contract c "
            + "WHERE c.tenant_id IS NOT NULL AND c.tenant_id = #{tenantId} "
            + "AND c.deleted_flag = 0 "
            + "<choose><when test='ids != null and ids.size() > 0'>AND c.id IN "
            + "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + "</when><otherwise>AND 1 = 0</otherwise></choose></script>")
    List<Contract> selectByIdsForComplianceDeadline(@org.apache.ibatis.annotations.Param("ids") Collection<Long> ids,
                                                    @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    /**
     * コンプライアンス期限通知専用: 抵触日通知の母集団（稼動中・準備中の派遣契約）。
     * {@link #selectByIdsForComplianceDeadline} と同じく関連ownershipで絞らない。
     * 担当営業や要員が論理削除されても抵触日通知を落とさず、宛先解決側でHRへ落とす。
     * 状態値は StatusConstants.CONTRACT_ACTIVE / CONTRACT_PREPARING と一致させること。
     */
    @Select("SELECT c.* FROM t_contract c "
            + "WHERE c.tenant_id IS NOT NULL AND c.tenant_id = #{tenantId} "
            + "AND c.deleted_flag = 0 AND c.contract_type = '派遣' "
            + "AND c.status IN ('稼動中', '準備中') ORDER BY c.id")
    List<Contract> selectDispatchContractsForComplianceDeadline(
            @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    @Select("SELECT ct.* FROM t_contract ct INNER JOIN m_customer c ON c.id = ct.customer_id "
            + "AND c.tenant_id = #{tenantId} AND c.deleted_flag = 0 "
            + "WHERE ct.id = #{id} AND ct.customer_id = #{customerId} "
            + "AND ct.tenant_id IS NOT NULL AND ct.tenant_id = #{tenantId} AND ct.deleted_flag = 0"
            + CONTRACT_REFERENCE_OWNERSHIP_CT)
    Contract selectByIdForCustomerAndTenant(@org.apache.ibatis.annotations.Param("id") Long id,
                                             @org.apache.ibatis.annotations.Param("customerId") Long customerId,
                                             @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    @Select("SELECT ct.* FROM t_contract ct INNER JOIN m_customer c ON c.id = ct.customer_id "
            + "AND c.tenant_id = #{tenantId} AND c.deleted_flag = 0 "
            + "WHERE ct.id = #{id} AND ct.tenant_id IS NOT NULL AND ct.tenant_id = #{tenantId} "
            + "AND ct.deleted_flag = 0"
            + CONTRACT_REFERENCE_OWNERSHIP_CT)
    Contract selectByIdForTenant(@org.apache.ibatis.annotations.Param("id") Long id,
                                 @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    /** 契約更新系の共通ロック。契約と顧客のtenantが一致しない行はロック対象にしない。 */
    @Select("SELECT ct.* FROM t_contract ct INNER JOIN m_customer c ON c.id = ct.customer_id "
            + "AND c.tenant_id = #{tenantId} AND c.deleted_flag = 0 "
            + "WHERE ct.id = #{id} AND ct.tenant_id IS NOT NULL AND ct.tenant_id = #{tenantId} "
            + "AND ct.deleted_flag = 0"
            + CONTRACT_REFERENCE_OWNERSHIP_CT + " FOR UPDATE")
    Contract selectByIdForUpdateForTenant(@org.apache.ibatis.annotations.Param("id") Long id,
                                          @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    /** 契約選択肢も契約・顧客・要員のownershipを同時に検証し、顧客名・要員名で判別できる表示にする（#420）。 */
    @Select("""
        <script>
        SELECT c.id, CONCAT(COALESCE(c.contract_no, 'No Number'), ' - ', COALESCE(c.status, ''),
               ' / ', mc.company_name, ' / ', e.full_name) AS name,
               COALESCE(c.contract_no, 'No Number') AS contractNo, c.status AS status,
               mc.company_name AS customerName, e.full_name AS engineerName
        FROM t_contract c INNER JOIN m_customer mc ON mc.id = c.customer_id
             AND mc.tenant_id = #{tenantId} AND mc.deleted_flag = 0
             INNER JOIN t_engineer e ON e.id = c.engineer_id
             AND e.tenant_id IS NOT NULL AND e.tenant_id = #{tenantId} AND e.deleted_flag = 0
        WHERE c.tenant_id IS NOT NULL AND c.tenant_id = #{tenantId} AND c.deleted_flag = 0
        """ + CONTRACT_REFERENCE_OWNERSHIP_C + """
        <if test="allowedIds != null">
          <choose>
            <when test="allowedIds.size() > 0">AND c.id IN <foreach collection="allowedIds" item="id" open="(" separator="," close=")">#{id}</foreach></when>
            <otherwise>AND 1 = 0</otherwise>
          </choose>
        </if>
        ORDER BY c.id DESC
        </script>
        """)
    List<com.ses.dto.contract.ContractOptionDto> selectOptionsForTenant(
            @org.apache.ibatis.annotations.Param("tenantId") String tenantId,
            @org.apache.ibatis.annotations.Param("allowedIds") Collection<Long> allowedIds);

    /** tenant・version CASによる通常更新。更新対象はサービス側で旧値で補完した全列。 */
    @org.apache.ibatis.annotations.Update("""
        UPDATE t_contract
           SET contract_no = #{contract.contractNo}, proposal_id = #{contract.proposalId},
               engineer_id = #{contract.engineerId}, project_id = #{contract.projectId},
               position_id = #{contract.positionId}, customer_id = #{contract.customerId},
               contract_type = #{contract.contractType}, start_date = #{contract.startDate},
               contract_date = #{contract.contractDate}, job_description = #{contract.jobDescription},
               work_location = #{contract.workLocation}, inspection_due_date = #{contract.inspectionDueDate},
               payment_due_date = #{contract.paymentDueDate}, payment_method = #{contract.paymentMethod},
               end_date = #{contract.endDate}, selling_price = #{contract.sellingPrice},
               cost_price = #{contract.costPrice}, cost_center_id = #{contract.costCenterId},
               settlement_hours_min = #{contract.settlementHoursMin}, settlement_hours_max = #{contract.settlementHoursMax},
               settlement_unit_minutes = #{contract.settlementUnitMinutes},
               settlement_method = #{contract.settlementMethod},
               over_unit_price = #{contract.overUnitPrice}, under_unit_price = #{contract.underUnitPrice},
               cost_over_unit_price = #{contract.costOverUnitPrice},
               cost_under_unit_price = #{contract.costUnderUnitPrice},
               fraction_rule = #{contract.fractionRule}, auto_renew = #{contract.autoRenew},
               remarks = #{contract.remarks}, direct_command_flag = #{contract.directCommandFlag},
               sales_user_id = #{contract.salesUserId}, commission_base_type = #{contract.commissionBaseType},
               commission_rate = #{contract.commissionRate}, renewed_from_contract_id = #{contract.renewedFromContractId},
               quotation_id = #{contract.quotationId}, order_line_id = #{contract.orderLineId},
               acceptance_required = #{contract.acceptanceRequired},
               acceptance_exemption_reason = #{contract.acceptanceExemptionReason},
               renewal_decision = #{contract.renewalDecision}, updated_at = CURRENT_TIMESTAMP,
               version = version + 1
         WHERE id = #{contract.id} AND tenant_id IS NOT NULL AND tenant_id = #{tenantId}
           AND version = #{expectedVersion} AND deleted_flag = 0
            AND EXISTS (SELECT 1 FROM m_customer mc WHERE mc.id = customer_id
                        AND mc.tenant_id = #{tenantId} AND mc.deleted_flag = 0)
            AND EXISTS (SELECT 1 FROM t_engineer e WHERE e.id = engineer_id
                        AND e.tenant_id IS NOT NULL AND e.tenant_id = #{tenantId} AND e.deleted_flag = 0)
            AND EXISTS (SELECT 1 FROM t_project p WHERE p.id = project_id
                        AND p.customer_id = customer_id AND p.deleted_flag = 0)
            AND (sales_user_id IS NULL OR EXISTS (SELECT 1 FROM sys_user su
                        WHERE su.id = sales_user_id AND su.tenant_id IS NOT NULL
                          AND su.tenant_id = #{tenantId} AND su.deleted_flag = 0))
        """)
    int updateByIdForTenant(@org.apache.ibatis.annotations.Param("contract") Contract contract,
                            @org.apache.ibatis.annotations.Param("tenantId") String tenantId,
                            @org.apache.ibatis.annotations.Param("expectedVersion") Integer expectedVersion);

    /** tenant・version CASによる論理削除。 */
    @org.apache.ibatis.annotations.Update("UPDATE t_contract SET deleted_flag = 1, version = version + 1, "
            + "updated_at = CURRENT_TIMESTAMP WHERE id = #{id} AND tenant_id IS NOT NULL "
            + "AND tenant_id = #{tenantId} AND version = #{expectedVersion} AND deleted_flag = 0 "
            + "AND EXISTS (SELECT 1 FROM m_customer mc WHERE mc.id = customer_id "
            + "AND mc.tenant_id = #{tenantId} AND mc.deleted_flag = 0)"
            + CONTRACT_REFERENCE_OWNERSHIP_UNQUALIFIED)
    int deleteByIdForTenant(@org.apache.ibatis.annotations.Param("id") Long id,
                            @org.apache.ibatis.annotations.Param("tenantId") String tenantId,
                            @org.apache.ibatis.annotations.Param("expectedVersion") Integer expectedVersion);

    /** 状態遷移のtenant・version CAS。 */
    @org.apache.ibatis.annotations.Update("UPDATE t_contract SET status = #{status}, end_date = #{endDate}, "
            + "updated_at = CURRENT_TIMESTAMP, version = version + 1 "
            + "WHERE id = #{id} AND tenant_id IS NOT NULL AND tenant_id = #{tenantId} "
            + "AND version = #{expectedVersion} AND deleted_flag = 0 "
            + "AND EXISTS (SELECT 1 FROM m_customer mc WHERE mc.id = customer_id "
            + "AND mc.tenant_id = #{tenantId} AND mc.deleted_flag = 0)"
            + CONTRACT_REFERENCE_OWNERSHIP_UNQUALIFIED)
    int updateStatusForTenant(@org.apache.ibatis.annotations.Param("id") Long id,
                              @org.apache.ibatis.annotations.Param("tenantId") String tenantId,
                              @org.apache.ibatis.annotations.Param("expectedVersion") Integer expectedVersion,
                              @org.apache.ibatis.annotations.Param("status") String status,
                              @org.apache.ibatis.annotations.Param("endDate") LocalDate endDate);

    /** 更新判断のtenant・version CAS。 */
    @org.apache.ibatis.annotations.Update("UPDATE t_contract SET renewal_decision = #{decision}, "
            + "updated_at = CURRENT_TIMESTAMP, version = version + 1 "
            + "WHERE id = #{id} AND tenant_id IS NOT NULL AND tenant_id = #{tenantId} "
            + "AND version = #{expectedVersion} AND deleted_flag = 0 "
            + "AND EXISTS (SELECT 1 FROM m_customer mc WHERE mc.id = customer_id "
            + "AND mc.tenant_id = #{tenantId} AND mc.deleted_flag = 0)"
            + CONTRACT_REFERENCE_OWNERSHIP_UNQUALIFIED)
    int updateRenewalDecisionForTenant(@org.apache.ibatis.annotations.Param("id") Long id,
                                       @org.apache.ibatis.annotations.Param("tenantId") String tenantId,
                                       @org.apache.ibatis.annotations.Param("expectedVersion") Integer expectedVersion,
                                       @org.apache.ibatis.annotations.Param("decision") String decision);

    /** 単価同期/改定のtenant・version CAS。 */
    @org.apache.ibatis.annotations.Update("UPDATE t_contract SET selling_price = #{sellingPrice}, cost_price = #{costPrice}, "
            + "updated_at = CURRENT_TIMESTAMP, version = version + 1 WHERE id = #{id} "
            + "AND tenant_id IS NOT NULL AND tenant_id = #{tenantId} AND version = #{expectedVersion} "
            + "AND deleted_flag = 0 AND EXISTS (SELECT 1 FROM m_customer mc WHERE mc.id = customer_id "
            + "AND mc.tenant_id = #{tenantId} AND mc.deleted_flag = 0)"
            + CONTRACT_REFERENCE_OWNERSHIP_UNQUALIFIED)
    int updatePriceOnlyForTenant(@org.apache.ibatis.annotations.Param("id") Long id,
                                 @org.apache.ibatis.annotations.Param("tenantId") String tenantId,
                                 @org.apache.ibatis.annotations.Param("expectedVersion") Integer expectedVersion,
                                 @org.apache.ibatis.annotations.Param("sellingPrice") java.math.BigDecimal sellingPrice,
                                 @org.apache.ibatis.annotations.Param("costPrice") java.math.BigDecimal costPrice);

    /** 契約の顧客・案件・要員参照を同一tenantで検証する。 */
    @Select("SELECT COUNT(*) FROM m_customer mc JOIN t_project p ON p.customer_id = mc.id "
            + "AND p.id = #{projectId} AND p.deleted_flag = 0 "
            + "JOIN t_engineer e ON e.id = #{engineerId} AND e.tenant_id = #{tenantId} AND e.deleted_flag = 0 "
            + "WHERE mc.id = #{customerId} AND mc.tenant_id = #{tenantId} AND mc.deleted_flag = 0")
    long countOwnedReferencesForTenant(@org.apache.ibatis.annotations.Param("customerId") Long customerId,
                                        @org.apache.ibatis.annotations.Param("projectId") Long projectId,
                                        @org.apache.ibatis.annotations.Param("engineerId") Long engineerId,
                                        @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    @Select("SELECT COUNT(*) FROM t_contract c JOIN m_customer mc ON mc.id = c.customer_id "
            + "AND mc.tenant_id = #{tenantId} AND mc.deleted_flag = 0 WHERE c.engineer_id = #{engineerId} "
            + "AND c.status = '稼動中' AND c.tenant_id IS NOT NULL AND c.tenant_id = #{tenantId} "
            + "AND c.deleted_flag = 0" + CONTRACT_REFERENCE_OWNERSHIP_C)
    long countActiveByEngineerForTenant(@org.apache.ibatis.annotations.Param("engineerId") Long engineerId,
                                        @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    /**
     * 解約済みでも解約日（end_date）がまだ来ていない契約の件数（#630）。
     * 解約日までの稼動が残るため、要員を Bench へ戻す判定では稼動中と同様に数える。
     * 開始日前の契約はまだ稼動していないので含めない。
     */
    @Select("SELECT COUNT(*) FROM t_contract c JOIN m_customer mc ON mc.id = c.customer_id "
            + "AND mc.tenant_id = #{tenantId} AND mc.deleted_flag = 0 WHERE c.engineer_id = #{engineerId} "
            + "AND c.status = '解約' AND c.start_date IS NOT NULL AND c.start_date <= #{today} "
            + "AND c.end_date IS NOT NULL AND c.end_date >= #{today} "
            + "AND c.tenant_id IS NOT NULL AND c.tenant_id = #{tenantId} "
            + "AND c.deleted_flag = 0" + CONTRACT_REFERENCE_OWNERSHIP_C)
    long countCancelledInPeriodByEngineerForTenant(
            @org.apache.ibatis.annotations.Param("engineerId") Long engineerId,
            @org.apache.ibatis.annotations.Param("tenantId") String tenantId,
            @org.apache.ibatis.annotations.Param("today") LocalDate today);

    /**
     * 解約日を過ぎた解約契約を持ち、まだ稼動中のままの要員（#630）。
     * 日次バッチが Bench へ戻す候補を挙げるだけで、提案中・他の稼動契約の有無は
     * EngineerStatusService.releaseIfIdle が要員ごとに再判定する。
     */
    @Select("SELECT DISTINCT c.engineer_id FROM t_contract c JOIN m_customer mc ON mc.id = c.customer_id "
            + "AND mc.tenant_id = #{tenantId} AND mc.deleted_flag = 0 "
            + "JOIN t_engineer eng ON eng.id = c.engineer_id AND eng.tenant_id IS NOT NULL "
            + "AND eng.tenant_id = #{tenantId} AND eng.deleted_flag = 0 AND eng.status = '稼動中' "
            + "WHERE c.status = '解約' AND c.engineer_id IS NOT NULL "
            + "AND c.end_date IS NOT NULL AND c.end_date < #{today} "
            + "AND c.tenant_id IS NOT NULL AND c.tenant_id = #{tenantId} "
            + "AND c.deleted_flag = 0" + CONTRACT_REFERENCE_OWNERSHIP_C + " ORDER BY c.engineer_id")
    List<Long> selectEngineerIdsWithExpiredCancelledContractForTenant(
            @org.apache.ibatis.annotations.Param("tenantId") String tenantId,
            @org.apache.ibatis.annotations.Param("today") LocalDate today);

    /** 自動更新候補を契約・顧客ownershipで限定する。 */
    @Select("SELECT c.* FROM t_contract c JOIN m_customer mc ON mc.id = c.customer_id "
            + "AND mc.tenant_id = #{tenantId} AND mc.deleted_flag = 0 WHERE c.tenant_id IS NOT NULL "
            + "AND c.tenant_id = #{tenantId} AND c.deleted_flag = 0 AND c.auto_renew = 1 "
            + "AND c.status = '稼動中' AND c.end_date IS NOT NULL AND c.end_date >= #{today} "
            + "AND c.end_date <= #{horizon}" + CONTRACT_REFERENCE_OWNERSHIP_C + " ORDER BY c.id")
    List<Contract> selectAutoRenewCandidatesForTenant(@org.apache.ibatis.annotations.Param("tenantId") String tenantId,
                                                       @org.apache.ibatis.annotations.Param("today") LocalDate today,
                                                       @org.apache.ibatis.annotations.Param("horizon") LocalDate horizon);

    @Select("SELECT c.* FROM t_contract c JOIN m_customer mc ON mc.id = c.customer_id "
            + "AND mc.tenant_id = #{tenantId} AND mc.deleted_flag = 0 WHERE c.proposal_id = #{sourceId} "
            + "AND c.tenant_id IS NOT NULL AND c.tenant_id = #{tenantId} AND c.deleted_flag = 0"
            + CONTRACT_REFERENCE_OWNERSHIP_C + " LIMIT 1")
    Contract selectByProposalForTenant(@org.apache.ibatis.annotations.Param("sourceId") Long sourceId,
                                       @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    @Select("SELECT c.* FROM t_contract c JOIN m_customer mc ON mc.id = c.customer_id "
            + "AND mc.tenant_id = #{tenantId} AND mc.deleted_flag = 0 WHERE c.quotation_id = #{sourceId} "
            + "AND c.tenant_id IS NOT NULL AND c.tenant_id = #{tenantId} AND c.deleted_flag = 0"
            + CONTRACT_REFERENCE_OWNERSHIP_C + " LIMIT 1")
    Contract selectByQuotationForTenant(@org.apache.ibatis.annotations.Param("sourceId") Long sourceId,
                                        @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    /** 見積に結び付いた契約の全件（明細IDなし旧契約の行ごと割当用）。 */
    @Select("SELECT c.* FROM t_contract c JOIN m_customer mc ON mc.id = c.customer_id "
            + "AND mc.tenant_id = #{tenantId} AND mc.deleted_flag = 0 WHERE c.quotation_id = #{sourceId} "
            + "AND c.tenant_id IS NOT NULL AND c.tenant_id = #{tenantId} AND c.deleted_flag = 0"
            + CONTRACT_REFERENCE_OWNERSHIP_C + " ORDER BY c.id")
    java.util.List<Contract> selectListByQuotationForTenant(
            @org.apache.ibatis.annotations.Param("sourceId") Long sourceId,
            @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    @Select("SELECT c.* FROM t_contract c JOIN m_customer mc ON mc.id = c.customer_id "
            + "AND mc.tenant_id = #{tenantId} AND mc.deleted_flag = 0 WHERE c.order_line_id = #{sourceId} "
            + "AND c.tenant_id IS NOT NULL AND c.tenant_id = #{tenantId} AND c.deleted_flag = 0"
            + CONTRACT_REFERENCE_OWNERSHIP_C + " LIMIT 1")
    Contract selectByOrderLineForTenant(@org.apache.ibatis.annotations.Param("sourceId") Long sourceId,
                                        @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    /** 見積明細から作った契約（#825 行ごとの契約生成の冪等判定）。 */
    @Select("SELECT c.* FROM t_contract c JOIN m_customer mc ON mc.id = c.customer_id "
            + "AND mc.tenant_id = #{tenantId} AND mc.deleted_flag = 0 WHERE c.quotation_line_id = #{sourceId} "
            + "AND c.tenant_id IS NOT NULL AND c.tenant_id = #{tenantId} AND c.deleted_flag = 0"
            + CONTRACT_REFERENCE_OWNERSHIP_C + " LIMIT 1")
    Contract selectByQuotationLine(@org.apache.ibatis.annotations.Param("sourceId") Long sourceId,
                                   @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    /**
     * 見積明細から作った契約の数を、{@code uk_contract_quotation_line}（V233。論理削除した行も含む DB 全体）と同じ範囲で数える。
     * {@link #selectByQuotationLine} で見えない契約（論理削除した契約を含む）があると、INSERT は必ずこの UNIQUE に当たる。
     */
    @Select("SELECT COUNT(*) FROM t_contract c WHERE c.quotation_line_id = #{quotationLineId}")
    int countByQuotationLineIncludingHidden(@org.apache.ibatis.annotations.Param("quotationLineId") Long quotationLineId);

    /**
     * 見積に結び付いた契約の数（#858 項目13）。見積明細経由（quotation_line_id）と
     * 旧経路（quotation_id）の両方を、論理削除した契約も含めて数える。
     * 明細差し替え・見積削除で contract.quotation_line_id の参照先を消さないための判定用で、
     * 件数だけを返す（他tenantの契約内容は漏らさない）。
     */
    @Select("SELECT COUNT(*) FROM t_contract c WHERE c.quotation_id = #{quotationId} "
            + "OR c.quotation_line_id IN (SELECT ql.id FROM t_quotation_line ql "
            + "WHERE ql.quotation_id = #{quotationId})")
    int countByQuotationOrQuotationLine(@org.apache.ibatis.annotations.Param("quotationId") Long quotationId);

    /** 一意制約競合後、REPEATABLE READのsnapshotを避けて勝者行の現在値を取得する（見積明細版）。 */
    @Select("SELECT c.* FROM t_contract c JOIN m_customer mc ON mc.id = c.customer_id "
            + "AND mc.tenant_id = #{tenantId} AND mc.deleted_flag = 0 WHERE c.quotation_line_id = #{sourceId} "
            + "AND c.tenant_id IS NOT NULL AND c.tenant_id = #{tenantId} AND c.deleted_flag = 0"
            + CONTRACT_REFERENCE_OWNERSHIP_C + " LIMIT 1 FOR UPDATE")
    Contract selectByQuotationLineForUpdateForTenant(@org.apache.ibatis.annotations.Param("sourceId") Long sourceId,
                                                     @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    /**
     * 提案から作った契約の数を、{@code uk_contract_active_proposal}（V18。論理削除していない行の {@code proposal_id}、DB 全体）と同じ範囲で
     * 数える（ENT-CONTRACT-NO）。{@link #selectByProposalForTenant} は tenant と関連（顧客・案件・要員・担当営業・案件の作成者）の所有で
     * 絞るので、その契約が見えないと冪等の返却ができず、2つ目を作ろうとして UNIQUE に当たっていた（UNIQUE の無い H2 では2つ目ができた）。
     * 見えない契約は返せない（別の tenant のこともある）ので、件数だけを返す。tenant で絞らず、論理削除（{@code @TableLogic}）も手書きの
     * {@code @Select} には掛からないので、条件はこの文の通り。
     */
    @Select("SELECT COUNT(*) FROM t_contract c WHERE c.proposal_id = #{proposalId} AND c.deleted_flag = 0")
    int countActiveByProposalIncludingHidden(@org.apache.ibatis.annotations.Param("proposalId") Long proposalId);

    /**
     * 見積から作った契約の数（論理削除していない行、DB 全体）。{@code quotation_id} に一意の制約は無い（注文の明細ごとの契約も同じ見積を
     * 持つ）が、見積からの冪等の範囲を提案と同じにし、{@link #selectByQuotationForTenant} で見えない契約があるのに2つ目を作らない。
     */
    @Select("SELECT COUNT(*) FROM t_contract c WHERE c.quotation_id = #{quotationId} AND c.deleted_flag = 0")
    int countActiveByQuotationIncludingHidden(@org.apache.ibatis.annotations.Param("quotationId") Long quotationId);

    /**
     * 注文明細から作った契約の数を、{@code uk_contract_order_line}（V1・V80・V81。論理削除した行も含む DB 全体）と同じ範囲で数える。
     * {@link #selectByOrderLineForTenant} で見えない契約（論理削除した契約を含む）があると、INSERT は必ずこの UNIQUE に当たる。
     */
    @Select("SELECT COUNT(*) FROM t_contract c WHERE c.order_line_id = #{orderLineId}")
    int countByOrderLineIncludingHidden(@org.apache.ibatis.annotations.Param("orderLineId") Long orderLineId);

    /** 一意制約競合後、REPEATABLE READのsnapshotを避けて勝者行の現在値を取得する。 */
    @Select("SELECT c.* FROM t_contract c JOIN m_customer mc ON mc.id = c.customer_id "
            + "AND mc.tenant_id = #{tenantId} AND mc.deleted_flag = 0 WHERE c.order_line_id = #{sourceId} "
            + "AND c.tenant_id IS NOT NULL AND c.tenant_id = #{tenantId} AND c.deleted_flag = 0"
            + CONTRACT_REFERENCE_OWNERSHIP_C + " LIMIT 1 FOR UPDATE")
    Contract selectByOrderLineForUpdateForTenant(@org.apache.ibatis.annotations.Param("sourceId") Long sourceId,
                                                 @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    /**
     * 同じ見積から作られ、まだ注文明細へ結び付いていない契約を古い順にロックして返す（#762）。
     * 注文の契約化で見積受注時のドラフトを再利用する候補。行ロックで、同じドラフトを
     * 2つの明細・注文へ同時に結び付ける競合を直列化する。
     */
    @Select("SELECT c.* FROM t_contract c JOIN m_customer mc ON mc.id = c.customer_id "
            + "AND mc.tenant_id = #{tenantId} AND mc.deleted_flag = 0 WHERE c.quotation_id = #{sourceId} "
            + "AND c.order_line_id IS NULL "
            + "AND c.tenant_id IS NOT NULL AND c.tenant_id = #{tenantId} AND c.deleted_flag = 0"
            + CONTRACT_REFERENCE_OWNERSHIP_C + " ORDER BY c.id FOR UPDATE")
    List<Contract> selectUnlinkedByQuotationForUpdateForTenant(
            @org.apache.ibatis.annotations.Param("sourceId") Long sourceId,
            @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    /**
     * 指定した見積のうち、同じ見積から作成した契約（ドラフト含む）が既にある見積ID（#762）。
     * 見積一覧で「契約ドラフト生成を申請」ボタンを隠す判定用に、一覧分をまとめて引く。
     */
    @Select("<script>SELECT DISTINCT c.quotation_id FROM t_contract c "
            + "JOIN m_customer mc ON mc.id = c.customer_id "
            + "AND mc.tenant_id = #{tenantId} AND mc.deleted_flag = 0 "
            + "WHERE c.tenant_id IS NOT NULL AND c.tenant_id = #{tenantId} AND c.deleted_flag = 0 "
            + "AND c.quotation_id IN <foreach collection='quotationIds' item='quotationId' open='(' separator=',' close=')'>#{quotationId}</foreach>"
            + CONTRACT_REFERENCE_OWNERSHIP_C + "</script>")
    List<Long> selectQuotationIdsWithContractForTenant(
            @org.apache.ibatis.annotations.Param("tenantId") String tenantId,
            @org.apache.ibatis.annotations.Param("quotationIds") Collection<Long> quotationIds);

    @Select("SELECT c.* FROM t_contract c JOIN m_customer mc ON mc.id = c.customer_id "
            + "AND mc.tenant_id = #{tenantId} AND mc.deleted_flag = 0 WHERE c.tenant_id IS NOT NULL "
            + "AND c.tenant_id = #{tenantId} AND c.deleted_flag = 0 AND c.status = '稼動中' "
            + "AND c.end_date BETWEEN #{today} AND #{horizon}"
            + CONTRACT_REFERENCE_OWNERSHIP_C + " ORDER BY c.id")
    List<Contract> selectEndingForTenant(@org.apache.ibatis.annotations.Param("today") LocalDate today,
                                          @org.apache.ibatis.annotations.Param("horizon") LocalDate horizon,
                                          @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    /**
     * 終了日を過ぎても「稼動中」のままの契約（#1219。日次バッチが「終了」へ遷移させる候補）。
     *
     * <p>更新ドラフト（{@code renewed_from_contract_id} = 当該契約）が「準備中」＝確定待ちの
     * 契約は除く。確定すれば後続契約が稼動を引き継ぐため、元の契約を先に終了させて要員を
     * Bench へ戻すと、確定までの間だけ待機扱いになってしまう。確定済み（稼動中/終了）・
     * 解約・論理削除済みの後続契約は確定待ちではないので除外しない（後続が稼動中なら
     * {@code releaseIfIdle} が要員を Bench にしない）。
     * 1回の実行で処理する上限は1000件（時計を大きく進めた場合などの滞留は翌日以降に回る）。
     */
    @Select("SELECT c.* FROM t_contract c JOIN m_customer mc ON mc.id = c.customer_id "
            + "AND mc.tenant_id = #{tenantId} AND mc.deleted_flag = 0 WHERE c.tenant_id IS NOT NULL "
            + "AND c.tenant_id = #{tenantId} AND c.deleted_flag = 0 AND c.status = '稼動中' "
            + "AND c.end_date IS NOT NULL AND c.end_date < #{today} "
            + "AND NOT EXISTS (SELECT 1 FROM t_contract d WHERE d.renewed_from_contract_id = c.id "
            + "AND d.status = '準備中' AND d.deleted_flag = 0 "
            + "AND d.tenant_id IS NOT NULL AND d.tenant_id = #{tenantId})"
            + CONTRACT_REFERENCE_OWNERSHIP_C + " ORDER BY c.end_date, c.id LIMIT 1000")
    List<Contract> selectExpiredActiveForTenant(@org.apache.ibatis.annotations.Param("tenantId") String tenantId,
                                                @org.apache.ibatis.annotations.Param("today") LocalDate today);

    /**
     * 当該契約を元とする確定待ち（準備中）の更新ドラフト件数（#1219）。
     * 自動終了の候補選定後・契約行ロック取得後に再判定するために使う
     * （選定と遷移の間にドラフトが作られた契約を終了させない）。
     */
    @Select("SELECT COUNT(*) FROM t_contract d WHERE d.renewed_from_contract_id = #{originalId} "
            + "AND d.status = '準備中' AND d.deleted_flag = 0 "
            + "AND d.tenant_id IS NOT NULL AND d.tenant_id = #{tenantId}")
    long countPendingRenewalDraftsForTenant(@org.apache.ibatis.annotations.Param("originalId") Long originalId,
                                            @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    @Select("SELECT DISTINCT c.renewed_from_contract_id FROM t_contract c JOIN m_customer mc ON mc.id = c.customer_id "
            + "AND mc.tenant_id = #{tenantId} AND mc.deleted_flag = 0 WHERE c.tenant_id IS NOT NULL "
            + "AND c.tenant_id = #{tenantId} AND c.deleted_flag = 0 AND c.renewed_from_contract_id IS NOT NULL"
            + CONTRACT_REFERENCE_OWNERSHIP_C)
    List<Long> selectRenewedOriginalIdsForTenant(@org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    @Select("SELECT c.* FROM t_contract c JOIN m_customer mc ON mc.id = c.customer_id "
            + "AND mc.tenant_id = #{tenantId} AND mc.deleted_flag = 0 WHERE c.engineer_id = #{engineerId} "
            + "AND c.tenant_id IS NOT NULL AND c.tenant_id = #{tenantId} AND c.deleted_flag = 0 "
            + CONTRACT_REFERENCE_OWNERSHIP_C + " ORDER BY c.end_date DESC LIMIT 1")
    Contract selectLatestByEngineerForTenant(@org.apache.ibatis.annotations.Param("engineerId") Long engineerId,
                                             @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    @Select("SELECT DISTINCT c.sales_user_id FROM t_contract c JOIN m_customer mc ON mc.id = c.customer_id "
            + "AND mc.tenant_id = #{tenantId} AND mc.deleted_flag = 0 WHERE c.customer_id = #{customerId} "
            + "AND c.tenant_id IS NOT NULL AND c.tenant_id = #{tenantId} AND c.deleted_flag = 0 "
            + "AND c.sales_user_id IS NOT NULL" + CONTRACT_REFERENCE_OWNERSHIP_C)
    List<Long> selectSalesUserIdsByCustomerForTenant(@org.apache.ibatis.annotations.Param("customerId") Long customerId,
                                                      @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    /** SLA通知の顧客担当営業候補を、契約・顧客の両方の帰属で限定する。 */
    @Select("SELECT ct.* FROM t_contract ct INNER JOIN m_customer c ON c.id = ct.customer_id "
            + "AND c.tenant_id = #{tenantId} AND c.deleted_flag = 0 "
            + "WHERE ct.customer_id = #{customerId} AND ct.tenant_id IS NOT NULL AND ct.tenant_id = #{tenantId} "
            + "AND ct.status = '稼動中' AND ct.sales_user_id IS NOT NULL "
            + "AND ct.deleted_flag = 0" + CONTRACT_REFERENCE_OWNERSHIP_CT + " ORDER BY ct.id DESC")
    List<Contract> selectActiveByCustomerAndTenant(
            @org.apache.ibatis.annotations.Param("customerId") Long customerId,
            @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    @Select("SELECT COUNT(*) FROM t_contract ct INNER JOIN m_customer c ON c.id = ct.customer_id "
            + "AND c.tenant_id = #{tenantId} AND c.deleted_flag = 0 "
            + "WHERE ct.customer_id = #{customerId} AND ct.engineer_id = #{engineerId} "
            + "AND ct.tenant_id IS NOT NULL AND ct.tenant_id = #{tenantId} AND ct.deleted_flag = 0"
            + CONTRACT_REFERENCE_OWNERSHIP_CT)
    long countByCustomerAndEngineerForTenant(@org.apache.ibatis.annotations.Param("customerId") Long customerId,
                                             @org.apache.ibatis.annotations.Param("engineerId") Long engineerId,
                                             @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    @Select("SELECT c.* FROM t_contract c JOIN m_customer mc ON mc.id = c.customer_id "
            + "WHERE c.customer_id = #{customerId} AND c.tenant_id IS NOT NULL AND c.tenant_id = #{tenantId} AND mc.tenant_id = #{tenantId} "
            + "AND c.deleted_flag = 0 AND mc.deleted_flag = 0 AND c.cost_center_id IS NOT NULL "
            + CONTRACT_REFERENCE_OWNERSHIP_C + " ORDER BY c.id DESC LIMIT 10")
    List<Contract> selectByCustomerAndTenant(@org.apache.ibatis.annotations.Param("customerId") Long customerId,
                                              @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    @Select("SELECT COUNT(*) FROM t_contract c JOIN m_customer mc ON mc.id = c.customer_id "
            + "WHERE c.customer_id = #{customerId} AND c.tenant_id IS NOT NULL AND c.tenant_id = #{tenantId} AND mc.tenant_id = #{tenantId} "
            + "AND c.status = #{status} AND c.deleted_flag = 0 AND mc.deleted_flag = 0"
            + CONTRACT_REFERENCE_OWNERSHIP_C)
    long countByCustomerAndTenant(@org.apache.ibatis.annotations.Param("customerId") Long customerId,
                                  @org.apache.ibatis.annotations.Param("tenantId") String tenantId,
                                  @org.apache.ibatis.annotations.Param("status") String status);

    /**
     * 組織スコープに入る契約ID。契約の帰属は要員の所属組織を基準にする。
     *
     * <p>asOf解決はplatform-invariants §1.1の「履歴行の存在で分岐」に従う（R09-P1-04）:
     * <ol>
     *   <li>要員会計履歴（V62）の対象日時点の版が存在すれば履歴値の組織を正とする
     *       （履歴行が明示NULL/UNKNOWNの場合は現在値・account-linkへフォールバックせず非該当）。</li>
     *   <li>履歴が無い場合は現在の {@code t_engineer.organization_id} を正とし、
     *       未設定時のみアカウント連携ユーザーの対象日時点の主所属へフォールバックする
     *       （{@code EngineerAccountLinkMapper} と同じ順序）。</li>
     * </ol>
     */
    @Select("""
        <script>
        SELECT DISTINCT c.id
        FROM t_contract c
        JOIN t_engineer e ON e.id = c.engineer_id AND e.tenant_id IS NOT NULL
             AND e.tenant_id = #{tenantId} AND e.deleted_flag = 0
        LEFT JOIN t_engineer_accounting_history h ON h.engineer_id = e.id
             AND h.deleted_flag = 0
             AND h.valid_from &lt;= #{asOf}
             AND (h.valid_to IS NULL OR h.valid_to &gt;= #{asOf})
        LEFT JOIN t_engineer_account_link l ON l.engineer_id = e.id
             AND l.tenant_id IS NOT NULL AND l.tenant_id = #{tenantId}
             AND EXISTS (SELECT 1 FROM sys_user lu WHERE lu.id = l.sys_user_id
               AND lu.tenant_id IS NOT NULL AND lu.tenant_id = #{tenantId} AND lu.deleted_flag = 0)
        LEFT JOIN t_user_organization uo ON uo.user_id = l.sys_user_id
             AND uo.tenant_id IS NOT NULL AND uo.tenant_id = #{tenantId}
             AND uo.primary_flag = 1 AND uo.deleted_flag = 0
             AND uo.valid_from &lt;= #{asOf}
             AND (uo.valid_to IS NULL OR uo.valid_to &gt;= #{asOf})
        WHERE c.deleted_flag = 0
          AND c.tenant_id IS NOT NULL AND c.tenant_id = #{tenantId}
          AND EXISTS (SELECT 1 FROM m_customer mc WHERE mc.id = c.customer_id
                      AND mc.tenant_id = #{tenantId} AND mc.deleted_flag = 0)
          AND c.project_id IS NOT NULL
          AND EXISTS (SELECT 1 FROM t_project p WHERE p.id = c.project_id
                      AND p.customer_id = c.customer_id AND p.deleted_flag = 0)
          AND (c.sales_user_id IS NULL OR EXISTS (SELECT 1 FROM sys_user su WHERE su.id = c.sales_user_id
                      AND su.tenant_id IS NOT NULL AND su.tenant_id = #{tenantId} AND su.deleted_flag = 0))
          AND (
            <if test="organizationIds != null and organizationIds.size() > 0">
              CASE WHEN h.id IS NULL THEN COALESCE(e.organization_id, uo.organization_id)
                   ELSE h.organization_id END
              IN <foreach collection="organizationIds" item="id" open="(" separator="," close=")">#{id}</foreach>
            </if>
            <if test="directUserIds != null and directUserIds.size() > 0">
              <if test="organizationIds != null and organizationIds.size() > 0">OR</if>
              l.sys_user_id IN <foreach collection="directUserIds" item="id" open="(" separator="," close=")">#{id}</foreach>
            </if>
            <if test="(organizationIds == null or organizationIds.size() == 0) and (directUserIds == null or directUserIds.size() == 0)">1 = 0</if>
          )
        </script>
        """)
    List<Long> selectContractIdsByOrganizationScope(
            @org.apache.ibatis.annotations.Param("organizationIds") List<Long> organizationIds,
            @org.apache.ibatis.annotations.Param("directUserIds") List<Long> directUserIds,
            @org.apache.ibatis.annotations.Param("asOf") LocalDate asOf,
            @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    @Select("""
        <script>
        SELECT DISTINCT COALESCE(e.organization_id, uo.organization_id) AS organization_id
        FROM t_contract c
        JOIN t_engineer e ON e.id = c.engineer_id AND e.tenant_id IS NOT NULL
             AND e.tenant_id = #{tenantId} AND e.deleted_flag = 0
        LEFT JOIN t_engineer_account_link l ON l.engineer_id = e.id
             AND l.tenant_id IS NOT NULL AND l.tenant_id = #{tenantId}
             AND EXISTS (SELECT 1 FROM sys_user lu WHERE lu.id = l.sys_user_id
               AND lu.tenant_id IS NOT NULL AND lu.tenant_id = #{tenantId} AND lu.deleted_flag = 0)
        LEFT JOIN t_user_organization uo ON uo.user_id = l.sys_user_id
             AND uo.tenant_id IS NOT NULL AND uo.tenant_id = #{tenantId}
             AND uo.primary_flag = 1 AND uo.deleted_flag = 0 AND uo.valid_to IS NULL
        WHERE c.deleted_flag = 0
          AND c.tenant_id IS NOT NULL AND c.tenant_id = #{tenantId}
          AND EXISTS (SELECT 1 FROM m_customer mc WHERE mc.id = c.customer_id
                      AND mc.tenant_id = #{tenantId} AND mc.deleted_flag = 0)
          AND c.project_id IS NOT NULL
          AND EXISTS (SELECT 1 FROM t_project p WHERE p.id = c.project_id
                      AND p.customer_id = c.customer_id AND p.deleted_flag = 0)
          AND (c.sales_user_id IS NULL OR EXISTS (SELECT 1 FROM sys_user su WHERE su.id = c.sales_user_id
                      AND su.tenant_id IS NOT NULL AND su.tenant_id = #{tenantId} AND su.deleted_flag = 0))
          AND COALESCE(e.organization_id, uo.organization_id) IS NOT NULL
          AND c.id IN <foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>
        </script>
        """)
    List<Long> selectOrganizationIdsByContractIds(@org.apache.ibatis.annotations.Param("ids") List<Long> ids,
                                                  @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    @Select("<script>SELECT DISTINCT c.customer_id FROM t_contract c JOIN m_customer mc ON mc.id = c.customer_id "
            + "AND mc.tenant_id = #{tenantId} AND mc.deleted_flag = 0 WHERE c.tenant_id IS NOT NULL "
            + "AND c.tenant_id = #{tenantId} AND c.deleted_flag = 0 AND c.customer_id IS NOT NULL AND c.id IN "
            + "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + CONTRACT_REFERENCE_OWNERSHIP_C + "</script>")
    List<Long> selectCustomerIdsByContractIds(@org.apache.ibatis.annotations.Param("ids") List<Long> ids,
                                              @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    @Select("<script>SELECT DISTINCT c.project_id FROM t_contract c JOIN m_customer mc ON mc.id = c.customer_id "
            + "AND mc.tenant_id = #{tenantId} AND mc.deleted_flag = 0 WHERE c.tenant_id IS NOT NULL "
            + "AND c.tenant_id = #{tenantId} AND c.deleted_flag = 0 AND c.project_id IS NOT NULL AND c.id IN "
            + "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + CONTRACT_REFERENCE_OWNERSHIP_C + "</script>")
    List<Long> selectProjectIdsByContractIds(@org.apache.ibatis.annotations.Param("ids") List<Long> ids,
                                             @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    /** 案件に紐づく要員所属組織。組織通知の宛先解決に使用する。 */
    @Select("""
        <script>
        SELECT DISTINCT COALESCE(e.organization_id, uo.organization_id)
        FROM t_contract c
        JOIN t_engineer e ON e.id = c.engineer_id AND e.tenant_id IS NOT NULL
             AND e.tenant_id = #{tenantId} AND e.deleted_flag = 0
        LEFT JOIN t_engineer_account_link l ON l.engineer_id = e.id
             AND l.tenant_id IS NOT NULL AND l.tenant_id = #{tenantId}
             AND EXISTS (SELECT 1 FROM sys_user lu WHERE lu.id = l.sys_user_id
               AND lu.tenant_id IS NOT NULL AND lu.tenant_id = #{tenantId} AND lu.deleted_flag = 0)
        LEFT JOIN t_user_organization uo ON uo.user_id = l.sys_user_id
             AND uo.tenant_id IS NOT NULL AND uo.tenant_id = #{tenantId}
             AND uo.primary_flag = 1 AND uo.deleted_flag = 0
             AND uo.valid_from &lt;= #{asOf}
             AND (uo.valid_to IS NULL OR uo.valid_to &gt;= #{asOf})
        WHERE c.deleted_flag = 0 AND c.project_id = #{projectId}
          AND c.tenant_id IS NOT NULL AND c.tenant_id = #{tenantId}
          AND EXISTS (SELECT 1 FROM m_customer mc WHERE mc.id = c.customer_id
                      AND mc.tenant_id = #{tenantId} AND mc.deleted_flag = 0)
          AND EXISTS (SELECT 1 FROM t_project p WHERE p.id = c.project_id
                      AND p.customer_id = c.customer_id AND p.deleted_flag = 0)
          AND (c.sales_user_id IS NULL OR EXISTS (SELECT 1 FROM sys_user su WHERE su.id = c.sales_user_id
                      AND su.tenant_id IS NOT NULL AND su.tenant_id = #{tenantId} AND su.deleted_flag = 0))
          AND COALESCE(e.organization_id, uo.organization_id) IS NOT NULL
        </script>
        """)
    List<Long> selectOrganizationIdsByProjectId(@org.apache.ibatis.annotations.Param("projectId") Long projectId,
                                                 @org.apache.ibatis.annotations.Param("asOf") LocalDate asOf,
                                                 @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    /** 管理会計用。契約を所属組織の有効期間・primary所属でSQL絞り込みする。 */
    @Select("""
        <script>
        SELECT c.id, c.engineer_id AS engineerId, c.customer_id AS customerId, c.project_id AS projectId,
               c.sales_user_id AS salesUserId, c.cost_center_id AS costCenterId,
               c.start_date AS startDate, c.end_date AS endDate,
               c.selling_price AS sellingPrice, c.cost_price AS costPrice, c.status,
               COALESCE(e.organization_id, uo.organization_id) AS organizationId
        FROM t_contract c
        LEFT JOIN t_engineer e ON e.id = c.engineer_id AND e.tenant_id IS NOT NULL
             AND e.tenant_id = #{tenantId} AND e.deleted_flag = 0
        LEFT JOIN t_engineer_account_link l ON l.engineer_id = c.engineer_id
             AND l.tenant_id IS NOT NULL AND l.tenant_id = #{tenantId}
             AND EXISTS (SELECT 1 FROM sys_user lu WHERE lu.id = l.sys_user_id
               AND lu.tenant_id IS NOT NULL AND lu.tenant_id = #{tenantId} AND lu.deleted_flag = 0)
        LEFT JOIN t_user_organization uo ON uo.user_id = l.sys_user_id
             AND uo.tenant_id IS NOT NULL AND uo.tenant_id = #{tenantId}
             AND uo.primary_flag = 1 AND uo.deleted_flag = 0
             AND uo.valid_from &lt;= #{monthStart}
             AND (uo.valid_to IS NULL OR uo.valid_to &gt;= #{monthStart})
        WHERE c.deleted_flag = 0
          AND c.tenant_id IS NOT NULL AND c.tenant_id = #{tenantId}
          AND EXISTS (SELECT 1 FROM m_customer mc WHERE mc.id = c.customer_id
                      AND mc.tenant_id = #{tenantId} AND mc.deleted_flag = 0)
          AND EXISTS (SELECT 1 FROM t_engineer e2 WHERE e2.id = c.engineer_id
                      AND e2.tenant_id IS NOT NULL AND e2.tenant_id = #{tenantId} AND e2.deleted_flag = 0)
          AND EXISTS (SELECT 1 FROM t_project p WHERE p.id = c.project_id
                      AND p.customer_id = c.customer_id AND p.deleted_flag = 0)
          AND (c.sales_user_id IS NULL OR EXISTS (SELECT 1 FROM sys_user su WHERE su.id = c.sales_user_id
                      AND su.tenant_id IS NOT NULL AND su.tenant_id = #{tenantId} AND su.deleted_flag = 0))
          AND c.status != '準備中'
          AND c.start_date &lt;= #{monthEnd}
          AND (c.end_date IS NULL OR c.end_date &gt;= #{monthStart})
          <if test="fullAccess == false">
            <choose>
              <when test="(allowedIds != null and allowedIds.size() > 0) or (directUserIds != null and directUserIds.size() > 0)">
                AND (
                <if test="allowedIds != null and allowedIds.size() > 0">
                  COALESCE(e.organization_id, uo.organization_id) IN
                  <foreach collection="allowedIds" item="id" open="(" separator="," close=")">#{id}</foreach>
                </if>
                <if test="directUserIds != null and directUserIds.size() > 0">
                  <if test="allowedIds != null and allowedIds.size() > 0">OR</if>
                  l.sys_user_id IN
                  <foreach collection="directUserIds" item="id" open="(" separator="," close=")">#{id}</foreach>
                </if>
                )
              </when>
              <otherwise>AND 1 = 0</otherwise>
            </choose>
          </if>
        ORDER BY c.id
        </script>
        """)
    List<ManagementAccountingContractRow> selectAccountingContracts(
            @org.apache.ibatis.annotations.Param("monthStart") LocalDate monthStart,
            @org.apache.ibatis.annotations.Param("monthEnd") LocalDate monthEnd,
            @org.apache.ibatis.annotations.Param("fullAccess") boolean fullAccess,
            @org.apache.ibatis.annotations.Param("allowedIds") List<Long> allowedIds,
            @org.apache.ibatis.annotations.Param("directUserIds") List<Long> directUserIds,
            @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    @Select("""
        <script>
        SELECT c.id, c.engineer_id AS engineerId, c.customer_id AS customerId, c.project_id AS projectId,
               c.sales_user_id AS salesUserId, c.cost_center_id AS costCenterId,
               c.start_date AS startDate, c.end_date AS endDate,
               c.selling_price AS sellingPrice, c.cost_price AS costPrice, c.status,
               COALESCE(e.organization_id, uo.organization_id) AS organizationId
        FROM t_contract c
        LEFT JOIN t_engineer e ON e.id = c.engineer_id AND e.tenant_id IS NOT NULL
             AND e.tenant_id = #{tenantId} AND e.deleted_flag = 0
        LEFT JOIN t_engineer_account_link l ON l.engineer_id = c.engineer_id
             AND l.tenant_id IS NOT NULL AND l.tenant_id = #{tenantId}
             AND EXISTS (SELECT 1 FROM sys_user lu WHERE lu.id = l.sys_user_id
               AND lu.tenant_id IS NOT NULL AND lu.tenant_id = #{tenantId} AND lu.deleted_flag = 0)
        LEFT JOIN t_user_organization uo ON uo.user_id = l.sys_user_id
             AND uo.tenant_id IS NOT NULL AND uo.tenant_id = #{tenantId}
             AND uo.primary_flag = 1 AND uo.deleted_flag = 0
             AND uo.valid_from &lt;= #{monthStart}
             AND (uo.valid_to IS NULL OR uo.valid_to &gt;= #{monthStart})
        LEFT JOIN m_organization_unit ou ON ou.id = COALESCE(e.organization_id, uo.organization_id) AND ou.deleted_flag = 0
        WHERE c.deleted_flag = 0 AND c.status != '準備中'
          AND c.tenant_id IS NOT NULL AND c.tenant_id = #{tenantId}
          AND EXISTS (SELECT 1 FROM m_customer mc WHERE mc.id = c.customer_id
                      AND mc.tenant_id = #{tenantId} AND mc.deleted_flag = 0)
          AND EXISTS (SELECT 1 FROM t_project p WHERE p.id = c.project_id
                      AND p.customer_id = c.customer_id AND p.deleted_flag = 0)
          AND EXISTS (SELECT 1 FROM t_engineer e2 WHERE e2.id = c.engineer_id
                      AND e2.tenant_id IS NOT NULL AND e2.tenant_id = #{tenantId} AND e2.deleted_flag = 0)
          AND (c.sales_user_id IS NULL OR EXISTS (SELECT 1 FROM sys_user su WHERE su.id = c.sales_user_id
                      AND su.tenant_id IS NOT NULL AND su.tenant_id = #{tenantId} AND su.deleted_flag = 0))
          AND c.start_date &lt;= #{monthEnd}
          AND (c.end_date IS NULL OR c.end_date &gt;= #{monthStart})
          <if test="customerId != null">AND c.customer_id = #{customerId}</if>
          <if test="projectId != null">AND c.project_id = #{projectId}</if>
          <if test="salesUserId != null">AND c.sales_user_id = #{salesUserId}</if>
          <if test="allowedContractIds != null">
            <choose>
              <when test="allowedContractIds.size() > 0">
                AND c.id IN <foreach collection="allowedContractIds" item="id" open="(" separator="," close=")">#{id}</foreach>
              </when>
              <otherwise>AND 1 = 0</otherwise>
            </choose>
          </if>
          <if test="costCenterId != null">AND c.cost_center_id = #{costCenterId}</if>
          <if test="legalEntityId != null">AND ou.legal_entity_id = #{legalEntityId}</if>
          <if test="legalEntityId != null">
            AND c.legal_entity_id = #{legalEntityId}
            AND EXISTS (SELECT 1 FROM t_engineer scoped_engineer
                        WHERE scoped_engineer.id = c.engineer_id
                          AND scoped_engineer.deleted_flag = 0
                          AND scoped_engineer.legal_entity_id = #{legalEntityId})
            AND EXISTS (SELECT 1 FROM t_project scoped_project
                        WHERE scoped_project.id = c.project_id
                          AND scoped_project.deleted_flag = 0
                          AND scoped_project.legal_entity_id = #{legalEntityId})
            AND EXISTS (SELECT 1 FROM m_customer scoped_customer
                        WHERE scoped_customer.id = c.customer_id
                          AND scoped_customer.deleted_flag = 0
                          AND scoped_customer.legal_entity_id = #{legalEntityId})
          </if>
          <if test="organizationId != null">AND COALESCE(e.organization_id, uo.organization_id) = #{organizationId}</if>
          <if test="fullAccess == false">
            <choose>
              <when test="(allowedIds != null and allowedIds.size() > 0) or (directUserIds != null and directUserIds.size() > 0)">
                AND (
                <if test="allowedIds != null and allowedIds.size() > 0">COALESCE(e.organization_id, uo.organization_id) IN <foreach collection="allowedIds" item="id" open="(" separator="," close=")">#{id}</foreach></if>
                <if test="directUserIds != null and directUserIds.size() > 0">
                  <if test="allowedIds != null and allowedIds.size() > 0">OR</if>
                  l.sys_user_id IN <foreach collection="directUserIds" item="id" open="(" separator="," close=")">#{id}</foreach>
                </if>
                )
              </when>
              <otherwise>AND 1 = 0</otherwise>
            </choose>
          </if>
        ORDER BY c.id
        </script>
        """)
    List<ManagementAccountingContractRow> selectAccountingContractsFiltered(
            @org.apache.ibatis.annotations.Param("monthStart") LocalDate monthStart,
            @org.apache.ibatis.annotations.Param("monthEnd") LocalDate monthEnd,
            @org.apache.ibatis.annotations.Param("fullAccess") boolean fullAccess,
            @org.apache.ibatis.annotations.Param("allowedIds") List<Long> allowedIds,
            @org.apache.ibatis.annotations.Param("directUserIds") List<Long> directUserIds,
            @org.apache.ibatis.annotations.Param("allowedContractIds") List<Long> allowedContractIds,
            @org.apache.ibatis.annotations.Param("legalEntityId") Long legalEntityId,
            @org.apache.ibatis.annotations.Param("organizationId") Long organizationId,
            @org.apache.ibatis.annotations.Param("costCenterId") Long costCenterId,
            @org.apache.ibatis.annotations.Param("customerId") Long customerId,
            @org.apache.ibatis.annotations.Param("projectId") Long projectId,
            @org.apache.ibatis.annotations.Param("salesUserId") Long salesUserId,
            @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    @Select("SELECT c.engineer_id, c.start_date, c.end_date, c.status, c.auto_renew, c.renewal_decision FROM t_contract c " +
            "JOIN m_customer mc ON mc.id = c.customer_id AND mc.tenant_id = #{tenantId} AND mc.deleted_flag = 0 " +
            "WHERE c.tenant_id IS NOT NULL AND c.tenant_id = #{tenantId} AND c.deleted_flag = 0 " +
            "AND c.status IN ('稼動中','準備中','終了') AND c.engineer_id IS NOT NULL AND c.start_date IS NOT NULL"
            + CONTRACT_REFERENCE_OWNERSHIP_C)
    List<ContractDateRangeDto> selectActiveDateRanges(@org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    /**
     * 契約番号の採番に使う、その接頭辞（{@code C-yyyyMM-}）の最後の番号。無ければ {@code null}。
     * <p>
     * 範囲は {@code t_contract.contract_no} の UNIQUE（V1。tenant を問わず DB 全体で一意）と同じ、{@code t_contract} の全行にする。
     * 論理削除した契約、顧客・要員・案件・案件の作成者・担当営業のどれかが論理削除された契約、{@code tenant_id} が NULL か別の
     * tenant の契約も含める。範囲を UNIQUE より狭めると、除いた契約がその月の最大の番号を持つ時に毎回その番号を作り、
     * {@code ContractServiceImpl#saveWithBusinessRules} の3回の再試行も同じ番号で UNIQUE に当たるので、その開始月の契約
     * （手での作成・提案や見積や注文からの契約化・自動更新の草案）が作れなくなり続ける。辞めた営業の口座や要員を消すのは普通の
     * 運用なので、一覧や参照の SQL と同じ ownership の条件（{@link #CONTRACT_REFERENCE_OWNERSHIP_C}）をここに付けてはいけない。
     * <p>
     * tenant でも絞らない。この system は 1 社 1 tenant で納品するが、UNIQUE が DB 全体なので、tenant で絞ると別の tenant や
     * tenant を特定できなかった旧行（V177 が NULL のまま残す）の番号と衝突する。この文が返すのは番号の文字列だけで、契約の中身は
     * 返さない（複数の tenant が同じ DB に居れば、振られた番号の飛びから別の tenant の件数の目安が分かる程度）。
     * <p>
     * MyBatis-Plus の論理削除（{@code logic-delete-field: deletedFlag}）は BaseMapper が注入した文と Wrapper にだけ条件を足し、
     * 手書きの {@code @Select} には足さない（tenant の条件を書き足す interceptor も登録していない。{@code MyBatisPlusConfig}）。
     * そのため、この文は名前の通り論理削除した行も読む。
     * <p>
     * 数えるのは、接頭辞の後が4桁の数字だけの番号（採番が振る形）に限る。契約の番号は API の {@code contractNo} で手で入れられる
     * （{@code ContractApiController#create} / {@code #update} が写す）ため、同じ接頭辞で形の違う番号（{@code C-202607-ABC}・
     * {@code C-202607-0009x} 等）があると、{@code MAX} が文字列の比較でそれを選び、{@code generateContractNo} の
     * {@code Integer.parseInt} が落ちて、その月の契約が作れなくなる。形の違う番号は採番が振る番号と一致しないので、数えなくても
     * UNIQUE に当たらない。照合順序（{@code utf8mb4_unicode_ci}）の上でだけ採番の番号と等しくなる番号（全角の数字・末尾の空白・
     * 小文字の {@code c-}）は数えられずに UNIQUE に当たり続けるので、{@code ContractServiceImpl} が入口で NFKC と前後の空白の除去で
     * 正規化し、{@code C-} で始まるのに採番の形でない番号を拒む（{@code normalizeContractNo} / {@code requireContractNoForm}）。
     * 長さの条件で接頭辞の後をちょうど4文字に限り、{@code REGEXP} でその4文字（末尾の4文字）が数字であることを確かめる。
     * 接頭辞の形を正規表現に書かないのは、番号の形を {@code generateContractNo} の1か所に保つため（接頭辞は数字で終わらない）。
     * 長さの条件は、{@code $} が末尾の改行の前でも一致する（MySQL の ICU も H2 の Java の正規表現も同じ）ことへの備えも兼ねる。
     * 4桁の数字に揃えた番号の中では、文字列の {@code MAX} が数の最大と一致する。{@code REGEXP} と {@code CHAR_LENGTH} は
     * MySQL 8 と H2 の MySQL mode の両方で動く。
     */
    @Select("SELECT MAX(c.contract_no) FROM t_contract c WHERE c.contract_no LIKE CONCAT(#{prefix}, '%') "
            + "AND CHAR_LENGTH(c.contract_no) = CHAR_LENGTH(#{prefix}) + 4 "
            + "AND c.contract_no REGEXP '[0-9]{4}$'")
    String selectMaxContractNoIncludingDeleted(@org.apache.ibatis.annotations.Param("prefix") String prefix);

    /**
     * 自動更新の草案の有無（{@code ContractRenewalServiceImpl#processSingleRenewal} が 1 件以上なら作らない）に使う、
     * その元の契約を指す契約の件数。
     * <p>
     * 範囲は {@code renewed_from_contract_id = originalId} の全行にする。論理削除した草案（人が消した草案を毎日作り直さないため。
     * 監査 A7-08 で決めた仕様）、要員・案件・顧客・担当営業のどれかが論理削除された草案、{@code tenant_id} が NULL か別の
     * tenant の草案も数える。草案を作る時に当たる {@code uk_contract_active_renewal_source}（V18。論理削除していない行の
     * {@code renewed_from_contract_id} で DB 全体に一意）の範囲を必ず含むようにするため。以前は一覧と同じ ownership の条件で
     * 絞っていたので、人が草案の担当営業や要員を変え、その口座や要員を後で消すと 0 件と数え、2 つ目の草案の INSERT が
     * この UNIQUE に当たった。{@code saveWithBusinessRules} はそれを番号の衝突と見なして3回再試行し、
     * {@code error.contract.numberGenerateFailed} で止まるので、毎日の自動更新が同じ契約で失敗し続けた。
     * <p>
     * tenant で絞らない。{@code originalId} は呼出元が tenant で絞って選んだ元の契約の ID で、返すのは件数だけ。
     * 論理削除の条件は手書きの {@code @Select} に足されない（{@link #selectMaxContractNoIncludingDeleted} の comment）。
     */
    @Select("SELECT COUNT(*) FROM t_contract c WHERE c.renewed_from_contract_id = #{originalId}")
    int countRenewedDraftsIncludingDeleted(@org.apache.ibatis.annotations.Param("originalId") Long originalId);

    /** 旧呼出しを残さず、更新系は selectByIdForUpdateForTenant を使用する。 */

    /**
     * 顧客ポータル用の契約一覧（SQL境界: customer_id。design §6.2）。
     * 原価・売上・営業情報はDTOへ出さない（field-inventory §3.1）。
     * esignStatusは最新の契約書cloudsign_status（業務状態への変換はJava側）。
     */
    @Select("""
        <script>
        SELECT
            c.id AS id,
            c.contract_no AS contractNo,
            c.contract_type AS contractType,
            c.status AS status,
            c.start_date AS startDate,
            c.end_date AS endDate,
            c.contract_date AS contractDate,
            c.job_description AS jobDescription,
            c.work_location AS workLocation,
            c.inspection_due_date AS inspectionDueDate,
            c.payment_due_date AS paymentDueDate,
            c.payment_method AS paymentMethod,
            c.settlement_hours_min AS settlementHoursMin,
            c.settlement_hours_max AS settlementHoursMax,
            c.acceptance_required AS acceptanceRequired,
            e.full_name AS engineerName,
            p.project_name AS projectName,
            (SELECT cd.cloudsign_status FROM t_contract_document cd
              WHERE cd.contract_id = c.id ORDER BY cd.id DESC LIMIT 1) AS esignStatus,
            EXISTS (
                SELECT 1 FROM t_document_link dl
                INNER JOIN t_document d ON d.id = dl.document_id AND d.deleted_flag = 0
                    AND d.tenant_id IS NOT NULL AND d.tenant_id = #{tenantId}
                WHERE dl.tenant_id IS NOT NULL AND dl.tenant_id = #{tenantId}
                  AND dl.target_type = 'CONTRACT' AND dl.target_id = c.id AND dl.deleted_flag = 0
                  AND d.counterparty_type = 'CUSTOMER' AND d.counterparty_id = #{customerId}
                  AND d.direction = 'OUTGOING'
                  AND (
                    (d.document_type = 'SIGNED_PDF' AND d.status NOT IN ('CANCELLED', 'DISPOSED'))
                    OR (d.document_type = 'CONTRACT' AND d.status IN ('CONFIRMED', 'AMENDED'))
                    OR (d.document_type IN ('INDIVIDUAL_CONTRACT', 'DISPATCH_NOTICE')
                        AND d.status IN ('CONFIRMED', 'AMENDED')
                        AND EXISTS (
                            SELECT 1 FROM t_document_delivery dd
                            WHERE dd.tenant_id IS NOT NULL AND dd.tenant_id = #{tenantId}
                              AND dd.contract_id = c.id
                              AND dd.document_id = d.id
                              AND dd.document_type = d.document_type
                              AND dd.delivery_status = 'DELIVERED'
                              AND (dd.generation_state IS NULL OR dd.generation_state = 'READY')
                              AND dd.deleted_flag = 0
                        ))
                  )
                  AND EXISTS (
                    SELECT 1 FROM t_document_version dv
                    WHERE dv.document_id = d.id AND dv.scan_status = 'CLEAN' AND dv.deleted_flag = 0
                      AND dv.tenant_id IS NOT NULL AND dv.tenant_id = #{tenantId}
                  )
            ) AS contractDocumentAvailable
        FROM t_contract c
        INNER JOIN t_engineer e ON e.id = c.engineer_id AND e.tenant_id IS NOT NULL
             AND e.tenant_id = #{tenantId} AND e.deleted_flag = 0
        INNER JOIN t_project p ON p.id = c.project_id AND p.customer_id = c.customer_id AND p.deleted_flag = 0
            AND (p.created_by IS NULL OR EXISTS (SELECT 1 FROM sys_user pu WHERE pu.id = p.created_by
                AND pu.tenant_id IS NOT NULL AND pu.tenant_id = #{tenantId} AND pu.deleted_flag = 0))
        WHERE c.deleted_flag = 0
          AND c.tenant_id IS NOT NULL AND c.tenant_id = #{tenantId}
          AND EXISTS (SELECT 1 FROM m_customer mc WHERE mc.id = c.customer_id
                      AND mc.tenant_id = #{tenantId} AND mc.deleted_flag = 0)
          AND (c.sales_user_id IS NULL OR EXISTS (SELECT 1 FROM sys_user su WHERE su.id = c.sales_user_id
                      AND su.tenant_id IS NOT NULL AND su.tenant_id = #{tenantId} AND su.deleted_flag = 0))
          AND c.customer_id = #{customerId}
          <!-- 社内で確定する前の「準備中」は公開しない（#653。見積・請求・注文請の公開状態限定と揃える） -->
          AND c.status IN ('稼動中', '終了', '解約')
          <if test="status != null and status != ''">AND c.status = #{status}</if>
        ORDER BY c.id DESC
        </script>
        """)
    com.baomidou.mybatisplus.extension.plugins.pagination.Page<com.ses.dto.portal.PortalContractDto> selectPortalPageDto(
            com.baomidou.mybatisplus.extension.plugins.pagination.Page<com.ses.dto.portal.PortalContractDto> page,
            @org.apache.ibatis.annotations.Param("customerId") Long customerId,
            @org.apache.ibatis.annotations.Param("status") String status,
            @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    /** 顧客ポータル用の契約詳細（SQL境界。不一致は0件→404秘匿）。 */
    @Select("""
        SELECT
            c.id AS id,
            c.contract_no AS contractNo,
            c.contract_type AS contractType,
            c.status AS status,
            c.start_date AS startDate,
            c.end_date AS endDate,
            c.contract_date AS contractDate,
            c.job_description AS jobDescription,
            c.work_location AS workLocation,
            c.inspection_due_date AS inspectionDueDate,
            c.payment_due_date AS paymentDueDate,
            c.payment_method AS paymentMethod,
            c.settlement_hours_min AS settlementHoursMin,
            c.settlement_hours_max AS settlementHoursMax,
            c.acceptance_required AS acceptanceRequired,
            e.full_name AS engineerName,
            p.project_name AS projectName,
            (SELECT cd.cloudsign_status FROM t_contract_document cd
              WHERE cd.contract_id = c.id ORDER BY cd.id DESC LIMIT 1) AS esignStatus,
            EXISTS (
                SELECT 1 FROM t_document_link dl
                INNER JOIN t_document d ON d.id = dl.document_id AND d.deleted_flag = 0
                    AND d.tenant_id IS NOT NULL AND d.tenant_id = #{tenantId}
                WHERE dl.tenant_id IS NOT NULL AND dl.tenant_id = #{tenantId}
                  AND dl.target_type = 'CONTRACT' AND dl.target_id = c.id AND dl.deleted_flag = 0
                  AND d.counterparty_type = 'CUSTOMER' AND d.counterparty_id = #{customerId}
                  AND d.direction = 'OUTGOING'
                  AND (
                    (d.document_type = 'SIGNED_PDF' AND d.status NOT IN ('CANCELLED', 'DISPOSED'))
                    OR (d.document_type = 'CONTRACT' AND d.status IN ('CONFIRMED', 'AMENDED'))
                    OR (d.document_type IN ('INDIVIDUAL_CONTRACT', 'DISPATCH_NOTICE')
                        AND d.status IN ('CONFIRMED', 'AMENDED')
                        AND EXISTS (
                            SELECT 1 FROM t_document_delivery dd
                            WHERE dd.tenant_id IS NOT NULL AND dd.tenant_id = #{tenantId}
                              AND dd.contract_id = c.id
                              AND dd.document_id = d.id
                              AND dd.document_type = d.document_type
                              AND dd.delivery_status = 'DELIVERED'
                              AND (dd.generation_state IS NULL OR dd.generation_state = 'READY')
                              AND dd.deleted_flag = 0
                        ))
                  )
                  AND EXISTS (
                    SELECT 1 FROM t_document_version dv
                    WHERE dv.document_id = d.id AND dv.scan_status = 'CLEAN' AND dv.deleted_flag = 0
                      AND dv.tenant_id IS NOT NULL AND dv.tenant_id = #{tenantId}
                  )
            ) AS contractDocumentAvailable
        FROM t_contract c
        INNER JOIN t_engineer e ON e.id = c.engineer_id AND e.tenant_id IS NOT NULL
             AND e.tenant_id = #{tenantId} AND e.deleted_flag = 0
        INNER JOIN t_project p ON p.id = c.project_id AND p.customer_id = c.customer_id AND p.deleted_flag = 0
            AND (p.created_by IS NULL OR EXISTS (SELECT 1 FROM sys_user pu WHERE pu.id = p.created_by
                AND pu.tenant_id IS NOT NULL AND pu.tenant_id = #{tenantId} AND pu.deleted_flag = 0))
        WHERE c.id = #{id} AND c.deleted_flag = 0 AND c.customer_id = #{customerId}
          AND c.status IN ('稼動中', '終了', '解約')
          AND c.tenant_id IS NOT NULL AND c.tenant_id = #{tenantId}
          AND EXISTS (SELECT 1 FROM m_customer mc WHERE mc.id = c.customer_id
                      AND mc.tenant_id = #{tenantId} AND mc.deleted_flag = 0)
          AND (c.sales_user_id IS NULL OR EXISTS (SELECT 1 FROM sys_user su WHERE su.id = c.sales_user_id
                      AND su.tenant_id IS NOT NULL AND su.tenant_id = #{tenantId} AND su.deleted_flag = 0))
        """)
    com.ses.dto.portal.PortalContractDto selectPortalDetailDto(@org.apache.ibatis.annotations.Param("id") Long id,
            @org.apache.ibatis.annotations.Param("customerId") Long customerId,
            @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    @Select("""
        <script>
        SELECT c.id, c.contract_no AS contractNo, c.engineer_id AS engineerId,
               c.customer_id AS customerId, c.project_id AS projectId,
               c.contract_type AS contractType, c.start_date AS startDate, c.end_date AS endDate,
               c.selling_price AS sellingPrice, c.cost_price AS costPrice, c.status,
               c.sales_user_id AS salesUserId, su.real_name AS salesUserName,
               e.full_name AS engineerName, cu.company_name AS customerName, p.project_name AS projectName
        FROM t_contract c
        INNER JOIN t_engineer e ON c.engineer_id = e.id AND e.tenant_id IS NOT NULL
             AND e.tenant_id = #{tenantId} AND e.deleted_flag = 0
        INNER JOIN m_customer cu ON c.customer_id = cu.id AND cu.tenant_id IS NOT NULL
             AND cu.tenant_id = #{tenantId} AND cu.deleted_flag = 0
        INNER JOIN t_project p ON c.project_id = p.id AND p.customer_id = c.customer_id AND p.deleted_flag = 0
            AND (p.created_by IS NULL OR EXISTS (SELECT 1 FROM sys_user pu WHERE pu.id = p.created_by
                AND pu.tenant_id IS NOT NULL AND pu.tenant_id = #{tenantId} AND pu.deleted_flag = 0))
        LEFT JOIN sys_user su ON c.sales_user_id = su.id AND su.tenant_id IS NOT NULL
             AND su.tenant_id = #{tenantId} AND su.deleted_flag = 0
        WHERE c.deleted_flag = 0
          AND c.tenant_id IS NOT NULL AND c.tenant_id = #{tenantId}
          AND cu.tenant_id IS NOT NULL AND cu.tenant_id = #{tenantId}
          AND (c.sales_user_id IS NULL OR su.id IS NOT NULL)
          <if test="status != null and status != ''">AND c.status = #{status}</if>
          <if test="customerId != null">AND c.customer_id = #{customerId}</if>
          <if test="engineerId != null">AND c.engineer_id = #{engineerId}</if>
          <if test="projectId != null">AND c.project_id = #{projectId}</if>
          <if test="salesUserId != null">AND c.sales_user_id = #{salesUserId}</if>
          <if test="salesUnassigned != null and salesUnassigned">AND c.sales_user_id IS NULL</if>
          <if test="contractNo != null and contractNo != ''">AND c.contract_no LIKE CONCAT('%', REPLACE(REPLACE(REPLACE(#{contractNo}, '!', '!!'), '%', '!%'), '_', '!_'), '%') ESCAPE '!'</if>
          <if test="endDateFrom != null">AND c.end_date &gt;= #{endDateFrom}</if>
          <if test="endDateTo != null">AND c.end_date &lt;= #{endDateTo}</if>
          <!-- ガント期間フィルタ (R7-08): 期間と重なる契約を取得 -->
          <if test="periodFrom != null">AND (c.end_date IS NULL OR c.end_date &gt;= #{periodFrom})</if>
          <if test="periodTo != null">AND c.start_date &lt;= #{periodTo}</if>
          <!-- データスコープ: allowedIds!=null なら担当契約のみに絞る(件数・ページングもスコープ後の値) -->
          <if test="allowedIds != null"><choose><when test="allowedIds.size() > 0">AND c.id IN <foreach collection="allowedIds" item="cid" open="(" separator="," close=")">#{cid}</foreach></when><otherwise>AND 1 = 0</otherwise></choose></if>
        ORDER BY c.id DESC
        </script>
        """)
    Page<ContractListDto> selectPageWithNames(Page<ContractListDto> page, @org.apache.ibatis.annotations.Param("status") String status,
            @org.apache.ibatis.annotations.Param("customerId") Long customerId, @org.apache.ibatis.annotations.Param("engineerId") Long engineerId,
            @org.apache.ibatis.annotations.Param("projectId") Long projectId, @org.apache.ibatis.annotations.Param("contractNo") String contractNo,
            @org.apache.ibatis.annotations.Param("endDateFrom") LocalDate endDateFrom, @org.apache.ibatis.annotations.Param("endDateTo") LocalDate endDateTo,
            @org.apache.ibatis.annotations.Param("salesUserId") Long salesUserId,
            @org.apache.ibatis.annotations.Param("salesUnassigned") Boolean salesUnassigned,
            @org.apache.ibatis.annotations.Param("periodFrom") LocalDate periodFrom,
            @org.apache.ibatis.annotations.Param("periodTo") LocalDate periodTo,
            @org.apache.ibatis.annotations.Param("allowedIds") java.util.List<Long> allowedIds,
            @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    /**
     * 契約更新カレンダー(FR-06)候補の取得。指定ステータス・終了日範囲の契約を要員/顧客/営業名付きで返す。
     * 1000件上限は呼び出し側で担保する(A7-22: 黙って欠けないよう limit+1 で取得し切り詰めを検知)。
     */
    @Select("""
        <script>
        SELECT c.id AS contractId, c.contract_no AS contractNo, c.engineer_id AS engineerId,
               c.customer_id AS customerId, c.end_date AS endDate, c.status,
               c.renewal_decision AS renewalDecision,
               c.sales_user_id AS salesUserId, su.real_name AS salesUserName,
               e.full_name AS engineerName, cu.company_name AS customerName
        FROM t_contract c
        INNER JOIN t_engineer e ON c.engineer_id = e.id AND e.tenant_id IS NOT NULL
             AND e.tenant_id = #{tenantId} AND e.deleted_flag = 0
        INNER JOIN m_customer cu ON c.customer_id = cu.id AND cu.tenant_id IS NOT NULL
             AND cu.tenant_id = #{tenantId} AND cu.deleted_flag = 0
        INNER JOIN t_project p ON c.project_id = p.id AND p.customer_id = c.customer_id AND p.deleted_flag = 0
            AND (p.created_by IS NULL OR EXISTS (SELECT 1 FROM sys_user pu WHERE pu.id = p.created_by
                AND pu.tenant_id IS NOT NULL AND pu.tenant_id = #{tenantId} AND pu.deleted_flag = 0))
        LEFT JOIN sys_user su ON c.sales_user_id = su.id AND su.tenant_id IS NOT NULL
             AND su.tenant_id = #{tenantId} AND su.deleted_flag = 0
        WHERE c.deleted_flag = 0
          AND c.tenant_id IS NOT NULL AND c.tenant_id = #{tenantId}
          AND cu.tenant_id IS NOT NULL AND cu.tenant_id = #{tenantId}
          AND (c.sales_user_id IS NULL OR su.id IS NOT NULL)
          AND c.status = #{status}
          AND c.end_date IS NOT NULL
          AND c.end_date &gt;= #{endDateFrom}
          AND c.end_date &lt;= #{endDateTo}
          <if test="allowedIds != null"><choose><when test="allowedIds.size() > 0">AND c.id IN <foreach collection="allowedIds" item="cid" open="(" separator="," close=")">#{cid}</foreach></when><otherwise>AND 1 = 0</otherwise></choose></if>
        ORDER BY c.end_date ASC
        <if test="limit != null">LIMIT #{limit}</if>
        </script>
        """)
    java.util.List<RenewalCalendarItemDto> selectRenewalCalendarCandidates(
            @org.apache.ibatis.annotations.Param("status") String status,
            @org.apache.ibatis.annotations.Param("endDateFrom") LocalDate endDateFrom,
            @org.apache.ibatis.annotations.Param("endDateTo") LocalDate endDateTo,
            @org.apache.ibatis.annotations.Param("allowedIds") java.util.List<Long> allowedIds,
            @org.apache.ibatis.annotations.Param("limit") Integer limit,
            @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    /**
     * 指定した元契約群を親とする更新ドラフト(renewed_from_contract_id)の状態のみを返す。
     * 状態導出(DRAFT有/確定判定)専用の軽量クエリ。
     */
    @Select("""
        <script>
        SELECT renewed_from_contract_id AS renewedFromContractId, status
        FROM t_contract c
        JOIN m_customer mc ON mc.id = c.customer_id AND mc.tenant_id = #{tenantId} AND mc.deleted_flag = 0
        WHERE c.deleted_flag = 0 AND c.tenant_id IS NOT NULL AND c.tenant_id = #{tenantId}
          AND renewed_from_contract_id IN
        <foreach collection="ids" item="i" open="(" separator="," close=")">#{i}</foreach>
          """ + CONTRACT_REFERENCE_OWNERSHIP_C + """
        </script>
        """)
    java.util.List<ContractDraftStatusDto> selectDraftStatusesByOriginalIds(
            @org.apache.ibatis.annotations.Param("ids") java.util.List<Long> ids,
            @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    /*
     * 旧テスト/内部拡張向けの互換委譲。SQLを持たず、必ず明示的なtenant-awareメソッドへ委譲する。
     * 新規コードでは上記のtenant引数付きメソッドだけを使用すること。
     */
    @Deprecated
    default Contract selectByIdForUpdate(Long id) {
        return selectByIdForUpdateForTenant(id,
                com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext());
    }

    @Deprecated
    default Page<ContractListDto> selectPageWithNames(Page<ContractListDto> page, String status,
            Long customerId, Long engineerId, Long projectId, String contractNo,
            LocalDate endDateFrom, LocalDate endDateTo, Long salesUserId, Boolean salesUnassigned,
            LocalDate periodFrom, LocalDate periodTo, java.util.List<Long> allowedIds) {
        return selectPageWithNames(page, status, customerId, engineerId, projectId, contractNo,
                endDateFrom, endDateTo, salesUserId, salesUnassigned, periodFrom, periodTo,
                allowedIds, com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext());
    }

    @Deprecated
    default List<ContractDateRangeDto> selectActiveDateRanges() {
        return selectActiveDateRanges(com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext());
    }

    @Deprecated
    default List<RenewalCalendarItemDto> selectRenewalCalendarCandidates(String status,
            LocalDate endDateFrom, LocalDate endDateTo, java.util.List<Long> allowedIds, Integer limit) {
        return selectRenewalCalendarCandidates(status, endDateFrom, endDateTo, allowedIds, limit,
                com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext());
    }

    @Deprecated
    default List<ContractDraftStatusDto> selectDraftStatusesByOriginalIds(java.util.List<Long> ids) {
        return selectDraftStatusesByOriginalIds(ids,
                com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext());
    }

    @Deprecated
    default List<ManagementAccountingContractRow> selectAccountingContracts(LocalDate monthStart,
            LocalDate monthEnd, boolean fullAccess, List<Long> allowedIds, List<Long> directUserIds) {
        return selectAccountingContracts(monthStart, monthEnd, fullAccess, allowedIds, directUserIds,
                com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext());
    }

    @Deprecated
    default List<ManagementAccountingContractRow> selectAccountingContractsFiltered(LocalDate monthStart,
            LocalDate monthEnd, boolean fullAccess, List<Long> allowedIds, List<Long> directUserIds,
            List<Long> allowedContractIds, Long legalEntityId, Long organizationId, Long costCenterId,
            Long customerId, Long projectId, Long salesUserId) {
        return selectAccountingContractsFiltered(monthStart, monthEnd, fullAccess, allowedIds, directUserIds,
                allowedContractIds, legalEntityId, organizationId, costCenterId, customerId, projectId,
                salesUserId, com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext());
    }

    @Deprecated
    default List<Long> selectOrganizationIdsByContractIds(List<Long> contractIds) {
        return selectOrganizationIdsByContractIds(contractIds,
                com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext());
    }
}
