package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.entity.Customer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 顧客の支払サイト・既定件名・振込先上書き（#824）の正規化と検証。
 */
class CustomerBillingTermsTest {

    @Test
    void 空文字は未設定へ倒し前後空白を除く() {
        Customer customer = new Customer();
        customer.setPaymentClosingDay(99);
        customer.setPaymentMonthOffset(1);
        customer.setPaymentDay(31);
        customer.setDefaultSubject("  システム開発支援業務  ");
        customer.setBankNameOverride(" 上書き銀行 ");
        customer.setAccountNumberOverride(" 1234567 ");

        CustomerServiceImpl.normalizeBillingTerms(customer);

        assertEquals("システム開発支援業務", customer.getDefaultSubject());
        assertEquals("上書き銀行", customer.getBankNameOverride());
        assertEquals("1234567", customer.getAccountNumberOverride());
    }

    @Test
    void 締め日と支払日は1から31か99だけ受け付ける() {
        Customer customer = new Customer();
        customer.setPaymentMonthOffset(1);
        customer.setPaymentDay(32);
        assertThrows(BusinessException.class,
                () -> CustomerServiceImpl.normalizeBillingTerms(customer));

        customer.setPaymentDay(99);
        customer.setPaymentClosingDay(0);
        assertThrows(BusinessException.class,
                () -> CustomerServiceImpl.normalizeBillingTerms(customer));
    }

    @Test
    void 支払月は0から12だけ受け付ける() {
        Customer customer = new Customer();
        customer.setPaymentDay(99);
        customer.setPaymentMonthOffset(13);
        assertThrows(BusinessException.class,
                () -> CustomerServiceImpl.normalizeBillingTerms(customer));

        customer.setPaymentMonthOffset(-1);
        assertThrows(BusinessException.class,
                () -> CustomerServiceImpl.normalizeBillingTerms(customer));
    }

    @Test
    void 支払月と支払日は対でなければ拒否する() {
        Customer customer = new Customer();
        customer.setPaymentDay(99);
        assertThrows(BusinessException.class,
                () -> CustomerServiceImpl.normalizeBillingTerms(customer));

        customer.setPaymentDay(null);
        customer.setPaymentMonthOffset(1);
        assertThrows(BusinessException.class,
                () -> CustomerServiceImpl.normalizeBillingTerms(customer));
    }

    @Test
    void 振込先上書きは銀行名と口座番号が必須で形式も検査する() {
        Customer customer = new Customer();
        customer.setAccountNumberOverride("1234567");
        assertThrows(BusinessException.class,
                () -> CustomerServiceImpl.normalizeBillingTerms(customer));

        customer.setBankNameOverride("上書き銀行");
        customer.setAccountNumberOverride("abc123");
        assertThrows(BusinessException.class,
                () -> CustomerServiceImpl.normalizeBillingTerms(customer));
    }

    @Test
    void 振込先上書きの変更は管理者だけに限る() {
        Customer current = new Customer();
        Customer next = new Customer();
        next.setBankNameOverride("上書き銀行");
        next.setAccountNumberOverride("1234567");
        try {
            setRole("営業");
            BusinessException denied = assertThrows(BusinessException.class,
                    () -> CustomerServiceImpl.assertBankOverrideChangeAllowed(current, next));
            assertEquals(403, denied.getCode());
            // 既存上書きを消す変更も管理者限定。
            BusinessException clearDenied = assertThrows(BusinessException.class,
                    () -> CustomerServiceImpl.assertBankOverrideChangeAllowed(next, current));
            assertEquals(403, clearDenied.getCode());
            // 値が変わらなければ通常の顧客編集として通る。
            Customer same = new Customer();
            same.setBankNameOverride("上書き銀行");
            same.setAccountNumberOverride("1234567");
            CustomerServiceImpl.assertBankOverrideChangeAllowed(next, same);
            setRole("管理者");
            CustomerServiceImpl.assertBankOverrideChangeAllowed(current, next);
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    @Test
    void 基本契約名は前後空白を除き空文字は未設定へ倒す() {
        Customer customer = new Customer();
        customer.setBasicContractName("  業務委託基本契約  ");
        customer.setBasicContractDate(java.time.LocalDate.of(2026, 4, 1));
        CustomerServiceImpl.normalizeBillingTerms(customer);
        assertEquals("業務委託基本契約", customer.getBasicContractName());
        assertEquals(java.time.LocalDate.of(2026, 4, 1), customer.getBasicContractDate());

        customer.setBasicContractName("   ");
        CustomerServiceImpl.normalizeBillingTerms(customer);
        assertNull(customer.getBasicContractName());
    }

    private static void setRole(String role) {
        var authorities = java.util.List.of(
                new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_" + role));
        org.springframework.security.core.context.SecurityContextHolder.getContext()
                .setAuthentication(new org.springframework.security.authentication
                        .UsernamePasswordAuthenticationToken("user", null, authorities));
    }
}
