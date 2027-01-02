package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.Invoice;
import com.ses.dto.invoice.InvoiceBalanceDto;
import com.ses.dto.invoice.UnbilledWorkRecordDto;
import com.ses.dto.invoice.WorkRecordEngineerNameDto;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Collection;

@Mapper
public interface InvoiceMapper extends BaseMapper<Invoice> {

    /** 顧客ヘルス集計用。請求書にtenantを持たせず、m_customer ownershipで限定する。 */
    @Select("""
        <script>
        SELECT i.* FROM t_invoice i
        INNER JOIN m_customer c ON c.id = i.customer_id
                               AND c.tenant_id = #{tenantId}
                               AND c.deleted_flag = 0
        WHERE i.deleted_flag = 0
          AND i.customer_id IN
          <foreach collection="customerIds" item="id" open="(" separator="," close=")">#{id}</foreach>
        ORDER BY i.customer_id, i.id
        </script>
        """)
    List<Invoice> selectByCustomerIdsForTenant(@Param("customerIds") Collection<Long> customerIds,
                                               @Param("tenantId") String tenantId);

    /** 承認最終適用の対象行をロックして取得する。request行→invoice行の順で呼び出す。 */
    @Select("SELECT * FROM t_invoice WHERE id = #{id} AND deleted_flag = 0 FOR UPDATE")
    Invoice selectByIdForUpdate(@Param("id") Long id);

    /** 会計連携プレビュー用の組織スコープ付き取得 (R1-P1-06 / design §5.1, §5.2)。権限外は null。 */
    @Select("""
        <script>
        SELECT i.* FROM t_invoice i
        WHERE i.id = #{id} AND i.deleted_flag = 0
          AND (
            <if test="orgIds.size() == 0">1 = 0</if>
            <if test="orgIds.size() > 0">
              EXISTS (
                SELECT 1 FROM m_cost_center cc
                WHERE cc.id = i.cost_center_id AND cc.organization_id IS NOT NULL
                  AND cc.organization_id IN <foreach collection="orgIds" item="oid" open="(" separator="," close=")">#{oid}</foreach>
              )
              OR (
                NOT EXISTS (
                  SELECT 1 FROM m_cost_center cc WHERE cc.id = i.cost_center_id AND cc.organization_id IS NOT NULL
                )
                AND EXISTS (
                  SELECT 1 FROM t_invoice_item ii0
                  JOIN t_work_record wr0 ON wr0.id = ii0.work_record_id
                  JOIN t_contract c0 ON c0.id = wr0.contract_id AND c0.deleted_flag = 0
                  JOIN t_user_organization uo0 ON uo0.user_id = c0.sales_user_id
                       AND uo0.primary_flag = 1 AND uo0.deleted_flag = 0
                       AND uo0.valid_from &lt;= COALESCE(i.issued_date,
                           CASE WHEN i.billing_month IS NULL OR i.billing_month = '' THEN CURRENT_DATE
                                ELSE CAST(CONCAT(TRIM(i.billing_month), '-01') AS DATE) + INTERVAL '1' MONTH - INTERVAL '1' DAY
                           END)
                       AND (uo0.valid_to IS NULL OR uo0.valid_to &gt;= COALESCE(i.issued_date,
                           CASE WHEN i.billing_month IS NULL OR i.billing_month = '' THEN CURRENT_DATE
                                ELSE CAST(CONCAT(TRIM(i.billing_month), '-01') AS DATE) + INTERVAL '1' MONTH - INTERVAL '1' DAY
                           END))
                  WHERE ii0.invoice_id = i.id
                    AND ii0.id = (SELECT MIN(ii1.id) FROM t_invoice_item ii1 WHERE ii1.invoice_id = i.id AND ii1.work_record_id IS NOT NULL)
                    AND uo0.organization_id IN <foreach collection="orgIds" item="oid" open="(" separator="," close=")">#{oid}</foreach>
                )
              )
            </if>
          )
        </script>
        """)
    Invoice selectForPreviewScoped(@Param("id") Long id, @Param("orgIds") java.util.List<Long> orgIds);

    /** 月次照合 (売上母集団) の組織スコープ付き一覧 (R1-P1-06 / design §5.1)。 */
    @Select("""
        <script>
        SELECT i.* FROM t_invoice i
        WHERE i.billing_month = #{month} AND i.deleted_flag = 0
          AND (
            <if test="orgIds.size() == 0">1 = 0</if>
            <if test="orgIds.size() > 0">
              EXISTS (
                SELECT 1 FROM m_cost_center cc
                WHERE cc.id = i.cost_center_id AND cc.organization_id IS NOT NULL
                  AND cc.organization_id IN <foreach collection="orgIds" item="oid" open="(" separator="," close=")">#{oid}</foreach>
              )
              OR (
                NOT EXISTS (
                  SELECT 1 FROM m_cost_center cc WHERE cc.id = i.cost_center_id AND cc.organization_id IS NOT NULL
                )
                AND EXISTS (
                  SELECT 1 FROM t_invoice_item ii0
                  JOIN t_work_record wr0 ON wr0.id = ii0.work_record_id
                  JOIN t_contract c0 ON c0.id = wr0.contract_id AND c0.deleted_flag = 0
                  JOIN t_user_organization uo0 ON uo0.user_id = c0.sales_user_id
                       AND uo0.primary_flag = 1 AND uo0.deleted_flag = 0
                       AND uo0.valid_from &lt;= COALESCE(i.issued_date,
                           CASE WHEN i.billing_month IS NULL OR i.billing_month = '' THEN CURRENT_DATE
                                ELSE CAST(CONCAT(TRIM(i.billing_month), '-01') AS DATE) + INTERVAL '1' MONTH - INTERVAL '1' DAY
                           END)
                       AND (uo0.valid_to IS NULL OR uo0.valid_to &gt;= COALESCE(i.issued_date,
                           CASE WHEN i.billing_month IS NULL OR i.billing_month = '' THEN CURRENT_DATE
                                ELSE CAST(CONCAT(TRIM(i.billing_month), '-01') AS DATE) + INTERVAL '1' MONTH - INTERVAL '1' DAY
                           END))
                  WHERE ii0.invoice_id = i.id
                    AND ii0.id = (SELECT MIN(ii1.id) FROM t_invoice_item ii1 WHERE ii1.invoice_id = i.id AND ii1.work_record_id IS NOT NULL)
                    AND uo0.organization_id IN <foreach collection="orgIds" item="oid" open="(" separator="," close=")">#{oid}</foreach>
                )
              )
            </if>
          )
        </script>
        """)
    List<Invoice> selectForReconciliationScoped(@Param("month") String month, @Param("orgIds") java.util.List<Long> orgIds);

