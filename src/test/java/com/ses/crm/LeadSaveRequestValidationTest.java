package com.ses.crm;

import com.ses.common.exception.BusinessException;
import com.ses.common.exception.SafeErrorPolicy;
import com.ses.dto.crm.LeadSaveRequest;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.ResourceBundleMessageSource;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #450: 獲得原価の桁数超過が500にならず400相当の検証エラーになること、遷移エラー文言が解決できること。 */
class LeadSaveRequestValidationTest {

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    private LeadSaveRequest valid() {
        LeadSaveRequest request = new LeadSaveRequest();
        request.setCompanyName("株式会社テスト");
        return request;
    }

    private Set<String> messages(LeadSaveRequest request) {
        return validator.validate(request).stream()
                .map(v -> v.getMessage()).collect(Collectors.toSet());
    }

    @Test
    void sourceCostOver14DigitsIsValidationError() {
        LeadSaveRequest request = valid();
        request.setSourceCost(new BigDecimal("999999999999999"));
        assertTrue(messages(request).contains("error.crm.leadSourceCostDigits"));
    }

    @Test
    void sourceCost14DigitsAndFractionRejected() {
        LeadSaveRequest request = valid();
        request.setSourceCost(new BigDecimal("99999999999999"));
        assertTrue(messages(request).isEmpty());
        request.setSourceCost(new BigDecimal("100.5"));
        assertTrue(messages(request).contains("error.crm.leadSourceCostDigits"));
        request.setSourceCost(new BigDecimal("-1"));
        assertTrue(messages(request).contains("error.crm.leadSourceCostNegative"));
    }

    @Test
    void fieldErrorsCarrySpecificMessageKeys() {
        LeadSaveRequest request = new LeadSaveRequest();
        request.setContactEmail("not-an-email");
        Set<String> messages = messages(request);
        assertTrue(messages.contains("error.crm.leadCompanyRequired"));
        assertTrue(messages.contains("error.crm.leadContactEmailInvalid"));
    }

    @Test
    void statusTransitionMessageResolvesWithStatusNames() {
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasename("messages");
        source.setDefaultEncoding("UTF-8");
        String resolved = SafeErrorPolicy.resolveBusinessMessage(
                BusinessException.of(400, "error.crm.leadStatusTransitionInvalid", "未対応", "転換済"),
                source, Locale.JAPANESE);
        assertEquals("リードのステータスを「未対応」から「転換済」へは変更できません", resolved);
        String invalid = SafeErrorPolicy.resolveBusinessMessage(
                BusinessException.of(400, "error.crm.leadStatusInvalid"), source, Locale.JAPANESE);
        assertTrue(invalid.contains("ステータスが不正"));
    }
}
