package com.ses.service.impl;

import com.ses.entity.CustomerContact;
import com.ses.mapper.CustomerContactMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.service.security.AuthorizationService;
import com.ses.service.security.DataScopeService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import com.ses.service.accounting.AccountingTenantContextHolder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class CustomerContactServiceImplTest {
    @Mock private CustomerContactMapper mapper;
    @Mock private CustomerMapper customerMapper;
    @Mock private DataScopeService dataScopeService;
    @Mock private AuthorizationService authorizationService;
    @Mock private com.ses.service.security.TenantOwnershipResolver tenantOwnershipResolver;

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.clear();
    }

    @Test
    void rolesJsonは5値配列へ正規化して保存する() {
    CustomerContactServiceImpl service = service();
        CustomerContact saved = contact("[\"決裁者\",\"請求\"]");
        when(mapper.insert(any(CustomerContact.class))).thenAnswer(invocation -> {
            CustomerContact value = invocation.getArgument(0);
            value.setId(1L);
            return 1;
        });
        when(mapper.selectByIdForTenant(1L, 10L, "default")).thenReturn(saved);

        com.ses.dto.customer.CustomerContactSaveRequest request = request("[\"請求\",\"決裁者\"]");
        service.create(10L, request);

        ArgumentCaptor<CustomerContact> captor = ArgumentCaptor.forClass(CustomerContact.class);
        verify(mapper).insert(captor.capture());
        assertEquals("[\"請求\",\"決裁者\"]", captor.getValue().getRolesJson());
    }

    @Test
    void 不正なrolesJsonは400で拒否する() {
        CustomerContactServiceImpl service = service();
        com.ses.dto.customer.CustomerContactSaveRequest request = request("決裁者,調達");

        var exception = assertThrows(com.ses.common.exception.BusinessException.class,
                () -> service.create(10L, request));
        assertEquals(400, exception.getCode());
        verify(mapper, never()).insert(any(CustomerContact.class));
    }

    @Test
    void PIIはaction許可時だけ平文で画面DTOへ返す() {
        CustomerContactServiceImpl service = service();
        when(mapper.selectListForTenant(any(), any(), any(), any(), any())).thenReturn(List.of(contact("[]")));
        when(authorizationService.isAllowed(any(), eq("customer.pii.view"))).thenReturn(false);

        var masked = service.list(10L, LocalDate.of(2026, 1, 1)).get(0);
        assertEquals("t***@example.com", masked.getEmail());
        assertEquals("***5678", masked.getPhone());

        when(authorizationService.isAllowed(any(), eq("customer.pii.view"))).thenReturn(true);
        var plain = service.list(10L, LocalDate.of(2026, 1, 1)).get(0);
        assertEquals("taro@example.com", plain.getEmail());
        assertEquals("090-1234-5678", plain.getPhone());
    }

    @Test
    void duplicateCandidatesはNFKC正規化で全角emailを同一視する() {
        CustomerContactServiceImpl service = service();
        CustomerContact existing = contact("[]");
        existing.setEmail("test@example.com");
        when(mapper.selectListForTenant(any(), any(), any(), any(), any())).thenReturn(List.of(existing));
        when(authorizationService.isAllowed(any(), eq("customer.pii.view"))).thenReturn(true);

        var candidates = service.duplicateCandidates(10L, "ｔｅｓｔ＠example.com", null, null);

        assertEquals(1, candidates.size());
        assertEquals(existing.getId(), candidates.get(0).getId());
        assertEquals("test@example.com", candidates.get(0).getEmail());
    }

    @Test
    void duplicateCandidatesはNFKC正規化で全角phoneを同一視する() {
        CustomerContactServiceImpl service = service();
        CustomerContact existing = contact("[]");
        existing.setPhone("03-1234-5678");
        when(mapper.selectListForTenant(any(), any(), any(), any(), any())).thenReturn(List.of(existing));
        when(authorizationService.isAllowed(any(), eq("customer.pii.view"))).thenReturn(true);

        var candidates = service.duplicateCandidates(10L, null, "０３－１２３４－５６７８", null);

        assertEquals(1, candidates.size());
        assertEquals(existing.getId(), candidates.get(0).getId());
    }

    @Test
    void 電話番号でない文字列は400で拒否し登録しない() {
        CustomerContactServiceImpl service = service();
        for (String invalid : new String[]{"abc-phone", "090-1234-567a", "12-34", "0123456789012345"}) {
            var request = request("[]");
            request.setPhone(invalid);
            var exception = assertThrows(com.ses.common.exception.BusinessException.class,
                    () -> service.create(10L, request), invalid);
            assertEquals(400, exception.getCode());
            assertEquals("error.crm.contact.validation.phoneInvalid", exception.getMessageKey());
        }
        verify(mapper, never()).insert(any(CustomerContact.class));
    }

    @Test
    void 国内_国際_全角の電話番号は受け付ける() {
        CustomerContactServiceImpl service = service();
        when(mapper.insert(any(CustomerContact.class))).thenAnswer(invocation -> {
            CustomerContact value = invocation.getArgument(0);
            value.setId(1L);
            return 1;
        });
        when(mapper.selectByIdForTenant(1L, 10L, "default")).thenReturn(contact("[]"));
        for (String valid : new String[]{"03-1234-5678", "090 1234 5678", "+81 (3) 1234-5678", "０３－１２３４－５６７８"}) {
            var request = request("[]");
            request.setPhone(valid);
            service.create(10L, request);
        }
        verify(mapper, times(4)).insert(any(CustomerContact.class));
    }

    @Test
    void マスク表示の電話番号を送り返す更新は形式検査で妨げない() {
        CustomerContactServiceImpl service = service();
        CustomerContact current = contact("[]");
        when(mapper.selectForUpdateForTenant(1L, 10L, "default")).thenReturn(current);
        when(mapper.updateByIdForTenant(any(), any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(1);
        when(mapper.selectByIdForTenant(1L, 10L, "default")).thenReturn(current);
        when(authorizationService.isAllowed(any(), eq("customer.pii.view"))).thenReturn(false);
        var request = request("[]");
        request.setPhone("***5678");
        request.setVersion(1);

        service.update(10L, 1L, request);

        verify(mapper).updateByIdForTenant(eq(1L), eq(10L), eq("default"), eq(1), any(), any(), any(),
                eq("090-1234-5678"), any());
    }

    /** #1217: 主担当の解決はメールのある主担当だけを返し、表示マスクを掛けない。 */
    @Test
    void resolvePrimaryRecipientはメールのある主担当を返す() {
        CustomerContactServiceImpl service = service();
        CustomerContact primaryWithoutEmail = contact("[]");
        primaryWithoutEmail.setId(2L);
        primaryWithoutEmail.setPrimaryFlag(1);
        primaryWithoutEmail.setEmail(null);
        CustomerContact primary = contact("[]");
        primary.setId(3L);
        primary.setPrimaryFlag(1);
        primary.setEmail("primary@example.com");
        CustomerContact other = contact("[]");
        other.setId(4L);
        other.setEmail("other@example.com");
        when(mapper.selectListForTenant(eq(10L), eq("default"), eq("有効"), any(), any()))
                .thenReturn(List.of(primaryWithoutEmail, primary, other));

        var recipient = service.resolvePrimaryRecipient(10L, LocalDate.of(2026, 1, 1));

        assertEquals(3L, recipient.contactId());
        assertEquals("primary@example.com", recipient.email());
    }

    @Test
    void resolvePrimaryRecipientは主担当が居なければnullを返す() {
        CustomerContactServiceImpl service = service();
        when(mapper.selectListForTenant(eq(10L), eq("default"), eq("有効"), any(), any()))
                .thenReturn(List.of(contact("[]")));

        org.junit.jupiter.api.Assertions.assertNull(
                service.resolvePrimaryRecipient(10L, LocalDate.of(2026, 1, 1)));
    }

    /** #1556: 退職扱いの担当者を編集保存しても「有効」に戻らない（リクエストの status は使わない）。 */
    @Test
    void 更新では退職状態を保ち主担当も付け戻さない() {
        CustomerContactServiceImpl service = service();
        CustomerContact current = contact("[]");
        current.setStatus("退職");
        current.setValidTo(LocalDate.of(2026, 6, 30));
        when(mapper.selectForUpdateForTenant(1L, 10L, "default")).thenReturn(current);
        when(mapper.updateByIdForTenant(any(), any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(1);
        when(mapper.selectByIdForTenant(1L, 10L, "default")).thenReturn(current);
        var request = request("[]"); // 画面が固定で送っていた status=有効・主担当チェック
        request.setPrimaryFlag(1);
        request.setValidTo(LocalDate.of(2026, 6, 30));
        request.setVersion(1);

        service.update(10L, 1L, request);

        ArgumentCaptor<com.ses.dto.customer.CustomerContactSaveRequest> captor =
                ArgumentCaptor.forClass(com.ses.dto.customer.CustomerContactSaveRequest.class);
        verify(mapper).updateByIdForTenant(eq(1L), eq(10L), eq("default"), eq(1), captor.capture(),
                any(), any(), any(), eq(0));
        assertEquals("退職", captor.getValue().getStatus());
    }

    private CustomerContactServiceImpl service() {
        AccountingTenantContextHolder.setTenantId("default");
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("sales", "n/a"));
        lenient().when(customerMapper.selectByIdForTenant(10L, "default"))
                .thenReturn(new com.ses.entity.Customer());
        lenient().when(customerMapper.selectByIdForUpdateForTenant(10L, "default"))
                .thenReturn(new com.ses.entity.Customer());
        lenient().when(tenantOwnershipResolver.selectCustomer("default", 10L))
                .thenReturn(new com.ses.entity.Customer());
        lenient().when(mapper.selectListForTenant(org.mockito.ArgumentMatchers.eq(10L),
                org.mockito.ArgumentMatchers.eq("default"), any(), any(), any())).thenReturn(List.of());
        return new CustomerContactServiceImpl(mapper, customerMapper, dataScopeService, authorizationService,
                Clock.systemUTC(), tenantOwnershipResolver);
    }

    private com.ses.dto.customer.CustomerContactSaveRequest request(String rolesJson) {
        var request = new com.ses.dto.customer.CustomerContactSaveRequest();
        request.setName("担当者");
        request.setRolesJson(rolesJson);
        request.setValidFrom(LocalDate.of(2026, 1, 1));
        request.setStatus("有効");
        request.setPrimaryFlag(0);
        return request;
    }

    private CustomerContact contact(String rolesJson) {
        CustomerContact value = new CustomerContact();
        value.setId(1L);
        value.setCustomerId(10L);
        value.setName("担当者");
        value.setRolesJson(rolesJson);
        value.setEmail("taro@example.com");
        value.setPhone("090-1234-5678");
        value.setValidFrom(LocalDate.of(2026, 1, 1));
        value.setStatus("有効");
        value.setPrimaryFlag(0);
        value.setVersion(1);
        return value;
    }
}
