package com.ses.mapper.gl;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 帳簿（仕訳帳・総勘定元帳・補助簿・試算表・照合点検）の動的集計 mapper。
 * 複製テーブルを持たず、常に確定仕訳（t_gl_entry / t_gl_line）から単一SQLで集計する。
 */
@Mapper
public interface GlBookMapper {

    /**
     * 試算表用: 科目ごとの期首/開始残高（dateFrom未満）および期間内借方・貸方合計を単一SQLで集計する。
     * 通常試算表では当期内の CARRY_FORWARD（損益振替仕訳）を除外し、照合点検では含めて集計する。
     */
    default List<Map<String, Object>> aggregateTrialBalance(String tenantId,
                                                            Long legalEntityId,
                                                            LocalDate dateFrom,
                                                            LocalDate dateTo,
                                                            boolean includeClosingAdj) {
        return aggregateTrialBalanceWithCarryForward(tenantId, legalEntityId, dateFrom, dateTo, includeClosingAdj, false);
    }

    @Select("<script>"
            + "SELECT l.account_id AS accountId, "
            + "COALESCE(SUM(CASE WHEN e.transaction_date &lt; #{dateFrom} AND l.side = 'DEBIT' THEN l.amount ELSE 0 END), 0) AS priorDebit, "
            + "COALESCE(SUM(CASE WHEN e.transaction_date &lt; #{dateFrom} AND l.side = 'CREDIT' THEN l.amount ELSE 0 END), 0) AS priorCredit, "
            + "COALESCE(SUM(CASE WHEN e.transaction_date &gt;= #{dateFrom} AND l.side = 'DEBIT' THEN l.amount ELSE 0 END), 0) AS periodDebit, "
            + "COALESCE(SUM(CASE WHEN e.transaction_date &gt;= #{dateFrom} AND l.side = 'CREDIT' THEN l.amount ELSE 0 END), 0) AS periodCredit "
            + "FROM t_gl_entry e "
            + "INNER JOIN t_gl_line l ON l.entry_id = e.id "
            + "WHERE e.tenant_id = #{tenantId} "
            + "AND e.legal_entity_id = #{legalEntityId} "
            + "AND e.transaction_date &lt;= #{dateTo} "
            + "<if test='!includeClosingAdj'>"
            + "AND NOT (e.transaction_date &gt;= #{dateFrom} AND ("
            + "  e.entry_type = 'CLOSING_ADJ' "
            + "  OR (e.entry_type = 'REVERSAL' AND EXISTS (SELECT 1 FROM t_gl_entry oe "
            + "    WHERE oe.id = e.original_entry_id AND oe.entry_type = 'CLOSING_ADJ' "
            + "    AND oe.transaction_date &gt;= #{dateFrom} AND oe.transaction_date &lt;= #{dateTo}))"
            + ")) "
            + "</if>"
            + "<if test='!includeCarryForward'>"
            + "AND NOT (e.transaction_date &gt;= #{dateFrom} AND ("
            + "  e.entry_type = 'CARRY_FORWARD' "
            + "  OR (e.entry_type = 'REVERSAL' AND EXISTS (SELECT 1 FROM t_gl_entry oe2 "
            + "    WHERE oe2.id = e.original_entry_id AND oe2.entry_type = 'CARRY_FORWARD' "
            + "    AND oe2.transaction_date &gt;= #{dateFrom} AND oe2.transaction_date &lt;= #{dateTo}))"
            + ")) "
            + "</if>"
            + "GROUP BY l.account_id"
            + "</script>")
    List<Map<String, Object>> aggregateTrialBalanceWithCarryForward(@Param("tenantId") String tenantId,
                                                                    @Param("legalEntityId") Long legalEntityId,
                                                                    @Param("dateFrom") LocalDate dateFrom,
                                                                    @Param("dateTo") LocalDate dateTo,
                                                                    @Param("includeClosingAdj") boolean includeClosingAdj,
                                                                    @Param("includeCarryForward") boolean includeCarryForward);