    /**
     * 組織scopeの請求書ID。会計ジョブの相関形（{@code IntegrationJobMapper}）と同じ条件を保つこと。
     * 直属の分岐に {@code IS NOT NULL} が要るのは、アカウント連携の無い明細では
     * {@code NOT (false OR NULL)} が NULL になり、直属ユーザーが居るだけで範囲外・帰属不明の明細が
     * 「悪い明細」に数えられなくなるため。
     * 凍結済みでも organization_id が NULL の行（#681。履歴を見ずに凍結された既存行）は、
     * 対象月時点で有効な要員会計履歴という証明できる帰属だけで補う。履歴なし・UNKNOWN・NULLは
     * 未配賦のままで、現在の所属へは広げない（BP支払・勤怠・会計ジョブの同条件も同じ規則）。
     */
    @Select("""
        <script>
        SELECT i.id
        FROM t_invoice i
        WHERE i.deleted_flag = 0
          AND EXISTS (SELECT 1 FROM t_invoice_item ii0 WHERE ii0.invoice_id = i.id)
          AND NOT EXISTS (
            SELECT 1
            FROM t_invoice_item ii
            LEFT JOIN t_work_record w ON w.id = ii.work_record_id
            LEFT JOIN t_contract c ON c.id = w.contract_id AND c.deleted_flag = 0
            LEFT JOIN t_engineer e ON e.id = c.engineer_id AND e.deleted_flag = 0
            LEFT JOIN t_engineer_account_link l ON l.engineer_id = e.id
            LEFT JOIN t_user_organization uo ON uo.user_id = l.sys_user_id
                 AND uo.primary_flag = 1 AND uo.deleted_flag = 0
                 AND uo.valid_from &lt;= #{asOf}
                 AND (uo.valid_to IS NULL OR uo.valid_to &gt;= #{asOf})
            WHERE ii.invoice_id = i.id
              AND NOT (
                <if test="organizationIds != null and organizationIds.size() > 0">
                  CASE WHEN w.accounting_dimension_frozen = 1
                       THEN COALESCE(w.organization_id, (SELECT CASE WHEN eh.organization_history_status = 'UNKNOWN' THEN NULL ELSE eh.organization_id END FROM t_engineer_accounting_history eh WHERE eh.engineer_id = e.id AND eh.deleted_flag = 0 AND w.work_month IS NOT NULL AND TRIM(w.work_month) &lt;&gt; '' AND ((eh.valid_from &lt;= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) AND (eh.valid_to IS NULL OR eh.valid_to &gt;= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE))) OR (eh.valid_from &gt; CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) AND NOT EXISTS (SELECT 1 FROM t_engineer_accounting_history eh0 WHERE eh0.engineer_id = eh.engineer_id AND eh0.deleted_flag = 0 AND eh0.valid_from &lt;= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE)))) ORDER BY CASE WHEN eh.valid_from &lt;= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN 0 ELSE 1 END, CASE WHEN eh.valid_from &lt;= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN eh.valid_from END DESC, CASE WHEN eh.valid_from &gt; CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN eh.valid_from END ASC, CASE WHEN eh.valid_from &lt;= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN eh.id END DESC, CASE WHEN eh.valid_from &gt; CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN eh.id END ASC LIMIT 1))
                       ELSE COALESCE(e.organization_id, uo.organization_id)
                  END IS NOT NULL
                  AND CASE WHEN w.accounting_dimension_frozen = 1
                           THEN COALESCE(w.organization_id, (SELECT CASE WHEN eh.organization_history_status = 'UNKNOWN' THEN NULL ELSE eh.organization_id END FROM t_engineer_accounting_history eh WHERE eh.engineer_id = e.id AND eh.deleted_flag = 0 AND w.work_month IS NOT NULL AND TRIM(w.work_month) &lt;&gt; '' AND ((eh.valid_from &lt;= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) AND (eh.valid_to IS NULL OR eh.valid_to &gt;= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE))) OR (eh.valid_from &gt; CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) AND NOT EXISTS (SELECT 1 FROM t_engineer_accounting_history eh0 WHERE eh0.engineer_id = eh.engineer_id AND eh0.deleted_flag = 0 AND eh0.valid_from &lt;= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE)))) ORDER BY CASE WHEN eh.valid_from &lt;= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN 0 ELSE 1 END, CASE WHEN eh.valid_from &lt;= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN eh.valid_from END DESC, CASE WHEN eh.valid_from &gt; CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN eh.valid_from END ASC, CASE WHEN eh.valid_from &lt;= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN eh.id END DESC, CASE WHEN eh.valid_from &gt; CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN eh.id END ASC LIMIT 1))
                           ELSE COALESCE(e.organization_id, uo.organization_id)
                      END IN <foreach collection="organizationIds" item="id" open="(" separator="," close=")">#{id}</foreach>
                </if>
                <if test="directUserIds != null and directUserIds.size() > 0">
                  <if test="organizationIds != null and organizationIds.size() > 0">OR</if>
                  (l.sys_user_id IS NOT NULL
                   AND l.sys_user_id IN <foreach collection="directUserIds" item="id" open="(" separator="," close=")">#{id}</foreach>)
                </if>
                <if test="(organizationIds == null or organizationIds.size() == 0) and (directUserIds == null or directUserIds.size() == 0)">1 = 0</if>
              )
          )
        </script>
        """)
    List<Long> selectInvoiceIdsByOrganizationScope(
            @Param("organizationIds") List<Long> organizationIds,
            @Param("directUserIds") List<Long> directUserIds,
            @Param("asOf") java.time.LocalDate asOf);

