package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.entity.Contract;
import com.ses.entity.Customer;
import com.ses.entity.Engineer;
import com.ses.entity.Project;
import com.ses.entity.WorkRecord;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.mapper.WorkRecordMapper;
import com.ses.service.WorkRecordService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #629/#630: 解約済み契約は解約日までの月だけ勤怠に出て実績を入力・確定でき、
 * 解約日より後の確定／検収／請求済み月と Bench 判定の候補を SQL で正しく数える回帰。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
@Sql("/sql/engineer-schema-h2.sql")
class CancelledContractWorkRecordH2Test {

    @Autowired private WorkRecordService workRecordService;
    @Autowired private WorkRecordMapper workRecordMapper;
    @Autowired private ContractMapper contractMapper;
    @Autowired private CustomerMapper customerMapper;
    @Autowired private ProjectMapper projectMapper;
    @Autowired private EngineerMapper engineerMapper;
    @Autowired private JdbcTemplate jdbcTemplate;

    private Customer customer;
    private Project project;
    private int sequence;

    @BeforeEach
    void bindTenant() {
        AccountingTenantContextHolder.setTenantId("default");
        customer = new Customer();
        customer.setCompanyName("解約勤怠顧客");
        customer.setTenantId("default");
        customerMapper.insert(customer);
        project = new Project();
        project.setProjectName("解約勤怠案件");
        project.setCustomerId(customer.getId());
        projectMapper.insert(project);
    }

    @AfterEach
    void clearTenant() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void 解約契約は解約日までの月だけ勤怠に出て実績を入力確定できる() {
        // 対象月は未来月ガード（#1124）に当たらない過去月に置く（解約日 2026-11-30）。
        Contract contract = seedContract("解約", LocalDate.of(2026, 4, 1), LocalDate.of(2026, 11, 30));
        WorkRecord october = seedRecord(contract.getId(), "2026-10", "入力中");

        // 解約日より前の月（入力済み）と解約月は出て、解約日の翌月は出ない。
        assertTrue(gridContains("2026-10", contract.getId()));
        assertTrue(gridContains("2026-11", contract.getId()));
        assertFalse(gridContains("2026-12", contract.getId()));
        // 要員ポータル側のグリッドも同じ条件。
        assertTrue(workRecordMapper.selectMonthlyGridForEngineer(
                        contract.getEngineerId(), "2026-10", "2026-10-31", "default").stream()
                .anyMatch(row -> contract.getId().equals(row.getContractId())));

        // 解約月の新規実績も入力でき、期間外の月は弾かれる。
        WorkRecord november = workRecordService.saveHours(
                contract.getId(), "2026-11", new BigDecimal("160"), null);
        assertNotNull(november.getId());

        // 入力済み実績は確定できる（請求対象の確定実績になる）。
        workRecordService.confirmMonth("2026-10");
        assertEquals("確定", workRecordMapper.selectById(october.getId()).getStatus());

        BusinessException ex = assertThrows(BusinessException.class, () -> workRecordService.saveHours(
                contract.getId(), "2026-12", new BigDecimal("160"), null));
        assertEquals("error.workRecord.contractNotBillable", ex.getMessage());
    }

