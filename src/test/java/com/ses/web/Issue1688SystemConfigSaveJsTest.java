package com.ses.web;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #1688: システム設定画面は、開いた時の値と違う行だけを expectedValue 付きで送る
 * （全行送信で別の管理者の変更を古い値へ戻さない）。保存後は開いた時の値を読み直す。
 */
class Issue1688SystemConfigSaveJsTest {

    @Test
    void saveSendsOnlyChangedRowsWithExpectedValue() throws Exception {
        String js = new String(new ClassPathResource("static/js/modules/system-config.js")
                .getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(js.contains("originalConfigValues"), "開いた時の値を保持する");
        assertTrue(js.contains("if (value === original)"), "変えていない行は送らない");
        assertTrue(js.contains("expectedValue: original"), "開いた時の値を添えて競合を検知させる");
        assertTrue(js.contains("loadConfigs();"), "保存後に開いた時の値を最新へ合わせる");
    }
}
