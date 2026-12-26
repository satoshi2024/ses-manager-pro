package com.ses.service.labor;

import com.ses.common.exception.BusinessException;
import com.ses.dto.labor.LaborConditionDto;
import com.ses.dto.labor.LaborConversionRequest;
import com.ses.dto.labor.LaborDeadlineDto;
import com.ses.dto.labor.LaborDecisionRequest;
import com.ses.entity.Engineer;
import com.ses.entity.LaborCondition;
import com.ses.entity.LaborContractDecision;
import com.ses.entity.LaborConversionApplication;
import com.ses.mapper.DocumentDeliveryMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.LaborConditionMapper;
import com.ses.mapper.LaborContractDecisionMapper;
import com.ses.mapper.LaborConversionApplicationMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.security.DataScopeService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 結合テストR6 労働期限の回帰（#1392・#1393・#1394・#1395）。
 * 画面側（#1396・#1397とボタンの出し分け）は
 * {@code LaborDeadlineBug1392To1397UiContractTest} で確かめる。
 */
class LaborDeadlineBug1392To1397Test {

    private LaborConditionMapper conditionMapper;
    private LaborContractDecisionMapper decisionMapper;
    private LaborConversionApplicationMapper conversionMapper;
    private DocumentDeliveryMapper deliveryMapper;
    private EngineerMapper engineerMapper;
    private LaborConditionService laborConditionService;
    private LaborDeadlineServiceImpl service;

    @BeforeEach
    void setUp() {
        conditionMapper = mock(LaborConditionMapper.class);
        decisionMapper = mock(LaborContractDecisionMapper.class);
        conversionMapper = mock(LaborConversionApplicationMapper.class);
        deliveryMapper = mock(DocumentDeliveryMapper.class);
        engineerMapper = mock(EngineerMapper.class);
        laborConditionService = mock(LaborConditionService.class);
        service = new LaborDeadlineServiceImpl(conditionMapper, decisionMapper,
                conversionMapper, deliveryMapper, engineerMapper,
                mock(DataScopeService.class), laborConditionService,
                mock(LaborNoticeServiceImpl.class));
        AccountingTenantContextHolder.setTenantId("default");
        loginAs("HR");
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.setTenantId(null);
    }

