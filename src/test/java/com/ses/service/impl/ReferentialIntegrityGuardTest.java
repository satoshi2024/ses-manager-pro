package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.entity.*;
import com.ses.service.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
@Sql(scripts = "/sql/engineer-schema-h2.sql")
@com.ses.test.EnableDefaultTenantTestContext
class ReferentialIntegrityGuardTest {

    @Autowired private EngineerService engineerService;
    @Autowired private CustomerService customerService;
    @Autowired private ProjectService projectService;
    @Autowired private ContractService contractService;
    @Autowired private ProposalService proposalService;
    @Autowired private InvoiceService invoiceService;
    @Autowired private WorkRecordService workRecordService;
    @Autowired private JdbcTemplate jdbcTemplate;

    private Engineer createEngineer() {
        Engineer e = new Engineer();
        e.setFullName("Test Engineer");
        e.setEmploymentType("正社員");
        e.setStatus("待機中");
        engineerService.save(e);
        return e;
    }

    private Customer createCustomer() {
        Customer c = new Customer();
        c.setCompanyName("Test Customer");
        customerService.save(c);
        return c;
    }

    private Project createProject(Long customerId) {
        Project p = new Project();
        p.setProjectName("Test Project");
        p.setCustomerId(customerId);
        projectService.save(p);
        return p;
    }

    private Contract createContract(Long engineerId, Long projectId, Long customerId, String status) {
        Contract c = new Contract();
        c.setEngineerId(engineerId);
        c.setProjectId(projectId);
        c.setCustomerId(customerId);
        c.setStatus(status);
        c.setStartDate(LocalDate.now());
        contractService.saveWithBusinessRules(c);
        // saveWithBusinessRules は新規契約を常に準備中で作成するため、テストが意図する状態を直接反映する。
        if (!"準備中".equals(status)) {
            jdbcTemplate.update("UPDATE t_contract SET status = ? WHERE id = ?", status, c.getId());
            c.setStatus(status);
        }
        return c;
    }

    private Proposal createProposal(Long engineerId, Long projectId, String status) {
        Proposal p = new Proposal();
        p.setEngineerId(engineerId);
        p.setProjectId(projectId);
        p.setProposedAt(java.time.LocalDateTime.now());
        proposalService.save(p);

        if (status != null && !"書類選考中".equals(status)) {
            proposalService.changeStatus(p.getId(), status);
            p.setStatus(status);
        } else if (status != null) {
            p.setStatus(status);
        }
        return p;
    }

    private Invoice createInvoice(Long customerId, boolean deleted) {
        Invoice i = new Invoice();
        i.setInvoiceNo("INV-202607-0001");
        i.setCustomerId(customerId);
        i.setBillingMonth("2026-07");
        i.setStatus("未請求");
        i.setSubtotal(new java.math.BigDecimal("10000"));
        i.setTax(new java.math.BigDecimal("1000"));
        i.setTotal(new java.math.BigDecimal("11000"));
        invoiceService.save(i);
        if (deleted) {
            invoiceService.removeById(i.getId());
        }
        return i;
    }

    private WorkRecord createWorkRecord(Long contractId) {
        WorkRecord w = new WorkRecord();
        w.setContractId(contractId);
        w.setWorkMonth("2026-07");
        w.setActualHours(new java.math.BigDecimal("150"));
        workRecordService.save(w);
        return w;
    }

    // --- Engineer Tests ---
    @Test
    void engineerGuard_activeContract() {
        Engineer e = createEngineer();
        Customer c = createCustomer();
        Project p = createProject(c.getId());
        createContract(e.getId(), p.getId(), c.getId(), "稼動中");

        BusinessException ex = assertThrows(BusinessException.class, () -> engineerService.removeById(e.getId()));
        assertEquals("error.engineer.delete.activeContract", ex.getMessage());
        assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM t_engineer WHERE id = ? AND deleted_flag = 0", Integer.class, e.getId()));
    }

