package com.ses.service.labor;

import com.ses.entity.Candidate;
import com.ses.entity.Engineer;
import com.ses.entity.LaborCondition;
import com.ses.entity.LaborReminderLog;
import com.ses.entity.SysUser;
import com.ses.mapper.CandidateMapper;
import com.ses.mapper.DocumentDeliveryMapper;
import com.ses.mapper.DocumentVersionMapper;
import com.ses.mapper.EngineerDispatchEmploymentMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.LaborConditionAllowanceMapper;
import com.ses.mapper.LaborConditionMapper;
import com.ses.mapper.LaborReminderLogMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.DocumentService;
import com.ses.service.NotificationService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.compliance.ComplianceDocumentGenerator;
import com.ses.service.storage.DocumentStorage;
import com.ses.service.security.DataScopeService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 通知書の未交付のお知らせ（#1459）。1つの版に1回1通で、誰のどの版かが分かる。 */
class LaborNoticeUndeliveredReminderTest {

    private static final LocalDate TODAY = LocalDate.of(2027, 4, 10);

    private final LaborConditionMapper conditionMapper = mock(LaborConditionMapper.class);
    private final EngineerMapper engineerMapper = mock(EngineerMapper.class);
    private final CandidateMapper candidateMapper = mock(CandidateMapper.class);
    private final LaborReminderLogMapper reminderLogMapper = mock(LaborReminderLogMapper.class);
    private final SysUserMapper sysUserMapper = mock(SysUserMapper.class);
    private final DocumentDeliveryMapper deliveryMapper = mock(DocumentDeliveryMapper.class);
    private final NotificationService notificationService = mock(NotificationService.class);
    private LaborNoticeServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new LaborNoticeServiceImpl(conditionMapper, mock(LaborConditionAllowanceMapper.class),
                deliveryMapper, mock(DocumentVersionMapper.class), engineerMapper, candidateMapper,
                mock(EngineerDispatchEmploymentMapper.class), reminderLogMapper, sysUserMapper,
                mock(DocumentService.class), mock(ComplianceDocumentGenerator.class),
                mock(DataScopeService.class), mock(DocumentStorage.class));
        ReflectionTestUtils.setField(service, "notificationService", notificationService);
        AccountingTenantContextHolder.setTenantId("default");
        SysUser hr = new SysUser();
        hr.setId(3L);
        when(sysUserMapper.selectActiveByRoleAndTenant(any(), any())).thenReturn(List.of(hr));
        when(deliveryMapper.selectCount(any())).thenReturn(0L);
        when(reminderLogMapper.selectCount(any())).thenReturn(0L);
    }

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.setTenantId(null);
    }

    private static LaborCondition condition(LocalDate conclusion) {
        LaborCondition c = new LaborCondition();
        c.setId(50L);
        c.setEngineerId(10L);
        c.setEffectiveFrom(LocalDate.of(2027, 5, 1));
        c.setContractConclusionDate(conclusion);
        return c;
    }

    @ParameterizedTest
    @CsvSource({"2027-04-17,MINUS_7", "2027-04-10,DAY_0", "2027-04-09,PLUS_1", "2027-03-01,PLUS_1"})
    void 当てはまる段階が重なってもいちばん新しい1通だけ送る(LocalDate conclusion, String stage) {
        when(conditionMapper.selectList(any())).thenReturn(List.of(condition(conclusion)));
        Engineer engineer = new Engineer();
        engineer.setFullName("架空 太郎");
        when(engineerMapper.selectById(10L)).thenReturn(engineer);

        assertThat(service.runUndeliveredReminders(TODAY)).isEqualTo(1);

        ArgumentCaptor<LaborReminderLog> log = ArgumentCaptor.forClass(LaborReminderLog.class);
        verify(reminderLogMapper, times(1)).insert(log.capture());
        assertThat(log.getValue().getStage()).isEqualTo(stage);
        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(notificationService, times(1)).publishToUser(eq(3L), eq("LABOR_NOTICE_UNDELIVERED"),
                anyString(), message.capture(), anyString(),
                eq("LABOR_NOTICE_UNDELIVERED:50:" + stage), anyString());
        assertThat(message.getValue())
                .contains("notification.msg.LABOR_NOTICE_UNDELIVERED", "架空 太郎", "2027-05-01");
    }

    @Test
    void 候補者の版は候補者の氏名を出す() {
        LaborCondition c = condition(TODAY);
        c.setEngineerId(null);
        c.setCandidateId(6L);
        when(conditionMapper.selectList(any())).thenReturn(List.of(c));
        Candidate candidate = new Candidate();
        candidate.setName("架空 花子");
        when(candidateMapper.selectById(6L)).thenReturn(candidate);

        service.runUndeliveredReminders(TODAY);

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(notificationService).publishToUser(any(), any(), any(), message.capture(), any(), any(), any());
        assertThat(message.getValue()).contains("架空 花子");
    }

    @Test
    void 締結日の8日前と送信済みの段階では送らない() {
        when(conditionMapper.selectList(any())).thenReturn(List.of(condition(TODAY.plusDays(8))));
        assertThat(service.runUndeliveredReminders(TODAY)).isZero();

        when(conditionMapper.selectList(any())).thenReturn(List.of(condition(TODAY)));
        when(reminderLogMapper.selectCount(any())).thenReturn(1L);
        assertThat(service.runUndeliveredReminders(TODAY)).isZero();
        verify(notificationService, never()).publishToUser(any(), any(), any(), any(), any(), any(), any());
    }
}
