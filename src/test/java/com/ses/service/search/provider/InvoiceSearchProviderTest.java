package com.ses.service.search.provider;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.dto.search.GlobalSearchResultDTO;
import com.ses.entity.Invoice;
import com.ses.mapper.InvoiceMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.security.DataScopeService;
import com.ses.service.security.LegalEntityContextService;
import com.ses.service.security.OrganizationScopeService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/** #1542: 横断検索の請求書は組織範囲内だけを返すこと。 */
@ExtendWith(MockitoExtension.class)
class InvoiceSearchProviderTest {

    @Mock private InvoiceMapper invoiceMapper;
    @Mock private DataScopeService dataScopeService;
    @Mock private LegalEntityContextService legalEntityContextService;
    @Mock private OrganizationScopeService organizationScopeService;
    private InvoiceSearchProvider provider;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        provider = new InvoiceSearchProvider();
        ReflectionTestUtils.setField(provider, "invoiceMapper", invoiceMapper);
        ReflectionTestUtils.setField(provider, "dataScopeService", dataScopeService);
        ReflectionTestUtils.setField(provider, "legalEntityContextService", legalEntityContextService);
        ReflectionTestUtils.setField(provider, "organizationScopeService", organizationScopeService);
        when(legalEntityContextService.resolveLegalEntityIdForRead()).thenReturn(1L);
    }

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
    }

    private Invoice invoice(long id, String billingMonth) {
        Invoice inv = new Invoice();
        inv.setId(id);
        inv.setInvoiceNo("INV-2026-" + id);
        inv.setBillingMonth(billingMonth);
        inv.setStatus("入金済");
        return inv;
    }

    @Test
    void 組織範囲外の請求書は同じ顧客でも検索結果に出さない() {
        when(dataScopeService.isScoped()).thenReturn(true);
        when(dataScopeService.allowedCustomerIds()).thenReturn(Set.of(99L));
        when(organizationScopeService.hasFullAccess()).thenReturn(false);
        // 請求月の月初日時点の範囲: 2026-08 分は自部(1)だけ、2026-09 分は自部(3)だけ。
        when(organizationScopeService.allowedInvoiceIds(LocalDate.of(2026, 8, 1)))
                .thenReturn(Set.of(1L));
        when(organizationScopeService.allowedInvoiceIds(LocalDate.of(2026, 9, 1)))
                .thenReturn(Set.of(3L));
        Page<Invoice> page = new Page<>(1, 50);
        page.setRecords(List.of(invoice(2L, "2026-08"), invoice(1L, "2026-08"), invoice(3L, "2026-09")));
        when(invoiceMapper.selectPage(any(), any())).thenReturn(page);

        List<GlobalSearchResultDTO> results = provider.search("INV-2026", 10);

        assertEquals(List.of(1L, 3L), results.stream().map(GlobalSearchResultDTO::getId).toList());
    }

    @Test
    void 請求月が壊れた行があっても他の請求書は検索結果に出る() {
        when(dataScopeService.isScoped()).thenReturn(false);
        when(organizationScopeService.hasFullAccess()).thenReturn(false);
        when(organizationScopeService.allowedInvoiceIds(LocalDate.of(2026, 8, 1)))
                .thenReturn(Set.of(1L));
        Page<Invoice> page = new Page<>(1, 50);
        page.setRecords(List.of(invoice(9L, "2026-13"), invoice(1L, "2026-08")));
        when(invoiceMapper.selectPage(any(), any())).thenReturn(page);

        List<GlobalSearchResultDTO> results = provider.search("INV-2026", 10);

        assertEquals(List.of(1L), results.stream().map(GlobalSearchResultDTO::getId).toList());
    }

    @Test
    void 組織scope未配線ならfailClosedで空を返す() {
        ReflectionTestUtils.setField(provider, "organizationScopeService", null);

        assertEquals(List.of(), provider.search("INV-2026", 10));
    }
}
