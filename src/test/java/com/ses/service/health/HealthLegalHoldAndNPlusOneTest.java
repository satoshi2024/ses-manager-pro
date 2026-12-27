package com.ses.service.health;

import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.config.OidcSecurityProperties;
import com.ses.dto.document.DocumentRegisterRequest;
import com.ses.entity.AttendanceMonth;
import com.ses.entity.DoctorInterview;
import com.ses.entity.Document;
import com.ses.entity.HealthCheckup;
import com.ses.entity.HealthWorker;
import com.ses.entity.LaborWorkplace;
import com.ses.entity.StressCheckGroupAnalysis;
import com.ses.entity.StressCheckGroupViewer;
import com.ses.entity.StressCheckRound;
import com.ses.entity.StressCheckTarget;
import com.ses.entity.SysUser;
import com.ses.mapper.AttendanceMonthMapper;
import com.ses.mapper.AuditLogMapper;
import com.ses.mapper.DoctorInterviewMapper;
import com.ses.mapper.DocumentMapper;
import com.ses.mapper.EngineerAccountLinkMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.HealthAccessLogMapper;
import com.ses.mapper.HealthCheckupItemDefMapper;
import com.ses.mapper.HealthCheckupItemResultMapper;
import com.ses.mapper.HealthCheckupMapper;
import com.ses.mapper.HealthCheckupReportMapper;
import com.ses.mapper.HealthPolicyMapper;
import com.ses.mapper.HealthRetentionSettingMapper;
import com.ses.mapper.HealthWorkerMapper;
import com.ses.mapper.LaborWorkplaceMapper;
import com.ses.mapper.NotificationMapper;
import com.ses.mapper.StressCheckGroupAnalysisMapper;
import com.ses.mapper.StressCheckGroupViewerMapper;
import com.ses.mapper.StressCheckRoundMapper;
import com.ses.mapper.StressCheckTargetMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserPermissionGroupMapper;
import com.ses.privacy.production.retention.hold.PrivacyHoldPath;
import com.ses.privacy.production.retention.hold.PrivacyHoldPathGuard;
import com.ses.service.DocumentService;
import com.ses.service.NotificationService;
import com.ses.service.SystemConfigService;
import com.ses.service.security.AuthorizationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #1483（法的保全中の健康記録・個人票PDFの廃棄拒否とENGINEER link付与）と
 * #1484（面接指導候補・面接指導一覧・ストレスチェック詳細のN+1解消）の単体回帰テスト。
 */
class HealthLegalHoldAndNPlusOneTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 26);

    private LaborWorkplaceMapper workplaceMapper;
    private HealthWorkerMapper workerMapper;
    private HealthPolicyMapper policyMapper;
    private HealthRetentionSettingMapper retentionMapper;
    private HealthCheckupMapper checkupMapper;
    private HealthCheckupItemResultMapper itemResultMapper;
    private DoctorInterviewMapper interviewMapper;
    private DocumentMapper documentMapper;
    private com.ses.mapper.DocumentLinkMapper documentLinkMapper;
    private StressCheckRoundMapper roundMapper;
    private StressCheckTargetMapper targetMapper;
    private StressCheckGroupAnalysisMapper groupAnalysisMapper;
    private StressCheckGroupViewerMapper groupViewerMapper;
    private SysUserMapper sysUserMapper;
    private AttendanceMonthMapper attendanceMonthMapper;
    private AuditLogMapper auditLogMapper;
    private AuthorizationService authorizationService;
    private DocumentService documentService;
    private PrivacyHoldPathGuard privacyHoldPathGuard;
    private SystemConfigService systemConfigService;
    private HealthServiceImpl service;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        workplaceMapper = mock(LaborWorkplaceMapper.class);
        workerMapper = mock(HealthWorkerMapper.class);
        policyMapper = mock(HealthPolicyMapper.class);
        retentionMapper = mock(HealthRetentionSettingMapper.class);
        checkupMapper = mock(HealthCheckupMapper.class);
        itemResultMapper = mock(HealthCheckupItemResultMapper.class);
        interviewMapper = mock(DoctorInterviewMapper.class);
        documentMapper = mock(DocumentMapper.class);
        documentLinkMapper = mock(com.ses.mapper.DocumentLinkMapper.class);
        roundMapper = mock(StressCheckRoundMapper.class);
        targetMapper = mock(StressCheckTargetMapper.class);
        groupAnalysisMapper = mock(StressCheckGroupAnalysisMapper.class);
        groupViewerMapper = mock(StressCheckGroupViewerMapper.class);
        sysUserMapper = mock(SysUserMapper.class);
        attendanceMonthMapper = mock(AttendanceMonthMapper.class);
        auditLogMapper = mock(AuditLogMapper.class);
        when(auditLogMapper.insert(any(com.ses.entity.AuditLog.class))).thenReturn(1);
        authorizationService = mock(AuthorizationService.class);
        documentService = mock(DocumentService.class);
        privacyHoldPathGuard = mock(PrivacyHoldPathGuard.class);
        systemConfigService = mock(SystemConfigService.class);

        ObjectProvider<DocumentService> docProvider = mock(ObjectProvider.class);
        when(docProvider.getIfAvailable()).thenReturn(documentService);
        ObjectProvider<SystemConfigService> configProvider = mock(ObjectProvider.class);
        when(configProvider.getIfAvailable()).thenReturn(systemConfigService);
        ObjectProvider<PrivacyHoldPathGuard> holdProvider = mock(ObjectProvider.class);
        when(holdProvider.getIfAvailable()).thenReturn(privacyHoldPathGuard);

        OidcSecurityProperties oidc = new OidcSecurityProperties();
        oidc.setTenantId("default");

        service = new HealthServiceImpl(
                workplaceMapper, workerMapper, policyMapper, retentionMapper,
                mock(HealthAccessLogMapper.class), mock(HealthCheckupItemDefMapper.class), checkupMapper,
                itemResultMapper, mock(HealthCheckupReportMapper.class), interviewMapper,
                documentMapper, roundMapper, targetMapper, groupAnalysisMapper,
                groupViewerMapper, mock(EngineerMapper.class), sysUserMapper,
                mock(EngineerAccountLinkMapper.class), attendanceMonthMapper,
                mock(UserPermissionGroupMapper.class), auditLogMapper,
                authorizationService, mock(NotificationService.class), mock(NotificationMapper.class),
                oidc, Clock.fixed(Instant.parse("2026-12-26T01:00:00Z"), ZoneId.of("Asia/Tokyo")),
                docProvider, configProvider, holdProvider);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "documentLinkMapper", documentLinkMapper);

        SysUser officer = new SysUser();
        officer.setId(10L);
        officer.setUsername("officer");
        officer.setRole("HR");
        officer.setTenantId("default");
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(new LoginUser(officer, List.of()), null, List.of()));
        when(authorizationService.isAllowed(any(), any())).thenReturn(true);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void 個人票と面接指導報告書の登録はENGINEER_linkを付ける_1483() {
        byte[] pdf = "%PDF-1.4\n1 0 obj<<>>endobj\n%%EOF\n".getBytes(StandardCharsets.US_ASCII);
        MockMultipartFile file = new MockMultipartFile("file", "checkup.pdf", "application/pdf", pdf);
        Document saved = new Document();
        saved.setId(88L);
        when(documentService.registerReceived(any(DocumentRegisterRequest.class), any(InputStream.class)))
                .thenReturn(saved);

        service.registerHealthDocument("HEALTH_CHECKUP_RECORD", file, 7L);

        ArgumentCaptor<DocumentRegisterRequest> captor = ArgumentCaptor.forClass(DocumentRegisterRequest.class);
        verify(documentService).registerReceived(captor.capture(), any(InputStream.class));
        assertEquals("ENGINEER", captor.getValue().getTargetType());
        assertEquals(7L, captor.getValue().getTargetId());

        // 個人に紐付かない規程は link を付けない。
        service.registerHealthDocument("HEALTH_POLICY", file, 7L);
        verify(documentService, times(2)).registerReceived(captor.capture(), any(InputStream.class));
        assertEquals(null, captor.getValue().getTargetType());
        assertEquals(null, captor.getValue().getTargetId());
    }

    @Test
    void 文書なしの健診と面接指導とストレスチェックも法的保全で廃棄を拒否する_1483() {
        HealthWorker worker = worker(1L, 7L, 42L);
        HealthCheckup checkup = new HealthCheckup();
        checkup.setId(101L);
        checkup.setTenantId("default");
        checkup.setWorkerId(1L);
        checkup.setTakenDate(TODAY.minusYears(6));
        when(checkupMapper.selectOne(any())).thenReturn(checkup);
        when(workerMapper.selectBatchIds(any())).thenReturn(List.of(worker));
        doThrow(BusinessException.of(409, PrivacyHoldPathGuard.HOLD_ACTIVE))
                .when(privacyHoldPathGuard)
                .requireHealthRecordDisposable(eq(PrivacyHoldPath.D2), eq("default"), any(), any(), eq(false));

        BusinessException checkupErr = assertThrows(BusinessException.class,
                () -> service.dispose("CHECKUP", 101L));
        assertEquals(409, checkupErr.getCode());
        verify(checkupMapper, never()).deleteById(any());
        verify(privacyHoldPathGuard).requireHealthRecordDisposable(
                PrivacyHoldPath.D2, "default",
                new java.util.LinkedHashSet<>(List.of("ENGINEER:7", "SYS_USER:42")),
                List.of("HEALTH_CHECKUP", "HEALTH_CHECKUP_ITEM"), false);

        DoctorInterview interview = new DoctorInterview();
        interview.setId(201L);
        interview.setTenantId("default");
        interview.setWorkerId(1L);
        interview.setImplementedDate(TODAY.minusYears(6));
        when(interviewMapper.selectOne(any())).thenReturn(interview);
        assertEquals(409, assertThrows(BusinessException.class,
                () -> service.dispose("DOCTOR_INTERVIEW", 201L)).getCode());
        verify(interviewMapper, never()).deleteById(any());

        StressCheckRound round = new StressCheckRound();
        round.setId(301L);
        round.setTenantId("default");
        round.setFinishedDate(TODAY.minusYears(6));
        StressCheckTarget target = new StressCheckTarget();
        target.setWorkerId(1L);
        when(roundMapper.selectOne(any())).thenReturn(round);
        when(targetMapper.selectList(any())).thenReturn(List.of(target));
        assertEquals(409, assertThrows(BusinessException.class,
                () -> service.dispose("STRESS_CHECK", 301L)).getCode());
        verify(roundMapper, never()).deleteById(any());
    }

    @Test
    void 提出中個人票付き健診の廃棄は提出文書も保全検査する_1483() {
        HealthWorker worker = worker(1L, 7L, null);
        HealthCheckup checkup = new HealthCheckup();
        checkup.setId(102L);
        checkup.setTenantId("default");
        checkup.setWorkerId(1L);
        checkup.setTakenDate(TODAY.minusYears(6));
        checkup.setDocumentId(8L);
        checkup.setSubmittedDocumentId(9L);
        when(checkupMapper.selectOne(any())).thenReturn(checkup);
        when(workerMapper.selectBatchIds(any())).thenReturn(List.of(worker));

        service.dispose("CHECKUP", 102L);

        verify(privacyHoldPathGuard).requireDocumentDisposable(
                PrivacyHoldPath.D2, "default", 8L, "HEALTH_CHECKUP_RECORD");
        verify(privacyHoldPathGuard).requireDocumentDisposable(
                PrivacyHoldPath.D2, "default", 9L, "HEALTH_CHECKUP_RECORD");
        verify(checkupMapper).deleteById(102L);
    }

    @Test
    void 健康管理の3一覧APIは人数比例のNプラス1を起こさない_1484() {
        List<HealthWorker> workers = List.of(worker(1L, 101L, null), worker(2L, 102L, null),
                worker(3L, 103L, null));
        when(workerMapper.selectList(any())).thenReturn(workers);
        AttendanceMonth a1 = new AttendanceMonth();
        a1.setEngineerId(101L);
        a1.setWorkedMinutes(160 * 60);
        when(attendanceMonthMapper.selectList(any())).thenReturn(List.of(a1));
        service.interviewCandidates(YearMonth.of(2026, 11));
        verify(attendanceMonthMapper, times(1)).selectList(any());
        verify(attendanceMonthMapper, never()).selectOne(any());

        DoctorInterview i1 = new DoctorInterview();
        i1.setId(1L);
        i1.setWorkerId(1L);
        DoctorInterview i2 = new DoctorInterview();
        i2.setId(2L);
        i2.setWorkerId(2L);
        when(interviewMapper.selectList(any())).thenReturn(List.of(i1, i2));
        when(workerMapper.selectBatchIds(any())).thenReturn(workers);
        when(systemConfigService.getString(any(), any())).thenReturn("1");
        assertEquals(2, service.interviews(null).size());
        verify(workerMapper, times(1)).selectBatchIds(any());
        verify(workerMapper, never()).selectById(any());
        verify(systemConfigService, times(2)).getString(any(), any());

        StressCheckRound round = new StressCheckRound();
        round.setId(5L);
        round.setTenantId("default");
        round.setWorkplaceId(9L);
        round.setFiscalYear(2026);
        LaborWorkplace wp = new LaborWorkplace();
        wp.setId(9L);
        wp.setName("本社");
        wp.setConfirmedHeadcount(60);
        StressCheckTarget t1 = new StressCheckTarget();
        t1.setWorkerId(1L);
        StressCheckTarget t2 = new StressCheckTarget();
        t2.setWorkerId(2L);
        StressCheckGroupAnalysis ga = new StressCheckGroupAnalysis();
        ga.setId(50L);
        ga.setDocumentId(60L);
        StressCheckGroupViewer v1 = new StressCheckGroupViewer();
        v1.setAnalysisId(50L);
        v1.setUserId(71L);
        StressCheckGroupViewer v2 = new StressCheckGroupViewer();
        v2.setAnalysisId(50L);
        v2.setUserId(72L);
        SysUser u1 = new SysUser();
        u1.setId(71L);
        u1.setTenantId("default");
        u1.setRealName("閲覧者1");
        SysUser u2 = new SysUser();
        u2.setId(72L);
        u2.setTenantId("default");
        u2.setRealName("閲覧者2");
        when(roundMapper.selectOne(any())).thenReturn(round);
        when(workplaceMapper.selectById(9L)).thenReturn(wp);
        when(targetMapper.selectList(any())).thenReturn(List.of(t1, t2));
        when(groupAnalysisMapper.selectList(any())).thenReturn(List.of(ga));
        when(groupViewerMapper.selectList(any())).thenReturn(List.of(v1, v2));
        when(sysUserMapper.selectBatchIds(any())).thenReturn(List.of(u1, u2));

        var detail = service.stressRoundDetail(5L);
        assertEquals(2, detail.workerNames().size());
        assertEquals(2, detail.groupViewers().size());
        verify(workerMapper, times(2)).selectBatchIds(any());
        verify(workerMapper, never()).selectById(any());
        verify(sysUserMapper, times(1)).selectBatchIds(any());
        // 閲覧者（71・72）は一括取得し、selectById は logAccess の操作者（10）の1回だけ。
        verify(sysUserMapper, never()).selectById(71L);
        verify(sysUserMapper, never()).selectById(72L);
    }

    /** #1525 review 中1: 社内利用者（ENGINEER link なし）が保全中に健診PDFを差し替えても、旧PDFは廃棄せず追跡印を残す。 */
    @Test
    void 社内利用者の保全中に健診PDFを差し替えると旧PDFを残して追跡印を付ける_1525() {
        HealthWorker staff = worker(2L, null, 42L);
        HealthCheckup checkup = new HealthCheckup();
        checkup.setId(105L);
        checkup.setTenantId("default");
        checkup.setWorkerId(2L);
        checkup.setDocumentId(50L);
        checkup.setVersion(1);
        checkup.setTakenDate(TODAY.minusYears(2));
        HealthCheckup updated = new HealthCheckup();
        updated.setId(105L);
        updated.setTenantId("default");
        updated.setWorkerId(2L);
        updated.setDocumentId(51L);
        updated.setVersion(2);

        com.ses.entity.HealthPolicy policy = new com.ses.entity.HealthPolicy();
        policy.setNotifiedOn(TODAY.minusDays(10));
        when(policyMapper.selectList(any())).thenReturn(List.of(policy));
        when(checkupMapper.selectOne(any())).thenReturn(checkup, updated);
        when(checkupMapper.update(any(), any())).thenReturn(1);
        when(checkupMapper.selectCount(any())).thenReturn(0L);
        when(workerMapper.selectOne(any())).thenReturn(staff);
        when(workerMapper.selectBatchIds(any())).thenReturn(List.of(staff));

        Document savedNew = new Document();
        savedNew.setId(51L);
        when(documentService.registerReceived(any(DocumentRegisterRequest.class), any(InputStream.class)))
                .thenReturn(savedNew);
        Document oldDoc = new Document();
        oldDoc.setId(50L);
        oldDoc.setTenantId("default");
        oldDoc.setDocumentType("HEALTH_CHECKUP_RECORD");
        oldDoc.setStatus("DRAFT");
        oldDoc.setLegalHoldFlag(0);
        when(documentMapper.selectOne(any())).thenReturn(oldDoc);

        doThrow(BusinessException.of(409, PrivacyHoldPathGuard.HOLD_ACTIVE))
                .when(privacyHoldPathGuard)
                .requireHealthRecordDisposable(eq(PrivacyHoldPath.D2), eq("default"),
                        eq(new java.util.LinkedHashSet<>(List.of("SYS_USER:42"))),
                        eq(List.of("HEALTH_CHECKUP", "HEALTH_CHECKUP_ITEM")), eq(false));

        byte[] pdf = "%PDF-1.4\n1 0 obj<<>>endobj\n%%EOF\n".getBytes(StandardCharsets.US_ASCII);
        MockMultipartFile file = new MockMultipartFile("file", "new.pdf", "application/pdf", pdf);

        service.uploadCheckupDocument(105L, file);

        verify(documentService, never()).disposeHealthDocument(any(), eq(50L), any());
        verify(documentService).markHealthDocumentSuperseded(
                "default", 50L, "HEALTH_CHECKUP_RECORD", "HEALTH_CHECKUP_REPLACED", 105L);
    }

    /** #1525 review 中2: 追跡印も ENGINEER link も無い古い個人票・報告書は持ち主不明（subjectUnresolved=true）で保全検査する。 */
    @Test
    void 印とENGINEERリンクが無い旧健康PDFの廃棄は持ち主不明として保全検査する_1525() {
        Document orphanCheckup = new Document();
        orphanCheckup.setId(70L);
        orphanCheckup.setTenantId("default");
        orphanCheckup.setDocumentType("HEALTH_CHECKUP_RECORD");
        orphanCheckup.setStatus("DRAFT");
        orphanCheckup.setLegalHoldFlag(0);
        orphanCheckup.setCreatedAt(java.time.LocalDateTime.of(2026, 12, 26, 9, 0));

        when(documentMapper.selectOne(any())).thenReturn(orphanCheckup);
        when(checkupMapper.selectCount(any())).thenReturn(0L);
        when(documentLinkMapper.selectList(any())).thenReturn(List.of());
        when(documentLinkMapper.selectCount(any())).thenReturn(0L);
        doThrow(BusinessException.of(409, PrivacyHoldPathGuard.HOLD_ACTIVE))
                .when(privacyHoldPathGuard)
                .requireHealthRecordDisposable(eq(PrivacyHoldPath.D2), eq("default"),
                        eq(java.util.Set.of()),
                        eq(List.of("HEALTH_CHECKUP", "HEALTH_CHECKUP_ITEM")), eq(true));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.dispose("HEALTH_DOCUMENT", 70L));
        assertEquals(409, ex.getCode());
        verify(documentService, never()).disposeHealthDocument(any(), any(), any());
    }

    private static HealthWorker worker(long id, Long engineerId, Long userId) {
        HealthWorker worker = new HealthWorker();
        worker.setId(id);
        worker.setTenantId("default");
        worker.setEngineerId(engineerId);
        worker.setUserId(userId);
        worker.setDisplayName("架空要員" + id);
        return worker;
    }
}
