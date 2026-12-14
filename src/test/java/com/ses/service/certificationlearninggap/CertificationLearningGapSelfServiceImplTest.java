package com.ses.service.certificationlearninggap;

import com.ses.dto.certification.EngineerCertificationViewDto;
import com.ses.entity.Certification;
import com.ses.entity.Document;
import com.ses.entity.DocumentLink;
import com.ses.entity.DocumentVersion;
import com.ses.entity.EngineerCertification;
import com.ses.entity.LearningPlan;
import com.ses.mapper.CertificationMapper;
import com.ses.mapper.DocumentLinkMapper;
import com.ses.mapper.DocumentVersionMapper;
import com.ses.mapper.EngineerCertificationMapper;
import com.ses.mapper.LearningPlanMapper;
import com.ses.mapper.TrainingCourseMapper;
import com.ses.mapper.TrainingEnrollmentMapper;
import com.ses.service.DocumentService;
import com.ses.service.EngineerAccountLinkService;
import com.ses.service.certification.EngineerCertificationService;
import com.ses.service.training.TrainingPlanService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CertificationLearningGapSelfServiceImplTest {

    @Mock private EngineerAccountLinkService accountLinkService;
    @Mock private EngineerCertificationService certificationService;
    @Mock private EngineerCertificationMapper certificationMapper;
    @Mock private CertificationMapper certificationMasterMapper;
    @Mock private LearningPlanMapper planMapper;
    @Mock private TrainingEnrollmentMapper enrollmentMapper;
    @Mock private TrainingCourseMapper courseMapper;
    @Mock private DocumentService documentService;
    @Mock private DocumentLinkMapper documentLinkMapper;
    @Mock private DocumentVersionMapper documentVersionMapper;
    @Mock private TrainingPlanService trainingPlanService;

    private CertificationLearningGapSelfServiceImpl service;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        service = new CertificationLearningGapSelfServiceImpl(accountLinkService, certificationService,
                certificationMapper, certificationMasterMapper, planMapper, enrollmentMapper, courseMapper,
                documentService, documentLinkMapper, documentVersionMapper, trainingPlanService,
                Clock.fixed(Instant.parse("2026-08-28T03:00:00Z"), ZoneId.of("Asia/Tokyo")));
        when(accountLinkService.findEngineerIdByUserId(100L)).thenReturn(42L);
    }

    @org.junit.jupiter.api.AfterEach
    void clearTenantContext() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void 申請は入力engineerIdを無視してaccountLinkの本人IDを使う() {
        EngineerCertificationViewDto result = EngineerCertificationViewDto.builder().id(9L).build();
        when(certificationService.submitApplication(eq(42L), eq(7L), eq(LocalDate.of(2026, 8, 1)),
                eq(LocalDate.of(2027, 7, 31)), eq("N-1"), eq(100L), eq(false))).thenReturn(result);

        assertEquals(result, service.applyCertification(100L, 999L, 7L, LocalDate.of(2026, 8, 1),
                LocalDate.of(2027, 7, 31), "N-1"));
        verify(certificationService).submitApplication(42L, 7L, LocalDate.of(2026, 8, 1),
                LocalDate.of(2027, 7, 31), "N-1", 100L, false);
    }

    @Test
    void 他人の資格recordは本人APIから取得できない() {
        EngineerCertification record = new EngineerCertification();
        record.setId(11L);
        record.setEngineerId(43L);
        assertThrows(com.ses.common.exception.BusinessException.class,
                () -> service.certification(100L, 11L));
    }

    @Test
    void 証憑登録はtypedCertificationRecordLinkとCLEAN版metadataを返す() throws Exception {
        EngineerCertification record = new EngineerCertification();
        record.setId(11L);
        record.setEngineerId(42L);
        record.setTenantId("default");
        record.setRecordState("DRAFT");
        when(certificationMapper.selectOne(any())).thenReturn(record);
        Document document = new Document();
        document.setId(77L);
        document.setTenantId("default");
        when(documentService.registerReceived(any(), any())).thenReturn(document);
        DocumentVersion version = new DocumentVersion();
        version.setId(88L);
        version.setDocumentId(77L);
        version.setVersionNo(1);
        version.setOriginalName("evidence.pdf");
        version.setSha256("abc");
        version.setScanStatus("CLEAN");
        version.setTenantId("default");
        when(documentVersionMapper.findByIdempotencyKey(eq("default"), eq("RECEIVED"), any(), eq("v1")))
                .thenReturn(version);
        DocumentLink typedLink = new DocumentLink();
        typedLink.setTenantId("default");
        typedLink.setDocumentId(77L);
        typedLink.setTargetType("CERTIFICATION_RECORD");
        typedLink.setTargetId(11L);
        when(documentLinkMapper.selectOne(any())).thenReturn(typedLink);

        var result = service.uploadEvidence(100L, 11L,
                new MockMultipartFile("file", "evidence.pdf", "application/pdf",
                        "%PDF-1.4\n%%EOF".getBytes(java.nio.charset.StandardCharsets.UTF_8)));

        assertEquals(77L, result.documentId());
        assertEquals("CLEAN", result.scanStatus());
        ArgumentCaptor<com.ses.dto.document.DocumentRegisterRequest> captor =
                ArgumentCaptor.forClass(com.ses.dto.document.DocumentRegisterRequest.class);
        verify(documentService).registerReceived(captor.capture(), any());
        assertEquals("CERTIFICATION_EVIDENCE", captor.getValue().getDocumentType());
        assertEquals("CERTIFICATION_RECORD", captor.getValue().getTargetType());
        assertEquals(11L, captor.getValue().getTargetId());
    }

    @Test
    void 証憑は許可外拡張子とMIME不一致を400で拒否する() {
        // #586: accept属性だけでは .txt が登録できてしまっていた。
        EngineerCertification record = new EngineerCertification();
        record.setId(11L);
        record.setEngineerId(42L);
        record.setTenantId("default");
        record.setRecordState("DRAFT");
        when(certificationMapper.selectOne(any())).thenReturn(record);

        var txt = assertThrows(com.ses.common.exception.BusinessException.class,
                () -> service.uploadEvidence(100L, 11L,
                        new MockMultipartFile("file", "invalid_receipt.txt", "text/plain", "x".getBytes())));
        assertEquals(400, txt.getCode());
        assertEquals("error.file.extensionInvalid", txt.getMessageKey());

        var spoofed = assertThrows(com.ses.common.exception.BusinessException.class,
                () -> service.uploadEvidence(100L, 11L,
                        new MockMultipartFile("file", "evidence.pdf", "text/plain", "x".getBytes())));
        assertEquals(400, spoofed.getCode());

        // #586: HTMLを.pdfへ改名し宣言MIMEもpdfに偽った実体偽装はmagic検証で400。
        var htmlSpoofed = assertThrows(com.ses.common.exception.BusinessException.class,
                () -> service.uploadEvidence(100L, 11L,
                        new MockMultipartFile("file", "evidence.pdf", "application/pdf",
                                "<html><script>alert(1)</script></html>"
                                        .getBytes(java.nio.charset.StandardCharsets.UTF_8))));
        assertEquals(400, htmlSpoofed.getCode());
        assertEquals("error.file.extensionInvalid", htmlSpoofed.getMessageKey());
        verify(documentService, org.mockito.Mockito.never()).registerReceived(any(), any());
    }

    @Test
    void 有効済み資格への証憑追加は409で拒否する() {
        // #586: ACTIVEへ追加してもVERIFY済み証憑しか表示されず、成功扱いのまま見えなかった。
        EngineerCertification record = new EngineerCertification();
        record.setId(11L);
        record.setEngineerId(42L);
        record.setTenantId("default");
        record.setRecordState("ACTIVE");
        when(certificationMapper.selectOne(any())).thenReturn(record);

        var ex = assertThrows(com.ses.common.exception.BusinessException.class,
                () -> service.uploadEvidence(100L, 11L,
                        new MockMultipartFile("file", "evidence.png", "image/png", "x".getBytes())));
        assertEquals(409, ex.getCode());
        assertEquals("certification.evidence.uploadNotAllowed", ex.getMessageKey());
        verify(documentService, org.mockito.Mockito.never()).registerReceived(any(), any());
    }

    @Test
    void 学習計画と資格の表示DTOは予定費用と版数を含む() {
        // #486: フラットDTOにplannedCostJpyが無く、資格record.versionがnullだった。
        LearningPlan plan = new LearningPlan();
        plan.setId(5L);
        plan.setEngineerId(42L);
        plan.setTenantId("default");
        plan.setTitle("スキル強化計画");
        plan.setStatus("DRAFT");
        plan.setPlannedCostJpy(new java.math.BigDecimal("120000"));
        plan.setVersion(3);
        when(planMapper.selectList(any())).thenReturn(List.of(plan));
        when(enrollmentMapper.selectList(any())).thenReturn(List.of());
        var plans = service.learningPlans(100L);
        assertEquals("スキル強化計画", plans.get(0).title());
        assertEquals(new java.math.BigDecimal("120000"), plans.get(0).plannedCostJpy());
        assertEquals(3, plans.get(0).version());

        EngineerCertification record = new EngineerCertification();
        record.setId(11L);
        record.setEngineerId(42L);
        record.setTenantId("default");
        record.setVersion(7);
        when(certificationMapper.selectList(any())).thenReturn(List.of(record));
        var certs = service.certifications(100L);
        assertEquals(7, certs.get(0).record().getVersion());
    }

    @Test
    void 学習計画作成も入力engineerIdを上書きする() {
        LearningPlan incoming = new LearningPlan();
        incoming.setEngineerId(999L);
        incoming.setTitle("資格学習");
        incoming.setAttainmentCriteria("試験合格");
        incoming.setPlannedCostJpy(java.math.BigDecimal.ZERO);
        LearningPlan saved = new LearningPlan();
        saved.setEngineerId(42L);
        when(trainingPlanService.createDraft(any(LearningPlan.class), eq(100L))).thenReturn(saved);

        assertEquals(saved, service.createPlan(100L, incoming));
        ArgumentCaptor<LearningPlan> captor = ArgumentCaptor.forClass(LearningPlan.class);
        verify(trainingPlanService).createDraft(captor.capture(), eq(100L));
        assertEquals(42L, captor.getValue().getEngineerId());
    }
}
