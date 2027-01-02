package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.dto.analytics.EngineerCreatedAtDto;
import com.ses.entity.Engineer;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.Collection;
import java.util.List;

@Mapper
public interface EngineerMapper extends BaseMapper<Engineer> {

    @org.apache.ibatis.annotations.Update("UPDATE t_engineer SET tenant_id = #{tenantId} "
            + "WHERE id = #{id} AND tenant_id IS NULL AND deleted_flag = 0")
    int assignTenantForRepair(@org.apache.ibatis.annotations.Param("id") Long id,
                              @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    @Select("""
        <script>
        SELECT e.* FROM t_engineer e
        WHERE e.tenant_id = #{tenantId} AND e.deleted_flag = 0 AND (e.status IS NULL OR e.status != '社内')
          <choose>
            <when test="allowedIds != null and allowedIds.size() > 0">
              AND e.id IN <foreach collection="allowedIds" item="id" open="(" separator="," close=")">#{id}</foreach>
            </when>
            <when test="allowedIds != null">AND 1 = 0</when>
          </choose>
          <if test="fullName != null and fullName != ''">AND LOWER(e.full_name) LIKE LOWER(CONCAT('%', REPLACE(REPLACE(REPLACE(#{fullName}, '!', '!!'), '%', '!%'), '_', '!_'), '%')) ESCAPE '!'</if>
          <if test="status != null and status != ''">AND e.status = #{status}</if>
          <if test="employmentType != null and employmentType != ''">AND e.employment_type = #{employmentType}</if>
          <if test="skillIds != null and skillIds.size() > 0">
            <foreach collection="skillIds" item="skillId">
              AND EXISTS (SELECT 1 FROM t_engineer_skill es WHERE es.engineer_id = e.id AND es.skill_id = #{skillId})
            </foreach>
          </if>
          <if test="salesUserId != null">
            AND EXISTS (SELECT 1 FROM t_engineer_sales esales WHERE esales.engineer_id = e.id
              AND esales.sales_user_id = #{salesUserId} AND esales.released_at IS NULL AND esales.deleted_flag = 0)
          </if>
          <if test="includeResigned == null or includeResigned == false">AND e.resigned_at IS NULL</if>
          <if test="accountLinked != null">
            <choose>
              <when test="accountLinked">AND EXISTS (SELECT 1 FROM t_engineer_account_link l WHERE l.engineer_id = e.id AND l.tenant_id = #{tenantId})</when>
              <otherwise>AND NOT EXISTS (SELECT 1 FROM t_engineer_account_link l WHERE l.engineer_id = e.id AND l.tenant_id = #{tenantId})</otherwise>
            </choose>
          </if>
        ORDER BY e.id DESC
        </script>
        """)
    Page<Engineer> selectPageForTenant(Page<Engineer> page,
                                       @Param("tenantId") String tenantId,
                                       @Param("allowedIds") Collection<Long> allowedIds,
                                       @Param("fullName") String fullName,
                                       @Param("status") String status,
                                       @Param("employmentType") String employmentType,
                                       @Param("skillIds") Collection<Long> skillIds,
                                       @Param("salesUserId") Long salesUserId,
                                       @Param("accountLinked") Boolean accountLinked,
                                       @Param("includeResigned") Boolean includeResigned);

    /**
     * 稼動率推移の集計用に id/created_at のみを取得する軽量プロジェクション。
     * remarks 等の大きな列を含む全カラムをメモリに載せずに済む。
     * 母集団はダッシュボードと揃えて tenant で絞る（契約側 selectActiveDateRanges と同じ境界。
     * 絞らないと他tenantの要員が分母だけに入る）。論理削除行は過去月の在籍判定のため
     * deleted_flag 付きで返し、絞り込みは呼び出し側が行う。
     */
    @Select("SELECT id, created_at, updated_at, deleted_flag, resigned_at FROM t_engineer "
            + "WHERE tenant_id = #{tenantId} AND (status IS NULL OR status != '社内')")
    List<EngineerCreatedAtDto> selectCreatedAtOnly(@Param("tenantId") String tenantId);

    /** 孤児ファイル清掃用: 参照中の顔写真保存名を軽量取得する。 */
    @Select("SELECT photo_url FROM t_engineer WHERE deleted_flag = 0 AND photo_url IS NOT NULL")
    List<String> selectAllPhotoUrls();

    @Select("SELECT * FROM t_engineer WHERE id = #{id} AND deleted_flag = 0 FOR UPDATE")
    Engineer selectByIdForUpdate(Long id);

    /** 要員自身の明示的tenant ownershipから母集団を解決する。 */
    @Select("SELECT id FROM t_engineer WHERE tenant_id = #{tenantId} AND deleted_flag = 0")
    java.util.Set<Long> selectOwnedEngineerIds(@Param("tenantId") String tenantId);

    /** 資格・学習gapの一覧母集団。tenant、scope、検索条件をすべてSQLで適用する。 */
    @Select("""
        <script>
        SELECT e.*
        FROM t_engineer e
        WHERE e.deleted_flag = 0 AND (e.status IS NULL OR e.status != '社内')
          AND e.tenant_id = #{tenantId}
          <if test="allowedIds != null">
            <choose>
              <when test="allowedIds.size() > 0">
                AND e.id IN
                <foreach collection="allowedIds" item="id" open="(" separator="," close=")">#{id}</foreach>
              </when>
              <otherwise>AND 1 = 0</otherwise>
            </choose>
          </if>
          <if test="engineerId != null">AND e.id = #{engineerId}</if>
          <if test="engineerName != null and engineerName != ''">
            AND LOWER(e.full_name) LIKE LOWER(CONCAT('%', REPLACE(REPLACE(REPLACE(#{engineerName}, '!', '!!'), '%', '!%'), '_', '!_'), '%')) ESCAPE '!'
          </if>
          <if test="engineerStatus != null and engineerStatus != ''">
            AND e.status = #{engineerStatus}
          </if>
          <if test="includeResigned == null or includeResigned == false">AND e.resigned_at IS NULL</if>
        ORDER BY e.id DESC
        </script>
        """)
    List<Engineer> selectPopulationForTenant(@Param("tenantId") String tenantId,
                                             @Param("allowedIds") Collection<Long> allowedIds,
                                             @Param("engineerId") Long engineerId,
                                             @Param("engineerName") String engineerName,
                                             @Param("engineerStatus") String engineerStatus,
                                             @Param("includeResigned") Boolean includeResigned);

    /** 社内の利用者本人の行（#1757）。休暇の付与・代行申請の対象にだけ使い、要員の選択肢には混ぜない。 */
    @Select("SELECT e.* FROM t_engineer e WHERE e.tenant_id = #{tenantId} AND e.deleted_flag = 0 "
            + "AND e.status = '社内' AND e.resigned_at IS NULL ORDER BY e.id DESC")
    List<Engineer> selectInternalStaffForTenant(@Param("tenantId") String tenantId);

    /** 経費・会計プレビューの要員も明示的tenant ownershipで解決する。 */
    @Select("SELECT e.* FROM t_engineer e "
            + "WHERE e.id = #{id} AND e.tenant_id = #{tenantId} AND e.deleted_flag = 0")
    Engineer selectByIdForTenant(@org.apache.ibatis.annotations.Param("id") Long id,
                                 @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    /** 経費管理画面の表示名も、一覧SQLと同じtenant ownershipで解決する。 */
    @Select("""
        <script>
        SELECT e.*
        FROM t_engineer e
        WHERE e.deleted_flag = 0
          AND e.tenant_id = #{tenantId}
          AND e.id IN
          <foreach collection="engineerIds" item="id" open="(" separator="," close=")">
            #{id}
          </foreach>
        </script>
        """)
    List<Engineer> selectByIdsForTenant(@org.apache.ibatis.annotations.Param("engineerIds") Collection<Long> engineerIds,
                                        @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    /**
     * 経費の表示名解決。所有権は要員行のtenantを正とし、account linkは任意にする
     * （退社完了で紐付けが履歴へ移っても表示名が消えない。#765）。tenant列が無い
     * legacy要員は、従来どおり信頼できるlinkがあるtenantだけ返す。
     */
    @Select("""
        <script>
        SELECT DISTINCT e.*
          FROM t_engineer e
          LEFT JOIN t_engineer_account_link l
                  ON l.engineer_id = e.id
                 AND l.tenant_id = #{tenantId}
          LEFT JOIN sys_user u
                  ON u.id = l.sys_user_id
                 AND u.tenant_id = #{tenantId}
                 AND u.deleted_flag = 0
         WHERE e.deleted_flag = 0
           AND (e.tenant_id = #{tenantId} OR (l.id IS NOT NULL AND u.id IS NOT NULL))
           AND e.id IN
           <foreach collection="engineerIds" item="id" open="(" separator="," close=")">
             #{id}
           </foreach>
        </script>
        """)
    List<Engineer> selectByIdsForOwnerTenant(@Param("engineerIds") Collection<Long> engineerIds,
                                             @Param("tenantId") String tenantId);

    /** 経費の単一要員表示名解決。所有権の判定は {@link #selectByIdsForOwnerTenant} と同じ（#765）。 */
    @Select("SELECT DISTINCT e.* FROM t_engineer e "
            + "LEFT JOIN t_engineer_account_link l ON l.engineer_id = e.id AND l.tenant_id = #{tenantId} "
            + "LEFT JOIN sys_user u ON u.id = l.sys_user_id AND u.tenant_id = #{tenantId} AND u.deleted_flag = 0 "
            + "WHERE e.id = #{id} AND e.deleted_flag = 0 "
            + "AND (e.tenant_id = #{tenantId} OR (l.id IS NOT NULL AND u.id IS NOT NULL))")
    Engineer selectByIdForOwnerTenant(@Param("id") Long id, @Param("tenantId") String tenantId);

    /** 月次snapshotのBench母集団を明示的な要員ownershipへ限定する。 */
    @Select("""
        <script>
        SELECT e.id AS engineerId,
               CASE
                 WHEN eh.id IS NULL THEN COALESCE(e.organization_id, uo.organization_id)
                 WHEN eh.organization_history_status = 'UNKNOWN' THEN NULL
                 ELSE COALESCE(eh.organization_id, uo.organization_id)
               END AS organizationId,
               CASE WHEN eh.id IS NULL THEN e.cost_center_id ELSE eh.cost_center_id END AS costCenterId,
               COALESCE(CASE WHEN eh.id IS NULL THEN e.expected_unit_price ELSE eh.expected_unit_price END, 0) AS waitCost
        FROM t_engineer e
        LEFT JOIN t_engineer_account_link l ON l.engineer_id = e.id AND l.tenant_id = #{tenantId}
        LEFT JOIN t_engineer_accounting_history eh ON eh.engineer_id = e.id
             AND eh.deleted_flag = 0
             AND eh.valid_from &lt;= #{monthStart} AND (eh.valid_to IS NULL OR eh.valid_to &gt;= #{monthStart})
        LEFT JOIN t_user_organization uo ON uo.user_id = l.sys_user_id AND uo.tenant_id = #{tenantId}
             AND uo.primary_flag = 1 AND uo.deleted_flag = 0
             AND uo.valid_from &lt;= #{monthStart} AND (uo.valid_to IS NULL OR uo.valid_to &gt;= #{monthStart})
        WHERE e.deleted_flag = 0 AND e.tenant_id = #{tenantId} AND (e.status IS NULL OR e.status != '社内')
          AND (e.resigned_at IS NULL OR e.resigned_at &gt; #{monthEnd})
          AND NOT EXISTS (
            SELECT 1 FROM t_contract c
            JOIN m_customer mc ON mc.id = c.customer_id AND mc.tenant_id = #{tenantId} AND mc.deleted_flag = 0
            WHERE c.engineer_id = e.id AND c.deleted_flag = 0
              AND (c.status IN ('稼動中', '終了') OR (c.status = '準備中' AND #{monthStart} &gt; CURRENT_DATE))
              AND c.start_date IS NOT NULL AND c.start_date &lt;= #{monthEnd}
              AND (c.end_date IS NULL OR c.end_date &gt;= #{monthStart})
          )
        </script>
        """)
    List<com.ses.dto.accounting.AccountingWaitCostSnapshotRow> selectAccountingWaitCostByEngineerForTenant(
            @org.apache.ibatis.annotations.Param("monthStart") java.time.LocalDate monthStart,
            @org.apache.ibatis.annotations.Param("monthEnd") java.time.LocalDate monthEnd,
            @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    /**
     * NF01 lock rank 7（engineer epochのanchor、細粒度epoch計画 §2.2・§3.1）。主キー一点の {@code FOR UPDATE} で行をlockし、
     * anchorの照合に要る列だけを返す。論理削除済みの行も返す（要員削除の後段の営業解除・紐付け解除も、lockしてから
     * 世代を進めるため）。tenantでは絞らず、呼出側がDBの {@code tenant_id} でanchorを作る。epoch列は読まない（E-7）。
     *
     * <p>実行前にMyBatisのsession cacheを消す（{@link #selectByIdForUpdateForTenant} も同じ）。writerはanchorをlockした後に
     * 子行（紐付け・担当営業等）を通常読取で読み直して依存先の変化を判定するが（E-2）、同じtransactionでlock前に同じ照会を
     * 実行していると、cacheがlock前の結果を返し、待っていた相手のcommitを見落とす（W3-16b M6で判明）。</p>
     */
    @Select("SELECT id, tenant_id, deleted_flag, organization_id, legal_entity_id, version FROM t_engineer "
            + "WHERE id = #{id} FOR UPDATE")
    @Options(flushCache = Options.FlushCachePolicy.TRUE)
    Engineer selectScopeAnchorForUpdate(@Param("id") Long id);

    /** 要員行（rank 7）のX lock。実行前にMyBatisのsession cacheを消す（lock後の読み直しをcacheで済ませない）。 */
    @Select("SELECT e.* FROM t_engineer e "
            + "WHERE e.id = #{id} AND e.tenant_id = #{tenantId} AND e.deleted_flag = 0 FOR UPDATE")
    @Options(flushCache = Options.FlushCachePolicy.TRUE)
    Engineer selectByIdForUpdateForTenant(@org.apache.ibatis.annotations.Param("id") Long id,
                                          @org.apache.ibatis.annotations.Param("tenantId") String tenantId);

    @org.apache.ibatis.annotations.Update("UPDATE t_engineer SET version = version + 1 "
            + "WHERE id = #{id} AND tenant_id = #{tenantId} AND version = #{expectedVersion} AND deleted_flag = 0")
    int bumpVersionForTenant(@org.apache.ibatis.annotations.Param("id") Long id,
                             @org.apache.ibatis.annotations.Param("tenantId") String tenantId,
                             @org.apache.ibatis.annotations.Param("expectedVersion") Integer expectedVersion);

    /**
     * 退社済みの印（resigned_at）だけを書き換える。退社の完了で退社基準日を入れ、
     * 復職・入社の完了で NULL へ戻す。status は変えない。version の CAS で競合を検出する。
     */
    @org.apache.ibatis.annotations.Update("UPDATE t_engineer SET resigned_at = #{resignedAt}, "
            + "version = version + 1 "
            + "WHERE id = #{id} AND tenant_id = #{tenantId} AND version = #{expectedVersion} AND deleted_flag = 0")
    int updateResignedAtForTenant(@org.apache.ibatis.annotations.Param("id") Long id,
                                  @org.apache.ibatis.annotations.Param("tenantId") String tenantId,
                                  @org.apache.ibatis.annotations.Param("resignedAt") java.time.LocalDate resignedAt,
                                  @org.apache.ibatis.annotations.Param("expectedVersion") Integer expectedVersion);

    // 希望単価・所属組織・原価部門・経験年数・都道府県・鉄道会社・経歴サマリ・職務要約・自己PR・備考は
    // 編集で空にしたらNULLへ戻せるよう、nullでも常に書く（#268・#861・#1441。Engineer側のALWAYSと揃える。
    // 未送信の部分更新では呼出元が既存値で補完してから渡す）。
    // それ以外の項目は部分更新の呼出元を壊さないよう、nullなら書かない。
    @org.apache.ibatis.annotations.Update("""
        <script>
        UPDATE t_engineer
        <set>
          <if test="engineer.fullName != null">full_name = #{engineer.fullName},</if>
          <if test="engineer.fullNameKana != null">full_name_kana = #{engineer.fullNameKana},</if>
          <if test="engineer.initialName != null">initial_name = #{engineer.initialName},</if>
          <if test="engineer.gender != null">gender = #{engineer.gender},</if>
          <if test="engineer.birthDate != null">birth_date = #{engineer.birthDate},</if>
          <if test="engineer.nationality != null">nationality = #{engineer.nationality},</if>
          <if test="engineer.nearestStation != null">nearest_station = #{engineer.nearestStation},</if>
          <if test="engineer.phone != null">phone = #{engineer.phone},</if>
          prefecture = #{engineer.prefecture},
          railway_company = #{engineer.railwayCompany},
          <if test="engineer.employmentType != null">employment_type = #{engineer.employmentType},</if>
          <if test="engineer.status != null">status = #{engineer.status},</if>
          expected_unit_price = #{engineer.expectedUnitPrice},
          cost_center_id = #{engineer.costCenterId},
          organization_id = #{engineer.organizationId},
          <if test="engineer.overtimeExemptFlag != null">overtime_exempt_flag = #{engineer.overtimeExemptFlag},</if>
          <if test="engineer.availableDate != null">available_date = #{engineer.availableDate},</if>
          experience_years = #{engineer.experienceYears},
          <if test="engineer.japaneseLevel != null">japanese_level = #{engineer.japaneseLevel},</if>
          resume_summary = #{engineer.resumeSummary},
          career_summary = #{engineer.careerSummary},
          self_pr = #{engineer.selfPr},
          <if test="engineer.photoUrl != null">photo_url = #{engineer.photoUrl},</if>
          remarks = #{engineer.remarks},
          version = version + 1
        </set>
        WHERE id = #{engineer.id} AND tenant_id = #{tenantId} AND version = #{expectedVersion} AND deleted_flag = 0
        </script>
        """)
    int updateByIdForTenant(@org.apache.ibatis.annotations.Param("engineer") Engineer engineer,
                            @org.apache.ibatis.annotations.Param("tenantId") String tenantId,
                            @org.apache.ibatis.annotations.Param("expectedVersion") Integer expectedVersion);

    @org.apache.ibatis.annotations.Update("UPDATE t_engineer SET deleted_flag = 1, version = version + 1 "
            + "WHERE id = #{id} AND tenant_id = #{tenantId} AND version = #{expectedVersion} AND deleted_flag = 0")
    int deleteByIdForTenant(@org.apache.ibatis.annotations.Param("id") Long id,
                            @org.apache.ibatis.annotations.Param("tenantId") String tenantId,
                            @org.apache.ibatis.annotations.Param("expectedVersion") Integer expectedVersion);

    /** 組織統合で要員の所属組織を統合先へ付け替える。
     * version を +1 し、並行する単行更新との衝突を検出できるようにする。
     * 単行の期待 version 照合が必要な場合は {@code updateById} を使うこと。 */
    @org.apache.ibatis.annotations.Update(
            "UPDATE t_engineer SET organization_id = #{targetOrganizationId}, version = version + 1 "
                    + "WHERE organization_id = #{organizationId} AND deleted_flag = 0")
    int reassignOrganization(@org.apache.ibatis.annotations.Param("organizationId") Long organizationId,
                             @org.apache.ibatis.annotations.Param("targetOrganizationId") Long targetOrganizationId);

    /**
     * 対象月のBench要員の待機原価を組織・原価部門別に集計する。
     *
     * <p>Bench判定は {@link com.ses.service.UtilizationCalcService} と同じ契約ベースの集計基準を使う
     * （対象月に 稼動中/終了 の契約が期間として重ならない要員をBenchとする。準備中は将来月だけ数える）。
     * {@code t_engineer.status} は「現在」の値しか持たないため、過去月を照会したときに
     * 数字が後から変わってしまう。月次実績は対象月時点で確定していなければならない（R2.2）。
     *
     * <p>組織scopeは呼び出し側でフィルタせず、必ずこのSQLの条件として渡す。
     *
     * <p><b>帰属解決順（design.md「帰属の解決順」と一致させる）</b>:
     * <ol>
     *   <li>要員自身の所属組織（対象月時点の版。{@code t_engineer_accounting_history.organization_id}、
     *       履歴行が無ければ {@code t_engineer.organization_id} の現在値。過去所属を復元できない
     *       {@code UNKNOWN} 行は未配賦として扱う）</li>
     *   <li>1が既知のNULLの場合のみ、対象月時点のアカウント連携ユーザー主所属</li>
     * </ol>
     * 旧実装はこの優先順位が逆（アカウント連携を先に見る）になっていた（第十四次Review P1-4）。
     *
     * <p>原価部門・想定単価も同じ履歴行から対象月時点の版を解決する。<b>{@code COALESCE} ではなく
     * {@code CASE WHEN eh.id IS NULL}</b> で判定するのは、履歴行が見つかった（版が存在する）のに
     * その版の値が明示的なNULLであるケースを、以後の版（未来の値、あるいは要員マスタの現在値）へ
     * 誤ってフォールバックさせないため（第十四次Review P1-5）。履歴行そのものが無い場合
     * （V61/V62適用前からの要員でbackfillが走っていない異常系）だけ、要員マスタの現在値を使う。
     */
    @Select("""
        <script>
        SELECT CASE
                 WHEN eh.id IS NULL THEN COALESCE(e.organization_id, uo.organization_id)
                 WHEN eh.organization_history_status = 'UNKNOWN' THEN NULL
                 ELSE COALESCE(eh.organization_id, uo.organization_id)
               END AS organizationId,
               CASE WHEN eh.id IS NULL THEN e.cost_center_id ELSE eh.cost_center_id END AS costCenterId,
               COALESCE(SUM(CASE WHEN eh.id IS NULL THEN e.expected_unit_price ELSE eh.expected_unit_price END), 0) AS waitCost
        FROM t_engineer e
        LEFT JOIN t_engineer_account_link l ON l.engineer_id = e.id
        LEFT JOIN t_engineer_accounting_history eh ON eh.engineer_id = e.id
             AND eh.deleted_flag = 0
             AND eh.valid_from &lt;= #{monthStart} AND (eh.valid_to IS NULL OR eh.valid_to &gt;= #{monthStart})
        LEFT JOIN t_user_organization uo ON uo.user_id = l.sys_user_id AND uo.primary_flag = 1
             AND uo.deleted_flag = 0
             AND uo.valid_from &lt;= #{monthStart} AND (uo.valid_to IS NULL OR uo.valid_to &gt;= #{monthStart})
        LEFT JOIN m_organization_unit ou ON ou.id = CASE
                 WHEN eh.id IS NULL THEN COALESCE(e.organization_id, uo.organization_id)
                 WHEN eh.organization_history_status = 'UNKNOWN' THEN NULL
                 ELSE COALESCE(eh.organization_id, uo.organization_id)
               END
             AND ou.deleted_flag = 0
        WHERE e.deleted_flag = 0
          AND (e.resigned_at IS NULL OR e.resigned_at &gt; #{monthEnd})
          AND NOT EXISTS (
            SELECT 1 FROM t_contract c
            WHERE c.engineer_id = e.id AND c.deleted_flag = 0
              AND (c.status IN ('稼動中', '終了') OR (c.status = '準備中' AND #{monthStart} &gt; CURRENT_DATE))
              AND c.start_date IS NOT NULL AND c.start_date &lt;= #{monthEnd}
              AND (c.end_date IS NULL OR c.end_date &gt;= #{monthStart})
          )
          <if test="costCenterId != null">AND CASE WHEN eh.id IS NULL THEN e.cost_center_id ELSE eh.cost_center_id END = #{costCenterId}</if>
          <if test="legalEntityId != null">AND ou.legal_entity_id = #{legalEntityId}</if>
          <if test="organizationId != null">AND CASE
                 WHEN eh.id IS NULL THEN COALESCE(e.organization_id, uo.organization_id)
                 WHEN eh.organization_history_status = 'UNKNOWN' THEN NULL
                 ELSE COALESCE(eh.organization_id, uo.organization_id)
               END = #{organizationId}</if>
          <if test="fullAccess == false">
            <choose>
              <when test="allowedIds != null and allowedIds.size() > 0">
                AND CASE
                 WHEN eh.id IS NULL THEN COALESCE(e.organization_id, uo.organization_id)
                 WHEN eh.organization_history_status = 'UNKNOWN' THEN NULL
                 ELSE COALESCE(eh.organization_id, uo.organization_id)
               END IN
                <foreach collection="allowedIds" item="id" open="(" separator="," close=")">#{id}</foreach>
              </when>
              <otherwise>AND 1 = 0</otherwise>
            </choose>
          </if>
        GROUP BY CASE
                 WHEN eh.id IS NULL THEN COALESCE(e.organization_id, uo.organization_id)
                 WHEN eh.organization_history_status = 'UNKNOWN' THEN NULL
                 ELSE COALESCE(eh.organization_id, uo.organization_id)
               END,
                 CASE WHEN eh.id IS NULL THEN e.cost_center_id ELSE eh.cost_center_id END
        </script>
        """)
    List<com.ses.dto.accounting.AccountingWaitCostRow> selectAccountingWaitCost(
            @org.apache.ibatis.annotations.Param("monthStart") java.time.LocalDate monthStart,
            @org.apache.ibatis.annotations.Param("monthEnd") java.time.LocalDate monthEnd,
            @org.apache.ibatis.annotations.Param("fullAccess") boolean fullAccess,
            @org.apache.ibatis.annotations.Param("allowedIds") List<Long> allowedIds,
            @org.apache.ibatis.annotations.Param("legalEntityId") Long legalEntityId,
            @org.apache.ibatis.annotations.Param("organizationId") Long organizationId,
            @org.apache.ibatis.annotations.Param("costCenterId") Long costCenterId);

    /**
     * 月次snapshot用にBench待機原価を要員単位で取得する。
     *
     * <p>所属組織・原価部門・想定単価は<b>対象月時点の履歴</b>から解決する。要員マスタの現在値を
     * 読むと、締めが遅れている間に異動・単価改定を行った場合、確定済み扱いの過去月へ新しい値が
     * 焼き付いてしまう（snapshotは訂正しない運用のため誤りが永続化する）。
     * 解決順・NULL semanticsは {@link #selectAccountingWaitCost} と同一にする。
     */
    @Select("""
        <script>
        SELECT e.id AS engineerId,
               CASE
                 WHEN eh.id IS NULL THEN COALESCE(e.organization_id, uo.organization_id)
                 WHEN eh.organization_history_status = 'UNKNOWN' THEN NULL
                 ELSE COALESCE(eh.organization_id, uo.organization_id)
               END AS organizationId,
               CASE WHEN eh.id IS NULL THEN e.cost_center_id ELSE eh.cost_center_id END AS costCenterId,
               COALESCE(CASE WHEN eh.id IS NULL THEN e.expected_unit_price ELSE eh.expected_unit_price END, 0) AS waitCost
        FROM t_engineer e
        LEFT JOIN t_engineer_account_link l ON l.engineer_id = e.id
        LEFT JOIN t_engineer_accounting_history eh ON eh.engineer_id = e.id
             AND eh.deleted_flag = 0
             AND eh.valid_from &lt;= #{monthStart} AND (eh.valid_to IS NULL OR eh.valid_to &gt;= #{monthStart})
        LEFT JOIN t_user_organization uo ON uo.user_id = l.sys_user_id AND uo.primary_flag = 1
             AND uo.deleted_flag = 0
             AND uo.valid_from &lt;= #{monthStart} AND (uo.valid_to IS NULL OR uo.valid_to &gt;= #{monthStart})
        WHERE e.deleted_flag = 0
          AND (e.resigned_at IS NULL OR e.resigned_at &gt; #{monthEnd})
          AND NOT EXISTS (
            SELECT 1 FROM t_contract c
            WHERE c.engineer_id = e.id AND c.deleted_flag = 0
              AND (c.status IN ('稼動中', '終了') OR (c.status = '準備中' AND #{monthStart} &gt; CURRENT_DATE))
              AND c.start_date IS NOT NULL AND c.start_date &lt;= #{monthEnd}
              AND (c.end_date IS NULL OR c.end_date &gt;= #{monthStart})
          )
        </script>
        """)
    List<com.ses.dto.accounting.AccountingWaitCostSnapshotRow> selectAccountingWaitCostByEngineer(
            @org.apache.ibatis.annotations.Param("monthStart") java.time.LocalDate monthStart,
            @org.apache.ibatis.annotations.Param("monthEnd") java.time.LocalDate monthEnd);
}
