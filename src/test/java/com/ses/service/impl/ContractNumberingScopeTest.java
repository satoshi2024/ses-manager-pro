package com.ses.service.impl;

import com.ses.entity.Contract;
import com.ses.service.ContractService;
import com.ses.test.EnableDefaultTenantTestContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.function.BiConsumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * 契約番号の採番（ENT-CONTRACT-NO）: その月の最後の番号は、{@code t_contract.contract_no} の UNIQUE（DB 全体）と同じ範囲から引く。
 * <p>
 * 担当営業・顧客・要員・案件・案件の作成者のどれかが論理削除された契約、{@code tenant_id} が NULL か別の tenant の契約、
 * 論理削除した契約がその月の最大の番号を持っていても、次の契約はその次の番号で作れること。以前は最後の番号を引く SQL が
 * これらの契約を除いていたため、除かれた契約と同じ番号を毎回作り、3回の再試行も同じ番号で UNIQUE に当たって、
 * その開始月の契約が作れなくなり続けた。
 * <p>
 * 共有の H2 では、他の試験の {@code engineer-schema-h2.sql} が t_contract を UNIQUE の無い形で作り直していることがあるため、
 * UNIQUE 違反（再試行の尽き）に頼らず、振られた番号そのものを確かめる。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
@EnableDefaultTenantTestContext
class ContractNumberingScopeTest {

    /** 他の試験の契約と重ならない開始月。各 case は試験の tx の rollback で消える。 */
    private static final LocalDate START = LocalDate.of(2093, 1, 15);
    private static final String PREFIX = "C-209301-";
    private static final String TENANT = "default";

    @Autowired
    private ContractService contractService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    /** その月の最大の番号を持つ契約を、通常の採番の範囲から外す方法。 */
    enum Exclusion {
        担当営業の口座を論理削除((jdbc, refs) -> jdbc.update("UPDATE sys_user SET deleted_flag = 1 WHERE id = ?", refs.salesUserId())),
        顧客を論理削除((jdbc, refs) -> jdbc.update("UPDATE m_customer SET deleted_flag = 1 WHERE id = ?", refs.customerId())),
        要員を論理削除((jdbc, refs) -> jdbc.update("UPDATE t_engineer SET deleted_flag = 1 WHERE id = ?", refs.engineerId())),
        案件を論理削除((jdbc, refs) -> jdbc.update("UPDATE t_project SET deleted_flag = 1 WHERE id = ?", refs.projectId())),
        案件の作成者を論理削除((jdbc, refs) -> jdbc.update("UPDATE sys_user SET deleted_flag = 1 WHERE id = ?", refs.projectCreatorId())),
        契約のtenantがNULL((jdbc, refs) -> jdbc.update("UPDATE t_contract SET tenant_id = NULL WHERE id = ?", refs.contractId())),
        契約が別のtenant((jdbc, refs) -> jdbc.update("UPDATE t_contract SET tenant_id = 'tenant-other' WHERE id = ?", refs.contractId())),
        /** MyBatis-Plus の論理削除が手書きの @Select に掛からないことの確かめ（直す前から通る）。 */
        契約自身を論理削除((jdbc, refs) -> jdbc.update("UPDATE t_contract SET deleted_flag = 1 WHERE id = ?", refs.contractId()));

        private final BiConsumer<JdbcTemplate, HiddenContract> apply;

        Exclusion(BiConsumer<JdbcTemplate, HiddenContract> apply) {
            this.apply = apply;
        }
    }

    record HiddenContract(long contractId, long customerId, long projectId, long engineerId,
                          long salesUserId, long projectCreatorId) {
    }

    private long liveCustomerId;
    private long liveProjectId;
    private long liveEngineerId;

