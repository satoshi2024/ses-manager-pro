package com.ses.interview;

import com.ses.common.exception.BusinessException;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.interview.InterviewService;
import com.ses.service.interview.InterviewServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * #1437: 面談の登録・今後の取消に空・全部nullの本文を送ると
 * NullPointerException（500）でなく対象必須の400になること。
 * 対象の検証はDBに触れる前に行われるため、依存はnullで構築する。
 */
class InterviewInvalidInputIssue1437Test {

    private InterviewServiceImpl service;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        service = new InterviewServiceImpl(null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null);
    }

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void 登録は全部nullの本文を400で断る() {
        InterviewService.SaveRequest empty = new InterviewService.SaveRequest(
                null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null);
        BusinessException e = assertThrows(BusinessException.class, () -> service.create(empty));
        assertEquals(400, e.getCode());
        assertEquals("error.interview.subjectRequired", e.getMessageKey());
    }

    @Test
    void 登録は本文自体がnullでも400で断る() {
        BusinessException e = assertThrows(BusinessException.class, () -> service.create(null));
        assertEquals(400, e.getCode());
        assertEquals("error.interview.invalid", e.getMessageKey());
    }

    @Test
    void 今後の取消は対象が無いと400で断る() {
        BusinessException e1 = assertThrows(BusinessException.class,
                () -> service.cancelFuture(null, null));
        assertEquals(400, e1.getCode());
        assertEquals("error.interview.subjectRequired", e1.getMessageKey());

        BusinessException e2 = assertThrows(BusinessException.class,
                () -> service.cancelFuture(null, 1L));
        assertEquals(400, e2.getCode());
        assertEquals("error.interview.subjectRequired", e2.getMessageKey());
    }
}
