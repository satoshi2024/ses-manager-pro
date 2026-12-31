package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.IntegrationJob;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

@Mapper
public interface IntegrationJobMapper extends BaseMapper<IntegrationJob> {

    /**
     * PENDING または RETRYABLE な job を RUNNING に claim する条件付き CAS 更新。
     * next_retry_at が NULL または現在時刻以前のものだけを対象にする。
     * version もインクリメントして二重実行防止 (platform-invariants §3.2, design §6.3)。
     */
    @Update("UPDATE t_integration_job " +
            "SET status = 'RUNNING', attempt_count = attempt_count + 1, version = version + 1, updated_at = #{now} " +
            "WHERE id = #{id} AND version = #{version} AND status IN ('PENDING', 'RETRYABLE') " +
            "  AND (next_retry_at IS NULL OR next_retry_at <= #{now}) " +
            "  AND deleted_flag = 0")
    int claimJobCas(@Param("id") Long id,
                    @Param("version") int version,
                    @Param("now") LocalDateTime now);

    /**
     * バージョン CAS で RUNNING → SUCCEEDED へ遷移する。
     * 戻り値 1=成功、0=CAS 競合または既に終端状態。
     */
    @Update("UPDATE t_integration_job " +
            "SET status = 'SUCCEEDED', external_id = #{externalId}, provider_request_id = #{providerRequestId}, " +
            "    sent_at = #{sentAt}, provider_operation_id = #{providerOperationId}, error_code = NULL, error_category = NULL, error_message_safe = NULL, " +
            "    version = version + 1, updated_at = NOW() " +
            "WHERE id = #{id} AND version = #{version} AND status = 'RUNNING' AND deleted_flag = 0")
    int transitionToSucceeded(@Param("id") Long id,
                              @Param("version") int version,
                              @Param("externalId") String externalId,
                              @Param("providerRequestId") String providerRequestId,
                              @Param("providerOperationId") String providerOperationId,
                              @Param("sentAt") LocalDateTime sentAt);

    /**
     * プロバイダ応答をローカル状態更新より先に記録し、照合可能にする（#1713）。
     * 後続の業務確認（月次締め・状態CAS・金額照合）で失敗してもfreee取引IDが残るよう、
     * 状態遷移とは別に先に保存する。nullの項目は既存値を消さない（再試行でIDを失わない）。
     * versionは進めないため、後続の状態遷移CASには影響しない。
     */
    @Update("UPDATE t_integration_job SET external_id = COALESCE(#{externalId}, external_id), " +
            "provider_request_id = COALESCE(#{providerRequestId}, provider_request_id), " +
            "provider_operation_id = COALESCE(#{providerOperationId}, provider_operation_id), " +
            "updated_at = NOW() WHERE id = #{id} AND deleted_flag = 0")
    int updateProviderMetadata(@Param("id") Long id,
                               @Param("externalId") String externalId,
                               @Param("providerRequestId") String providerRequestId,
                               @Param("providerOperationId") String providerOperationId);

    /**
     * バージョン CAS で RUNNING → RETRYABLE ステータスと次回試行時刻を設定する。
     * 戻り値 1=成功、0=CAS 競合。
     */
    @Update("UPDATE t_integration_job " +
            "SET status = 'RETRYABLE', error_code = #{errorCode}, error_category = #{errorCategory}, error_message_safe = #{safeMessage}, " +
            "    next_retry_at = #{nextRetryAt}, " +
            "    attempt_count = CASE WHEN attempt_count + #{attemptDelta} < 0 THEN 0 ELSE attempt_count + #{attemptDelta} END, " +
            "    send_wait_started_at = #{sendWaitStartedAt}, " +
            "    version = version + 1, updated_at = NOW() " +
            "WHERE id = #{id} AND version = #{version} AND status = 'RUNNING' AND deleted_flag = 0")
    int updateStatusToRetryable(@Param("id") Long id,
                                @Param("version") int version,
                                @Param("errorCode") String errorCode,
                                @Param("errorCategory") String errorCategory,
                                @Param("safeMessage") String safeMessage,
                                @Param("nextRetryAt") LocalDateTime nextRetryAt,
                                @Param("attemptDelta") int attemptDelta,
                                @Param("sendWaitStartedAt") LocalDateTime sendWaitStartedAt);

