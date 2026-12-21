package com.ses.web;

import com.ses.service.compliance.ComplianceFieldMask;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #842: 契約詳細画面の cpp-sensitive（マネージャー保存時にpayloadから外れる項目）と
 * サーバ側 ComplianceFieldMask.SENSITIVE_FIELDS（省略を許す項目）が一致すること。
 * ずれるとマネージャー保存が必須キー不足で必ず400になる／機微項目が送信されてしまう。
 */
class ComplianceMaskHtmlContractTest {

    @Test
    void sensitiveFieldsInHtmlMatchServerMaskDefinition() throws Exception {
        String html = Files.readString(Path.of("src/main/resources/templates/contract/detail.html"));
        Set<String> htmlSensitiveKeys = new HashSet<>();
        Deque<Boolean> divSensitiveStack = new ArrayDeque<>();
        Matcher matcher = Pattern.compile("<(/?)(div|input|select|textarea)\\b([^>]*)>").matcher(html);
        while (matcher.find()) {
            boolean closing = "/".equals(matcher.group(1));
            String tag = matcher.group(2);
            String attrs = matcher.group(3);
            if ("div".equals(tag)) {
                if (closing) {
                    if (!divSensitiveStack.isEmpty()) {
                        divSensitiveStack.pop();
                    }
                } else {
                    boolean inherited = divSensitiveStack.contains(Boolean.TRUE);
                    divSensitiveStack.push(inherited || attrs.contains("cpp-sensitive"));
                }
                continue;
            }
            if (closing) {
                continue;
            }
            Matcher key = Pattern.compile("data-key=\"([^\"]+)\"").matcher(attrs);
            if (key.find() && divSensitiveStack.contains(Boolean.TRUE)) {
                htmlSensitiveKeys.add(key.group(1));
            }
        }
        assertEquals(new HashSet<>(ComplianceFieldMask.SENSITIVE_FIELDS), htmlSensitiveKeys);
    }

    @Test
    void maskedFieldsAreDisabledIncludingTextareaAndSelect() throws Exception {
        String js = Files.readString(
                Path.of("src/main/resources/static/js/modules/contract-compliance.js"));
        assertTrue(js.contains(".cpp-sensitive input"));
        assertTrue(js.contains(".cpp-sensitive select"));
        assertTrue(js.contains(".cpp-sensitive textarea"));
    }
}
