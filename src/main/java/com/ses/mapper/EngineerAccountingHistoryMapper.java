package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.EngineerAccountingHistory;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDate;

/** 要員の会計属性履歴Mapper。 */
@Mapper
public interface EngineerAccountingHistoryMapper extends BaseMapper<EngineerAccountingHistory> {

    /** 現行版（valid_to IS NULL）を指定日の前日で締める。 */
    @Update("UPDATE t_engineer_accounting_history SET valid_to = #{validTo} "
            + "WHERE engineer_id = #{engineerId} AND valid_to IS NULL AND deleted_flag = 0")
    int closeCurrent(@Param("engineerId") Long engineerId, @Param("validTo") LocalDate validTo);

    /** 現行版を1件返す。無ければnull。 */
    @Select("SELECT * FROM t_engineer_accounting_history WHERE engineer_id = #{engineerId} "
            + "AND valid_to IS NULL AND deleted_flag = 0 ORDER BY id DESC LIMIT 1")
    EngineerAccountingHistory selectCurrent(@Param("engineerId") Long engineerId);

    /** 対象月時点の要員会計履歴を1件返す。履歴が無ければnull。 */
    @Select("SELECT * FROM t_engineer_accounting_history WHERE engineer_id = #{engineerId} "
            + "AND valid_from <= #{asOf} AND (valid_to IS NULL OR valid_to >= #{asOf}) "
            + "AND deleted_flag = 0 ORDER BY valid_from DESC, id DESC LIMIT 1")
    EngineerAccountingHistory selectAt(@Param("engineerId") Long engineerId,
                                       @Param("asOf") LocalDate asOf);

    /**
     * 対象月時点の履歴を1件返す。対象月を覆う履歴が無く、対象月が最古の履歴
     * （要員の登録・移行投入時に作られた初期履歴）の開始日より前の場合だけ、
     * その初期履歴を返す（#731/#732）。
     *
     * <p>初期履歴の {@code valid_from} は登録・投入日であり、所属がその日から
     * 始まったことを意味しない。契約・実績が登録日より前の月にあっても、
     * 初期履歴より前の所属変更は記録上存在しないため、初期履歴の組織が
     * その過去月の帰属として証明できる唯一の値になる。逆に、履歴の空白期間
     * （覆う行が無く、対象月以前に始まった行がある場合）は初期履歴へ遡らず
     * nullを返す。初期履歴が {@code UNKNOWN}・組織NULLの場合も、その行自体を
     * 返して呼出側で遮断させる（後の履歴で補完しない）。</p>
     */
    @Select("SELECT * FROM t_engineer_accounting_history WHERE engineer_id = #{engineerId} "
            + "AND deleted_flag = 0 AND ("
            + "(valid_from <= #{asOf} AND (valid_to IS NULL OR valid_to >= #{asOf})) "
            + "OR (valid_from > #{asOf} AND NOT EXISTS (SELECT 1 FROM t_engineer_accounting_history h0 "
            + "WHERE h0.engineer_id = #{engineerId} AND h0.deleted_flag = 0 AND h0.valid_from <= #{asOf}))) "
            + "ORDER BY CASE WHEN valid_from <= #{asOf} THEN 0 ELSE 1 END, "
            + "CASE WHEN valid_from <= #{asOf} THEN valid_from END DESC, "
            + "CASE WHEN valid_from > #{asOf} THEN valid_from END ASC, "
            + "CASE WHEN valid_from <= #{asOf} THEN id END DESC, "
            + "CASE WHEN valid_from > #{asOf} THEN id END ASC LIMIT 1")
    EngineerAccountingHistory selectAtOrInitial(@Param("engineerId") Long engineerId,
                                                @Param("asOf") LocalDate asOf);

    /**
     * 対象月時点で有効な履歴を要員まとめて返す（{@link #selectAtOrInitial} と同じ条件）。
     * 要員ごとに、対象月を覆う行が先頭・次いで初期履歴の順に並ぶため、呼出側が
     * 要員ごとの先頭を取れば selectAtOrInitial の1件と一致する。空のID一覧では呼ばないこと。
     */
    @Select("""
            <script>
            SELECT * FROM t_engineer_accounting_history h
            WHERE h.engineer_id IN
              <foreach collection="engineerIds" item="id" open="(" separator="," close=")">#{id}</foreach>
              AND h.deleted_flag = 0
              AND ((h.valid_from &lt;= #{asOf} AND (h.valid_to IS NULL OR h.valid_to &gt;= #{asOf}))
                OR (h.valid_from &gt; #{asOf} AND NOT EXISTS (
                      SELECT 1 FROM t_engineer_accounting_history h0
                       WHERE h0.engineer_id = h.engineer_id AND h0.deleted_flag = 0
                         AND h0.valid_from &lt;= #{asOf})))
            ORDER BY h.engineer_id,
                     CASE WHEN h.valid_from &lt;= #{asOf} THEN 0 ELSE 1 END,
                     CASE WHEN h.valid_from &lt;= #{asOf} THEN h.valid_from END DESC,
                     CASE WHEN h.valid_from &gt; #{asOf} THEN h.valid_from END ASC,
                     CASE WHEN h.valid_from &lt;= #{asOf} THEN h.id END DESC,
                     CASE WHEN h.valid_from &gt; #{asOf} THEN h.id END ASC
            </script>
            """)
    java.util.List<EngineerAccountingHistory> selectAtByEngineerIds(
            @Param("engineerIds") java.util.List<Long> engineerIds,
            @Param("asOf") LocalDate asOf);

    /**
     * 指定組織が現行版として記録されている要員の会計履歴を返す。
     *
     * <p>組織統合（{@link com.ses.service.impl.OrganizationServiceImpl#merge}）で
     * {@code t_engineer.organization_id} を一括付け替えたあと、履歴側も同じ統合日から
     * 新しい所属組織を記録するために使う。現在値だけを書き換えると、統合前の日付で
     * Bench待機原価を照会したときに統合後の組織が焼き付いてしまう。
     */
    @Select("SELECT * FROM t_engineer_accounting_history WHERE organization_id = #{organizationId} "
            + "AND valid_to IS NULL AND deleted_flag = 0")
    java.util.List<EngineerAccountingHistory> selectCurrentByOrganizationId(
            @Param("organizationId") Long organizationId);

}
