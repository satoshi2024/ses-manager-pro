package com.ses.service.attendance;

import com.ses.common.exception.BusinessException;
import com.ses.dto.attendance.overtime.OvertimeAgreementDto;
import com.ses.dto.attendance.overtime.OvertimeAgreementSaveRequest;
import com.ses.entity.OvertimeAgreement;
import com.ses.mapper.ContractComplianceProfileMapper;
import com.ses.mapper.OrganizationUnitMapper;
import com.ses.mapper.OvertimeAgreementMapper;
import com.ses.service.attendance.overtime.OvertimeAgreementAdminService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** #1131: 36協定の登録入口（権限・期間の重なり・月初）の回帰。 */
@ExtendWith(MockitoExtension.class)
class OvertimeAgreementAdminServiceTest {

    @Mock
    private OvertimeAgreementMapper overtimeAgreementMapper;
    @Mock
    private OrganizationUnitMapper organizationUnitMapper;
    @Mock
    private ContractComplianceProfileMapper contractComplianceProfileMapper;

    @Mock
    private com.ses.service.security.OrganizationScopeService organizationScopeService;
    @Mock
    private com.ses.mapper.EngineerMapper engineerMapper;

    @InjectMocks
    private OvertimeAgreementAdminService service;

    /** 更新経路の LambdaUpdateWrapper / LambdaQueryWrapper が列名を解決できるようにする（実行順に依らない）。 */
    @org.junit.jupiter.api.BeforeAll
    static void initTableInfo() {
        var assistant = new org.apache.ibatis.builder.MapperBuilderAssistant(
                new com.baomidou.mybatisplus.core.MybatisConfiguration(), "");
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(assistant, OvertimeAgreement.class);
    }

