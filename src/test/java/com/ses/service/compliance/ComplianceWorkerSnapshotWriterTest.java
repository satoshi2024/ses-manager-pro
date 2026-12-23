package com.ses.service.compliance;

import com.ses.common.exception.BusinessException;
import com.ses.entity.Contract;
import com.ses.entity.ContractComplianceProfile;
import com.ses.entity.ContractComplianceWorkerSnapshot;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * #1021 HK-02: worker snapshot の作成・再利用・版管理（H2）。
 * 有期者で1件でき、無変更の再生成で増えず、雇用期間の変更で版が1つ増えて旧行は変わらない。
 * 同時生成でも同じ版は1件だけ（MySQL 試験は WorkerSnapshotConcurrencyMySqlTest）。
 */
@SpringBootTest
@ActiveProfiles("test")
@Sql(scripts = "/sql/engineer-schema-h2.sql")
class ComplianceWorkerSnapshotWriterTest {

    @Autowired
    private ComplianceWorkerSnapshotWriter writer;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private long contractId;
    private long engineerId;
    private Contract contract;
    private ContractComplianceProfile profile;

    private com.ses.testsupport.AddedRowsCleaner addedRows;

    @AfterEach
    void cleanup() {
        jdbcTemplate.update("DELETE FROM t_contract_compliance_worker_state WHERE contract_id=?", contractId);
        addedRows.clean();
    }

    @BeforeEach
    void setUp() {
        addedRows = new com.ses.testsupport.AddedRowsCleaner(jdbcTemplate,
                "t_contract_compliance_worker_snapshot",
                "t_engineer_dispatch_employment", "t_contract_compliance_profile", "t_contract", "t_project",
                "t_engineer", "m_customer");
        jdbcTemplate.update("INSERT INTO m_customer (tenant_id, legal_entity_id, company_name) "
                + "VALUES ('default', 1, 'worker snapshot customer')");
        Long customerId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_customer WHERE company_name='worker snapshot customer'", Long.class);
        jdbcTemplate.update("INSERT INTO t_engineer "
                + "(tenant_id, legal_entity_id, full_name, gender, birth_date, employment_type, status) "
                + "VALUES ('default', 1, '試験 太郎', '男性', '1990-04-01', '契約社員', 'Bench')");
        engineerId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_engineer WHERE full_name='試験 太郎'", Long.class);
        jdbcTemplate.update("INSERT INTO t_project (legal_entity_id, project_name, customer_id) "
                + "VALUES (1, 'worker snapshot project', ?)", customerId);
        Long projectId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_project WHERE project_name='worker snapshot project'", Long.class);
        jdbcTemplate.update("INSERT INTO t_contract "
                + "(tenant_id, legal_entity_id, engineer_id, project_id, customer_id, contract_type, "
                + "start_date, end_date, status, selling_price, cost_price, contract_no) "
                + "VALUES ('default', 1, ?, ?, ?, '派遣', '2026-04-01', '2027-03-31', "
                + "'稼動中', 100, 50, 'C-WORKER-1')", engineerId, projectId, customerId);
        contractId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_contract WHERE engineer_id=?", Long.class, engineerId);
        jdbcTemplate.update("INSERT INTO t_engineer_dispatch_employment "
                + "(engineer_id, employment_term_type, employment_start_date, employment_end_date, "
                + "continuous_employment_start_date, valid_from, valid_to) "
                + "VALUES (?, 'FIXED_TERM', '2025-04-01', '2027-03-31', '2025-04-01', '2025-04-01', NULL)",
                engineerId);

        contract = new Contract();
        contract.setId(contractId);
        contract.setEngineerId(engineerId);
        contract.setContractType("派遣");
        contract.setStartDate(LocalDate.of(2026, 4, 1));
        profile = new ContractComplianceProfile();
        profile.setContractId(contractId);
        profile.setDispatchPeriodStart(LocalDate.of(2026, 4, 1));
        profile.setDispatchPeriodEnd(LocalDate.of(2027, 3, 31));
        profile.setHealthInsuranceStatus("SUBMITTED");
    }

