package com.ses.mapper.gl;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.gl.GlEtaxFormRow;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@Mapper
public interface GlEtaxFormRowMapper extends BaseMapper<GlEtaxFormRow> {

    /**
     * 期末までの確定した仕訳を、科目・相手先・摘要ごとに合計する。損益の科目は、呼ぶ側が dateFrom 以後だけを使う。
     * 表の照合順序（utf8mb4_unicode_ci）は「ハナ」と「バナ」を同じとみなすため、名前と摘要はバイト列でも分ける。
     * 期の損益振替（CARRY_FORWARD）とその取消は除く。条件は
     * {@link GlBookMapper#aggregateTrialBalanceWithCarryForward} と同じ。
     */
    @Select("<script>"
            + "SELECT l.account_id AS accountId, l.subledger_type AS subledgerType, l.subledger_id AS subledgerId, "
            + "COALESCE(l.subledger_name, '') AS subledgerName, COALESCE(e.summary, '') AS summary, "
            + "MAX(e.transaction_date) AS lastDate, "
            + "SUM(CASE WHEN l.side = 'DEBIT' THEN l.amount ELSE -l.amount END) AS balance, "
            + "SUM(CASE WHEN e.transaction_date &lt; #{dateFrom} THEN 0 "
            + "WHEN l.side = 'DEBIT' THEN l.amount ELSE -l.amount END) AS movement "
            + "FROM t_gl_entry e INNER JOIN t_gl_line l ON l.entry_id = e.id "
            + "WHERE e.tenant_id = #{tenantId} AND e.legal_entity_id = #{legalEntityId} "
            + "AND e.transaction_date &lt;= #{dateTo} "
            + "AND l.account_id IN "
            + "<foreach collection='accountIds' item='a' open='(' separator=',' close=')'>#{a}</foreach> "
            + "AND NOT (e.transaction_date &gt;= #{dateFrom} AND ("
            + "e.entry_type = 'CARRY_FORWARD' "
            + "OR (e.entry_type = 'REVERSAL' AND EXISTS (SELECT 1 FROM t_gl_entry oe "
            + "WHERE oe.id = e.original_entry_id AND oe.entry_type = 'CARRY_FORWARD' "
            + "AND oe.transaction_date &gt;= #{dateFrom} AND oe.transaction_date &lt;= #{dateTo})))) "
            + "GROUP BY l.account_id, l.subledger_type, l.subledger_id, COALESCE(l.subledger_name, ''), "
            + "COALESCE(e.summary, ''), "
            + "CAST(CONCAT(COALESCE(l.subledger_name, ''), '|') AS BINARY(1024)), "
            + "CAST(CONCAT(COALESCE(e.summary, ''), '|') AS BINARY(2048)) "
            + "ORDER BY lastDate"
            + "</script>")
    List<Map<String, Object>> aggregateByPartner(@Param("tenantId") String tenantId,
                                                 @Param("legalEntityId") Long legalEntityId,
                                                 @Param("accountIds") List<Long> accountIds,
                                                 @Param("dateFrom") LocalDate dateFrom,
                                                 @Param("dateTo") LocalDate dateTo);
}