    @BeforeEach
    void authenticateHr() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("92001", "n/a",
                        List.of(new SimpleGrantedAuthority("ROLE_HR"))));
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void HRが36協定を登録できる() {
        when(organizationUnitMapper.lockIdsByLegalEntityId(100L)).thenReturn(List.of(1L));
        when(overtimeAgreementMapper.selectList(any())).thenReturn(List.of());
        when(overtimeAgreementMapper.insert(any(OvertimeAgreement.class))).thenAnswer(invocation -> {
            OvertimeAgreement agreement = invocation.getArgument(0);
            agreement.setId(7L);
            return 1;
        });
        when(overtimeAgreementMapper.selectById(7L)).thenAnswer(invocation -> {
            OvertimeAgreement agreement = new OvertimeAgreement();
            agreement.setId(7L);
            agreement.setLegalEntityId(100L);
            agreement.setValidFrom(LocalDate.of(2026, 4, 1));
            agreement.setSpecialClause(1);
            agreement.setNormalMonthLimitMinutes(45 * 60);
            agreement.setVersion(0);
            return agreement;
        });
        when(organizationUnitMapper.selectList(any())).thenReturn(List.of());

        OvertimeAgreementDto dto = service.createAgreement(request());

        assertEquals(7L, dto.getId());
        assertEquals(45 * 60, dto.getNormalMonthLimitMinutes());
        ArgumentCaptor<OvertimeAgreement> captor = ArgumentCaptor.forClass(OvertimeAgreement.class);
        verify(overtimeAgreementMapper).insert(captor.capture());
        assertEquals(1, captor.getValue().getSpecialClause());
        assertEquals(LocalDate.of(2026, 4, 1), captor.getValue().getValidFrom());
        // 期間重複の確認前に法人単位のlockを取る（同時登録の直列化）
        verify(organizationUnitMapper).lockIdsByLegalEntityId(100L);
    }

    @Test
    void 適用期間が重なる協定は登録できない() {
        when(organizationUnitMapper.lockIdsByLegalEntityId(100L)).thenReturn(List.of(1L));
        OvertimeAgreement existing = new OvertimeAgreement();
        existing.setId(3L);
        existing.setLegalEntityId(100L);
        existing.setValidFrom(LocalDate.of(2026, 4, 1));
        existing.setValidTo(LocalDate.of(2027, 3, 31));
        when(overtimeAgreementMapper.selectList(any())).thenReturn(List.of(existing));

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.createAgreement(request()));

        assertEquals("overtimeAgreement.validation.periodOverlap", e.getMessageKey());
        verify(overtimeAgreementMapper, never()).insert(any(OvertimeAgreement.class));
    }

    @Test
    void 適用開始が月初でない協定は登録できない() {
        OvertimeAgreementSaveRequest request = request();
        request.setValidFrom(LocalDate.of(2026, 4, 15));

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.createAgreement(request));

        assertEquals("overtimeAgreement.validation.validFromMonthStart", e.getMessageKey());
        verify(overtimeAgreementMapper, never()).insert(any(OvertimeAgreement.class));
    }

    @Test
    void マネージャーは登録できない() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("92002", "n/a",
                        List.of(new SimpleGrantedAuthority("ROLE_マネージャー"))));

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.createAgreement(request()));

        assertEquals(403, e.getCode());
        verify(overtimeAgreementMapper, never()).insert(any(OvertimeAgreement.class));
    }

    /**
     * 低1: 更新は最初の読取りで対象行をX lockし、その後に旧・新法人のlock（ID昇順）→
     * 期間重複の確認→更新の順に進む。通常の読取りを先にすると REPEATABLE READ の
     * snapshot が固定され、同時に commit された重複行を見落とす。
     */
    @Test
    void 更新は対象行のlockから始めて旧新法人のlockの後に重複を確認する() {
        OvertimeAgreement existing = agreement(7L, 100L, 3);
        when(overtimeAgreementMapper.selectByIdForUpdate(7L)).thenReturn(existing);
        when(organizationUnitMapper.lockIdsByLegalEntityId(100L)).thenReturn(List.of(1L));
        when(organizationUnitMapper.lockIdsByLegalEntityId(200L)).thenReturn(List.of(2L));
        when(overtimeAgreementMapper.selectList(any())).thenReturn(List.of());
        when(overtimeAgreementMapper.update(any(), any())).thenReturn(1);
        when(overtimeAgreementMapper.selectById(7L)).thenReturn(agreement(7L, 200L, 4));
        when(organizationUnitMapper.selectList(any())).thenReturn(List.of());

        OvertimeAgreementSaveRequest request = request();
        request.setLegalEntityId(200L);
        request.setVersion(3);
        OvertimeAgreementDto dto = service.updateAgreement(7L, request);

        assertEquals(200L, dto.getLegalEntityId());
        assertEquals(4, dto.getVersion());
        InOrder order = inOrder(overtimeAgreementMapper, organizationUnitMapper);
        order.verify(overtimeAgreementMapper).selectByIdForUpdate(7L);
        order.verify(organizationUnitMapper).lockIdsByLegalEntityId(100L);
        order.verify(organizationUnitMapper).lockIdsByLegalEntityId(200L);
        order.verify(overtimeAgreementMapper).selectList(any());
        order.verify(overtimeAgreementMapper).update(any(), any());
    }

    @Test
    void 更新はlockした現在値とversionが合わなければ409で法人lockも更新もしない() {
        when(overtimeAgreementMapper.selectByIdForUpdate(7L)).thenReturn(agreement(7L, 100L, 3));

        OvertimeAgreementSaveRequest request = request();
        request.setVersion(2);
        BusinessException e = assertThrows(BusinessException.class,
                () -> service.updateAgreement(7L, request));

        assertEquals(409, e.getCode());
        assertEquals("overtimeAgreement.error.versionConflict", e.getMessageKey());
        verify(organizationUnitMapper, never()).lockIdsByLegalEntityId(any());
        verify(overtimeAgreementMapper, never()).update(any(), any());
    }

    @Test
    void 更新対象が無ければ404で法人lockも更新もしない() {
        when(overtimeAgreementMapper.selectByIdForUpdate(99L)).thenReturn(null);

        OvertimeAgreementSaveRequest request = request();
        request.setVersion(0);
        BusinessException e = assertThrows(BusinessException.class,
                () -> service.updateAgreement(99L, request));

        assertEquals(404, e.getCode());
        verify(organizationUnitMapper, never()).lockIdsByLegalEntityId(any());
        verify(overtimeAgreementMapper, never()).update(any(), any());
    }

    private OvertimeAgreement agreement(Long id, Long legalEntityId, int version) {
        OvertimeAgreement agreement = new OvertimeAgreement();
        agreement.setId(id);
        agreement.setLegalEntityId(legalEntityId);
        agreement.setValidFrom(LocalDate.of(2026, 4, 1));
        agreement.setValidTo(LocalDate.of(2027, 3, 31));
        agreement.setSpecialClause(1);
        agreement.setNormalMonthLimitMinutes(45 * 60);
        agreement.setVersion(version);
        return agreement;
    }

    private OvertimeAgreementSaveRequest request() {
        OvertimeAgreementSaveRequest request = new OvertimeAgreementSaveRequest();
        request.setLegalEntityId(100L);
        request.setValidFrom(LocalDate.of(2026, 4, 1));
        request.setValidTo(LocalDate.of(2027, 3, 31));
        request.setSpecialClause(true);
        request.setNormalMonthLimitMinutes(45 * 60);
        request.setNormalYearLimitMinutes(360 * 60);
        request.setSpecialYearLimitMinutes(720 * 60);
        request.setTotalMonthLimitMinutes(100 * 60);
        request.setMultiMonthAverageLimitMinutes(80 * 60);
        request.setExceedMonthCountLimit(6);
        return request;
    }

    @Test
    void 適用区分は全員が見つからなければ更新しない() {
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""), com.ses.entity.Engineer.class);
        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId("default");
        try {
            var update = new com.ses.dto.attendance.overtime.OvertimeApplicabilityUpdateRequest();
            update.setEngineerIds(List.of(1L, 2L, 2L));
            update.setExempt(false);
            when(engineerMapper.update(any(), any())).thenReturn(2);
            assertEquals(2, service.updateApplicability(update));
            when(engineerMapper.update(any(), any())).thenReturn(1);
            assertEquals(404, assertThrows(BusinessException.class,
                    () -> service.updateApplicability(update)).getCode());
        } finally {
            com.ses.service.accounting.AccountingTenantContextHolder.clear();
        }
    }

    @Test
    void 営業は適用区分を変えられない() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("92002", "n/a",
                        List.of(new SimpleGrantedAuthority("ROLE_営業"))));
        assertThrows(BusinessException.class, () -> service.listApplicability());
        verify(engineerMapper, never()).selectList(any());
    }
}
