package com.ses.service.approval;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

/** 対象adapterが共有するpayload読み書き。業務ルールは各既存serviceへ委譲する。 */
public final class ApprovalPayloads {

    /**
     * 日付未指定で承認日が入る差分値の保存用マーカー（i18nキーそのもの）。
     * 申請時の言語で固定せず、表示側が閲覧者の言語で解決する。
     */
    public static final String UNSPECIFIED_APPROVAL_DATE = "approval.diff.unspecifiedApprovalDate";

    private ApprovalPayloads() {
    }

    public static Map<String, Object> read(ObjectMapper mapper, String json) {
        if (json == null || json.isBlank()) return Map.of();
        try {
            return mapper.readValue(json, mapper.getTypeFactory().constructMapType(Map.class, String.class, Object.class));
        } catch (JsonProcessingException e) {
            throw BusinessException.of(409, "error.approval.invalidState");
        }
    }

    public static String text(Map<String, Object> payload, String key) {
        Object value = payload.get(key);
        return value == null ? null : String.valueOf(value);
    }

    public static Long longValue(Map<String, Object> payload, String key) {
        Object value = payload.get(key);
        if (value == null) return null;
        if (value instanceof Number n) return n.longValue();
        return Long.valueOf(String.valueOf(value));
    }

    public static BigDecimal decimal(Map<String, Object> payload, String key) {
        Object value = payload.get(key);
        // 未入力は空文字で保存される場合がある。NumberFormatException（500）にせず
        // null として、業務検査側の入力エラーに委ねる（#631）。
        return value == null || String.valueOf(value).isBlank()
                ? null : new BigDecimal(String.valueOf(value));
    }

    /** 変更差分の1行（#615/#616/#618）。画面・CSVは {@code {項目: {label, before, after}}} 形だけを読む。 */
    public static Map<String, Object> diff(String label, Object before, Object after) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("label", label);
        item.put("before", before == null ? "" : before);
        item.put("after", after == null ? "" : after);
        return item;
    }

    /** command/payloadの値を表示用文字列にする。未指定（null・空）は空文字。 */
    public static String displayText(Map<String, Object> payload, String key) {
        Object value = payload == null ? null : payload.get(key);
        return value == null ? "" : String.valueOf(value).trim();
    }

    /** 空文字で落ちない金額の読取り（再申請ではpayloadの空欄がcommandへ戻る）。 */
    public static BigDecimal decimalOrNull(Map<String, Object> payload, String key) {
        String value = displayText(payload, key);
        if (value.isEmpty()) return null;
        try {
            return new BigDecimal(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
