package com.ses.portal;

import com.ses.common.exception.BusinessException;
import com.ses.dto.portal.PortalInvoiceRegisterRequest;
import com.ses.entity.Invoice;
import com.ses.mapper.InvoiceMapper;
import com.ses.service.NotificationService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.portal.impl.PortalCustomerServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 顧客ポータルの受領確認・登録（#652・#656）。
 * 空入力で SET 句のない SQL を投げないこと、過去の支払予定日を弾くこと、
 * 問い合わせが社内へ通知されることを固定する。
 */
class PortalInvoiceRegisterTest {

    private final InvoiceMapper invoiceMapper = mock(InvoiceMapper.class);
    private final NotificationService notifications = mock(NotificationService.class);
    private final com.ses.mapper.SysUserMapper sysUserMapper = mock(com.ses.mapper.SysUserMapper.class);
    private final com.ses.service.MenuCacheService menuCacheService = mock(com.ses.service.MenuCacheService.class);
    private PortalCustomerServiceImpl service;
    private Invoice invoice;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        ObjectProvider<NotificationService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(notifications);
        Clock clock = Clock.fixed(Instant.parse("2026-12-14T03:00:00Z"), ZoneId.of("Asia/Tokyo"));
        service = new PortalCustomerServiceImpl(
                mock(com.ses.mapper.QuotationMapper.class), mock(com.ses.mapper.SalesOrderMapper.class),
                mock(com.ses.mapper.ContractMapper.class), invoiceMapper,
                mock(com.ses.mapper.DocumentLinkMapper.class), mock(com.ses.service.AcceptanceService.class),
                mock(com.ses.service.DocumentService.class), mock(com.ses.service.QuotationPdfService.class),
                mock(com.ses.service.InvoicePdfService.class), mock(com.ses.service.InvoiceService.class),
                mock(com.ses.service.cloudsign.CloudSignStatusMapper.class), clock, provider,
                sysUserMapper, menuCacheService);
        invoice = new Invoice();
        invoice.setId(10L);
        invoice.setInvoiceNo("INV-652");
        invoice.setCustomerId(3L);
        invoice.setStatus("送付済");
        invoice.setVersion(1);
        invoice.setBillingMonth("2026-11");
        when(invoiceMapper.selectOne(any())).thenReturn(invoice);
        when(invoiceMapper.selectById(10L)).thenReturn(invoice);
        when(invoiceMapper.update(any(), any())).thenReturn(1);
    }

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void 何も入力しない登録は500ではなく入力を求める400になる() {
        PortalInvoiceRegisterRequest request = new PortalInvoiceRegisterRequest();
        request.setReceivedConfirmed(false);

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.registerInvoice(10L, 3L, request));

        assertEquals(400, e.getCode());
        verify(invoiceMapper, never()).update(any(), any());
    }

    @Test
    void 確認済みの請求書へ受領確認だけを再送したら現状を返す() {
        invoice.setReceivedConfirmedAt(LocalDateTime.of(2026, 12, 1, 10, 0));
        PortalInvoiceRegisterRequest request = new PortalInvoiceRegisterRequest();
        request.setReceivedConfirmed(true);

        assertEquals("INV-652", service.registerInvoice(10L, 3L, request).getInvoiceNo());
        verify(invoiceMapper, never()).update(any(), any());
    }

    @Test
    void 過去の支払予定日は登録できない() {
        PortalInvoiceRegisterRequest request = new PortalInvoiceRegisterRequest();
        request.setPaymentExpectedDate(LocalDate.of(2020, 1, 1));

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.registerInvoice(10L, 3L, request));

        assertEquals(400, e.getCode());
        verify(invoiceMapper, never()).update(any(), any());
    }

    @Test
    void 問い合わせの登録で社内の組織へ通知し本文は通知へ載せない() {
        when(invoiceMapper.selectOrganizationIdsByInvoiceId(eq(10L), any())).thenReturn(List.of(7L));
        PortalInvoiceRegisterRequest request = new PortalInvoiceRegisterRequest();
        request.setInquiry("支払条件を確認させてください");

        service.registerInvoice(10L, 3L, request);

        verify(notifications).publishToOrganization(eq(7L), eq("PORTAL_INVOICE_INQUIRY"), any(),
                argThat(message -> message.contains("INV-652") && !message.contains("支払条件を確認")),
                eq("/invoice?month=2026-11"), any());
    }

    @Test
    void 明細の組織が無ければ請求書の作成者へ通知する() {
        invoice.setCreatedBy(42L);
        when(sysUserMapper.selectById(42L)).thenReturn(user(42L, "default", 1, "営業"));
        when(menuCacheService.getMenuKeysByRole("営業")).thenReturn(List.of("invoice", "contract"));
        when(invoiceMapper.selectOrganizationIdsByInvoiceId(eq(10L), any())).thenReturn(List.of());
        PortalInvoiceRegisterRequest request = new PortalInvoiceRegisterRequest();
        request.setInquiry("金額の内訳を教えてください");

        service.registerInvoice(10L, 3L, request);

        // monthで対象月へ絞る。invoiceIdは督促モーダルを開くため付けない。
        verify(notifications).publishToUser(eq(42L), eq("PORTAL_INVOICE_INQUIRY"), any(), any(),
                eq("/invoice?month=2026-11"), any());
    }

    @Test
    void 受領確認だけの登録では問い合わせ通知を出さない() {
        PortalInvoiceRegisterRequest request = new PortalInvoiceRegisterRequest();
        request.setReceivedConfirmed(true);

        service.registerInvoice(10L, 3L, request);

        verify(notifications, never()).publishToOrganization(any(), any(), any(), any(), any(), any());
        verify(notifications, never()).publishToUser(any(), any(), any(), any(), any(), any());
    }

    @Test
    void 作成者が見られない状態なら管理者とマネージャーへ倒す() {
        // #652 無効化・別tenant・請求書menuなし・行なしのどれでも、誰も見ない通知にしない。
        when(invoiceMapper.selectOrganizationIdsByInvoiceId(eq(10L), any())).thenReturn(List.of());
        when(sysUserMapper.selectList(any())).thenReturn(List.of(
                user(1L, "default", 1, "管理者"), user(2L, "default", 1, "マネージャー")));
        when(menuCacheService.getMenuKeysByRole("HR")).thenReturn(List.of("engineer"));
        List<com.ses.entity.SysUser> creators = java.util.Arrays.asList(
                user(42L, "default", 0, "営業"), user(42L, "other-tenant", 1, "営業"),
                user(42L, "default", 1, "HR"), null);
        for (com.ses.entity.SysUser creator : creators) {
            org.mockito.Mockito.clearInvocations(notifications);
            invoice.setCreatedBy(42L);
            invoice.setPortalInquiry(null);
            when(sysUserMapper.selectById(42L)).thenReturn(creator);
            PortalInvoiceRegisterRequest request = new PortalInvoiceRegisterRequest();
            request.setInquiry("金額の内訳を教えてください " + System.nanoTime());
            service.registerInvoice(10L, 3L, request);
            verify(notifications, never()).publishToUser(eq(42L), any(), any(), any(), any(), any());
            verify(notifications).publishToUser(eq(1L), eq("PORTAL_INVOICE_INQUIRY"), any(), any(),
                    eq("/invoice?month=2026-11"), any());
            verify(notifications).publishToUser(eq(2L), eq("PORTAL_INVOICE_INQUIRY"), any(), any(),
                    eq("/invoice?month=2026-11"), any());
        }
    }

    @Test
    void 作成者が管理者ならmenu設定によらず本人へ通知する() {
        invoice.setCreatedBy(42L);
        when(sysUserMapper.selectById(42L)).thenReturn(user(42L, "default", 1, "管理者"));
        when(menuCacheService.getMenuKeysByRole("管理者")).thenReturn(List.of());
        when(invoiceMapper.selectOrganizationIdsByInvoiceId(eq(10L), any())).thenReturn(List.of());
        PortalInvoiceRegisterRequest request = new PortalInvoiceRegisterRequest();
        request.setInquiry("金額の内訳を教えてください");

        service.registerInvoice(10L, 3L, request);

        verify(notifications).publishToUser(eq(42L), eq("PORTAL_INVOICE_INQUIRY"), any(), any(),
                eq("/invoice?month=2026-11"), any());
    }

    @Test
    void 請求月の形式が不正なら絞り込みなしの一覧へリンクする() {
        org.junit.jupiter.api.Assertions.assertEquals("/invoice?month=2026-11",
                com.ses.common.constant.NotificationLinks.invoiceMonth("2026-11"));
        for (String bad : new String[]{null, "", "2026-13", "2026-11&invoiceId=10", "202611"}) {
            org.junit.jupiter.api.Assertions.assertEquals("/invoice",
                    com.ses.common.constant.NotificationLinks.invoiceMonth(bad), String.valueOf(bad));
        }
    }

    private static com.ses.entity.SysUser user(Long id, String tenantId, int status, String role) {
        com.ses.entity.SysUser user = new com.ses.entity.SysUser();
        user.setId(id);
        user.setTenantId(tenantId);
        user.setStatus(status);
        user.setRole(role);
        return user;
    }
}
