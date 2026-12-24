package com.ses.portal;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.exception.BusinessException;
import com.ses.dto.portal.PortalContractDto;
import com.ses.entity.Acceptance;
import com.ses.entity.Contract;
import com.ses.entity.SysUser;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.DocumentLinkMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.AcceptanceService;
import com.ses.service.DocumentService;
import com.ses.service.MenuCacheService;
import com.ses.service.NotificationService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.cloudsign.CloudSignStatusMapper;
import com.ses.service.portal.impl.PortalCustomerServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #1196（検収・差戻しの社内通知）・#1197（契約一覧の電子署名表示）・
 * #1207（契約書PDFの許可リスト）の回帰テスト。
 */
class PortalCustomerBug1196Test {

    private final ContractMapper contractMapper = mock(ContractMapper.class);
    private final DocumentLinkMapper documentLinkMapper = mock(DocumentLinkMapper.class);
    private final AcceptanceService acceptanceService = mock(AcceptanceService.class);
    private final DocumentService documentService = mock(DocumentService.class);
    private final NotificationService notifications = mock(NotificationService.class);
    private final SysUserMapper sysUserMapper = mock(SysUserMapper.class);
    private final MenuCacheService menuCacheService = mock(MenuCacheService.class);
    private PortalCustomerServiceImpl service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        ObjectProvider<NotificationService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(notifications);
        Clock clock = Clock.fixed(Instant.parse("2026-12-24T00:00:00Z"), ZoneId.of("Asia/Tokyo"));
        service = new PortalCustomerServiceImpl(
                mock(com.ses.mapper.QuotationMapper.class), mock(com.ses.mapper.SalesOrderMapper.class),
                contractMapper, mock(com.ses.mapper.InvoiceMapper.class),
                documentLinkMapper, acceptanceService,
                documentService, mock(com.ses.service.QuotationPdfService.class),
                mock(com.ses.service.InvoicePdfService.class), mock(com.ses.service.InvoiceService.class),
                new CloudSignStatusMapper(), clock, provider,
                sysUserMapper, menuCacheService);
        when(menuCacheService.getMenuKeysByRole("営業")).thenReturn(List.of("acceptance", "contract"));
    }

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
    }

    // ===== #1197 =====

    @Test
    void 契約一覧の電子署名状態は番号ではなく業務状態で返る() {
        Page<PortalContractDto> page = new Page<>(1, 10, 5);
        page.setRecords(List.of(
                dtoWithEsign("1"), dtoWithEsign("2"), dtoWithEsign("3"),
                dtoWithEsign(null), dtoWithEsign("9")));
        when(contractMapper.selectPortalPageDto(any(), eq(3L), eq(null), eq("default"))).thenReturn(page);

        List<PortalContractDto> records = service.contracts(1, 10, 3L, null).getRecords();

        assertEquals("先方確認中", records.get(0).getEsignStatus());
        assertEquals("締結済", records.get(1).getEsignStatus());
        assertEquals("取消・却下", records.get(2).getEsignStatus());
        // 電子署名の記録が無い契約はnullのまま（画面の「未実施」表示を保つ）
        assertNull(records.get(3).getEsignStatus());
        assertEquals("要確認", records.get(4).getEsignStatus());
    }

    @Test
    void 契約詳細でも電子署名の記録が無ければnullのまま() {
        when(contractMapper.selectPortalDetailDto(10L, 3L, "default")).thenReturn(dtoWithEsign(null));

        assertNull(service.contract(10L, 3L).getEsignStatus());
    }

    private static PortalContractDto dtoWithEsign(String esignStatus) {
        PortalContractDto dto = new PortalContractDto();
        dto.setEsignStatus(esignStatus);
        return dto;
    }

    // ===== #1207 =====

    @Test
    void 契約書PDFは許可リストの候補だけを優先順に開く() throws Exception {
        when(contractMapper.selectPortalDetailDto(10L, 3L, "default")).thenReturn(new PortalContractDto());
        when(documentLinkMapper.findPortalCustomerContractDocumentIds("default", 10L, 3L))
                .thenReturn(List.of(5L, 6L));
        when(documentService.download(5L, null))
                .thenThrow(BusinessException.of(403, "error.file.scanNotReady"));
        when(documentService.download(6L, null))
                .thenReturn(new ByteArrayInputStream("signed".getBytes(StandardCharsets.UTF_8)));

        String body = new String(service.contractDocumentPdf(10L, 3L).readAllBytes(), StandardCharsets.UTF_8);

        assertEquals("signed", body);
        // 種別を見ない旧経路（契約リンクの全件）へ戻らない
        verify(documentLinkMapper, never()).findDocumentIdsByTargetForTenant(any(), eq("CONTRACT"), any());
    }

    @Test
    void 渡してよい文書が無ければ契約書PDFは404で何も開かない() {
        when(contractMapper.selectPortalDetailDto(10L, 3L, "default")).thenReturn(new PortalContractDto());
        when(documentLinkMapper.findPortalCustomerContractDocumentIds("default", 10L, 3L))
                .thenReturn(List.of());

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.contractDocumentPdf(10L, 3L));

        assertEquals(404, e.getCode());
        verify(documentService, never()).download(any(), any());
    }

    // ===== #1196 =====

    @Test
    void 差戻しで担当営業と提出者へ通知し理由本文は載せない() {
        Acceptance acceptance = acceptance(11L, 7, 42L);
        acceptance.setRejectComment("工数が誤っています");
        when(acceptanceService.portalReject(11L, "工数が誤っています", 3L)).thenReturn(acceptance);
        when(contractMapper.selectByIdForTenant(10L, "default")).thenReturn(contract(99L));
        when(sysUserMapper.selectById(99L)).thenReturn(user(99L, "default", 1, "営業"));
        when(sysUserMapper.selectById(42L)).thenReturn(user(42L, "default", 1, "営業"));

        service.portalReject(11L, "工数が誤っています", 3L);

        for (Long userId : List.of(99L, 42L)) {
            verify(notifications).publishToUser(eq(userId), eq("ACCEPTANCE_REJECTED"), eq("検収差戻し"),
                    argThat(message -> message.contains("notification.msg.ACCEPTANCE_PORTAL_REJECTED")
                            && message.contains("C-202701-0004") && message.contains("2026-12")
                            && !message.contains("工数が誤っています")),
                    eq("/acceptance?workMonth=2026-12&acceptanceId=11"),
                    eq("ACCEPTANCE_REJECTED:11:v7#u" + userId));
        }
    }

    @Test
    void 検収でも担当営業と提出者へ通知する() {
        Acceptance acceptance = acceptance(11L, 8, 42L);
        when(acceptanceService.portalAccept(11L, 5L, 3L)).thenReturn(acceptance);
        when(contractMapper.selectByIdForTenant(10L, "default")).thenReturn(contract(99L));
        when(sysUserMapper.selectById(99L)).thenReturn(user(99L, "default", 1, "営業"));
        when(sysUserMapper.selectById(42L)).thenReturn(user(42L, "default", 1, "営業"));

        service.portalAccept(11L, 5L, 3L);

        verify(notifications).publishToUser(eq(99L), eq("ACCEPTANCE_ACCEPTED"), eq("検収完了"),
                argThat(message -> message.contains("notification.msg.ACCEPTANCE_PORTAL_ACCEPTED")),
                eq("/acceptance?workMonth=2026-12&acceptanceId=11"),
                eq("ACCEPTANCE_ACCEPTED:11:v8#u99"));
        verify(notifications).publishToUser(eq(42L), eq("ACCEPTANCE_ACCEPTED"), eq("検収完了"),
                any(), any(), eq("ACCEPTANCE_ACCEPTED:11:v8#u42"));
    }

    @Test
    void 担当営業と提出者が同じ人なら通知は1件だけ() {
        Acceptance acceptance = acceptance(11L, 7, 99L);
        when(acceptanceService.portalReject(11L, "理由", 3L)).thenReturn(acceptance);
        when(contractMapper.selectByIdForTenant(10L, "default")).thenReturn(contract(99L));
        when(sysUserMapper.selectById(99L)).thenReturn(user(99L, "default", 1, "営業"));

        service.portalReject(11L, "理由", 3L);

        verify(notifications, times(1)).publishToUser(eq(99L), any(), any(), any(), any(), any());
    }

    @Test
    void 宛先が見られない状態なら管理者とマネージャーへ倒す() {
        // 担当営業は無効化済み、提出者は別tenant。誰にも届かない状態にしない。
        Acceptance acceptance = acceptance(11L, 7, 42L);
        when(acceptanceService.portalReject(11L, "理由", 3L)).thenReturn(acceptance);
        when(contractMapper.selectByIdForTenant(10L, "default")).thenReturn(contract(99L));
        when(sysUserMapper.selectById(99L)).thenReturn(user(99L, "default", 0, "営業"));
        when(sysUserMapper.selectById(42L)).thenReturn(user(42L, "other-tenant", 1, "営業"));
        when(sysUserMapper.selectList(any())).thenReturn(List.of(
                user(1L, "default", 1, "管理者"), user(2L, "default", 1, "マネージャー")));

        service.portalReject(11L, "理由", 3L);

        verify(notifications, never()).publishToUser(eq(99L), any(), any(), any(), any(), any());
        verify(notifications, never()).publishToUser(eq(42L), any(), any(), any(), any(), any());
        verify(notifications).publishToUser(eq(1L), eq("ACCEPTANCE_REJECTED"), any(), any(), any(), any());
        verify(notifications).publishToUser(eq(2L), eq("ACCEPTANCE_REJECTED"), any(), any(), any(), any());
    }

    private static Acceptance acceptance(Long id, int version, Long submittedBy) {
        Acceptance acceptance = new Acceptance();
        acceptance.setId(id);
        acceptance.setContractId(10L);
        acceptance.setWorkMonth("2026-12");
        acceptance.setVersion(version);
        acceptance.setSubmittedBy(submittedBy);
        return acceptance;
    }

    private static Contract contract(Long salesUserId) {
        Contract contract = new Contract();
        contract.setId(10L);
        contract.setContractNo("C-202701-0004");
        contract.setSalesUserId(salesUserId);
        return contract;
    }

    private static SysUser user(Long id, String tenantId, int status, String role) {
        SysUser user = new SysUser();
        user.setId(id);
        user.setTenantId(tenantId);
        user.setStatus(status);
        user.setRole(role);
        return user;
    }
}
