package com.ses.controller.api;

import com.ses.common.exception.BusinessException;
import com.ses.entity.EngineerFollowup;
import com.ses.service.EngineerFollowupService;
import com.ses.service.security.DataScopeService;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** #1156: フォローの実施日に未来日を保存できない。 */
class EngineerFollowupFutureDateIssue1156Test {

    @Test
    void 未来日のフォローは保存できない() {
        EngineerFollowupService service = mock(EngineerFollowupService.class);
        EngineerFollowupApiController controller =
                new EngineerFollowupApiController(service, mock(DataScopeService.class));
        EngineerFollowup followup = EngineerFollowup.builder()
                .followupType("1on1")
                .followupDate(LocalDate.now().plusYears(1))
                .satisfaction(5)
                .build();

        BusinessException ex = assertThrows(BusinessException.class,
                () -> controller.save(1L, followup));
        assertEquals("error.engineerFollowup.dateInFuture", ex.getMessageKey());
        verify(service, never()).save(followup);
    }
}
