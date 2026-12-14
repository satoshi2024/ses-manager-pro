package com.ses.service.ai.impl;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** NF08 legacy local-only fallbackが解決済みscope外のIDを生成しないことを確認する。 */
class AiMatchingServiceImplIsolationTest {

    private final AiMatchingServiceImpl service = new AiMatchingServiceImpl();

    @Test
    void 固定のscope外IDを返さず空配列でもなく利用不可503を明示する() {
        // 空配列だと業務上の0件と誤認されるため、503で案内する（#443）
        com.ses.common.exception.BusinessException ex = assertThrows(
                com.ses.common.exception.BusinessException.class,
                () -> service.findMatchingProjects(100L));
        assertEquals(503, ex.getCode());
        assertEquals("error.ai.matchingUnavailable", ex.getMessageKey());
        com.ses.common.exception.BusinessException ex2 = assertThrows(
                com.ses.common.exception.BusinessException.class,
                () -> service.findMatchingEngineers(200L));
        assertEquals(503, ex2.getCode());
    }
}
