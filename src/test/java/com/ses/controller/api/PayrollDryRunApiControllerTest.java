package com.ses.controller.api;

import com.ses.common.exception.BusinessException;
import com.ses.common.result.ApiResult;
import com.ses.dto.payroll.PayrollDryRunRequest;
import com.ses.dto.payroll.PayrollDryRunResultDto;
import com.ses.service.AuditLogService;
import com.ses.service.FreeeIntegrationService;
import com.ses.service.security.DataScopeService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.MessageSource;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #1762: ドライランAPIの権限境界（管理者/HRのみ＋dataScope）と監査。
 * ロール自体の403は既存のPayrollSecurityAuditTest（/api/payroll/**）が担保する。
 */
@DisplayName("#1762 給与ドライランAPI")
class PayrollDryRunApiControllerTest {

    private FreeeIntegrationService service;
    private AuditLogService auditLogService;
    private DataScopeService dataScopeService;
    private FreeePayrollApiController controller;

    @BeforeEach
    void setUp() {
        service = mock(FreeeIntegrationService.class);
        auditLogService = mock(AuditLogService.class);
        dataScopeService = mock(DataScopeService.class);
        controller = new FreeePayrollApiController(service, mock(MessageSource.class),
                auditLogService, dataScopeService);
    }

    private PayrollDryRunRequest request(List<Long> ids) {
        PayrollDryRunRequest r = new PayrollDryRunRequest();
        r.setEngineerIds(ids);
        r.setYear(2026);
        r.setMonth(7);
        r.setType("salary");
        return r;
    }

    @Test
    @DisplayName("controller全体が管理者/HR限定（既存給与参照と同じ権限）")
    void 権限は管理者とHRのみ() {
        PreAuthorize ann = FreeePayrollApiController.class.getAnnotation(PreAuthorize.class);
        assertEquals("hasAnyRole('管理者','HR')", ann.value());
    }

    @Test
    @DisplayName("成功: dataScope確認→service→監査1行、no-storeで返す")
    void 成功時は監査して返す() {
        PayrollDryRunResultDto dto = new PayrollDryRunResultDto();
        dto.setRequestedCount(2);
        dto.setStatements(List.of());
        dto.setMissingEngineerIds(List.of());
        when(service.dryRunStatements(anyList(), anyInt(), anyInt(), anyString())).thenReturn(dto);

        ResponseEntity<ApiResult<PayrollDryRunResultDto>> res = controller.dryRun(request(List.of(7L, 8L)));

        assertEquals(200, res.getStatusCode().value());
        assertTrue(res.getHeaders().getCacheControl().contains("no-store"));
        verify(dataScopeService).assertAllowedEngineer(7L);
        verify(dataScopeService).assertAllowedEngineer(8L);
        verify(service).dryRunStatements(List.of(7L, 8L), 2026, 7, "salary");
        verify(auditLogService).recordRequired(any(), eq("POST"),
                eq("/api/payroll/statements/dry-run"), eq(200), eq("PAYROLL_DRY_RUN_202607"), eq(true));
    }

    @Test
    @DisplayName("dataScope範囲外の対象は拒否され、serviceは呼ばれない")
    void 範囲外対象を拒否する() {
        doThrow(BusinessException.of(404, "error.scope.notFound"))
                .when(dataScopeService).assertAllowedEngineer(99L);

        BusinessException e = assertThrows(BusinessException.class,
                () -> controller.dryRun(request(List.of(7L, 99L))));

        assertEquals(404, e.getCode());
        verify(service, never()).dryRunStatements(anyList(), anyInt(), anyInt(), anyString());
        verify(auditLogService).record(any(), eq("POST"),
                eq("/api/payroll/statements/dry-run"), eq(404), eq("PAYROLL_DRY_RUN_202607"), eq(false));
    }

    @Test
    @DisplayName("上限50名を超える場合は権限確認より先に400で拒否する")
    void 上限超過は権限確認より先に拒否する() {
        List<Long> ids = java.util.stream.LongStream.rangeClosed(1, 51).boxed().toList();

        BusinessException e = assertThrows(BusinessException.class,
                () -> controller.dryRun(request(ids)));

        assertEquals(400, e.getCode());
        assertEquals("error.payroll.dryRun.tooManyTargets", e.getMessageKey());
        // 対象者ごとの権限確認もserviceも走らない。
        verify(dataScopeService, never()).assertAllowedEngineer(any());
        verify(service, never()).dryRunStatements(anyList(), anyInt(), anyInt(), anyString());
        verify(auditLogService).record(any(), eq("POST"),
                eq("/api/payroll/statements/dry-run"), eq(400), eq("PAYROLL_DRY_RUN_202607"), eq(false));
    }

    @Test
    @DisplayName("重複を除いて上限以内なら上限では拒否しない")
    void 重複は上限の人数に数えない() {
        PayrollDryRunResultDto dto = new PayrollDryRunResultDto();
        dto.setRequestedCount(1);
        dto.setStatements(List.of());
        dto.setMissingEngineerIds(List.of());
        when(service.dryRunStatements(anyList(), anyInt(), anyInt(), anyString())).thenReturn(dto);
        List<Long> ids = java.util.Collections.nCopies(51, 7L);

        ResponseEntity<ApiResult<PayrollDryRunResultDto>> res = controller.dryRun(request(ids));

        assertEquals(200, res.getStatusCode().value());
    }

    @Test
    @DisplayName("対象未指定は400で、serviceは呼ばれない")
    void 対象未指定を拒否する() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> controller.dryRun(request(List.of())));

        assertEquals(400, e.getCode());
        assertEquals("error.payroll.dryRun.noTarget", e.getMessageKey());
        verify(service, never()).dryRunStatements(anyList(), anyInt(), anyInt(), anyString());
        verify(auditLogService, never()).recordRequired(anyString(), anyString(), anyString(),
                anyInt(), anyString(), anyBoolean());
    }
}
