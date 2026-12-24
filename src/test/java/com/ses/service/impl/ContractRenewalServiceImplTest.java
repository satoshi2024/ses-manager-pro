package com.ses.service.impl;

import com.ses.entity.Contract;
import com.ses.mapper.ContractMapper;
import com.ses.service.ContractRenewalService;
import com.ses.service.ContractService;
import com.ses.service.NotificationService;
import com.ses.service.SystemConfigService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationContext;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 契約自動更新ドラフト生成サービスの単体テスト（P8フォローアップ・提案14）。
 * 対象条件の絞り込み・重複生成防止・ドラフト内容の引き継ぎを検証する。
 */
class ContractRenewalServiceImplTest {

    private ContractMapper contractMapper;
    private ContractService contractService;
    private SystemConfigService systemConfigService;
    @SuppressWarnings("unchecked")
    private final ObjectProvider<NotificationService> notificationServiceProvider = mock(ObjectProvider.class);
    private NotificationService notificationService;
    private com.ses.service.EngineerSalesService engineerSalesService;
    private ApplicationContext applicationContext;
    private ContractRenewalServiceImpl service;

    @BeforeEach
    void setUp() {
        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId("tenant-a");
        contractMapper = mock(ContractMapper.class);
        contractService = mock(ContractService.class);
        systemConfigService = mock(SystemConfigService.class);
        engineerSalesService = mock(com.ses.service.EngineerSalesService.class);
        applicationContext = mock(ApplicationContext.class);
        notificationService = mock(NotificationService.class);
        service = new ContractRenewalServiceImpl(contractMapper, contractService, systemConfigService,
                notificationServiceProvider, engineerSalesService, applicationContext);
        when(applicationContext.getBean(ContractRenewalService.class)).thenReturn(service);
        doAnswer(invocation -> {
            Consumer<NotificationService> consumer = invocation.getArgument(0);
            consumer.accept(notificationService);
            return null;
        }).when(notificationServiceProvider).ifAvailable(any());
        when(contractMapper.selectAutoRenewCandidatesForTenant(anyString(), any(), any()))
                .thenAnswer(invocation -> contractMapper.selectList(null));
        // 草案の件数は tenant を問わず数える（UNIQUE が DB 全体）ため、各試験は元の契約の ID だけの
        // countRenewedDraftsIncludingDeleted(originalId) を直接 stub する。
    }

    @AfterEach
    void tearDown() {
        com.ses.service.accounting.AccountingTenantContextHolder.clear();
    }

    private Contract sourceContract(Long id, LocalDate endDate) {
        Contract c = new Contract();
        c.setId(id);
        c.setContractNo("C-202607-000" + id);
        c.setEngineerId(10L);
        c.setProjectId(20L);
        c.setCustomerId(30L);
        c.setContractType("準委任");
        c.setStartDate(endDate.minusMonths(6));
        c.setEndDate(endDate);
        c.setSellingPrice(new BigDecimal("80"));
        c.setCostPrice(new BigDecimal("60"));
        c.setAutoRenew(1);
        c.setStatus("稼動中");
        return c;
    }

