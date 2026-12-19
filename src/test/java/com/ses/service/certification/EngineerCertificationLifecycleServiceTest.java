package com.ses.service.certification;

import com.ses.entity.Certification;
import com.ses.entity.EngineerCertification;
import com.ses.dto.certification.EngineerCertificationViewDto;
import com.ses.mapper.CertificationEventMapper;
import com.ses.mapper.CertificationMapper;
import com.ses.mapper.EngineerCertificationMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.CertificationContinuityGroupMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class EngineerCertificationLifecycleServiceTest {

    @Mock private EngineerCertificationMapper recordMapper;
    @Mock private CertificationMapper certificationMapper;
    @Mock private EngineerMapper engineerMapper;
    @Mock private CertificationNumberCryptoService cryptoService;
    @Mock private CertificationEventMapper eventMapper;
    @Mock private CertificationEvidenceValidator evidenceValidator;
    @Mock private CertificationContinuityGroupMapper continuityGroupMapper;
    @Mock private com.ses.service.DocumentService documentService;

    private EngineerCertificationService service;
    private final Clock clock = Clock.fixed(Instant.parse("2026-08-28T00:00:00Z"), ZoneId.of("Asia/Tokyo"));

    @BeforeEach
    void setUp() {
        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId("default");
        service = new EngineerCertificationServiceImpl(recordMapper, certificationMapper, engineerMapper,
                cryptoService, eventMapper, evidenceValidator, clock);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "continuityGroupMapper", continuityGroupMapper);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "documentService", documentService);
    }

    @AfterEach
    void clearTenantContext() {
        com.ses.service.accounting.AccountingTenantContextHolder.clear();
    }

    @Test
    void verifyはtypedLink付き証憑検証成功後だけACTIVEになる() {
        EngineerCertification record = activeRecord();
        record.setRecordState(CertificationRecordStates.SUBMITTED);
        record.setCurrentFlag(0);
        record.setCurrentHolderKey(null);
        when(recordMapper.selectByTenantIdForUpdate("default", 1L)).thenReturn(record);
        when(recordMapper.updateLifecycleCas(anyLong(), eq("default"), anyInt(), any(), any(), any(), any(), any(), any(), any(), anyLong()))
                .thenReturn(1);
        when(recordMapper.countNonTerminalAcquisition(any(), anyLong(), anyLong(), any(), any())).thenReturn(0L);

        EngineerCertification verified = service.verify(1L, 0, 7L, 10L, 100L, "abc123");
        assertEquals(CertificationRecordStates.ACTIVE, verified.getRecordState());
        assertEquals(1, verified.getCurrentFlag());
        verify(evidenceValidator).validate(1L, 10L, 100L, "abc123");
        // #759: 承認と同時に証憑文書を確定する（保存期限の固定はDocumentService側）
        verify(documentService).confirmIfDraft(10L);

        EngineerCertification corrected = service.correct(1L, 1, LocalDate.of(2026, 1, 2),
                LocalDate.of(2026, 12, 31), 7L, "日付の訂正");
        assertEquals(CertificationRecordStates.ACTIVE, corrected.getRecordState());
        verify(eventMapper, org.mockito.Mockito.atLeast(2)).insertEvent(any());
    }

    @Test
    void verifyは証憑三組nullを拒否しACTIVEにしない() {
        EngineerCertification record = activeRecord();
        record.setRecordState(CertificationRecordStates.SUBMITTED);
        when(recordMapper.selectByTenantIdForUpdate("default", 1L)).thenReturn(record);

        assertThrows(com.ses.common.exception.BusinessException.class,
                () -> service.verify(1L, 0, 7L, null, null, null));
        verify(evidenceValidator, never()).validate(anyLong(), any(), any(), any());
        verify(recordMapper, never()).updateLifecycleCas(anyLong(), eq("default"), anyInt(), any(), any(), any(), any(), any(), any(), any(), anyLong());
    }

    @Test
    void verifyは証憑文書を確定できなければACTIVEにしない() {
        EngineerCertification record = activeRecord();
        record.setRecordState(CertificationRecordStates.SUBMITTED);
        record.setCurrentFlag(0);
        record.setCurrentHolderKey(null);
        when(recordMapper.selectByTenantIdForUpdate("default", 1L)).thenReturn(record);
        org.mockito.Mockito.doThrow(com.ses.common.exception.BusinessException.of(400, "error.document.notDraft"))
                .when(documentService).confirmIfDraft(10L);

        assertThrows(com.ses.common.exception.BusinessException.class,
                () -> service.verify(1L, 0, 7L, 10L, 100L, "abc123"));
        verify(recordMapper, never()).updateLifecycleCas(anyLong(), eq("default"), anyInt(), any(), any(), any(), any(), any(), any(), any(), anyLong());
    }

    @Test
    void verifyは4引数互換serviceでも証憑なしではACTIVEにしない() {
        EngineerCertificationService legacy = new EngineerCertificationServiceImpl(recordMapper, certificationMapper,
                engineerMapper, cryptoService);
        EngineerCertification record = activeRecord();
        record.setRecordState(CertificationRecordStates.SUBMITTED);
        when(recordMapper.selectByTenantIdForUpdate("default", 1L)).thenReturn(record);

        assertThrows(com.ses.common.exception.BusinessException.class,
                () -> legacy.verify(1L, 0, 7L, null, null, null));
        verify(recordMapper, never()).updateLifecycleCas(anyLong(), eq("default"), anyInt(), any(), any(), any(), any(), any(), any(), any(), anyLong());
    }

    @Test
    void cancelは理由必須でcurrentを解除する() {
        EngineerCertification record = activeRecord();
        when(recordMapper.selectByTenantIdForUpdate("default", 1L)).thenReturn(record);
        when(recordMapper.updateLifecycleCas(anyLong(), eq("default"), anyInt(), any(), any(), any(), any(), any(), any(), any(), anyLong()))
                .thenReturn(1);

        EngineerCertification cancelled = service.cancel(1L, 0, 7L, "本人申請取消");
        assertEquals(CertificationRecordStates.CANCELLED, cancelled.getRecordState());
        assertEquals(0, cancelled.getCurrentFlag());
        assertEquals(null, cancelled.getCurrentHolderKey());
    }

    @Test
    void version不一致は更新せず409() {
        EngineerCertification record = activeRecord();
        record.setVersion(3);
        when(recordMapper.selectByTenantIdForUpdate("default", 1L)).thenReturn(record);
        assertThrows(com.ses.common.exception.BusinessException.class,
                () -> service.cancel(1L, 2, 7L, "取消"));
        verify(recordMapper, never()).updateLifecycleCas(anyLong(), eq("default"), anyInt(), any(), any(), any(), any(), any(), any(), any(), anyLong());
    }

    @Test
    void renewは旧recordをsupersededにして同一continuityの新currentを作る() {
        EngineerCertification old = activeRecord();
        when(recordMapper.selectByTenantIdForUpdate("default", 1L)).thenReturn(old);
        when(recordMapper.updateLifecycleCas(anyLong(), eq("default"), anyInt(), any(), any(), any(), any(), any(), any(), any(), anyLong()))
                .thenReturn(1);
        when(recordMapper.countNonTerminalAcquisition(any(), anyLong(), anyLong(), any(), any())).thenReturn(0L);
        doReturn(1).when(recordMapper).insert(any(EngineerCertification.class));

        // #642: 更新の取得日も今日以前（固定時計は2026-08-28）。
        EngineerCertification renewed = service.renew(1L, 0, LocalDate.of(2026, 8, 20),
                LocalDate.of(2027, 12, 31), 7L, "更新");
        assertEquals(CertificationRecordStates.ACTIVE, renewed.getRecordState());
        assertEquals(old.getContinuityGroupId(), renewed.getContinuityGroupId());
        assertEquals(1, renewed.getCurrentFlag());
        assertEquals(old.getContinuityGroupId(), renewed.getCurrentHolderKey());
        assertEquals(CertificationRecordStates.SUPERSEDED, old.getRecordState());
    }

    @Test
    void 重複取得はcancel済み以外を拒否する() {
        Certification master = new Certification();
        master.setId(2L);
        master.setTenantId("default");
        master.setActiveFlag(1);
        master.setRuleVersion(1);
        master.setDisplayName("資格");
        when(engineerMapper.selectByIdForTenant(20L, "default")).thenReturn(new com.ses.entity.Engineer());
        when(certificationMapper.selectByIdForTenant(2L, "default")).thenReturn(master);
        when(recordMapper.countNonTerminalAcquisition(eq("default"), eq(20L), eq(2L), any(), eq(null)))
                .thenReturn(1L);
        assertThrows(com.ses.common.exception.BusinessException.class,
                () -> service.submitApplication(20L, 2L, LocalDate.of(2026, 1, 1), null,
                        null, 7L, false));
        verify(recordMapper, never()).insert(any(EngineerCertification.class));
    }

    @Test
    void 新規取得はDB生成continuityIdを読み取りrecordへ設定する() {
        Certification master = new Certification();
        master.setId(2L);
        master.setTenantId("default");
        master.setActiveFlag(1);
        master.setRuleVersion(1);
        master.setDisplayName("資格");
        when(engineerMapper.selectByIdForTenant(20L, "default")).thenReturn(new com.ses.entity.Engineer());
        when(certificationMapper.selectByIdForTenant(2L, "default")).thenReturn(master);
        when(recordMapper.countNonTerminalAcquisition(eq("default"), eq(20L), eq(2L), any(), eq(null)))
                .thenReturn(0L);
        when(continuityGroupMapper.insert(any(com.ses.entity.CertificationContinuityGroup.class))).thenAnswer(invocation -> {
            com.ses.entity.CertificationContinuityGroup group = invocation.getArgument(0);
            group.setContinuityGroupId(901L);
            return 1;
        });
        org.mockito.Mockito.doAnswer(invocation -> {
            ((EngineerCertification) invocation.getArgument(0)).setId(902L);
            return 1;
        }).when(recordMapper).insert(any(EngineerCertification.class));

        EngineerCertificationViewDto view = service.submitApplication(20L, 2L,
                LocalDate.of(2026, 8, 1), null, null, 7L, false);

        assertEquals(902L, view.getId());
        org.mockito.ArgumentCaptor<EngineerCertification> record =
                org.mockito.ArgumentCaptor.forClass(EngineerCertification.class);
        verify(recordMapper).insert(record.capture());
        assertEquals(901L, record.getValue().getContinuityGroupId());
    }

    @Test
    void continuityMapperが無い場合は採番を推測せずfailClosedする() {
        service = new EngineerCertificationServiceImpl(recordMapper, certificationMapper, engineerMapper,
                cryptoService, eventMapper, evidenceValidator, clock);
        Certification master = new Certification();
        master.setId(2L);
        master.setTenantId("default");
        master.setActiveFlag(1);
        master.setRuleVersion(1);
        master.setDisplayName("資格");
        when(engineerMapper.selectByIdForTenant(20L, "default")).thenReturn(new com.ses.entity.Engineer());
        when(certificationMapper.selectByIdForTenant(2L, "default")).thenReturn(master);
        when(recordMapper.countNonTerminalAcquisition(eq("default"), eq(20L), eq(2L), any(), eq(null)))
                .thenReturn(0L);

        com.ses.common.exception.BusinessException error = org.junit.jupiter.api.Assertions.assertThrows(
                com.ses.common.exception.BusinessException.class,
                () -> service.submitApplication(20L, 2L, LocalDate.of(2026, 8, 1), null,
                        null, 7L, false));
        assertEquals(503, error.getCode());
        verify(recordMapper, never()).insert(any(EngineerCertification.class));
    }

    @Test
    void 未来の取得日は申請も訂正も拒否し当日は受け付ける() {
        // #642: clockは2026-08-28（Asia/Tokyo）。翌日以降の取得日を登録できていた。
        Certification master = new Certification();
        master.setId(2L);
        master.setTenantId("default");
        master.setActiveFlag(1);
        master.setRuleVersion(1);
        master.setDisplayName("資格");
        when(engineerMapper.selectByIdForTenant(20L, "default")).thenReturn(new com.ses.entity.Engineer());
        when(certificationMapper.selectByIdForTenant(2L, "default")).thenReturn(master);

        com.ses.common.exception.BusinessException future = assertThrows(
                com.ses.common.exception.BusinessException.class,
                () -> service.submitApplication(20L, 2L, LocalDate.of(2026, 8, 29), null, null, 7L, false));
        assertEquals(400, future.getCode());
        assertEquals("certification.record.acquiredOnFuture", future.getMessageKey());
        verify(recordMapper, never()).insert(any(EngineerCertification.class));

        // 訂正で未来日へ直す経路も塞ぐ（行を読む前に拒否する）。
        assertEquals("certification.record.acquiredOnFuture", assertThrows(
                com.ses.common.exception.BusinessException.class,
                () -> service.correct(1L, 0, LocalDate.of(2027, 6, 1), null, 7L, "訂正")).getMessageKey());

        // 当日は受け付ける。
        when(recordMapper.countNonTerminalAcquisition(eq("default"), eq(20L), eq(2L), any(), eq(null)))
                .thenReturn(0L);
        when(continuityGroupMapper.insert(any(com.ses.entity.CertificationContinuityGroup.class))).thenAnswer(invocation -> {
            com.ses.entity.CertificationContinuityGroup group = invocation.getArgument(0);
            group.setContinuityGroupId(903L);
            return 1;
        });
        org.mockito.Mockito.doAnswer(invocation -> {
            ((EngineerCertification) invocation.getArgument(0)).setId(904L);
            return 1;
        }).when(recordMapper).insert(any(EngineerCertification.class));
        assertEquals(904L, service.submitApplication(20L, 2L, LocalDate.of(2026, 8, 28), null,
                null, 7L, false).getId());
    }

    private EngineerCertification activeRecord() {
        EngineerCertification record = new EngineerCertification();
        record.setId(1L);
        record.setTenantId("default");
        record.setEngineerId(20L);
        record.setCertificationId(2L);
        record.setContinuityGroupId(100L);
        record.setAcquiredOn(LocalDate.of(2026, 1, 1));
        record.setExpiresOn(LocalDate.of(2026, 12, 31));
        record.setExpiryRuleVersion(1);
        record.setRecordState(CertificationRecordStates.ACTIVE);
        record.setCurrentFlag(1);
        record.setCurrentHolderKey(100L);
        record.setRevision(1);
        record.setVersion(0);
        return record;
    }
}
