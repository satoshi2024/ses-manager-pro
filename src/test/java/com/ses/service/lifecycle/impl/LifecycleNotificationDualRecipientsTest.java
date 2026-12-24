package com.ses.service.lifecycle.impl;

import com.ses.entity.LifecycleCase;
import com.ses.entity.LifecycleTask;
import com.ses.entity.SysUser;
import com.ses.mapper.SysUserMapper;
import com.ses.service.NotificationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * W3-21a review P3-7（W3-21b）: 二者確認の「確認待ち」通知は、lifecycle menuの全利用者への配信をやめ、
 * 案件のtenantの有効な確認者（管理者・HR）と有効なタスクの担当者（review P3-3(a)）だけへ個別に送る。
 * 提出者本人は宛先から除く（RB-POSTLAUNCH D-3）。
 */
class LifecycleNotificationDualRecipientsTest {

    /** 宛先の誰でもない提出者（要員本人の提出など）。 */
    private static final long OTHER_SUBMITTER = 99L;

    private NotificationService notificationService;
    private SysUserMapper sysUserMapper;
    private LifecycleNotificationServiceImpl service;

    @BeforeEach
    void setUp() {
        notificationService = mock(NotificationService.class);
        sysUserMapper = mock(SysUserMapper.class);
        service = new LifecycleNotificationServiceImpl(notificationService, sysUserMapper);
    }

