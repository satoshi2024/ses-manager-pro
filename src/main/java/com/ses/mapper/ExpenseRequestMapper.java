package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.entity.ExpenseRequest;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/** 経費申請（t_expense_request）Mapper。 */
@Mapper
public interface ExpenseRequestMapper extends BaseMapper<ExpenseRequest> {

    /**
     * 自分が代行した経費下書き（#1757中1）。tenantは要員行で解決し、
     * 代行者本人・下書き状態の行だけを新しい順に返す。
     */
    @Select("""
        SELECT er.*
        FROM t_expense_request er
        INNER JOIN t_engineer e ON e.id = er.engineer_id
                                AND e.tenant_id = #{tenantId}
                                AND e.deleted_flag = 0
        WHERE er.proxy_user_id = #{proxyUserId}
          AND er.status = '下書き'
          AND er.deleted_flag = 0
        ORDER BY er.id DESC
        LIMIT 100
        """)
    java.util.List<ExpenseRequest> selectMyProxyDrafts(@Param("proxyUserId") Long proxyUserId,
                                                       @Param("tenantId") String tenantId);

    /**
     * 自分が代行した経費のうち、直して再申請できるもの（PR #1785 再レビュー中2）。
     * 下書きに加え、申請中で承認が差戻し・却下・取下げの行を返す。代行者本人・
     * tenant内の要員の行だけに限る。
     */
    @Select("""
        SELECT er.*
        FROM t_expense_request er
        INNER JOIN t_engineer e ON e.id = er.engineer_id
                                AND e.tenant_id = #{tenantId}
                                AND e.deleted_flag = 0
        WHERE er.proxy_user_id = #{proxyUserId}
          AND er.deleted_flag = 0
          AND (er.status = '下書き'
               OR (er.status = '申請中' AND EXISTS (
                     SELECT 1 FROM t_approval_request ar
                      WHERE ar.id = er.approval_request_id
                        AND ar.tenant_id = #{tenantId}
                        AND ar.deleted_flag = 0
                        AND ar.status IN ('returned', 'rejected', 'withdrawn'))))
        ORDER BY er.id DESC
        LIMIT 100
        """)
    java.util.List<ExpenseRequest> selectMyProxyApplications(@Param("proxyUserId") Long proxyUserId,
                                                             @Param("tenantId") String tenantId);

    /**
     * 本人の経費一覧。tenant所有権は要員行（t_engineer.tenant_id）で解決し、
     * account linkは任意（退社で紐付けが履歴へ移っても経費自体は消えない。#765）。
     */
    @Select("""
        <script>
        SELECT er.*
        FROM t_expense_request er
        INNER JOIN t_engineer e
                ON e.id = er.engineer_id
               AND e.tenant_id = #{tenantId}
               AND e.deleted_flag = 0
        LEFT JOIN t_engineer_account_link l
                ON l.engineer_id = er.engineer_id
               AND l.tenant_id = #{tenantId}
        LEFT JOIN sys_user u
                ON u.id = l.sys_user_id
               AND u.deleted_flag = 0
               AND u.tenant_id = #{tenantId}
        WHERE er.engineer_id = #{engineerId}
          AND er.deleted_flag = 0
          <if test="approvalStatus != null and approvalStatus != ''">
            AND EXISTS (
              SELECT 1 FROM t_approval_request ar
               WHERE ar.id = er.approval_request_id
                 AND ar.tenant_id = #{tenantId}
                 AND ar.deleted_flag = 0
                 AND ar.status = #{approvalStatus}
            )
          </if>
          <if test="status != null and status != ''">
            AND er.status = #{status}
            <if test="status == '申請中'">
              AND NOT EXISTS (
                SELECT 1 FROM t_approval_request ar2
                 WHERE ar2.id = er.approval_request_id
                   AND ar2.tenant_id = #{tenantId}
                   AND ar2.deleted_flag = 0
                   AND ar2.status IN ('returned', 'conflict', 'rejected', 'withdrawn')
              )
            </if>
          </if>
        ORDER BY er.id DESC
        </script>
        """)
    Page<ExpenseRequest> selectPageForEngineerTenant(Page<ExpenseRequest> page,
                                                      @Param("engineerId") Long engineerId,
                                                      @Param("status") String status,
                                                      @Param("approvalStatus") String approvalStatus,
                                                      @Param("tenantId") String tenantId);

