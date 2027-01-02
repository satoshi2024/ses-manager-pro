package com.ses.service.impl;

import com.ses.dto.accounting.ManagementAccountingSummaryDto;
import com.ses.entity.BpPayment;
import com.ses.entity.Contract;
import com.ses.entity.Customer;
import com.ses.entity.Engineer;
import com.ses.entity.Invoice;
import com.ses.entity.Project;
import com.ses.entity.WorkRecord;
import com.ses.mapper.BpPaymentMapper;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.InvoiceMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.mapper.WorkRecordMapper;
import com.ses.service.BpPaymentService;
import com.ses.service.InvoiceService;
import com.ses.service.ManagementAccountingService;
import com.ses.service.WorkRecordService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.approval.ApprovalOrganizationResolver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #1892: 確定した実績の原価部門が、請求書とBP支払へ引き継がれ、承認の組織になること。
 * #1891: 管理会計を法人で絞っても、確定実績のある月が出ること（本物の mapper の SQL を通す）。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
@Sql("/sql/engineer-schema-h2.sql")
@WithMockUser(username = "admin", roles = "管理者")
class CostCenterInheritanceH2Test {

    private static final String MONTH = "2026-10";
    private static final long ORG_A = 918_921L;
    private static final long ORG_B = 918_922L;
    private static final long CC_A = 918_923L;
    private static final long CC_B = 918_924L;
    private static final long BP_COMPANY = 918_925L;

    @Autowired private InvoiceService invoiceService;
    @Autowired private WorkRecordService workRecordService;
    @Autowired private BpPaymentService bpPaymentService;
    @Autowired private ManagementAccountingService managementAccountingService;
    @Autowired private ApprovalOrganizationResolver resolver;
    @Autowired private InvoiceMapper invoiceMapper;
    @Autowired private BpPaymentMapper bpPaymentMapper;
    @Autowired private WorkRecordMapper workRecordMapper;
    @Autowired private ContractMapper contractMapper;
    @Autowired private CustomerMapper customerMapper;
    @Autowired private ProjectMapper projectMapper;
    @Autowired private EngineerMapper engineerMapper;
    @Autowired private JdbcTemplate jdbc;

