package com.ses.service.cloudsign;

import com.ses.common.exception.BusinessException;
import com.ses.config.CloudSignProperties;
import com.ses.entity.ContractDocument;
import com.ses.mapper.ContractDocumentMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #416: 連携未設定・同期対象外のmanual syncが正常終了し、画面で偽の成功表示にならないこと。
 */
class CloudSignSyncServiceTest {

    private ContractDocumentMapper mapper;
    private CloudSignApiClient api;
    private CloudSignProperties properties;
    private CloudSignSyncService service;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("tenant-a");
        mapper = mock(ContractDocumentMapper.class);
        api = mock(CloudSignApiClient.class);
        properties = new CloudSignProperties();
        service = new CloudSignSyncService(mapper, api, mock(CloudSignRateLimiter.class),
                properties, mock(CloudSignStatusMapper.class), mock(CloudSignMonitor.class),
                mock(TransactionTemplate.class));
    }

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void 連携未設定では同期せず400相当の業務エラーになる() {
        properties.setEnabled(false);

        BusinessException ex = assertThrows(BusinessException.class, () -> service.syncDocument(10L));

        assertEquals(400, ex.getCode());
        assertEquals("error.contract.document.cloudsignNotConfigured", ex.getMessageKey());
        verify(api, never()).getDocument(org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void 外部書類ID未設定の行は同期対象外として業務エラーになる() {
        properties.setEnabled(true);
        ContractDocument doc = new ContractDocument();
        doc.setId(10L);
        doc.setDispatchState("RECONCILIATION_REQUIRED");
        doc.setCloudsignDocumentId(null);
        when(mapper.selectByIdForTenant(10L, "tenant-a")).thenReturn(doc);

        BusinessException ex = assertThrows(BusinessException.class, () -> service.syncDocument(10L));

        assertEquals("error.contract.document.invalidState", ex.getMessageKey());
        verify(api, never()).getDocument(org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void 終端状態の行は同期対象外として業務エラーになる() {
        properties.setEnabled(true);
        ContractDocument doc = new ContractDocument();
        doc.setId(10L);
        doc.setDispatchState("COMPLETED");
        doc.setCloudsignDocumentId("external-1");
        when(mapper.selectByIdForTenant(10L, "tenant-a")).thenReturn(doc);

        BusinessException ex = assertThrows(BusinessException.class, () -> service.syncDocument(10L));

        assertEquals("error.contract.document.invalidState", ex.getMessageKey());
        verify(api, never()).getDocument(org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void pollは連携未設定でも例外なく0件で終わる() {
        properties.setEnabled(false);

        assertEquals(0, service.pollDue(10));
    }
}