    /**
     * 管理画面の経費一覧。経費本体にtenant列を追加せず、要員行のtenant所有権で解決する。
     * account linkは退社完了で履歴へ移るため必須にしない（#765。必須にすると退社者の
     * 未払経費が一覧から消える）。検索・状態・scope・並び順は全てDBへ渡す。
     */
    @Select("""
        <script>
        SELECT er.*
        FROM t_expense_request er
        INNER JOIN t_engineer e ON e.id = er.engineer_id
                                AND e.tenant_id = #{tenantId}
                                AND e.deleted_flag = 0
        LEFT JOIN t_engineer_account_link l
                ON l.engineer_id = er.engineer_id
               AND l.tenant_id = #{tenantId}
        LEFT JOIN sys_user u
                ON u.id = l.sys_user_id
               AND u.deleted_flag = 0
               AND u.tenant_id = #{tenantId}
        WHERE er.deleted_flag = 0
          <if test="engineerIds != null">
            <choose>
              <when test="engineerIds.size() > 0">
                AND er.engineer_id IN
                <foreach collection="engineerIds" item="engineerId" open="(" separator="," close=")">
                    #{engineerId}
                </foreach>
              </when>
              <otherwise>AND 1 = 0</otherwise>
            </choose>
          </if>
          <if test="engineerName != null and engineerName != ''">
            AND LOWER(COALESCE(e.full_name, '')) LIKE CONCAT('%', REPLACE(REPLACE(REPLACE(LOWER(#{engineerName}), '!', '!!'), '%', '!%'), '_', '!_'), '%') ESCAPE '!'
          </if>
          <choose>
            <when test="status == 'returned' or status == 'conflict' or status == 'rejected' or status == 'withdrawn'">
              AND EXISTS (
                SELECT 1 FROM t_approval_request ar
                 WHERE ar.id = er.approval_request_id
                   AND ar.tenant_id = #{tenantId}
                   AND ar.deleted_flag = 0
                   AND ar.status = #{status}
              )
            </when>
            <when test="status == '申請中'">
              AND er.status = #{status}
              AND NOT EXISTS (
                SELECT 1 FROM t_approval_request ar
                 WHERE ar.id = er.approval_request_id
                   AND ar.tenant_id = #{tenantId}
                   AND ar.deleted_flag = 0
                   AND ar.status IN ('returned', 'conflict', 'rejected', 'withdrawn')
              )
            </when>
            <when test="status != null and status != ''">
              AND er.status = #{status}
            </when>
          </choose>
        ORDER BY er.id DESC
        </script>
        """)
    Page<ExpenseRequest> selectManagementPage(Page<ExpenseRequest> page,
                                               @Param("tenantId") String tenantId,
                                               @Param("engineerIds") List<Long> engineerIds,
                                               @Param("engineerName") String engineerName,
                                               @Param("status") String status);

    /** tenant所有権は要員行で解決する。account linkは退社で外れるため必須にしない（#765）。 */
    @Select("SELECT er.* FROM t_expense_request er "
            + "JOIN t_engineer e ON e.id = er.engineer_id AND e.tenant_id = #{tenantId} AND e.deleted_flag = 0 "
            + "LEFT JOIN t_engineer_account_link l ON l.engineer_id = er.engineer_id "
            + "AND l.tenant_id = #{tenantId} "
            + "LEFT JOIN sys_user u ON u.id = l.sys_user_id AND u.deleted_flag = 0 "
            + "AND u.tenant_id = #{tenantId} "
            + "WHERE er.id = #{id} AND er.deleted_flag = 0")
    ExpenseRequest selectByIdForTenant(@Param("id") Long id, @Param("tenantId") String tenantId);

