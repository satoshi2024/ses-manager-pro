package com.ses.service.portal;

import com.ses.common.exception.BusinessException;
import com.ses.dto.portal.PortalBpAvailabilityDto;
import com.ses.dto.portal.PortalBpAvailabilityRequest;
import com.ses.entity.BpAvailability;
import com.ses.entity.BpCompany;
import com.ses.entity.SysUser;
import com.ses.mapper.BpAvailabilityMapper;
import com.ses.mapper.BpCompanyMapper;
import com.ses.mapper.BpPaymentMapper;
import com.ses.mapper.DocumentLinkMapper;
import com.ses.mapper.DocumentMapper;
import com.ses.mapper.DocumentVersionMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.BpCompanyService;
import com.ses.service.BpTermsResolver;
import com.ses.service.DocumentService;
import com.ses.service.NotificationService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.approval.ApprovalTargetAdapterRegistry;
import com.ses.service.portal.impl.PortalBpServiceImpl;
import com.ses.service.security.LegalEntityContextService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** #1205（社内通知）・#1206（二重保存・過去日）の回帰テスト。 */
@ExtendWith(MockitoExtension.class)
class Issue1205PortalBpNotifyAndDuplicateTest {

    @Mock private BpAvailabilityMapper availabilityMapper;
    @Mock private BpPaymentMapper paymentMapper;
    @Mock private BpCompanyMapper bpCompanyMapper;
    @Mock private DocumentLinkMapper documentLinkMapper;
    @Mock private DocumentVersionMapper documentVersionMapper;
    @Mock private DocumentMapper documentMapper;
    @Mock private BpCompanyService bpCompanyService;
    @Mock private BpTermsResolver bpTermsResolver;
    @Mock private DocumentService documentService;
    @Mock private ApprovalTargetAdapterRegistry approvalTargetAdapterRegistry;
    @Mock private LegalEntityContextService legalEntityContextService;
    @Mock private NotificationService notificationService;
    @Mock private SysUserMapper sysUserMapper;

    private PortalBpServiceImpl service;
    // 2026-09-11 09:00 JST
    private final Clock clock = Clock.fixed(Instant.parse("2026-09-11T00:00:00Z"), ZoneId.of("Asia/Tokyo"));

    @BeforeEach
    void setUp() {
        service = new PortalBpServiceImpl(
                availabilityMapper, paymentMapper, bpCompanyMapper, documentLinkMapper,
                documentVersionMapper, documentMapper, bpCompanyService, bpTermsResolver,
                documentService, approvalTargetAdapterRegistry, clock);
        AccountingTenantContextHolder.setTenantId("default");
        ReflectionTestUtils.setField(service, "legalEntityContextService", legalEntityContextService);
        @SuppressWarnings("unchecked")
        ObjectProvider<NotificationService> provider = org.mockito.Mockito.mock(ObjectProvider.class);
        // 二重保存・過去日では通知経路に入らないためlenientにする。
        org.mockito.Mockito.lenient().when(provider.getIfAvailable()).thenReturn(notificationService);
        ReflectionTestUtils.setField(service, "notificationServiceProvider", provider);
        ReflectionTestUtils.setField(service, "sysUserMapper", sysUserMapper);
    }

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
    }

    private void companyWithSales() {
        BpCompany company = BpCompany.builder().legalName("BP社").primarySalesUserId(7L).build();
        when(bpCompanyMapper.selectByIdForTenant(eq(10L), any())).thenReturn(company);
        SysUser sales = new SysUser();
        sales.setId(7L);
        sales.setTenantId("default");
        sales.setStatus(1);
        // 二重保存では宛先確認まで進まないためlenientにする。
        org.mockito.Mockito.lenient().when(sysUserMapper.selectById(7L)).thenReturn(sales);
    }

    private static PortalBpAvailabilityRequest request() {
        PortalBpAvailabilityRequest req = new PortalBpAvailabilityRequest();
        req.setInitialName("A.T");
        req.setUnitPrice(new BigDecimal("700000"));
        req.setAvailableFrom(LocalDate.of(2026, 10, 1));
        return req;
    }

    @Test
    void 空き要員の提出は担当営業へ通知される() {
        companyWithSales();
        when(legalEntityContextService.requireCurrentLegalEntityId()).thenReturn(42L);
        when(availabilityMapper.selectList(any())).thenReturn(List.of());

        service.createAvailability(10L, request());

        verify(availabilityMapper).insert(any(BpAvailability.class));
        verify(notificationService).publishToUser(eq(7L), eq("PORTAL_BP_AVAILABILITY"),
                contains("空き要員"), contains("A.T"),
                contains("/bp-availability/list"), any(), eq("bp-availability"));
    }

    @Test
    void 同じ内容の二重保存は既存の未確認を返し増やさない() {
        companyWithSales();
        when(legalEntityContextService.requireCurrentLegalEntityId()).thenReturn(42L);
        BpAvailability existing = new BpAvailability();
        existing.setId(99L);
        existing.setBpCompanyId(10L);
        existing.setTenantId("default");
        existing.setInitialName("A.T");
        existing.setUnitPrice(700000L);
        existing.setAvailableFrom(LocalDate.of(2026, 10, 1));
        existing.setStatus("未確認");
        when(availabilityMapper.selectList(any())).thenReturn(List.of(existing));

        PortalBpAvailabilityDto dto = service.createAvailability(10L, request());

        assertEquals(99L, dto.getId());
        verify(availabilityMapper, never()).insert(any(BpAvailability.class));
        verify(notificationService, never()).publishToUser(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void 開始可能日の過去日は断り今日は通る() {
        when(bpCompanyMapper.selectByIdForTenant(eq(10L), any()))
                .thenReturn(BpCompany.builder().legalName("BP社").build());
        PortalBpAvailabilityRequest past = request();
        past.setAvailableFrom(LocalDate.of(2020, 1, 1));
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.createAvailability(10L, past));
        assertEquals(400, ex.getCode());
        assertEquals("error.portal.bp.availableFromPast", ex.getMessage());
        verify(availabilityMapper, never()).insert(any(BpAvailability.class));

        when(legalEntityContextService.requireCurrentLegalEntityId()).thenReturn(42L);
        when(availabilityMapper.selectList(any())).thenReturn(List.of());
        PortalBpAvailabilityRequest today = request();
        today.setAvailableFrom(LocalDate.of(2026, 9, 11));
        service.createAvailability(10L, today);
        verify(availabilityMapper).insert(any(BpAvailability.class));
    }
}
