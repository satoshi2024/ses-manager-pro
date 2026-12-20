package com.ses.service.impl;

import com.lowagie.text.pdf.PdfReader;
import com.ses.config.PdfProperties;
import com.ses.entity.Contract;
import com.ses.entity.Customer;
import com.ses.entity.Engineer;
import com.ses.entity.Project;
import com.ses.entity.WorkRecord;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.mapper.WorkRecordDailyMapper;
import com.ses.mapper.WorkRecordMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.beans.factory.ObjectProvider;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/**
 * 作業報告書PDF（#823）: 共通レイアウトと文書台帳の検索3項目
 * （amount=billingAmount・transactionDate=対象月末・counterparty=顧客）。
 * 支払額・BP名が客先提出物に出ないことも確かめる。
 */
class TimesheetPdfServiceImplTest {

    @BeforeEach
    void bindTenant() {
        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId("default");
    }

    @AfterEach
    void clearTenant() {
        com.ses.service.accounting.AccountingTenantContextHolder.clear();
    }

    @Test
    void generate_台帳3項目が入り支払額やBP名が出ないこと() throws Exception {
        WorkRecord record = new WorkRecord();
        record.setId(5L);
        record.setContractId(9L);
        record.setWorkMonth("2026-11");
        record.setActualHours(new BigDecimal("160.25"));
        record.setBillingAmount(new BigDecimal("900000"));
        record.setPaymentAmount(new BigDecimal("777777"));
        record.setUpdatedAt(java.time.LocalDateTime.of(2026, 12, 20, 10, 0));

        Contract contract = new Contract();
        contract.setId(9L);
        contract.setEngineerId(2L);
        contract.setProjectId(3L);
        contract.setCustomerId(1L);
        contract.setLegalEntityId(500L);
        contract.setCostPrice(new BigDecimal("666666"));

        Engineer engineer = new Engineer();
        engineer.setFullName("山田太郎");
        Project project = new Project();
        project.setProjectName("金融システム開発");
        Customer customer = new Customer();
        customer.setCompanyName("株式会社テスト商事");

        WorkRecordMapper workRecordMapper = Mockito.mock(WorkRecordMapper.class);
        when(workRecordMapper.selectByIdForTenant(eq(5L), any())).thenReturn(record);
        ContractMapper contractMapper = Mockito.mock(ContractMapper.class);
        when(contractMapper.selectByIdForTenant(eq(9L), any())).thenReturn(contract);
        EngineerMapper engineerMapper = Mockito.mock(EngineerMapper.class);
        when(engineerMapper.selectByIdForTenant(eq(2L), any())).thenReturn(engineer);
        ProjectMapper projectMapper = Mockito.mock(ProjectMapper.class);
        when(projectMapper.selectByIdForTenant(eq(3L), any())).thenReturn(project);
        CustomerMapper customerMapper = Mockito.mock(CustomerMapper.class);
        when(customerMapper.selectByIdForTenant(eq(1L), any())).thenReturn(customer);
        WorkRecordDailyMapper dailyMapper = Mockito.mock(WorkRecordDailyMapper.class);
        when(dailyMapper.selectList(any())).thenReturn(List.of());

        ObjectProvider<com.ses.service.DocumentService> provider = Mockito.mock(ObjectProvider.class);
        com.ses.service.DocumentService docService = Mockito.mock(com.ses.service.DocumentService.class);
        when(provider.getIfAvailable()).thenReturn(docService);

        TimesheetPdfServiceImpl service = new TimesheetPdfServiceImpl(
                workRecordMapper, dailyMapper, contractMapper, engineerMapper, projectMapper,
                customerMapper, new com.ses.common.util.PdfFontUtils(new PdfProperties()), provider);

        byte[] bytes = service.generate(5L);
        PdfReader reader = new PdfReader(bytes);
        try {
            String text = new com.lowagie.text.pdf.parser.PdfTextExtractor(reader).getTextFromPage(1);
            assertTrue(text.contains("作業報告書"), text);
            assertTrue(text.contains("株式会社テスト商事"), text);
            assertTrue(text.contains("160.25h"), text);
            assertFalse(text.contains("777,777"), "支払額が出ないこと: " + text);
            assertFalse(text.contains("666,666"), "原価が出ないこと: " + text);
            assertFalse(text.contains("BP"), text);
        } finally {
            reader.close();
        }

        ArgumentCaptor<com.ses.dto.document.DocumentRegisterRequest> captor =
                ArgumentCaptor.forClass(com.ses.dto.document.DocumentRegisterRequest.class);
        Mockito.verify(docService).registerGenerated(captor.capture(), any());
        assertEquals(new BigDecimal("900000"), captor.getValue().getAmount());
        assertEquals(LocalDate.of(2026, 11, 30), captor.getValue().getTransactionDate());
        assertEquals(1L, captor.getValue().getCounterpartyId());
        assertEquals("株式会社テスト商事", captor.getValue().getCounterpartyNameSnapshot());
    }
}
