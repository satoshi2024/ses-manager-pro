package com.ses.service.compliance;

import com.ses.common.exception.BusinessException;
import com.ses.dto.dispatch.EngineerDispatchEmploymentSaveRequest;
import com.ses.entity.Contract;
import com.ses.entity.ContractComplianceProfile;
import com.ses.entity.ContractComplianceWorkerSnapshot;
import com.ses.service.EngineerDispatchEmploymentService;
import com.ses.test.SharedMySqlTestContainer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #1021 HK-02 受入れ基準: 同時に2回生成しても、同じ版の worker snapshot が2件できない（MySQL）。
 * t_contract_compliance_worker_state の行ロック＋version CAS と
 * UNIQUE(contract_id, worker_id, snapshot_version) で直列化されることを実 MySQL で確かめる。
 * 雇用条件の同時登録で適用期間が重ならないことも、行ロックが効く実 MySQL で確かめる。
 */
@SpringBootTest
@ActiveProfiles("test")
@Tag("mysql")
class WorkerSnapshotConcurrencyMySqlTest {

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        SharedMySqlTestContainer.registerMigratedDatabase(registry, "worker_snapshot_concurrency");
    }

    @Autowired
    private ComplianceWorkerSnapshotWriter writer;

    @Autowired
    private EngineerDispatchEmploymentService employmentService;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private Contract contract;
    private ContractComplianceProfile profile;

    @BeforeEach
    void setUp() {
        String suffix = String.valueOf(System.nanoTime());
        jdbcTemplate.update("INSERT INTO m_customer (tenant_id, legal_entity_id, company_name) "
                + "VALUES ('default', 1, ?)", "worker mysql customer " + suffix);
        Long customerId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_customer WHERE company_name=?", Long.class,
                "worker mysql customer " + suffix);
        jdbcTemplate.update("INSERT INTO t_engineer "
                + "(tenant_id, legal_entity_id, full_name, gender, birth_date, employment_type, status) "
                + "VALUES ('default', 1, ?, '男性', '1990-04-01', '契約社員', 'Bench')",
                "試験 太郎" + suffix);
        Long engineerId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_engineer WHERE full_name=?", Long.class, "試験 太郎" + suffix);
        jdbcTemplate.update("INSERT INTO t_project (legal_entity_id, project_name, customer_id) "
                + "VALUES (1, ?, ?)", "worker mysql project " + suffix, customerId);
        Long projectId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_project WHERE project_name=?", Long.class,
                "worker mysql project " + suffix);
        jdbcTemplate.update("INSERT INTO t_contract "
                + "(tenant_id, legal_entity_id, engineer_id, project_id, customer_id, contract_type, "
                + "start_date, end_date, status, selling_price, cost_price, contract_no) "
                + "VALUES ('default', 1, ?, ?, ?, '派遣', '2026-04-01', '2027-03-31', "
                + "'稼動中', 100, 50, ?)", engineerId, projectId, customerId, "C-WORKER-MYSQL-" + suffix);
        Long contractId = jdbcTemplate.queryForObject(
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
    }

    @Test
    void 同時に2回生成しても同じ版のsnapshotは1件だけ() throws Exception {
        List<ContractComplianceWorkerSnapshot> made = ensureTwiceAfterRead();
        assertThat(made).extracting(ContractComplianceWorkerSnapshot::getSnapshotVersion).containsExactly(1, 1);
        assertThat(made.get(1).getId()).isEqualTo(made.get(0).getId());
        assertThat(snapshotCount()).isEqualTo(1);
    }

    @Test
    void 既にstateがあり内容が変わった後の同時生成でも新しい版は1件だけ() throws Exception {
        writer.ensureWorkerSnapshot(contract, profile, "旧名株式会社", "default", LocalDateTime.now().withNano(0));

        List<ContractComplianceWorkerSnapshot> made = ensureTwiceAfterRead();
        assertThat(made).extracting(ContractComplianceWorkerSnapshot::getSnapshotVersion).containsExactly(2, 2);
        assertThat(made.get(1).getId()).isEqualTo(made.get(0).getId());
        assertThat(snapshotCount()).isEqualTo(2);
    }

    @Test
    void 適用期間が重なる雇用条件を同時に登録しても1件だけ残る() throws Exception {
        jdbcTemplate.update("DELETE FROM t_engineer_dispatch_employment WHERE engineer_id=?",
                contract.getEngineerId());
        EngineerDispatchEmploymentSaveRequest request = new EngineerDispatchEmploymentSaveRequest();
        request.setEmploymentTermType("INDEFINITE");
        request.setEmploymentStartDate(LocalDate.of(2026, 4, 1));
        request.setValidFrom(LocalDate.of(2026, 4, 1));
        CyclicBarrier start = new CyclicBarrier(2);
        List<String> results = runTwice(() -> {
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                    "admin", null, List.of(new SimpleGrantedAuthority("ROLE_管理者"))));
            try {
                start.await(30, TimeUnit.SECONDS);
                employmentService.create(contract.getEngineerId(), request);
                return "ok";
            } catch (BusinessException e) {
                return e.getMessageKey();
            } finally {
                SecurityContextHolder.clearContext();
            }
        });
        assertThat(results).containsExactlyInAnyOrder("ok", "dispatchEmployment.error.periodOverlap");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_engineer_dispatch_employment WHERE engineer_id=?",
                Integer.class, contract.getEngineerId())).isEqualTo(1);
    }

    /** 2つの transaction が両方とも先に読取りを済ませてから、同時に snapshot を作る。 */
    private List<ContractComplianceWorkerSnapshot> ensureTwiceAfterRead() throws Exception {
        LocalDateTime deliveredAt = LocalDateTime.now().withNano(0);
        CyclicBarrier afterRead = new CyclicBarrier(2);
        return runTwice(() -> new TransactionTemplate(transactionManager).execute(status -> {
            snapshotCount();
            try {
                afterRead.await(30, TimeUnit.SECONDS);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            return writer.ensureWorkerSnapshot(contract, profile, "試験株式会社", "default", deliveredAt);
        }));
    }

    private int snapshotCount() {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_contract_compliance_worker_snapshot WHERE contract_id=?",
                Integer.class, contract.getId());
        return count == null ? 0 : count;
    }

    private static <T> List<T> runTwice(Callable<T> task) throws Exception {
        var executor = Executors.newFixedThreadPool(2);
        try {
            List<Future<T>> futures = executor.invokeAll(List.of(task, task));
            return List.of(futures.get(0).get(), futures.get(1).get());
        } finally {
            executor.shutdownNow();
        }
    }
}
