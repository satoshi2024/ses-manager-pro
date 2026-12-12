package com.ses.controller.api;

import com.ses.entity.SystemConfig;
import com.ses.service.SystemConfigService;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
}