    /**
     * 消費税集計表用（#1576）: 期間内の確定仕訳明細（CARRY_FORWARD 除く）を税区分・税率・控除割合・帳簿特例別に集計する。
     */
    @Select("SELECT "
            + "COALESCE(l.tax_code, '') AS taxCode, "
            + "COALESCE(l.tax_code_name, '') AS taxCodeName, "
            + "l.tax_rate AS taxRate, "
            + "l.deductible_ratio AS deductibleRatio, "
            + "l.account_category AS accountCategory, "
            + "l.account_code AS accountCode, "
            + "l.side AS side, "
            + "e.source_type AS sourceType, "
            + "e.source_id AS sourceId, "
            + "l.amount AS amount, "
            + "l.tax_amount AS taxAmount "
            + "FROM t_gl_entry e "
            + "INNER JOIN t_gl_line l ON l.entry_id = e.id "
            + "WHERE e.tenant_id = #{tenantId} "
            + "AND e.legal_entity_id = #{legalEntityId} "
            + "AND e.transaction_date >= #{dateFrom} "
            + "AND e.transaction_date <= #{dateTo} "
            + "AND e.entry_type <> 'CARRY_FORWARD' "
            + "AND NOT (e.entry_type = 'REVERSAL' AND EXISTS (SELECT 1 FROM t_gl_entry oe "
            + "  WHERE oe.id = e.original_entry_id AND oe.entry_type = 'CARRY_FORWARD')) "
            + "AND l.tax_code IS NOT NULL AND l.tax_code <> '' "
            + "ORDER BY l.tax_code ASC, e.transaction_date ASC, e.id ASC, l.line_no ASC")
    List<Map<String, Object>> selectTaxLinesForPeriod(@Param("tenantId") String tenantId,
                                                      @Param("legalEntityId") Long legalEntityId,
                                                      @Param("dateFrom") LocalDate dateFrom,
                                                      @Param("dateTo") LocalDate dateTo);

    /** 指定期間の未取消 CARRY_FORWARD 仕訳件数を返す。 */
    @Select("SELECT COUNT(*) FROM t_gl_entry e "
            + "WHERE e.tenant_id = #{tenantId} AND e.legal_entity_id = #{legalEntityId} "
            + "AND e.entry_type = 'CARRY_FORWARD' "
            + "AND e.transaction_date >= #{dateFrom} AND e.transaction_date <= #{dateTo} "
            + "AND NOT EXISTS (SELECT 1 FROM t_gl_entry r WHERE r.reversed_target_id = e.id)")
    long countActiveCarryForwardEntries(@Param("tenantId") String tenantId,
                                        @Param("legalEntityId") Long legalEntityId,
                                        @Param("dateFrom") LocalDate dateFrom,
                                        @Param("dateTo") LocalDate dateTo);

    /** 指定期間の未取消 CARRY_FORWARD 仕訳ID一覧を返す（再開時の二重防御用）。 */
    @Select("SELECT e.id FROM t_gl_entry e "
            + "WHERE e.tenant_id = #{tenantId} AND e.legal_entity_id = #{legalEntityId} "
            + "AND e.entry_type = 'CARRY_FORWARD' "
            + "AND e.transaction_date >= #{dateFrom} AND e.transaction_date <= #{dateTo} "
            + "AND NOT EXISTS (SELECT 1 FROM t_gl_entry r WHERE r.reversed_target_id = e.id) "
            + "ORDER BY e.id ASC")
    List<Long> selectActiveCarryForwardEntryIds(@Param("tenantId") String tenantId,
                                                @Param("legalEntityId") Long legalEntityId,
                                                @Param("dateFrom") LocalDate dateFrom,
                                                @Param("dateTo") LocalDate dateTo);

