package com.ses.service;

import com.ses.common.exception.BusinessException;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerBpAffiliation;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** BP要員の登録・編集で所属BPを必須にし、同時に保存する（#984）。 */
class EngineerBpRegistrationServiceTest {

    private final EngineerService engineerService = mock(EngineerService.class);
    private final EngineerBpAffiliationService affiliationService = mock(EngineerBpAffiliationService.class);
    private final EngineerBpRegistrationService service =
            new EngineerBpRegistrationService(engineerService, affiliationService);

    @Test
    void 登録は会社が必須で保存後に今日からの所属を作る() {
        Engineer engineer = new Engineer();
        BusinessException e = assertThrows(BusinessException.class, () -> service.save(engineer, null));
        assertEquals("error.engineer.validation.bpCompanyRequired", e.getMessageKey());
        verify(engineerService, never()).save(any(Engineer.class));

        doAnswer(inv -> {
            inv.getArgument(0, Engineer.class).setId(10L);
            return true;
        }).when(engineerService).save(any(Engineer.class));
        service.save(engineer, 7L);
        verify(affiliationService).assignBpAffiliation(10L, 7L, LocalDate.now(), null);
    }

    @Test
    void BPへの変更は会社が必須で既存の所属なしBP要員の無関係な更新は止めない() {
        Engineer engineer = new Engineer();
        engineer.setId(10L);
        assertThrows(BusinessException.class, () -> service.update(engineer, "正社員", null));
        verify(engineerService, never()).updateWithStatusGuard(any());

        service.update(engineer, "BP", null);
        verify(engineerService).updateWithStatusGuard(engineer);
        verify(affiliationService, never()).assignBpAffiliation(anyLong(), any(), any(), any());

        service.update(engineer, "正社員", 7L);
        verify(affiliationService).assignBpAffiliation(10L, 7L, LocalDate.now(), null);
    }

    @Test
    void BPから外れる更新は所属を今日から閉じる() {
        Engineer engineer = new Engineer();
        engineer.setId(10L);
        engineer.setEmploymentType("契約社員");
        when(engineerService.updateWithStatusGuard(engineer)).thenReturn(true);

        org.junit.jupiter.api.Assertions.assertTrue(service.updateLeavingBp(engineer));

        verify(engineerService).updateWithStatusGuard(engineer);
        verify(affiliationService).closeAffiliationsFrom(10L, LocalDate.now());
        verify(affiliationService, never()).assignBpAffiliation(anyLong(), any(), any(), any());
    }

    @Test
    void 同じ会社の再送では所属を作り直さない() {
        Engineer engineer = new Engineer();
        engineer.setId(10L);
        when(affiliationService.getActiveAffiliationAsOf(10L, LocalDate.now()))
                .thenReturn(EngineerBpAffiliation.builder().bpCompanyId(7L).build());
        service.update(engineer, "BP", 7L);
        verify(affiliationService, never()).assignBpAffiliation(anyLong(), any(), any(), any());
    }
}