    /** 会計WorkerのCAS更新も、ジョブtenantと要員行の所有権を同時に検証する（linkは退社で外れるため必須にしない。#765）。 */
    @Update("""
        UPDATE t_expense_request er
           SET status = #{toStatus}
         WHERE er.id = #{id}
           AND er.status = #{fromStatus}
           AND er.deleted_flag = 0
           AND EXISTS (
               SELECT 1 FROM t_engineer e
               WHERE e.id = er.engineer_id
                 AND e.tenant_id = #{tenantId}
                 AND e.deleted_flag = 0
           )
        """)
    int updateStatusForTenant(@Param("id") Long id,
                              @Param("tenantId") String tenantId,
                              @Param("fromStatus") String fromStatus,
                              @Param("toStatus") String toStatus);

    @Select("SELECT er.* FROM t_expense_request er "
            + "JOIN t_engineer e ON e.id = er.engineer_id AND e.tenant_id = #{tenantId} AND e.deleted_flag = 0 "
            + "LEFT JOIN t_engineer_account_link l ON l.engineer_id = er.engineer_id "
            + "AND l.tenant_id = #{tenantId} "
            + "LEFT JOIN sys_user u ON u.id = l.sys_user_id AND u.deleted_flag = 0 "
            + "AND u.tenant_id = #{tenantId} "
            + "WHERE er.status = '承認済' "
            + "AND er.accounting_job_id IS NULL AND er.deleted_flag = 0 "
            + "ORDER BY er.id LIMIT #{limit}")
    List<ExpenseRequest> selectApprovedUnaccountedByTenant(@Param("tenantId") String tenantId,
                                                           @Param("limit") int limit);

    /**
     * freee会計送信の候補（承認後: 承認済・会計連携済・支払済）。経費会計連携schedulerの処理有無では絞らない。
     * tenant境界は selectApprovedUnaccountedByTenant と同じ要員行の所有権で適用する（link必須にしない。#765）。
     */
    @Select("SELECT DISTINCT er.* FROM t_expense_request er "
            + "JOIN t_engineer e ON e.id = er.engineer_id AND e.tenant_id = #{tenantId} AND e.deleted_flag = 0 "
            + "LEFT JOIN t_engineer_account_link l ON l.engineer_id = er.engineer_id "
            + "AND l.tenant_id = #{tenantId} "
            + "LEFT JOIN sys_user u ON u.id = l.sys_user_id AND u.deleted_flag = 0 "
            + "AND u.tenant_id = #{tenantId} "
            + "WHERE er.status IN ('承認済', '会計連携済', '支払済') AND er.deleted_flag = 0 "
            + "ORDER BY er.id DESC LIMIT #{limit}")
    List<ExpenseRequest> selectApprovedByTenant(@Param("tenantId") String tenantId,
                                                @Param("limit") int limit);

    /**
     * 同じ領収書ファイル（最新版のSHA-256一致）が使われている他の経費の件数（#1137）。
     * tenant境界は要員行の所有権で判定し、却下・取下げで終端した経費は二重払いの
     * 対象にならないため数えない。下書きも含める（申請前の注意のため）。
     */
    @Select("""
        SELECT COUNT(DISTINCT er.id) FROM t_expense_request er
        JOIN t_engineer e ON e.id = er.engineer_id AND e.tenant_id = #{tenantId} AND e.deleted_flag = 0
        JOIN t_document_version v ON v.document_id = er.receipt_document_id
             AND v.tenant_id = #{tenantId} AND v.deleted_flag = 0 AND v.sha256 = #{sha256}
             AND v.version_no = (SELECT MAX(v2.version_no) FROM t_document_version v2
                                  WHERE v2.document_id = v.document_id
                                    AND v2.tenant_id = #{tenantId} AND v2.deleted_flag = 0)
        WHERE er.id <> #{expenseId} AND er.deleted_flag = 0
          AND er.receipt_document_id IS NOT NULL
          AND NOT EXISTS (
              SELECT 1 FROM t_approval_request ar
               WHERE ar.id = er.approval_request_id AND ar.tenant_id = #{tenantId}
                 AND ar.deleted_flag = 0 AND ar.status IN ('rejected', 'withdrawn')
          )
        """)
    int countDuplicateReceiptExpenses(@Param("tenantId") String tenantId,
                                      @Param("expenseId") Long expenseId,
                                      @Param("sha256") String sha256);

