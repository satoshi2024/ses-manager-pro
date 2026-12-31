package com.ses.service.labor;

import com.ses.common.constant.StatusConstants;
import com.ses.dto.labor.LaborConditionDto;
import com.ses.dto.labor.LaborConditionSaveRequest;
import com.ses.dto.labor.LaborNoticeDto;
import com.ses.dto.labor.LaborNoticeGenerateRequest;
import com.ses.entity.Candidate;
import com.ses.entity.DocumentDelivery;
import com.ses.entity.Engineer;
import com.ses.entity.LaborCondition;
import com.ses.mapper.CandidateMapper;
import com.ses.mapper.DocumentDeliveryMapper;
import com.ses.mapper.DocumentVersionMapper;
import com.ses.mapper.EngineerDispatchEmploymentMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.LaborConditionAllowanceMapper;
import com.ses.mapper.LaborConditionMapper;
import com.ses.mapper.LaborConditionTemplateMapper;
import com.ses.mapper.LaborReminderLogMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.DocumentService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.compliance.ComplianceDocumentGenerator;
import com.ses.service.document.DocumentLinkCommandService;
import com.ses.service.security.DataScopeService;
import com.ses.service.storage.DocumentStorage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #1706: 候補者を要員登録した後で候補者側に作った労働条件が要員に結び付かない。
 * 作成・下書き編集の時点で、候補者に紐づく要員がいれば engineer_id も入れる。
 * （確定・交付も同じ結び付けを通る。交付側の既存行の遡及は
 * LaborNoticeServiceImpl#linkConvertedEngineer。）
 */
class Issue1706LaborConditionEngineerLinkTest {

    private static final Long CANDIDATE_ID = 30L;
    private static final Long ENGINEER_ID = 20L;

    private LaborConditionMapper conditionMapper;
    private LaborConditionAllowanceMapper allowanceMapper;
    private EngineerMapper engineerMapper;
    private CandidateMapper candidateMapper;
    private EngineerDispatchEmploymentMapper dispatchEmploymentMapper;
    private LaborConditionServiceImpl service;

