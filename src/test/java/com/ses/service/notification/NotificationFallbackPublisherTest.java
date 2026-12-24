package com.ses.service.notification;

import com.ses.entity.SysUser;
import com.ses.mapper.SysUserMapper;
import com.ses.service.NotificationService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** #1219: 担当者不在の業務通知が管理者へ届くこと（宛先なしで破棄しない）。 */
class NotificationFallbackPublisherTest {

    private SysUserMapper sysUserMapper;
    private NotificationService notificationService;
    private NotificationFallbackPublisher publisher;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        sysUserMapper = mock(SysUserMapper.class);
        notificationService = mock(NotificationService.class);
        publisher = new NotificationFallbackPublisher(sysUserMapper, notificationService);
    }

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
    }

    private SysUser user(Long id, int status) {
        SysUser user = new SysUser();
        user.setId(id);
        user.setStatus(status);
        return user;
    }

    @Test
    void 有効な担当者には本人へだけ届ける() {
        when(sysUserMapper.selectByIdAndTenant(7L, "default")).thenReturn(user(7L, 1));

        int sent = publisher.publishToUserOrAdmins(7L, "CONTRACT_END", "稼動終了間近", "msg",
                "/contract/detail/100", "CONTRACT_END:100:2027-03-31", "contract");

        assertEquals(1, sent);
        verify(notificationService).publishToUser(eq(7L), eq("CONTRACT_END"), any(), any(), any(), any());
        verify(sysUserMapper, never()).selectActiveByRoleAndTenant(any(), any());
    }

    @Test
    void 担当者が未設定なら管理者全員へ届ける() {
        when(sysUserMapper.selectActiveByRoleAndTenant("管理者", "default"))
                .thenReturn(List.of(user(1L, 1), user(2L, 1)));

        int sent = publisher.publishToUserOrAdmins(null, "CONTRACT_END", "稼動終了間近", "msg",
                "/contract/detail/100", "CONTRACT_END:100:2027-03-31", "contract");

        assertEquals(2, sent);
        verify(notificationService).publishToUser(eq(1L), eq("CONTRACT_END"), any(), any(), any(), any());
        verify(notificationService).publishToUser(eq(2L), eq("CONTRACT_END"), any(), any(), any(), any());
        verify(notificationService, never()).publishToUser(isNull(), any(), any(), any(), any(), any());
    }

    @Test
    void 担当者が無効化されていれば管理者へ届ける() {
        when(sysUserMapper.selectByIdAndTenant(7L, "default")).thenReturn(user(7L, 0));
        when(sysUserMapper.selectActiveByRoleAndTenant("管理者", "default"))
                .thenReturn(List.of(user(1L, 1)));

        int sent = publisher.publishToUserOrAdmins(7L, "BENCH_LONG", "待機期間警告", "msg",
                "/engineer/detail?id=50", "BENCH_LONG:50:2027-6", "engineer");

        assertEquals(1, sent);
        verify(notificationService).publishToUser(eq(1L), eq("BENCH_LONG"), any(), any(), any(), any());
        verify(notificationService, never()).publishToUser(eq(7L), any(), any(), any(), any(), any());
    }

    @Test
    void 管理者も居なければSYSTEM通知として残す() {
        when(sysUserMapper.selectActiveByRoleAndTenant("管理者", "default")).thenReturn(List.of());

        int sent = publisher.publishToUserOrAdmins(null, "BENCH_LONG", "待機期間警告", "msg",
                "/engineer/detail?id=50", "BENCH_LONG:50:2027-6", "engineer");

        assertEquals(1, sent);
        verify(notificationService).publish(eq("SYSTEM"), eq("待機期間警告"), eq("msg"),
                eq("/engineer/detail?id=50"), eq("BENCH_LONG:50:2027-6"), eq("engineer"));
    }
}