    private static void loginAs(String role) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("1", null,
                        List.of(new SimpleGrantedAuthority("ROLE_" + role))));
    }

    private static LaborCondition fixedTermCondition() {
        LaborCondition condition = new LaborCondition();
        condition.setId(10L);
        condition.setTenantId("default");
        condition.setEngineerId(20L);
        condition.setStatus(LaborCondition.STATUS_CONFIRMED);
        condition.setTermType(LaborCondition.TERM_FIXED);
        condition.setEffectiveFrom(LocalDate.of(2026, 4, 1));
        condition.setContractStartDate(LocalDate.of(2026, 4, 1));
        condition.setContractEndDate(LocalDate.of(2027, 3, 31));
        return condition;
    }

    private static Engineer engineer() {
        Engineer engineer = new Engineer();
        engineer.setId(20L);
        engineer.setFullName("架空 太郎");
        engineer.setEmploymentType("正社員");
        return engineer;
    }

    private LaborConversionRequest conversionRequest() {
        LaborConversionRequest request = new LaborConversionRequest();
        request.setLaborConditionId(10L);
        request.setAppliedDate(LocalDate.of(2026, 12, 25));
        return request;
    }

    /** 申込み記録の有無と無期転換版の有無だけを差し替えて applyConversion の前提を作る。 */
    private void stubConversionPreconditions(List<LaborConversionApplication> applications,
                                             List<LaborCondition> conversionVersions) {
        stubConversionPreconditions(applications, conversionVersions, List.of());
    }

    /**
     * liveDrafts は申込みが参照する下書き・確定版のうち削除されずに残っているもの。
     * 下書きを削除した申込みは liveDrafts に入らない。
     */
    private void stubConversionPreconditions(List<LaborConversionApplication> applications,
                                             List<LaborCondition> conversionVersions,
                                             List<LaborCondition> liveDrafts) {
        LaborCondition condition = fixedTermCondition();
        when(conditionMapper.selectOne(any())).thenReturn(condition);
        when(engineerMapper.selectByIdForUpdate(20L)).thenReturn(engineer());
        // 1回目: 同じ契約の確定版、2回目: 既存の無期転換の下書き・確定版、
        // 3回目: 申込みが参照する残っている版
        when(conditionMapper.selectList(any()))
                .thenReturn(List.of(condition), conversionVersions, liveDrafts);
        when(conversionMapper.selectList(any())).thenReturn(applications);
    }

    private void stubDraftCreation() {
        LaborConditionDto draft = new LaborConditionDto();
        draft.setId(11L);
        draft.setVersion(0);
        when(laborConditionService.copyAsNewDraft(eq(10L),
                eq(LaborCondition.REASON_CONVERSION), any())).thenReturn(draft);
        when(laborConditionService.updateDraft(eq(11L), any())).thenReturn(draft);
        when(conversionMapper.insert(any(LaborConversionApplication.class)))
                .thenAnswer(invocation -> {
                    invocation.getArgument(0, LaborConversionApplication.class).setId(99L);
                    return 1;
                });
        when(conversionMapper.selectById(99L)).thenAnswer(invocation -> {
            LaborConversionApplication saved = new LaborConversionApplication();
            saved.setId(99L);
            saved.setDraftLaborConditionId(11L);
            return saved;
        });
    }

    /** #1392: 同じ契約の申込みを2回記録できず、下書きも作らない。 */
    @Test
    void 既に申込みが記録された契約では二回目を409で断る() {
        LaborConversionApplication existing = new LaborConversionApplication();
        existing.setId(1L);
        existing.setLaborConditionId(10L);
        stubConversionPreconditions(List.of(existing), List.of());

        assertThatThrownBy(() -> service.applyConversion(conversionRequest()))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> {
                    assertThat(((BusinessException) e).getCode()).isEqualTo(409);
                    assertThat(((BusinessException) e).getMessageKey())
                            .isEqualTo("laborDeadline.error.conversionAlreadyRecorded");
                });
        verify(laborConditionService, never()).copyAsNewDraft(any(), any(), any());
        verify(conversionMapper, never()).insert(any(LaborConversionApplication.class));
    }

    /** #1392: 申込み記録が無くても無期転換の下書きが既にあれば二重に作らない。 */
    @Test
    void 無期転換の下書きが既にある契約では二回目を409で断る() {
        LaborCondition draft = new LaborCondition();
        draft.setId(11L);
        draft.setPreviousId(10L);
        draft.setStatus(LaborCondition.STATUS_DRAFT);
        draft.setRevisionReason(LaborCondition.REASON_CONVERSION);
        stubConversionPreconditions(List.of(), List.of(draft));

        assertThatThrownBy(() -> service.applyConversion(conversionRequest()))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getCode()).isEqualTo(409));
        verify(laborConditionService, never()).copyAsNewDraft(any(), any(), any());
        verify(conversionMapper, never()).insert(any(LaborConversionApplication.class));
    }

    /**
     * 低1: 申込みの下書きを削除した場合は、申込み行が残っていても記録し直せる。
     * （削除済みの下書きは liveDrafts に出てこない。）
     */
    @Test
    void 下書きを削除した申込みは記録し直せる() {
        LaborConversionApplication existing = new LaborConversionApplication();
        existing.setId(1L);
        existing.setLaborConditionId(10L);
        existing.setDraftLaborConditionId(11L);
        stubConversionPreconditions(List.of(existing), List.of(), List.of());
        stubDraftCreation();

        LaborConversionApplication saved = service.applyConversion(conversionRequest());

        assertThat(saved.getId()).isEqualTo(99L);
        verify(laborConditionService).copyAsNewDraft(eq(10L),
                eq(LaborCondition.REASON_CONVERSION), any());
        verify(conversionMapper).insert(any(LaborConversionApplication.class));
    }

    /** 低1の裏側: 下書きが残っている申込みは従来どおり二回目を409で断る。 */
    @Test
    void 下書きが残っている申込みは二回目を409で断る() {
        LaborConversionApplication existing = new LaborConversionApplication();
        existing.setId(1L);
        existing.setLaborConditionId(10L);
        existing.setDraftLaborConditionId(11L);
        LaborCondition liveDraft = new LaborCondition();
        liveDraft.setId(11L);
        liveDraft.setPreviousId(10L);
        liveDraft.setStatus(LaborCondition.STATUS_DRAFT);
        liveDraft.setRevisionReason(LaborCondition.REASON_CONVERSION);
        // 無期転換版の確認では出てこない形にして、申込み側の判定だけで断ることを見る。
        stubConversionPreconditions(List.of(existing), List.of(), List.of(liveDraft));

        assertThatThrownBy(() -> service.applyConversion(conversionRequest()))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getCode()).isEqualTo(409));
        verify(laborConditionService, never()).copyAsNewDraft(any(), any(), any());
        verify(conversionMapper, never()).insert(any(LaborConversionApplication.class));
    }

    /**
     * #1393: 対象でないと計算される1年契約でも、申込み自体は断らず記録できる。
     * （画面にボタンが出ることはUI契約テストで確かめる。）
     */
    @Test
    void 対象でない契約でも申込みを記録できる() {
        stubConversionPreconditions(List.of(), List.of());
        LaborConditionDto draft = new LaborConditionDto();
        draft.setId(11L);
        draft.setVersion(0);
        when(laborConditionService.copyAsNewDraft(eq(10L),
                eq(LaborCondition.REASON_CONVERSION), any())).thenReturn(draft);
        when(laborConditionService.updateDraft(eq(11L), any())).thenReturn(draft);
        when(conversionMapper.insert(any(LaborConversionApplication.class)))
                .thenAnswer(invocation -> {
                    invocation.getArgument(0, LaborConversionApplication.class).setId(99L);
                    return 1;
                });
        when(conversionMapper.selectById(99L)).thenAnswer(invocation -> {
            LaborConversionApplication saved = new LaborConversionApplication();
            saved.setId(99L);
            saved.setDraftLaborConditionId(11L);
            return saved;
        });

        LaborConversionApplication saved = service.applyConversion(conversionRequest());

        assertThat(saved.getId()).isEqualTo(99L);
        assertThat(saved.getDraftLaborConditionId()).isEqualTo(11L);
        verify(conversionMapper).insert(any(LaborConversionApplication.class));
    }

    /** 既に無期の契約には申込みを記録しない（対象外の人にボタンを出す副作用の防止）。 */
    @Test
    void 既に無期の契約では申込みを409で断る() {
        LaborCondition condition = fixedTermCondition();
        condition.setTermType(LaborCondition.TERM_INDEFINITE);
        condition.setContractEndDate(null);
        when(conditionMapper.selectOne(any())).thenReturn(condition);

        assertThatThrownBy(() -> service.applyConversion(conversionRequest()))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getMessageKey())
                        .isEqualTo("laborDeadline.error.conversionAlreadyIndefinite"));
        verify(laborConditionService, never()).copyAsNewDraft(any(), any(), any());
    }

    /** #1392: 一覧で申込み済みと分かる（HR）。 */
    @Test
    void 一覧に申込み済みと申込日が出る() {
        stubListPreconditions();
        LaborConversionApplication application = new LaborConversionApplication();
        application.setLaborConditionId(10L);
        application.setAppliedDate(LocalDate.of(2026, 12, 20));
        when(conversionMapper.selectList(any())).thenReturn(List.of(application));

        List<LaborDeadlineDto> rows = service.list(null, null, null, null,
                LocalDate.of(2026, 12, 25));

        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).getConversionApplied()).isTrue();
        assertThat(rows.get(0).getConversionAppliedDate())
                .isEqualTo(LocalDate.of(2026, 12, 20));
        // 1年契約は対象でないと計算される（#1393の前提）。
        assertThat(rows.get(0).getConversionApplicable()).isFalse();
    }

    /** 低1: 下書きを削除した申込みは一覧で「申込み済み」にならず、ボタンが戻る。 */
    @Test
    void 下書きを削除した申込みは一覧で申込み済みにならない() {
        stubListPreconditions();
        // 1回目: 確定版、2回目: 申込みが参照する残っている版（削除済みなので空）
        when(conditionMapper.selectList(any()))
                .thenReturn(List.of(fixedTermCondition()), List.of());
        LaborConversionApplication application = new LaborConversionApplication();
        application.setLaborConditionId(10L);
        application.setDraftLaborConditionId(11L);
        application.setAppliedDate(LocalDate.of(2026, 12, 20));
        when(conversionMapper.selectList(any())).thenReturn(List.of(application));

        List<LaborDeadlineDto> rows = service.list(null, null, null, null,
                LocalDate.of(2026, 12, 25));

        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).getConversionApplied()).isFalse();
        assertThat(rows.get(0).getConversionAppliedDate()).isNull();
    }

    /** 低1の裏側: 下書きが残っている申込みは一覧でも「申込み済み」のまま。 */
    @Test
    void 下書きが残っている申込みは一覧で申込み済みのまま() {
        stubListPreconditions();
        LaborCondition liveDraft = new LaborCondition();
        liveDraft.setId(11L);
        liveDraft.setStatus(LaborCondition.STATUS_DRAFT);
        when(conditionMapper.selectList(any()))
                .thenReturn(List.of(fixedTermCondition()), List.of(liveDraft));
        LaborConversionApplication application = new LaborConversionApplication();
        application.setLaborConditionId(10L);
        application.setDraftLaborConditionId(11L);
        application.setAppliedDate(LocalDate.of(2026, 12, 20));
        when(conversionMapper.selectList(any())).thenReturn(List.of(application));

        List<LaborDeadlineDto> rows = service.list(null, null, null, null,
                LocalDate.of(2026, 12, 25));

        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).getConversionApplied()).isTrue();
        assertThat(rows.get(0).getConversionAppliedDate())
                .isEqualTo(LocalDate.of(2026, 12, 20));
    }

    /**
     * #1394: マネージャーでは予告・無期転換・未交付の絞り込みを効かせず、
     * その値自体も応答に入れない。HRでは同じ絞り込みが効く。
     */
    @Test
    void マネージャーでは見せない情報の絞り込みが効かない() {
        stubListPreconditions();
        when(conversionMapper.selectList(any())).thenReturn(List.of());

        // HR: 無期転換が近い人だけに絞ると、対象でないこの人は出ない。
        assertThat(service.list(null, null, true, null, LocalDate.of(2026, 12, 25)))
                .isEmpty();

        loginAs("マネージャー");
        List<LaborDeadlineDto> rows = service.list(null, true, true, true,
                LocalDate.of(2026, 12, 25));

        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).getNonRenewalNoticeRequired()).isNull();
        assertThat(rows.get(0).getConversionApplicable()).isNull();
        assertThat(rows.get(0).getConversionApplied()).isNull();
        assertThat(rows.get(0).getNoticeDelivered()).isNull();
        assertThat(rows.get(0).getCoolingNeedsConfirmation()).isNull();
    }

    private void stubListPreconditions() {
        when(conditionMapper.selectList(any())).thenReturn(List.of(fixedTermCondition()));
        when(engineerMapper.selectBatchIds(any())).thenReturn(List.of(engineer()));
        when(decisionMapper.selectList(any())).thenReturn(List.of());
        when(deliveryMapper.selectList(any())).thenReturn(List.of());
    }

    private LaborDecisionRequest decisionRequest() {
        LaborDecisionRequest request = new LaborDecisionRequest();
        request.setLaborConditionId(10L);
        request.setDecision("NOT_RENEW");
        return request;
    }

    /** #1395: 本人へ伝えた日の未来日を断る。 */
    @Test
    void 本人へ伝えた日が未来なら断る() {
        when(conditionMapper.selectOne(any())).thenReturn(fixedTermCondition());
        LaborDecisionRequest request = decisionRequest();
        request.setNotifiedDate(LocalDate.now().plusDays(1));

        assertThatThrownBy(() -> service.saveDecision(request))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> {
                    assertThat(((BusinessException) e).getCode()).isEqualTo(400);
                    assertThat(((BusinessException) e).getMessageKey())
                            .isEqualTo("laborDeadline.error.notifiedDateFuture");
                });
        verify(decisionMapper, never()).insert(any(LaborContractDecision.class));
    }

    /** #1395: 証明書の交付日が請求日より前なら断る。 */
    @Test
    void 証明書の交付日が請求日より前なら断る() {
        when(conditionMapper.selectOne(any())).thenReturn(fixedTermCondition());
        LaborDecisionRequest request = decisionRequest();
        request.setCertificateRequestedDate(LocalDate.of(2026, 12, 24));
        request.setCertificateDeliveredDate(LocalDate.of(2026, 12, 1));

        assertThatThrownBy(() -> service.saveDecision(request))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> {
                    assertThat(((BusinessException) e).getCode()).isEqualTo(400);
                    assertThat(((BusinessException) e).getMessageKey()).isEqualTo(
                            "laborDeadline.error.certificateDeliveredBeforeRequested");
                });
        verify(decisionMapper, never()).insert(any(LaborContractDecision.class));
    }

    /** #1395: 当日・同日はあり得る日付として保存できる。 */
    @Test
    void 伝えた日が当日で証明書が同日交付なら保存できる() {
        when(conditionMapper.selectOne(any())).thenReturn(fixedTermCondition());
        when(decisionMapper.insert(any(LaborContractDecision.class)))
                .thenAnswer(invocation -> {
                    invocation.getArgument(0, LaborContractDecision.class).setId(7L);
                    return 1;
                });
        when(decisionMapper.selectById(7L)).thenAnswer(invocation -> {
            LaborContractDecision saved = new LaborContractDecision();
            saved.setId(7L);
            return saved;
        });
        LaborDecisionRequest request = decisionRequest();
        request.setNotifiedDate(LocalDate.now());
        request.setCertificateRequestedDate(LocalDate.of(2026, 12, 24));
        request.setCertificateDeliveredDate(LocalDate.of(2026, 12, 24));

        assertThat(service.saveDecision(request).getId()).isEqualTo(7L);
        verify(decisionMapper).insert(any(LaborContractDecision.class));
    }
}