    /** PWAのbaseVersion確認とdomain更新を同一transactionで直列化する。 */
    @Select("SELECT * FROM t_expense_request WHERE id = #{id} AND deleted_flag = 0 FOR UPDATE")
    ExpenseRequest selectByIdForUpdate(@Param("id") Long id);

    /**
     * PWAのFOR UPDATEもtenant所有権（要員行）をSQLで検証する。account linkは退社で
     * 外れるため必須にせず、FOR UPDATEのlock対象を広げないようjoin自体を置かない（#765）。
     */
    @Select("SELECT er.* FROM t_expense_request er "
            + "JOIN t_engineer e ON e.id = er.engineer_id AND e.tenant_id = #{tenantId} AND e.deleted_flag = 0 "
            + "WHERE er.id = #{id} AND er.deleted_flag = 0 FOR UPDATE")
    ExpenseRequest selectByIdForUpdateForTenant(@Param("id") Long id, @Param("tenantId") String tenantId);

    /** 会計連携プレビュー用の組織スコープ付き取得 (R1-P1-06 / design §5.1, §5.2)。権限外は null。 */
    @Select("""
        <script>
        SELECT er.* FROM t_expense_request er
            WHERE er.id = #{id}
          AND er.deleted_flag = 0
          AND EXISTS (
            SELECT 1 FROM t_engineer owner_engineer
             WHERE owner_engineer.id = er.engineer_id
               AND owner_engineer.tenant_id = #{tenantId}
               AND owner_engineer.deleted_flag = 0
          )
          AND (
            <if test="orgIds.size() == 0">1 = 0</if>
            <if test="orgIds.size() > 0">
              EXISTS (
                SELECT 1 FROM t_engineer_accounting_history h
                WHERE h.engineer_id = er.engineer_id AND h.deleted_flag = 0
                  AND h.valid_from &lt;= COALESCE(er.expense_date, CURRENT_DATE)
                  AND (h.valid_to IS NULL OR h.valid_to &gt;= COALESCE(er.expense_date, CURRENT_DATE))
                  AND NOT EXISTS (
                    SELECT 1 FROM t_engineer_accounting_history h2
                    WHERE h2.engineer_id = h.engineer_id AND h2.deleted_flag = 0
                      AND h2.valid_from &lt;= COALESCE(er.expense_date, CURRENT_DATE)
                      AND (h2.valid_to IS NULL OR h2.valid_to &gt;= COALESCE(er.expense_date, CURRENT_DATE))
                      AND (h2.valid_from &gt; h.valid_from OR (h2.valid_from = h.valid_from AND h2.id &gt; h.id))
                  )
                  AND h.organization_history_status &lt;&gt; 'UNKNOWN'
                  AND h.organization_id IN <foreach collection="orgIds" item="oid" open="(" separator="," close=")">#{oid}</foreach>
              )
              OR (
                NOT EXISTS (
                  SELECT 1 FROM t_engineer_accounting_history h
                  WHERE h.engineer_id = er.engineer_id AND h.deleted_flag = 0
                    AND h.valid_from &lt;= COALESCE(er.expense_date, CURRENT_DATE)
                    AND (h.valid_to IS NULL OR h.valid_to &gt;= COALESCE(er.expense_date, CURRENT_DATE))
                )
                AND EXISTS (
                  SELECT 1 FROM t_engineer e2
                  WHERE e2.id = er.engineer_id
                    AND e2.organization_id IN <foreach collection="orgIds" item="oid" open="(" separator="," close=")">#{oid}</foreach>
                )
              )
            </if>
          )
        </script>
        """)
    ExpenseRequest selectForPreviewScoped(@Param("id") Long id, @Param("orgIds") List<Long> orgIds,
                                          @Param("tenantId") String tenantId);