    private ContractComplianceWorkerSnapshot ensure(LocalDateTime deliveredAt) {
        return writer.ensureWorkerSnapshot(contract, profile, "試験株式会社", "default", deliveredAt);
    }

    private int snapshotCount() {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_contract_compliance_worker_snapshot WHERE contract_id=?",
                Integer.class, contractId);
        return count == null ? 0 : count;
    }

    @Test
    void 有期者でsnapshotが1件でき無変更の再生成で増えない() {
        LocalDateTime deliveredAt = LocalDateTime.now().withNano(0);
        ContractComplianceWorkerSnapshot first = ensure(deliveredAt);
        assertThat(first.getSnapshotVersion()).isEqualTo(1);
        assertThat(first.getWorkerName()).isEqualTo("試験 太郎");
        assertThat(first.getEmployerName()).isEqualTo("試験株式会社");
        assertThat(first.getEmploymentTermType()).isEqualTo("FIXED_TERM");
        assertThat(first.getEmploymentFrom()).isEqualTo(LocalDate.of(2025, 4, 1));
        assertThat(first.getEmploymentTo()).isEqualTo(LocalDate.of(2027, 3, 31));
        assertThat(first.getAgeBand()).isEqualTo("その他");
        assertThat(first.getSnapshotAt()).isBeforeOrEqualTo(deliveredAt);
        assertThat(snapshotCount()).isEqualTo(1);

        ContractComplianceWorkerSnapshot second = ensure(LocalDateTime.now().withNano(0).plusMinutes(1));
        assertThat(second.getId()).isEqualTo(first.getId());
        assertThat(second.getSnapshotVersion()).isEqualTo(1);
        assertThat(snapshotCount()).isEqualTo(1);
    }

    @Test
    void 雇用期間を変更すると版が1つ増え旧行は変わらない() {
        ContractComplianceWorkerSnapshot first = ensure(LocalDateTime.now().withNano(0));
        jdbcTemplate.update("UPDATE t_engineer_dispatch_employment SET employment_end_date='2028-03-31' "
                + "WHERE engineer_id=?", engineerId);

        ContractComplianceWorkerSnapshot second = ensure(LocalDateTime.now().withNano(0).plusMinutes(1));
        assertThat(second.getSnapshotVersion()).isEqualTo(2);
        assertThat(second.getEmploymentTo()).isEqualTo(LocalDate.of(2028, 3, 31));
        assertThat(snapshotCount()).isEqualTo(2);

        // 旧行は書き換わらない（前に作った帳票の中身が変わらない根拠）
        LocalDate oldEnd = jdbcTemplate.queryForObject(
                "SELECT employment_to FROM t_contract_compliance_worker_snapshot WHERE id=?",
                LocalDate.class, first.getId());
        assertThat(oldEnd).isEqualTo(LocalDate.of(2027, 3, 31));
        // state の pointer は新しい版を指す
        Integer currentVersion = jdbcTemplate.queryForObject(
                "SELECT current_snapshot_version FROM t_contract_compliance_worker_state "
                        + "WHERE contract_id=? AND worker_id=?", Integer.class, contractId, engineerId);
        assertThat(currentVersion).isEqualTo(2);
    }

    @Test
    void 雇用条件未登録では不足項目名付きで止まる() {
        jdbcTemplate.update("DELETE FROM t_engineer_dispatch_employment WHERE engineer_id=?", engineerId);
        assertThatThrownBy(() -> ensure(LocalDateTime.now().withNano(0)))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> {
                    BusinessException be = (BusinessException) e;
                    assertThat(be.getMessageKey())
                            .isEqualTo("contract.compliance.missingWorkerEmployment");
                    assertThat(String.valueOf(be.getArgs()[0])).contains("EMPLOYMENT");
                });
        assertThat(snapshotCount()).isZero();
    }

    @Test
    void 生年月日と性別が空でも不足項目として止まる() {
        jdbcTemplate.update("UPDATE t_engineer SET gender=NULL, birth_date=NULL WHERE id=?", engineerId);
        var assessment = writer.assess(contract, profile, "試験株式会社", LocalDate.of(2026, 4, 1));
        assertThat(assessment.complete()).isFalse();
        assertThat(assessment.missingLabelsJa()).contains("性別", "生年月日");
    }

    @Test
    void 雇用条件は生成日に有効な行を使い派遣期間の外では端の日へ寄せる() {
        // 2026-09-30 までの契約を 10 月に更新した。年齢の基準日は派遣開始日のまま。
        jdbcTemplate.update("UPDATE t_engineer_dispatch_employment SET employment_end_date='2026-09-30', "
                + "valid_to='2026-09-30' WHERE engineer_id=?", engineerId);
        jdbcTemplate.update("INSERT INTO t_engineer_dispatch_employment "
                + "(engineer_id, employment_term_type, employment_start_date, employment_end_date, valid_from) "
                + "VALUES (?, 'FIXED_TERM', '2026-10-01', '2027-09-30', '2026-10-01')", engineerId);

        assertThat(employmentToAt(LocalDate.of(2026, 3, 1))).isEqualTo(LocalDate.of(2026, 9, 30));
        assertThat(employmentToAt(LocalDate.of(2026, 9, 30))).isEqualTo(LocalDate.of(2026, 9, 30));
        assertThat(employmentToAt(LocalDate.of(2026, 10, 1))).isEqualTo(LocalDate.of(2027, 9, 30));
        // 派遣終了後に作っても、終了日より後の雇用条件は使わない。
        jdbcTemplate.update("UPDATE t_engineer_dispatch_employment SET valid_to='2027-03-31' "
                + "WHERE engineer_id=? AND valid_from='2026-10-01'", engineerId);
        assertThat(employmentToAt(LocalDate.of(2028, 1, 1))).isEqualTo(LocalDate.of(2027, 9, 30));
    }

    private LocalDate employmentToAt(LocalDate asOf) {
        var candidate = writer.assess(contract, profile, "試験株式会社", asOf).candidate();
        assertThat(candidate.getAgeAtReferenceDate()).isEqualTo(LocalDate.of(2026, 4, 1));
        return candidate.getEmploymentTo();
    }

    @Test
    void 雇用主の名称が空なら不足項目として止まる() {
        assertThatThrownBy(() -> writer.ensureWorkerSnapshot(contract, profile, " ", "default",
                LocalDateTime.now().withNano(0)))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(String.valueOf(((BusinessException) e).getArgs()[0]))
                        .isEqualTo("EMPLOYER_NAME"));
    }

    @Test
    void 相手の版が自分の交付時刻より後でも内容が同じなら再利用する() {
        LocalDateTime now = LocalDateTime.now().withNano(0);
        ContractComplianceWorkerSnapshot first = ensure(now);
        ContractComplianceWorkerSnapshot second = ensure(now.minusSeconds(5));
        assertThat(second.getId()).isEqualTo(first.getId());
        assertThat(snapshotCount()).isEqualTo(1);
    }

    @Test
    void 同時に生成しても同じ版のsnapshotは1件だけ() throws Exception {
        LocalDateTime deliveredAt = LocalDateTime.now().withNano(0);
        Callable<ContractComplianceWorkerSnapshot> task = () -> ensure(deliveredAt);
        var executor = Executors.newFixedThreadPool(2);
        try {
            List<Future<ContractComplianceWorkerSnapshot>> futures =
                    executor.invokeAll(List.of(task, task));
            ContractComplianceWorkerSnapshot first = futures.get(0).get();
            ContractComplianceWorkerSnapshot second = futures.get(1).get();
            assertThat(first.getSnapshotVersion()).isEqualTo(1);
            assertThat(second.getSnapshotVersion()).isEqualTo(1);
            assertThat(second.getId()).isEqualTo(first.getId());
            assertThat(snapshotCount()).isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
    }
}