    /** 指定日より前の収益・費用科目ごとの借方・貸方累計を返す（期首仮繰越の期中試算表用）。 */
    @Select("SELECT l.account_id AS accountId, "
            + "COALESCE(SUM(CASE WHEN l.side = 'DEBIT' THEN l.amount ELSE 0 END), 0) AS priorDebit, "
            + "COALESCE(SUM(CASE WHEN l.side = 'CREDIT' THEN l.amount ELSE 0 END), 0) AS priorCredit "
            + "FROM t_gl_entry e "
            + "INNER JOIN t_gl_line l ON l.entry_id = e.id "
            + "WHERE e.tenant_id = #{tenantId} AND e.legal_entity_id = #{legalEntityId} "
            + "AND e.transaction_date < #{beforeDate} "
            + "AND l.account_category IN ('REVENUE', 'EXPENSE') "
            + "GROUP BY l.account_id")
    List<Map<String, Object>> aggregatePlBeforeDate(@Param("tenantId") String tenantId,
                                                    @Param("legalEntityId") Long legalEntityId,
                                                    @Param("beforeDate") LocalDate beforeDate);

    /**
     * 指定 source_type の仕訳と、その取消の、科目ごとの増減（貸方 − 借方）。株主資本等変動計算書の配当の行に使う（#1611）。
     */
    @Select("SELECT l.account_id AS accountId, "
            + "COALESCE(SUM(CASE WHEN l.side = 'CREDIT' THEN l.amount ELSE -l.amount END), 0) AS netCredit "
            + "FROM t_gl_entry e INNER JOIN t_gl_line l ON l.entry_id = e.id "
            + "LEFT JOIN t_gl_entry o ON o.id = e.reversed_target_id "
            + "WHERE e.tenant_id = #{tenantId} AND e.legal_entity_id = #{legalEntityId} "
            + "AND e.transaction_date >= #{dateFrom} AND e.transaction_date <= #{dateTo} "
            + "AND (e.source_type = #{sourceType} OR o.source_type = #{sourceType}) "
            + "GROUP BY l.account_id")
    List<Map<String, Object>> sumNetCreditBySourceType(@Param("tenantId") String tenantId,
                                                       @Param("legalEntityId") Long legalEntityId,
                                                       @Param("sourceType") String sourceType,
                                                       @Param("dateFrom") LocalDate dateFrom,
                                                       @Param("dateTo") LocalDate dateTo);

    /** 指定 source_type・source_id に一致する未削除下書き件数を返す（消費税精算・法人税等の二重作成防止）。 */
    @Select("SELECT COUNT(*) FROM t_gl_draft "
            + "WHERE tenant_id = #{tenantId} AND legal_entity_id = #{legalEntityId} "
            + "AND deleted_flag = 0 AND source_type = #{sourceType} AND source_id = #{sourceId}")
    long countActiveDraftsBySourceType(@Param("tenantId") String tenantId,
                                       @Param("legalEntityId") Long legalEntityId,
                                       @Param("sourceType") String sourceType,
                                       @Param("sourceId") Long sourceId);

    /** 指定 source_type・source_id に一致する未取消の確定仕訳件数を返す（消費税精算・法人税等の二重作成防止）。 */
    @Select("SELECT COUNT(*) FROM t_gl_entry e "
            + "WHERE e.tenant_id = #{tenantId} AND e.legal_entity_id = #{legalEntityId} "
            + "AND e.source_type = #{sourceType} AND e.source_id = #{sourceId} "
            + "AND NOT EXISTS (SELECT 1 FROM t_gl_entry r WHERE r.reversed_target_id = e.id)")
    long countActiveEntriesBySourceType(@Param("tenantId") String tenantId,
                                        @Param("legalEntityId") Long legalEntityId,
                                        @Param("sourceType") String sourceType,
                                        @Param("sourceId") Long sourceId);

    /**
     * 総勘定元帳用: 指定科目の開始前累計（借方合計・貸方合計）。
     */
    @Select("<script>"
            + "SELECT "
            + "COALESCE(SUM(CASE WHEN l.side = 'DEBIT' THEN l.amount ELSE 0 END), 0) AS priorDebit, "
            + "COALESCE(SUM(CASE WHEN l.side = 'CREDIT' THEN l.amount ELSE 0 END), 0) AS priorCredit "
            + "FROM t_gl_entry e "
            + "INNER JOIN t_gl_line l ON l.entry_id = e.id "
            + "WHERE e.tenant_id = #{tenantId} "
            + "AND e.legal_entity_id = #{legalEntityId} "
            + "AND l.account_id = #{accountId} "
            + "AND e.transaction_date &lt; #{dateFrom} "
            + "</script>")
    Map<String, Object> aggregatePriorBalance(@Param("tenantId") String tenantId,
                                              @Param("legalEntityId") Long legalEntityId,
                                              @Param("accountId") Long accountId,
                                              @Param("dateFrom") LocalDate dateFrom,
                                              @Param("includeClosingAdj") boolean includeClosingAdj);