    /**
     * due なジョブのうち、接続が送信抑制中（利用制限・レート制限）でないもの（#1711）。
     * 抑制中の接続のジョブで枠を埋めず、ほかの接続のジョブを進める。
     */
    @Select("SELECT j.* FROM t_integration_job j "
            + "LEFT JOIN m_integration_connection c ON c.id = j.connection_id AND c.deleted_flag = 0 "
            + "WHERE j.status IN ('PENDING', 'RETRYABLE') "
            + "AND (j.next_retry_at IS NULL OR j.next_retry_at <= #{now}) "
            + "AND (c.id IS NULL OR c.send_suspended_until IS NULL OR c.send_suspended_until <= #{now}) "
            + "AND j.deleted_flag = 0 ORDER BY j.id ASC LIMIT #{limit}")
    java.util.List<IntegrationJob> selectDueJobsExcludingSuspended(@Param("now") LocalDateTime now,
                                                                   @Param("limit") int limit);

    /**
     * バージョン CAS で FAILED へ遷移する (fromStatus 指定)。
     * 戻り値 1=成功、0=CAS 競合。
     */
    @Update("UPDATE t_integration_job " +
            "SET status = 'FAILED', error_code = #{errorCode}, error_category = #{errorCategory}, error_message_safe = #{safeMessage}, " +
            "    version = version + 1, updated_at = NOW() " +
            "WHERE id = #{id} AND version = #{version} AND status = #{fromStatus} AND deleted_flag = 0")
    int transitionToFailed(@Param("id") Long id,
                           @Param("version") int version,
                           @Param("fromStatus") String fromStatus,
                           @Param("errorCode") String errorCode,
                           @Param("errorCategory") String errorCategory,
                           @Param("safeMessage") String safeMessage);

    /**
     * 利用制限の待機上限超過で FAILED へ遷移する。待機の試行は試行回数に数えないため、
     * claimで増えた分を戻す（試行回数は待機以外の試行だけを表す）。
     */
    @Update("UPDATE t_integration_job " +
            "SET status = 'FAILED', error_code = #{errorCode}, error_category = #{errorCategory}, " +
            "    error_message_safe = #{safeMessage}, send_wait_started_at = NULL, " +
            "    attempt_count = CASE WHEN attempt_count > 0 THEN attempt_count - 1 ELSE 0 END, " +
            "    version = version + 1, updated_at = NOW() " +
            "WHERE id = #{id} AND version = #{version} AND status = 'RUNNING' AND deleted_flag = 0")
    int transitionRateLimitWaitExceeded(@Param("id") Long id,
                                        @Param("version") int version,
                                        @Param("errorCode") String errorCode,
                                        @Param("errorCategory") String errorCategory,
                                        @Param("safeMessage") String safeMessage);

    /**
     * FAILED から CANCELLED へのバージョン CAS 遷移（取引作成系の送信ジョブだけ。呼出側で種別を確認する）。
     * 取消すと送信の世代が進み、内容を直して再送信できる（次の世代は作成前にfreeeの既存取引を確認する）。
     */
    @Update("UPDATE t_integration_job " +
            "SET status = 'CANCELLED', error_code = 'USER_CANCELLED', error_category = 'BUSINESS', error_message_safe = #{reason}, " +
            "    version = version + 1, updated_at = NOW() " +
            "WHERE id = #{id} AND version = #{version} AND status = 'FAILED' AND deleted_flag = 0")
    int transitionFailedToCancelled(@Param("id") Long id,
                                    @Param("version") Integer version,
                                    @Param("reason") String reason);

    /**
     * システムの判断（SES側の入金消込の取消・実行前の状態確認）による CANCELLED へのバージョン CAS 遷移。
     * 利用者の取消（USER_CANCELLED）と区別できるよう理由コードを保存する。状態は呼出側が読んだ値（fromStatus）で照合する。
     */
    @Update("UPDATE t_integration_job " +
            "SET status = 'CANCELLED', error_code = #{errorCode}, error_category = 'BUSINESS', error_message_safe = #{reason}, " +
            "    version = version + 1, updated_at = NOW() " +
            "WHERE id = #{id} AND version = #{version} AND status = #{fromStatus} " +
            "  AND status IN ('PENDING', 'RETRYABLE', 'RUNNING', 'FAILED') AND deleted_flag = 0")
    int transitionToCancelledBySystem(@Param("id") Long id,
                                      @Param("version") Integer version,
                                      @Param("fromStatus") String fromStatus,
                                      @Param("errorCode") String errorCode,
                                      @Param("reason") String reason);

