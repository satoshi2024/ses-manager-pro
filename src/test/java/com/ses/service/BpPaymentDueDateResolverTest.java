package com.ses.service;

import com.ses.entity.BpTerms;
import com.ses.entity.Contract;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.YearMonth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 支払期日の単一解決経路（#827）: 検査・印字・snapshot が同じ期日を見ることの固定。
 */
class BpPaymentDueDateResolverTest {

    private BpTerms terms(int offset, Integer day) {
        BpTerms terms = new BpTerms();
        terms.setPaymentMonthOffset(offset);
        terms.setPaymentDay(day);
        return terms;
    }

    @Test
    void 有効な規則があれば契約の具体日より規則を優先する() {
        Contract contract = new Contract();
        contract.setPaymentDueDate(LocalDate.of(2026, 6, 15));

        BpPaymentDueDateResolver.Resolved resolved = BpPaymentDueDateResolver.resolve(
                contract, terms(3, 31), YearMonth.of(2026, 5));

        assertTrue(resolved.fromTermsRule());
        assertEquals(LocalDate.of(2026, 8, 31), resolved.dueDate());
        assertEquals(3, resolved.monthOffset());
        assertEquals(31, resolved.paymentDay());
    }

    @Test
    void 規則が無いか支払日が曖昧なら契約の具体日にfallbackする() {
        Contract contract = new Contract();
        contract.setPaymentDueDate(LocalDate.of(2026, 6, 15));

        BpPaymentDueDateResolver.Resolved noTerms = BpPaymentDueDateResolver.resolve(
                contract, null, YearMonth.of(2026, 5));
        assertFalse(noTerms.fromTermsRule());
        assertEquals(LocalDate.of(2026, 6, 15), noTerms.dueDate());

        BpPaymentDueDateResolver.Resolved vagueDay = BpPaymentDueDateResolver.resolve(
                contract, terms(1, 0), YearMonth.of(2026, 5));
        assertFalse(vagueDay.fromTermsRule());
        assertEquals(LocalDate.of(2026, 6, 15), vagueDay.dueDate());
    }

    @Test
    void どちらも無ければ未定で月末日は対象月に丸める() {
        assertNull(BpPaymentDueDateResolver.resolve(new Contract(), null, YearMonth.of(2026, 5)).dueDate());
        assertEquals(LocalDate.of(2026, 2, 28), BpPaymentDueDateResolver.resolve(
                new Contract(), terms(1, 31), YearMonth.of(2026, 1)).dueDate());
    }
}
