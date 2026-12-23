package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.controller.api.EngineerBpAffiliationApiController;
import com.ses.entity.BpCompany;
import com.ses.entity.BpPriceNegotiation;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerBpAffiliation;
import com.ses.mapper.BpPriceNegotiationMapper;
import com.ses.mapper.EngineerBpAffiliationMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.service.BpCompanyService;
import com.ses.service.EngineerBpAffiliationService;
import com.ses.service.security.DataScopeService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * BP所属・価格協議の会社範囲／要員範囲校验の単体テスト。
 * 会社側は BpCompanyService.requireAccessibleBpCompany（不存在・担当外は404）に委ねる。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class BpAffiliationNegotiationScopeUnitTest {

    @Mock
    private EngineerMapper engineerMapper;
    @Mock
    private BpCompanyService bpCompanyService;
    @Mock
    private EngineerBpAffiliationMapper affiliationMapper;
    @Mock
    private BpPriceNegotiationMapper negotiationMapper;

    private EngineerBpAffiliationServiceImpl affiliationService;
    private BpPriceNegotiationServiceImpl negotiationService;

    @BeforeEach
    void setUp() {
        affiliationService = new EngineerBpAffiliationServiceImpl(engineerMapper, bpCompanyService);
        ReflectionTestUtils.setField(affiliationService, "baseMapper", affiliationMapper);
        negotiationService = new BpPriceNegotiationServiceImpl(bpCompanyService);
        ReflectionTestUtils.setField(negotiationService, "baseMapper", negotiationMapper);
    }

    private BpCompany company(String status) {
        BpCompany company = BpCompany.builder()
                .legalName("範囲テストBP").entityType("CORPORATE").status(status).build();
        company.setId(100L);
        return company;
    }

    @Test
    @DisplayName("所属登録は範囲外・不存在会社（404）で所属行を作らない")
    void assignRejectsInaccessibleCompany() {
        when(engineerMapper.selectByIdForUpdate(10L)).thenReturn(new Engineer());
        when(bpCompanyService.requireAccessibleBpCompany(100L))
                .thenThrow(new BusinessException(404, "BP会社が見つかりません: 100"));

        BusinessException ex = assertThrows(BusinessException.class, () ->
                affiliationService.assignBpAffiliation(10L, 100L, LocalDate.of(2026, 1, 1), null));
        assertEquals(404, ex.getCode());
        verify(affiliationMapper, never()).insert(any(EngineerBpAffiliation.class));
    }

    @Test
    @DisplayName("所属登録は非ACTIVE会社を404で拒否する")
    void assignRejectsNonActiveCompany() {
        when(engineerMapper.selectByIdForUpdate(10L)).thenReturn(new Engineer());
        when(bpCompanyService.requireAccessibleBpCompany(100L)).thenReturn(company("SUSPENDED"));

        BusinessException ex = assertThrows(BusinessException.class, () ->
                affiliationService.assignBpAffiliation(10L, 100L, LocalDate.of(2026, 1, 1), null));
        assertEquals(404, ex.getCode());
        verify(affiliationMapper, never()).insert(any(EngineerBpAffiliation.class));
    }

    @Test
    @DisplayName("所属登録は不存在要員を404で拒否し、会社校验まで進まない")
    void assignRejectsMissingEngineer() {
        when(engineerMapper.selectByIdForUpdate(10L)).thenReturn(null);

        BusinessException ex = assertThrows(BusinessException.class, () ->
                affiliationService.assignBpAffiliation(10L, 100L, LocalDate.of(2026, 1, 1), null));
        assertEquals(404, ex.getCode());
        verify(bpCompanyService, never()).requireAccessibleBpCompany(any());
        verify(affiliationMapper, never()).insert(any(EngineerBpAffiliation.class));
    }

    @Test
    @DisplayName("価格協議の新規作成・読取・回答は範囲外・不存在会社で404になる")
    void negotiationRejectsInaccessibleCompany() {
        when(bpCompanyService.requireAccessibleBpCompany(100L))
                .thenThrow(new BusinessException(404, "BP会社が見つかりません: 100"));

        assertEquals(404, assertThrows(BusinessException.class, () ->
                negotiationService.requestNegotiation(100L, new BigDecimal("700000"), "要請", null)).getCode());
        assertEquals(404, assertThrows(BusinessException.class, () ->
                negotiationService.getNegotiationsByBpCompany(100L)).getCode());

        BpPriceNegotiation existing = BpPriceNegotiation.builder()
                .bpCompanyId(100L).status("REQUESTED").build();
        existing.setId(5L);
        when(negotiationMapper.selectById(5L)).thenReturn(existing);
        assertEquals(404, assertThrows(BusinessException.class, () ->
                negotiationService.respondNegotiation(5L, "AGREED", new BigDecimal("720000"), "合意")).getCode());

        verify(negotiationMapper, never()).insert(any(BpPriceNegotiation.class));
    }

    @Test
    @DisplayName("所属APIは要員範囲外なら登録・履歴・activeのいずれもserviceへ進まない")
    void affiliationApiRejectsOutOfScopeEngineer() {
        EngineerBpAffiliationService service = org.mockito.Mockito.mock(EngineerBpAffiliationService.class);
        DataScopeService dataScopeService = org.mockito.Mockito.mock(DataScopeService.class);
        doThrow(BusinessException.of(404, "error.scope.notFound"))
                .when(dataScopeService).assertAllowedEngineer(10L);
        EngineerBpAffiliationApiController controller =
                new EngineerBpAffiliationApiController(service, dataScopeService);

        EngineerBpAffiliationApiController.AffiliationReq req =
                new EngineerBpAffiliationApiController.AffiliationReq();
        req.setEngineerId(10L);
        req.setBpCompanyId(100L);
        req.setValidFrom(LocalDate.of(2026, 1, 1));

        assertThrows(BusinessException.class, () -> controller.assignAffiliation(req));
        assertThrows(BusinessException.class, () -> controller.getAffiliationHistory(10L));
        assertThrows(BusinessException.class, () -> controller.getActiveAffiliation(10L, null));

        verify(service, never()).assignBpAffiliation(any(), any(), any(), any());
        verify(service, never()).getAffiliationHistory(any());
        verify(service, never()).getActiveAffiliationAsOf(any(), any());
    }
}
