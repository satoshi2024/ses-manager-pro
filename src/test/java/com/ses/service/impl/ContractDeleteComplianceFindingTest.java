package com.ses.service.impl;

import com.ses.service.ContractService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #1223: 契約を削除したら、その契約の指摘（t_compliance_finding）を閉じる。
 * 残すと期限通知が「契約?のMISSING_...が90日前です」を出し続ける。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
@Sql("/sql/engineer-schema-h2.sql")
@com.ses.test.EnableDefaultTenantTestContext
class ContractDeleteComplianceFindingTest {

    @Autowired
    private ContractService contractService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private Long customerId;
    private Long projectId;
    private Long engineerId;

    @BeforeEach
    void setUp() {
        jdbcTemplate.update("INSERT INTO m_customer (tenant_id, legal_entity_id, company_name, deleted_flag)"
                + " VALUES ('default', 1, 'finding削除テスト顧客', 0)");
        customerId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_customer WHERE company_name='finding削除テスト顧客'", Long.class);
        jdbcTemplate.update("INSERT INTO t_project (legal_entity_id, customer_id, project_name, deleted_flag)"
                + " VALUES (1, ?, 'finding削除テスト案件', 0)", customerId);
        projectId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_project WHERE project_name='finding削除テスト案件'", Long.class);
        jdbcTemplate.update("INSERT INTO t_engineer (tenant_id, legal_entity_id, full_name, employment_type, status)"
                + " VALUES ('default', 1, 'finding削除テスト要員', '正社員', 'Bench')");
        engineerId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_engineer WHERE full_name='finding削除テスト要員'", Long.class);
    }

    @Test
    void 契約削除で未解決の指摘がすべて閉じられる() {
        Long contractId = insertContract("C-202701-0001");
        Long otherContractId = insertContract("C-202701-0002");
        insertFinding(contractId, "MISSING_WORKPLACE_LIMITATION_DATE", "OPEN");
        insertFinding(contractId, "MISSING_ORGANIZATION_LIMITATION_DATE", "ACKNOWLEDGED");
        insertFinding(contractId, "LIMITATION_DATE_MISMATCH", "EXCEPTION_APPROVED");
        insertFinding(otherContractId, "MISSING_WORKPLACE_LIMITATION_DATE", "OPEN");

        assertTrue(contractService.removeById(contractId));

        assertEquals(3, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_compliance_finding WHERE contract_id=? AND status='RESOLVED'",
                Integer.class, contractId));
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_compliance_finding WHERE contract_id=? AND status<>'RESOLVED'",
                Integer.class, contractId));
        // 他の契約の指摘は触らない
        assertEquals("OPEN", jdbcTemplate.queryForObject(
                "SELECT status FROM t_compliance_finding WHERE contract_id=?", String.class, otherContractId));
    }

    private Long insertContract(String contractNo) {
        jdbcTemplate.update("INSERT INTO t_contract (tenant_id, legal_entity_id, contract_no, engineer_id,"
                + " customer_id, project_id, contract_type, start_date, end_date, selling_price, cost_price,"
                + " status, deleted_flag, version)"
                + " VALUES ('default', 1, ?, ?, ?, ?, '派遣', '2027-01-01', '2027-12-31', 100, 50, '準備中', 0, 0)",
                contractNo, engineerId, customerId, projectId);
        return jdbcTemplate.queryForObject(
                "SELECT id FROM t_contract WHERE contract_no=?", Long.class, contractNo);
    }

    private void insertFinding(Long contractId, String code, String status) {
        jdbcTemplate.update("INSERT INTO t_compliance_finding"
                + " (tenant_id, contract_id, code, severity, status, condition_fingerprint, due_date)"
                + " VALUES ('default', ?, ?, 'WARNING', ?, ?, '2029-10-01')",
                contractId, code, status, "fp-" + code + "-" + contractId);
    }
}