    private Customer customer;
    private Project project;
    private int sequence;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        for (long[] row : new long[][]{{ORG_A, CC_A}, {ORG_B, CC_B}}) {
            jdbc.update("INSERT INTO m_organization_unit (id, legal_entity_id, code, name, type, valid_from, status, deleted_flag) "
                    + "VALUES (?, 1, ?, '架空の組織', '事業部', '2020-01-01', '有効', 0)", row[0], "ORG-" + row[0]);
            jdbc.update("INSERT INTO m_cost_center (id, legal_entity_id, code, name, organization_id, valid_from) "
                    + "VALUES (?, 1, ?, '架空の原価部門', ?, '2020-01-01')", row[1], "CC-" + row[1], row[0]);
        }
        jdbc.update("INSERT INTO m_bp_company (id, legal_name, entity_type) VALUES (?, '架空BP株式会社', '法人')", BP_COMPANY);
        customer = new Customer();
        customer.setCompanyName("原価部門の顧客");
        customer.setTenantId("default");
        customer.setLegalEntityId(1L);
        customerMapper.insert(customer);
        project = new Project();
        project.setProjectName("原価部門の案件");
        project.setCustomerId(customer.getId());
        project.setLegalEntityId(1L);
        projectMapper.insert(project);
    }

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void 請求書は実績の原価部門を引き継ぎ承認の組織になる() {
        record(CC_A, "確定");
        record(CC_A, "確定");

        Invoice invoice = invoiceMapper.selectById(invoiceService.generate(customer.getId(), MONTH).getId());

        assertThat(invoice.getCostCenterId()).isEqualTo(CC_A);
        assertThat(resolver.forInvoice(invoice)).isEqualTo(ORG_A);
    }

    @Test
    void 実績の原価部門が分かれる請求書はどれか一つに決めない() {
        record(CC_A, "確定");
        record(CC_B, "確定");

        assertThat(invoiceMapper.selectById(invoiceService.generate(customer.getId(), MONTH).getId()).getCostCenterId()).isNull();
    }

    @Test
    void 原価部門の無い実績が混じる請求書も一つに決めない() {
        record(CC_A, "確定");
        record(null, "確定");

        assertThat(invoiceMapper.selectById(invoiceService.generate(customer.getId(), MONTH).getId()).getCostCenterId()).isNull();
    }

    @Test
    void BP支払は実績の原価部門を引き継ぎ承認の組織になる() {
        WorkRecord record = record(CC_A, "入力中");
        workRecordService.confirmMonth(MONTH);

        BpPayment payment = bpPaymentMapper.selectOne(new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<BpPayment>()
                .eq("work_record_id", record.getId()));
        assertThat(payment.getCostCenterId()).isEqualTo(CC_A);
        assertThat(resolver.forBpPayment(payment)).isEqualTo(ORG_A);

        // 手で足す階層も、指定が無ければ実績の原価部門、指定があればその値
        assertThat(layer(record, 2, null).getCostCenterId()).isEqualTo(CC_A);
        assertThat(layer(record, 3, CC_B).getCostCenterId()).isEqualTo(CC_B);
    }

    @Test
    void 管理会計は法人で絞っても確定実績のある月を出し別の法人には出さない() {
        WorkRecord record = record(CC_A, "確定");
        jdbc.update("INSERT INTO t_monthly_accounting_dimension (work_month, source_type, source_id, organization_id, "
                + "cost_center_id, revenue, cost, snapshot_at) "
                + "VALUES ('2026-10-01', 'work-record', ?, ?, ?, 600000, 400000, CURRENT_TIMESTAMP)",
                record.getId(), ORG_A, CC_A);

        ManagementAccountingSummaryDto all = managementAccountingService.summary(MONTH);
        ManagementAccountingSummaryDto entity = managementAccountingService.summary(MONTH, 1L, null, null, null, null, null);
        assertThat(all.getTotalRevenue()).isEqualByComparingTo("600000");
        assertThat(entity.getTotalRevenue()).isEqualByComparingTo("600000");

        jdbc.update("UPDATE m_customer SET legal_entity_id = 2 WHERE id = ?", customer.getId());
        assertThat(managementAccountingService.summary(MONTH, 1L, null, null, null, null, null).getTotalRevenue())
                .isEqualByComparingTo("0");
    }

    private BpPayment layer(WorkRecord record, int order, Long costCenterId) {
        BpPayment layer = new BpPayment();
        layer.setWorkRecordId(record.getId());
        layer.setLayerOrder(order);
        layer.setBpCompanyId(BP_COMPANY);
        layer.setAmount(new BigDecimal("100000"));
        layer.setCostCenterId(costCenterId);
        return bpPaymentMapper.selectById(bpPaymentService.addLayer(layer).getId());
    }

    private WorkRecord record(Long costCenterId, String status) {
        sequence++;
        Engineer engineer = new Engineer();
        engineer.setFullName("原価部門の要員" + sequence);
        engineer.setEmploymentType("BP");
        engineer.setStatus("稼動中");
        engineer.setTenantId("default");
        engineer.setLegalEntityId(1L);
        engineerMapper.insert(engineer);
        jdbc.update("INSERT INTO t_engineer_bp_affiliation (engineer_id, bp_company_id, valid_from) VALUES (?, ?, '2020-01-01')",
                engineer.getId(), BP_COMPANY);
        Contract contract = new Contract();
        contract.setContractNo("CC-1892-" + System.nanoTime() + "-" + sequence);
        contract.setEngineerId(engineer.getId());
        contract.setProjectId(project.getId());
        contract.setCustomerId(customer.getId());
        contract.setLegalEntityId(1L);
        contract.setContractType("準委任");
        contract.setStartDate(LocalDate.of(2026, 4, 1));
        contract.setEndDate(LocalDate.of(2027, 3, 31));
        contract.setSellingPrice(new BigDecimal("600000"));
        contract.setCostPrice(new BigDecimal("400000"));
        contract.setStatus("稼動中");
        contract.setAcceptanceRequired(Boolean.FALSE);
        contract.setAcceptanceExemptionReason("架空");
        contract.setTenantId("default");
        contractMapper.insert(contract);
        WorkRecord record = new WorkRecord();
        record.setContractId(contract.getId());
        record.setWorkMonth(MONTH);
        record.setActualHours(new BigDecimal("160"));
        record.setBillingAmount(new BigDecimal("600000"));
        record.setPaymentAmount(new BigDecimal("400000"));
        record.setStatus(status);
        record.setOrganizationId(ORG_A);
        record.setCostCenterId(costCenterId);
        record.setAccountingDimensionFrozen(1);
        workRecordMapper.insert(record);
        return record;
    }
}
