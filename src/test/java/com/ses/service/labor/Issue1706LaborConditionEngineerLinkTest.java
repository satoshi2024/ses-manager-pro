package com.ses.service.labor;

import com.ses.common.constant.StatusConstants;
import com.ses.dto.labor.LaborConditionDto;
import com.ses.dto.labor.LaborConditionSaveRequest;
import com.ses.entity.Candidate;
import com.ses.entity.Engineer;
import com.ses.entity.LaborCondition;
import com.ses.mapper.CandidateMapper;
import com.ses.mapper.EngineerDispatchEmploymentMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.LaborConditionAllowanceMapper;
import com.ses.mapper.LaborConditionMapper;
import com.ses.mapper.LaborConditionTemplateMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.security.DataScopeService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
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
}
