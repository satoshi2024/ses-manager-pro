package com.ses.featureenablement.service;

import com.ses.config.feature.Feature;
import com.ses.featureenablement.nf05.IntegrationHubBootDecisionRecorder;
import com.ses.featureenablement.state.FeatureEnablementTenant;
import com.ses.service.NotificationService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.support.ResourceBundleMessageSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ENT-FE-C1b（P3-9・P3-15）: 通知の文の組立て。設定の日時は日本時間の読める形、閉鎖の理由は理由に合う文で、内部の code を出さない。
 */
class FeatureEnablementNotifierTest {

    @Test
    void 設定の変更の通知は日時を日本時間の読める形で出す() {
        assertThat(body("settingChanged", FeatureEnablementNotifier.text(
                        "featureEnablement.setting.label.nf02-customer-portal.visible-since"),
                FeatureEnablementNotifier.text("featureEnablement.setting.unsetShort"),
                FeatureEnablementNotifier.text("featureEnablement.setting.jst", "2027-04-01 00:00"), "顧客への案内に合わせるため"))
                .startsWith("管理者が「顧客に見せるお問い合わせの範囲」を変えました（変更前: 未設定、変更後: 2027-04-01 00:00（日本時間）"
                        + "以降に登録されたお問い合わせを見せる、理由: 顧客への案内に合わせるため）");
    }

    @Test
    void 自動閉鎖の通知は理由に合う文で条件のcodeではない理由を条件にしない() {
        assertThat(body("autoClosed", Feature.NF05_OUTBOUND,
                FeatureEnablementNotifier.reason(IntegrationHubBootDecisionRecorder.RESTART_NOT_APPLIED)))
                .contains("再起動で反映したことを記録できなかったため").doesNotContain("NF05");
        assertThat(body("autoClosed", Feature.NF05_OUTBOUND,
                FeatureEnablementNotifier.reason("nf05.outbound.allowedDestinations.missing"))).contains("（送信先）");
        assertThat(body("autoClosed", Feature.NF05_OUTBOUND, FeatureEnablementNotifier.reason("CONDITION_UNSATISFIED")))
                .contains("必要な条件が足りなくなったため");
        assertThat(body("autoClosed", Feature.NF03_CERTIFICATION_PII, FeatureEnablementNotifier.reason("PARENT_CLOSED")))
                .contains("先に開く機能が閉じたため");
    }

    private static String body(String eventKey, Object... args) {
        ResourceBundleMessageSource messages = new ResourceBundleMessageSource();
        messages.setBasename("messages");
        messages.setDefaultEncoding("UTF-8");
        messages.setFallbackToSystemLocale(false);
        NotificationService notifications = mock(NotificationService.class);
        FeatureEnablementNotifier notifier = new FeatureEnablementNotifier(provider(notifications), provider(null), messages,
                FeatureEnablementTenant.fixed("default"), provider(null));
        notifier.deliver(new FeatureEnablementNotifier.Notice(eventKey, args, "TEST", List.of(1L)));
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(notifications).publishToUserAndGetOutboxIdWithoutDispatch(eq(1L), anyString(), anyString(), body.capture(), any(), anyString(), anyString());
        return body.getValue();
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }
}
