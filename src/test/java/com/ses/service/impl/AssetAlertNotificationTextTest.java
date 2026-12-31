package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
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
import com.ses.service.notification.NotificationMessageText;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.MessageSource;
import org.springframework.context.support.ResourceBundleMessageSource;

import java.time.LocalDate;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** #319: 資産通知は内部IDでなく資産管理番号・氏名で出す。#1230: 保存はkey形式で、表示時に解決する。 */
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
        // 条件付きupdateのLambdaUpdateWrapperは列名解決にTableInfoが要る。
        // Spring contextが先に起動した実行順に依存しないよう、ここで初期化する。
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                AssetAssignment.class);
        AccountingTenantContextHolder.setTenantId("default");
    }

    @AfterEach
    void clearTenant() {
        AccountingTenantContextHolder.clear();
    }

    private static final MessageSource MESSAGES = messageSource();

    private static MessageSource messageSource() {
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasename("messages");
        source.setDefaultEncoding("UTF-8");
        source.setFallbackToSystemLocale(false);
        source.setUseCodeAsDefaultMessage(true);
        return source;
    }

    /** 保存値（key形式）を日本語画面の表示文言へ解決する。解決できなければ保存値のまま返り、断言で落ちる。 */
    private static String displayed(String stored) {
        return NotificationMessageText.resolve(stored, MESSAGES, Locale.JAPANESE, stored);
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
        // 保存はkey形式（生成時の言語で解決しない）で、引数にも内部IDを入れない
        assertThat(title.getValue()).isEqualTo(NotificationMessageText.keyForm(
                "notification.msg.ASSET_LOST_INCIDENT.title", "AST-PC-0007（ThinkPad T14）"));
        assertThat(message.getValue()).isEqualTo(NotificationMessageText.keyForm(
                "notification.msg.ASSET_LOST_INCIDENT", "AST-PC-0007（ThinkPad T14）", "報告者太郎"));
        assertThat(displayed(title.getValue())).contains("AST-PC-0007", "ThinkPad T14");
        assertThat(displayed(message.getValue())).contains("AST-PC-0007", "報告者: 報告者太郎")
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
        assertThat(message.getValue()).isEqualTo(NotificationMessageText.keyForm(
                "notification.msg.ASSET_LOST_INCIDENT", "AST-PC-0008（MacBook）", "不明"));
        assertThat(displayed(message.getValue())).contains("報告者: 不明")
                .doesNotContain("報告者ID", ": 3");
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
        // #1697: 期限超過への遷移は、まだACTIVEで期限を過ぎた行に限った条件付きupdateで
        // 1件書けた時だけ通知する。全列の書き戻し（updateById）は使わない。
        when(assetAssignmentMapper.update(isNull(), any())).thenReturn(1);

        assertThat(service.checkOverdueAssignments()).isEqualTo(1);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<LambdaUpdateWrapper<AssetAssignment>> transition =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(assetAssignmentMapper).update(isNull(), transition.capture());
        assertThat(transition.getValue().getSqlSet())
                .contains("status=", "updated_at=", "version = COALESCE(version, 0) + 1")
                .doesNotContain("expected_return_date=", "assignee_id=");
        assertThat(transition.getValue().getSqlSegment())
                .contains("id =", "status =", "expected_return_date IS NOT NULL",
                        "expected_return_date <");
        assertThat(transition.getValue().getParamNameValuePairs().values())
                .contains(11L, "ACTIVE", "OVERDUE", LocalDate.now());
        verify(assetAssignmentMapper, never()).updateById(any(AssetAssignment.class));

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(notificationService, atLeastOnce()).publishToUser(any(), eq("ASSET_OVERDUE"),
                any(), message.capture(), any(), any(), any());
        assertThat(message.getValue()).isEqualTo(NotificationMessageText.keyForm(
                "notification.msg.ASSET_OVERDUE", "AST-PC-0021（ThinkPad X1）", "貸与先次郎",
                overdue.getExpectedReturnDate()));
        assertThat(displayed(message.getValue())).contains("AST-PC-0021", "貸与先: 貸与先次郎")
                .doesNotContain("USER#5", "ID#");

        ArgumentCaptor<String> reminderMessage = ArgumentCaptor.forClass(String.class);
        verify(notificationService, atLeastOnce()).publishToUser(any(), eq("ASSET_RETURN_REMINDER"),
                any(), reminderMessage.capture(), any(), any(), any());
        assertThat(reminderMessage.getValue()).isEqualTo(NotificationMessageText.keyForm(
                "notification.msg.ASSET_RETURN_REMINDER", "AST-PC-0021（ThinkPad X1）",
                reminder.getExpectedReturnDate()));
        assertThat(displayed(reminderMessage.getValue())).contains("AST-PC-0021", "ThinkPad X1")
                .doesNotContain("貸与資産ID", "ID#21");
    }
}