    /**
     * 指定科目の期間内全明細（相手科目解決のため entry_id 単位でまとめて取得する）。
     */
    @Select("<script>"
            + "SELECT e.id AS entryId, e.entry_number AS entryNumber, e.transaction_date AS transactionDate, "
            + "e.entered_at AS enteredAt, e.entry_type AS entryType, e.summary AS summary, "
            + "e.source_type AS sourceType, e.source_id AS sourceId, e.late_entry_flag AS lateEntryFlag, "
            + "e.prior_month_flag AS priorMonthFlag, e.original_entry_id AS originalEntryId, "
            + "l.id AS lineId, l.line_no AS lineNo, l.side AS side, l.account_id AS accountId, "
            + "l.account_code AS accountCode, l.account_name AS accountName, "
            + "l.subledger_type AS subledgerType, l.subledger_id AS subledgerId, l.subledger_name AS subledgerName, "
            + "l.amount AS amount, l.tax_code AS taxCode, l.tax_code_name AS taxCodeName, "
            + "l.tax_rate AS taxRate, l.deductible_ratio AS deductibleRatio, l.tax_amount AS taxAmount, "
            + "l.counterparty_reg_no AS counterpartyRegNo, l.description AS description, "
            + "l.quantity AS quantity, l.unit_price AS unitPrice "
            + "FROM t_gl_entry e "
            + "INNER JOIN t_gl_line l ON l.entry_id = e.id "
            + "WHERE e.tenant_id = #{tenantId} "
            + "AND e.legal_entity_id = #{legalEntityId} "
            + "AND e.transaction_date &gt;= #{dateFrom} "
            + "AND e.transaction_date &lt;= #{dateTo} "
            + "<if test='!includeClosingAdj'>"
            + "AND NOT ("
            + "  e.entry_type = 'CLOSING_ADJ' "
            + "  OR (e.entry_type = 'REVERSAL' AND EXISTS (SELECT 1 FROM t_gl_entry oe "
            + "    WHERE oe.id = e.original_entry_id AND oe.entry_type = 'CLOSING_ADJ' "
            + "    AND oe.transaction_date &gt;= #{dateFrom} AND oe.transaction_date &lt;= #{dateTo}))"
            + ") "
            + "</if>"
            + "AND EXISTS (SELECT 1 FROM t_gl_line target WHERE target.entry_id = e.id AND target.account_id = #{accountId}) "
            + "ORDER BY e.transaction_date ASC, e.entry_number ASC, l.line_no ASC"
            + "</script>")
    List<Map<String, Object>> selectLedgerLinesForAccount(@Param("tenantId") String tenantId,
                                                          @Param("legalEntityId") Long legalEntityId,
                                                          @Param("accountId") Long accountId,
                                                          @Param("dateFrom") LocalDate dateFrom,
                                                          @Param("dateTo") LocalDate dateTo,
                                                          @Param("includeClosingAdj") boolean includeClosingAdj);