    @Select("SELECT MAX(invoice_no) FROM t_invoice WHERE invoice_no LIKE CONCAT(#{prefix}, '%')")
    String selectMaxInvoiceNoIncludingDeleted(@Param("prefix") String prefix);

    /** エイジング用の法人・組織scope/DataScopeをDB側で適用した残高一覧（#1537）。 */
    @Select("""
        <script>
        SELECT
            i.id            AS invoiceId,
            i.invoice_no    AS invoiceNo,
            i.customer_id   AS customerId,
            c.company_name  AS customerName,
            c.company_name_kana AS customerNameKana,
            i.billing_month AS billingMonth,
            i.status        AS status,
            i.total         AS total,
            COALESCE(p.paid_total, 0)                 AS paidTotal,
            i.total + COALESCE(r.returned_total, 0) - COALESCE(p.paid_total, 0) AS balance,
            i.due_date      AS dueDate
        FROM t_invoice i
        INNER JOIN m_customer c ON i.customer_id = c.id
          AND c.tenant_id IS NOT NULL AND c.tenant_id = #{tenantId}
          AND c.deleted_flag = 0
        LEFT JOIN (
            SELECT invoice_id, SUM(amount + fee) AS paid_total
            FROM t_invoice_payment
            WHERE cancelled_flag = 0
            GROUP BY invoice_id
        ) p ON p.invoice_id = i.id
        LEFT JOIN (
            SELECT original_invoice_id, SUM(total) AS returned_total
            FROM t_invoice
            WHERE invoice_type = 'RETURN' AND deleted_flag = 0
              AND original_invoice_id IS NOT NULL
            GROUP BY original_invoice_id
        ) r ON r.original_invoice_id = i.id
        WHERE i.deleted_flag = 0
          AND c.tenant_id = #{tenantId}
          AND i.status &lt;&gt; '入金済'
          AND i.status &lt;&gt; '返還済'
          AND (i.invoice_type IS NULL OR i.invoice_type &lt;&gt; 'RETURN')
          AND i.total + COALESCE(r.returned_total, 0) - COALESCE(p.paid_total, 0) &gt; 0
          <if test="legalEntityId != null">
            AND i.legal_entity_id = #{legalEntityId}
            AND c.legal_entity_id = #{legalEntityId}
          </if>
          <if test="invoiceIds != null">
            <choose>
              <when test="invoiceIds.size() == 0">AND 1 = 0</when>
              <otherwise>AND i.id IN <foreach collection="invoiceIds" item="id" open="(" separator="," close=")">#{id}</foreach></otherwise>
            </choose>
          </if>
          <if test="customerIds != null">
            <choose>
              <when test="customerIds.size() == 0">AND 1 = 0</when>
              <otherwise>AND i.customer_id IN <foreach collection="customerIds" item="id" open="(" separator="," close=")">#{id}</foreach></otherwise>
            </choose>
          </if>
        ORDER BY i.customer_id, i.due_date
        </script>
    """)
    List<InvoiceBalanceDto> selectOutstandingBalancesScoped(
            @Param("tenantId") String tenantId,
            @Param("legalEntityId") Long legalEntityId,
            @Param("invoiceIds") List<Long> invoiceIds,
            @Param("customerIds") List<Long> customerIds);

    /**
     * 督促画面用（#1512）。選んだ請求書の請求額・入金済み・残高を返す。
     * 入金済み等で残高0の請求書も落とさず返す（送る前に分かるように）。
     * 請求額は返還を差し引いた実効請求額で、画面上で
     * 「請求額 − 入金済み = 残高」が追えるようにする（#1512 review 中2）。
     * 全額返還済・入金行0件の旧入金済は残高0、過入金・返還超過でも
     * 残高は負にせず0下限にする（一括督促の残高合計を相殺させない）。
     * tenant・法人（legalEntityId。詳細と同じ範囲。#1537）・組織scope（invoiceIds）・
     * 担当scope（customerIds）は呼び出し側で絞る。legalEntityId が null なのは
     * 明示tenantだけの定時・内部batch文脈だけ。
     */
    @Select("""
        <script>
        SELECT
            i.id            AS invoiceId,
            i.invoice_no    AS invoiceNo,
            i.customer_id   AS customerId,
            c.company_name  AS customerName,
            c.company_name_kana AS customerNameKana,
            i.billing_month AS billingMonth,
            i.status        AS status,
            GREATEST(i.total + COALESCE(r.returned_total, 0), 0) AS total,
            GREATEST(i.total + COALESCE(r.returned_total, 0), 0)
              - CASE
                  WHEN i.status = '返還済' THEN 0
                  WHEN i.status = '入金済' AND p.paid_total IS NULL THEN 0
                  ELSE GREATEST(i.total + COALESCE(r.returned_total, 0)
                                - COALESCE(p.paid_total, 0), 0)
                END AS paidTotal,
            CASE
              WHEN i.status = '返還済' THEN 0
              WHEN i.status = '入金済' AND p.paid_total IS NULL THEN 0
              ELSE GREATEST(i.total + COALESCE(r.returned_total, 0)
                            - COALESCE(p.paid_total, 0), 0)
            END AS balance,
            i.due_date      AS dueDate
        FROM t_invoice i
        INNER JOIN m_customer c ON i.customer_id = c.id
          AND c.tenant_id IS NOT NULL AND c.tenant_id = #{tenantId}
          AND c.deleted_flag = 0
        LEFT JOIN (
            SELECT invoice_id, SUM(amount + fee) AS paid_total
            FROM t_invoice_payment
            WHERE cancelled_flag = 0
            GROUP BY invoice_id
        ) p ON p.invoice_id = i.id
        LEFT JOIN (
            SELECT original_invoice_id, SUM(total) AS returned_total
            FROM t_invoice
            WHERE invoice_type = 'RETURN' AND deleted_flag = 0
              AND original_invoice_id IS NOT NULL
            GROUP BY original_invoice_id
        ) r ON r.original_invoice_id = i.id
        WHERE i.deleted_flag = 0
          AND (i.invoice_type IS NULL OR i.invoice_type &lt;&gt; 'RETURN')
          AND i.id IN <foreach collection="targetInvoiceIds" item="id" open="(" separator="," close=")">#{id}</foreach>
          <if test="legalEntityId != null">
            AND i.legal_entity_id = #{legalEntityId}
            AND c.legal_entity_id = #{legalEntityId}
          </if>
          <if test="invoiceIds != null">
            <choose>
              <when test="invoiceIds.size() == 0">AND 1 = 0</when>
              <otherwise>AND i.id IN <foreach collection="invoiceIds" item="id" open="(" separator="," close=")">#{id}</foreach></otherwise>
            </choose>
          </if>
          <if test="customerIds != null">
            <choose>
              <when test="customerIds.size() == 0">AND 1 = 0</when>
              <otherwise>AND i.customer_id IN <foreach collection="customerIds" item="id" open="(" separator="," close=")">#{id}</foreach></otherwise>
            </choose>
          </if>
        ORDER BY i.due_date, i.id
        </script>
    """)
    List<InvoiceBalanceDto> selectReminderBalances(
            @Param("tenantId") String tenantId,
            @Param("legalEntityId") Long legalEntityId,
            @Param("targetInvoiceIds") List<Long> targetInvoiceIds,
            @Param("invoiceIds") List<Long> invoiceIds,
            @Param("customerIds") List<Long> customerIds);

