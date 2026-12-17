package com.ses.service.certification;

import com.ses.entity.AuditLog;
import com.ses.mapper.EngineerCertificationMapper;
import com.ses.privacy.production.retention.catalog.SubjectAttribution;
import com.ses.privacy.production.retention.hold.PrivacyHoldGate;
import com.ses.privacy.production.retention.hold.PrivacyHoldPath;
import com.ses.privacy.production.retention.hold.PrivacyHoldTestGuards;
import com.ses.service.AuditLogService;
import com.ses.service.scheduler.TenantAwareBatchRunner;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 資格番号の保存期限の破棄（#698）の単体試験: 起算日・境界・hold・監査・設定年数。 */
class CertificationNumberRetentionServiceTest {

    private static final String TENANT = "default";
    private static final LocalDate AS_OF = LocalDate.of(2026, 12, 17);

    private final EngineerCertificationMapper mapper = mock(EngineerCertificationMapper.class);
    private final AuditLogService auditLogService = mock(AuditLogService.class);
    private final TransactionTemplate transactionTemplate = mock(TransactionTemplate.class);

    private CertificationNumberRetentionService service(PrivacyHoldTestGuards.Stub hold, int years) {
        org.mockito.Mockito.doAnswer(invocation ->
                        invocation.<TransactionCallback<Integer>>getArgument(0).doInTransaction(null))
                .when(transactionTemplate).execute(any());
        CertificationNumberRetentionService service = new CertificationNumberRetentionService(
                mapper, hold.guard, auditLogService, mock(TenantAwareBatchRunner.class),
                transactionTemplate, Clock.fixed(AS_OF.atStartOfDay(ZoneId.of("Asia/Tokyo")).toInstant(),
                ZoneId.of("Asia/Tokyo")));
        ReflectionTestUtils.setField(service, "numberRetentionYears", years);
        return service;
    }

    private static CertificationNumberRetentionCandidate candidate(long id) {
        CertificationNumberRetentionCandidate candidate = new CertificationNumberRetentionCandidate();
        candidate.setId(id);
        candidate.setTenantId(TENANT);
        candidate.setEngineerId(100L + id);
        candidate.setRecordState("ACTIVE");
        candidate.setVersion(3);
        return candidate;
    }

    @Test
    void 起算日は終端化_有効期限切れ_退社の最も早い日で有効期限は翌日から数える() {
        CertificationNumberRetentionCandidate candidate = candidate(1);
        candidate.setTerminalOn(LocalDate.of(2022, 4, 1));
        candidate.setExpiresOn(LocalDate.of(2021, 3, 31));
        candidate.setResignedAt(LocalDate.of(2023, 1, 1));
        candidate.setResignationCompletedOn(LocalDate.of(2023, 1, 10));

        // 有効期限 2021-03-31 の翌日 2021-04-01 が最も早い
        assertThat(CertificationNumberRetentionService.retentionStart(candidate))
                .isEqualTo(LocalDate.of(2021, 4, 1));

        CertificationNumberRetentionCandidate resignedOnly = candidate(2);
        resignedOnly.setResignationCompletedOn(LocalDate.of(2020, 6, 30));
        assertThat(CertificationNumberRetentionService.retentionStart(resignedOnly))
                .isEqualTo(LocalDate.of(2020, 6, 30));

        assertThat(CertificationNumberRetentionService.retentionStart(candidate(3))).isNull();
    }

    @Test
    void 境界の前日は消さず当日と翌日は消す() {
        CertificationNumberRetentionCandidate candidate = candidate(1);
        candidate.setTerminalOn(LocalDate.of(2021, 12, 17));

        assertThat(CertificationNumberRetentionService.isDue(candidate, LocalDate.of(2026, 12, 16), 5)).isFalse();
        assertThat(CertificationNumberRetentionService.isDue(candidate, LocalDate.of(2026, 12, 17), 5)).isTrue();
        assertThat(CertificationNumberRetentionService.isDue(candidate, LocalDate.of(2026, 12, 18), 5)).isTrue();
        // 設定年数を変えると判定も変わる
        assertThat(CertificationNumberRetentionService.isDue(candidate, LocalDate.of(2026, 12, 17), 6)).isFalse();
        assertThat(CertificationNumberRetentionService.isDue(candidate, LocalDate.of(2026, 12, 17), 1)).isTrue();
    }