    /**
     * 補助簿用: 対象科目の補助対象別明細（開始前残高計算用に dateTo までの明細を取得）。
     */
    @Select("<script>"
            + "SELECT e.id AS entryId, e.entry_number AS entryNumber, e.transaction_date AS transactionDate, "
            + "e.entry_type AS entryType, e.summary AS summary, e.source_type AS sourceType, e.source_id AS sourceId, "
            + "l.account_id AS accountId, l.account_code AS accountCode, l.account_name AS accountName, "
            + "l.normal_balance AS normalBalance, l.side AS side, "
            + "l.subledger_type AS subledgerType, l.subledger_id AS subledgerId, "
            + "COALESCE(l.subledger_name, '') AS subledgerName, "
            + "l.amount AS amount, l.description AS description, l.quantity AS quantity, l.unit_price AS unitPrice, "
            + "l.tax_code AS taxCode, l.tax_amount AS taxAmount, l.counterparty_reg_no AS counterpartyRegNo "
            + "FROM t_gl_entry e "
            + "INNER JOIN t_gl_line l ON l.entry_id = e.id "
            + "WHERE e.tenant_id = #{tenantId} "
            + "AND e.legal_entity_id = #{legalEntityId} "
            + "AND e.transaction_date &lt;= #{dateTo} "
            + "AND l.account_code IN "
            + "<foreach collection='accountCodes' item='c' open='(' separator=',' close=')'>#{c}</foreach> "
            + "<if test='partnerName != null and partnerName != \"\"'>AND l.subledger_name LIKE CONCAT('%', #{partnerName}, '%') </if>"
            + "ORDER BY l.account_code ASC, l.subledger_name ASC, e.transaction_date ASC, e.entry_number ASC, l.line_no ASC"
            + "</script>")
    List<Map<String, Object>> selectSubledgerLines(@Param("tenantId") String tenantId,
                                                   @Param("legalEntityId") Long legalEntityId,
                                                   @Param("accountCodes") List<String> accountCodes,
                                                   @Param("dateTo") LocalDate dateTo,
                                                   @Param("partnerName") String partnerName);

    /** 照合点検: 期間内の仕訳見出し借方合計・貸方合計。 */
    @Select("SELECT COALESCE(SUM(total_debit), 0) AS totalDebit, COALESCE(SUM(total_credit), 0) AS totalCredit, "
            + "COUNT(*) AS entryCount "
            + "FROM t_gl_entry WHERE tenant_id = #{tenantId} AND legal_entity_id = #{legalEntityId} "
            + "AND transaction_date <= #{dateTo}")
    Map<String, Object> sumJournalTotals(@Param("tenantId") String tenantId,
                                         @Param("legalEntityId") Long legalEntityId,
                                         @Param("dateTo") LocalDate dateTo);

    /** 照合点検: 特定科目コードの残高（借方 - 貸方）。 */
    @Select("SELECT COALESCE(SUM(CASE WHEN l.side = 'DEBIT' THEN l.amount ELSE -l.amount END), 0) "
            + "FROM t_gl_entry e INNER JOIN t_gl_line l ON l.entry_id = e.id "
            + "WHERE e.tenant_id = #{tenantId} AND e.legal_entity_id = #{legalEntityId} "
            + "AND l.account_code = #{accountCode} AND e.transaction_date <= #{dateTo}")
    BigDecimal sumNetDebitByAccountCode(@Param("tenantId") String tenantId,
                                        @Param("legalEntityId") Long legalEntityId,
                                        @Param("accountCode") String accountCode,
                                        @Param("dateTo") LocalDate dateTo);

    /** 消費税集計照合用: 指定期間内の特定科目コード発生額（借方 - 貸方、繰越振替・消費税精算仕訳およびその取消を除く）。 */
    @Select("SELECT COALESCE(SUM(CASE WHEN l.side = 'DEBIT' THEN l.amount ELSE -l.amount END), 0) "
            + "FROM t_gl_entry e INNER JOIN t_gl_line l ON l.entry_id = e.id "
            + "WHERE e.tenant_id = #{tenantId} AND e.legal_entity_id = #{legalEntityId} "
            + "AND l.account_code = #{accountCode} "
            + "AND e.transaction_date >= #{dateFrom} AND e.transaction_date <= #{dateTo} "
            + "AND e.entry_type <> 'CARRY_FORWARD' "
            + "AND COALESCE(e.source_type, '') <> 'YEAR_END_TAX_SETTLEMENT' "
            + "AND NOT (e.entry_type = 'REVERSAL' AND EXISTS (SELECT 1 FROM t_gl_entry oe "
            + "  WHERE oe.id = e.original_entry_id "
            + "    AND (oe.entry_type = 'CARRY_FORWARD' OR COALESCE(oe.source_type, '') = 'YEAR_END_TAX_SETTLEMENT')))")
    BigDecimal sumPeriodNetDebitByAccountCodeExclClosing(@Param("tenantId") String tenantId,
                                                         @Param("legalEntityId") Long legalEntityId,
                                                         @Param("accountCode") String accountCode,
                                                         @Param("dateFrom") LocalDate dateFrom,
                                                         @Param("dateTo") LocalDate dateTo);