    @Select("""
        SELECT
            w.id AS workRecordId,
            w.billing_amount AS billingAmount,
            e.full_name AS engineerName,
            p.project_name AS projectName,
            COALESCE(w.applied_selling_price,
                     (SELECT ph.selling_price FROM t_contract_price_history ph
                      WHERE ph.contract_id = c.id AND ph.apply_from_month <= #{billingMonth}
                      ORDER BY ph.apply_from_month DESC, ph.id DESC LIMIT 1),
                     c.selling_price) AS sellingPrice,
            c.settlement_hours_min AS settlementHoursMin,
            c.settlement_hours_max AS settlementHoursMax,
            c.settlement_unit_minutes AS settlementUnitMinutes,
            c.settlement_method AS contractSettlementMethod,
            c.over_unit_price AS contractOverUnitPrice,
            c.under_unit_price AS contractUnderUnitPrice,
            c.contract_type AS contractType,
            c.start_date AS contractStartDate,
            c.end_date AS contractEndDate,
            e.initial_name AS engineerInitialName,
            e.full_name_kana AS engineerNameKana,
            w.actual_hours AS actualHours,
            w.over_hours AS overHours,
            w.under_hours AS underHours,
            w.over_unit_price AS overUnitPrice,
            w.under_unit_price AS underUnitPrice
        FROM t_work_record w
        INNER JOIN t_contract c ON w.contract_id = c.id
        INNER JOIN t_engineer e ON c.engineer_id = e.id
        INNER JOIN t_project p ON c.project_id = p.id
        WHERE c.customer_id = #{customerId}
          AND c.deleted_flag = 0
          AND w.work_month = #{billingMonth}
          AND w.status = '確定'
          AND ((c.acceptance_required = 0 AND c.acceptance_exemption_reason IS NOT NULL AND TRIM(c.acceptance_exemption_reason) != '') OR EXISTS (
              SELECT 1 FROM t_acceptance a
              WHERE a.contract_id = c.id AND a.work_month = w.work_month
                AND a.status = '検収済' AND a.deleted_flag = 0
          ))
          AND w.id NOT IN (
              SELECT it.work_record_id FROM t_invoice_item it
              JOIN t_invoice i ON it.invoice_id = i.id AND i.deleted_flag = 0
              WHERE it.work_record_id IS NOT NULL
                AND i.status != '返還済'
          )
          AND NOT EXISTS (
              SELECT 1 FROM t_invoice_item rit
              JOIN t_invoice ri ON ri.id = rit.invoice_id AND ri.deleted_flag = 0
                   AND ri.status = '返還済'
              JOIN t_invoice ret ON ret.original_invoice_id = ri.id
                   AND ret.invoice_type = 'RETURN' AND ret.deleted_flag = 0
                   AND ret.rebill_excluded_flag = 1
              WHERE rit.work_record_id = w.id
          )
        ORDER BY w.id
    """)
    List<UnbilledWorkRecordDto> selectUnbilledWorkRecords(@Param("customerId") Long customerId, @Param("billingMonth") String billingMonth);

    /**
     * 実績IDから要員名情報を引く（#864: 既存明細の「- 様」表示フォールバック用）。
     * 請求書自体の認可は呼び出し側で済んでいるため、ここでは表示名解決だけを行う。
     */
    @Select("""
        <script>
        SELECT w.id AS workRecordId,
               e.initial_name AS initialName,
               e.full_name_kana AS fullNameKana,
               e.full_name AS fullName
        FROM t_work_record w
        INNER JOIN t_contract c ON w.contract_id = c.id
        INNER JOIN t_engineer e ON c.engineer_id = e.id
        WHERE w.id IN <foreach collection="workRecordIds" item="id" open="(" separator="," close=")">#{id}</foreach>
        </script>
        """)
    List<WorkRecordEngineerNameDto> selectEngineerNamesByWorkRecordIds(
            @Param("workRecordIds") List<Long> workRecordIds);

    /** 請求生成前に、実績から辿る契約・要員・案件・顧客の法人を一括再認可する。 */
    @Select("""
        <script>
        SELECT c.legal_entity_id
        FROM t_work_record w
        JOIN t_contract c ON c.id = w.contract_id AND c.deleted_flag = 0
        JOIN t_engineer e ON e.id = c.engineer_id AND e.deleted_flag = 0
        JOIN t_project p ON p.id = c.project_id AND p.deleted_flag = 0
        JOIN m_customer cu ON cu.id = c.customer_id AND cu.deleted_flag = 0
        WHERE w.id IN <foreach collection="workRecordIds" item="id" open="(" separator="," close=")">#{id}</foreach>
          AND c.customer_id = cu.id
          AND c.legal_entity_id IS NOT NULL
          AND e.legal_entity_id = c.legal_entity_id
          AND p.legal_entity_id = c.legal_entity_id
          AND cu.legal_entity_id = c.legal_entity_id
        </script>
        """)
    List<Long> selectLegalEntityIdsByWorkRecordIds(@Param("workRecordIds") List<Long> workRecordIds);

