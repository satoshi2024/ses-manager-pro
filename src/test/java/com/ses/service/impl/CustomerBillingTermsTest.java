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
        customer.setBankNameOverride("  ");
        customer.setAccountNumberOverride(" 1234567 ");

        CustomerServiceImpl.normalizeBillingTerms(customer);

        assertEquals("システム開発支援業務", customer.getDefaultSubject());
        assertNull(customer.getBankNameOverride());
        assertEquals("1234567", customer.getAccountNumberOverride());
    }

    @Test
    void 締め日と支払日は1から31か99だけ受け付ける() {
        Customer customer = new Customer();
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
        customer.setPaymentMonthOffset(13);
        assertThrows(BusinessException.class,
                () -> CustomerServiceImpl.normalizeBillingTerms(customer));

        customer.setPaymentMonthOffset(-1);
        assertThrows(BusinessException.class,
                () -> CustomerServiceImpl.normalizeBillingTerms(customer));
    }
}
