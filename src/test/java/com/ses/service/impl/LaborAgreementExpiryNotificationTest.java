package com.ses.service.impl;

import com.ses.entity.DispatchOffice;
import com.ses.entity.LaborAgreement;
import com.ses.entity.SysUser;
import com.ses.mapper.DispatchOfficeMapper;
import com.ses.mapper.LaborAgreementMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.NotificationService;
import com.ses.service.compliance.ComplianceTenantResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 労使協定の期限通知（#1026 / #1216）。
 * どの事業所の協定か本文で分かること、事業所が付いていない協定は従来文言のままであること。
 */
@ExtendWith(MockitoExtension.class)
class LaborAgreementExpiryNotificationTest {

    @Mock private LaborAgreementMapper laborAgreementMapper;
    @Mock private DispatchOfficeMapper dispatchOfficeMapper;
    @Mock private SysUserMapper sysUserMapper;
    @Mock private NotificationService notificationService;
    @Mock private com.ses.service.compliance.TreatmentDocumentRegistrar documentRegistrar;
    @Mock private ComplianceTenantResolver tenantResolver;
    @Mock private com.ses.service.DocumentService documentService;
    @Mock private com.ses.mapper.ContractComplianceProfileMapper profileMapper;
    @Mock private com.ses.mapper.ContractComplianceSnapshotMapper snapshotMapper;
    @Mock private com.ses.mapper.EngineerDispatchEmploymentMapper dispatchEmploymentMapper;
    @Mock private com.ses.mapper.LaborAgreementWageCheckMapper wageCheckMapper;

    @InjectMocks
    private LaborAgreementServiceImpl service;

    private final LocalDate today = LocalDate.of(2026, 12, 24);

    @BeforeEach
    void setUp() {
        org.mockito.Mockito.lenient().when(tenantResolver.currentTenantId()).thenReturn("default");
        SysUser hr = new SysUser();
        hr.setId(501L);
        hr.setRole("HR");
        hr.setStatus(1);
        org.mockito.Mockito.lenient().when(sysUserMapper.selectList(any())).thenReturn(List.of(hr));
    }

    private LaborAgreement agreement(Long id, Long officeId) {
        LaborAgreement agreement = new LaborAgreement();
        agreement.setId(id);
        agreement.setTenantId("default");
        agreement.setDispatchOfficeId(officeId);
        agreement.setStatus(LaborAgreement.STATUS_ACTIVE);
        agreement.setValidTo(today.plusDays(30));
        return agreement;
    }

    @Test
    void 事業所名入りの文言で通知する() {
        when(laborAgreementMapper.selectList(any())).thenReturn(List.of(agreement(10L, 20L)));
        DispatchOffice office = new DispatchOffice();
        office.setId(20L);
        office.setTenantId("default");
        office.setName("架空本社事業所");
        when(dispatchOfficeMapper.selectOne(any())).thenReturn(office);

        service.notifyExpiringAgreements(today);

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(notificationService).publishToUser(eq(501L), eq("LABOR_AGREEMENT_EXPIRY"), any(),
                message.capture(), any(), eq("LABOR_AGREEMENT_EXPIRY:10:30:" + today.plusDays(30)),
                eq("dispatch-management"));
        assertTrue(message.getValue().contains("notification.msg.LABOR_AGREEMENT_EXPIRY.withOffice"),
                message.getValue());
        assertTrue(message.getValue().contains("架空本社事業所"), message.getValue());
        assertTrue(message.getValue().contains(today.plusDays(30).toString()), message.getValue());
    }

    @Test
    void 事業所が付いていない協定は従来文言のまま() {
        when(laborAgreementMapper.selectList(any())).thenReturn(List.of(agreement(11L, null)));

        service.notifyExpiringAgreements(today);

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(notificationService).publishToUser(eq(501L), eq("LABOR_AGREEMENT_EXPIRY"), any(),
                message.capture(), any(), any(), eq("dispatch-management"));
        assertTrue(message.getValue().startsWith("[\"notification.msg.LABOR_AGREEMENT_EXPIRY\","),
                message.getValue());
    }
}