    /** 実績の原価部門。全ての実績が同じ一つの原価部門の時だけ返し、分かれる・無い実績が混じる時は null（#1892）。 */
    @Select("""
        <script>
        SELECT CASE WHEN COUNT(*) = COUNT(cost_center_id) AND MIN(cost_center_id) = MAX(cost_center_id)
                    THEN MIN(cost_center_id) END
        FROM t_work_record
        WHERE id IN <foreach collection="workRecordIds" item="id" open="(" separator="," close=")">#{id}</foreach>
        </script>
        """)
    Long selectCommonCostCenterId(@Param("workRecordIds") List<Long> workRecordIds);

    /** 組織scope内の未請求実績だけを選び、混在組織の請求書生成を分割する。 */
    @Select("""
        <script>
        SELECT
            w.id AS workRecordId,
            w.billing_amount AS billingAmount,
            e.full_name AS engineerName,
            p.project_name AS projectName,
            COALESCE(w.applied_selling_price,
                     (SELECT ph.selling_price FROM t_contract_price_history ph
                      WHERE ph.contract_id = c.id AND ph.apply_from_month &lt;= #{billingMonth}
                      ORDER BY ph.apply_from_month DESC, ph.id DESC LIMIT 1),
                     c.selling_price) AS sellingPrice,
            c.settlement_hours_min AS settlementHoursMin,
            c.settlement_hours_max AS settlementHoursMax,
            c.settlement_unit_minutes AS settlementUnitMinutes,
            c.settlement_method AS contractSettlementMethod,
            c.over_unit_price AS contractOverUnitPrice,
            c.under_unit_price AS contractUnderUnitPrice,
            c.contract_type AS contractType,
            c.start_date AS contractStartDate,
            c.end_date AS contractEndDate,
            e.initial_name AS engineerInitialName,
            e.full_name_kana AS engineerNameKana,
            w.actual_hours AS actualHours,
            w.over_hours AS overHours,
            w.under_hours AS underHours,
            w.over_unit_price AS overUnitPrice,
            w.under_unit_price AS underUnitPrice
        FROM t_work_record w
        INNER JOIN t_contract c ON w.contract_id = c.id
        INNER JOIN t_engineer e ON c.engineer_id = e.id
        INNER JOIN t_project p ON c.project_id = p.id
        LEFT JOIN t_engineer_account_link l ON l.engineer_id = e.id
        LEFT JOIN t_user_organization uo ON uo.user_id = l.sys_user_id
             AND uo.primary_flag = 1 AND uo.deleted_flag = 0
             AND uo.valid_from &lt;= #{asOf}
             AND (uo.valid_to IS NULL OR uo.valid_to &gt;= #{asOf})
        WHERE c.customer_id = #{customerId}
          AND c.deleted_flag = 0
          AND w.work_month = #{billingMonth}
          AND w.status = '確定'
          AND ((c.acceptance_required = 0 AND c.acceptance_exemption_reason IS NOT NULL AND TRIM(c.acceptance_exemption_reason) != '') OR EXISTS (
              SELECT 1 FROM t_acceptance a
              WHERE a.contract_id = c.id AND a.work_month = w.work_month
                AND a.status = '検収済' AND a.deleted_flag = 0
          ))
          AND w.id NOT IN (
              SELECT it.work_record_id FROM t_invoice_item it
              JOIN t_invoice i ON it.invoice_id = i.id AND i.deleted_flag = 0
              WHERE it.work_record_id IS NOT NULL
                AND i.status != '返還済'
          )
          AND NOT EXISTS (
              SELECT 1 FROM t_invoice_item rit
              JOIN t_invoice ri ON ri.id = rit.invoice_id AND ri.deleted_flag = 0
                   AND ri.status = '返還済'
              JOIN t_invoice ret ON ret.original_invoice_id = ri.id
                   AND ret.invoice_type = 'RETURN' AND ret.deleted_flag = 0
                   AND ret.rebill_excluded_flag = 1
              WHERE rit.work_record_id = w.id
          )
          AND (
            <if test="organizationIds != null and organizationIds.size() > 0">
              CASE WHEN w.accounting_dimension_frozen = 1
                   THEN COALESCE(w.organization_id, (SELECT CASE WHEN eh.organization_history_status = 'UNKNOWN' THEN NULL ELSE eh.organization_id END FROM t_engineer_accounting_history eh WHERE eh.engineer_id = e.id AND eh.deleted_flag = 0 AND w.work_month IS NOT NULL AND TRIM(w.work_month) &lt;&gt; '' AND ((eh.valid_from &lt;= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) AND (eh.valid_to IS NULL OR eh.valid_to &gt;= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE))) OR (eh.valid_from &gt; CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) AND NOT EXISTS (SELECT 1 FROM t_engineer_accounting_history eh0 WHERE eh0.engineer_id = eh.engineer_id AND eh0.deleted_flag = 0 AND eh0.valid_from &lt;= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE)))) ORDER BY CASE WHEN eh.valid_from &lt;= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN 0 ELSE 1 END, CASE WHEN eh.valid_from &lt;= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN eh.valid_from END DESC, CASE WHEN eh.valid_from &gt; CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN eh.valid_from END ASC, CASE WHEN eh.valid_from &lt;= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN eh.id END DESC, CASE WHEN eh.valid_from &gt; CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN eh.id END ASC LIMIT 1))
                   ELSE COALESCE(e.organization_id, uo.organization_id)
              END IN <foreach collection="organizationIds" item="id" open="(" separator="," close=")">#{id}</foreach>
            </if>
            <if test="directUserIds != null and directUserIds.size() > 0">
              <if test="organizationIds != null and organizationIds.size() > 0">OR</if>
              l.sys_user_id IN <foreach collection="directUserIds" item="id" open="(" separator="," close=")">#{id}</foreach>
            </if>
            <if test="(organizationIds == null or organizationIds.size() == 0) and (directUserIds == null or directUserIds.size() == 0)">1 = 0</if>
          )
        ORDER BY w.id
        </script>
        """)
    List<UnbilledWorkRecordDto> selectUnbilledWorkRecordsScoped(
            @Param("customerId") Long customerId,
            @Param("billingMonth") String billingMonth,
            @Param("asOf") java.time.LocalDate asOf,
            @Param("organizationIds") List<Long> organizationIds,
            @Param("directUserIds") List<Long> directUserIds);

