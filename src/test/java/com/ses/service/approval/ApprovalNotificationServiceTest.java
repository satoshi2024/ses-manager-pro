package com.ses.service.approval;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.entity.SysUser;
import com.ses.mapper.SysUserMapper;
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

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** #319/#1230: 承認ルート設定不足通知はkey形式で保存し表示時に業務表示名へ解決、設定画面へリンクする。 */
@ExtendWith(MockitoExtension.class)
class ApprovalNotificationServiceTest {

    @Mock private SysUserMapper sysUserMapper;
    @Mock private NotificationService notificationService;
    @InjectMocks private ApprovalNotificationService service;

    @BeforeEach
    void bindTenant() {
        AccountingTenantContextHolder.setTenantId("default");
    }

    @AfterEach
    void clearTenant() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void 設定不足通知は申請種別の表示名と承認ルート画面リンクで出る() {
        SysUser admin = new SysUser();
        admin.setId(9L);
        when(sysUserMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(admin));
        service.notifyConfigGap(new ApprovalRequestCommand(
                "order.cancel", "SALES_ORDER", 1L, null, 2L, 3L, null, null, null, "key"));

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> link = ArgumentCaptor.forClass(String.class);
        verify(notificationService).publishToUser(eq(9L), eq("APPROVAL_CONFIG_GAP"),
                eq("[\"notification.title.APPROVAL_CONFIG_GAP\"]"), message.capture(), link.capture(), any(), eq("approval"));
        // 保存値はkey形式（申請種別コード）。表示時に閲覧者の言語の表示名へ解決される（#1230）。
        assertThat(message.getValue()).isEqualTo("[\"notification.msg.APPROVAL_CONFIG_GAP\",\"order.cancel\"]");
        assertThat(link.getValue()).isEqualTo("/approval/routes");
    }

    private static final List<String> KNOWN_TYPES = List.of("quotation.submit", "quotation.accept", "quotation.status",
            "order.cancel", "order.conditionDiff", "contract.activate", "contract.revisePrice",
            "contract.status", "invoice.send", "invoice.void", "invoice.status",
            "closing.confirm", "closing.reopen", "acceptance.cancel", "bp_payment.confirm",
            "bp_bank_account.change", "expense.request", "leave.request", "leave.cancel",
            "attendance.reopen", "staffing.overallocation", "profile.change", "skill.change",
            "career.change", "LIFECYCLE_EXCEPTION", "lifecycle.exception", "lifecycle.waive");

    @Test
    void 既知の申請種別はすべて表示名に解決される() {
        for (String type : KNOWN_TYPES) {
            assertThat(ApprovalNotificationService.requestTypeLabel(type))
                    .as(type).doesNotContain(type).isNotBlank();
        }
        // #531/#537: 画面・通知の表示名key（approval.requestType.*）も全種別が4言語にあり、日本語はこの表示名と一致する
        for (String bundle : List.of("messages", "messages_en", "messages_zh_CN", "messages_ko")) {
            java.util.Properties properties = new java.util.Properties();
            try (var reader = new java.io.InputStreamReader(
                    getClass().getResourceAsStream("/" + bundle + ".properties"), java.nio.charset.StandardCharsets.UTF_8)) {
                properties.load(reader);
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            for (String type : KNOWN_TYPES) {
                String label = properties.getProperty("approval.requestType." + type);
                assertThat(label).as(bundle + ": " + type).isNotBlank();
                if ("messages".equals(bundle)) {
                    assertThat(label).as(type).isEqualTo(ApprovalNotificationService.requestTypeLabel(type));
                }
            }
        }
        // 未知種別は設定作業のためコードを落とさない
        assertThat(ApprovalNotificationService.requestTypeLabel("future.type")).contains("future.type");
        assertThat(ApprovalNotificationService.requestTypeLabel(null)).isEqualTo("申請種別不明");
    }
}