    @Test
    void 確認待ちは案件tenantの有効な管理者とHRと担当者だけへ個別に送り全体配信しない() {
        when(sysUserMapper.selectActiveByRoleAndTenant("管理者", "tenant-a")).thenReturn(List.of(user(10L)));
        when(sysUserMapper.selectActiveByRoleAndTenant("HR", "tenant-a")).thenReturn(List.of(user(11L), user(12L)));
        when(sysUserMapper.selectByIdAndTenant(20L, "tenant-a")).thenReturn(user(20L));

        service.notifyDualConfirmationSubmitted(task(20L), lifecycleCase(" tenant-a "), 55L, OTHER_SUBMITTER);

        ArgumentCaptor<Long> recipients = ArgumentCaptor.forClass(Long.class);
        verify(notificationService, times(4)).publishToUser(recipients.capture(), eq("DUAL_CONFIRMATION_PENDING"),
                anyString(), anyString(), eq("/lifecycle/30"), eq("lifecycle-dual-submitted-55"), eq("lifecycle"));
        assertThat(recipients.getAllValues()).containsExactly(10L, 11L, 12L, 20L);
        verify(notificationService, never()).publish(anyString(), anyString(), anyString(), anyString(), anyString(),
                anyString());
        verify(notificationService, never()).publish(anyString(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void 担当者が確認者でもあれば1回だけ送り通知本文に業務commentや案件titleを載せない() {
        when(sysUserMapper.selectActiveByRoleAndTenant("管理者", "tenant-a")).thenReturn(List.of());
        when(sysUserMapper.selectActiveByRoleAndTenant("HR", "tenant-a")).thenReturn(List.of(user(20L)));
        when(sysUserMapper.selectByIdAndTenant(20L, "tenant-a")).thenReturn(user(20L));

        service.notifyDualConfirmationSubmitted(task(20L), lifecycleCase("tenant-a"), 55L, OTHER_SUBMITTER);

        ArgumentCaptor<String> title = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(notificationService, times(1)).publishToUser(eq(20L), eq("DUAL_CONFIRMATION_PENDING"), title.capture(),
                message.capture(), anyString(), anyString(), eq("lifecycle"));
        assertThat(title.getValue() + message.getValue()).contains("LC-W321B", "二者確認")
                .doesNotContain("氏名入りの案件タイトル");
    }

    @Test
    void 案件のtenantが無ければ確認者を検索せず有効な担当者だけへ送る() {
        when(sysUserMapper.selectById(20L)).thenReturn(user(20L));

        service.notifyDualConfirmationSubmitted(task(20L), lifecycleCase(null), 55L, OTHER_SUBMITTER);

        verify(sysUserMapper, never()).selectActiveByRoleAndTenant(anyString(), anyString());
        verify(notificationService, times(1)).publishToUser(eq(20L), eq("DUAL_CONFIRMATION_PENDING"), anyString(),
                anyString(), anyString(), anyString(), eq("lifecycle"));
    }

    @Test
    void 無効または別tenantの担当者には送らず確認者には送る() {
        when(sysUserMapper.selectActiveByRoleAndTenant("管理者", "tenant-a")).thenReturn(List.of(user(10L)));
        when(sysUserMapper.selectActiveByRoleAndTenant("HR", "tenant-a")).thenReturn(List.of());
        SysUser disabled = user(20L);
        disabled.setStatus(0);
        when(sysUserMapper.selectByIdAndTenant(20L, "tenant-a")).thenReturn(disabled);

        service.notifyDualConfirmationSubmitted(task(20L), lifecycleCase("tenant-a"), 55L, OTHER_SUBMITTER);
        // 別tenant・削除済みは tenant限定の検索で見つからない
        service.notifyDualConfirmationSubmitted(task(21L), lifecycleCase("tenant-a"), 56L, OTHER_SUBMITTER);

        verify(notificationService, never()).publishToUser(eq(20L), any(), any(), any(), any(), any(), any());
        verify(notificationService, never()).publishToUser(eq(21L), any(), any(), any(), any(), any(), any());
        verify(notificationService, times(2)).publishToUser(eq(10L), eq("DUAL_CONFIRMATION_PENDING"), anyString(),
                anyString(), anyString(), anyString(), eq("lifecycle"));
    }

    @Test
    void 担当者も確認者もいなければ誰にも送らない() {
        when(sysUserMapper.selectActiveByRoleAndTenant(anyString(), anyString())).thenReturn(List.of());

        service.notifyDualConfirmationSubmitted(task(null), lifecycleCase("tenant-a"), 55L, OTHER_SUBMITTER);

        verify(notificationService, never()).publishToUser(anyLong(), any(), any(), any(), any(), any(), any());
        verify(notificationService, never()).publish(any(), any(), any(), any(), any(), any());
    }

    /**
     * RB-POSTLAUNCH D-3: 提出者本人は自分の提出を確認できない（確認者のroleでも canDecide=false）ため、確認者や担当者で
     * あっても「確認待ち」を送らない。他の確認者・担当者には従来どおり送る。
     */
    @Test
    void 提出者本人は確認者や担当者であっても確認待ちの宛先から除く() {
        when(sysUserMapper.selectActiveByRoleAndTenant("管理者", "tenant-a")).thenReturn(List.of(user(10L)));
        when(sysUserMapper.selectActiveByRoleAndTenant("HR", "tenant-a")).thenReturn(List.of(user(11L)));
        when(sysUserMapper.selectByIdAndTenant(20L, "tenant-a")).thenReturn(user(20L));

        // 管理者（確認者）本人の提出
        service.notifyDualConfirmationSubmitted(task(20L), lifecycleCase("tenant-a"), 55L, 10L);
        // 担当者本人の提出
        service.notifyDualConfirmationSubmitted(task(20L), lifecycleCase("tenant-a"), 56L, 20L);

        ArgumentCaptor<Long> first = ArgumentCaptor.forClass(Long.class);
        verify(notificationService, times(2)).publishToUser(first.capture(), eq("DUAL_CONFIRMATION_PENDING"),
                anyString(), anyString(), anyString(), eq("lifecycle-dual-submitted-55"), eq("lifecycle"));
        assertThat(first.getAllValues()).containsExactly(11L, 20L);
        ArgumentCaptor<Long> second = ArgumentCaptor.forClass(Long.class);
        verify(notificationService, times(2)).publishToUser(second.capture(), eq("DUAL_CONFIRMATION_PENDING"),
                anyString(), anyString(), anyString(), eq("lifecycle-dual-submitted-56"), eq("lifecycle"));
        assertThat(second.getAllValues()).containsExactly(10L, 11L);
    }

    @Test
    void 担当者申請者がいない通知は管理者とHRへ送り全体配信しない() {
        // #797: 宛先未指定のpublishは破棄されていたため、管理者・HRへ個別に送る。
        when(sysUserMapper.selectActiveByRoleAndTenant("管理者", "tenant-a"))
                .thenReturn(List.of(user(10L)));
        when(sysUserMapper.selectActiveByRoleAndTenant("HR", "tenant-a"))
                .thenReturn(List.of(user(11L)));
        LifecycleTask unassigned = task(null);
        unassigned.setDueDate(java.time.LocalDate.now().plusDays(1));
        LifecycleCase lcCase = lifecycleCase("tenant-a");

        service.notifyTaskDueSoon(unassigned, lcCase, 1L);
        service.notifyCaseBlocked(lcCase, List.of(unassigned));
        service.notifyCaseCompleted(lcCase);

        for (String type : List.of("TASK_DUE_SOON", "CASE_BLOCKED", "CASE_COMPLETED")) {
            // #1225: menu_key（lifecycle）を付ける。無いと非管理者から不可視になる。
            verify(notificationService).publishToUser(eq(10L), eq(type), anyString(),
                    anyString(), eq("/lifecycle/30"), anyString(), eq("lifecycle"));
            verify(notificationService).publishToUser(eq(11L), eq(type), anyString(),
                    anyString(), eq("/lifecycle/30"), anyString(), eq("lifecycle"));
        }
        verify(notificationService, never()).publish(anyString(), anyString(), anyString(),
                anyString(), anyString());
    }

    private static SysUser user(Long id) {
        SysUser user = new SysUser();
        user.setId(id);
        user.setStatus(1);
        return user;
    }

    private static LifecycleTask task(Long assigneeUserId) {
        LifecycleTask task = LifecycleTask.builder().caseId(30L).taskCode("DUAL").taskName("二者確認")
                .evidenceType("DUAL_CONFIRMATION").status("IN_PROGRESS").assigneeUserId(assigneeUserId).build();
        task.setId(7L);
        return task;
    }

    private static LifecycleCase lifecycleCase(String tenantId) {
        LifecycleCase lcCase = LifecycleCase.builder().tenantId(tenantId).caseNo("LC-W321B")
                .title("氏名入りの案件タイトル").status("ACTIVE").build();
        lcCase.setId(30L);
        return lcCase;
    }
}
