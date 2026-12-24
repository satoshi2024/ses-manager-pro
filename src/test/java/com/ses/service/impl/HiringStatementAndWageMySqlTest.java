package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.dto.dispatch.DispatchMarginDtos;
import com.ses.service.ComplianceDocumentService;
import com.ses.service.DispatchMarginService;
import com.ses.service.SystemConfigService;
import com.ses.service.compliance.ComplianceMappingCanonicalizer;
import com.ses.test.ComplianceAdoptionFixture;
import com.ses.test.SharedMySqlTestContainer;
import com.ses.test.TenantTestSecurity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * H2では起きない行lockの確認。雇入れ時の待遇明示書の生成が自分のlockを待たないこと（#1271）と、
 * 同じ賃金の同時登録が1行だけになること（#1120）を実MySQLで固定する。
 */
@SpringBootTest
@ActiveProfiles("test")
@Tag("mysql")
class HiringStatementAndWageMySqlTest {

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        SharedMySqlTestContainer.registerMigratedDatabase(registry, "hiring_statement_and_wage");
    }

    @Autowired private ComplianceDocumentService complianceDocumentService;
    @Autowired private DispatchMarginService dispatchMarginService;
    @Autowired private com.ses.service.DispatchOfficeService dispatchOfficeService;
    @Autowired private SystemConfigService systemConfigService;
    @Autowired private ComplianceMappingCanonicalizer canonicalizer;
    @Autowired private JdbcTemplate jdbcTemplate;

    @MockitoBean
    private com.ses.service.security.OrganizationScopeService organizationScopeService;

    @BeforeEach
    void allowAllOrganizations() {
        org.mockito.Mockito.when(organizationScopeService.hasFullAccess()).thenReturn(true);
    }

    @AfterEach
    void clear() {
        TenantTestSecurity.clear();
    }

    @Test
    void 明示書は自分のlockを待たずに生成され交付記録が1件できる() {
        TenantTestSecurity.bindAs("default", "管理者");
        LocalDate today = LocalDate.now();
        systemConfigService.put("company.name", "架空SES株式会社", "test");
        long engineerId = engineer("架空要員1271");
        jdbcTemplate.update("INSERT INTO m_labor_agreement (tenant_id, target_scope, valid_from, valid_to, "
                        + "counterparty_type, counterparty_name, concluded_date, status) VALUES "
                        + "('default', '派遣労働者全員', ?, ?, 'MAJORITY_REPRESENTATIVE', '架空代表', ?, 'ACTIVE')",
                today.minusMonths(6), today.plusMonths(6), today.minusMonths(6));
        Long agreementId = jdbcTemplate.queryForObject("SELECT MAX(id) FROM m_labor_agreement", Long.class);
        jdbcTemplate.update("INSERT INTO t_engineer_dispatch_employment "
                        + "(engineer_id, employment_term_type, employment_start_date, valid_from, "
                        + "salary_raise_flag, retirement_allowance_flag, bonus_flag, complaint_handling_detail, "
                        + "explanation_contact_detail, agreement_target_flag, labor_agreement_id) "
                        + "VALUES (?, 'INDEFINITE', ?, ?, 1, 0, 1, '人事部が受け付ける', '人事部', 1, ?)",
                engineerId, today, today, agreementId);
        seedGate(today);

        var request = new com.ses.dto.compliance.ComplianceDocumentGenerateRequest();
        request.setDocumentType("HIRING_TREATMENT_STATEMENT");
        request.setDeliveryMethod("PORTAL");
        long started = System.nanoTime();
        complianceDocumentService.generateHiringTreatmentStatement(engineerId, request);

        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(30));
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM t_document_delivery "
                + "WHERE full_document_version_id IS NOT NULL AND mask_document_version_id IS NOT NULL "
                + "AND limited_document_version_id IS NOT NULL", Integer.class)).isEqualTo(1);
    }

    @Test
    void 同じ賃金を同時に登録しても1行だけ残る() throws Exception {
        long engineerId = engineer("架空要員1120");
        CountDownLatch go = new CountDownLatch(1);
        Callable<Integer> create = () -> {
            TenantTestSecurity.bindAs("default", "HR");
            try {
                DispatchMarginDtos.WageSaveRequest request = new DispatchMarginDtos.WageSaveRequest();
                request.setEngineerId(engineerId);
                request.setTargetMonth("2026-10");
                request.setWageAmount(new BigDecimal("300000"));
                request.setLaborHours(new BigDecimal("160"));
                go.await();
                dispatchMarginService.createWage(request);
                return 200;
            } catch (BusinessException e) {
                return e.getCode();
            } finally {
                TenantTestSecurity.clear();
            }
        };
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> first = executor.submit(create);
            Future<Integer> second = executor.submit(create);
            go.countDown();
            assertThat(List.of(first.get(60, TimeUnit.SECONDS), second.get(60, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(200, 409);
        } finally {
            executor.shutdownNow();
        }
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM t_dispatch_wage_monthly WHERE engineer_id=?",
                Integer.class, engineerId)).isEqualTo(1);
    }

    @Test
    void 法人未設定の同名の事業所を同時に登録しても1件だけ残る() throws Exception {
        CountDownLatch go = new CountDownLatch(1);
        Callable<Integer> create = () -> {
            TenantTestSecurity.bindAs("default", "HR");
            try {
                var request = new com.ses.dto.dispatch.DispatchOfficeSaveRequest();
                request.setName("架空同時登録事業所");
                go.await();
                dispatchOfficeService.createOffice(request);
                return 200;
            } catch (BusinessException e) {
                return e.getCode();
            } finally {
                TenantTestSecurity.clear();
            }
        };
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> first = executor.submit(create);
            Future<Integer> second = executor.submit(create);
            go.countDown();
            assertThat(List.of(first.get(60, TimeUnit.SECONDS), second.get(60, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(200, 409);
        } finally {
            executor.shutdownNow();
        }
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM m_dispatch_office WHERE name='架空同時登録事業所'",
                Integer.class)).isEqualTo(1);
    }

    private long engineer(String name) {
        jdbcTemplate.update("INSERT INTO t_engineer (tenant_id, legal_entity_id, full_name, gender, birth_date, "
                + "employment_type, status) VALUES ('default', 1, ?, '女性', '1995-04-01', '正社員', 'Bench')", name);
        return jdbcTemplate.queryForObject("SELECT id FROM t_engineer WHERE full_name=?", Long.class, name);
    }

    private void seedGate(LocalDate today) {
        com.ses.entity.ComplianceMappingVersion version = new com.ses.entity.ComplianceMappingVersion();
        version.setMappingCode("G2-MAPPING");
        version.setMappingVersion("MAPPING-2026-10");
        version.setEffectiveFrom(today.minusYears(1));
        version.setEffectiveTo(today.plusYears(1));
        String mappingHash = canonicalizer.computeMappingHash(version, List.of());
        String policyHash = ComplianceAdoptionFixture.policyHash(canonicalizer);
        jdbcTemplate.update("INSERT INTO m_compliance_mapping_version (tenant_id, mapping_code, mapping_version, "
                        + "mapping_hash, review_policy_hash, effective_from, effective_to, status, active_slot, "
                        + "created_by, version) VALUES ('default', 'G2-MAPPING', 'MAPPING-2026-10', ?, ?, ?, ?, "
                        + "'ACTIVE', 1, 1, 1)", mappingHash, policyHash, today.minusYears(1), today.plusYears(1));
        Long mappingId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_compliance_mapping_version WHERE mapping_code='G2-MAPPING'", Long.class);
        // 共用の見本は証拠文書を持たずtriggerに拒まれる。ここで見るのはlockだけなので、
        // この試験専用のDBに限りtriggerを外す。
        jdbcTemplate.execute("DROP TRIGGER IF EXISTS trg_g2_adoption_revoke_target");
        ComplianceAdoptionFixture.adopt(jdbcTemplate, mappingId);
        // 承認の行が指す責任者割当・就業事業所は作らない（同じ接続で外部キーの確認だけ止める）。
        jdbcTemplate.execute((org.springframework.jdbc.core.ConnectionCallback<Void>) connection -> {
            JdbcTemplate jdbc = new JdbcTemplate(
                    new org.springframework.jdbc.datasource.SingleConnectionDataSource(connection, true));
            jdbc.execute("SET FOREIGN_KEY_CHECKS=0");
            try {
                jdbc.update("INSERT INTO t_compliance_mapping_approval_event (tenant_id, mapping_id, "
                                + "mapping_version, mapping_hash, review_policy_hash, assignment_id, workplace_id_snapshot, "
                                + "actor_id, actor_display_name_snapshot, actor_role_snapshot, action, event_chain_id, "
                                + "occurred_at, operation_id, correlation_id, idempotency_key) VALUES ('default', ?, "
                                + "'MAPPING-2026-10', ?, ?, 1, 1, 1, '管理者', 'ROLE_管理者', 'APPROVE', ?, NOW(), ?, ?, ?)",
                        mappingId, mappingHash, policyHash, UUID.randomUUID().toString(), UUID.randomUUID().toString(),
                        UUID.randomUUID().toString(), "seed-1271-" + UUID.randomUUID());
            } finally {
                jdbc.execute("SET FOREIGN_KEY_CHECKS=1");
            }
            return null;
        });
    }
}
