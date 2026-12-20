package com.ses.order;

import com.ses.common.constant.StatusConstants;
import com.ses.entity.Acceptance;
import com.ses.mapper.AcceptanceMapper;
import com.ses.service.AcceptanceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * #847 再提出・検収済後も t_acceptance.reject_comment が残る問題の回帰テスト。
 * MyBatis-Plus の updateById は null を書かないため、entity ではなく DB 列そのものを検証する。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_CLASS)
@Sql(scripts = "/sql/engineer-schema-h2.sql")
@com.ses.test.EnableDefaultTenantTestContext
class Issue847AcceptanceRejectCommentClearTest {

    @Autowired AcceptanceService acceptanceService;
    @Autowired AcceptanceMapper acceptanceMapper;
    @Autowired JdbcTemplate jdbcTemplate;

    private long contractId;
    private long customerId;

    @BeforeEach
    void setUp() {
        String suffix = "-" + System.nanoTime();
        jdbcTemplate.update("INSERT INTO m_customer (tenant_id, company_name, trust_level, deleted_flag)"
                + " VALUES ('default', ?, 'B', 0)", "847顧客" + suffix);
        customerId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_customer WHERE company_name = ?", Long.class, "847顧客" + suffix);
        jdbcTemplate.update("INSERT INTO t_engineer (tenant_id, full_name, employment_type, status)"
                + " VALUES ('default', ?, '正社員', 'Bench')", "847要員" + suffix);
        long engineerId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_engineer WHERE full_name = ?", Long.class, "847要員" + suffix);
        jdbcTemplate.update("INSERT INTO t_project (project_name, customer_id, status) VALUES (?, ?, '募集中')",
                "847案件" + suffix, customerId);
        long projectId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_project WHERE project_name = ?", Long.class, "847案件" + suffix);
        jdbcTemplate.update(
                "INSERT INTO t_contract (tenant_id, contract_no, engineer_id, project_id, customer_id, start_date,"
                        + " selling_price, cost_price, status, acceptance_required)"
                        + " VALUES ('default', ?, ?, ?, ?, '2026-01-01', 600000, 300000, '稼動中', 1)",
                "847-C-" + suffix, engineerId, projectId, customerId);
        contractId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_contract WHERE contract_no = ?", Long.class, "847-C-" + suffix);
        jdbcTemplate.update(
                "INSERT INTO t_work_record (contract_id, work_month, actual_hours, billing_amount, status)"
                        + " VALUES (?, '2026-07', 160.00, 600000, '確定')", contractId);
    }

    private String dbRejectComment(long acceptanceId) {
        return jdbcTemplate.queryForObject(
                "SELECT reject_comment FROM t_acceptance WHERE id = ?", String.class, acceptanceId);
    }

    @Test
    void 再提出と検収で差戻し理由がDBから消える() {
        Acceptance submitted = acceptanceService.submit(contractId, "2026-07");
        acceptanceService.reject(submitted.getId(), "時間を確認してください");
        assertEquals("時間を確認してください", dbRejectComment(submitted.getId()));

        // 再提出でクリアされる（API応答だけでなくDB列も）
        acceptanceService.resubmit(submitted.getId());
        assertNull(dbRejectComment(submitted.getId()), "再提出後は reject_comment が NULL");

        // 差戻し→提出（submit経由の再提出）でもクリアされる
        acceptanceService.reject(submitted.getId(), "再度の差戻し");
        assertEquals("再度の差戻し", dbRejectComment(submitted.getId()));
        acceptanceService.submit(contractId, "2026-07");
        assertNull(dbRejectComment(submitted.getId()), "submit経由でも reject_comment が NULL");

        // 残留値がある提出済をポータルで検収してもクリアされる
        jdbcTemplate.update("UPDATE t_acceptance SET reject_comment = '残留値' WHERE id = ?", submitted.getId());
        acceptanceService.portalAccept(submitted.getId(), null, customerId);
        assertEquals(StatusConstants.ACCEPTANCE_ACCEPTED,
                acceptanceMapper.selectById(submitted.getId()).getStatus());
        assertNull(dbRejectComment(submitted.getId()), "検収後は reject_comment が NULL");
    }

    @Test
    void 検収取消で検収日時がDBから消えポータル表示にも残留理由が出ない() {
        Acceptance submitted = acceptanceService.submit(contractId, "2026-07");
        acceptanceService.accept(submitted.getId(), null);

        // 修正前の残留データを再現: 検収済なのに差戻し理由が残っている
        jdbcTemplate.update("UPDATE t_acceptance SET reject_comment = '残留理由' WHERE id = ?", submitted.getId());
        var page = acceptanceService.portalPage(1, 20, customerId, "2026-07", null);
        assertEquals(1, page.getRecords().size());
        assertNull(page.getRecords().get(0).getRejectComment(),
                "検収済カードには差戻し理由を表示しない");

        acceptanceService.applyCancellation(submitted.getId());
        assertNull(jdbcTemplate.queryForObject(
                "SELECT accepted_at FROM t_acceptance WHERE id = ?",
                java.sql.Timestamp.class, submitted.getId()), "取消後は accepted_at が NULL");
        assertEquals("検収取消（承認適用）", dbRejectComment(submitted.getId()));
    }
}
