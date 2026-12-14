package com.ses.crm;

import com.ses.dto.crm.OpportunitySaveRequest;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** #541: 商機の金額・人数・期間の範囲外が項目別のメッセージキーで400になること。 */
class OpportunitySaveRequestValidationTest {

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    private OpportunitySaveRequest valid() {
        OpportunitySaveRequest request = new OpportunitySaveRequest();
        request.setCustomerId(1L);
        request.setTitle("QA商機");
        request.setRequiredCount(1);
        request.setDurationMonths(6);
        request.setUnitPrice(new BigDecimal("800000"));
        request.setExpectedAmount(new BigDecimal("4800000"));
        request.setProbability(20);
        return request;
    }

    private Set<String> messages(OpportunitySaveRequest request) {
        return validator.validate(request).stream()
                .map(v -> v.getMessage()).collect(Collectors.toSet());
    }

    @Test
    void validRequestHasNoErrors() {
        assertTrue(messages(valid()).isEmpty());
        OpportunitySaveRequest zero = valid();
        zero.setUnitPrice(BigDecimal.ZERO);
        zero.setExpectedAmount(BigDecimal.ZERO);
        zero.setDurationMonths(null);
        assertTrue(messages(zero).isEmpty(), "単価・見込金額0、期間未入力は許容する");
    }

    @Test
    void negativeAmountsAndNonPositiveCountsAreRejectedWithFieldKeys() {
        OpportunitySaveRequest request = valid();
        request.setUnitPrice(new BigDecimal("-1"));
        request.setExpectedAmount(new BigDecimal("-500"));
        request.setRequiredCount(-2);
        request.setDurationMonths(-3);
        Set<String> messages = messages(request);
        assertTrue(messages.contains("error.opportunity.validation.unitPriceNegative"));
        assertTrue(messages.contains("error.opportunity.validation.expectedAmountNegative"));
        assertTrue(messages.contains("error.opportunity.validation.requiredCountMin"));
        assertTrue(messages.contains("error.opportunity.validation.durationMonthsMin"));

        OpportunitySaveRequest zeroCount = valid();
        zeroCount.setRequiredCount(0);
        assertTrue(messages(zeroCount).contains("error.opportunity.validation.requiredCountMin"));
    }

    @Test
    void basicFieldsCarryMessageKeysInsteadOfDefaultMessages() {
        OpportunitySaveRequest request = new OpportunitySaveRequest();
        request.setProbability(101);
        Set<String> messages = messages(request);
        assertTrue(messages.contains("error.opportunity.validation.customerRequired"));
        assertTrue(messages.contains("error.opportunity.validation.titleRequired"));
        assertTrue(messages.contains("error.opportunity.probabilityInvalid"));
    }
}