    /**
     * 成功済みのジョブへ要対応の印（理由コード・安全メッセージ）を付ける。状態は SUCCEEDED のまま変えない。
     */
    @Update("UPDATE t_integration_job " +
            "SET error_code = #{errorCode}, error_category = 'BUSINESS', error_message_safe = #{reason}, " +
            "    version = version + 1, updated_at = NOW() " +
            "WHERE id = #{id} AND status = 'SUCCEEDED' AND deleted_flag = 0")
    int markSucceededActionRequired(@Param("id") Long id,
                                    @Param("errorCode") String errorCode,
                                    @Param("reason") String reason);

    /**
     * 取消済みのジョブへ要対応の印（理由コード・安全メッセージ）を付ける。状態は CANCELLED のまま変えない。
     * 送信中に取消されたが外部取引が作成され、補償取消も登録できなかった場合に使う（PR #1622 review 低2）。
     */
    @Update("UPDATE t_integration_job " +
            "SET error_code = #{errorCode}, error_category = 'BUSINESS', error_message_safe = #{reason}, " +
            "    version = version + 1, updated_at = NOW() " +
            "WHERE id = #{id} AND status = 'CANCELLED' AND deleted_flag = 0")
    int markCancelledActionRequired(@Param("id") Long id,
                                    @Param("errorCode") String errorCode,
                                    @Param("reason") String reason);

    /**
     * PENDING, RETRYABLE, または RUNNING から CANCELLED へのバージョン CAS 遷移。
     */
    @Update("UPDATE t_integration_job " +
            "SET status = 'CANCELLED', error_code = 'USER_CANCELLED', error_category = 'BUSINESS', error_message_safe = #{reason}, " +
            "    version = version + 1, updated_at = NOW() " +
            "WHERE id = #{id} AND version = #{version} AND status IN ('PENDING', 'RETRYABLE', 'RUNNING') AND deleted_flag = 0")
    int transitionToCancelled(@Param("id") Long id,
                              @Param("version") int version,
                              @Param("reason") String reason);

    /**
     * RETRYABLE または FAILED から PENDING への手動リセット (バージョン CAS)。
     */
    @Update("UPDATE t_integration_job " +
            "SET status = 'PENDING', next_retry_at = NULL, send_wait_started_at = NULL, error_code = NULL, error_category = NULL, error_message_safe = NULL, " +
            "    version = version + 1, updated_at = NOW() " +
            "WHERE id = #{id} AND version = #{version} AND status IN ('RETRYABLE', 'FAILED') AND deleted_flag = 0")
    int transitionToManualRetry(@Param("id") Long id,
                                @Param("version") int version);

    /**
     * RUNNING 状態でリース期限を超過した stale job を RETRYABLE へ一括復旧する。
     */
    @Update("UPDATE t_integration_job " +
            "SET status = 'RETRYABLE', next_retry_at = NOW(), version = version + 1, updated_at = NOW() " +
            "WHERE status = 'RUNNING' AND updated_at < #{staleThreshold} AND deleted_flag = 0")
    int recoverStaleRunning(@Param("staleThreshold") LocalDateTime staleThreshold);

    // ===== 組織scope中のジョブ参照（#638。対象の帰属をSQL側のEXISTSで判定する） =====
    //
    // 以前は許可範囲の全請求書・全期間の実績→BP支払・全経費・全入金のIDをJavaへ読み込み、
    // target_id IN (...) へ展開していた。月や期間の条件が無いため、業務データが溜まるほど
    // INリストとメモリが伸び続ける（.claude/rules/capacity.md と同じ形）。帰属判定を
    // ジョブ行へ相関したEXISTSにし、渡すパラメータは許可組織・直属ユーザー・基準日・tenantだけにした。
    // 組織と直属は組織階層と配下の人数で有界で、業務の全期間件数では伸びない。
    //
    // 母集団の条件はID集合版の正本をそのまま相関形にしたもの。片方を変えたらもう片方も揃えること:
    //   請求書 = InvoiceMapper.selectInvoiceIdsByOrganizationScope
    //   契約   = ContractMapper.selectContractIdsByOrganizationScope
    //   要員   = EngineerAccountLinkMapper.selectEngineerIdsByOrganizationScope
    // 原価センタ・担当営業の所属による例外は無い。ジョブの organization_id（会計側の組織）に加えて
    // 対象が業務母集団に入ることを必要条件とし、帰属を証明できない対象種別・対象は出さない。
    // 対象行の論理削除の扱いも従来のID集合取得と同じ（BP支払・経費は deleted_flag = 0、
    // 実績・入金は論理削除列を持たない）。