    @BeforeEach
    void setUp() {
        String key = "live-" + System.nanoTime();
        liveCustomerId = insertCustomer(key);
        liveProjectId = insertProject(key, liveCustomerId, null);
        liveEngineerId = insertEngineer(key);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Exclusion.class)
    void 最大の番号を持つ契約が通常の範囲から外れていても次の契約はその次の番号で作れる(Exclusion exclusion) {
        // 普通に見える契約が 0001、範囲から外れる契約が 0002（その月の最大）を持つ
        insertContract(PREFIX + "0001", liveCustomerId, liveProjectId, liveEngineerId, null);
        HiddenContract hidden = insertHiddenContract(PREFIX + "0002");
        exclusion.apply.accept(jdbcTemplate, hidden);

        assertEquals(PREFIX + "0003", contractService.generateContractNo(START),
                "最後の番号は UNIQUE と同じく全ての契約から引く: " + exclusion);

        Contract created = newContract();
        contractService.saveWithBusinessRules(created);

        assertNotNull(created.getId());
        assertEquals(PREFIX + "0003", created.getContractNo());
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_contract WHERE contract_no = ?", Integer.class, PREFIX + "0003"));
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_contract WHERE contract_no = ?", Integer.class, PREFIX + "0002"),
                "範囲から外れた契約と同じ番号を振らない");
    }

    private HiddenContract insertHiddenContract(String contractNo) {
        String key = "hid-" + System.nanoTime();
        long salesUserId = insertSalesUser(key + "-s");
        long creatorId = insertSalesUser(key + "-c");
        long customerId = insertCustomer(key);
        long projectId = insertProject(key, customerId, creatorId);
        long engineerId = insertEngineer(key);
        long contractId = insertContract(contractNo, customerId, projectId, engineerId, salesUserId);
        return new HiddenContract(contractId, customerId, projectId, engineerId, salesUserId, creatorId);
    }

    private Contract newContract() {
        Contract contract = new Contract();
        contract.setEngineerId(liveEngineerId);
        contract.setProjectId(liveProjectId);
        contract.setCustomerId(liveCustomerId);
        contract.setStartDate(START);
        contract.setEndDate(START.plusMonths(3));
        contract.setSellingPrice(new BigDecimal("600000"));
        contract.setCostPrice(new BigDecimal("400000"));
        contract.setContractType("準委任");
        return contract;
    }

    private long insertContract(String contractNo, long customerId, long projectId, long engineerId, Long salesUserId) {
        jdbcTemplate.update("INSERT INTO t_contract (tenant_id, contract_no, engineer_id, project_id, customer_id, "
                        + "start_date, selling_price, cost_price, status, sales_user_id, deleted_flag) "
                        + "VALUES (?, ?, ?, ?, ?, ?, 600000, 400000, '準備中', ?, 0)",
                TENANT, contractNo, engineerId, projectId, customerId, START, salesUserId);
        return jdbcTemplate.queryForObject("SELECT id FROM t_contract WHERE contract_no = ?", Long.class, contractNo);
    }

    private long insertSalesUser(String key) {
        String username = "cn-" + key;
        jdbcTemplate.update("INSERT INTO sys_user (username, password, real_name, role, status, tenant_id, deleted_flag) "
                + "VALUES (?, 'x', ?, '営業', 1, ?, 0)", username, username, TENANT);
        return jdbcTemplate.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
    }

    private long insertCustomer(String key) {
        String name = "CN顧客-" + key;
        jdbcTemplate.update("INSERT INTO m_customer (company_name, tenant_id, deleted_flag) VALUES (?, ?, 0)", name, TENANT);
        return jdbcTemplate.queryForObject("SELECT id FROM m_customer WHERE company_name = ?", Long.class, name);
    }

    private long insertProject(String key, long customerId, Long createdBy) {
        String name = "CN案件-" + key;
        jdbcTemplate.update("INSERT INTO t_project (project_name, customer_id, status, created_by, deleted_flag) "
                + "VALUES (?, ?, '募集中', ?, 0)", name, customerId, createdBy);
        return jdbcTemplate.queryForObject("SELECT id FROM t_project WHERE project_name = ?", Long.class, name);
    }

    private long insertEngineer(String key) {
        String name = "CN要員-" + key;
        jdbcTemplate.update("INSERT INTO t_engineer (full_name, employment_type, status, tenant_id, deleted_flag) "
                + "VALUES (?, '正社員', 'Bench', ?, 0)", name, TENANT);
        return jdbcTemplate.queryForObject("SELECT id FROM t_engineer WHERE full_name = ?", Long.class, name);
    }
}
