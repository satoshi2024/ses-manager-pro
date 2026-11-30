package com.ses.service.notification;

import com.ses.common.security.OutboundUrlException;
import com.ses.common.security.OutboundUrlGuard;
import com.ses.entity.Notification;
import com.ses.service.SystemConfigService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * WebhookNotifierの単体テスト。
 * URL未設定時のスキップ、対象外種別のスキップ、送信失敗時に例外が上位へ伝播しないこと、
 * および非同期実行であること（@Asyncアノテーション付与）を確認する。
 */
@ExtendWith(MockitoExtension.class)
class WebhookNotifierTest {

    @Mock
    private SystemConfigService systemConfigService;

    @Mock
    private RestTemplate restTemplate;

    @Mock
    private OutboundUrlGuard outboundUrlGuard;

    private WebhookNotifier webhookNotifier() {
        return new WebhookNotifier(systemConfigService, restTemplate, outboundUrlGuard);
    }

    @Test
    void notify_URL未設定時はスキップされる() {
        when(systemConfigService.getString("notification.webhook-url", null)).thenReturn(null);

        Notification notification = notification("CONTRACT_END");
        assertDoesNotThrow(() -> webhookNotifier().notify(notification));

        verify(restTemplate, never()).exchange(anyString(), eq(HttpMethod.POST), any(HttpEntity.class), eq(String.class));
    }

    @Test
    void notify_対象種別に含まれない場合はスキップされる() {
        when(systemConfigService.getString("notification.webhook-url", null)).thenReturn("https://hooks.example.com/webhook");
        when(systemConfigService.getString("notification.webhook-types", "")).thenReturn("CONTRACT_END,PROJECT_URGENT");

        Notification notification = notification("MAIL_FAILED");
        assertDoesNotThrow(() -> webhookNotifier().notify(notification));

        verify(restTemplate, never()).exchange(anyString(), eq(HttpMethod.POST), any(HttpEntity.class), eq(String.class));
    }

    @Test
    void notify_対象種別なら送信される() {
        when(systemConfigService.getString("notification.webhook-url", null)).thenReturn("https://hooks.example.com/webhook");
        when(systemConfigService.getString("notification.webhook-types", "")).thenReturn("CONTRACT_END,PROJECT_URGENT");
        when(restTemplate.exchange(anyString(), eq(HttpMethod.POST), any(HttpEntity.class), eq(String.class)))
                .thenReturn(ResponseEntity.ok("ok"));

        Notification notification = notification("CONTRACT_END");
        webhookNotifier().notify(notification);

        verify(restTemplate, times(1)).exchange(eq("https://hooks.example.com/webhook"), eq(HttpMethod.POST),
                any(HttpEntity.class), eq(String.class));
    }

    /** ENT-FE-C2b（P3-8）: 機能の開放の通知は、種別を設定しても本文（管理者が書いた理由・取込元のコード）を外部へ送らない。 */
    @Test
    void notify_機能の開放の通知は題と案内だけを送り理由と取込元のコードを送らない() {
        when(systemConfigService.getString("notification.webhook-url", null)).thenReturn("https://hooks.example.com/webhook");
        when(systemConfigService.getString("notification.webhook-types", "")).thenReturn("FEATURE_ENABLEMENT");
        when(restTemplate.exchange(anyString(), eq(HttpMethod.POST), any(HttpEntity.class), eq(String.class)))
                .thenReturn(ResponseEntity.ok("ok"));
        Notification notification = notification("FEATURE_ENABLEMENT");
        notification.setTitle("「取り込みを許す元のシステム」を変えました");
        notification.setMessage("変更後: crm-legacy (1)、理由: 取引先の切替えのため");
        notification.setLinkUrl("/feature-enablement");

        assertTrue(webhookNotifier().notifyNow(notification));

        ArgumentCaptor<HttpEntity<java.util.Map<String, String>>> sent = ArgumentCaptor.forClass(HttpEntity.class);
        verify(restTemplate).exchange(anyString(), eq(HttpMethod.POST), sent.capture(), eq(String.class));
        String text = sent.getValue().getBody().get("text");
        assertTrue(text.contains("「取り込みを許す元のシステム」を変えました") && text.contains("/feature-enablement"), text);
        assertFalse(text.contains("crm-legacy") || text.contains("取引先の切替え"), text);
    }