    @Test
    void generateRenewalDrafts_未生成なら新規ドラフトを作成する() {
        when(systemConfigService.getInt("notice.contract-end-days", 30)).thenReturn(30);
        Contract original = sourceContract(1L, LocalDate.now().plusDays(10));
        // #723: 必須明示事項の継続項目は引き継ぎ、発注固有の日付は引き継がない
        original.setJobDescription("システム開発");
        original.setWorkLocation("顧客先（東京）");
        original.setPaymentMethod("銀行振込");
        original.setContractDate(LocalDate.now().minusMonths(6));
        original.setInspectionDueDate(LocalDate.now().plusDays(20));
        original.setPaymentDueDate(LocalDate.now().plusDays(40));
        // #1007: 法人は元の契約からドラフトへ引き継ぐ
        original.setLegalEntityId(42L);
        when(contractMapper.selectList(any())).thenReturn(List.of(original));
        when(contractMapper.countRenewedDraftsIncludingDeleted(1L)).thenReturn(0);

        int created = service.generateRenewalDrafts();

        assertEquals(1, created);
        ArgumentCaptor<Contract> captor = ArgumentCaptor.forClass(Contract.class);
        verify(contractService, times(1)).saveWithBusinessRules(captor.capture());
        Contract draft = captor.getValue();
        assertEquals(original.getEngineerId(), draft.getEngineerId());
        assertEquals(original.getProjectId(), draft.getProjectId());
        assertEquals(original.getEndDate().plusDays(1), draft.getStartDate());
        assertEquals("準備中", draft.getStatus());
        assertEquals(original.getId(), draft.getRenewedFromContractId());
        assertEquals("システム開発", draft.getJobDescription());
        assertEquals("顧客先（東京）", draft.getWorkLocation());
        assertEquals("銀行振込", draft.getPaymentMethod());
        assertEquals(null, draft.getContractDate());
        assertEquals(null, draft.getInspectionDueDate());
        assertEquals(null, draft.getPaymentDueDate());
        assertEquals(42L, draft.getLegalEntityId());
    }

    @Test
    void generateRenewalDrafts_検収条件と費用部門と指揮命令フラグを引き継ぐ() {
        // #1221: 検収不要・理由・費用負担の部門・指揮命令の実態が写らず、更新後の
        // 請求書生成が未検収で止まっていた。成立由来（提案・見積・注文明細）と
        // 更新判断は引き継がない。
        when(systemConfigService.getInt("notice.contract-end-days", 30)).thenReturn(30);
        Contract original = sourceContract(1L, LocalDate.now().plusDays(10));
        original.setAcceptanceRequired(false);
        original.setAcceptanceExemptionReason("検収不要の合意あり");
        original.setCostCenterId(55L);
        original.setDirectCommandFlag(true);
        original.setProposalId(61L);
        original.setQuotationId(62L);
        original.setOrderLineId(63L);
        original.setQuotationLineId(64L);
        original.setRenewalDecision("CONTINUE");
        when(contractMapper.selectList(any())).thenReturn(List.of(original));
        when(contractMapper.countRenewedDraftsIncludingDeleted(1L)).thenReturn(0);

        assertEquals(1, service.generateRenewalDrafts());

        ArgumentCaptor<Contract> captor = ArgumentCaptor.forClass(Contract.class);
        verify(contractService, times(1)).saveWithBusinessRules(captor.capture());
        Contract draft = captor.getValue();
        assertEquals(false, draft.getAcceptanceRequired());
        assertEquals("検収不要の合意あり", draft.getAcceptanceExemptionReason());
        assertEquals(55L, draft.getCostCenterId());
        assertEquals(true, draft.getDirectCommandFlag());
        assertEquals(null, draft.getProposalId());
        assertEquals(null, draft.getQuotationId());
        assertEquals(null, draft.getOrderLineId());
        assertEquals(null, draft.getQuotationLineId());
        assertEquals(null, draft.getRenewalDecision());
    }

    @Test
    void generateRenewalDrafts_更新ドラフト通知は担当営業へ個別に送る() {
        // #797: 宛先未指定のpublishは破棄され、通知が一切作成されなかった。
        when(systemConfigService.getInt("notice.contract-end-days", 30)).thenReturn(30);
        Contract original = sourceContract(1L, LocalDate.now().plusDays(10));
        original.setSalesUserId(5L);
        when(engineerSalesService.isActiveSalesUser(5L)).thenReturn(true);
        when(contractMapper.selectList(any())).thenReturn(List.of(original));
        when(contractMapper.countRenewedDraftsIncludingDeleted(1L)).thenReturn(0);
        // 保存で採番されるID。通知は元の契約でなく、作ったドラフトを指す（#991）。
        org.mockito.Mockito.doAnswer(invocation -> {
            invocation.getArgument(0, Contract.class).setId(77L);
            return null;
        }).when(contractService).saveWithBusinessRules(any(Contract.class));

        assertEquals(1, service.generateRenewalDrafts());

        verify(notificationService).publishToUser(eq(5L), eq("CONTRACT_RENEWAL_DRAFT"),
                eq("[\"notification.title.CONTRACT_RENEWAL_DRAFT\"]"), anyString(),
                eq(com.ses.common.constant.NotificationLinks.contract(77L)),
                eq("CONTRACT_RENEWAL_DRAFT:1"));
        verify(notificationService, never()).publish(anyString(), anyString(), anyString(),
                any(), anyString());
    }

