package com.ses.mapper.gl;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.BpPayment;
import com.ses.entity.ExpenseRequest;
import com.ses.entity.InvoicePayment;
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
     * 同額候補を区別できるよう対象月・要員・案件も返す（#1663）。
     */
    @Select("""
            SELECT b.id AS id, b.amount AS amount, b.tax_amount AS taxAmount,
                   b.tax_inclusive_amount AS taxInclusiveAmount,
                   b.bank_transfer_fee AS bankTransferFee, b.status AS status,
                   b.paid_date AS paidDate, b.layer_order AS layerOrder,
                   b.bp_company_name_snapshot AS bpCompanyNameSnapshot,
                   b.payee_company_name AS payeeCompanyName,
                   w.work_month AS workMonth, e.full_name AS engineerName,
                   p.project_name AS projectName
            FROM t_bp_payment b
            INNER JOIN t_work_record w ON b.work_record_id = w.id
            INNER JOIN t_contract c ON w.contract_id = c.id
                AND c.tenant_id = #{tenantId} AND c.deleted_flag = 0
                AND c.legal_entity_id = #{legalEntityId}
            LEFT JOIN t_engineer e ON c.engineer_id = e.id
                AND e.tenant_id = #{tenantId} AND e.deleted_flag = 0
            LEFT JOIN t_project p ON c.project_id = p.id AND p.deleted_flag = 0
            WHERE b.deleted_flag = 0
              AND b.status IN ('未払', '支払済')
              AND NOT EXISTS (SELECT 1 FROM t_bank_statement_line_link l
                              WHERE l.tenant_id = #{tenantId} AND l.link_type = 'BP_PAYMENT'
                                AND l.target_id = b.id)
            ORDER BY b.id DESC
            LIMIT #{limit}
            """)
    List<Map<String, Object>> selectBpCandidates(@Param("tenantId") String tenantId,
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
            SELECT er.id AS id, er.expense_no AS expenseNo, er.expense_date AS expenseDate,
                   er.category AS category, er.amount AS amount,
                   er.counterparty_name AS counterpartyName, er.description AS description,
                   er.status AS status, er.paid_date AS paidDate,
                   e.full_name AS engineerName
            FROM t_expense_request er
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
    List<Map<String, Object>> selectExpenseCandidates(@Param("tenantId") String tenantId,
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

    /** 基準日までの銀行明細の増減（入金−出金）。 */
    @Select("""
            SELECT COALESCE(SUM(CASE WHEN direction = 'DEPOSIT' THEN amount ELSE -amount END), 0)
            FROM t_bank_statement_line
            WHERE tenant_id = #{tenantId} AND bank_account_id = #{bankAccountId} AND tx_date <= #{asOf}
            """)
    BigDecimal selectStatementNetAmount(@Param("tenantId") String tenantId,
                                        @Param("bankAccountId") Long bankAccountId,
                                        @Param("asOf") LocalDate asOf);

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

    /** 会計にだけある預金明細の候補（基準日時点で未取消の確定仕訳の預金行。対応づけ済みの除外は service 側）。 */
    @Select("""
            SELECT e.id AS entryId, e.entry_number AS entryNumber, e.transaction_date AS txDate,
                   e.summary AS summary, e.source_type AS sourceType, e.source_id AS sourceId,
                   e.source_event AS sourceEvent, l.side AS side, l.amount AS amount
            FROM t_gl_line l
            INNER JOIN t_gl_entry e ON l.entry_id = e.id
            WHERE e.tenant_id = #{tenantId} AND e.legal_entity_id = #{legalEntityId}
              AND l.subledger_type = 'BANK_ACCOUNT' AND l.subledger_id = #{bankAccountId}
              AND e.transaction_date <= #{asOf}
              AND e.entry_type <> 'REVERSAL'
              AND NOT EXISTS (SELECT 1 FROM t_gl_entry r
                              WHERE r.tenant_id = e.tenant_id AND r.reversed_target_id = e.id
                                AND r.transaction_date <= #{asOf})
            ORDER BY e.transaction_date DESC, e.id DESC
            LIMIT #{limit}
            """)
    List<Map<String, Object>> selectGlBankLines(@Param("tenantId") String tenantId,
                                                @Param("legalEntityId") Long legalEntityId,
                                                @Param("bankAccountId") Long bankAccountId,
                                                @Param("asOf") LocalDate asOf,
                                                @Param("limit") int limit);

    /** 口座未指定（subledger_id IS NULL）の普通預金確定仕訳明細（基準日時点で未取消のもの）。 */
    @Select("""
            SELECT e.id AS entryId, e.entry_number AS entryNumber, e.transaction_date AS txDate,
                   e.summary AS summary, e.source_type AS sourceType, e.source_id AS sourceId,
                   e.source_event AS sourceEvent, l.side AS side, l.amount AS amount
            FROM t_gl_line l
            INNER JOIN t_gl_entry e ON l.entry_id = e.id
            WHERE e.tenant_id = #{tenantId} AND e.legal_entity_id = #{legalEntityId}
              AND (l.subledger_type = 'BANK_ACCOUNT' OR l.account_code = '1120')
              AND l.subledger_id IS NULL
              AND e.transaction_date <= #{asOf}
              AND e.entry_type <> 'REVERSAL'
              AND NOT EXISTS (SELECT 1 FROM t_gl_entry r
                              WHERE r.tenant_id = e.tenant_id AND r.reversed_target_id = e.id
                                AND r.transaction_date <= #{asOf})
            ORDER BY e.transaction_date DESC, e.id DESC
            LIMIT #{limit}
            """)
    List<Map<String, Object>> selectUnassignedGlBankLines(@Param("tenantId") String tenantId,
                                                          @Param("legalEntityId") Long legalEntityId,
                                                          @Param("asOf") LocalDate asOf,
                                                          @Param("limit") int limit);

    /** 口座未指定の普通預金確定仕訳明細件数。 */
    @Select("""
            SELECT COUNT(*)
            FROM t_gl_line l
            INNER JOIN t_gl_entry e ON l.entry_id = e.id
            WHERE e.tenant_id = #{tenantId} AND e.legal_entity_id = #{legalEntityId}
              AND (l.subledger_type = 'BANK_ACCOUNT' OR l.account_code = '1120')
              AND l.subledger_id IS NULL
              AND e.transaction_date <= #{asOf}
              AND e.entry_type <> 'REVERSAL'
              AND NOT EXISTS (SELECT 1 FROM t_gl_entry r
                              WHERE r.tenant_id = e.tenant_id AND r.reversed_target_id = e.id
                                AND r.transaction_date <= #{asOf})
            """)
    long countUnassignedGlBankLines(@Param("tenantId") String tenantId,
                                    @Param("legalEntityId") Long legalEntityId,
                                    @Param("asOf") LocalDate asOf);

    /** 未対応の既存入金（t_invoice_payment、取消除く）を候補として取得する。 */
    @Select("""
            SELECT ip.id AS paymentId, ip.invoice_id AS invoiceId, ip.paid_date AS paidDate,
                   ip.amount AS amount, ip.fee AS fee, ip.bank_account_id AS bankAccountId,
                   i.invoice_no AS invoiceNo, i.billing_month AS billingMonth, c.company_name AS customerName,
                   c.company_name_kana AS customerNameKana
            FROM t_invoice_payment ip
            INNER JOIN t_invoice i ON i.id = ip.invoice_id AND i.deleted_flag = 0
                AND i.legal_entity_id = #{legalEntityId}
            INNER JOIN m_customer c ON c.id = i.customer_id
                AND c.tenant_id = #{tenantId}
            WHERE ip.cancelled_flag = 0
              AND (ip.bank_account_id IS NULL OR ip.bank_account_id = #{bankAccountId})
              AND NOT EXISTS (SELECT 1 FROM t_bank_statement_line_link l
                              WHERE l.tenant_id = #{tenantId} AND l.link_type = 'INVOICE_PAYMENT'
                                AND l.target_id = ip.id)
            ORDER BY ip.paid_date DESC, ip.id DESC
            LIMIT #{limit}
            """)
    List<Map<String, Object>> selectInvoicePaymentCandidates(@Param("tenantId") String tenantId,
                                                             @Param("legalEntityId") Long legalEntityId,
                                                             @Param("bankAccountId") Long bankAccountId,
                                                             @Param("limit") int limit);

    /** 既存入金1件を tenant・法人で絞って取得する。 */
    @Select("""
            SELECT ip.* FROM t_invoice_payment ip
            INNER JOIN t_invoice i ON i.id = ip.invoice_id AND i.deleted_flag = 0
                AND i.legal_entity_id = #{legalEntityId}
            INNER JOIN m_customer c ON c.id = i.customer_id AND c.tenant_id = #{tenantId}
            WHERE ip.id = #{id} AND ip.cancelled_flag = 0
            """)
    InvoicePayment selectInvoicePaymentForTenantEntity(@Param("id") Long id,
                                                       @Param("tenantId") String tenantId,
                                                       @Param("legalEntityId") Long legalEntityId);

    /** 同じ口座・借貸・金額で未対応の既存確定仕訳候補を取得する。 */
    @Select("""
            SELECT e.id AS entryId, e.entry_number AS entryNumber, e.transaction_date AS txDate,
                   e.summary AS summary, e.source_type AS sourceType, e.source_id AS sourceId,
                   e.source_event AS sourceEvent, l.amount AS amount
            FROM t_gl_entry e
            INNER JOIN t_gl_line l ON l.entry_id = e.id
            WHERE e.tenant_id = #{tenantId} AND e.legal_entity_id = #{legalEntityId}
              AND e.entry_type <> 'REVERSAL'
              AND NOT EXISTS (SELECT 1 FROM t_gl_entry r
                              WHERE r.tenant_id = e.tenant_id AND r.reversed_target_id = e.id)
              AND l.subledger_type = 'BANK_ACCOUNT' AND l.subledger_id = #{bankAccountId}
              AND l.side = #{side} AND l.amount = #{amount}
              AND NOT EXISTS (SELECT 1 FROM t_bank_statement_line bl
                              WHERE bl.tenant_id = e.tenant_id AND bl.gl_entry_id = e.id)
              AND NOT EXISTS (SELECT 1 FROM t_bank_statement_line_link lk
                              WHERE lk.tenant_id = e.tenant_id
                                AND (lk.gl_entry_id = e.id
                                     OR (lk.link_type = 'GL_ENTRY' AND lk.target_id = e.id)))
            ORDER BY e.transaction_date DESC, e.id DESC
            LIMIT #{limit}
            """)
    List<Map<String, Object>> selectExistingGlEntryCandidates(@Param("tenantId") String tenantId,
                                                              @Param("legalEntityId") Long legalEntityId,
                                                              @Param("bankAccountId") Long bankAccountId,
                                                              @Param("side") String side,
                                                              @Param("amount") BigDecimal amount,
                                                              @Param("limit") int limit);

    /** 指定確定仕訳IDが、いずれかの銀行明細またはリンクに既に対応づいているか確認する。 */
    @Select("""
            SELECT COALESCE(SUM(cnt), 0) FROM (
                SELECT COUNT(*) AS cnt FROM t_bank_statement_line
                 WHERE tenant_id = #{tenantId} AND gl_entry_id = #{entryId}
                UNION ALL
                SELECT COUNT(*) AS cnt FROM t_bank_statement_line_link
                 WHERE tenant_id = #{tenantId}
                   AND (gl_entry_id = #{entryId}
                        OR (link_type = 'GL_ENTRY' AND target_id = #{entryId}))
            ) t
            """)
    long countLinksForGlEntry(@Param("tenantId") String tenantId, @Param("entryId") Long entryId);

    /** 指定確定仕訳が口座・借貸・金額と一致する預金明細行を持つか検証する。 */
    @Select("""
            SELECT COUNT(*) FROM t_gl_entry e
            INNER JOIN t_gl_line l ON l.entry_id = e.id
            WHERE e.id = #{entryId} AND e.tenant_id = #{tenantId}
              AND e.legal_entity_id = #{legalEntityId}
              AND e.entry_type <> 'REVERSAL'
              AND NOT EXISTS (SELECT 1 FROM t_gl_entry r
                              WHERE r.tenant_id = e.tenant_id AND r.reversed_target_id = e.id)
              AND l.subledger_type = 'BANK_ACCOUNT' AND l.subledger_id = #{bankAccountId}
              AND l.side = #{side} AND l.amount = #{amount}
            """)
    long countMatchingGlEntryBankLine(@Param("tenantId") String tenantId,
                                      @Param("legalEntityId") Long legalEntityId,
                                      @Param("entryId") Long entryId,
                                      @Param("bankAccountId") Long bankAccountId,
                                      @Param("side") String side,
                                      @Param("amount") BigDecimal amount);
}