    @Test
    void notify_送信失敗時は例外が上位へ伝播しない() {
        when(systemConfigService.getString("notification.webhook-url", null)).thenReturn("https://hooks.example.com/webhook");
        when(systemConfigService.getString("notification.webhook-types", "")).thenReturn("CONTRACT_END");
        when(restTemplate.exchange(anyString(), eq(HttpMethod.POST), any(HttpEntity.class), eq(String.class)))
                .thenThrow(new ResourceAccessException("timeout"));

        Notification notification = notification("CONTRACT_END");
        assertDoesNotThrow(() -> webhookNotifier().notify(notification));
    }

    @Test
    void notifyNow_宛先URL検証失敗時は送信せずfalseを返す() {
        when(systemConfigService.getString("notification.webhook-url", null))
                .thenReturn("https://internal.example/webhook");
        when(systemConfigService.getString("notification.webhook-types", "")).thenReturn("CONTRACT_END");
        doThrow(new OutboundUrlException("内部宛先")).when(outboundUrlGuard).validatePublicHttpsUrl(anyString());

        Notification notification = notification("CONTRACT_END");
        boolean delivered = webhookNotifier().notifyNow(notification);

        assertFalse(delivered, "検証失敗時は配信失敗(false)を返す");
        verify(restTemplate, never()).exchange(anyString(), eq(HttpMethod.POST), any(HttpEntity.class), eq(String.class));
    }

    @Test
    void notifyNow_検証を通れば送信しtrueを返す() {
        when(systemConfigService.getString("notification.webhook-url", null))
                .thenReturn("https://hooks.example.com/webhook");
        when(systemConfigService.getString("notification.webhook-types", "")).thenReturn("CONTRACT_END");
        when(restTemplate.exchange(anyString(), eq(HttpMethod.POST), any(HttpEntity.class), eq(String.class)))
                .thenReturn(ResponseEntity.ok("ok"));

        Notification notification = notification("CONTRACT_END");
        boolean delivered = webhookNotifier().notifyNow(notification);

        assertTrue(delivered);
        verify(outboundUrlGuard, times(1)).validatePublicHttpsUrl("https://hooks.example.com/webhook");
        verify(restTemplate, times(1)).exchange(eq("https://hooks.example.com/webhook"), eq(HttpMethod.POST),
                any(HttpEntity.class), eq(String.class));
    }

    @Test
    void notifyNow_同じdedupeKeyには同じ外部冪等キーを付与する() {
        when(systemConfigService.getString("notification.webhook-url", null))
                .thenReturn("https://hooks.example.com/webhook");
        when(systemConfigService.getString("notification.webhook-types", "")).thenReturn("CONTRACT_END");
        when(restTemplate.exchange(anyString(), eq(HttpMethod.POST), any(HttpEntity.class), eq(String.class)))
                .thenReturn(ResponseEntity.ok("ok"));

        Notification notification = notification("CONTRACT_END");
        WebhookNotifier notifier = webhookNotifier();
        assertTrue(notifier.notifyNow(notification));
        assertTrue(notifier.notifyNow(notification));

        ArgumentCaptor<HttpEntity> requests = ArgumentCaptor.forClass(HttpEntity.class);
        verify(restTemplate, times(2)).exchange(eq("https://hooks.example.com/webhook"), eq(HttpMethod.POST),
                requests.capture(), eq(String.class));
        String first = requests.getAllValues().get(0).getHeaders().getFirst("Idempotency-Key");
        String second = requests.getAllValues().get(1).getHeaders().getFirst("Idempotency-Key");
        assertNotNull(first);
        assertEquals(first, second);
        assertFalse(first.contains(notification.getDedupeKey()));
    }

    @Test
    void notify_非同期メソッドとして定義されている() throws NoSuchMethodException {
        Method method = WebhookNotifier.class.getMethod("notify", Notification.class);
        assertTrue(method.isAnnotationPresent(org.springframework.scheduling.annotation.Async.class),
                "notify()には@Asyncが付与されている必要がある");
        assertTrue(Modifier.isPublic(method.getModifiers()));
    }

    private Notification notification(String type) {
        Notification notification = new Notification();
        notification.setTenantId("default");
        notification.setType(type);
        notification.setTitle("タイトル");
        notification.setMessage("本文");
        notification.setLinkUrl("/contracts/1");
        notification.setDedupeKey("webhook-test:" + type);
        return notification;
    }
}
