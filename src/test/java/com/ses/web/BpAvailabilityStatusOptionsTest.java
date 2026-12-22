package com.ses.web;

import com.ses.service.impl.BpAvailabilityServiceImpl;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.HashMap;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 編集画面の状態の選択肢が、サーバーの許可する遷移と同じ表であること（#983）。 */
class BpAvailabilityStatusOptionsTest {

    @Test
    void 画面の遷移表はサーバーの遷移表と一致する() throws Exception {
        String js = Files.readString(
                Path.of("src/main/resources/static/js/modules/bp-availability.js"), StandardCharsets.UTF_8);
        int start = js.indexOf("const EDITABLE_TRANSITIONS = {");
        String table = js.substring(start, js.indexOf("};", start));
        Map<String, Set<String>> actual = new HashMap<>();
        Matcher row = Pattern.compile("'([^']+)': \\[([^\\]]*)\\]").matcher(table);
        while (row.find()) {
            Set<String> next = new LinkedHashSet<>();
            Matcher value = Pattern.compile("'([^']+)'").matcher(row.group(2));
            while (value.find()) {
                next.add(value.group(1));
            }
            actual.put(row.group(1), next);
        }
        Object expected = ReflectionTestUtils.getField(
                BpAvailabilityServiceImpl.class, "ALLOWED_GENERIC_STATUS_TRANSITIONS");
        assertEquals(expected, actual);
    }
}
