package com.ses.report;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.dto.report.ReportScheduleCreateRequest;
import com.ses.entity.ReportSchedule;
import com.ses.entity.ReportTemplateVersion;
import com.ses.mapper.ReportScheduleMapper;
import com.ses.mapper.ReportTemplateVersionMapper;
import com.ses.service.report.impl.ReportScheduleServiceImpl;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.security.OrganizationScopeService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ReportScheduleServiceImplTest {

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.clear();
    }

    @Test
    void managerScheduleStoresCreationScopeAndStartsDisabled() {
        AccountingTenantContextHolder.setTenantId("default");
        ReportScheduleMapper scheduleMapper = mock(ReportScheduleMapper.class);
        ReportTemplateVersionMapper versionMapper = mock(ReportTemplateVersionMapper.class);
        OrganizationScopeService scopeService = mock(OrganizationScopeService.class);
        ReportScheduleServiceImpl service = new ReportScheduleServiceImpl(scheduleMapper, versionMapper,
                scopeService, new ObjectMapper());
        authenticate(7L, "マネージャー");
        when(versionMapper.selectOne(any())).thenReturn(publishedVersion());
        when(scopeService.allowedOrganizationIds(any())).thenReturn(Set.of(10L));
        when(scopeService.allowedDirectUserIds(any())).thenReturn(Set.of(20L));
        when(scopeService.allowedEngineerIds(any())).thenReturn(Set.of(30L));
        when(scopeService.allowedContractIds(any())).thenReturn(Set.of(40L));
        when(scopeService.allowedInvoiceIds(any())).thenReturn(Set.of(50L));
        doAnswer(invocation -> {
            ReportSchedule schedule = invocation.getArgument(0);
            schedule.setId(11L);
            return 1;
        }).when(scheduleMapper).insert(any(ReportSchedule.class));

        ReportScheduleCreateRequest request = new ReportScheduleCreateRequest();
        request.setTemplateVersionId(3L);
        request.setCronExpression("0 0 9 1 * *");
        request.setNextRunAt(LocalDateTime.of(2026, 9, 1, 9, 0));

        ReportSchedule schedule = service.create(request);

        assertThat(schedule.getEnabled()).isZero();
        assertThat(schedule.getTimezoneId()).isEqualTo("Asia/Tokyo");
        assertThat(schedule.getScopeOwnerId()).isEqualTo(7L);
        assertThat(schedule.getOrganizationScopeJson()).contains("\"invoiceIds\":[50]");
        assertThat(schedule.getScopeHash()).hasSize(64);
        verify(scheduleMapper).insert(any(ReportSchedule.class));
    }

    @Test
    void invalidCronIsRejectedBeforePersistingSchedule() {
        AccountingTenantContextHolder.setTenantId("default");
        ReportScheduleMapper scheduleMapper = mock(ReportScheduleMapper.class);
        ReportTemplateVersionMapper versionMapper = mock(ReportTemplateVersionMapper.class);
        OrganizationScopeService scopeService = mock(OrganizationScopeService.class);
        ReportScheduleServiceImpl service = new ReportScheduleServiceImpl(scheduleMapper, versionMapper,
                scopeService, new ObjectMapper());
        authenticate(1L, "管理者");
        ReportScheduleCreateRequest request = new ReportScheduleCreateRequest();
        request.setTemplateVersionId(3L);
        request.setCronExpression("not-a-cron");

        assertThatThrownBy(() -> service.create(request))
                .hasMessageContaining("error.managementReport.scheduleInvalid");
    }

    @Test
    void missingNextRunUsesNextCronOccurrenceInTokyo() {
        AccountingTenantContextHolder.setTenantId("default");
        ReportScheduleMapper scheduleMapper = mock(ReportScheduleMapper.class);
        ReportTemplateVersionMapper versionMapper = mock(ReportTemplateVersionMapper.class);
        OrganizationScopeService scopeService = mock(OrganizationScopeService.class);
        ReportScheduleServiceImpl service = new ReportScheduleServiceImpl(scheduleMapper, versionMapper,
                scopeService, new ObjectMapper());
        authenticate(1L, "管理者");
        when(versionMapper.selectOne(any())).thenReturn(publishedVersion());
        doAnswer(invocation -> 1).when(scheduleMapper).insert(any(ReportSchedule.class));

        ReportScheduleCreateRequest request = new ReportScheduleCreateRequest();
        request.setTemplateVersionId(3L);
        request.setCronExpression("0 0 9 1 * *");

        ReportSchedule schedule = service.create(request);

        assertThat(schedule.getNextRunAt().getDayOfMonth()).isEqualTo(1);
        assertThat(schedule.getNextRunAt().getHour()).isEqualTo(9);
        assertThat(schedule.getNextRunAt().getMinute()).isZero();
    }

    @Test
    void setEnabledは専用SQLで更新しentityを書き戻さない() {
        AccountingTenantContextHolder.setTenantId("default");
        ReportScheduleMapper scheduleMapper = mock(ReportScheduleMapper.class);
        ReportScheduleServiceImpl service = new ReportScheduleServiceImpl(scheduleMapper,
                mock(ReportTemplateVersionMapper.class), mock(OrganizationScopeService.class), new ObjectMapper());
        authenticate(1L, "管理者");
        ReportSchedule current = schedule(11L, 1, "0 0 9 1 * ?", LocalDateTime.now().plusDays(1));
        ReportSchedule refreshed = new ReportSchedule();
        refreshed.setId(11L);
        refreshed.setEnabled(0);
        refreshed.setVersion(4);
        when(scheduleMapper.selectOne(any())).thenReturn(current, refreshed);
        when(scheduleMapper.updateEnabled(eq("default"), eq(11L), eq(0), eq(1L),
                any(LocalDateTime.class), isNull())).thenReturn(1);

        ReportSchedule result = service.setEnabled(11L, false);

        // 読取済みentityのupdateById/update(entity, wrapper)はlease列を古い値へ戻すため使わない。
        assertThat(result).isSameAs(refreshed);
        verify(scheduleMapper).updateEnabled(eq("default"), eq(11L), eq(0), eq(1L),
                any(LocalDateTime.class), isNull());
    }

    @Test
    void setEnabledは対象がなければ404とし更新しない() {
        AccountingTenantContextHolder.setTenantId("default");
        ReportScheduleMapper scheduleMapper = mock(ReportScheduleMapper.class);
        ReportScheduleServiceImpl service = new ReportScheduleServiceImpl(scheduleMapper,
                mock(ReportTemplateVersionMapper.class), mock(OrganizationScopeService.class), new ObjectMapper());
        authenticate(1L, "管理者");
        when(scheduleMapper.selectOne(any())).thenReturn(null);

        assertThatThrownBy(() -> service.setEnabled(12L, true))
                .hasMessageContaining("error.managementReport.scheduleNotFound");
        verify(scheduleMapper, never()).updateEnabled(any(), any(), any(Integer.class), any(), any(), any());
    }

    @Test
    void 手動有効化は過ぎたnextRunAtを有効化時点より後の次回へ計算し直す() {
        // #771: 03:18の回を過ぎて有効化したら次回は次の偶数分で、直後に補って実行しない。
        AccountingTenantContextHolder.setTenantId("default");
        ReportScheduleMapper scheduleMapper = mock(ReportScheduleMapper.class);
        ReportScheduleServiceImpl service = new ReportScheduleServiceImpl(scheduleMapper,
                mock(ReportTemplateVersionMapper.class), mock(OrganizationScopeService.class), new ObjectMapper());
        authenticate(1L, "管理者");
        LocalDateTime before = LocalDateTime.now(java.time.ZoneId.of("Asia/Tokyo"));
        ReportSchedule current = schedule(11L, 0, "0 */2 * * * ?", before.minusHours(1));
        ReportSchedule refreshed = schedule(11L, 1, "0 */2 * * * ?", before.plusMinutes(2));
        when(scheduleMapper.selectOne(any())).thenReturn(current, refreshed);
        org.mockito.ArgumentCaptor<LocalDateTime> recomputed =
                org.mockito.ArgumentCaptor.forClass(LocalDateTime.class);
        when(scheduleMapper.updateEnabled(eq("default"), eq(11L), eq(1), eq(1L),
                any(LocalDateTime.class), recomputed.capture())).thenReturn(1);

        service.setEnabled(11L, true);

        assertThat(recomputed.getValue()).isAfter(before);
        assertThat(recomputed.getValue()).isBeforeOrEqualTo(before.plusMinutes(2).plusSeconds(1));
        assertThat(recomputed.getValue().getMinute() % 2).isZero();
        assertThat(recomputed.getValue().getSecond()).isZero();
    }

    @Test
    void 手動有効化は未到来のnextRunAtを飛ばさない() {
        AccountingTenantContextHolder.setTenantId("default");
        ReportScheduleMapper scheduleMapper = mock(ReportScheduleMapper.class);
        ReportScheduleServiceImpl service = new ReportScheduleServiceImpl(scheduleMapper,
                mock(ReportTemplateVersionMapper.class), mock(OrganizationScopeService.class), new ObjectMapper());
        authenticate(1L, "管理者");
        LocalDateTime future = LocalDateTime.now(java.time.ZoneId.of("Asia/Tokyo")).plusDays(10);
        ReportSchedule current = schedule(11L, 0, "0 0 9 1 * ?", future);
        ReportSchedule refreshed = schedule(11L, 1, "0 0 9 1 * ?", future);
        when(scheduleMapper.selectOne(any())).thenReturn(current, refreshed);
        when(scheduleMapper.updateEnabled(eq("default"), eq(11L), eq(1), eq(1L),
                any(LocalDateTime.class), isNull())).thenReturn(1);

        ReportSchedule result = service.setEnabled(11L, true);

        assertThat(result.getNextRunAt()).isEqualTo(future);
        verify(scheduleMapper).updateEnabled(eq("default"), eq(11L), eq(1), eq(1L),
                any(LocalDateTime.class), isNull());
    }

    @Test
    void 自動停止からの再開と保持中の論理runはnextRunAtを計算し直さない() {
        // §14.2: 自動停止再開・retry保持中は保持した位置から同一論理runを再開する。
        AccountingTenantContextHolder.setTenantId("default");
        ReportScheduleMapper scheduleMapper = mock(ReportScheduleMapper.class);
        ReportScheduleServiceImpl service = new ReportScheduleServiceImpl(scheduleMapper,
                mock(ReportTemplateVersionMapper.class), mock(OrganizationScopeService.class), new ObjectMapper());
        authenticate(1L, "管理者");
        LocalDateTime past = LocalDateTime.now(java.time.ZoneId.of("Asia/Tokyo")).minusMonths(2);

        ReportSchedule autoStopped = schedule(11L, 0, "0 0 9 1 * ?", past);
        autoStopped.setLastErrorCode(ReportScheduleMapper.RETRY_EXHAUSTED_ERROR_CODE);
        autoStopped.setRetryScheduledAt(past.plusMinutes(60));
        autoStopped.setProcessingLogicalRunAt(past);
        ReportSchedule heldRetry = schedule(12L, 0, "0 0 9 1 * ?", past);
        heldRetry.setLastErrorCode("SCHEDULE_GENERATION_FAILED");
        heldRetry.setRetryScheduledAt(past.plusMinutes(5));
        heldRetry.setProcessingLogicalRunAt(past);
        when(scheduleMapper.selectOne(any())).thenReturn(autoStopped, autoStopped, heldRetry, heldRetry);
        when(scheduleMapper.updateEnabled(eq("default"), any(), eq(1), eq(1L),
                any(LocalDateTime.class), isNull())).thenReturn(1);

        service.setEnabled(11L, true);
        service.setEnabled(12L, true);

        verify(scheduleMapper).updateEnabled(eq("default"), eq(11L), eq(1), eq(1L),
                any(LocalDateTime.class), isNull());
        verify(scheduleMapper).updateEnabled(eq("default"), eq(12L), eq(1), eq(1L),
                any(LocalDateTime.class), isNull());
    }

    private ReportSchedule schedule(Long id, int enabled, String cron, LocalDateTime nextRunAt) {
        ReportSchedule schedule = new ReportSchedule();
        schedule.setId(id);
        schedule.setEnabled(enabled);
        schedule.setCronExpression(cron);
        schedule.setTimezoneId("Asia/Tokyo");
        schedule.setNextRunAt(nextRunAt);
        schedule.setVersion(0);
        return schedule;
    }

    @Test
    void setEnabledは管理者以外を拒否しDBへ触れない() {
        AccountingTenantContextHolder.setTenantId("default");
        ReportScheduleMapper scheduleMapper = mock(ReportScheduleMapper.class);
        ReportScheduleServiceImpl service = new ReportScheduleServiceImpl(scheduleMapper,
                mock(ReportTemplateVersionMapper.class), mock(OrganizationScopeService.class), new ObjectMapper());
        authenticate(7L, "マネージャー");

        assertThatThrownBy(() -> service.setEnabled(11L, true))
                .hasMessageContaining("error.managementReport.adminRequired");
        verifyNoInteractions(scheduleMapper);
    }

    @Test
    void createはlease_token_retry列を初期値のまま作成する() {
        AccountingTenantContextHolder.setTenantId("default");
        ReportScheduleMapper scheduleMapper = mock(ReportScheduleMapper.class);
        ReportTemplateVersionMapper versionMapper = mock(ReportTemplateVersionMapper.class);
        ReportScheduleServiceImpl service = new ReportScheduleServiceImpl(scheduleMapper, versionMapper,
                mock(OrganizationScopeService.class), new ObjectMapper());
        authenticate(1L, "管理者");
        when(versionMapper.selectOne(any())).thenReturn(publishedVersion());
        ReportSchedule[] inserted = new ReportSchedule[1];
        doAnswer(invocation -> {
            inserted[0] = invocation.getArgument(0);
            return 1;
        }).when(scheduleMapper).insert(any(ReportSchedule.class));
        ReportScheduleCreateRequest request = new ReportScheduleCreateRequest();
        request.setTemplateVersionId(3L);
        request.setCronExpression("0 0 9 1 * *");
        request.setNextRunAt(LocalDateTime.of(2026, 9, 1, 9, 0));

        service.create(request);

        assertThat(inserted[0]).isNotNull();
        assertThat(inserted[0].getProcessingClaimToken()).isNull();
        assertThat(inserted[0].getProcessingClaimedAt()).isNull();
        assertThat(inserted[0].getProcessingLogicalRunAt()).isNull();
        assertThat(inserted[0].getRetryScheduledAt()).isNull();
        assertThat(inserted[0].getEnabled()).isZero();
    }

    private void authenticate(Long userId, String role) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(String.valueOf(userId), "N/A",
                        List.of(new SimpleGrantedAuthority("ROLE_" + role))));
    }

    private ReportTemplateVersion publishedVersion() {
        ReportTemplateVersion version = new ReportTemplateVersion();
        version.setId(3L);
        version.setStatus("PUBLISHED");
        return version;
    }
}