    /**
     * 請求書 {@code i} が組織scopeの業務母集団に入る条件（{@code InvoiceMapper} のID集合版と同じ）。
     * 明細が1件も無い請求書と、明細のどれか1件でも範囲外・帰属不明な請求書は入らない。
     *
     * <p>直属の分岐は {@code IS NOT NULL} を付ける。{@code NOT (... OR l.sys_user_id IN (...))} のままだと、
     * アカウント連携の無い明細では {@code IN} が NULL になり、直属ユーザーが1人でも居ると
     * {@code NOT (false OR NULL)} が NULL になって範囲外・帰属不明の明細が「悪い明細」に数えられず、
     * 他部門の請求書が母集団へ入ってしまう。
     */
    String INVOICE_ORGANIZATION_SCOPE_I = """
            i.deleted_flag = 0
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
            """;

    /**
     * 契約 {@code c} が組織scopeの業務母集団に入る FROM〜WHERE（{@code ContractMapper} のID集合版と同じ。
     * 要員会計履歴を正とし、履歴が無い場合だけ現在所属→アカウント連携の主所属へフォールバックする）。
     * 呼出側が末尾へ {@code AND c.id = ...} の相関条件を足す。
     */
    String CONTRACT_ORGANIZATION_SCOPE_C = """
            t_contract c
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
            """;

    /**
     * 要員 {@code e} が組織scopeの業務母集団に入る FROM〜WHERE
     * （{@code EngineerAccountLinkMapper} のID集合版と同じ。履歴が {@code UNKNOWN} なら明示的に除外する）。
     * 呼出側が末尾へ {@code AND e.id = ...} の相関条件を足す。
     */
    String ENGINEER_ORGANIZATION_SCOPE_E = """
            t_engineer e
            LEFT JOIN t_engineer_account_link l ON l.engineer_id = e.id
            LEFT JOIN sys_user u ON u.id = l.sys_user_id AND u.deleted_flag = 0
            LEFT JOIN t_engineer_accounting_history eh ON eh.engineer_id = e.id
                 AND eh.deleted_flag = 0
                 AND eh.valid_from &lt;= #{asOf}
                 AND (eh.valid_to IS NULL OR eh.valid_to &gt;= #{asOf})
            LEFT JOIN t_user_organization uo ON uo.user_id = l.sys_user_id
                 AND uo.primary_flag = 1 AND uo.deleted_flag = 0
                 AND uo.valid_from &lt;= #{asOf}
                 AND (uo.valid_to IS NULL OR uo.valid_to &gt;= #{asOf})
            WHERE e.deleted_flag = 0
              AND e.tenant_id = #{tenantId}
              AND (l.id IS NULL OR (l.tenant_id = #{tenantId} AND u.tenant_id = #{tenantId}))
              AND (
                <if test="organizationIds != null and organizationIds.size() > 0">
                  CASE
                    WHEN eh.id IS NULL THEN COALESCE(e.organization_id, uo.organization_id)
                    WHEN eh.organization_history_status = 'UNKNOWN' THEN NULL
                    ELSE eh.organization_id
                  END IN <foreach collection="organizationIds" item="id" open="(" separator="," close=")">#{id}</foreach>
                </if>
                <if test="directUserIds != null and directUserIds.size() > 0">
                  <if test="organizationIds != null and organizationIds.size() > 0">OR</if>
                  l.sys_user_id IN <foreach collection="directUserIds" item="id" open="(" separator="," close=")">#{id}</foreach>
                </if>
                <if test="(organizationIds == null or organizationIds.size() == 0) and (directUserIds == null or directUserIds.size() == 0)">1 = 0</if>
              )
            """;