    @BeforeEach
    void setUp() {
        conditionMapper = mock(LaborConditionMapper.class);
        allowanceMapper = mock(LaborConditionAllowanceMapper.class);
        engineerMapper = mock(EngineerMapper.class);
        candidateMapper = mock(CandidateMapper.class);
        dispatchEmploymentMapper = mock(EngineerDispatchEmploymentMapper.class);
        service = new LaborConditionServiceImpl(conditionMapper, allowanceMapper,
                mock(LaborConditionTemplateMapper.class), engineerMapper, candidateMapper,
                dispatchEmploymentMapper, mock(DataScopeService.class));
        AccountingTenantContextHolder.setTenantId("default");
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("1", null,
                        List.of(new SimpleGrantedAuthority("ROLE_" + StatusConstants.ROLE_HR))));
        when(allowanceMapper.selectList(any())).thenReturn(List.of());
        when(dispatchEmploymentMapper.selectList(any())).thenReturn(List.of());
        Engineer engineer = new Engineer();
        engineer.setId(ENGINEER_ID);
        engineer.setTenantId("default");
        engineer.setEmploymentType("正社員");
        when(engineerMapper.selectById(ENGINEER_ID)).thenReturn(engineer);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.clear();
    }

    private Candidate candidate(Long convertedEngineerId) {
        Candidate candidate = new Candidate();
        candidate.setId(CANDIDATE_ID);
        candidate.setTenantId("default");
        candidate.setCurrentStage(StatusConstants.CANDIDATE_STAGE_HIRED);
        candidate.setConvertedEngineerId(convertedEngineerId);
        when(candidateMapper.selectByIdForTenant(eq(CANDIDATE_ID), eq("default")))
                .thenReturn(candidate);
        when(candidateMapper.selectByIdForUpdateForTenant(eq(CANDIDATE_ID), eq("default")))
                .thenReturn(candidate);
        return candidate;
    }

    private LaborConditionSaveRequest createRequest() {
        LaborConditionSaveRequest request = new LaborConditionSaveRequest();
        request.setCandidateId(CANDIDATE_ID);
        request.setRevisionReason(LaborCondition.REASON_HIRE);
        request.setEffectiveFrom(LocalDate.of(2027, 1, 1));
        return request;
    }

    @Test
    void 要員登録後に候補者側で作った労働条件にはengineerIdも入る() {
        candidate(ENGINEER_ID);
        AtomicReference<LaborCondition> inserted = new AtomicReference<>();
        when(conditionMapper.insert(any(LaborCondition.class))).thenAnswer(invocation -> {
            LaborCondition entity = invocation.getArgument(0);
            entity.setId(40L);
            inserted.set(entity);
            return 1;
        });
        when(conditionMapper.selectById(40L)).thenAnswer(invocation -> inserted.get());

        LaborConditionDto dto = service.create(createRequest());

        assertThat(inserted.get().getCandidateId()).isEqualTo(CANDIDATE_ID);
        assertThat(inserted.get().getEngineerId()).isEqualTo(ENGINEER_ID);
        assertThat(dto.getEngineerId()).isEqualTo(ENGINEER_ID);
    }

    @Test
    void 要員未登録の候補者で作った労働条件はengineerId空のまま() {
        candidate(null);
        AtomicReference<LaborCondition> inserted = new AtomicReference<>();
        when(conditionMapper.insert(any(LaborCondition.class))).thenAnswer(invocation -> {
            LaborCondition entity = invocation.getArgument(0);
            entity.setId(41L);
            inserted.set(entity);
            return 1;
        });
        when(conditionMapper.selectById(41L)).thenAnswer(invocation -> inserted.get());

        LaborConditionDto dto = service.create(createRequest());

        assertThat(inserted.get().getEngineerId()).isNull();
        assertThat(dto.getEngineerId()).isNull();
    }

    @Test
    void 登録前に作った下書きを登録後に編集するとengineerIdが入る() {
        candidate(ENGINEER_ID);
        LaborCondition draft = new LaborCondition();
        draft.setId(50L);
        draft.setTenantId("default");
        draft.setCandidateId(CANDIDATE_ID);
        draft.setStatus(LaborCondition.STATUS_DRAFT);
        draft.setRevisionReason(LaborCondition.REASON_HIRE);
        draft.setEffectiveFrom(LocalDate.of(2027, 1, 1));
        draft.setVersion(0);
        when(conditionMapper.selectOne(any())).thenReturn(draft);
        when(conditionMapper.selectByIdForUpdate(eq(50L), eq("default"))).thenReturn(draft);
        when(conditionMapper.updateById(any(LaborCondition.class))).thenReturn(1);
        when(conditionMapper.selectById(50L)).thenReturn(draft);

        LaborConditionSaveRequest request = new LaborConditionSaveRequest();
        request.setVersion(0);
        request.setRevisionReason(LaborCondition.REASON_HIRE);
        request.setEffectiveFrom(LocalDate.of(2027, 1, 1));
        LaborConditionDto dto = service.updateDraft(50L, request);

        ArgumentCaptor<LaborCondition> captor = ArgumentCaptor.forClass(LaborCondition.class);
        verify(conditionMapper).updateById(captor.capture());
        assertThat(captor.getValue().getEngineerId()).isEqualTo(ENGINEER_ID);
        assertThat(dto.getEngineerId()).isEqualTo(ENGINEER_ID);
    }

    /** 確定済みで通知書を作れる候補者側の版（engineer_id 空）。 */
    private LaborCondition confirmedCandidateCondition() {
        LaborCondition c = new LaborCondition();
        c.setId(40L);
        c.setTenantId("default");
        c.setCandidateId(CANDIDATE_ID);
        c.setStatus(LaborCondition.STATUS_CONFIRMED);
        c.setRevisionReason(LaborCondition.REASON_HIRE);
        c.setEffectiveFrom(LocalDate.of(2027, 1, 1));
        c.setContractConclusionDate(LocalDate.of(2026, 12, 20));
        c.setTermType(LaborCondition.TERM_INDEFINITE);
        c.setContractStartDate(LocalDate.of(2027, 1, 1));
        c.setWorkplaceInitial("本社");
        c.setWorkplaceScope("当社指定場所");
        c.setJobInitial("開発");
        c.setJobScope("当社業務");
        c.setWorkStartTime("09:00");
        c.setWorkEndTime("18:00");
        c.setBreakMinutes(60);
        c.setWorkStyle("FIXED");
        c.setWeeklyScheduledHours(new BigDecimal("40"));
        c.setOvertimeFlag(0);
        c.setHolidaysDetail("土日祝");
        c.setLeaveDetail("法定どおり");
        c.setWageType("MONTHLY");
        c.setWageAmount(new BigDecimal("300000"));
        c.setOvertimePremiumRate(new BigDecimal("25"));
        c.setWageClosingDay("末日");
        c.setWagePaymentDay("翌月25日");
        c.setWagePaymentMethod("銀行振込");
        c.setDeductionFlag(0);
        c.setSalaryRaiseFlag(0);
        c.setBonusFlag(0);
        c.setRetirementAllowanceFlag(0);
        c.setRetirementAge(60);
        c.setResignationNoticeDays(30);
        c.setDismissalGroundsDetail("就業規則どおり");
        c.setSocialInsuranceDetail("加入");
        c.setEmploymentInsuranceDetail("加入");
        c.setConsultationContactDetail("人事部");
        c.setWorkRulesLocation("社内ポータル");
        return c;
    }

    /**
     * 候補者宛てに交付済みの通知書を書面で再交付する。文書link窓口のmockを返す。
     */
    private DocumentLinkCommandService redeliverPaperNotice(Long convertedEngineerId) {
        Candidate candidate = candidate(convertedEngineerId);
        candidate.setName("架空 花子");
        LaborCondition condition = confirmedCandidateCondition();
        when(conditionMapper.selectOne(any())).thenReturn(condition);
        when(conditionMapper.update(any(), any())).thenReturn(1);
        Engineer engineer = new Engineer();
        engineer.setId(ENGINEER_ID);
        engineer.setTenantId("default");
        engineer.setFullName("架空 花子");
        engineer.setEmploymentType("正社員");
        when(engineerMapper.selectById(ENGINEER_ID)).thenReturn(engineer);
        when(dispatchEmploymentMapper.selectList(any())).thenReturn(List.of());
        when(dispatchEmploymentMapper.selectCount(any())).thenReturn(0L);

        // 候補者宛てに作られた既存の交付記録（engineer_id 空・文書はCANDIDATEリンクのみ）。
        DocumentDelivery existing = new DocumentDelivery();
        existing.setId(70L);
        existing.setTenantId("default");
        existing.setCandidateId(CANDIDATE_ID);
        existing.setLaborConditionId(condition.getId());
        existing.setDocumentId(99L);
        existing.setDocumentType(LaborNoticeServiceImpl.TYPE);
        existing.setNoticeForm("GENERAL");
        existing.setGenerationState("READY");
        existing.setDeliveryMethod("PAPER");
        existing.setDeliveryStatus("DELIVERED");
        existing.setDeliveredAt(LocalDateTime.of(2026, 12, 21, 10, 0));
        existing.setVersion(0);
        DocumentDeliveryMapper deliveryMapper = mock(DocumentDeliveryMapper.class);
        when(deliveryMapper.selectOne(any())).thenReturn(existing);
        when(deliveryMapper.updateById(any(DocumentDelivery.class))).thenReturn(1);
        when(deliveryMapper.selectById(70L)).thenReturn(existing);

        LaborNoticeServiceImpl noticeService = new LaborNoticeServiceImpl(
                conditionMapper, allowanceMapper, deliveryMapper,
                mock(DocumentVersionMapper.class), engineerMapper, candidateMapper,
                dispatchEmploymentMapper, mock(LaborReminderLogMapper.class),
                mock(SysUserMapper.class), mock(DocumentService.class),
                mock(ComplianceDocumentGenerator.class), mock(DataScopeService.class),
                mock(DocumentStorage.class));
        DocumentLinkCommandService linkService = mock(DocumentLinkCommandService.class);
        ReflectionTestUtils.setField(noticeService, "documentLinkCommandService", linkService);

        LaborNoticeGenerateRequest request = new LaborNoticeGenerateRequest();
        request.setDeliveryMethod("PAPER");
        request.setFormType("GENERAL");
        LaborNoticeDto dto = noticeService.generateAndDeliver(condition.getId(), request);
        assertThat(dto.getEngineerId()).isEqualTo(convertedEngineerId);
        assertThat(existing.getEngineerId()).isEqualTo(convertedEngineerId);
        return linkService;
    }

    @Test
    void 要員登録後の再交付では文書へENGINEERリンクも足す() {
        // 足さないと保存期限の算出・更新がENGINEERリンクで文書を見つけられず、
        // 退職後も期限が空のままになる（#1706）。
        DocumentLinkCommandService linkService = redeliverPaperNotice(ENGINEER_ID);

        verify(linkService).link("default", 99L, "ENGINEER", ENGINEER_ID);
    }

    @Test
    void 要員未登録の候補者への再交付ではENGINEERリンクを足さない() {
        DocumentLinkCommandService linkService = redeliverPaperNotice(null);

        verify(linkService, never()).link(anyString(), anyLong(), anyString(), any());
    }
}
