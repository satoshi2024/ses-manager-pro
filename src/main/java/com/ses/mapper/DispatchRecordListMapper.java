package com.ses.mapper;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.dto.dispatch.DispatchRecordListKey;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDate;
import java.util.Collection;

/**
 * 派遣の記録4表をまたぐ一覧（#1022）。有効な行（取消行・訂正や取消で置き換わった行を除く）を
 * DBで絞り、1ページ分のキーだけを返す。全件をアプリへ読み込まないために使う。
 */
@Mapper
public interface DispatchRecordListMapper {

    /**
     * 未処理の苦情を先に、日付の新しい順で返す。
     *
     * @param allowedContractIds データ範囲の契約（範囲の制限が無ければnull。空なら該当なし）
     * @param allowedEngineerIds データ範囲の要員（契約の無い記録に使う）
     */
    @Select("""
            <script>
            SELECT r.kind, r.event_id, r.unresolved FROM (
              SELECT 'complaints' AS kind, h.event_id, h.contract_id, h.worker_id,
                     COALESCE(h.processed_on, h.received_at) AS record_date, h.occurred_at, CASE WHEN EXISTS (
                         SELECT 1 FROM t_compliance_complaint_history c
                         WHERE c.tenant_id = h.tenant_id AND (c.id = h.id OR c.case_id = h.case_id)
                           AND c.event_type != 'CANCELLED' AND CHAR_LENGTH(c.resolution) > 0
                           AND NOT EXISTS (SELECT 1 FROM t_compliance_complaint_history cs
                                           WHERE cs.tenant_id = c.tenant_id
                                             AND cs.supersedes_event_id = c.event_id)
                     ) THEN 0 ELSE 1 END AS unresolved
              FROM t_compliance_complaint_history h
              WHERE h.tenant_id = #{tenantId} AND h.event_type != 'CANCELLED'
                AND NOT EXISTS (SELECT 1 FROM t_compliance_complaint_history s
                                WHERE s.tenant_id = h.tenant_id AND s.supersedes_event_id = h.event_id)
              UNION ALL
              SELECT 'trainings' AS kind, h.event_id, h.contract_id, h.worker_id,
                     COALESCE(CAST(h.started_at AS DATE), h.training_date) AS record_date, h.occurred_at, 0 AS unresolved
              FROM t_training_history h
              WHERE h.tenant_id = #{tenantId} AND h.event_type != 'CANCELLED'
                AND NOT EXISTS (SELECT 1 FROM t_training_history s
                                WHERE s.tenant_id = h.tenant_id AND s.supersedes_event_id = h.event_id)
              UNION ALL
              SELECT 'consultings' AS kind, h.event_id, h.contract_id, h.worker_id,
                     h.consulting_date AS record_date, h.occurred_at, 0 AS unresolved
              FROM t_career_consulting_history h
              WHERE h.tenant_id = #{tenantId} AND h.event_type != 'CANCELLED'
                AND NOT EXISTS (SELECT 1 FROM t_career_consulting_history s
                                WHERE s.tenant_id = h.tenant_id AND s.supersedes_event_id = h.event_id)
              UNION ALL
              SELECT 'stability' AS kind, h.event_id, h.contract_id, h.worker_id,
                     COALESCE(h.implemented_on, h.hearing_on, h.request_at) AS record_date, h.occurred_at, 0 AS unresolved
              FROM t_employment_stability_history h
              WHERE h.tenant_id = #{tenantId} AND h.event_type != 'CANCELLED'
                AND NOT EXISTS (SELECT 1 FROM t_employment_stability_history s
                                WHERE s.tenant_id = h.tenant_id AND s.supersedes_event_id = h.event_id)
            ) r
            <where>
              <if test="kind != null">AND r.kind = #{kind}</if>
              <if test="workerId != null">AND r.worker_id = #{workerId}</if>
              <if test="contractId != null">AND r.contract_id = #{contractId}</if>
              <if test="customerId != null">
                AND r.contract_id IN (SELECT ct.id FROM t_contract ct WHERE ct.tenant_id = #{tenantId}
                                      AND ct.customer_id = #{customerId} AND ct.deleted_flag = 0)
              </if>
              <if test="from != null">AND r.record_date &gt;= #{from}</if>
              <if test="to != null">AND r.record_date &lt;= #{to}</if>
              <if test="allowedContractIds != null">
                AND (
                  <choose>
                    <when test="allowedContractIds.isEmpty()">1 = 0</when>
                    <otherwise>r.contract_id IN
                      <foreach collection="allowedContractIds" item="id" open="(" separator="," close=")">#{id}</foreach>
                    </otherwise>
                  </choose>
                  <if test="allowedEngineerIds != null and !allowedEngineerIds.isEmpty()">
                    OR (r.contract_id IS NULL AND r.worker_id IN
                      <foreach collection="allowedEngineerIds" item="id" open="(" separator="," close=")">#{id}</foreach>)
                  </if>
                )
              </if>
            </where>
            ORDER BY r.unresolved DESC, r.record_date DESC, r.occurred_at DESC, r.event_id DESC
            </script>
            """)
    Page<DispatchRecordListKey> selectEffectivePage(Page<DispatchRecordListKey> page,
                                                    @Param("tenantId") String tenantId,
                                                    @Param("kind") String kind,
                                                    @Param("workerId") Long workerId,
                                                    @Param("customerId") Long customerId,
                                                    @Param("contractId") Long contractId,
                                                    @Param("from") LocalDate from,
                                                    @Param("to") LocalDate to,
                                                    @Param("allowedContractIds") Collection<Long> allowedContractIds,
                                                    @Param("allowedEngineerIds") Collection<Long> allowedEngineerIds);
}
