package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.entity.ApprovalRequest;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import com.ses.service.accounting.AccountingTenantContextHolder;

@Mapper
public interface ApprovalRequestMapper extends BaseMapper<ApprovalRequest> {

    /** 最終承認transactionの順序（request行ロック→target version再検証→…）を守るための行ロック取得。 */
    @Select("SELECT * FROM t_approval_request WHERE id = #{id} AND tenant_id = #{tenantId} "
            + "AND deleted_flag = 0 FOR UPDATE")
    ApprovalRequest selectByIdForUpdate(@Param("id") Long id, @Param("tenantId") String tenantId);

    /** 既存adapterのsource互換。tenantはThreadLocalから暗黙取得せず必須化する。 */
    default ApprovalRequest selectByIdForUpdate(Long id) {
        return selectByIdForUpdate(id, AccountingTenantContextHolder.requireTenantContext());
    }

    @Select("SELECT * FROM t_approval_request WHERE idempotency_key = #{idempotencyKey}"
            + " AND tenant_id = #{tenantId} AND deleted_flag = 0"
            + " AND status NOT IN ('approved','rejected','withdrawn','conflict')")
    ApprovalRequest selectByIdempotencyKey(@Param("idempotencyKey") String idempotencyKey,
                                           @Param("tenantId") String tenantId);

    /**
     * 終了状態（承認・却下・取下げ・競合）または論理削除済みの行に残った冪等キーを外す（#627）。
     * {@link #selectByIdempotencyKey} はそれらを返さないため、キーが残っていると同内容の
     * 新規申請が {@code uk_approval_request_tenant_idempotency} に当たって 500 になる。
     * 競合への遷移時にキーを外す前の既存行も、新規申請の時点でここで救済する。
     * 進行中（requested/in_review/returned）の行のキーには触らない。
     */
    @Update("UPDATE t_approval_request SET idempotency_key = NULL"
            + " WHERE idempotency_key = #{idempotencyKey} AND tenant_id = #{tenantId}"
            + " AND (status IN ('approved','rejected','withdrawn','conflict') OR deleted_flag <> 0)")
    int clearTerminalIdempotencyKey(@Param("idempotencyKey") String idempotencyKey,
                                    @Param("tenantId") String tenantId);

    @Select("SELECT * FROM t_approval_request WHERE id = #{id} AND tenant_id = #{tenantId} "
            + "AND deleted_flag = 0")
    ApprovalRequest selectByIdAndTenant(@Param("id") Long id, @Param("tenantId") String tenantId);

    /**
     * 同じ業務操作（種別・対象）で審査中（requested/in_review）の申請（#627）。
     * 対象行を持たない月次締めは target_id が NULL の行同士を返し、対象月の
     * 区別は呼出元がpayloadで行う。
     */
    @Select("""
            <script>
            SELECT * FROM t_approval_request
            WHERE tenant_id = #{tenantId} AND request_type = #{requestType}
              AND target_type = #{targetType}
              <choose>
                <when test="targetId == null">AND target_id IS NULL</when>
                <otherwise>AND target_id = #{targetId}</otherwise>
              </choose>
              AND status IN ('requested', 'in_review') AND deleted_flag = 0
            </script>
            """)
    List<ApprovalRequest> selectActiveByOperation(@Param("tenantId") String tenantId,
                                                  @Param("requestType") String requestType,
                                                  @Param("targetType") String targetType,
                                                  @Param("targetId") Long targetId);

    /**
     * {@link #selectActiveByOperation} の行ロック版。新versionの申請が旧versionの
     * 審査中申請をconflictへ寄せる前に、現在読取りで状態・versionを確定させ、
     * 並行する承認・取下げと直列化する（REPEATABLE READのsnapshotで並行transactionが
     * commitした申請を見逃さない）。ロック順を固定するためid順に取る。
     */
    @Select("""
            <script>
            SELECT * FROM t_approval_request
            WHERE tenant_id = #{tenantId} AND request_type = #{requestType}
              AND target_type = #{targetType}
              <choose>
                <when test="targetId == null">AND target_id IS NULL</when>
                <otherwise>AND target_id = #{targetId}</otherwise>
              </choose>
              AND status IN ('requested', 'in_review') AND deleted_flag = 0
            ORDER BY id FOR UPDATE
            </script>
            """)
    List<ApprovalRequest> selectActiveByOperationForUpdate(@Param("tenantId") String tenantId,
                                                           @Param("requestType") String requestType,
                                                           @Param("targetType") String targetType,
                                                           @Param("targetId") Long targetId);