    /** 照合点検: 業務画面の請求書別売掛残高（送付済以上、および月末までの入金・会計売掛残高を持つ未送付再請求書を含む）。 */
    @Select("<script>"
            + "SELECT i.id AS invoiceId, i.invoice_no AS invoiceNo, c.company_name AS customerName, "
            + "i.status AS status, i.issued_date AS issuedDate, i.billing_month AS billingMonth, "
            + "i.total + COALESCE((SELECT SUM(ret.total) FROM t_invoice ret "
            + "          WHERE ret.original_invoice_id = i.id AND ret.invoice_type = 'RETURN' "
            + "            AND ret.deleted_flag = 0 AND ret.issued_date &lt;= #{dateTo}), 0) AS invoiceTotal, "
            + "COALESCE((SELECT SUM(p.amount + p.fee) FROM t_invoice_payment p "
            + "          WHERE p.invoice_id = i.id AND p.cancelled_flag = 0 AND p.paid_date &lt;= #{dateTo}), 0) AS paidTotal, "
            + "<choose>"
            + "  <when test='autoStartDate != null'>"
            + "    COALESCE((SELECT SUM(p2.amount + p2.fee) FROM t_invoice_payment p2 "
            + "              WHERE p2.invoice_id = i.id AND p2.cancelled_flag = 0 "
            + "                AND p2.paid_date &lt;= #{dateTo} AND p2.paid_date &lt; #{autoStartDate} "
            // #1585: 開始日を後ろへ変えても、有効な仕訳のある入金は「開始日より前で仕訳なし」に数えない
            + "                AND NOT EXISTS (SELECT 1 FROM t_gl_entry pe "
            + "                    WHERE pe.tenant_id = #{tenantId} AND pe.legal_entity_id = #{legalEntityId} "
            + "                      AND pe.source_type = 'INVOICE_PAYMENT' AND pe.source_event = CONCAT('PAYMENT:', p2.id) "
            + "                      AND pe.entry_type &lt;&gt; 'REVERSAL' "
            + "                      AND NOT EXISTS (SELECT 1 FROM t_gl_entry prev WHERE prev.reversed_target_id = pe.id))), 0) AS paidBeforeStart, "
            + "  </when>"
            + "  <otherwise>0 AS paidBeforeStart, </otherwise>"
            + "</choose>"
            + "COALESCE((SELECT SUM(CASE WHEN l.side = 'DEBIT' THEN l.amount ELSE -l.amount END) "
            + "          FROM t_gl_entry e INNER JOIN t_gl_line l ON l.entry_id = e.id "
            + "          WHERE e.tenant_id = #{tenantId} AND e.legal_entity_id = #{legalEntityId} "
            + "            AND e.source_type IN ('INVOICE', 'INVOICE_PAYMENT', 'INVOICE_RETURN') "
            + "            AND e.source_id = i.id AND l.account_code = '1130' "
            + "            AND e.transaction_date &lt;= #{dateTo}), 0) AS glArBalance, "
            + "(SELECT MAX(e.transaction_date) FROM t_gl_entry e "
            + "  WHERE e.tenant_id = #{tenantId} AND e.legal_entity_id = #{legalEntityId} "
            + "    AND e.source_type = 'INVOICE' AND e.source_id = i.id AND e.source_event = 'INVOICE_SENT' "
            + "    AND e.entry_type &lt;&gt; 'REVERSAL' "
            + "    AND NOT EXISTS (SELECT 1 FROM t_gl_entry rev WHERE rev.reversed_target_id = e.id)) AS postedInvoiceDate "
            + "FROM t_invoice i "
            + "INNER JOIN m_customer c ON c.id = i.customer_id "
            + "WHERE c.tenant_id = #{tenantId} "
            + "AND i.legal_entity_id = #{legalEntityId} "
            + "AND i.deleted_flag = 0 "
            + "AND i.invoice_type = 'NORMAL' "
            + "AND (i.status IN ('送付済', '一部入金', '入金済', '一部返還', '返還済') "
            + "  OR (i.status = '未送付' AND ("
            + "    EXISTS (SELECT 1 FROM t_invoice_payment px WHERE px.invoice_id = i.id AND px.cancelled_flag = 0 AND px.paid_date &lt;= #{dateTo}) "
            + "    OR EXISTS (SELECT 1 FROM t_gl_entry ex INNER JOIN t_gl_line lx ON lx.entry_id = ex.id "
            + "      WHERE ex.tenant_id = #{tenantId} AND ex.legal_entity_id = #{legalEntityId} "
            + "        AND ex.source_type IN ('INVOICE', 'INVOICE_PAYMENT', 'INVOICE_RETURN', 'INVOICE_PAYMENT_TRANSFER') "
            + "        AND ex.source_id = i.id AND lx.account_code = '1130' AND ex.transaction_date &lt;= #{dateTo})"
            + "  ))) "
            + "ORDER BY i.id ASC"
            + "</script>")
    List<Map<String, Object>> selectBusinessArByInvoice(@Param("tenantId") String tenantId,
                                                        @Param("legalEntityId") Long legalEntityId,
                                                        @Param("dateTo") LocalDate dateTo,
                                                        @Param("autoStartDate") LocalDate autoStartDate);

