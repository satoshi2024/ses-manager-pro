package com.ses.mapper.gl;

import com.ses.common.mybatis.AppendOnlyMapper;
import com.ses.entity.gl.GlEntry;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/** 確定仕訳見出しの追記専用 mapper。 */
@Mapper
public interface GlEntryMapper extends AppendOnlyMapper<GlEntry> {

    @Override
    default String appendOnlyTable() {
        return "t_gl_entry";
    }

    /** 毎日点検用: 見出し合計と明細の DB 集計が一致しない仕訳を検出する。 */
    @Select("<script>"
            + "SELECT e.id AS entryId, e.entry_number AS entryNumber, e.legal_entity_id AS legalEntityId, "
            + "e.transaction_date AS transactionDate, e.total_debit AS headerDebit, e.total_credit AS headerCredit, "
            + "COALESCE(SUM(CASE WHEN l.side = 'DEBIT' THEN l.amount ELSE 0 END), 0) AS lineDebit, "
            + "COALESCE(SUM(CASE WHEN l.side = 'CREDIT' THEN l.amount ELSE 0 END), 0) AS lineCredit "
            + "FROM t_gl_entry e "
            + "LEFT JOIN t_gl_line l ON l.entry_id = e.id "
            + "WHERE e.tenant_id = #{tenantId} "
            + "<if test='legalEntityIds != null and !legalEntityIds.isEmpty()'>"
            + "AND e.legal_entity_id IN "
            + "<foreach collection='legalEntityIds' item='eid' open='(' separator=',' close=')'>#{eid}</foreach> "
            + "</if>"
            + "GROUP BY e.id, e.entry_number, e.legal_entity_id, e.transaction_date, e.total_debit, e.total_credit "
            + "HAVING e.total_debit &lt;&gt; COALESCE(SUM(CASE WHEN l.side = 'DEBIT' THEN l.amount ELSE 0 END), 0) "
            + "OR e.total_credit &lt;&gt; COALESCE(SUM(CASE WHEN l.side = 'CREDIT' THEN l.amount ELSE 0 END), 0) "
            + "OR COALESCE(SUM(CASE WHEN l.side = 'DEBIT' THEN l.amount ELSE 0 END), 0) "
            + "&lt;&gt; COALESCE(SUM(CASE WHEN l.side = 'CREDIT' THEN l.amount ELSE 0 END), 0)"
            + "</script>")
    List<Map<String, Object>> findUnbalancedEntries(@Param("tenantId") String tenantId,
                                                    @Param("legalEntityIds") List<Long> legalEntityIds);

    /** 指定期の開始残高仕訳ID一覧（REPEATABLE READ の古い snapshot を避けるため t_gl_period FOR UPDATE 下で現在読取り）。 */
    @Select("SELECT e.id FROM t_gl_entry e "
            + "WHERE e.tenant_id = #{tenantId} AND e.legal_entity_id = #{legalEntityId} "
            + "AND e.opening_period_key = #{periodId} FOR UPDATE")
    List<Long> selectOpeningIdsForUpdate(@Param("tenantId") String tenantId,
                                         @Param("legalEntityId") Long legalEntityId,
                                         @Param("periodId") Long periodId);

    /** 指定対象IDに対する取消仕訳の reversed_target_id 一覧（現在読取り）。 */
    @Select("<script>"
            + "SELECT r.reversed_target_id FROM t_gl_entry r "
            + "WHERE r.tenant_id = #{tenantId} AND r.reversed_target_id IN "
            + "<foreach collection='targetIds' item='id' open='(' separator=',' close=')'>#{id}</foreach> "
            + "FOR UPDATE"
            + "</script>")
    List<Long> selectReversedTargetIdsForUpdate(@Param("tenantId") String tenantId,
                                                @Param("targetIds") List<Long> targetIds);