    /**
     * 冪等キーの一意制約に当たった後の再読取り。FOR UPDATEの現在読取りにし、
     * REPEATABLE READのsnapshotで並行transactionがcommitした行を見逃さない。
     */
    @Select("SELECT * FROM t_approval_request WHERE idempotency_key = #{idempotencyKey}"
            + " AND tenant_id = #{tenantId} AND deleted_flag = 0"
            + " AND status NOT IN ('approved','rejected','withdrawn','conflict') FOR UPDATE")
    ApprovalRequest selectByIdempotencyKeyForUpdate(@Param("idempotencyKey") String idempotencyKey,
                                                    @Param("tenantId") String tenantId);

    /**
     * 対象に承認待ち（requested/in_review）の申請があるか（#325）。
     * 承認待ち中に対象を編集すると承認者が見る申請時snapshotと対象の現在値が食い違うため、
     * 対象側の更新経路がこの判定で編集を拒否する。差戻し（returned）・競合（conflict）は
     * 修正して再申請する状態なので含めない。
     */
    @Select("SELECT COUNT(*) FROM t_approval_request WHERE tenant_id = #{tenantId}"
            + " AND target_type = #{targetType} AND target_id = #{targetId}"
            + " AND status IN ('requested', 'in_review') AND deleted_flag = 0")
    int countPendingByTarget(@Param("tenantId") String tenantId,
                             @Param("targetType") String targetType,
                             @Param("targetId") Long targetId);

    /** 対象の終わっていない申請（審査中・差戻し）。対象を削除する時の取下げに使う（#1751）。 */
    @Select("SELECT * FROM t_approval_request WHERE tenant_id = #{tenantId}"
            + " AND target_type = #{targetType} AND target_id = #{targetId}"
            + " AND status IN ('requested', 'in_review', 'returned') AND deleted_flag = 0"
            + " ORDER BY id FOR UPDATE")
    List<ApprovalRequest> selectOpenByTargetForUpdate(@Param("tenantId") String tenantId,
                                                      @Param("targetType") String targetType,
                                                      @Param("targetId") Long targetId);

    /** 一覧表示用に、承認待ち申請を持つ対象IDだけをまとめて返す（#325）。 */
    @Select("""
            <script>
            SELECT DISTINCT target_id FROM t_approval_request
            WHERE tenant_id = #{tenantId} AND target_type = #{targetType}
              AND status IN ('requested', 'in_review') AND deleted_flag = 0
              AND target_id IN
              <foreach collection="targetIds" item="targetId" open="(" separator="," close=")">
                #{targetId}
              </foreach>
            </script>
            """)
    List<Long> selectPendingTargetIds(@Param("tenantId") String tenantId,
                                      @Param("targetType") String targetType,
                                      @Param("targetIds") Collection<Long> targetIds);

    /**
     * participant/delegation typeを可視性のSQL境界へ置いた承認一覧。
     * 可視性そのものをJava側で全件取得してからfilter/subListしてはならない。
     * 組織範囲による除外だけはsnapshot依存のため {@link #selectVisibleScopeRows} を使う。
     */
    @Select("""
            <script>
            SELECT r.*
            FROM t_approval_request r
            WHERE r.tenant_id = #{tenantId}
              AND r.deleted_flag = 0
            <if test="admin == false">
              AND (
                EXISTS (
                  SELECT 1
                  FROM t_approval_participant p
                  WHERE p.request_id = r.id
                    AND p.tenant_id = r.tenant_id
                    AND p.round_no = r.round_no
                    AND p.user_id = #{userId}
                )
                OR EXISTS (
                  SELECT 1
                  FROM t_approval_participant p
                  JOIN t_approval_delegation d ON d.from_user_id = p.user_id
                                             AND d.tenant_id = p.tenant_id
                  WHERE p.request_id = r.id
                    AND p.tenant_id = r.tenant_id
                    AND p.round_no = r.round_no
                    AND p.participant_role = 'approver'
                    AND d.to_user_id = #{userId}
                    AND d.deleted_flag = 0
                    AND d.valid_from &lt;= #{today}
                    AND (d.valid_to IS NULL OR d.valid_to &gt;= #{today})
                    AND (
                      NOT EXISTS (
                        SELECT 1
                        FROM t_approval_delegation_type dt_any
                        WHERE dt_any.tenant_id = d.tenant_id
                          AND dt_any.delegation_id = d.id
                      )
                      OR EXISTS (
                        SELECT 1
                        FROM t_approval_delegation_type dt
                        WHERE dt.tenant_id = d.tenant_id
                          AND dt.delegation_id = d.id
                          AND dt.request_type = r.request_type
                      )
                    )
                )
              )
            </if>
            <choose>
              <when test="status != null and status != ''">
                AND r.status = #{status}
              </when>
              <when test="view == 'completed'">
                AND r.status IN ('approved', 'rejected', 'withdrawn', 'conflict')
              </when>
              <when test="view == 'inbox' or view == 'inbox-all'">
                AND r.status IN ('requested', 'in_review')
              </when>
            </choose>
            <if test="view == 'mine'">
              AND (r.applicant_id = #{userId} OR r.proxy_applicant_id = #{userId})
            </if>
            ORDER BY r.requested_at DESC, r.id DESC
            </script>
            """)
    Page<ApprovalRequest> selectVisiblePage(Page<ApprovalRequest> page,
                                             @Param("userId") Long userId,
                                             @Param("admin") boolean admin,
                                             @Param("tenantId") String tenantId,
                                             @Param("today") LocalDate today,
                                             @Param("view") String view,
                                             @Param("status") String status);