    /**
     * 検収条件を除いた確定済み未請求実績の件数（#624）。請求対象0件の理由が「確定実績が無い」のか
     * 「検収（または検収不要の理由）が足りない」のかを分けるためだけに使う。
     * WHEREは {@link #selectUnbilledWorkRecords} から検収条件を除いたものと同期させること。
     */
    @Select("""
        SELECT COUNT(*)
        FROM t_work_record w
        INNER JOIN t_contract c ON w.contract_id = c.id
        INNER JOIN t_engineer e ON c.engineer_id = e.id
        INNER JOIN t_project p ON c.project_id = p.id
        WHERE c.customer_id = #{customerId}
          AND c.deleted_flag = 0
          AND w.work_month = #{billingMonth}
          AND w.status = '確定'
          AND w.id NOT IN (
              SELECT it.work_record_id FROM t_invoice_item it
              JOIN t_invoice i ON it.invoice_id = i.id AND i.deleted_flag = 0
              WHERE it.work_record_id IS NOT NULL
                AND i.status != '返還済'
          )
          AND NOT EXISTS (
              SELECT 1 FROM t_invoice_item rit
              JOIN t_invoice ri ON ri.id = rit.invoice_id AND ri.deleted_flag = 0
                   AND ri.status = '返還済'
              JOIN t_invoice ret ON ret.original_invoice_id = ri.id
                   AND ret.invoice_type = 'RETURN' AND ret.deleted_flag = 0
                   AND ret.rebill_excluded_flag = 1
              WHERE rit.work_record_id = w.id
          )
    """)
    long countConfirmedUnbilledWorkRecords(@Param("customerId") Long customerId,
                                           @Param("billingMonth") String billingMonth);

    /** {@link #countConfirmedUnbilledWorkRecords} の組織scope版。scope条件は
     *  {@link #selectUnbilledWorkRecordsScoped} と同一で、範囲外の実績の有無を漏らさない（#624）。 */
    @Select("""
        <script>
        SELECT COUNT(*)
        FROM t_work_record w
        INNER JOIN t_contract c ON w.contract_id = c.id
        INNER JOIN t_engineer e ON c.engineer_id = e.id
        INNER JOIN t_project p ON c.project_id = p.id
        LEFT JOIN t_engineer_account_link l ON l.engineer_id = e.id
        LEFT JOIN t_user_organization uo ON uo.user_id = l.sys_user_id
             AND uo.primary_flag = 1 AND uo.deleted_flag = 0
             AND uo.valid_from &lt;= #{asOf}
             AND (uo.valid_to IS NULL OR uo.valid_to &gt;= #{asOf})
        WHERE c.customer_id = #{customerId}
          AND c.deleted_flag = 0
          AND w.work_month = #{billingMonth}
          AND w.status = '確定'
          AND w.id NOT IN (
              SELECT it.work_record_id FROM t_invoice_item it
              JOIN t_invoice i ON it.invoice_id = i.id AND i.deleted_flag = 0
              WHERE it.work_record_id IS NOT NULL
                AND i.status != '返還済'
          )
          AND NOT EXISTS (
              SELECT 1 FROM t_invoice_item rit
              JOIN t_invoice ri ON ri.id = rit.invoice_id AND ri.deleted_flag = 0
                   AND ri.status = '返還済'
              JOIN t_invoice ret ON ret.original_invoice_id = ri.id
                   AND ret.invoice_type = 'RETURN' AND ret.deleted_flag = 0
                   AND ret.rebill_excluded_flag = 1
              WHERE rit.work_record_id = w.id
          )
          AND (
            <if test="organizationIds != null and organizationIds.size() > 0">
              CASE WHEN w.accounting_dimension_frozen = 1
                   THEN COALESCE(w.organization_id, (SELECT CASE WHEN eh.organization_history_status = 'UNKNOWN' THEN NULL ELSE eh.organization_id END FROM t_engineer_accounting_history eh WHERE eh.engineer_id = e.id AND eh.deleted_flag = 0 AND w.work_month IS NOT NULL AND TRIM(w.work_month) &lt;&gt; '' AND ((eh.valid_from &lt;= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) AND (eh.valid_to IS NULL OR eh.valid_to &gt;= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE))) OR (eh.valid_from &gt; CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) AND NOT EXISTS (SELECT 1 FROM t_engineer_accounting_history eh0 WHERE eh0.engineer_id = eh.engineer_id AND eh0.deleted_flag = 0 AND eh0.valid_from &lt;= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE)))) ORDER BY CASE WHEN eh.valid_from &lt;= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN 0 ELSE 1 END, CASE WHEN eh.valid_from &lt;= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN eh.valid_from END DESC, CASE WHEN eh.valid_from &gt; CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN eh.valid_from END ASC, CASE WHEN eh.valid_from &lt;= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN eh.id END DESC, CASE WHEN eh.valid_from &gt; CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN eh.id END ASC LIMIT 1))
                   ELSE COALESCE(e.organization_id, uo.organization_id)
              END IN <foreach collection="organizationIds" item="id" open="(" separator="," close=")">#{id}</foreach>
            </if>
            <if test="directUserIds != null and directUserIds.size() > 0">
              <if test="organizationIds != null and organizationIds.size() > 0">OR</if>
              l.sys_user_id IN <foreach collection="directUserIds" item="id" open="(" separator="," close=")">#{id}</foreach>
            </if>
            <if test="(organizationIds == null or organizationIds.size() == 0) and (directUserIds == null or directUserIds.size() == 0)">1 = 0</if>
          )
        </script>
    """)
    long countConfirmedUnbilledWorkRecordsScoped(
            @Param("customerId") Long customerId,
            @Param("billingMonth") String billingMonth,
            @Param("asOf") java.time.LocalDate asOf,
            @Param("organizationIds") List<Long> organizationIds,
            @Param("directUserIds") List<Long> directUserIds);

