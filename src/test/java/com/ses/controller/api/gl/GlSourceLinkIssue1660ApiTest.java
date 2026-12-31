package com.ses.controller.api.gl;

import com.ses.common.exception.BusinessException;
import com.ses.dto.gl.GlJournalDtos.EntryView;
import com.ses.entity.gl.GlEntry;
import com.ses.mapper.gl.GlEntryMapper;
import com.ses.service.gl.GlEntryService;
import com.ses.service.gl.GlScopeService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #1660: BP支払・入金から仕訳への逆引きAPI。
 * 法人範囲は閲覧を許可された法人の中だけを横断し、許可外・未割当は403で止まる
 * （fail closed。仕訳の存在自体も返さない）。
 */
class GlSourceLinkIssue1660ApiTest {

    private GlScopeService scopeService;
    private GlEntryService entryService;
    private GlEntryMapper entryMapper;
    private GlAutoPostingApiController controller;

    @BeforeEach
    void setUp() {
        scopeService = mock(GlScopeService.class);
        entryService = mock(GlEntryService.class);
        entryMapper = mock(GlEntryMapper.class);
        controller = new GlAutoPostingApiController(
                mock(com.ses.service.gl.GlAutoPostingService.class),
                scopeService,
                entryService,
                entryMapper,
                mock(com.ses.mapper.gl.GlPeriodMapper.class),
                mock(com.ses.mapper.gl.GlExpenseCategoryMapper.class),
                mock(com.ses.mapper.BpPaymentMapper.class),
                mock(com.ses.mapper.WorkRecordMapper.class),
                mock(com.ses.mapper.ContractMapper.class),
                mock(com.ses.mapper.IssuerBankAccountMapper.class),
                Clock.systemDefaultZone());
        when(scopeService.requireTenantId()).thenReturn("default");
    }

    @Test
    @DisplayName("指定法人が許可外ならBP支払の逆引きは403で仕訳を探さない")
    void entriesByBpPaymentRejectsEntityOutsideScope() {
        when(scopeService.requireLegalEntityAccess(99L))
                .thenThrow(BusinessException.of(403, "LEGAL_ENTITY_MISMATCH"));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> controller.entriesByBpPayment(10L, 99L));
        assertEquals(403, ex.getCode());
        verify(entryMapper, never()).selectList(any());
    }

    @Test
    @DisplayName("許可法人が無い場合は入金の逆引きも403で止まる")
    void entriesByInvoicePaymentRejectsWhenNoEntityAllowed() {
        when(scopeService.requireLegalEntityAccess(null))
                .thenThrow(BusinessException.of(403, "LEGAL_ENTITY_NOT_ASSIGNED"));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> controller.entriesByInvoicePayment(20L, null));
        assertEquals(403, ex.getCode());
        verify(entryMapper, never()).selectList(any());
    }

    @Test
    @DisplayName("選択中法人と違う許可法人にあるBP支払仕訳も返る")
    void entriesByBpPaymentSearchesAcrossAllowedEntities() {
        when(scopeService.requireLegalEntityAccess(1L)).thenReturn(1L);
        when(scopeService.allowedLegalEntityIds()).thenReturn(List.of(1L, 2L));
        GlEntry entry = new GlEntry();
        entry.setId(500L);
        entry.setLegalEntityId(2L);
        when(entryMapper.selectList(any())).thenReturn(List.of(entry));
        EntryView view = new EntryView();
        view.setId(500L);
        view.setLegalEntityId(2L);
        when(entryService.getEntry(500L)).thenReturn(view);

        List<EntryView> result = controller.entriesByBpPayment(10L, 1L).getData();

        assertEquals(1, result.size());
        assertEquals(500L, result.get(0).getId());
    }
}
