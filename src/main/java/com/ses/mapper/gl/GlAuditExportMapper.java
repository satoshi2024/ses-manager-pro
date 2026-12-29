package com.ses.mapper.gl;

import com.ses.common.mybatis.AppendOnlyMapper;
import com.ses.entity.gl.GlAuditExport;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.SelectProvider;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** 調査用ZIPの出力記録（追記専用）と、ZIPへ書く業務データの読取。 */
@Mapper
public interface GlAuditExportMapper extends AppendOnlyMapper<GlAuditExport> {

    @Override
    default String appendOnlyTable() {
        return "t_gl_audit_export";
    }

    /** 1つの出力対象を、IDの昇順で {@code limit} 行ずつ読む。 */
    @SelectProvider(type = GlAuditExportSql.class, method = "page")
    List<Map<String, Object>> selectDatasetPage(@Param("dataset") GlAuditExportDataset dataset,
                                                @Param("tenantId") String tenantId,
                                                @Param("legalEntityId") Long legalEntityId,
                                                @Param("dateFrom") LocalDate dateFrom,
                                                @Param("dateTo") LocalDate dateTo,
                                                @Param("afterId") long afterId,
                                                @Param("limit") int limit);

    /**
     * 試算表が集計に入れない損益振替（CARRY_FORWARD）と、その取消の合計。除外の条件は
     * {@link GlBookMapper#aggregateTrialBalanceWithCarryForward} と同じ。
     */
    @Select("SELECT COALESCE(SUM(e.total_debit), 0) AS totalDebit, COALESCE(SUM(e.total_credit), 0) AS totalCredit "
            + "FROM t_gl_entry e WHERE e.tenant_id = #{tenantId} AND e.legal_entity_id = #{legalEntityId} "
            + "AND e.transaction_date >= #{dateFrom} AND e.transaction_date <= #{dateTo} "
            + "AND (e.entry_type = 'CARRY_FORWARD' OR (e.entry_type = 'REVERSAL' AND EXISTS ("
            + "SELECT 1 FROM t_gl_entry oe WHERE oe.id = e.original_entry_id AND oe.entry_type = 'CARRY_FORWARD' "
            + "AND oe.transaction_date >= #{dateFrom} AND oe.transaction_date <= #{dateTo})))")
    Map<String, Object> sumCarryForward(@Param("tenantId") String tenantId,
                                        @Param("legalEntityId") Long legalEntityId,
                                        @Param("dateFrom") LocalDate dateFrom,
                                        @Param("dateTo") LocalDate dateTo);
}