    /** 照合点検: 入金振替仕訳の売掛金明細（旧請求書・新請求書それぞれの残高調整をJava側で算出する、高2）。 */
    @Select("SELECT e.source_id AS newInvoiceId, "
            + "COALESCE(orig.source_event, e.source_event) AS origSourceEvent, "
            + "e.entry_type AS entryType, l.side AS side, l.amount AS amount "
            + "FROM t_gl_entry e "
            + "INNER JOIN t_gl_line l ON l.entry_id = e.id "
            + "LEFT JOIN t_gl_entry orig ON orig.id = e.original_entry_id "
            + "WHERE e.tenant_id = #{tenantId} AND e.legal_entity_id = #{legalEntityId} "
            + "AND e.source_type = 'INVOICE_PAYMENT_TRANSFER' AND l.account_code = '1130' "
            + "AND e.transaction_date <= #{dateTo}")
    List<Map<String, Object>> selectPaymentTransferArLines(@Param("tenantId") String tenantId,
                                                           @Param("legalEntityId") Long legalEntityId,
                                                           @Param("dateTo") LocalDate dateTo);

    /** 自動仕訳で作成された請求系仕訳が存在するか（段1の未稼働判定用）。 */
    @Select("SELECT COUNT(*) FROM t_gl_entry WHERE tenant_id = #{tenantId} AND legal_entity_id = #{legalEntityId} "
            + "AND source_type IN ('INVOICE', 'INVOICE_PAYMENT', 'INVOICE_RETURN')")
    long countAutoInvoiceEntries(@Param("tenantId") String tenantId, @Param("legalEntityId") Long legalEntityId);

    /** 指定仕訳ID一覧に対する全明細を一括取得（仕訳帳・CSV出力のN+1防止）。 */
    @Select("<script>"
            + "SELECT * FROM t_gl_line WHERE tenant_id = #{tenantId} AND entry_id IN "
            + "<foreach collection='entryIds' item='id' open='(' separator=',' close=')'>#{id}</foreach> "
            + "ORDER BY entry_id ASC, line_no ASC"
            + "</script>")
    List<com.ses.entity.gl.GlLine> selectLinesByEntryIds(@Param("tenantId") String tenantId,
                                                         @Param("entryIds") List<Long> entryIds);
}