    /** 業務データに紐付く、取消仕訳でなく取り消されてもいない確定仕訳の件数（業務の行の削除ガード用）。 */
    @Select("SELECT COUNT(*) FROM t_gl_entry e WHERE e.tenant_id = #{tenantId} "
            + "AND e.source_type = #{sourceType} AND e.source_id = #{sourceId} AND e.entry_type <> 'REVERSAL' "
            + "AND NOT EXISTS (SELECT 1 FROM t_gl_entry r WHERE r.reversed_target_id = e.id)")
    long countLiveBySource(@Param("tenantId") String tenantId, @Param("sourceType") String sourceType,
                           @Param("sourceId") Long sourceId);

    /** {@link #countLiveBySource} と同じ数え方で、source_event が一致するもの。 */
    @Select("SELECT COUNT(*) FROM t_gl_entry e WHERE e.tenant_id = #{tenantId} "
            + "AND e.source_type = #{sourceType} AND e.source_event = #{sourceEvent} AND e.entry_type <> 'REVERSAL' "
            + "AND NOT EXISTS (SELECT 1 FROM t_gl_entry r WHERE r.reversed_target_id = e.id)")
    long countLiveBySourceEvent(@Param("tenantId") String tenantId, @Param("sourceType") String sourceType,
                                @Param("sourceEvent") String sourceEvent);

    /** 指定期内の確定仕訳件数（期の日付変更ガード用）。 */
    @Select("SELECT COUNT(*) FROM t_gl_entry WHERE tenant_id = #{tenantId} AND period_id = #{periodId}")
    long countByPeriod(@Param("tenantId") String tenantId, @Param("periodId") Long periodId);

    /** CSV・関連リンク表示用: 指定IDの仕訳番号と期番号を一括取得する（#1667）。 */
    @Select("<script>"
            + "SELECT e.id, e.entry_number AS entryNumber, p.period_number AS periodNumber "
            + "FROM t_gl_entry e LEFT JOIN t_gl_period p ON p.id = e.period_id "
            + "WHERE e.tenant_id = #{tenantId} AND e.id IN "
            + "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + "</script>")
    List<Map<String, Object>> selectEntryNumbersByIds(@Param("tenantId") String tenantId,
                                                      @Param("ids") List<Long> ids);

    /** 指定仕訳が既に取り消されているか確認する。 */
    @Select("SELECT id FROM t_gl_entry WHERE tenant_id = #{tenantId} AND reversed_target_id = #{targetId} LIMIT 1")
    Long findReversalId(@Param("tenantId") String tenantId, @Param("targetId") Long targetId);

    /** 指定仕訳を元にした訂正仕訳ID一覧（決算整理の訂正は決算整理のまま。GL-R09）。 */
    @Select("SELECT id FROM t_gl_entry WHERE tenant_id = #{tenantId} AND original_entry_id = #{originalId} "
            + "AND entry_type IN ('CORRECTION', 'CLOSING_ADJ') ORDER BY id ASC")
    List<Long> findCorrectionIds(@Param("tenantId") String tenantId, @Param("originalId") Long originalId);

    /** 確定直前の明細 DB 合計確認（貸借一致の三重防御・第2層）。 */
    @Select("SELECT COALESCE(SUM(CASE WHEN side = 'DEBIT' THEN amount ELSE 0 END), 0) "
            + "FROM t_gl_line WHERE entry_id = #{entryId}")
    BigDecimal sumDebitByEntry(@Param("entryId") Long entryId);

    @Select("SELECT COALESCE(SUM(CASE WHEN side = 'CREDIT' THEN amount ELSE 0 END), 0) "
            + "FROM t_gl_line WHERE entry_id = #{entryId}")
    BigDecimal sumCreditByEntry(@Param("entryId") Long entryId);

    /** 仕訳の行を FOR UPDATE で取る（追記専用なので更新はしない。取消と銀行明細の対応づけを直列にする。GL-R15）。 */
    @Select("SELECT id FROM t_gl_entry WHERE id = #{id} FOR UPDATE")
    Long lockById(@Param("id") Long id);
}