    /**
     * {@link #selectVisiblePage} と同じ可視性条件で、組織範囲による除外判定に必要な
     * 軽量列だけを全件返す（#743 review）。除外はsnapshotのslot種別・委任元・
     * 組織範囲の組合せで決まりSQLへ押し込めないため、一覧のtotal/pagesを
     * 除外後の実態に合わせるには全可視行の判定が要る。条件を変更する場合は
     * selectVisiblePage と必ず揃えること。
     */
    @Select("""
            <script>
            SELECT r.id, r.applicant_id, r.proxy_applicant_id, r.request_type, r.organization_id, r.route_snapshot_json, r.current_step, r.status
            FROM t_approval_request r
            WHERE r.tenant_id = #{tenantId}
              AND r.deleted_flag = 0
            <if test="admin == false">
              AND (
                EXISTS (
                  SELECT 1
                  FROM t_approval_participant p
                  WHERE p.request_id = r.id
                    AND p.tenant_id = r.tenant_id
                    AND p.round_no = r.round_no
                    AND p.user_id = #{userId}
                )
                OR EXISTS (
                  SELECT 1
                  FROM t_approval_participant p
                  JOIN t_approval_delegation d ON d.from_user_id = p.user_id
                                             AND d.tenant_id = p.tenant_id
                  WHERE p.request_id = r.id
                    AND p.tenant_id = r.tenant_id
                    AND p.round_no = r.round_no
                    AND p.participant_role = 'approver'
                    AND d.to_user_id = #{userId}
                    AND d.deleted_flag = 0
                    AND d.valid_from &lt;= #{today}
                    AND (d.valid_to IS NULL OR d.valid_to &gt;= #{today})
                    AND (
                      NOT EXISTS (
                        SELECT 1
                        FROM t_approval_delegation_type dt_any
                        WHERE dt_any.tenant_id = d.tenant_id
                          AND dt_any.delegation_id = d.id
                      )
                      OR EXISTS (
                        SELECT 1
                        FROM t_approval_delegation_type dt
                        WHERE dt.tenant_id = d.tenant_id
                          AND dt.delegation_id = d.id
                          AND dt.request_type = r.request_type
                      )
                    )
                )
              )
            </if>
            <choose>
              <when test="status != null and status != ''">
                AND r.status = #{status}
              </when>
              <when test="view == 'completed'">
                AND r.status IN ('approved', 'rejected', 'withdrawn', 'conflict')
              </when>
              <when test="view == 'inbox' or view == 'inbox-all'">
                AND r.status IN ('requested', 'in_review')
              </when>
            </choose>
            <if test="view == 'mine'">
              AND (r.applicant_id = #{userId} OR r.proxy_applicant_id = #{userId})
            </if>
            ORDER BY r.requested_at DESC, r.id DESC
            </script>
            """)
    List<ApprovalRequest> selectVisibleScopeRows(@Param("userId") Long userId,
                                                  @Param("admin") boolean admin,
                                                  @Param("tenantId") String tenantId,
                                                  @Param("today") LocalDate today,
                                                  @Param("view") String view,
                                                  @Param("status") String status);

    /** 除外判定後に確定したページ分の行だけを引く（順序は呼出側でid順に並べ直す）。 */
    @Select("""
            <script>
            SELECT * FROM t_approval_request
            WHERE tenant_id = #{tenantId} AND deleted_flag = 0 AND id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">
              #{id}
            </foreach>
            </script>
            """)
    List<ApprovalRequest> selectByIdsAndTenant(@Param("ids") Collection<Long> ids,
                                               @Param("tenantId") String tenantId);
}