    @Test
    void generateRenewalDrafts_担当営業が解決できなければ管理者へ送る() {
        when(systemConfigService.getInt("notice.contract-end-days", 30)).thenReturn(30);
        Contract original = sourceContract(1L, LocalDate.now().plusDays(10));
        original.setSalesUserId(5L);
        // 担当営業が退職・無効ならドラフトの担当は空になるため管理者へフォールバックする。
        when(engineerSalesService.isActiveSalesUser(5L)).thenReturn(false);
        com.ses.mapper.SysUserMapper sysUserMapper = mock(com.ses.mapper.SysUserMapper.class);
        com.ses.entity.SysUser admin = new com.ses.entity.SysUser();
        admin.setId(9L);
        admin.setStatus(1);
        when(sysUserMapper.selectActiveByRoleAndTenant("管理者", "tenant-a"))
                .thenReturn(List.of(admin));
        org.springframework.test.util.ReflectionTestUtils.setField(service, "sysUserMapper",
                sysUserMapper);
        when(contractMapper.selectList(any())).thenReturn(List.of(original));
        when(contractMapper.countRenewedDraftsIncludingDeleted(1L)).thenReturn(0);

        assertEquals(1, service.generateRenewalDrafts());

        verify(notificationService).publishToUser(eq(9L), eq("CONTRACT_RENEWAL_DRAFT"),
                anyString(), anyString(), anyString(), eq("CONTRACT_RENEWAL_DRAFT:1"));
        verify(notificationService, never()).publish(anyString(), anyString(), anyString(),
                any(), anyString());
    }

    @Test
    void generateRenewalDrafts_既にドラフトがあれば重複生成しない() {
        when(systemConfigService.getInt("notice.contract-end-days", 30)).thenReturn(30);
        Contract original = sourceContract(1L, LocalDate.now().plusDays(10));
        when(contractMapper.selectList(any())).thenReturn(List.of(original));
        when(contractMapper.countRenewedDraftsIncludingDeleted(1L)).thenReturn(1); // 既にドラフト有り

        int created = service.generateRenewalDrafts();

        assertEquals(0, created);
        verify(contractService, never()).saveWithBusinessRules(any());
    }

    @Test
    void generateRenewalDrafts_対象が無ければ何もしない() {
        when(systemConfigService.getInt("notice.contract-end-days", 30)).thenReturn(30);
        when(contractMapper.selectList(any())).thenReturn(List.of());

        int created = service.generateRenewalDrafts();

        assertEquals(0, created);
        verify(contractService, never()).saveWithBusinessRules(any());
    }

