package com.ses.service.lifecycle;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * イベント台帳 {@code details_json} の生成。理由・コメント等の自由文を文字列連結で埋め込むと
 * 改行・バックスラッシュ・制御文字で壊れたJSONになり、画面が詳細を表示できなくなるため、
 * 必ず正式なJSON生成（Jackson）を通す（#349 review）。
 */
public final class LifecycleEventDetailsJson {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private LifecycleEventDetailsJson() {
    }

    /** 1項目の詳細JSON。値が null の文字列項目は空文字として保存する（従来の表示互換）。 */
    public static String of(String key, Object value) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put(key, value != null ? value : "");
        return of(details);
    }

    public static String of(Map<String, ?> details) {
        try {
            return OBJECT_MAPPER.writeValueAsString(details);
        } catch (JsonProcessingException ex) {
            // 文字列・数値・真偽値だけのMapでは通常起こらない。壊れたJSONを保存するより空の詳細にする。
            return "{}";
        }
    }
}
