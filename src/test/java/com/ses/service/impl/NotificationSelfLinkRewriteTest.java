package com.ses.service.impl;

import com.ses.common.constant.NotificationLinks;
import com.ses.dto.notification.NotificationDto;
import com.ses.entity.Notification;
import com.ses.entity.SysUser;
import com.ses.mapper.NotificationMapper;
import com.ses.mapper.NotificationReadMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserOrganizationMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.notification.WebhookNotifier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #1220 / #1225: 本人宛通知のリンクは本人が開ける画面へ寄せる。
 * 既存行（download API直リンク・要員が開けない管理画面リンク）も表示時に読み替える。
 */
class NotificationSelfLinkRewriteTest {

    private static final long USER_ID = 5L;

    private final NotificationMapper notificationMapper = mock(NotificationMapper.class);
    private final SysUserMapper sysUserMapper = mock(SysUserMapper.class);
    private NotificationServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new NotificationServiceImpl(notificationMapper, mock(NotificationReadMapper.class),
                mock(WebhookNotifier.class), new StaticMessageSource(), mock(UserOrganizationMapper.class),
                sysUserMapper, Clock.systemDefaultZone());
        AccountingTenantContextHolder.setTenantId("default");
    }

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
        SecurityContextHolder.clearContext();
    }

    private void loginAs(String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "user", "n/a", AuthorityUtils.createAuthorityList("ROLE_" + role)));
    }

    private List<String> linksOf(NotificationDto... rows) {
        when(notificationMapper.selectPageForUserByTenant(any(), eq(USER_ID), any(), any(), anyInt(), anyInt()))
                .thenReturn(List.of(rows));
        return service.getRecentNotifications(USER_ID).stream().map(NotificationDto::getLinkUrl).toList();
    }

    private static NotificationDto row(String type, String message, String linkUrl) {
        return NotificationDto.builder().type(type).title("t").message(message).linkUrl(linkUrl).build();
    }

    @Test
    void 管理レポートの旧直リンクは受取画面へ読み替える() {
        loginAs("管理者");
        assertThat(linksOf(row("MANAGEMENT_REPORT", "m",
                "/api/management-reports/deliveries/3/download")))
                .containsExactly("/management-reports?delivery=3");
        // 新規発行分も画面リンク（再認証の窓）で、download APIへ直接送らない。
        assertThat(NotificationLinks.managementReport(3L)).isEqualTo("/management-reports?delivery=3");
    }

    @Test
    void 要員宛の承認結果は申請種別の本人画面へ読み替える() {
        loginAs("要員");
        assertThat(linksOf(
                row("APPROVAL_APPROVED",
                        "[\"notification.msg.APPROVAL_APPROVED.withType\", \"AR-42\", \"1\", \"leave.request\"]",
                        "/approval/requests/42"),
                row("APPROVAL_STEP_APPROVED",
                        "[\"notification.msg.APPROVAL_STEP_APPROVED.withType\", \"AR-43\", \"1\", \"expense.request\"]",
                        "/approval/requests/43"),
                row("APPROVAL_CONFLICT",
                        "[\"notification.msg.APPROVAL_CONFLICT.withType\", \"AR-44\", \"1\", \"profile.change\"]",
                        "/approval/requests/44"),
                row("APPROVAL_APPROVED", "旧文言", "/approval/requests/45"),
                // 発行側で本人画面へ寄せた新規行はそのまま（対象行の指定を落とさない）。
                row("APPROVAL_APPROVED",
                        "[\"notification.msg.APPROVAL_APPROVED.withType\", \"AR-46\", \"1\", \"leave.request\"]",
                        "/my/leave?openId=7")))
                .containsExactly("/my/leave", "/my/expenses", "/my/profile", "/my/dashboard",
                        "/my/leave?openId=7");
    }

    @Test
    void 要員宛の時間外資格ライフサイクルファイル再検査は本人画面へ読み替える() {
        loginAs("要員");
        assertThat(linksOf(
                row("OVERTIME_COMPLIANCE", "m", "/work-record/attendance?month=2026-11&engineerId=9"),
                row("CERTIFICATION_REINSTATEMENT", "m",
                        "/certification-learning-skill-gap?engineerId=9&certificationId=3"),
                row("CERTIFICATION_EXPIRY", "m",
                        "/certification-learning-skill-gap?engineerId=9&certificationId=3"),
                row("CASE_COMPLETED", "m", "/lifecycle/30"),
                row("TASK_OVERDUE", "m", "/lifecycle/30"),
                row("DUAL_CONFIRMATION_REJECTED", "m", "/lifecycle/30"),
                row("FILE_RESCAN", "m", "/engineer/list"),
                // タスク割当は /todo（要員にも開放済み）のまま。
                row("TASK_ASSIGNED", "m", "/todo?taskId=8")))
                .containsExactly("/my/timesheet?month=2026-11",
                        "/my/certification-learning-skill-gap",
                        "/my/certification-learning-skill-gap",
                        "/my/lifecycle", "/my/lifecycle", "/my/lifecycle",
                        "/my/profile", "/todo?taskId=8");
    }

    @Test
    void 要員宛の健康面談1on1の既存行は本人画面へ読み替える() {
        loginAs("要員");
        assertThat(linksOf(
                row("HEALTH_NOTICE", "m", "/health"),
                row("HEALTH_NOTICE", "m", "/profile/health"),
                row("INTERVIEW_CONFIRMED", "m", "/interview/list"),
                row("INTERVIEW_REMINDER", "m", "/interview/list"),
                row("INTERVIEW_CANCELLED", "m", "/my/interviews"),
                row("ONE_ON_ONE_REQUESTED", "m", "/one-on-ones"),
                row("ONE_ON_ONE_SCHEDULED", "m", "/my/one-on-ones")))
                .containsExactly("/profile/health", "/profile/health",
                        "/my/interviews", "/my/interviews", "/my/interviews",
                        "/my/one-on-ones", "/my/one-on-ones");
    }

    @Test
    void 要員以外は管理画面リンクのまま() {
        loginAs("HR");
        assertThat(linksOf(
                row("OVERTIME_COMPLIANCE", "m", "/work-record/attendance?month=2026-11&engineerId=9"),
                row("CERTIFICATION_EXPIRY", "m", "/certification-learning-skill-gap?engineerId=9"),
                row("CASE_COMPLETED", "m", "/lifecycle/30"),
                row("HEALTH_NOTICE", "m", "/health"),
                row("INTERVIEW_REMINDER", "m", "/interview/list"),
                row("ONE_ON_ONE_SCHEDULED", "m", "/one-on-ones")))
                .containsExactly("/work-record/attendance?month=2026-11&engineerId=9",
                        "/certification-learning-skill-gap?engineerId=9", "/lifecycle/30",
                        "/health", "/interview/list", "/one-on-ones");
    }

    @Test
    void タスク通知はtodoメニューで発行される() {
        SysUser recipient = new SysUser();
        recipient.setId(USER_ID);
        when(sysUserMapper.selectByIdAndTenant(USER_ID, "default")).thenReturn(recipient);

        service.publishToUser(USER_ID, "TASK_ASSIGNED", "t", "m", "/todo?taskId=8", "task-8");
        service.publishToUser(USER_ID, "TASK_DUE_CHANGED", "t", "m", "/todo?taskId=8", "task-8-due");

        ArgumentCaptor<Notification> captor = ArgumentCaptor.forClass(Notification.class);
        verify(notificationMapper, org.mockito.Mockito.times(2)).insert(captor.capture());
        assertThat(captor.getAllValues()).extracting(Notification::getMenuKey)
                .containsExactly("todo", "todo");
    }

    @Test
    void 管理レポート画面はdelivery指定で再認証窓を出してから落とす() throws Exception {
        String js = Files.readString(Path.of(
                "src/main/resources/static/js/modules/management-reports.js"), StandardCharsets.UTF_8);
        String html = Files.readString(Path.of(
                "src/main/resources/templates/management-reports/index.html"), StandardCharsets.UTF_8);
        assertThat(js).contains("get('delivery')")
                .contains("/reauthenticate")
                .contains("report-reauth-modal")
                // 宛先は氏名で出す（内部IDだけにしない）。
                .contains("r.recipientName")
                .contains("d.recipientName");
        assertThat(html).contains("id=\"report-reauth-modal\"")
                .contains("id=\"report-reauth-password\"");
    }
}
