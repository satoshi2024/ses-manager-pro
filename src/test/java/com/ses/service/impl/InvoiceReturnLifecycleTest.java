package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.entity.Invoice;
import com.ses.mapper.InvoiceMapper;
import com.ses.service.InvoiceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 返還・取消・再請求の状態遷移と二重請求防止（#824 / PR #832 レビュー対応）。
 * 実DB（H2）で請求生成→送付→返還→再請求→返還取消の可否を通しで検証する。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_CLASS)
@Sql(scripts = "/sql/engineer-schema-h2.sql")
@com.ses.test.EnableDefaultTenantTestContext
class InvoiceReturnLifecycleTest {

    @Autowired InvoiceService invoiceService;
    @Autowired InvoiceMapper invoiceMapper;
    @Autowired JdbcTemplate jdbcTemplate;

    private long customerId;
    private long workRecordId;

    @BeforeEach
    void setUp() {
        String suffix = "-" + System.nanoTime();
        jdbcTemplate.update("INSERT INTO m_customer (tenant_id, company_name, trust_level, deleted_flag)"
                + " VALUES ('default', ?, 'B', 0)", "返還顧客" + suffix);
        customerId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_customer WHERE company_name = ?", Long.class, "返還顧客" + suffix);
        jdbcTemplate.update("INSERT INTO t_engineer (tenant_id, full_name, initial_name, employment_type, status)"
                + " VALUES ('default', ?, 'Y.T', '正社員', 'Bench')", "返還要員" + suffix);
        long engineerId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_engineer WHERE full_name = ?", Long.class, "返還要員" + suffix);
        jdbcTemplate.update("INSERT INTO t_project (project_name, customer_id, status) VALUES (?, ?, '募集中')",
                "返還案件" + suffix, customerId);
        long projectId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_project WHERE project_name = ?", Long.class, "返還案件" + suffix);
        // 現在単価600,000・精算幅140〜180hの検収不要契約。
        jdbcTemplate.update(
                "INSERT INTO t_contract (tenant_id, contract_no, engineer_id, project_id, customer_id, start_date,"
                        + " selling_price, cost_price, settlement_hours_min, settlement_hours_max, status,"
                        + " acceptance_required, acceptance_exemption_reason)"
                        + " VALUES ('default', ?, ?, ?, ?, '2026-01-01', 600000, 300000, 140, 180, '稼動中',"
                        + " 0, '検収不要特約')",
                "RET-C" + suffix, engineerId, projectId, customerId);
        long contractId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_contract WHERE contract_no = ?", Long.class, "RET-C" + suffix);
        // 実績保存時の適用単価550,000・実績190h（超過10h）・billingAmount 583,333。
        // 現在単価600,000で引き直すと明細合計がずれるケース（レビュー指摘の再現条件）。
        jdbcTemplate.update(
                "INSERT INTO t_work_record (contract_id, work_month, actual_hours, billing_amount,"
                        + " applied_selling_price, over_hours, over_unit_price, status)"
                        + " VALUES (?, '2026-07', 190.00, 583333, 550000, 10.00, 3055.56, '確定')",
                contractId);
        workRecordId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_work_record WHERE contract_id = ? AND work_month = '2026-07'",
                Long.class, contractId);
    }

    private String statusOf(long invoiceId) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM t_invoice WHERE id = ?", String.class, invoiceId);
    }

    private Long claimOf(long invoiceId) {
        return jdbcTemplate.queryForObject(
                "SELECT active_work_record_id FROM t_invoice_item"
                        + " WHERE invoice_id = ? AND line_type = 'BASE'",
                Long.class, invoiceId);
    }

    @Test
    @DisplayName("明細合計はbillingAmountに一致し、基本行だけが請求権を持つ")
    void generate_amountMatchesBillingAmountAndClaimOnBaseOnly() {
        Invoice invoice = invoiceService.generate(customerId, "2026-07");

        assertEquals(0, new BigDecimal("583333").compareTo(invoice.getSubtotal()));
        BigDecimal itemSum = jdbcTemplate.queryForObject(
                "SELECT SUM(amount) FROM t_invoice_item WHERE invoice_id = ?",
                BigDecimal.class, invoice.getId());
        assertEquals(0, new BigDecimal("583333").compareTo(itemSum));
        assertEquals(workRecordId, claimOf(invoice.getId()));
        assertNull(jdbcTemplate.queryForObject(
                "SELECT active_work_record_id FROM t_invoice_item"
                        + " WHERE invoice_id = ? AND line_type = 'OVER'",
                Long.class, invoice.getId()));
        // 請求済みの実績は未請求抽出に出ない。
        assertTrue(invoiceMapper.selectUnbilledWorkRecords(customerId, "2026-07").isEmpty());
    }

    @Test
    @DisplayName("返還→再請求→返還取消の可否が状態遷移どおりに働く")
    void returnRebillAndVoidReturnLifecycle() {
        Invoice original = invoiceService.generate(customerId, "2026-07");
        invoiceService.changeStatus(original.getId(), "送付済", null);

        Invoice returned = invoiceService.createReturnInvoice(original.getId(), null);
        assertEquals("RETURN", returned.getInvoiceType());
        assertNull(returned.getDueDate());
        assertEquals(0, original.getTotal().negate().compareTo(returned.getTotal()));
        // 原請求書は返還済へ閉じ、請求権が解放されて実績が未請求へ戻る。
        assertEquals("返還済", statusOf(original.getId()));
        assertNull(claimOf(original.getId()));
        assertEquals(1, invoiceMapper.selectUnbilledWorkRecords(customerId, "2026-07").size());

        // 同じ原請求書への返還は2枚目を出せない。
        assertThrows(BusinessException.class,
                () -> invoiceService.createReturnInvoice(original.getId(), null));

        // 訂正後の再請求ができる。
        Invoice rebilled = invoiceService.generate(customerId, "2026-07");
        assertEquals(workRecordId, claimOf(rebilled.getId()));

        // 再請求済みのまま返還請求書を取り消すと二重請求になるため拒否する。
        BusinessException blocked = assertThrows(BusinessException.class,
                () -> invoiceService.voidInvoice(returned.getId()));
        assertEquals(409, blocked.getCode());
        assertEquals("返還済", statusOf(original.getId()));

        // 再請求した請求書（未送付）を先に取り消せば、返還取消で原請求書が戻る。
        invoiceService.voidInvoice(rebilled.getId());
        invoiceService.voidInvoice(returned.getId());
        assertEquals("送付済", statusOf(original.getId()));
        assertEquals(workRecordId, claimOf(original.getId()));
        assertTrue(invoiceMapper.selectUnbilledWorkRecords(customerId, "2026-07").isEmpty());

        // 返還取消後は返還を出し直せる（生成列の一意制約が解放されている）。
        Invoice returnedAgain = invoiceService.createReturnInvoice(original.getId(), null);
        assertEquals("RETURN", returnedAgain.getInvoiceType());
        assertEquals("返還済", statusOf(original.getId()));
    }

    @Test
    @DisplayName("請求権と返還の一意制約がDBで二重請求・二重返還を止める")
    void databaseConstraintsBlockDoubleBillingAndDoubleReturn() {
        Invoice original = invoiceService.generate(customerId, "2026-07");
        invoiceService.changeStatus(original.getId(), "送付済", null);
        Invoice returned = invoiceService.createReturnInvoice(original.getId(), null);
        Invoice rebilled = invoiceService.generate(customerId, "2026-07");

        // 別の請求書の明細へ同じ請求権を付けられない。
        assertThrows(DataIntegrityViolationException.class, () -> jdbcTemplate.update(
                "INSERT INTO t_invoice_item (invoice_id, work_record_id, active_work_record_id,"
                        + " line_type, amount) VALUES (?, ?, ?, 'BASE', 1)",
                original.getId(), workRecordId, workRecordId));
        // 同じ原請求書への有効な返還請求書を直接INSERTでも作れない。
        assertThrows(DataIntegrityViolationException.class, () -> jdbcTemplate.update(
                "INSERT INTO t_invoice (invoice_no, customer_id, billing_month, subtotal, tax, total,"
                        + " status, invoice_type, original_invoice_id, deleted_flag)"
                        + " VALUES (?, ?, '2026-08', -1, 0, -1, '未送付', 'RETURN', ?, 0)",
                "RET-DUP-" + System.nanoTime(), customerId, original.getId()));
        // 返還請求書自体は請求権を持たない。
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_invoice_item WHERE invoice_id = ?"
                        + " AND active_work_record_id IS NOT NULL",
                Integer.class, returned.getId()));
        assertEquals(workRecordId, claimOf(rebilled.getId()));
    }
}