    @Test
    void generateRenewalDrafts_失敗時通知に例外原文を含めない() {
        when(systemConfigService.getInt("notice.contract-end-days", 30)).thenReturn(30);
        Contract original = sourceContract(1L, LocalDate.now().plusDays(10));
        when(contractMapper.selectList(any())).thenReturn(List.of(original));
        when(contractMapper.countRenewedDraftsIncludingDeleted(1L)).thenReturn(0);
        doThrow(new RuntimeException("db password=secret")).when(contractService).saveWithBusinessRules(any());

        int created = service.generateRenewalDrafts();

        assertEquals(0, created);
        ArgumentCaptor<String> messageCaptor = ArgumentCaptor.forClass(String.class);
        // #1008: 管理者が解決できない場合はSYSTEM通知として残すが、dedupeキーは必須
        // （nullだと実MySQLで保存できず定時処理が止まる）。リンクは元の契約を指す。
        verify(notificationService).publish(
                eq("SYSTEM"),
                eq("[\"notification.title.CONTRACT_RENEWAL_DRAFT_ERROR\"]"),
                messageCaptor.capture(),
                eq(com.ses.common.constant.NotificationLinks.contract(1L)),
                eq("CONTRACT_RENEWAL_DRAFT_ERROR:1:" + LocalDate.now()));
        String message = messageCaptor.getValue();
        assertEquals("[\"notification.msg.CONTRACT_RENEWAL_DRAFT_ERROR\",\"C-202607-0001\"]", message);
        assertFalse(message.contains("secret"));
        assertFalse(message.contains("password"));
    }

    @Test
    void generateRenewalDrafts_失敗時は管理者へ個別に通知する() {
        // #1008: 失敗のお知らせは管理者に届く形で残す（宛先なしSYSTEM全体配信にしない）。
        when(systemConfigService.getInt("notice.contract-end-days", 30)).thenReturn(30);
        Contract original = sourceContract(1L, LocalDate.now().plusDays(10));
        when(contractMapper.selectList(any())).thenReturn(List.of(original));
        when(contractMapper.countRenewedDraftsIncludingDeleted(1L)).thenReturn(0);
        doThrow(new RuntimeException("boom")).when(contractService).saveWithBusinessRules(any());
        com.ses.mapper.SysUserMapper sysUserMapper = mock(com.ses.mapper.SysUserMapper.class);
        com.ses.entity.SysUser admin = new com.ses.entity.SysUser();
        admin.setId(9L);
        when(sysUserMapper.selectActiveByRoleAndTenant("管理者", "tenant-a"))
                .thenReturn(List.of(admin));
        org.springframework.test.util.ReflectionTestUtils.setField(service, "sysUserMapper",
                sysUserMapper);

        assertEquals(0, service.generateRenewalDrafts());

        verify(notificationService).publishToUser(eq(9L), eq("CONTRACT_RENEWAL_DRAFT_ERROR"),
                eq("[\"notification.title.CONTRACT_RENEWAL_DRAFT_ERROR\"]"), anyString(),
                eq(com.ses.common.constant.NotificationLinks.contract(1L)),
                eq("CONTRACT_RENEWAL_DRAFT_ERROR:1:" + LocalDate.now()));
        verify(notificationService, never()).publish(anyString(), anyString(), anyString(),
                any(), anyString());
    }

    @Test
    void generateRenewalDrafts_失敗通知が例外でも次の契約を処理する() {
        // #1008: catchの中の通知失敗がループ外へ抜けて残りの契約を止めない。
        when(systemConfigService.getInt("notice.contract-end-days", 30)).thenReturn(30);
        Contract failing = sourceContract(1L, LocalDate.now().plusDays(10));
        Contract succeeding = sourceContract(2L, LocalDate.now().plusDays(10));
        when(contractMapper.selectList(any())).thenReturn(List.of(failing, succeeding));
        when(contractMapper.countRenewedDraftsIncludingDeleted(any())).thenReturn(0);
        org.mockito.Mockito.doAnswer(invocation -> {
            Contract draft = invocation.getArgument(0, Contract.class);
            if (Long.valueOf(1L).equals(draft.getRenewedFromContractId())) {
                throw new RuntimeException("boom");
            }
            draft.setId(88L);
            return null;
        }).when(contractService).saveWithBusinessRules(any(Contract.class));
        doThrow(new RuntimeException("notification down")).when(notificationService)
                .publish(anyString(), anyString(), anyString(), any(), anyString());

        assertEquals(1, service.generateRenewalDrafts());
        verify(contractService, times(2)).saveWithBusinessRules(any());
    }
}
