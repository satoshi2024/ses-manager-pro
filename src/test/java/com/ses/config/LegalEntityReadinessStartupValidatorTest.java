package com.ses.config;

import com.ses.service.security.LegalEntityReadinessService;
import org.junit.jupiter.api.Test;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** 法人readinessはCopilotが有効なときだけ起動時に検査する。 */
class LegalEntityReadinessStartupValidatorTest {

    @Test
    void copilotOffSkipsTheCheck() {
        LegalEntityReadinessService readiness = mock(LegalEntityReadinessService.class);
        new LegalEntityReadinessStartupValidator(new AiConfig(), readiness).validate();
        verify(readiness, never()).assertReady();
    }

    @Test
    void copilotOnStopsStartupWhenUnresolved() {
        LegalEntityReadinessService readiness = mock(LegalEntityReadinessService.class);
        AiConfig copilot = new AiConfig();
        copilot.setManagementCopilotEnabled(true);
        org.mockito.Mockito.doThrow(new IllegalStateException("synthetic unresolved")).when(readiness).assertReady();
        LegalEntityReadinessStartupValidator validator = new LegalEntityReadinessStartupValidator(copilot, readiness);
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, validator::validate);
    }
}