    @Test
    void 期限を過ぎた番号だけを消し件数を監査に残す() {
        CertificationNumberRetentionCandidate cancelled = candidate(1);
        cancelled.setRecordState("CANCELLED");
        cancelled.setTerminalOn(LocalDate.of(2021, 12, 17));
        CertificationNumberRetentionCandidate superseded = candidate(2);
        superseded.setRecordState("SUPERSEDED");
        superseded.setTerminalOn(LocalDate.of(2020, 1, 1));
        CertificationNumberRetentionCandidate notDue = candidate(3);
        notDue.setExpiresOn(LocalDate.of(2030, 1, 1));
        CertificationNumberRetentionCandidate resigned = candidate(4);
        resigned.setResignedAt(LocalDate.of(2021, 1, 1));
        when(mapper.selectNumberRetentionCandidates(TENANT))
                .thenReturn(List.of(cancelled, superseded, notDue, resigned));
        when(mapper.purgeCertificateNumber(any(), eq(TENANT), eq(3))).thenReturn(1);

        int purged = service(PrivacyHoldTestGuards.stub(), 5).purgeTenant(TENANT, AS_OF);

        assertThat(purged).isEqualTo(3);
        verify(mapper).purgeCertificateNumber(1L, TENANT, 3);
        verify(mapper).purgeCertificateNumber(2L, TENANT, 3);
        verify(mapper).purgeCertificateNumber(4L, TENANT, 3);
        verify(mapper, never()).purgeCertificateNumber(eq(3L), any(), any());
        ArgumentCaptor<AuditLog> audit = ArgumentCaptor.forClass(AuditLog.class);
        verify(auditLogService).recordDomainEventRequired(audit.capture());
        assertThat(audit.getValue().getApplicationCode()).isEqualTo("CERTIFICATION_NUMBER_PURGED");
        assertThat(audit.getValue().getAfterState()).isEqualTo("purgedCount=3");
        assertThat(audit.getValue().getMethod()).hasSizeLessThanOrEqualTo(10);
    }

    @Test
    void hold中の要員の番号は消さず他の要員は消す() {
        CertificationNumberRetentionCandidate held = candidate(1);
        held.setTerminalOn(LocalDate.of(2020, 1, 1));
        CertificationNumberRetentionCandidate free = candidate(2);
        free.setTerminalOn(LocalDate.of(2020, 1, 1));
        when(mapper.selectNumberRetentionCandidates(TENANT)).thenReturn(List.of(held, free));
        when(mapper.purgeCertificateNumber(any(), eq(TENANT), eq(3))).thenReturn(1);

        PrivacyHoldTestGuards.Stub hold = PrivacyHoldTestGuards.stub().tenant(TENANT,
                PrivacyHoldTestGuards.verified(Set.of("ENGINEER:" + held.getEngineerId()), Set.of(),
                        Map.of("CERTIFICATION_PII", SubjectAttribution.ATTRIBUTABLE)));
        when(hold.resolver.certificationSubjects(eq(TENANT), any()))
                .thenReturn(Map.of(held.getId(), Set.of("ENGINEER:" + held.getEngineerId())));

        int purged = service(hold, 5).purgeTenant(TENANT, AS_OF);

        assertThat(purged).isEqualTo(1);
        verify(mapper, never()).purgeCertificateNumber(eq(held.getId()), any(), any());
        verify(mapper).purgeCertificateNumber(free.getId(), TENANT, 3);
        assertThat(hold.skipped(PrivacyHoldPath.D19, PrivacyHoldGate.Verdict.HELD)).isEqualTo(1);
    }

    @Test
    void gateが判定できないときとDATA_ELEMENT_holdのときは消さない() {
        CertificationNumberRetentionCandidate due = candidate(1);
        due.setTerminalOn(LocalDate.of(2020, 1, 1));
        when(mapper.selectNumberRetentionCandidates(TENANT)).thenReturn(List.of(due));

        PrivacyHoldTestGuards.Stub unavailable = PrivacyHoldTestGuards.stub()
                .tenant(TENANT, PrivacyHoldTestGuards.unavailable());
        assertThat(service(unavailable, 5).purgeTenant(TENANT, AS_OF)).isZero();

        PrivacyHoldTestGuards.Stub elementHeld = PrivacyHoldTestGuards.stub().tenant(TENANT,
                PrivacyHoldTestGuards.verified(Set.of(), Set.of("CERTIFICATION_PII"),
                        Map.of("CERTIFICATION_PII", SubjectAttribution.ATTRIBUTABLE)));
        assertThat(service(elementHeld, 5).purgeTenant(TENANT, AS_OF)).isZero();

        verify(mapper, never()).purgeCertificateNumber(any(), any(), any());
        verify(auditLogService, never()).recordDomainEventRequired(any());
    }

    @Test
    void 設定年数を短くするとその年数で消す() {
        CertificationNumberRetentionCandidate candidate = candidate(1);
        candidate.setTerminalOn(LocalDate.of(2024, 1, 1));
        when(mapper.selectNumberRetentionCandidates(TENANT)).thenReturn(List.of(candidate));
        when(mapper.purgeCertificateNumber(any(), eq(TENANT), eq(3))).thenReturn(1);

        assertThat(service(PrivacyHoldTestGuards.stub(), 5).purgeTenant(TENANT, AS_OF)).isZero();
        assertThat(service(PrivacyHoldTestGuards.stub(), 2).purgeTenant(TENANT, AS_OF)).isEqualTo(1);
    }
}