    /**
     * ジョブ {@code j} の組織scope境界。ジョブの組織が許可範囲で、かつ対象
     * （請求書／BP支払→実績→契約／経費→要員／入金→消込先請求書）が業務母集団に入るときだけ可視。
     * 許可組織が空なら0件（直属ユーザーだけでは開かない。従来と同じ）。
     * 一覧と詳細で同じ条件を使うため、件数・並び・詳細404が食い違わない。
     */
    String JOB_ORGANIZATION_SCOPE_J = """
            <choose>
              <when test="organizationIds != null and organizationIds.size() > 0">
                AND j.organization_id IN <foreach collection="organizationIds" item="id" open="(" separator="," close=")">#{id}</foreach>
              </when>
              <otherwise>AND 1 = 0</otherwise>
            </choose>
            AND (
              (j.target_type = 'INVOICE' AND EXISTS (
                 SELECT 1 FROM t_invoice i WHERE i.id = j.target_id AND
            """ + INVOICE_ORGANIZATION_SCOPE_I + """
              ))
              OR (j.target_type = 'BP_PAYMENT' AND EXISTS (
                 SELECT 1 FROM t_bp_payment bp
                 JOIN t_work_record w ON w.id = bp.work_record_id
                 WHERE bp.id = j.target_id AND bp.deleted_flag = 0
                   AND EXISTS (SELECT 1 FROM
            """ + CONTRACT_ORGANIZATION_SCOPE_C + """
                     AND c.id = w.contract_id)
              ))
              OR (j.target_type = 'EXPENSE_REQUEST' AND EXISTS (
                 SELECT 1 FROM t_expense_request ex
                 WHERE ex.id = j.target_id AND ex.deleted_flag = 0
                   AND EXISTS (SELECT 1 FROM
            """ + ENGINEER_ORGANIZATION_SCOPE_E + """
                     AND e.id = ex.engineer_id)
              ))
              OR (j.target_type = 'BANK_DEPOSIT' AND EXISTS (
                 SELECT 1 FROM t_bank_deposit d
                 WHERE d.id = j.target_id
                   AND EXISTS (SELECT 1 FROM t_invoice i WHERE i.id = d.matched_invoice_id AND
            """ + INVOICE_ORGANIZATION_SCOPE_I + """
                   )
              ))
            )
            """;

    /**
     * 組織scope中のジョブ一覧。total も同じ条件で数える（MyBatis-Plus のページング）。
     * 状態・種別・対象種別は呼出側が空文字を null へ寄せて渡す。
     */
    @Select("<script>SELECT j.* FROM t_integration_job j"
            + " WHERE j.tenant_id = #{tenantId} AND j.deleted_flag = 0"
            + " <if test=\"status != null\">AND j.status = #{status}</if>"
            + " <if test=\"jobType != null\">AND j.job_type = #{jobType}</if>"
            + " <if test=\"targetType != null\">AND j.target_type = #{targetType}</if>"
            + JOB_ORGANIZATION_SCOPE_J
            + " ORDER BY j.id DESC</script>")
    com.baomidou.mybatisplus.extension.plugins.pagination.Page<IntegrationJob> selectScopedPage(
            com.baomidou.mybatisplus.extension.plugins.pagination.Page<IntegrationJob> page,
            @Param("tenantId") String tenantId,
            @Param("status") String status,
            @Param("jobType") String jobType,
            @Param("targetType") String targetType,
            @Param("organizationIds") java.util.List<Long> organizationIds,
            @Param("directUserIds") java.util.List<Long> directUserIds,
            @Param("asOf") java.time.LocalDate asOf);

    /** 組織scope中のジョブ詳細。範囲外・帰属不明・他tenantは見つからない扱い（404）。 */
    @Select("<script>SELECT j.* FROM t_integration_job j"
            + " WHERE j.id = #{id} AND j.tenant_id = #{tenantId} AND j.deleted_flag = 0"
            + JOB_ORGANIZATION_SCOPE_J
            + "</script>")
    IntegrationJob selectScopedById(
            @Param("id") Long id,
            @Param("tenantId") String tenantId,
            @Param("organizationIds") java.util.List<Long> organizationIds,
            @Param("directUserIds") java.util.List<Long> directUserIds,
            @Param("asOf") java.time.LocalDate asOf);
}
