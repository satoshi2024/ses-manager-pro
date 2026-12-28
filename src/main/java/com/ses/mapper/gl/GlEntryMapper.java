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
    @Select("SELECT e.id AS entryId, e.entry_number AS entryNumber, e.legal_entity_id AS legalEntityId, "
            + "e.transaction_date AS transactionDate, e.total_debit AS headerDebit, e.total_credit AS headerCredit, "
            + "COALESCE(SUM(CASE WHEN l.side = 'DEBIT' THEN l.amount ELSE 0 END), 0) AS lineDebit, "
            + "COALESCE(SUM(CASE WHEN l.side = 'CREDIT' THEN l.amount ELSE 0 END), 0) AS lineCredit "
            + "FROM t_gl_entry e "
            + "LEFT JOIN t_gl_line l ON l.entry_id = e.id "
            + "WHERE e.tenant_id = #{tenantId} "
            + "GROUP BY e.id, e.entry_number, e.legal_entity_id, e.transaction_date, e.total_debit, e.total_credit "
            + "HAVING e.total_debit <> COALESCE(SUM(CASE WHEN l.side = 'DEBIT' THEN l.amount ELSE 0 END), 0) "
            + "OR e.total_credit <> COALESCE(SUM(CASE WHEN l.side = 'CREDIT' THEN l.amount ELSE 0 END), 0) "
            + "OR COALESCE(SUM(CASE WHEN l.side = 'DEBIT' THEN l.amount ELSE 0 END), 0) "
            + "<> COALESCE(SUM(CASE WHEN l.side = 'CREDIT' THEN l.amount ELSE 0 END), 0)")
    List<Map<String, Object>> findUnbalancedEntries(@Param("tenantId") String tenantId);

    /** 指定仕訳が既に取り消されているか確認する。 */
    @Select("SELECT id FROM t_gl_entry WHERE tenant_id = #{tenantId} AND reversed_target_id = #{targetId} LIMIT 1")
    Long findReversalId(@Param("tenantId") String tenantId, @Param("targetId") Long targetId);

    /** 指定仕訳を元にした訂正仕訳ID一覧。 */
    @Select("SELECT id FROM t_gl_entry WHERE tenant_id = #{tenantId} AND original_entry_id = #{originalId} "
            + "AND entry_type = 'CORRECTION' ORDER BY id ASC")
    List<Long> findCorrectionIds(@Param("tenantId") String tenantId, @Param("originalId") Long originalId);

    /** 確定直前の明細 DB 合計確認（貸借一致の三重防御・第2層）。 */
    @Select("SELECT COALESCE(SUM(CASE WHEN side = 'DEBIT' THEN amount ELSE 0 END), 0) "
            + "FROM t_gl_line WHERE entry_id = #{entryId}")
    BigDecimal sumDebitByEntry(@Param("entryId") Long entryId);

    @Select("SELECT COALESCE(SUM(CASE WHEN side = 'CREDIT' THEN amount ELSE 0 END), 0) "
            + "FROM t_gl_line WHERE entry_id = #{entryId}")
    BigDecimal sumCreditByEntry(@Param("entryId") Long entryId);
}