    @Test
    void 解約日より後の確定検収請求済み月だけを返す() {
        Contract contract = seedContract("稼動中", LocalDate.of(2026, 4, 1), LocalDate.of(2027, 5, 31));
        seedRecord(contract.getId(), "2027-01", "確定");
        seedRecord(contract.getId(), "2027-02", "確定");
        WorkRecord accepted = seedRecord(contract.getId(), "2027-03", "入力中");
        jdbcTemplate.update("INSERT INTO t_acceptance (contract_id, work_record_id, work_month, status) "
                + "VALUES (?, ?, '2027-03', '検収済')", contract.getId(), accepted.getId());
        WorkRecord invoiced = seedRecord(contract.getId(), "2027-04", "入力中");
        jdbcTemplate.update("INSERT INTO t_invoice (invoice_no, customer_id, billing_month, subtotal, tax, total) "
                + "VALUES ('INV-627-630', ?, '2027-04', 600000, 60000, 660000)", customer.getId());
        Long invoiceId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_invoice WHERE invoice_no = 'INV-627-630'", Long.class);
        jdbcTemplate.update("INSERT INTO t_invoice_item (invoice_id, work_record_id, amount) VALUES (?, ?, 600000)",
                invoiceId, invoiced.getId());
        seedRecord(contract.getId(), "2027-05", "入力中");

        // 解約月（2027-01）自体と未確定だけの月（2027-05）は含めない。
        assertEquals(List.of("2027-02", "2027-03", "2027-04"),
                workRecordMapper.selectSettledMonthsAfterForTenant(contract.getId(), "2027-01", "default"));
    }

    @Test
    void Bench判定は解約日まで数え解約日の翌日から候補になる() {
        Contract contract = seedContract("解約", LocalDate.of(2026, 4, 1), LocalDate.of(2027, 1, 31));

        assertEquals(1L, contractMapper.countCancelledInPeriodByEngineerForTenant(
                contract.getEngineerId(), "default", LocalDate.of(2026, 12, 14)));
        assertEquals(1L, contractMapper.countCancelledInPeriodByEngineerForTenant(
                contract.getEngineerId(), "default", LocalDate.of(2027, 1, 31)));
        assertEquals(0L, contractMapper.countCancelledInPeriodByEngineerForTenant(
                contract.getEngineerId(), "default", LocalDate.of(2027, 2, 1)));

        assertFalse(contractMapper.selectEngineerIdsWithExpiredCancelledContractForTenant(
                "default", LocalDate.of(2027, 1, 31)).contains(contract.getEngineerId()));
        assertTrue(contractMapper.selectEngineerIdsWithExpiredCancelledContractForTenant(
                "default", LocalDate.of(2027, 2, 1)).contains(contract.getEngineerId()));
    }

    private boolean gridContains(String workMonth, Long contractId) {
        String monthEnd = java.time.YearMonth.parse(workMonth).atEndOfMonth().toString();
        return workRecordMapper.selectMonthlyGrid(workMonth, monthEnd, "default").stream()
                .anyMatch(row -> contractId.equals(row.getContractId()));
    }

    private Contract seedContract(String status, LocalDate startDate, LocalDate endDate) {
        sequence++;
        Engineer engineer = new Engineer();
        engineer.setFullName("解約勤怠要員" + sequence);
        engineer.setEmploymentType("正社員");
        engineer.setStatus("稼動中");
        engineer.setTenantId("default");
        engineerMapper.insert(engineer);

        Contract contract = new Contract();
        contract.setContractNo("WR-CANCEL-" + System.nanoTime() + "-" + sequence);
        contract.setEngineerId(engineer.getId());
        contract.setProjectId(project.getId());
        contract.setCustomerId(customer.getId());
        contract.setContractType("準委任");
        contract.setStartDate(startDate);
        contract.setEndDate(endDate);
        contract.setSellingPrice(new BigDecimal("600000"));
        contract.setCostPrice(new BigDecimal("400000"));
        contract.setStatus(status);
        contract.setAcceptanceRequired(Boolean.TRUE);
        contract.setTenantId("default");
        contractMapper.insert(contract);
        return contract;
    }

    private WorkRecord seedRecord(Long contractId, String workMonth, String status) {
        WorkRecord record = new WorkRecord();
        record.setContractId(contractId);
        record.setWorkMonth(workMonth);
        record.setActualHours(new BigDecimal("160"));
        record.setBillingAmount(new BigDecimal("600000"));
        record.setPaymentAmount(new BigDecimal("400000"));
        record.setStatus(status);
        workRecordMapper.insert(record);
        return record;
    }
}
