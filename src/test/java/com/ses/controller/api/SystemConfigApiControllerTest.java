package com.ses.controller.api;

import com.ses.entity.SystemConfig;
import com.ses.service.SystemConfigService;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** #230: どこからも読まれていない旧設定キーは一覧に出さない。 */
class SystemConfigApiControllerTest {

    @Test
    void list_未使用の旧キーを一覧から隠す() {
        SystemConfigService service = mock(SystemConfigService.class);
        when(service.all()).thenReturn(new ArrayList<>(List.of(
                new SystemConfig("company.name", "SES Manager Pro", "会社名（請求書用）"),
                new SystemConfig("ai_enabled", "false", "AI機能有効フラグ"),
                new SystemConfig("company_name", "SES Manager Pro", "会社名"),
                new SystemConfig("company_email", "info@ses.local", "会社メールアドレス"),
                new SystemConfig("default_settlement_min", "140", "精算下限デフォルト値(時間)"),
                new SystemConfig("default_settlement_max", "180", "精算上限デフォルト値(時間)"))));

        List<SystemConfig> result = new SystemConfigApiController(service).list().getData();

        assertEquals(List.of("company.name"),
                result.stream().map(SystemConfig::getConfigKey).toList());
    }

    @Test
    void list_伏せ字項目は値を出さずfingerprintだけを返す() {
        SystemConfigService service = mock(SystemConfigService.class);
        when(service.all()).thenReturn(new ArrayList<>(List.of(
                new SystemConfig("notification.webhook-url",
                        "https://hooks.example.com/secret", "Webhook"),
                new SystemConfig("company.name", "SES Manager Pro", "会社名"))));

        List<SystemConfig> result = new SystemConfigApiController(service).list().getData();

        SystemConfig webhook = result.get(0);
        assertEquals("********", webhook.getConfigValue());
        assertEquals(SystemConfigService.maskedValueFingerprint("https://hooks.example.com/secret"),
                webhook.getValueFingerprint());
        assertNotEquals("https://hooks.example.com/secret", webhook.getValueFingerprint());
        assertNull(result.get(1).getValueFingerprint(), "伏せ字でない項目にfingerprintは付けない");
    }

    @Test
    void list_未設定の伏せ字項目にもfingerprintを返す() {
        SystemConfigService service = mock(SystemConfigService.class);
        when(service.all()).thenReturn(new ArrayList<>(List.of(
                new SystemConfig("notification.webhook-url", "", "Webhook"))));

        List<SystemConfig> result = new SystemConfigApiController(service).list().getData();

        assertEquals("", result.get(0).getConfigValue());
        assertEquals(SystemConfigService.maskedValueFingerprint(""),
                result.get(0).getValueFingerprint());
    }
}