    /** 請求書内の明細組織。組織通知の宛先解決に使用する。 */
    @Select("""
        SELECT DISTINCT CASE WHEN w.accounting_dimension_frozen = 1
                             THEN COALESCE(w.organization_id, (SELECT CASE WHEN eh.organization_history_status = 'UNKNOWN' THEN NULL ELSE eh.organization_id END FROM t_engineer_accounting_history eh WHERE eh.engineer_id = e.id AND eh.deleted_flag = 0 AND w.work_month IS NOT NULL AND TRIM(w.work_month) <> '' AND ((eh.valid_from <= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) AND (eh.valid_to IS NULL OR eh.valid_to >= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE))) OR (eh.valid_from > CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) AND NOT EXISTS (SELECT 1 FROM t_engineer_accounting_history eh0 WHERE eh0.engineer_id = eh.engineer_id AND eh0.deleted_flag = 0 AND eh0.valid_from <= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE)))) ORDER BY CASE WHEN eh.valid_from <= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN 0 ELSE 1 END, CASE WHEN eh.valid_from <= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN eh.valid_from END DESC, CASE WHEN eh.valid_from > CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN eh.valid_from END ASC, CASE WHEN eh.valid_from <= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN eh.id END DESC, CASE WHEN eh.valid_from > CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN eh.id END ASC LIMIT 1))
                             ELSE COALESCE(e.organization_id, uo.organization_id)
                        END
        FROM t_invoice_item ii
        JOIN t_work_record w ON w.id = ii.work_record_id
        JOIN t_contract c ON c.id = w.contract_id AND c.deleted_flag = 0
        JOIN t_engineer e ON e.id = c.engineer_id AND e.deleted_flag = 0
        LEFT JOIN t_engineer_account_link l ON l.engineer_id = e.id
        LEFT JOIN t_user_organization uo ON uo.user_id = l.sys_user_id
             AND uo.primary_flag = 1 AND uo.deleted_flag = 0
             AND uo.valid_from <= #{asOf}
             AND (uo.valid_to IS NULL OR uo.valid_to >= #{asOf})
        WHERE ii.invoice_id = #{invoiceId}
          AND CASE WHEN w.accounting_dimension_frozen = 1
                   THEN COALESCE(w.organization_id, (SELECT CASE WHEN eh.organization_history_status = 'UNKNOWN' THEN NULL ELSE eh.organization_id END FROM t_engineer_accounting_history eh WHERE eh.engineer_id = e.id AND eh.deleted_flag = 0 AND w.work_month IS NOT NULL AND TRIM(w.work_month) <> '' AND ((eh.valid_from <= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) AND (eh.valid_to IS NULL OR eh.valid_to >= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE))) OR (eh.valid_from > CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) AND NOT EXISTS (SELECT 1 FROM t_engineer_accounting_history eh0 WHERE eh0.engineer_id = eh.engineer_id AND eh0.deleted_flag = 0 AND eh0.valid_from <= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE)))) ORDER BY CASE WHEN eh.valid_from <= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN 0 ELSE 1 END, CASE WHEN eh.valid_from <= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN eh.valid_from END DESC, CASE WHEN eh.valid_from > CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN eh.valid_from END ASC, CASE WHEN eh.valid_from <= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN eh.id END DESC, CASE WHEN eh.valid_from > CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN eh.id END ASC LIMIT 1))
                   ELSE COALESCE(e.organization_id, uo.organization_id)
              END IS NOT NULL
        """)
    List<Long> selectOrganizationIdsByInvoiceId(@Param("invoiceId") Long invoiceId,
                                                 @Param("asOf") java.time.LocalDate asOf);

    /**
     * 全顧客版の確定済み未請求実績（月次締めチェックリスト用）。
     * WHERE 句は {@link #selectUnbilledWorkRecords} から顧客条件を除いただけ。
     * 除外サブクエリ（有効請求書明細）と c.deleted_flag=0 は同クエリと一字一句同期させること
     * （残高・未請求定義の二重定義を防ぐため。片方を変えたら必ず両方直す）。
     */
    @Select("""
        <script>
        SELECT
            w.id AS workRecordId,
            w.billing_amount AS billingAmount,
            e.full_name AS engineerName,
            p.project_name AS projectName,
            c.customer_id AS customerId,
            cst.company_name AS customerName
        FROM t_work_record w
        INNER JOIN t_contract c ON w.contract_id = c.id
        INNER JOIN t_engineer e ON c.engineer_id = e.id
        INNER JOIN t_project p ON c.project_id = p.id
        INNER JOIN m_customer cst ON c.customer_id = cst.id
                                     AND cst.tenant_id IS NOT NULL
                                     AND cst.tenant_id = c.tenant_id
                                     AND cst.tenant_id = #{tenantId}
                                     AND cst.deleted_flag = 0
        WHERE c.tenant_id IS NOT NULL
          AND c.tenant_id = #{tenantId}
          AND c.deleted_flag = 0
          AND w.work_month = #{billingMonth}
          AND w.status = '確定'
          AND ((c.acceptance_required = 0 AND c.acceptance_exemption_reason IS NOT NULL AND TRIM(c.acceptance_exemption_reason) != '') OR EXISTS (
              SELECT 1 FROM t_acceptance a
              WHERE a.contract_id = c.id AND a.work_month = w.work_month
                AND a.status = '検収済' AND a.deleted_flag = 0
          ))
          AND w.id NOT IN (
              SELECT it.work_record_id FROM t_invoice_item it
              JOIN t_invoice i ON it.invoice_id = i.id AND i.deleted_flag = 0
              WHERE it.work_record_id IS NOT NULL
                AND i.status != '返還済'
          )
          AND NOT EXISTS (
              SELECT 1 FROM t_invoice_item rit
              JOIN t_invoice ri ON ri.id = rit.invoice_id AND ri.deleted_flag = 0
                   AND ri.status = '返還済'
              JOIN t_invoice ret ON ret.original_invoice_id = ri.id
                   AND ret.invoice_type = 'RETURN' AND ret.deleted_flag = 0
                   AND ret.rebill_excluded_flag = 1
              WHERE rit.work_record_id = w.id
          )
          <if test="contractIds != null">
            <choose>
              <when test="contractIds.size() > 0">AND c.id IN <foreach collection="contractIds" item="id" open="(" separator="," close=")">#{id}</foreach></when>
              <otherwise>AND 1 = 0</otherwise>
            </choose>
          </if>
        </script>
    """)
    List<UnbilledWorkRecordDto> selectUnbilledWorkRecordsAllScoped(@Param("billingMonth") String billingMonth,
                                                             @Param("tenantId") String tenantId,
                                                             @Param("contractIds") List<Long> contractIds);