    /** 月次照合 (経費母集団) の組織スコープ付き一覧 (R1-P1-06 / design §5.1)。 */
    @Select("""
        <script>
        SELECT er.* FROM t_expense_request er
        WHERE er.expense_date &gt;= #{startDate} AND er.expense_date &lt;= #{endDate}
          AND er.deleted_flag = 0
          AND EXISTS (
            SELECT 1 FROM t_engineer owner_engineer
             WHERE owner_engineer.id = er.engineer_id
               AND owner_engineer.tenant_id = #{tenantId}
               AND owner_engineer.deleted_flag = 0
          )
          AND (
            <if test="orgIds.size() == 0">1 = 0</if>
            <if test="orgIds.size() > 0">
              EXISTS (
                SELECT 1 FROM t_engineer_accounting_history h
                WHERE h.engineer_id = er.engineer_id AND h.deleted_flag = 0
                  AND h.valid_from &lt;= COALESCE(er.expense_date, CURRENT_DATE)
                  AND (h.valid_to IS NULL OR h.valid_to &gt;= COALESCE(er.expense_date, CURRENT_DATE))
                  AND NOT EXISTS (
                    SELECT 1 FROM t_engineer_accounting_history h2
                    WHERE h2.engineer_id = h.engineer_id AND h2.deleted_flag = 0
                      AND h2.valid_from &lt;= COALESCE(er.expense_date, CURRENT_DATE)
                      AND (h2.valid_to IS NULL OR h2.valid_to &gt;= COALESCE(er.expense_date, CURRENT_DATE))
                      AND (h2.valid_from &gt; h.valid_from OR (h2.valid_from = h.valid_from AND h2.id &gt; h.id))
                  )
                  AND h.organization_history_status &lt;&gt; 'UNKNOWN'
                  AND h.organization_id IN <foreach collection="orgIds" item="oid" open="(" separator="," close=")">#{oid}</foreach>
              )
              OR (
                NOT EXISTS (
                  SELECT 1 FROM t_engineer_accounting_history h
                  WHERE h.engineer_id = er.engineer_id AND h.deleted_flag = 0
                    AND h.valid_from &lt;= COALESCE(er.expense_date, CURRENT_DATE)
                    AND (h.valid_to IS NULL OR h.valid_to &gt;= COALESCE(er.expense_date, CURRENT_DATE))
                )
                AND EXISTS (
                  SELECT 1 FROM t_engineer e2
                  WHERE e2.id = er.engineer_id
                    AND e2.organization_id IN <foreach collection="orgIds" item="oid" open="(" separator="," close=")">#{oid}</foreach>
                )
              )
            </if>
          )
        </script>
        """)
    List<ExpenseRequest> selectForReconciliationScoped(@Param("startDate") java.time.LocalDate startDate,
                                                       @Param("endDate") java.time.LocalDate endDate,
                                                       @Param("orgIds") List<Long> orgIds,
                                                       @Param("tenantId") String tenantId);

    /** 管理者の全組織アクセスでもtenant所有権は省略しない。 */
    @Select("""
        SELECT er.* FROM t_expense_request er
        WHERE er.expense_date >= #{startDate} AND er.expense_date <= #{endDate}
          AND er.deleted_flag = 0
          AND EXISTS (
            SELECT 1 FROM t_engineer owner_engineer
             WHERE owner_engineer.id = er.engineer_id
               AND owner_engineer.tenant_id = #{tenantId}
               AND owner_engineer.deleted_flag = 0
          )
        ORDER BY er.id
        """)
    List<ExpenseRequest> selectForReconciliationByTenant(
            @Param("startDate") java.time.LocalDate startDate,
            @Param("endDate") java.time.LocalDate endDate,
            @Param("tenantId") String tenantId);
}
