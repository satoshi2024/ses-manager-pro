package com.ses.service.impl;

import com.ses.entity.Asset;
import com.ses.entity.AssetAssignment;
import com.ses.entity.AssetLostIncident;
import com.ses.entity.SysUser;
import com.ses.mapper.AssetAssignmentMapper;
import com.ses.mapper.AssetMapper;
import com.ses.mapper.EngineerAccountLinkMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserOrganizationMapper;
import com.ses.service.NotificationService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** #319: 資産通知は内部IDでなく資産管理番号・氏名で出す。 */
@ExtendWith(MockitoExtension.class)
class AssetAlertNotificationTextTest {

    @Mock private AssetAssignmentMapper assetAssignmentMapper;
    @Mock private AssetMapper assetMapper;
    @Mock private EngineerAccountLinkMapper engineerAccountLinkMapper;
    @Mock private SysUserMapper sysUserMapper;
    @Mock private UserOrganizationMapper userOrganizationMapper;
    @Mock private NotificationService notificationService;
    @InjectMocks private AssetAlertServiceImpl service;

    @BeforeEach
    void bindTenant() {
        AccountingTenantContextHolder.setTenantId("default");
    }

    @AfterEach
    void clearTenant() {
        AccountingTenantContextHolder.clear();
    }

    private SysUser user(Long id, String name) {
        SysUser u = new SysUser();
        u.setId(id);
        u.setRealName(name);
        u.setRole("管理者");
        u.setStatus(1);
        u.setTenantId("default");
        return u;
    }

    @Test
    void 紛失通知は資産管理番号と報告者名で出て内部IDを出さない() {
        SysUser admin = user(9L, "管理者花子");
        SysUser reporter = user(3L, "報告者太郎");
        when(sysUserMapper.selectActiveByRoleAndTenant("管理者", "default")).thenReturn(List.of(admin));
        when(sysUserMapper.selectActiveByRoleAndTenant("HR", "default")).thenReturn(List.of());
        when(assetAssignmentMapper.selectList(any())).thenReturn(List.of());
        when(sysUserMapper.selectByIdAndTenant(3L, "default")).thenReturn(reporter);
        when(sysUserMapper.selectByIdAndTenant(eq(9L), eq("default"))).thenReturn(admin);

        Asset asset = Asset.builder().assetTag("AST-PC-0007").assetName("ThinkPad T14").build();
        asset.setId(5L);
        AssetLostIncident incident = new AssetLostIncident();
        incident.setId(7L);
        incident.setReportedBy(3L);

        service.notifyLostAssetIncident(asset, incident);

        ArgumentCaptor<String> title = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(notificationService, atLeastOnce()).publishToUser(any(), eq("ASSET_LOST_INCIDENT"),
                title.capture(), message.capture(), eq("/asset/list?assetId=5"), any(), any());
        assertThat(title.getValue()).contains("AST-PC-0007", "ThinkPad T14");
        assertThat(message.getValue()).contains("AST-PC-0007", "報告者: 報告者太郎")
                .doesNotContain("インシデントID", "報告者ID", "7、", ": 3");
    }

    @Test
    void 他tenantの報告者は氏名もIDも出さない() {
        SysUser admin = user(9L, "管理者花子");
        when(sysUserMapper.selectActiveByRoleAndTenant("管理者", "default")).thenReturn(List.of(admin));
        when(sysUserMapper.selectActiveByRoleAndTenant("HR", "default")).thenReturn(List.of());
        when(assetAssignmentMapper.selectList(any())).thenReturn(List.of());
        // 同一tenantに居ない報告者は解決できない
        when(sysUserMapper.selectByIdAndTenant(3L, "default")).thenReturn(null);
        when(sysUserMapper.selectByIdAndTenant(eq(9L), eq("default"))).thenReturn(admin);

        Asset asset = Asset.builder().assetTag("AST-PC-0008").assetName("MacBook").build();
        AssetLostIncident incident = new AssetLostIncident();
        incident.setId(8L);
        incident.setReportedBy(3L);

        service.notifyLostAssetIncident(asset, incident);

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(notificationService, atLeastOnce()).publishToUser(any(), eq("ASSET_LOST_INCIDENT"),
                any(), message.capture(), any(), any(), any());
        assertThat(message.getValue()).contains("報告者: 不明").doesNotContain("報告者ID");
    }

    @Test
    void 返却期限超過とリマインドも資産名と貸与先名で出す() {
        SysUser admin = user(9L, "管理者花子");
        SysUser assignee = user(5L, "貸与先次郎");
        AssetAssignment overdue = AssetAssignment.builder()
                .assetId(21L).assigneeType("USER").assigneeId(5L)
                .expectedReturnDate(LocalDate.now().minusDays(1)).status("ACTIVE").build();
        AssetAssignment reminder = AssetAssignment.builder()
                .assetId(21L).assigneeType("USER").assigneeId(5L)
                .expectedReturnDate(LocalDate.now().plusDays(3)).status("ACTIVE").build();
        overdue.setId(11L);
        reminder.setId(12L);
        Asset asset = Asset.builder().assetTag("AST-PC-0021").assetName("ThinkPad X1").build();

        when(assetAssignmentMapper.selectList(any()))
                .thenReturn(List.of(overdue), List.of(), List.of(reminder), List.of());
        when(assetMapper.selectById(21L)).thenReturn(asset);
        when(sysUserMapper.selectActiveByRoleAndTenant("管理者", "default")).thenReturn(List.of(admin));
        when(sysUserMapper.selectActiveByRoleAndTenant("HR", "default")).thenReturn(List.of());
        when(userOrganizationMapper.selectList(any())).thenReturn(List.of());
        when(sysUserMapper.selectByIdAndTenant(5L, "default")).thenReturn(assignee);
        when(sysUserMapper.selectByIdAndTenant(eq(9L), eq("default"))).thenReturn(admin);

        service.checkOverdueAssignments();

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(notificationService, atLeastOnce()).publishToUser(any(), eq("ASSET_OVERDUE"),
                any(), message.capture(), any(), any(), any());
        assertThat(message.getValue()).contains("AST-PC-0021", "貸与先: 貸与先次郎")
                .doesNotContain("USER#5", "ID#");

        ArgumentCaptor<String> reminderMessage = ArgumentCaptor.forClass(String.class);
        verify(notificationService, atLeastOnce()).publishToUser(any(), eq("ASSET_RETURN_REMINDER"),
                any(), reminderMessage.capture(), any(), any(), any());
        assertThat(reminderMessage.getValue()).contains("AST-PC-0021", "ThinkPad X1")
                .doesNotContain("貸与資産ID", "ID#21");
    }
}