    /** scope条件なし（全社母集団）。締め可否の判定など、閲覧者scopeで狭めてはならない経路用。 */
    default List<UnbilledWorkRecordDto> selectUnbilledWorkRecordsAll(String billingMonth, String tenantId) {
        return selectUnbilledWorkRecordsAllScoped(billingMonth, tenantId, null);
    }

    default List<UnbilledWorkRecordDto> selectUnbilledWorkRecordsAll(String billingMonth) {
        return selectUnbilledWorkRecordsAll(billingMonth,
                com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext());
    }

    /** 月次締めの未回収請求も現在tenantの顧客ownershipだけを集計する。
     *  legalEntityId が非nullなら詳細と同じ法人範囲に絞る（#1537）。 */
    @Select("""
        <script>
        SELECT
            i.id AS invoiceId,
            i.invoice_no AS invoiceNo,
            i.customer_id AS customerId,
            c.company_name AS customerName,
            c.company_name_kana AS customerNameKana,
            i.billing_month AS billingMonth,
            i.status AS status,
            i.total AS total,
            COALESCE(p.paid_total, 0) AS paidTotal,
            i.total + COALESCE(r.returned_total, 0) - COALESCE(p.paid_total, 0) AS balance,
            i.due_date AS dueDate
        FROM t_invoice i
        INNER JOIN m_customer c ON c.id = i.customer_id
          AND c.tenant_id IS NOT NULL AND c.tenant_id = #{tenantId}
          AND c.deleted_flag = 0
        LEFT JOIN (
            SELECT invoice_id, SUM(amount + fee) AS paid_total
            FROM t_invoice_payment
            WHERE cancelled_flag = 0
            GROUP BY invoice_id
        ) p ON p.invoice_id = i.id
        LEFT JOIN (
            SELECT original_invoice_id, SUM(total) AS returned_total
            FROM t_invoice
            WHERE invoice_type = 'RETURN' AND deleted_flag = 0
              AND original_invoice_id IS NOT NULL
            GROUP BY original_invoice_id
        ) r ON r.original_invoice_id = i.id
        WHERE i.deleted_flag = 0
          AND c.tenant_id = #{tenantId}
          AND i.status &lt;&gt; '入金済'
          AND i.status &lt;&gt; '返還済'
          AND (i.invoice_type IS NULL OR i.invoice_type &lt;&gt; 'RETURN')
          AND i.total + COALESCE(r.returned_total, 0) - COALESCE(p.paid_total, 0) > 0
          <if test="legalEntityId != null">
            AND i.legal_entity_id = #{legalEntityId}
            AND c.legal_entity_id = #{legalEntityId}
          </if>
        ORDER BY i.customer_id, i.due_date
        </script>
        """)
    List<InvoiceBalanceDto> selectOutstandingBalancesForTenant(
            @Param("tenantId") String tenantId,
            @Param("legalEntityId") Long legalEntityId);

    /**
     * 請求生成時に検収済acceptance行をFOR UPDATEでロックする（R09-P2-03 / design §5.3）。
     * 検収取消（applyCancellation）と直列化し、競合した場合はこの件数と
     * {@link #countAcceptanceRequiredWorkRecords} が一致せず請求生成を409で失敗させる。
     */
    @Select("""
        <script>
        SELECT a.id
        FROM t_acceptance a
        INNER JOIN t_contract c ON c.id = a.contract_id AND c.deleted_flag = 0
        WHERE a.work_record_id IN <foreach collection="workRecordIds" item="id" open="(" separator="," close=")">#{id}</foreach>
          AND a.status = '検収済' AND a.deleted_flag = 0
          AND c.acceptance_required = 1
        FOR UPDATE
        </script>
        """)
    List<Long> lockAcceptedAcceptancesByWorkRecordIds(@Param("workRecordIds") List<Long> workRecordIds);

    /** 請求生成対象のうち検収要（acceptance_required=1）のwork record件数。 */
    @Select("""
        <script>
        SELECT COUNT(*)
        FROM t_work_record w
        INNER JOIN t_contract c ON c.id = w.contract_id AND c.deleted_flag = 0
        WHERE w.id IN <foreach collection="workRecordIds" item="id" open="(" separator="," close=")">#{id}</foreach>
          AND c.acceptance_required = 1
        </script>
        """)
    long countAcceptanceRequiredWorkRecords(@Param("workRecordIds") List<Long> workRecordIds);

    /**
     * 請求生成の対象実績行を id 順に FOR UPDATE でロックする（#824）。
     * 同じ顧客・月の請求生成が同時に走っても、2本目はここで待ち、
     * ロック取得後の請求権確認（{@link #selectActiveClaimWorkRecordIdsForUpdate}）で
     * 1本目の請求済みを検出して409になる。id順は生成同士のデッドロック回避。
     */
    @Select("""
        <script>
        SELECT id FROM t_work_record
        WHERE id IN <foreach collection="workRecordIds" item="id" open="(" separator="," close=")">#{id}</foreach>
        ORDER BY id
        FOR UPDATE
        </script>
        """)
    List<Long> lockWorkRecordsByIds(@Param("workRecordIds") List<Long> workRecordIds);

    /**
     * 対象実績のうち、既に有効な請求書の基本行が請求権を持つものを返す（#824）。
     * FOR UPDATE のロック読みで最新コミットを見る（REPEATABLE READ の
     * スナップショットでは同時生成した1本目の明細が見えないため）。
     * 請求生成時の二重請求検出と、返還取消時の再請求済み検出で共用する。
     */
    @Select("""
        <script>
        SELECT active_work_record_id FROM t_invoice_item
        WHERE active_work_record_id IN
          <foreach collection="workRecordIds" item="id" open="(" separator="," close=")">#{id}</foreach>
        FOR UPDATE
        </script>
        """)
    List<Long> selectActiveClaimWorkRecordIdsForUpdate(
            @Param("workRecordIds") List<Long> workRecordIds);
}