    @Test
    void engineerGuard_completedContractOnly() {
        Engineer e = createEngineer();
        Customer c = createCustomer();
        Project p = createProject(c.getId());
        createContract(e.getId(), p.getId(), c.getId(), "終了");

        assertTrue(engineerService.removeById(e.getId()));
        assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM t_engineer WHERE id = ? AND deleted_flag = 0", Integer.class, e.getId()));
    }

    @Test
    void engineerGuard_openProposal() {
        Engineer e = createEngineer();
        Customer c = createCustomer();
        Project p = createProject(c.getId());
        createProposal(e.getId(), p.getId(), "書類選考中");

        BusinessException ex = assertThrows(BusinessException.class, () -> engineerService.removeById(e.getId()));
        assertEquals("error.engineer.delete.activeProposal", ex.getMessage());
    }

    @Test
    void engineerGuard_rejectedProposalOnly() {
        Engineer e = createEngineer();
        Customer c = createCustomer();
        Project p = createProject(c.getId());
        createProposal(e.getId(), p.getId(), "見送り");

        assertTrue(engineerService.removeById(e.getId()));
    }

    // --- Customer Tests ---
    @Test
    void customerGuard_hasProject() {
        Customer c = createCustomer();
        createProject(c.getId());

        BusinessException ex = assertThrows(BusinessException.class, () -> customerService.removeById(c.getId()));
        assertTrue(ex.getMessage().contains("error.customer.delete.hasProjects"));
    }

    /** #1594: 商機が残る顧客は削除できず、商機を削除した後は削除できる。 */
    @Test
    void customerGuard_hasOpportunity() {
        Customer c = createCustomer();
        jdbcTemplate.update("INSERT INTO t_opportunity (customer_id, legal_entity_id, title, stage) "
                + "VALUES (?, 1, '削除ガードの商機', '見込')", c.getId());

        BusinessException ex = assertThrows(BusinessException.class, () -> customerService.removeById(c.getId()));
        assertTrue(ex.getMessage().contains("error.customer.delete.hasOpportunities"));

        jdbcTemplate.update("UPDATE t_opportunity SET deleted_flag = 1 WHERE customer_id = ?", c.getId());
        assertTrue(customerService.removeById(c.getId()));
    }

    @Test
    void customerGuard_deletedInvoiceOnly() {
        Customer c = createCustomer();
        createInvoice(c.getId(), true);

        assertTrue(customerService.removeById(c.getId()));
    }

    @Test
    void customerGuard_noRelations() {
        Customer c = createCustomer();
        assertTrue(customerService.removeById(c.getId()));
    }

    // --- Project Tests ---
    @Test
    void projectGuard_hasContract() {
        Engineer e = createEngineer();
        Customer c = createCustomer();
        Project p = createProject(c.getId());
        createContract(e.getId(), p.getId(), c.getId(), "終了");

        BusinessException ex = assertThrows(BusinessException.class, () -> projectService.removeById(p.getId()));
        assertEquals("error.project.delete.hasContract", ex.getMessage());
    }

    // --- Contract Tests ---
    @Test
    void contractGuard_hasWorkRecord() {
        Engineer e = createEngineer();
        Customer c = createCustomer();
        Project p = createProject(c.getId());
        Contract contract = createContract(e.getId(), p.getId(), c.getId(), "終了");
        createWorkRecord(contract.getId());

        BusinessException ex = assertThrows(BusinessException.class, () -> contractService.removeById(contract.getId()));
        assertEquals("error.contract.hasWorkRecord", ex.getMessage());
    }

    @Test
    void contractGuard_isActive() {
        Engineer e = createEngineer();
        Customer c = createCustomer();
        Project p = createProject(c.getId());
        Contract contract = createContract(e.getId(), p.getId(), c.getId(), "稼動中");

        BusinessException ex = assertThrows(BusinessException.class, () -> contractService.removeById(contract.getId()));
        assertEquals("error.contract.activeDelete", ex.getMessage());
    }

    @Test
    void contractGuard_completedAndNoWorkRecord() {
        Engineer e = createEngineer();
        Customer c = createCustomer();
        Project p = createProject(c.getId());
        Contract contract = createContract(e.getId(), p.getId(), c.getId(), "終了");

        assertTrue(contractService.removeById(contract.getId()));
    }
}
