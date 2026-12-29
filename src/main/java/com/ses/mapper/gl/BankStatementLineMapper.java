package com.ses.mapper.gl;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.BpPayment;
import com.ses.entity.ExpenseRequest;
import com.ses.entity.gl.BankStatementLine;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** 銀行明細行の mapper（#1573）。候補検索は tenant・法人で必ず絞る。 */
@Mapper
public interface BankStatementLineMapper extends BaseMapper<BankStatementLine> {

    /** 明細行をロックして取得する（対応づけの競合防止）。 */
    @Select("SELECT * FROM t_bank_statement_line WHERE id = #{id} FOR UPDATE")
    BankStatementLine selectByIdForUpdate(@Param("id") Long id);

    /**
     * 出金候補のBP支払（未払・支払済で、まだ明細へ対応づけていないもの）。
     * BP支払は tenant 列を持たないため、実績→契約の所有権で絞る。
     */
    @Select("""
            SELECT b.* FROM t_bp_payment b
            INNER JOIN t_work_record w ON b.work_record_id = w.id
            INNER JOIN t_contract c ON w.contract_id = c.id
                AND c.tenant_id = #{tenantId} AND c.deleted_flag = 0
                AND c.legal_entity_id = #{legalEntityId}
            WHERE b.deleted_flag = 0
              AND b.status IN ('未払', '支払済')
              AND NOT EXISTS (SELECT 1 FROM t_bank_statement_line_link l
                              WHERE l.tenant_id = #{tenantId} AND l.link_type = 'BP_PAYMENT'
                                AND l.target_id = b.id)
            ORDER BY b.id DESC
            LIMIT #{limit}
            """)
    List<BpPayment> selectBpCandidates(@Param("tenantId") String tenantId,
                                       @Param("legalEntityId") Long legalEntityId,
                                       @Param("limit") int limit);

    /** BP支払1件を tenant・法人で絞って取得する（対応づけ前の検証用）。 */
    @Select("""
            SELECT b.* FROM t_bp_payment b
            INNER JOIN t_work_record w ON b.work_record_id = w.id
            INNER JOIN t_contract c ON w.contract_id = c.id
                AND c.tenant_id = #{tenantId} AND c.deleted_flag = 0
                AND c.legal_entity_id = #{legalEntityId}
            WHERE b.id = #{id} AND b.deleted_flag = 0
            """)
    BpPayment selectBpForTenantEntity(@Param("id") Long id,
                                      @Param("tenantId") String tenantId,
                                      @Param("legalEntityId") Long legalEntityId);

    /**
     * 出金候補の経費（会計連携済・支払済で、まだ明細へ対応づけていないもの）。
     * 法人は要員の所属法人で絞る。
     */
    @Select("""
            SELECT er.* FROM t_expense_request er
            INNER JOIN t_engineer e ON er.engineer_id = e.id
                AND e.tenant_id = #{tenantId} AND e.deleted_flag = 0
                AND e.legal_entity_id = #{legalEntityId}
            WHERE er.deleted_flag = 0
              AND er.status IN ('会計連携済', '支払済')
              AND NOT EXISTS (SELECT 1 FROM t_bank_statement_line_link l
                              WHERE l.tenant_id = #{tenantId} AND l.link_type = 'EXPENSE_REQUEST'
                                AND l.target_id = er.id)
            ORDER BY er.id DESC
            LIMIT #{limit}
            """)
    List<ExpenseRequest> selectExpenseCandidates(@Param("tenantId") String tenantId,
                                                 @Param("legalEntityId") Long legalEntityId,
                                                 @Param("limit") int limit);

    /** 経費1件を tenant・法人で絞って取得する（対応づけ前の検証用）。 */
    @Select("""
            SELECT er.* FROM t_expense_request er
            INNER JOIN t_engineer e ON er.engineer_id = e.id
                AND e.tenant_id = #{tenantId} AND e.deleted_flag = 0
                AND e.legal_entity_id = #{legalEntityId}
            WHERE er.id = #{id} AND er.deleted_flag = 0
            """)
    ExpenseRequest selectExpenseForTenantEntity(@Param("id") Long id,
                                                @Param("tenantId") String tenantId,
                                                @Param("legalEntityId") Long legalEntityId);

    /** 会計の預金残高（借方−貸方。口座の補助IDで絞る）。 */
    @Select("""
            SELECT COALESCE(SUM(CASE WHEN l.side = 'DEBIT' THEN l.amount ELSE -l.amount END), 0)
            FROM t_gl_line l
            INNER JOIN t_gl_entry e ON l.entry_id = e.id
            WHERE e.tenant_id = #{tenantId} AND e.legal_entity_id = #{legalEntityId}
              AND l.subledger_type = 'BANK_ACCOUNT' AND l.subledger_id = #{bankAccountId}
              AND e.transaction_date <= #{asOf}
            """)
    BigDecimal selectGlBankBalance(@Param("tenantId") String tenantId,
                                   @Param("legalEntityId") Long legalEntityId,
                                   @Param("bankAccountId") Long bankAccountId,
                                   @Param("asOf") LocalDate asOf);

    /** 会計にだけある預金明細の候補（確定仕訳の預金行。対応づけ済みの除外は service 側）。 */
    @Select("""
            SELECT e.id AS entryId, e.entry_number AS entryNumber, e.transaction_date AS txDate,
                   e.summary AS summary, e.source_type AS sourceType, e.source_id AS sourceId,
                   e.source_event AS sourceEvent, l.side AS side, l.amount AS amount
            FROM t_gl_line l
            INNER JOIN t_gl_entry e ON l.entry_id = e.id
            WHERE e.tenant_id = #{tenantId} AND e.legal_entity_id = #{legalEntityId}
              AND l.subledger_type = 'BANK_ACCOUNT' AND l.subledger_id = #{bankAccountId}
              AND e.transaction_date <= #{asOf}
            ORDER BY e.transaction_date DESC, e.id DESC
            LIMIT #{limit}
            """)
    List<Map<String, Object>> selectGlBankLines(@Param("tenantId") String tenantId,
                                                @Param("legalEntityId") Long legalEntityId,
                                                @Param("bankAccountId") Long bankAccountId,
                                                @Param("asOf") LocalDate asOf,
                                                @Param("limit") int limit);
}
