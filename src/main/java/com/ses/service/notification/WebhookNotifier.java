package com.ses.service.notification;

import com.ses.common.audit.ExecutionActorContext;
import com.ses.common.security.OutboundUrlException;
import com.ses.common.security.OutboundUrlGuard;
import com.ses.entity.Notification;
import com.ses.featureenablement.service.FeatureEnablementNotifier;
import com.ses.service.SystemConfigService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestTemplate;
import org.apache.commons.codec.digest.DigestUtils;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 生成済み通知をSlack互換Incoming Webhookへ転送するコンポーネント。
 * <p>
 * 既存の通知生成ロジック（{@code NotificationServiceImpl}等）には一切影響を与えず、
 * 「保存済み通知をどこかへ追加で転送するか」のみを担当する。
 * <ul>
 *   <li>{@code notification.webhook-url}が未設定の場合は送信をスキップする</li>
 *   <li>{@code notification.webhook-types}（カンマ区切り）に含まれる種別のみ転送する</li>
 *   <li>送信は非同期（{@code @Async}）で行い、失敗時は例外を上位へ伝播させずログ出力のみとする</li>
 *   <li>機能の開放の通知（{@code FEATURE_ENABLEMENT}）の本文は外部へ送らない: 本文に管理者が書いた理由（自由記述）と取込元のコードを
 *       含むため、種別を設定しても題と案内だけを送る（本文は社内の通知だけに出す。ENT-FE-C2b の P3-8）</li>
 * </ul>
 */
@Slf4j
@Component
public class WebhookNotifier {

    private static final String KEY_WEBHOOK_URL = "notification.webhook-url";
    private static final String KEY_WEBHOOK_TYPES = "notification.webhook-types";
    /** 本文を外部へ送らない種別（題は固定の文と機能・設定の名前だけで、理由・設定の値を含まない）。 */
    private static final Set<String> TITLE_ONLY_TYPES = Set.of(FeatureEnablementNotifier.NOTIFICATION_TYPE);
    private static final String TITLE_ONLY_TEXT = "内容は、システムの通知と「機能の開放」の画面で確かめてください。";

    /** key形式の文言が無い時に外部へ送る案内（生JSONと引数を出さない）。 */
    private static final String UNKNOWN_MESSAGE_TEXT = "内容は、システムの通知で確かめてください。";

    private final SystemConfigService systemConfigService;
    private final RestTemplate restTemplate;
    private final OutboundUrlGuard outboundUrlGuard;
    private final org.springframework.context.MessageSource messageSource;

    public WebhookNotifier(SystemConfigService systemConfigService,
                           @Qualifier("webhookRestTemplate") RestTemplate restTemplate,
                           OutboundUrlGuard outboundUrlGuard,
                           org.springframework.context.MessageSource messageSource) {
        this.systemConfigService = systemConfigService;
        this.restTemplate = restTemplate;
        this.outboundUrlGuard = outboundUrlGuard;
        this.messageSource = messageSource;
    }

    /**
     * 通知をWebhookへ非同期送信する。対象種別が有効化されていない場合、
     * またはWebhook URLが未設定の場合は何もしない。
     */
    @Async
    public void notify(Notification notification) {
        if (notification == null || !StringUtils.hasText(notification.getTenantId())) {
            log.warn("tenantがないWebhook通知を破棄しました");
            return;
        }
        String tenantId = notification.getTenantId().trim();
        AccountingTenantContextHolder.runWithTenant(tenantId, () ->
                ExecutionActorContext.runAsSystem("notification-webhook-callback", "BACKGROUND_CALLBACK",
                        () -> notifyNowInternal(notification)));
    }

    /** outbox workerから同期実行し、成功/再送要否を返す。 */
    public boolean notifyNow(Notification notification) {
        return ExecutionActorContext.runAsSystem("notification-webhook-dispatch", "BACKGROUND_CALLBACK",
                () -> notifyNowInternal(notification));
    }

    private boolean notifyNowInternal(Notification notification) {
        String url = systemConfigService.getString(KEY_WEBHOOK_URL, null);
        if (!StringUtils.hasText(url)) {
            // Webhook未設定時は配信対象外として成功扱いにする。
            return true;
        }
        if (notification == null || !isTargetType(notification.getType())) {
            return true;
        }
        try {
            // SSRF対策: 送信直前に宛先URLを再検証する（DNSリバインディング対策）。
            // 検証失敗時は「配信失敗」として false を返し、成功扱いにはしない。
            outboundUrlGuard.validatePublicHttpsUrl(url);
        } catch (OutboundUrlException e) {
            // 宛先や認証情報などの機微情報を出力しないよう、理由メッセージのみ記録する。
            log.warn("Webhook宛先URLの検証に失敗したため送信を中止しました: type={} reason={}",
                    notification.getType(), e.getMessage());
            return false;
        }
        try {
            Map<String, String> payload = new HashMap<>();
            payload.put("text", buildText(notification));
            HttpHeaders headers = new HttpHeaders();
            String dedupeKey = notification.getDedupeKey();
            if (StringUtils.hasText(dedupeKey)) {
                // 外部送信側が再送を冪等化できるよう、業務キーそのものではなく固定hashを渡す。
                headers.set("Idempotency-Key", "notification-" + DigestUtils.sha256Hex(dedupeKey));
            }
            restTemplate.exchange(url, HttpMethod.POST, new HttpEntity<>(payload, headers), String.class);
            return true;
        } catch (Exception e) {
            // outbox workerが再送するため、ここでは例外を外へ投げず失敗だけ返す。
            // タイトル・例外本文は Webhook URL（トークン付き）を含みうるため出さない（REV-B2-P1-004）。
            log.warn("Webhook通知の送信に失敗しました: type={} errorType={}",
                    notification.getType(), e.getClass().getName());
            return false;
        }
    }

    private boolean isTargetType(String type) {
        if (!StringUtils.hasText(type)) {
            return false;
        }
        String typesConfig = systemConfigService.getString(KEY_WEBHOOK_TYPES, "");
        if (!StringUtils.hasText(typesConfig)) {
            return false;
        }
        Set<String> targetTypes = Arrays.stream(typesConfig.split(","))
                .map(String::trim)
                .filter(StringUtils::hasText)
                .collect(Collectors.toSet());
        return targetTypes.contains(type);
    }

    private String buildText(Notification notification) {
        StringBuilder sb = new StringBuilder();
        sb.append("[").append(notification.getType()).append("] ");
        sb.append(notification.getTitle());
        if (TITLE_ONLY_TYPES.contains(notification.getType())) {
            sb.append("\n").append(TITLE_ONLY_TEXT);
        } else if (StringUtils.hasText(notification.getMessage())) {
            // key形式は画面と同じ規則で既定言語（日本語。tenant既定言語の仕組みは無い）へ解決する。
            // 通常の文章はそのまま、文言の無いkey形式は生JSONを送らず案内だけにする。
            sb.append("\n").append(NotificationMessageText.resolve(notification.getMessage(),
                    messageSource, java.util.Locale.JAPANESE, UNKNOWN_MESSAGE_TEXT));
        }
        if (StringUtils.hasText(notification.getLinkUrl())) {
            sb.append("\n").append(notification.getLinkUrl());
        }
        return sb.toString();
    }
}
