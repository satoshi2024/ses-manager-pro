package com.ses.config;

import com.ses.service.security.LegalEntityReadinessService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.context.event.EventListener;
import org.springframework.boot.context.event.ApplicationReadyEvent;

/**
 * Copilotを有効化する構成だけ、未解決法人行を起動時に拒否する。
 */
@Component
@RequiredArgsConstructor
public class LegalEntityReadinessStartupValidator {
    private final AiConfig aiConfig;
    private final LegalEntityReadinessService readinessService;

    @EventListener(ApplicationReadyEvent.class)
    void validate() {
        if (aiConfig.isManagementCopilotEnabled()) {
            readinessService.assertReady();
        }
    }
}
