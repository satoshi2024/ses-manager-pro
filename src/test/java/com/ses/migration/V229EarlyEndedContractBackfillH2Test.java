package com.ses.migration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import javax.sql.DataSource;
import java.sql.Connection;
import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V229（#768）: 終了日より前に「終了」にした既存契約の end_date 回填。
 * 実終了日の記録列が無いため updated_at の日付を近似として使い、
 * 確定済み実績が後ろにある行は請求を期間外に残さないため変えない。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class V229EarlyEndedContractBackfillH2Test {

    private static final long BASE = 768_000L;

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private DataSource dataSource;

    private void contract(long id, String status, LocalDate endDate, LocalDateTime updatedAt) {
        jdbc.update("INSERT INTO t_contract (id, tenant_id, engineer_id, project_id, customer_id, "
                        + "contract_no, contract_type, start_date, end_date, selling_price, cost_price, "
                        + "status, version, deleted_flag, created_at, updated_at) "
                        + "VALUES (?, 'default', 1, 1, 1, ?, '準委任', DATE '2026-04-01', ?, "
                        + "1000000, 800000, ?, 3, 0, ?, ?)",
                id, "C-V229-" + id, endDate, status, updatedAt, updatedAt);
    }

    private LocalDate endDate(long id) {
        return jdbc.queryForObject("SELECT end_date FROM t_contract WHERE id = ?", LocalDate.class, id);
    }

    @Test
    void 早期終了行だけを実終了日へ回填し確定済み実績のある行は変えない() throws Exception {
        // A: 2027-02-28までの契約を2026-12-20に終了（updated_atが遷移日）
        contract(BASE + 1, "終了", LocalDate.of(2027, 2, 28), LocalDateTime.of(2026, 12, 20, 10, 0));
        // B: 満了後に終了へ変えた行（元の終了日が実終了日）
        contract(BASE + 2, "終了", LocalDate.of(2027, 2, 28), LocalDateTime.of(2027, 3, 5, 10, 0));
        // C: 早期終了だが2027-02に確定済み実績がある行（短縮すると請求が期間外に残る）
        contract(BASE + 3, "終了", LocalDate.of(2027, 2, 28), LocalDateTime.of(2026, 12, 20, 10, 0));
        jdbc.update("INSERT INTO t_work_record (contract_id, work_month, actual_hours, "
                        + "billing_amount, payment_amount, status) "
                        + "VALUES (?, '2027-02', 160, 1000000, 800000, '確定')",
                BASE + 3);
        // D: 稼動中の契約は対象外
        contract(BASE + 4, "稼動中", LocalDate.of(2027, 2, 28), LocalDateTime.of(2026, 12, 20, 10, 0));
        // E: 終了日が無い終了契約は対象外（遷移側が承認日を書く）
        contract(BASE + 5, "終了", null, LocalDateTime.of(2026, 12, 20, 10, 0));

        Connection connection = DataSourceUtils.getConnection(dataSource);
        try {
            ScriptUtils.executeSqlScript(connection, new ClassPathResource(
                    "db/migration/V229__truncate_early_ended_contract_end_date.sql"));
        } finally {
            DataSourceUtils.releaseConnection(connection, dataSource);
        }

        assertThat(endDate(BASE + 1)).isEqualTo(LocalDate.of(2026, 12, 20));
        assertThat(jdbc.queryForObject("SELECT version FROM t_contract WHERE id = ?",
                Integer.class, BASE + 1)).isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT updated_at FROM t_contract WHERE id = ?",
                LocalDateTime.class, BASE + 1)).isEqualTo(LocalDateTime.of(2026, 12, 20, 10, 0));
        assertThat(endDate(BASE + 2)).isEqualTo(LocalDate.of(2027, 2, 28));
        assertThat(endDate(BASE + 3)).as("確定済み実績がある行は変えない")
                .isEqualTo(LocalDate.of(2027, 2, 28));
        assertThat(endDate(BASE + 4)).isEqualTo(LocalDate.of(2027, 2, 28));
        assertThat(endDate(BASE + 5)).isNull();
    }
}
