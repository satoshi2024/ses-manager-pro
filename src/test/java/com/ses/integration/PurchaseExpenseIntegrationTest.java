package com.ses.integration;

import com.ses.common.exception.BusinessException;
import com.ses.dto.accounting.IntegrationTokensDto;
import com.ses.entity.*;
import com.ses.mapper.BpBankAccountMapper;
import com.ses.mapper.BpCompanyMapper;
import com.ses.mapper.BpPaymentMapper;
import com.ses.mapper.EngineerAccountLinkMapper;
import com.ses.mapper.SystemConfigMapper;
import com.ses.mapper.WorkRecordMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.accounting.AccountingTimezoneResolver;
import com.ses.service.accounting.PurchaseExpensePaymentIntegrationService;
import com.ses.service.integration.ExternalMappingService;
import com.ses.service.integration.IntegrationConnectionService;
import com.ses.service.integration.IntegrationJobService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class PurchaseExpenseIntegrationTest {

    @Autowired
    private PurchaseExpensePaymentIntegrationService purchaseIntegrationService;

    @Autowired
    private IntegrationConnectionService connectionService;

    @Autowired
    private ExternalMappingService mappingService;

    @Autowired
    private IntegrationJobService jobService;

    @Autowired
    private BpCompanyMapper bpCompanyMapper;

    @Autowired
    private BpBankAccountMapper bpBankAccountMapper;

    @Autowired
    private BpPaymentMapper bpPaymentMapper;

    @Autowired
    private EngineerAccountLinkMapper engineerAccountLinkMapper;

    @Autowired
    private WorkRecordMapper workRecordMapper;

    @Autowired
    private com.ses.mapper.ContractMapper contractMapper;

    @Autowired
    private com.ses.mapper.ExpenseRequestMapper expenseRequestMapper;

    @Autowired
    private SystemConfigMapper systemConfigMapper;

    @Autowired
    private com.ses.mapper.MonthlyClosingMapper monthlyClosingMapper;

    @Autowired
    private AccountingTimezoneResolver timezoneResolver;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private RestTemplate restTemplate;

    private MockRestServiceServer mockServer;
    private IntegrationConnection connection;
    private BpCompany bpCompany;
    private BpPayment bpPayment;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        // V163後の明示的Engineer ownershipを既存seed engineerにも設定する。
        ensureCanonicalOwnerRows();
        jdbcTemplate.update("UPDATE sys_user SET tenant_id = 'default', deleted_flag = 0, status = 1 WHERE id = 1");
        jdbcTemplate.update("UPDATE t_engineer SET tenant_id = 'default', deleted_flag = 0 WHERE id = 1");
        mockServer = MockRestServiceServer.bindTo(restTemplate).ignoreExpectOrder(true).build();
        engineerAccountLinkMapper.delete(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<EngineerAccountLink>()
                .eq(EngineerAccountLink::getEngineerId, 1L)
                .or()
                .eq(EngineerAccountLink::getSysUserId, 1L));
        EngineerAccountLink ownerLink = new EngineerAccountLink();
        ownerLink.setEngineerId(1L);
        ownerLink.setSysUserId(1L);
        ownerLink.setTenantId("default");
        engineerAccountLinkMapper.insert(ownerLink);

        connection = connectionService.getOrCreateConnection("default", null, "freee", "accounting");
        IntegrationTokensDto tokens = IntegrationTokensDto.builder()
                .accessToken("test-token-bp-001")
                .refreshToken("test-refresh-bp-001")
                .tokenType("Bearer")
                .expiresIn(3600L)
                .build();
        connectionService.saveTokens(connection.getId(), tokens, 99001L, "BP仕入テスト事業所", 1L);

        // BP会社作成
        bpCompany = BpCompany.builder()
                .tenantId(1L)
                .legalName("テストBPパートナー株式会社-" + UUID.randomUUID().toString().substring(0, 6))
                .entityType("CORPORATE")
                .status("ACTIVE")
                .build();
        bpCompanyMapper.insert(bpCompany);

        // 正常な承認済み口座
        BpBankAccount bankAccount = BpBankAccount.builder()
                .tenantId(1L)
                .bpCompanyId(bpCompany.getId())
                .bankName("みずほ銀行")
                .branchName("丸の内支店")
                .accountType("ORDINARY")
                .encryptedAccountNumber("enc-1234567")
                .maskedLabel("みずほ銀行 ***4567")
                .accountHolder("テストBP")
                .validFrom(LocalDate.of(2026, 1, 1))
                .approvalStatus("APPROVED")
                .build();
        bpBankAccountMapper.insert(bankAccount);

        // 契約 & 工数レコード作成
        Contract contract = new Contract();
        contract.setContractNo("CON-BP-" + UUID.randomUUID().toString().substring(0, 8));
        contract.setEngineerId(1L);
        contract.setProjectId(1L);
        contract.setCustomerId(1L);
        contract.setTenantId("default");
        // NF09: BP仕入ジョブの法人は工数実績→契約の法人から決まる
        contract.setLegalEntityId(1L);
        contract.setContractType("準委任");
        contract.setStatus("稼動中");
        contract.setStartDate(LocalDate.of(2026, 1, 1));
        contract.setEndDate(LocalDate.of(2026, 12, 31));
        contract.setSellingPrice(new BigDecimal("900000"));
        contract.setCostPrice(new BigDecimal("800000"));
        contractMapper.insert(contract);

        WorkRecord wr = new WorkRecord();
        wr.setContractId(contract.getId());
        wr.setWorkMonth("2026-08");
        wr.setActualHours(new BigDecimal("160.00"));
        workRecordMapper.insert(wr);

        // BP支払作成
        bpPayment = new BpPayment();
        bpPayment.setWorkRecordId(wr.getId());
        bpPayment.setBpCompanyId(bpCompany.getId());
        bpPayment.setPayeeCompanyName(bpCompany.getLegalName());
        bpPayment.setAmount(new BigDecimal("800000"));
        bpPayment.setStatus("未払");
        bpPaymentMapper.insert(bpPayment);

        // マッピング登録・検証
        ExternalMapping partnerMap = new ExternalMapping();
        partnerMap.setConnectionId(connection.getId());
        partnerMap.setObjectType("BP_PARTNER");
        partnerMap.setInternalCode("BP-" + bpCompany.getId());
        partnerMap.setExternalId("3001");
        partnerMap.setExternalCode("テストBP取引先");
        mappingService.saveOrUpdateMapping(partnerMap);
        ExternalMapping savedPartner = mappingService.getMapping(connection.getId(), "BP_PARTNER", "BP-" + bpCompany.getId());
        mappingService.verifyMapping(savedPartner.getId(), "{\"verified\":true}");

        ExternalMapping purchaseMap = new ExternalMapping();
        purchaseMap.setConnectionId(connection.getId());
        purchaseMap.setObjectType("ACCOUNT_PURCHASE");
        purchaseMap.setInternalCode("PURCHASE_DEFAULT");
        purchaseMap.setExternalId("4001");
        purchaseMap.setExternalCode("外注費");
        mappingService.saveOrUpdateMapping(purchaseMap);
        ExternalMapping savedPurchase = mappingService.getMapping(connection.getId(), "ACCOUNT_PURCHASE", "PURCHASE_DEFAULT");
        mappingService.verifyMapping(savedPurchase.getId(), "{\"verified\":true}");

        ExternalMapping taxMap = new ExternalMapping();
        taxMap.setConnectionId(connection.getId());
        taxMap.setObjectType("TAX_PURCHASE_10");
        taxMap.setInternalCode("TAX_PURCHASE_10");
        taxMap.setExternalId("41");
        taxMap.setExternalCode("課税仕入10%");
        mappingService.saveOrUpdateMapping(taxMap);
        ExternalMapping savedTax = mappingService.getMapping(connection.getId(), "TAX_PURCHASE_10", "TAX_PURCHASE_10");
        mappingService.verifyMapping(savedTax.getId(), "{\"verified\":true}");
    }

    /** 共有H2の別コンテキストでseed行が削除されても、固定IDに依存する既存テストの所有者を復元する。 */
     private void ensureCanonicalOwnerRows() {
         Integer customerCount = jdbcTemplate.queryForObject(
                 "SELECT COUNT(*) FROM m_customer WHERE id = 1", Integer.class);
         if (customerCount == null || customerCount == 0) {
             jdbcTemplate.update("INSERT INTO m_customer "
                             + "(id, company_name, tenant_id, deleted_flag) "
                             + "VALUES (1, '会計連携テスト顧客', 'default', 0)");
         } else {
             jdbcTemplate.update("UPDATE m_customer SET tenant_id = 'default', deleted_flag = 0 WHERE id = 1");
         }
        Integer userCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM sys_user WHERE id = 1", Integer.class);
        if (userCount == null || userCount == 0) {
            String username = "purchase-owner-" + UUID.randomUUID();
            jdbcTemplate.update("INSERT INTO sys_user "
                            + "(id, username, password, real_name, role, tenant_id, status, deleted_flag) "
                            + "VALUES (1, ?, 'x', '会計連携テスト所有者', '管理者', 'default', 1, 0)",
                    username);
        } else {
            jdbcTemplate.update("UPDATE sys_user SET tenant_id = 'default', deleted_flag = 0, status = 1 WHERE id = 1");
        }
        Integer engineerCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_engineer WHERE id = 1", Integer.class);
        if (engineerCount == null || engineerCount == 0) {
            jdbcTemplate.update("INSERT INTO t_engineer "
                            + "(id, full_name, employment_type, status, tenant_id, legal_entity_id, created_by, deleted_flag) "
                            + "VALUES (1, '会計連携テスト要員', '正社員', 'Bench', 'default', 1, 1, 0)");
        } else {
            // NF09: 要員経費ジョブの法人は要員の法人から決まる。既存値は上書きしない
            jdbcTemplate.update("UPDATE t_engineer SET tenant_id = 'default', deleted_flag = 0, "
                    + "legal_entity_id = COALESCE(legal_entity_id, 1) WHERE id = 1");
        }
        Integer projectCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_project WHERE id = 1", Integer.class);
        if (projectCount == null || projectCount == 0) {
            jdbcTemplate.update("INSERT INTO t_project "
                            + "(id, project_name, customer_id, commercial_flow, status, created_by, deleted_flag) "
                            + "VALUES (1, '金融系基盤システム移行', 1, '元請け', '募集中', 1, 0)");
        } else {
            jdbcTemplate.update("UPDATE t_project SET customer_id = 1, created_by = 1, deleted_flag = 0 WHERE id = 1");
        }
    }

    @AfterEach
    void clearTenantContext() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    @DisplayName("口座変更未承認ガード: 口座変更申請がPENDINGのBP会社への支払連携は拒否される")
    void triggerBpPurchaseSync_pendingBankAccountChange_rejected() {
        // PENDINGの口座変更申請を追加
        BpBankAccount pendingAccount = BpBankAccount.builder()
                .tenantId(1L)
                .bpCompanyId(bpCompany.getId())
                .bankName("三菱UFJ銀行")
                .branchName("本店")
                .accountType("ORDINARY")
                .encryptedAccountNumber("enc-9999999")
                .maskedLabel("三菱UFJ銀行 ***9999")
                .accountHolder("テストBP新口座")
                .validFrom(LocalDate.of(2026, 8, 1))
                .approvalStatus("PENDING")
                .build();
        bpBankAccountMapper.insert(pendingAccount);

        assertThatThrownBy(() -> purchaseIntegrationService.triggerBpPurchaseSync(bpPayment.getId(), 1L))
                .isInstanceOf(BusinessException.class)
                .hasMessage("error.accounting.bpBankAccountPending");
    }

    @Test
    @DisplayName("BP仕入連携成功: 税込金額でfreee APIへ送信されSUCCEEDEDとexternalIdが記録される (#1565)")
    void processBpPurchaseJob_success() {
        IntegrationJob job = purchaseIntegrationService.triggerBpPurchaseSync(bpPayment.getId(), 1L);
        assertThat(job.getStatus()).isEqualTo("PENDING");
        // 税抜800,000円のBP支払は税込880,000円で送る。税抜・税もsnapshotに残す
        assertThat(job.getPayloadSnapshot()).contains("\"amount\":880000")
                .contains("\"taxExclusiveAmount\":800000")
                .contains("\"taxAmount\":80000");

        String responseJson = "{\"deal\": {\"id\": 88888, \"company_id\": 99001, \"amount\": 880000, \"status\": \"unsettled\"}}";
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Freee-Request-ID", "req-bp-success-001");

        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(responseJson, MediaType.APPLICATION_JSON).headers(headers));

        purchaseIntegrationService.processBpPurchaseJob(job.getId());

        mockServer.verify();
        IntegrationJob updated = jobService.getById(job.getId());
        assertThat(updated.getStatus()).isEqualTo("SUCCEEDED");
        assertThat(updated.getExternalId()).isEqualTo("88888");
        assertThat(updated.getProviderRequestId()).isEqualTo("req-bp-success-001");
    }

    @Test
    @DisplayName("支払実績同期成功: 外部決済情報の金額・日付が一致した場合に内部BpPaymentが支払済に更新される")
    void processPaymentSyncJob_matchingAmount_updatesPaid() {
        // 先に仕入連携完了Jobを記録
        IntegrationJob purchaseJob = purchaseIntegrationService.triggerBpPurchaseSync(bpPayment.getId(), 1L);
        jobService.claimJob(purchaseJob.getId());
        jobService.markSucceeded(purchaseJob.getId(), "88899", "req-bp-99", "仕入登録完了");

        // 決済情報同期トリガー
        IntegrationJob syncJob = purchaseIntegrationService.triggerPaymentSync(bpPayment.getId(), 1L);

        // freee決済情報 (税込880,000円, 決済日2026-08-25)。照合額も税込 (#1565)
        assertThat(syncJob.getPayloadSnapshot()).contains("\"expectedAmount\":880000");
        String paymentsResponseJson = "{\"deal\": {\"id\": 88899, \"amount\": 880000, \"status\": \"settled\", \"payments\": [{\"id\": 5501, \"date\": \"2026-08-25\", \"amount\": 880000, \"from_walletable_id\": 101}]}}";

        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals/88899?company_id=99001"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(paymentsResponseJson, MediaType.APPLICATION_JSON));

        purchaseIntegrationService.processPaymentSyncJob(syncJob.getId());

        mockServer.verify();
        IntegrationJob updatedSync = jobService.getById(syncJob.getId());
        assertThat(updatedSync.getStatus()).isEqualTo("SUCCEEDED");

        // 内部 BpPayment のステータスが「支払済」かつ paidDate がセットされていること
        BpPayment updatedPayment = bpPaymentMapper.selectById(bpPayment.getId());
        assertThat(updatedPayment.getStatus()).isEqualTo("支払済");
        assertThat(updatedPayment.getPaidDate()).isEqualTo(LocalDate.of(2026, 8, 25));
    }

    @Test
    @DisplayName("支払実績同期ガード: 外部決済金額が不一致の場合は内部paidへ更新せずFAILED")
    void processPaymentSyncJob_amountMismatch_rejected() {
        IntegrationJob purchaseJob = purchaseIntegrationService.triggerBpPurchaseSync(bpPayment.getId(), 1L);
        jobService.claimJob(purchaseJob.getId());
        jobService.markSucceeded(purchaseJob.getId(), "88900", "req-bp-100", "仕入登録完了");

        IntegrationJob syncJob = purchaseIntegrationService.triggerPaymentSync(bpPayment.getId(), 1L);

        // 外部決済金額が税込880,000円から1円違う場合も不一致にする (#1565)
        String paymentsResponseJson = "{\"deal\": {\"id\": 88900, \"amount\": 879999, \"status\": \"settled\", \"payments\": [{\"id\": 5502, \"date\": \"2026-08-25\", \"amount\": 879999, \"from_walletable_id\": 101}]}}";

        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals/88900?company_id=99001"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(paymentsResponseJson, MediaType.APPLICATION_JSON));

        purchaseIntegrationService.processPaymentSyncJob(syncJob.getId());

        mockServer.verify();
        IntegrationJob updatedSync = jobService.getById(syncJob.getId());
        assertThat(updatedSync.getStatus()).isEqualTo("FAILED");
        assertThat(updatedSync.getErrorCode()).isIn("PAYMENT_AMOUNT_MISMATCH", "AMOUNT_MISMATCH");
        assertThat(updatedSync.getErrorMessageSafe())
                .isEqualTo("error.accounting.paymentSyncAmountMismatch");

        // 内部 BpPayment は「未払」のままであること
        BpPayment notUpdated = bpPaymentMapper.selectById(bpPayment.getId());
        assertThat(notUpdated.getStatus()).isEqualTo("未払");
        assertThat(notUpdated.getPaidDate()).isNull();
    }

    @Test
    @DisplayName("BP支払適格性ガード: 未承認・下書き状態のBP支払レコードは連携拒否される")
    void triggerBpPurchaseSync_unapprovedStatus_rejected() {
        WorkRecord unapprovedWr = new WorkRecord();
        // BP支払は工数実績→契約→顧客のownershipでtenantが決まるため、現在tenantの契約に紐づける
        unapprovedWr.setContractId(workRecordMapper.selectById(bpPayment.getWorkRecordId()).getContractId());
        unapprovedWr.setWorkMonth("2026-09"); // 契約×月は一意のため、setUpの工数実績（2026-08）と別の月にする
        unapprovedWr.setActualHours(new BigDecimal("160.00"));
        workRecordMapper.insert(unapprovedWr);

        BpPayment unapproved = new BpPayment();
        unapproved.setBpCompanyId(bpCompany.getId());
        unapproved.setWorkRecordId(unapprovedWr.getId());
        unapproved.setAmount(new BigDecimal("500000"));
        unapproved.setStatus("下書き"); // 未承認
        bpPaymentMapper.insert(unapproved);

        assertThatThrownBy(() -> purchaseIntegrationService.triggerBpPurchaseSync(unapproved.getId(), 1L))
                .isInstanceOf(BusinessException.class)
                .hasMessage("error.accounting.bpPaymentNotSendable");
    }

    @Test
    @DisplayName("支払実績同期ガード: 外部取引ID (dealId) が不一致の場合は内部paidへ更新せずFAILED")
    void processPaymentSyncJob_dealIdMismatch_rejected() {
        IntegrationJob purchaseJob = purchaseIntegrationService.triggerBpPurchaseSync(bpPayment.getId(), 1L);
        jobService.claimJob(purchaseJob.getId());
        jobService.markSucceeded(purchaseJob.getId(), "88900", "req-bp-100", "仕入登録完了");

        IntegrationJob syncJob = purchaseIntegrationService.triggerPaymentSync(bpPayment.getId(), 1L);

        // 異なる dealId (99999 != 88900)
        String paymentsResponseJson = "{\"deal\": {\"id\": 99999, \"payments\": [{\"id\": 5503, \"date\": \"2026-08-25\", \"amount\": 800000}]}}";

        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals/88900?company_id=99001"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(paymentsResponseJson, MediaType.APPLICATION_JSON));

        purchaseIntegrationService.processPaymentSyncJob(syncJob.getId());

        mockServer.verify();
        IntegrationJob updatedSync = jobService.getById(syncJob.getId());
        assertThat(updatedSync.getStatus()).isEqualTo("FAILED");
        assertThat(updatedSync.getErrorCode()).isEqualTo("DEAL_ID_MISMATCH");
    }

    @Test
    @DisplayName("要員経費連携: 承認済経費申請がfreeeへ送信され、成功時にステータスが会計連携済に更新される")
    void triggerExpenseSync_and_processExpenseJob_success() {
        // マッピング登録
        ExternalMapping expAccount = new ExternalMapping();
        expAccount.setConnectionId(connection.getId());
        expAccount.setObjectType("ACCOUNT_EXPENSE");
        expAccount.setInternalCode("EXPENSE_DEFAULT");
        expAccount.setExternalId("2201");
        mappingService.saveOrUpdateMapping(expAccount);
        mappingService.verifyMapping(mappingService.getMapping(connection.getId(), "ACCOUNT_EXPENSE", "EXPENSE_DEFAULT").getId(), "{\"verified\":true}");

        ExternalMapping taxMap = new ExternalMapping();
        taxMap.setConnectionId(connection.getId());
        taxMap.setObjectType("TAX_PURCHASE_10");
        taxMap.setInternalCode("TAX_PURCHASE_10");
        taxMap.setExternalId("108");
        mappingService.saveOrUpdateMapping(taxMap);
        mappingService.verifyMapping(mappingService.getMapping(connection.getId(), "TAX_PURCHASE_10", "TAX_PURCHASE_10").getId(), "{\"verified\":true}");

        ExpenseRequest exp = new ExpenseRequest();
        exp.setEngineerId(1L);
        exp.setExpenseNo("EX-202608-999");
        exp.setExpenseDate(LocalDate.of(2026, 8, 10));
        exp.setCategory("交通費");
        exp.setAmount(new BigDecimal("12500"));
        exp.setDescription("顧客訪問交通費");
        exp.setStatus("承認済");
        expenseRequestMapper.insert(exp);

        IntegrationJob job = purchaseIntegrationService.triggerExpenseSync(exp.getId(), 1L);
        assertThat(job).isNotNull();
        assertThat(job.getJobType()).isEqualTo("EXPENSE_DEAL_SYNC");

        String responseJson = "{\"deal\": {\"id\": 77711, \"amount\": 12500, \"status\": \"unsettled\"}}";
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(responseJson, MediaType.APPLICATION_JSON));

        purchaseIntegrationService.processExpenseJob(job.getId());

        mockServer.verify();
        IntegrationJob updatedJob = jobService.getById(job.getId());
        assertThat(updatedJob.getStatus()).isEqualTo("SUCCEEDED");
        assertThat(updatedJob.getExternalId()).isEqualTo("77711");

        ExpenseRequest updatedExp = expenseRequestMapper.selectById(exp.getId());
        assertThat(updatedExp.getStatus()).isEqualTo("会計連携済");

        // 手動送信でもfreee取引の作成後に申請者へ通知する（自動送信と同じdedupeKeyで1件）
        Integer notified = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE type = 'EXPENSE_ACCOUNTING_SENT' "
                        + "AND dedupe_key = ? AND recipient_user_id = 1",
                Integer.class, "expense-accounting-sent:" + exp.getId() + "#u1");
        assertThat(notified).isEqualTo(1);
    }

    @Test
    @DisplayName("要員経費連携: 送信が失敗した経費は申請者へ「会計へ連携しました」を通知しない")
    void failedExpenseSend_doesNotNotifyApplicant() {
        ExternalMapping expAccount = new ExternalMapping();
        expAccount.setConnectionId(connection.getId());
        expAccount.setObjectType("ACCOUNT_EXPENSE");
        expAccount.setInternalCode("EXPENSE_DEFAULT");
        expAccount.setExternalId("2201");
        mappingService.saveOrUpdateMapping(expAccount);
        mappingService.verifyMapping(mappingService.getMapping(connection.getId(), "ACCOUNT_EXPENSE", "EXPENSE_DEFAULT").getId(), "{\"verified\":true}");
        ExternalMapping taxMap = new ExternalMapping();
        taxMap.setConnectionId(connection.getId());
        taxMap.setObjectType("TAX_PURCHASE_10");
        taxMap.setInternalCode("TAX_PURCHASE_10");
        taxMap.setExternalId("108");
        mappingService.saveOrUpdateMapping(taxMap);
        mappingService.verifyMapping(mappingService.getMapping(connection.getId(), "TAX_PURCHASE_10", "TAX_PURCHASE_10").getId(), "{\"verified\":true}");

        ExpenseRequest exp = new ExpenseRequest();
        exp.setEngineerId(1L);
        exp.setExpenseNo("EX-202608-997");
        exp.setExpenseDate(LocalDate.of(2026, 8, 12));
        exp.setCategory("交通費");
        exp.setAmount(new BigDecimal("2100"));
        exp.setStatus("承認済");
        expenseRequestMapper.insert(exp);

        IntegrationJob job = purchaseIntegrationService.triggerExpenseSync(exp.getId(), 1L);
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators
                        .withBadRequest().contentType(MediaType.APPLICATION_JSON)
                        .body("{\"status_code\":400,\"errors\":[{\"type\":\"validation\",\"messages\":[\"invalid\"]}]}"));

        purchaseIntegrationService.processExpenseJob(job.getId());

        assertThat(jobService.getById(job.getId()).getStatus()).isEqualTo("FAILED");
        assertThat(expenseRequestMapper.selectById(exp.getId()).getStatus()).isEqualTo("承認済");
        Integer notified = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE type = 'EXPENSE_ACCOUNTING_SENT' AND dedupe_key = ?",
                Integer.class, "expense-accounting-sent:" + exp.getId() + "#u1");
        assertThat(notified).isZero();
    }

    @Test
    @DisplayName("要員経費連携: 経費モジュールが先に会計連携済へ進めていても送信でき、作成済みのfreee取引をFAILEDにしない")
    void expenseAlreadyAdvancedByExpenseModule_sendSucceeds() {
        ExternalMapping expAccount = new ExternalMapping();
        expAccount.setConnectionId(connection.getId());
        expAccount.setObjectType("ACCOUNT_EXPENSE");
        expAccount.setInternalCode("EXPENSE_DEFAULT");
        expAccount.setExternalId("2201");
        mappingService.saveOrUpdateMapping(expAccount);
        mappingService.verifyMapping(mappingService.getMapping(connection.getId(), "ACCOUNT_EXPENSE", "EXPENSE_DEFAULT").getId(), "{\"verified\":true}");
        ExternalMapping taxMap = new ExternalMapping();
        taxMap.setConnectionId(connection.getId());
        taxMap.setObjectType("TAX_PURCHASE_10");
        taxMap.setInternalCode("TAX_PURCHASE_10");
        taxMap.setExternalId("108");
        mappingService.saveOrUpdateMapping(taxMap);
        mappingService.verifyMapping(mappingService.getMapping(connection.getId(), "TAX_PURCHASE_10", "TAX_PURCHASE_10").getId(), "{\"verified\":true}");

        // ExpenseAccountingJobScheduler（mock）が承認直後に会計連携済へ進めた状態
        ExpenseRequest exp = new ExpenseRequest();
        exp.setEngineerId(1L);
        exp.setExpenseNo("EX-202608-998");
        exp.setExpenseDate(LocalDate.of(2026, 8, 11));
        exp.setCategory("交通費");
        exp.setAmount(new BigDecimal("3300"));
        exp.setStatus("会計連携済");
        expenseRequestMapper.insert(exp);

        IntegrationJob job = purchaseIntegrationService.triggerExpenseSync(exp.getId(), 1L);
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"deal\": {\"id\": 77712, \"amount\": 3300, \"status\": \"unsettled\"}}", MediaType.APPLICATION_JSON));

        purchaseIntegrationService.processExpenseJob(job.getId());

        mockServer.verify();
        IntegrationJob updatedJob = jobService.getById(job.getId());
        assertThat(updatedJob.getStatus()).isEqualTo("SUCCEEDED");
        assertThat(updatedJob.getExternalId()).isEqualTo("77712");
        assertThat(expenseRequestMapper.selectById(exp.getId()).getStatus()).isEqualTo("会計連携済");
    }

    @Test
    @DisplayName("月次締めガード: 締め済み月の工数に紐づくBP支払の連携トリガーは拒否される")
    void triggerBpPurchaseSync_closedMonth_rejected() {
        Contract closedContract = new Contract();
        closedContract.setContractNo("CON-CLOSED-" + UUID.randomUUID().toString().substring(0, 8));
        closedContract.setEngineerId(1L);
        closedContract.setProjectId(1L);
        closedContract.setCustomerId(1L);
        // BP支払は工数実績→契約→顧客でtenantが決まる。契約にtenantが無いと、締めの検査より前のBP支払の取得で
        // 見つからず（404）、このテストが締めを検証しなくなる。法人は締めの検査の後で解決されるが、
        // 締めが開いていれば送信できる状態にそろえておく
        closedContract.setTenantId("default");
        closedContract.setLegalEntityId(1L);
        closedContract.setContractType("準委任");
        closedContract.setStatus("稼動中");
        closedContract.setStartDate(LocalDate.of(2025, 1, 1));
        closedContract.setEndDate(LocalDate.of(2025, 12, 31));
        closedContract.setSellingPrice(new BigDecimal("700000"));
        closedContract.setCostPrice(new BigDecimal("600000"));
        contractMapper.insert(closedContract);

        WorkRecord closedWr = new WorkRecord();
        closedWr.setContractId(closedContract.getId());
        closedWr.setWorkMonth("2025-01");
        closedWr.setActualHours(new BigDecimal("160.00"));
        workRecordMapper.insert(closedWr);

        BpPayment closedPayment = new BpPayment();
        closedPayment.setBpCompanyId(bpCompany.getId());
        closedPayment.setWorkRecordId(closedWr.getId());
        closedPayment.setAmount(new BigDecimal("600000"));
        closedPayment.setStatus("未払");
        bpPaymentMapper.insert(closedPayment);

        // 2025-01 を default tenant の締め済みに設定
        monthlyClosingMapper.ensureRow("default", "2025-01");
        var row = monthlyClosingMapper.selectByTenantAndMonth("default", "2025-01");
        if (row.getConfirmedAt() == null) {
            monthlyClosingMapper.confirmCas("default", "2025-01", 1L,
                    java.time.LocalDateTime.of(2025, 2, 1, 0, 0), row.getVersion());
        }

        assertThatThrownBy(() -> purchaseIntegrationService.triggerBpPurchaseSync(closedPayment.getId(), 1L))
                .isInstanceOf(BusinessException.class)
                .hasMessage("error.closing.hardLocked");
        assertThat(jobService.getLatestJob("BP_PAYMENT", closedPayment.getId(), "BP_PURCHASE_SYNC")).isNull();
    }

    @Test
    @DisplayName("BP仕入決定論的日付と経費CAS検証 (R1-P1-08 / design §2.2, §3.2)")
    void bpPurchase_deterministicBusinessDate_and_expenseCas() {
        // 1. BP仕入の決定論的日付: 対象月 (2026-08) の末日 (2026-08-31) に固定されること
        IntegrationJob bpJob = purchaseIntegrationService.triggerBpPurchaseSync(bpPayment.getId(), 1L);
        assertThat(bpJob.getPayloadSnapshot()).contains("\"issueDate\":\"2026-08-31\"");

        // 2. 経費申請の CAS 検証
        ExpenseRequest expense = new ExpenseRequest();
        expense.setExpenseNo("EX-CAS-001");
        expense.setEngineerId(1L);
        expense.setCategory("交通費");
        expense.setAmount(new BigDecimal("15000"));
        expense.setExpenseDate(LocalDate.of(2026, 8, 10));
        expense.setDescription("出張旅費");
        expense.setStatus("承認済");
        expenseRequestMapper.insert(expense);

        // マッピング登録
        ExternalMapping expAccount = new ExternalMapping();
        expAccount.setConnectionId(connection.getId());
        expAccount.setObjectType("ACCOUNT_EXPENSE");
        expAccount.setInternalCode("EXPENSE_DEFAULT");
        expAccount.setExternalId("2003");
        expAccount.setExternalCode("旅費交通費");
        mappingService.saveOrUpdateMapping(expAccount);
        ExternalMapping savedExpAccount = mappingService.getMapping(connection.getId(), "ACCOUNT_EXPENSE", "EXPENSE_DEFAULT");
        mappingService.verifyMapping(savedExpAccount.getId(), "{\"verified\":true}");

        IntegrationJob expJob = purchaseIntegrationService.triggerExpenseSync(expense.getId(), 1L);

        // 外部 API 成功をモック
        String responseJson = "{\"deal\": {\"id\": 889900, \"company_id\": 99001, \"amount\": 15000, \"status\": \"unsettled\"}}";
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Freee-Request-ID", "req-exp-cas-001");
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(responseJson, MediaType.APPLICATION_JSON).headers(headers));

        // シミュレーション: Worker 実行直前に経費ステータスが "下書き" へ変更された (CAS 不一致)
        expense.setStatus("下書き");
        expenseRequestMapper.updateById(expense);

        // Worker 実行
        purchaseIntegrationService.processExpenseJob(expJob.getId());

        // CAS 失敗検知 (CAS_CONFLICT)
        IntegrationJob failedJob = jobService.getById(expJob.getId());
        assertThat(failedJob.getStatus()).isEqualTo("FAILED");
        assertThat(failedJob.getErrorCode()).isEqualTo("CAS_CONFLICT");
        // #1713: 申請状態が変わっていても、作成されたfreee取引IDがジョブに残る
        assertThat(failedJob.getExternalId()).isEqualTo("889900");

        // #1713: 再試行は作成済み取引を採用して再POSTしない（取引は1件のまま）
        mockServer.reset();
        jobService.resetForManualRetry(expJob.getId());
        mockServer.expect(requestTo(org.hamcrest.Matchers.containsString("/api/1/deals?")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deals\": [{\"id\": 889900, \"company_id\": 99001, \"amount\": 15000, "
                        + "\"ref_number\": \"EX-CAS-001\"}]}", MediaType.APPLICATION_JSON));
        purchaseIntegrationService.processExpenseJob(expJob.getId());
        mockServer.verify();
        IntegrationJob retried = jobService.getById(expJob.getId());
        assertThat(retried.getStatus()).isEqualTo("FAILED");
        assertThat(retried.getErrorCode()).isEqualTo("CAS_CONFLICT");
        assertThat(retried.getExternalId()).isEqualTo("889900");
    }


    @Test
    @DisplayName("#1713: BP仕入の金額不一致でもfreee取引IDが残り、再試行しても取引は1件だけ")
    void processBpPurchaseJob_amountMismatch_keepsDealIdAndRetryDoesNotPost() {
        IntegrationJob job = purchaseIntegrationService.triggerBpPurchaseSync(bpPayment.getId(), 1L);
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"deal\": {\"id\": 88890, \"company_id\": 99001, \"amount\": 879999}}",
                        MediaType.APPLICATION_JSON));
        purchaseIntegrationService.processBpPurchaseJob(job.getId());
        mockServer.verify();
        IntegrationJob failed = jobService.getById(job.getId());
        assertThat(failed.getStatus()).isEqualTo("FAILED");
        assertThat(failed.getErrorCode()).isEqualTo("AMOUNT_MISMATCH");
        assertThat(failed.getExternalId()).isEqualTo("88890");

        mockServer.reset();
        jobService.resetForManualRetry(job.getId());
        mockServer.expect(requestTo(org.hamcrest.Matchers.containsString("/api/1/deals?")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deals\": [{\"id\": 88890, \"company_id\": 99001, \"amount\": 879999, "
                        + "\"ref_number\": \"BP-" + bpPayment.getId() + "\"}]}", MediaType.APPLICATION_JSON));
        purchaseIntegrationService.processBpPurchaseJob(job.getId());
        mockServer.verify(); // POSTは期待していない
        IntegrationJob retried = jobService.getById(job.getId());
        assertThat(retried.getStatus()).isEqualTo("FAILED");
        assertThat(retried.getErrorCode()).isEqualTo("EXISTING_DEAL_FOUND");
        assertThat(retried.getExternalId()).isEqualTo("88890");
    }

    /** 経費連携のマッピングと承認済経費を用意する（#1713の各ケース用）。 */
    private ExpenseRequest expenseReadyForSync(String expenseNo, String amount) {
        ExternalMapping expAccount = new ExternalMapping();
        expAccount.setConnectionId(connection.getId());
        expAccount.setObjectType("ACCOUNT_EXPENSE");
        expAccount.setInternalCode("EXPENSE_DEFAULT");
        expAccount.setExternalId("2201");
        mappingService.saveOrUpdateMapping(expAccount);
        mappingService.verifyMapping(mappingService.getMapping(connection.getId(), "ACCOUNT_EXPENSE", "EXPENSE_DEFAULT").getId(), "{\"verified\":true}");
        ExternalMapping taxMap = new ExternalMapping();
        taxMap.setConnectionId(connection.getId());
        taxMap.setObjectType("TAX_PURCHASE_10");
        taxMap.setInternalCode("TAX_PURCHASE_10");
        taxMap.setExternalId("108");
        mappingService.saveOrUpdateMapping(taxMap);
        mappingService.verifyMapping(mappingService.getMapping(connection.getId(), "TAX_PURCHASE_10", "TAX_PURCHASE_10").getId(), "{\"verified\":true}");
        ExpenseRequest exp = new ExpenseRequest();
        exp.setEngineerId(1L);
        exp.setExpenseNo(expenseNo);
        exp.setExpenseDate(LocalDate.of(2026, 8, 10));
        exp.setCategory("交通費");
        exp.setAmount(new BigDecimal(amount));
        exp.setStatus("承認済");
        expenseRequestMapper.insert(exp);
        return exp;
    }

    @Test
    @DisplayName("#1713: 経費の金額不一致でもfreee取引IDがジョブに残る")
    void processExpenseJob_amountMismatch_keepsDealId() {
        ExpenseRequest exp = expenseReadyForSync("EX-1713-AMT", "12500");
        IntegrationJob job = purchaseIntegrationService.triggerExpenseSync(exp.getId(), 1L);
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"deal\": {\"id\": 77721, \"company_id\": 99001, \"amount\": 12499}}",
                        MediaType.APPLICATION_JSON));
        purchaseIntegrationService.processExpenseJob(job.getId());
        mockServer.verify();
        IntegrationJob failed = jobService.getById(job.getId());
        assertThat(failed.getStatus()).isEqualTo("FAILED");
        assertThat(failed.getErrorCode()).isEqualTo("AMOUNT_MISMATCH");
        assertThat(failed.getExternalId()).isEqualTo("77721");
    }

    @Test
    @DisplayName("#1713: 経費の作成後に月が締まっていてもfreee取引IDが残り、再試行しても取引は1件だけ")
    void processExpenseJob_monthClosedAfterCreate_keepsDealIdAndRetryDoesNotPost() {
        ExpenseRequest exp = expenseReadyForSync("EX-1713-CLOSE", "12500");
        IntegrationJob job = purchaseIntegrationService.triggerExpenseSync(exp.getId(), 1L);
        // 送信ジョブ登録後に経費月（2026-08）を締める
        monthlyClosingMapper.ensureRow("default", "2026-08");
        var row = monthlyClosingMapper.selectByTenantAndMonth("default", "2026-08");
        if (row.getConfirmedAt() == null) {
            monthlyClosingMapper.confirmCas("default", "2026-08", 1L,
                    java.time.LocalDateTime.of(2026, 9, 1, 0, 0), row.getVersion());
        }
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"deal\": {\"id\": 77722, \"company_id\": 99001, \"amount\": 12500}}",
                        MediaType.APPLICATION_JSON));
        purchaseIntegrationService.processExpenseJob(job.getId());
        mockServer.verify();
        IntegrationJob failed = jobService.getById(job.getId());
        assertThat(failed.getStatus()).isEqualTo("RETRYABLE");
        assertThat(failed.getErrorCode()).isEqualTo("EXPENSE_JOB_EXCEPTION");
        assertThat(failed.getExternalId()).isEqualTo("77722");

        // 再試行は作成済み取引を採用して再POSTしない（月が締まったままなので再び再試行待ち）
        mockServer.reset();
        jdbcTemplate.update("UPDATE t_integration_job SET next_retry_at = NULL WHERE id = ?", job.getId());
        mockServer.expect(requestTo(org.hamcrest.Matchers.containsString("/api/1/deals?")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deals\": [{\"id\": 77722, \"company_id\": 99001, \"amount\": 12500, "
                        + "\"ref_number\": \"EX-1713-CLOSE\"}]}", MediaType.APPLICATION_JSON));
        purchaseIntegrationService.processExpenseJob(job.getId());
        mockServer.verify(); // POSTは期待していない
        IntegrationJob retried = jobService.getById(job.getId());
        assertThat(retried.getStatus()).isEqualTo("RETRYABLE");
        assertThat(retried.getExternalId()).isEqualTo("77722");
    }

    @Test
    @DisplayName("Snapshot必須・ハッシュ検証: NULL snapshot / 改変 snapshot は外部送信せず fail-closed (R1-P1-07)")
    void worker_snapshotRequiredAndHashVerified() {
        // NULL snapshot (レガシージョブ相当) -> 送信せず FAILED (Worker が内部で claim する)
        IntegrationJob legacy = jobService.createJob(connection.getId(), "BP_PURCHASE_SYNC", "BP_PAYMENT",
                bpPayment.getId(), "BP-LEGACY-SNAP", "hash-legacy");
        purchaseIntegrationService.processBpPurchaseJob(legacy.getId());
        IntegrationJob legacyAfter = jobService.getById(legacy.getId());
        assertThat(legacyAfter.getStatus()).isEqualTo("FAILED");
        assertThat(legacyAfter.getErrorCode()).isEqualTo("LEGACY_SNAPSHOT_MISSING");

        // 改変 snapshot (SHA-256 不一致) -> 送信せず FAILED
        IntegrationJob tampered = jobService.createJob(connection.getId(), "BP_PURCHASE_SYNC", "BP_PAYMENT",
                bpPayment.getId(), "BP-TAMPER-SNAP", "hash-tampered",
                "{\"bpPaymentId\":999,\"amount\":1}", connection.getTenantId(), connection.getLegalEntityId(), null);
        purchaseIntegrationService.processBpPurchaseJob(tampered.getId());
        IntegrationJob tamperedAfter = jobService.getById(tampered.getId());
        assertThat(tamperedAfter.getStatus()).isEqualTo("FAILED");
        assertThat(tamperedAfter.getErrorCode()).isEqualTo("PAYLOAD_HASH_MISMATCH");

        // 経費 Worker も NULL snapshot は fail-closed
        IntegrationJob legacyExp = jobService.createJob(connection.getId(), "EXPENSE_DEAL_SYNC", "EXPENSE_REQUEST",
                999999L, "EX-LEGACY-SNAP", "hash-exp-legacy");
        purchaseIntegrationService.processExpenseJob(legacyExp.getId());
        IntegrationJob legacyExpAfter = jobService.getById(legacyExp.getId());
        assertThat(legacyExpAfter.getStatus()).isEqualTo("FAILED");
        assertThat(legacyExpAfter.getErrorCode()).isEqualTo("LEGACY_SNAPSHOT_MISSING");

        // 外部 API は一切呼ばれていないこと
        mockServer.verify();
    }

    @Test
    @DisplayName("支払Workerはsnapshotのみから外部取引IDと金額を解決する (最新purchase job再読込の全廃) (R1-P1-07)")
    void paymentWorker_usesSnapshotOnly_notLatestJob() throws Exception {
        // 先行する仕入連携ジョブは dealId=88899 で SUCCEEDED 済み (Workerが再読込するならこちらを使う)
        IntegrationJob purchaseJob = purchaseIntegrationService.triggerBpPurchaseSync(bpPayment.getId(), 1L);
        jobService.claimJob(purchaseJob.getId());
        jobService.markSucceeded(purchaseJob.getId(), "88899", "req-bp-snap", "仕入登録完了");

        // snapshot にのみ dealId=77777 / expectedAmount=880000（税込）を保持する PAYMENT_SYNC ジョブ
        String payload = "{\"bpPaymentId\":" + bpPayment.getId() + ",\"externalDealId\":\"77777\",\"expectedAmount\":880000}";
        String hash = java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(payload.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        IntegrationJob syncJob = jobService.createJob(connection.getId(), "PAYMENT_SYNC", "BP_PAYMENT",
                bpPayment.getId(), "PAY-SNAP-ONLY", hash, payload,
                connection.getTenantId(), connection.getLegalEntityId(), null);

        // snapshot の dealId (77777) のみ応答する。最新purchase job (88899) への参照が残っていれば verify で失敗する
        String paymentsResponseJson = "{\"deal\": {\"id\": 77777, \"payments\": [{\"id\": 5503, \"date\": \"2026-08-25\", \"amount\": 880000}]}}";
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals/77777?company_id=99001"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(paymentsResponseJson, MediaType.APPLICATION_JSON));

        purchaseIntegrationService.processPaymentSyncJob(syncJob.getId());

        mockServer.verify();
        IntegrationJob updatedSync = jobService.getById(syncJob.getId());
        assertThat(updatedSync.getStatus()).isEqualTo("SUCCEEDED");
        BpPayment updatedPayment = bpPaymentMapper.selectById(bpPayment.getId());
        assertThat(updatedPayment.getStatus()).isEqualTo("支払済");
    }

    @Test
    @DisplayName("実決済日欠落: payments[].dateが無い場合はissue_date/現在日付へ代用せずPAYMENT_DATE_MISSINGで拒否 (R1-P1-08)")
    void paymentWorker_missingPaymentDate_rejected() throws Exception {
        String payload = "{\"bpPaymentId\":" + bpPayment.getId() + ",\"externalDealId\":\"66611\",\"expectedAmount\":880000}";
        String hash = java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(payload.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        IntegrationJob syncJob = jobService.createJob(connection.getId(), "PAYMENT_SYNC", "BP_PAYMENT",
                bpPayment.getId(), "PAY-PDATE-NULL-1", hash, payload,
                connection.getTenantId(), connection.getLegalEntityId(), null);

        // ケース1: payments[] に date が無い (deal.issue_date はあるが代用しない)
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals/66611?company_id=99001"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deal\": {\"id\": 66611, \"issue_date\": \"2026-08-25\", \"status\": \"settled\", \"payments\": [{\"id\": 6601, \"amount\": 880000}]}}", MediaType.APPLICATION_JSON));
        purchaseIntegrationService.processPaymentSyncJob(syncJob.getId());
        IntegrationJob after = jobService.getById(syncJob.getId());
        assertThat(after.getStatus()).isEqualTo("FAILED");
        assertThat(after.getErrorCode()).isEqualTo("PAYMENT_DATE_MISSING");
        assertThat(bpPaymentMapper.selectById(bpPayment.getId()).getStatus()).isEqualTo("未払");

        // ケース2: payments[] 自体が無い (deal.status=settled でも date 不明)
        mockServer.reset();
        String payload2 = "{\"bpPaymentId\":" + bpPayment.getId() + ",\"externalDealId\":\"66612\",\"expectedAmount\":880000}";
        String hash2 = java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(payload2.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        IntegrationJob syncJob2 = jobService.createJob(connection.getId(), "PAYMENT_SYNC", "BP_PAYMENT",
                bpPayment.getId(), "PAY-PDATE-NULL-2", hash2, payload2,
                connection.getTenantId(), connection.getLegalEntityId(), null);
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals/66612?company_id=99001"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deal\": {\"id\": 66612, \"amount\": 880000, \"status\": \"settled\"}}", MediaType.APPLICATION_JSON));
        purchaseIntegrationService.processPaymentSyncJob(syncJob2.getId());
        IntegrationJob after2 = jobService.getById(syncJob2.getId());
        assertThat(after2.getStatus()).isEqualTo("FAILED");
        assertThat(after2.getErrorCode()).isEqualTo("PAYMENT_DATE_MISSING");
        assertThat(bpPaymentMapper.selectById(bpPayment.getId()).getStatus()).isEqualTo("未払");

        // ケース3: 正常な決済日 (payments[].date あり) -> SUCCEEDED で 支払済
        mockServer.reset();
        String payload3 = "{\"bpPaymentId\":" + bpPayment.getId() + ",\"externalDealId\":\"66613\",\"expectedAmount\":880000}";
        String hash3 = java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(payload3.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        IntegrationJob syncJob3 = jobService.createJob(connection.getId(), "PAYMENT_SYNC", "BP_PAYMENT",
                bpPayment.getId(), "PAY-PDATE-OK-3", hash3, payload3,
                connection.getTenantId(), connection.getLegalEntityId(), null);
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals/66613?company_id=99001"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deal\": {\"id\": 66613, \"status\": \"settled\", \"payments\": [{\"id\": 6603, \"date\": \"2026-08-25\", \"amount\": 880000}]}}", MediaType.APPLICATION_JSON));
        purchaseIntegrationService.processPaymentSyncJob(syncJob3.getId());
        IntegrationJob after3 = jobService.getById(syncJob3.getId());
        assertThat(after3.getStatus()).isEqualTo("SUCCEEDED");
        assertThat(bpPaymentMapper.selectById(bpPayment.getId()).getStatus()).isEqualTo("支払済");
    }
    @Test
    @DisplayName("#1565: 税抜のまま送った古い取引の支払同期は通常の不一致と区別して失敗にする")
    void processPaymentSyncJob_taxExclusiveLegacyDeal_distinguished() {
        IntegrationJob purchaseJob = purchaseIntegrationService.triggerBpPurchaseSync(bpPayment.getId(), 1L);
        jobService.claimJob(purchaseJob.getId());
        jobService.markSucceeded(purchaseJob.getId(), "88901", "req-bp-legacy", "仕入登録完了");

        IntegrationJob syncJob = purchaseIntegrationService.triggerPaymentSync(bpPayment.getId(), 1L);

        // 古い取引は税抜800,000円で決済済み。自動で書き換えず、理由を区別して止める
        String paymentsResponseJson = "{\"deal\": {\"id\": 88901, \"amount\": 800000, \"status\": \"settled\", \"payments\": [{\"id\": 5504, \"date\": \"2026-08-25\", \"amount\": 800000}]}}";
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals/88901?company_id=99001"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(paymentsResponseJson, MediaType.APPLICATION_JSON));

        purchaseIntegrationService.processPaymentSyncJob(syncJob.getId());

        mockServer.verify();
        IntegrationJob updatedSync = jobService.getById(syncJob.getId());
        assertThat(updatedSync.getStatus()).isEqualTo("FAILED");
        assertThat(updatedSync.getErrorCode()).isEqualTo("AMOUNT_MISMATCH");
        assertThat(updatedSync.getErrorMessageSafe())
                .isEqualTo("error.accounting.paymentSyncTaxExclusiveLegacy");
        // #1713: 支払同期の金額不一致でも対象のfreee取引IDがジョブに残る
        assertThat(updatedSync.getExternalId()).isEqualTo("88901");
        assertThat(bpPaymentMapper.selectById(bpPayment.getId()).getStatus()).isEqualTo("未払");
    }

    @Test
    @DisplayName("#1565: 税抜額で作られた古い支払同期ジョブが残っていても税込額のジョブを登録できる")
    void triggerPaymentSync_oldTaxExclusiveJob_doesNotBlock() throws Exception {
        IntegrationJob purchaseJob = purchaseIntegrationService.triggerBpPurchaseSync(bpPayment.getId(), 1L);
        jobService.claimJob(purchaseJob.getId());
        jobService.markSucceeded(purchaseJob.getId(), "88902", "req-bp-oldjob", "仕入登録完了");

        // 旧仕様のキー・税抜照合額のジョブが残っている状態
        String oldPayload = "{\"bpPaymentId\":" + bpPayment.getId()
                + ",\"externalDealId\":\"88902\",\"expectedAmount\":800000}";
        String oldHash = java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256")
                        .digest(oldPayload.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        jobService.createJob(connection.getId(), "PAYMENT_SYNC", "BP_PAYMENT", bpPayment.getId(),
                "PAYMENT_SYNC:" + bpPayment.getId() + ":88902", oldHash, oldPayload,
                connection.getTenantId(), connection.getLegalEntityId(), null);

        IntegrationJob syncJob = purchaseIntegrationService.triggerPaymentSync(bpPayment.getId(), 1L);
        assertThat(syncJob.getPayloadSnapshot()).contains("\"expectedAmount\":880000");
        // 同じ照合額で再度登録しても既存ジョブへ統合される
        IntegrationJob again = purchaseIntegrationService.triggerPaymentSync(bpPayment.getId(), 1L);
        assertThat(again.getId()).isEqualTo(syncJob.getId());
    }

    @Test
    @DisplayName("PR #1607 中1: 失敗した支払同期は案内どおり支払同期を押し直すと再試行され、同期済みの再実行は拒否される")
    void triggerPaymentSync_failedJob_retriggerRetriesAndSucceededRejected() {
        IntegrationJob purchaseJob = purchaseIntegrationService.triggerBpPurchaseSync(bpPayment.getId(), 1L);
        jobService.claimJob(purchaseJob.getId());
        jobService.markSucceeded(purchaseJob.getId(), "88903", "req-bp-retrigger", "仕入登録完了");

        IntegrationJob syncJob = purchaseIntegrationService.triggerPaymentSync(bpPayment.getId(), 1L);
        // 税抜800,000円で決済済みの古い取引: 案内付きでFAILEDになる
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals/88903?company_id=99001"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deal\": {\"id\": 88903, \"amount\": 800000, \"status\": \"settled\", \"payments\": [{\"id\": 5505, \"date\": \"2026-08-25\", \"amount\": 800000}]}}", MediaType.APPLICATION_JSON));
        purchaseIntegrationService.processPaymentSyncJob(syncJob.getId());
        assertThat(jobService.getById(syncJob.getId()).getStatus()).isEqualTo("FAILED");
        assertThat(jobService.getById(syncJob.getId()).getErrorMessageSafe())
                .isEqualTo("error.accounting.paymentSyncTaxExclusiveLegacy");

        // freeeを税込へ直した後に支払同期を押し直す: 同じジョブが再試行待ちへ戻る（FAILEDのまま返さない）
        IntegrationJob retriggered = purchaseIntegrationService.triggerPaymentSync(bpPayment.getId(), 1L);
        assertThat(retriggered.getId()).isEqualTo(syncJob.getId());
        assertThat(retriggered.getStatus()).isEqualTo("PENDING");
        assertThat(jobService.getById(syncJob.getId()).getStatus()).isEqualTo("PENDING");

        mockServer.reset();
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals/88903?company_id=99001"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deal\": {\"id\": 88903, \"amount\": 880000, \"status\": \"settled\", \"payments\": [{\"id\": 5505, \"date\": \"2026-08-25\", \"amount\": 880000}]}}", MediaType.APPLICATION_JSON));
        purchaseIntegrationService.processPaymentSyncJob(syncJob.getId());
        mockServer.verify();
        assertThat(jobService.getById(syncJob.getId()).getStatus()).isEqualTo("SUCCEEDED");
        assertThat(bpPaymentMapper.selectById(bpPayment.getId()).getStatus()).isEqualTo("支払済");

        // 同期済みを押し直しても「登録しました」にはせず、理由付きで拒否する
        assertThatThrownBy(() -> purchaseIntegrationService.triggerPaymentSync(bpPayment.getId(), 1L))
                .isInstanceOf(BusinessException.class)
                .hasMessage("error.accounting.paymentSyncAlreadySynced");
    }

    @Test
    @DisplayName("PR #1607 中1横掃: 再試行待ちは支払同期で即時再試行へ、取消済みは世代を進めて再登録できる")
    void triggerPaymentSync_retryableAndCancelledJobs() {
        IntegrationJob purchaseJob = purchaseIntegrationService.triggerBpPurchaseSync(bpPayment.getId(), 1L);
        jobService.claimJob(purchaseJob.getId());
        jobService.markSucceeded(purchaseJob.getId(), "88904", "req-bp-retryable", "仕入登録完了");

        IntegrationJob syncJob = purchaseIntegrationService.triggerPaymentSync(bpPayment.getId(), 1L);
        jobService.claimJob(syncJob.getId());
        jobService.markRetryable(syncJob.getId(), "PAYMENT_NOT_SETTLED", "決済未完了", 300);
        assertThat(jobService.getById(syncJob.getId()).getStatus()).isEqualTo("RETRYABLE");
        assertThat(jobService.getById(syncJob.getId()).getNextRetryAt()).isNotNull();

        IntegrationJob retriggered = purchaseIntegrationService.triggerPaymentSync(bpPayment.getId(), 1L);
        assertThat(retriggered.getId()).isEqualTo(syncJob.getId());
        assertThat(retriggered.getStatus()).isEqualTo("PENDING");
        assertThat(retriggered.getNextRetryAt()).isNull();

        // 取消した後に押し直すと、取消済みジョブを黙って返さず新しいジョブを登録する
        jobService.cancelJob(syncJob.getId(), "テスト取消");
        IntegrationJob recreated = purchaseIntegrationService.triggerPaymentSync(bpPayment.getId(), 1L);
        assertThat(recreated.getId()).isNotEqualTo(syncJob.getId());
        assertThat(recreated.getStatus()).isEqualTo("PENDING");
        assertThat(recreated.getIdempotencyKey()).endsWith(":g1");
    }

    @Test
    @DisplayName("PR #1607 第2回 低1: 同期済みでも未払へ戻した支払は世代を進めて再同期でき、支払済のままなら拒否される")
    void triggerPaymentSync_succeededJob_unpaidAgainResyncsAndPaidRejected() {
        IntegrationJob purchaseJob = purchaseIntegrationService.triggerBpPurchaseSync(bpPayment.getId(), 1L);
        jobService.claimJob(purchaseJob.getId());
        jobService.markSucceeded(purchaseJob.getId(), "88906", "req-bp-resync", "仕入登録完了");

        IntegrationJob syncJob = purchaseIntegrationService.triggerPaymentSync(bpPayment.getId(), 1L);
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals/88906?company_id=99001"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deal\": {\"id\": 88906, \"amount\": 880000, \"status\": \"settled\", \"payments\": [{\"id\": 5506, \"date\": \"2026-08-25\", \"amount\": 880000}]}}", MediaType.APPLICATION_JSON));
        purchaseIntegrationService.processPaymentSyncJob(syncJob.getId());
        mockServer.verify();
        assertThat(jobService.getById(syncJob.getId()).getStatus()).isEqualTo("SUCCEEDED");
        assertThat(bpPaymentMapper.selectById(bpPayment.getId()).getStatus()).isEqualTo("支払済");

        // 現在も支払済: 同期済みとして理由付きで拒否する（文言どおりの状態）
        assertThatThrownBy(() -> purchaseIntegrationService.triggerPaymentSync(bpPayment.getId(), 1L))
                .isInstanceOf(BusinessException.class)
                .hasMessage("error.accounting.paymentSyncAlreadySynced");

        // 未払戻し（InvoiceServiceImpl.changeBpPaymentStatus相当の状態）後は
        // 409にせず、取消済みと同じく世代を進めて新しいジョブを登録できる
        jdbcTemplate.update("UPDATE t_bp_payment SET status = '未払', paid_date = NULL WHERE id = ?",
                bpPayment.getId());
        IntegrationJob resyncJob = purchaseIntegrationService.triggerPaymentSync(bpPayment.getId(), 1L);
        assertThat(resyncJob.getId()).isNotEqualTo(syncJob.getId());
        assertThat(resyncJob.getStatus()).isEqualTo("PENDING");
        assertThat(resyncJob.getIdempotencyKey()).endsWith(":g1");

        mockServer.reset();
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals/88906?company_id=99001"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deal\": {\"id\": 88906, \"amount\": 880000, \"status\": \"settled\", \"payments\": [{\"id\": 5506, \"date\": \"2026-08-25\", \"amount\": 880000}]}}", MediaType.APPLICATION_JSON));
        purchaseIntegrationService.processPaymentSyncJob(resyncJob.getId());
        mockServer.verify();
        assertThat(jobService.getById(resyncJob.getId()).getStatus()).isEqualTo("SUCCEEDED");
        assertThat(bpPaymentMapper.selectById(bpPayment.getId()).getStatus()).isEqualTo("支払済");
        assertThat(bpPaymentMapper.selectById(bpPayment.getId()).getPaidDate())
                .isEqualTo(LocalDate.of(2026, 8, 25));

        // 未払でも支払済でもない状態は、実行時のCASを通らないジョブを作らず理由を返す
        // （「支払済として反映されています」という事実と違う文言も出さない）
        jdbcTemplate.update("UPDATE t_bp_payment SET status = '承認済' WHERE id = ?", bpPayment.getId());
        assertThatThrownBy(() -> purchaseIntegrationService.triggerPaymentSync(bpPayment.getId(), 1L))
                .isInstanceOf(BusinessException.class)
                .hasMessage("error.accounting.paymentSyncBpStatusNotUnpaid");

        // 再び未払へ戻すと、成功済みの世代をすべて飛ばして次の世代で再登録できる
        jdbcTemplate.update("UPDATE t_bp_payment SET status = '未払', paid_date = NULL WHERE id = ?",
                bpPayment.getId());
        IntegrationJob resyncJob2 = purchaseIntegrationService.triggerPaymentSync(bpPayment.getId(), 1L);
        assertThat(resyncJob2.getId()).isNotEqualTo(resyncJob.getId());
        assertThat(resyncJob2.getStatus()).isEqualTo("PENDING");
        assertThat(resyncJob2.getIdempotencyKey()).endsWith(":g2");
    }

    @Test
    @DisplayName("PR #1607 中4: 税抜照合額の古い支払同期ジョブは決済額が税抜額と一致しても支払済にしない")
    void processPaymentSyncJob_legacyTaxExclusiveExpectedAmount_failed() throws Exception {
        // 税込化前に作られたジョブ: 照合額は税抜800,000円（現在の税込額は880,000円）
        String oldPayload = "{\"bpPaymentId\":" + bpPayment.getId()
                + ",\"externalDealId\":\"88905\",\"expectedAmount\":800000}";
        String oldHash = java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256")
                        .digest(oldPayload.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        IntegrationJob legacy = jobService.createJob(connection.getId(), "PAYMENT_SYNC", "BP_PAYMENT",
                bpPayment.getId(), "PAYMENT_SYNC:" + bpPayment.getId() + ":88905", oldHash, oldPayload,
                connection.getTenantId(), connection.getLegalEntityId(), null);

        // PENDINGの残り: freeeへ問い合わせる前に失敗にし、支払済にも仕訳依頼にも進まない
        // （mockの期待を登録していないため、freeeを呼べばRETRYABLEになってこの検証で落ちる）
        purchaseIntegrationService.processPaymentSyncJob(legacy.getId());
        IntegrationJob after = jobService.getById(legacy.getId());
        assertThat(after.getStatus()).isEqualTo("FAILED");
        assertThat(after.getErrorCode()).isEqualTo("PAYMENT_SYNC_STALE_EXPECTED_AMOUNT");
        assertThat(after.getErrorMessageSafe())
                .isEqualTo("error.accounting.paymentSyncStaleExpectedAmount");
        assertThat(bpPaymentMapper.selectById(bpPayment.getId()).getStatus()).isEqualTo("未払");
        assertThat(bpPaymentMapper.selectById(bpPayment.getId()).getPaidDate()).isNull();
        mockServer.verify();

        // FAILEDを再試行した旧ジョブも同じく止まる
        jobService.resetForManualRetry(legacy.getId());
        purchaseIntegrationService.processPaymentSyncJob(legacy.getId());
        assertThat(jobService.getById(legacy.getId()).getStatus()).isEqualTo("FAILED");
        assertThat(bpPaymentMapper.selectById(bpPayment.getId()).getStatus()).isEqualTo("未払");

        // RETRYABLEで残っていた旧ジョブ（再試行時刻到来）も同じく止まる
        jdbcTemplate.update("UPDATE t_integration_job SET status = 'RETRYABLE', "
                + "next_retry_at = TIMESTAMP '2020-01-01 00:00:00' WHERE id = ?", legacy.getId());
        purchaseIntegrationService.processPaymentSyncJob(legacy.getId());
        assertThat(jobService.getById(legacy.getId()).getStatus()).isEqualTo("FAILED");
        assertThat(jobService.getById(legacy.getId()).getErrorCode())
                .isEqualTo("PAYMENT_SYNC_STALE_EXPECTED_AMOUNT");
        assertThat(bpPaymentMapper.selectById(bpPayment.getId()).getStatus()).isEqualTo("未払");
        mockServer.verify();
    }

    @Test
    @DisplayName("#1610: 対応する税区分のマッピングが未登録なら送信を拒否し、無い組み合わせは理由付きで拒否する")
    void triggerBpPurchaseSync_unmappedOrUnsupportedTax_rejected() {
        jdbcTemplate.update("DELETE FROM m_external_mapping WHERE connection_id = ? AND object_type = 'TAX_PURCHASE_0'",
                connection.getId());
        setTax("0", 1, null);
        assertThatThrownBy(() -> purchaseIntegrationService.triggerBpPurchaseSync(bpPayment.getId(), 1L))
                .isInstanceOf(BusinessException.class).hasMessageContaining("apping");
        setTax("0.08", 0, "0.70");
        assertThatThrownBy(() -> purchaseIntegrationService.triggerBpPurchaseSync(bpPayment.getId(), 1L))
                .isInstanceOf(BusinessException.class)
                .hasMessage("error.accounting.bpTaxRateUnsupported");
        assertThat(jobService.getLatestJob("BP_PAYMENT", bpPayment.getId(), "BP_PURCHASE_SYNC")).isNull();
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "{0}: {4}円")
    @org.junit.jupiter.params.provider.CsvSource({
            "TAX_PURCHASE_0, 0, 1, , 800000, 37",
            "TAX_PURCHASE_8, 0.08, 1, 1.00, 864000, 163",
            "TAX_PURCHASE_10_T80, 0.10, 0, 0.80, 880000, 189",
            "TAX_PURCHASE_10_T70, 0.10, 0, 0.70, 880000, 234"})
    @DisplayName("#1610: 非課税・8%・未登録のBP支払を、その税区分・税込・vatなしで送り、支払同期も税込で一致する")
    void nonStandardTax_sendPreviewPaymentSyncMatch(String type, String rate, Integer registered, String ratio,
                                                     String amount, String taxCode) {
        setTax(rate, registered, ratio);
        ExternalMapping map = new ExternalMapping();
        map.setConnectionId(connection.getId());
        map.setObjectType(type);
        map.setInternalCode(type);
        map.setExternalId(taxCode);
        mappingService.saveOrUpdateMapping(map);
        mappingService.verifyMapping(mappingService.getMapping(connection.getId(), type, type).getId(), "{\"verified\":true}");

        var preview = purchaseIntegrationService.previewBpPurchaseSync(bpPayment.getId());
        assertThat(preview.blockerMessageKeys()).isEmpty();
        assertThat(preview.payload().getAmount()).isEqualByComparingTo(amount);
        assertThat(preview.payload().getTaxCode()).isEqualTo(taxCode);
        assertThat(preview.payload().getVat()).isNull();

        IntegrationJob job = purchaseIntegrationService.triggerBpPurchaseSync(bpPayment.getId(), 1L);
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals")).andExpect(method(HttpMethod.POST))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers
                        .jsonPath("$.details[0].amount").value(Integer.parseInt(amount)))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers
                        .jsonPath("$.details[0].tax_code").value(Integer.parseInt(taxCode)))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers
                        .jsonPath("$.details[0].vat").doesNotExist())
                .andRespond(withSuccess("{\"deal\": {\"id\": 88161, \"company_id\": 99001, \"amount\": " + amount
                        + ", \"status\": \"unsettled\"}}", MediaType.APPLICATION_JSON));
        purchaseIntegrationService.processBpPurchaseJob(job.getId());
        assertThat(jobService.getById(job.getId()).getStatus()).isEqualTo("SUCCEEDED");

        IntegrationJob sync = purchaseIntegrationService.triggerPaymentSync(bpPayment.getId(), 1L);
        mockServer.verify();
        mockServer.reset();
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals/88161?company_id=99001"))
                .andRespond(withSuccess("{\"deal\": {\"id\": 88161, \"amount\": " + amount + ", \"status\": \"settled\", "
                        + "\"payments\": [{\"id\": 1, \"date\": \"2026-08-25\", \"amount\": " + amount + "}]}}",
                        MediaType.APPLICATION_JSON));
        purchaseIntegrationService.processPaymentSyncJob(sync.getId());
        assertThat(jobService.getById(sync.getId()).getStatus()).isEqualTo("SUCCEEDED");
        assertThat(bpPaymentMapper.selectById(bpPayment.getId()).getStatus()).isEqualTo("支払済");
        mockServer.verify();
    }

    @Test
    @DisplayName("#1610: 送信待ちの間に相手が未登録と分かったジョブは、全額控除のまま送らず失敗にする")
    void processBpPurchaseJob_registrationChangedAfterEnqueue_failed() {
        IntegrationJob job = purchaseIntegrationService.triggerBpPurchaseSync(bpPayment.getId(), 1L);
        // 10%の全額控除は従来のジョブと同じ内容のまま
        assertThat(job.getPayloadSnapshot()).doesNotContain("taxMappingType");
        setTax("0.10", 0, "0.70");

        purchaseIntegrationService.processBpPurchaseJob(job.getId());

        assertThat(jobService.getById(job.getId()).getStatus()).isEqualTo("FAILED");
        mockServer.verify();
    }

    private void setTax(String rate, Integer registered, String ratio) {
        jdbcTemplate.update("UPDATE t_bp_payment SET tax_rate = ?, invoice_registered_flag = ?, deductible_ratio = ? WHERE id = ?",
                new BigDecimal(rate), registered, ratio == null ? null : new BigDecimal(ratio), bpPayment.getId());
    }

    @Test
    @DisplayName("#1565: 税抜金額で作られた古い送信ジョブは実行せず失敗にする")
    void processBpPurchaseJob_legacyTaxExclusiveSnapshot_failed() throws Exception {
        // 税込化前のsnapshot（税抜・消費税の項目が無い）
        String payload = "{\"bpPaymentId\":" + bpPayment.getId()
                + ",\"amount\":800000,\"taxCode\":\"136\"}";
        String hash = java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256")
                        .digest(payload.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        IntegrationJob legacy = jobService.createJob(connection.getId(), "BP_PURCHASE_SYNC", "BP_PAYMENT",
                bpPayment.getId(), "BP-LEGACY-TAX-EXCL", hash, payload,
                connection.getTenantId(), connection.getLegalEntityId(), null);

        purchaseIntegrationService.processBpPurchaseJob(legacy.getId());

        mockServer.verify();
        IntegrationJob after = jobService.getById(legacy.getId());
        assertThat(after.getStatus()).isEqualTo("FAILED");
        assertThat(after.getErrorCode()).isEqualTo("LEGACY_TAX_EXCLUSIVE_SNAPSHOT");
        assertThat(after.getErrorMessageSafe()).isEqualTo("error.accounting.legacyPurchaseSnapshot");
    }

    @Test
    @DisplayName("PR #1607 第2回 低3: 転記税額が未確認になったBP支払の作成済みジョブは再試行でも送らず失敗にする")
    void processBpPurchaseJob_invoiceTaxUnconfirmedAfterEnqueue_failed() {
        IntegrationJob job = purchaseIntegrationService.triggerBpPurchaseSync(bpPayment.getId(), 1L);

        // ジョブ作成後に税抜額が変わり、転記税額が古いまま未確認に戻った状態（中2）
        bpPayment.setAmount(new BigDecimal("300000"));
        bpPayment.setTaxRate(new BigDecimal("0.1000"));
        bpPayment.setTaxAmount(new BigDecimal("50000"));
        bpPayment.setTaxInclusiveAmount(new BigDecimal("550000"));
        bpPayment.setTaxAmountFromInvoice(1);
        bpPayment.setTaxConfirmedFlag(0);
        bpPaymentMapper.updateById(bpPayment);

        // freeeを呼べばmockの期待が無いためRETRYABLEになり、この検証で落ちる
        purchaseIntegrationService.processBpPurchaseJob(job.getId());
        IntegrationJob after = jobService.getById(job.getId());
        assertThat(after.getStatus()).isEqualTo("FAILED");
        assertThat(after.getErrorCode()).isEqualTo("BP_PURCHASE_STALE_SNAPSHOT");
        assertThat(after.getErrorMessageSafe()).isEqualTo("error.accounting.bpPurchaseStaleSnapshot");
        mockServer.verify();

        // FAILEDを手動再試行しても同じく止まる（古いsnapshotを重放しない）
        jobService.resetForManualRetry(job.getId());
        purchaseIntegrationService.processBpPurchaseJob(job.getId());
        assertThat(jobService.getById(job.getId()).getStatus()).isEqualTo("FAILED");
        assertThat(jobService.getById(job.getId()).getErrorCode())
                .isEqualTo("BP_PURCHASE_STALE_SNAPSHOT");
        mockServer.verify();

        // 案内どおり取消できる（取消後は世代を進めて登録し直せる）
        jobService.cancelJob(job.getId(), "税確認後に登録し直すため取消");
        assertThat(jobService.getById(job.getId()).getStatus()).isEqualTo("CANCELLED");
    }

    @Test
    @DisplayName("PR #1607 第2回 低3: 税率10%・税額0円になったBP支払の作成済みジョブは送らず失敗にする")
    void processBpPurchaseJob_zeroTaxContradictionAfterEnqueue_failed() {
        IntegrationJob job = purchaseIntegrationService.triggerBpPurchaseSync(bpPayment.getId(), 1L);

        // 税率10%なのに税額0円の矛盾行（中3）
        bpPayment.setTaxRate(new BigDecimal("0.1000"));
        bpPayment.setTaxAmount(BigDecimal.ZERO);
        bpPayment.setTaxInclusiveAmount(new BigDecimal("800000"));
        bpPayment.setTaxConfirmedFlag(1);
        bpPaymentMapper.updateById(bpPayment);

        purchaseIntegrationService.processBpPurchaseJob(job.getId());
        IntegrationJob after = jobService.getById(job.getId());
        assertThat(after.getStatus()).isEqualTo("FAILED");
        assertThat(after.getErrorCode()).isEqualTo("BP_PURCHASE_STALE_SNAPSHOT");
        assertThat(after.getErrorMessageSafe()).isEqualTo("error.accounting.bpPurchaseStaleSnapshot");
        mockServer.verify();
    }

    @Test
    @DisplayName("PR #1607 第2回 低3: 税率が10%でなくなったBP支払の作成済みジョブは送らず失敗にする")
    void processBpPurchaseJob_nonStandardTaxRateAfterEnqueue_failed() {
        IntegrationJob job = purchaseIntegrationService.triggerBpPurchaseSync(bpPayment.getId(), 1L);

        bpPayment.setTaxRate(new BigDecimal("0.0800"));
        bpPaymentMapper.updateById(bpPayment);

        purchaseIntegrationService.processBpPurchaseJob(job.getId());
        IntegrationJob after = jobService.getById(job.getId());
        assertThat(after.getStatus()).isEqualTo("FAILED");
        assertThat(after.getErrorCode()).isEqualTo("BP_PURCHASE_STALE_SNAPSHOT");
        mockServer.verify();
    }

    @Test
    @DisplayName("PR #1607 第2回 低3: 現在のBP支払を直しても古い税額のsnapshotは送らず失敗にする")
    void processBpPurchaseJob_staleSnapshotWithFixedPayment_failed() throws Exception {
        // ガードが入る前に作られたジョブ: 税率10%・税額0円・税込800,000円のsnapshot。
        // 現在のBP支払（税抜800,000円・税80,000円・税込880,000円）は正しくても、
        // snapshot自体が古いため送らない。
        String payload = "{\"bpPaymentId\":" + bpPayment.getId()
                + ",\"amount\":800000,\"taxExclusiveAmount\":800000,\"taxAmount\":0,"
                + "\"taxRate\":0.1,\"taxCode\":\"41\"}";
        String hash = java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256")
                        .digest(payload.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        IntegrationJob stale = jobService.createJob(connection.getId(), "BP_PURCHASE_SYNC", "BP_PAYMENT",
                bpPayment.getId(), "BP-STALE-TAX-SNAPSHOT", hash, payload,
                connection.getTenantId(), connection.getLegalEntityId(), null);

        purchaseIntegrationService.processBpPurchaseJob(stale.getId());
        IntegrationJob after = jobService.getById(stale.getId());
        assertThat(after.getStatus()).isEqualTo("FAILED");
        assertThat(after.getErrorCode()).isEqualTo("BP_PURCHASE_STALE_SNAPSHOT");
        mockServer.verify();
    }

    @Test
    @DisplayName("PR #1607 第2回 低3: 変わっていないBP仕入ジョブの再試行は従来どおり送信できる")
    void processBpPurchaseJob_unchangedRetry_succeeds() {
        IntegrationJob job = purchaseIntegrationService.triggerBpPurchaseSync(bpPayment.getId(), 1L);
        jobService.claimJob(job.getId()); // 1回目の試行: 5xxで取引は作成されなかった
        jobService.markRetryable(job.getId(), "HTTP_503", "一時的な障害", 0);
        jdbcTemplate.update("UPDATE t_integration_job SET next_retry_at = NULL WHERE id = ?", job.getId());

        // 2回目の試行は既存取引の確認（採用・拒否）のうえで作成する冪等性を壊さない
        mockServer.expect(requestTo(org.hamcrest.Matchers.containsString("/api/1/deals?")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deals\": []}", MediaType.APPLICATION_JSON));
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(
                        "{\"deal\": {\"id\": 88906, \"company_id\": 99001, \"amount\": 880000, \"status\": \"unsettled\"}}",
                        MediaType.APPLICATION_JSON));

        purchaseIntegrationService.processBpPurchaseJob(job.getId());

        mockServer.verify();
        IntegrationJob after = jobService.getById(job.getId());
        assertThat(after.getStatus()).isEqualTo("SUCCEEDED");
        assertThat(after.getExternalId()).isEqualTo("88906");
        assertThat(after.getAttemptCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("テナント別タイムゾーン解決とWorkerコンテキスト解除・NULL金額/日付のfail-closed (R1-P1-08)")
    void tenantTimezoneResolution_contextClearedAfterWorker_nullRejected() {
        // 1. m_system_config のテナント別タイムゾーン解決
        com.ses.entity.SystemConfig nyConfig = new com.ses.entity.SystemConfig();
        nyConfig.setConfigKey("accounting.timezone.ny-tenant");
        nyConfig.setConfigValue("America/New_York");
        systemConfigMapper.insert(nyConfig);

        assertThat(timezoneResolver.resolve("ny-tenant")).isEqualTo(java.time.ZoneId.of("America/New_York"));
        assertThat(timezoneResolver.resolve("tokyo-tenant")).isEqualTo(java.time.ZoneId.of("Asia/Tokyo"));

        // 2. 非 default テナントの BP ジョブを Worker 実行しても ThreadLocal コンテキストがリークしない
        IntegrationJob src = purchaseIntegrationService.triggerBpPurchaseSync(bpPayment.getId(), 1L);

        // BP 連携は冪等キーにより同一ジョブへ収束し、payload_hash が再実行で変動しない (翌日 retry でも不変)
        // （下で取引が作成された後は「送信済み」として拒否されるため、その前に確認する）
        IntegrationJob again = purchaseIntegrationService.triggerBpPurchaseSync(bpPayment.getId(), 1L);
        assertThat(again.getId()).isEqualTo(src.getId());
        assertThat(again.getPayloadHash()).isEqualTo(src.getPayloadHash());
        assertThat(again.getPayloadSnapshot()).contains("\"issueDate\":\"2026-08-31\"");

        IntegrationJob nyJob = jobService.createJob(connection.getId(), "BP_PURCHASE_SYNC", "BP_PAYMENT",
                bpPayment.getId(), "BP-TENANT-NY-1", src.getPayloadHash(), src.getPayloadSnapshot(),
                "ny-tenant", null, null);
        // BP支払はdefaultテナントの行のため、実行時の送信ガード再確認（PR #1607 第2回 低3）で
        // ジョブのtenant範囲から見つからず、freeeへ送らずに失敗する（fail-closed）
        purchaseIntegrationService.processBpPurchaseJob(nyJob.getId());
        mockServer.verify();
        assertThat(jobService.getById(nyJob.getId()).getStatus()).isEqualTo("FAILED");
        assertThat(jobService.getById(nyJob.getId()).getErrorCode()).isEqualTo("BP_PAYMENT_NOT_FOUND");

        // Worker 完了後は tenant/zone とも既定へ戻っている (スレッドプール再利用時のリーク防止)
        assertThat(AccountingTenantContextHolder.getCurrentTenantId()).isEqualTo("default");
        assertThat(AccountingTenantContextHolder.getZoneId()).isEqualTo(java.time.ZoneId.of("Asia/Tokyo"));

        // 外側コンテキストがある場合はネスト復帰する
        AccountingTenantContextHolder.runWithTenant("outer-tenant", java.time.ZoneId.of("Europe/London"), () -> {
            assertThat(AccountingTenantContextHolder.getCurrentTenantId()).isEqualTo("outer-tenant");
        });
        assertThat(AccountingTenantContextHolder.getCurrentTenantId()).isEqualTo("default");

        // 3. NULL 金額 BP / NULL 経費日付は enqueue 時に fail-closed (カラムNOT NULLのため、直接INSERTできない行をspyで検証)
        //    -> 専用テストクラス AccountingNullGuardTest で検証 (DB制約上、NULL行は本来存在しない防御的ガード)

        // 4. 取引が作成された後の再送信は、既存ジョブへ黙って統合せず「送信済み」として理由付きで拒否する
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"deal\": {\"id\": 654321, \"amount\": 880000}}", MediaType.APPLICATION_JSON));
        purchaseIntegrationService.processBpPurchaseJob(src.getId());
        mockServer.verify();
        assertThat(jobService.getById(src.getId()).getStatus()).isEqualTo("SUCCEEDED");
        assertThatThrownBy(() -> purchaseIntegrationService.triggerBpPurchaseSync(bpPayment.getId(), 1L))
                .isInstanceOf(BusinessException.class)
                .hasMessage("error.accounting.alreadySyncedNoCancel");
    }
}
