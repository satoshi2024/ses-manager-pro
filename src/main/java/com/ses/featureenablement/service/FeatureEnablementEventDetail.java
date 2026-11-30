package com.ses.featureenablement.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.featureenablement.condition.FeatureConfigurationItem;
import com.ses.featureenablement.condition.FeatureOpenFingerprint;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 履歴の本文（{@code t_feature_enablement_event.condition_summary}。JSON）を、列の幅に収まる1つ以上の行に分ける（ENT-FE-C2b）。長い一覧は
 * 要約（SHA-256 や件数）にせず、何番目かを付けた複数の行に分け、後で並べ直して全体を復元できるようにする。各行は
 * {@code {"part":1,"parts":2,"items":{"<key>":["値", …], …}}} で、1つの一覧が行をまたぐ時は同じ key の続きとして並ぶ。
 */
final class FeatureEnablementEventDetail {

    /** 1行の長さの上限（{@code condition_summary} は VARCHAR(2000)）。 */
    static final int MAX = 2000;
    /** {@code part}・{@code parts} の桁が増えても上限を超えないための余り。 */
    private static final int RESERVE = 20;
    /** 1つの値の長さの上限（設定の形の検査で、超える値は開けない。超えた値だけは SHA-256 にして行を壊さない）。 */
    private static final int VALUE_MAX = 900;
    private static final ObjectMapper JSON = new ObjectMapper();

    private FeatureEnablementEventDetail() {
    }

    /** 接続の内容（秘密値を含まない項目だけ）。 */
    static List<String> configuration(List<FeatureConfigurationItem> items) {
        Map<String, List<String>> values = new LinkedHashMap<>();
        items.forEach(item -> values.put(item.key(), item.values()));
        return rows(values);
    }

    /** 名単の増減（増えた code と減った code）。 */
    static List<String> codes(List<String> added, List<String> removed) {
        Map<String, List<String>> values = new LinkedHashMap<>();
        values.put("added", added);
        values.put("removed", removed);
        return rows(values);
    }

    /** 値の一覧を、並びを変えずに列の幅に収まる行へ分ける。 */
    private static List<String> rows(Map<String, List<String>> values) {
        List<Map<String, List<String>>> rows = new ArrayList<>();
        Map<String, List<String>> row = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : values.entrySet()) {
            row = with(rows, row, entry.getKey(), null);
            for (String value : entry.getValue()) {
                row = with(rows, row, entry.getKey(), value.length() <= VALUE_MAX ? value
                        : "sha256:" + FeatureOpenFingerprint.sha256(value));
            }
        }
        rows.add(row);
        List<String> texts = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            texts.add(json(i + 1, rows.size(), rows.get(i)));
        }
        return List.copyOf(texts);
    }

    /** 値を1つ足した行（入らなければ、今の行を確定して次の行を始める）。 */
    private static Map<String, List<String>> with(List<Map<String, List<String>>> rows, Map<String, List<String>> row,
                                                  String key, String value) {
        Map<String, List<String>> next = add(row, key, value);
        if (json(1, 1, next).length() <= MAX - RESERVE || row.isEmpty()) {
            return next;
        }
        rows.add(row);
        return add(new LinkedHashMap<>(), key, value);
    }

    private static Map<String, List<String>> add(Map<String, List<String>> row, String key, String value) {
        Map<String, List<String>> next = new LinkedHashMap<>(row);
        List<String> list = new ArrayList<>(next.getOrDefault(key, List.of()));
        if (value != null) {
            list.add(value);
        }
        next.put(key, list);
        return next;
    }

    private static String json(int part, int parts, Map<String, List<String>> items) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("part", part);
        detail.put("parts", parts);
        detail.put("items", items);
        return json(detail);
    }

    static String json(Map<String, Object> detail) {
        try {
            return JSON.writeValueAsString(detail);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("機能の開放の履歴の本文を作れません", e);
        }
    }
}
