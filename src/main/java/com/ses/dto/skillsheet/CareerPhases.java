package com.ses.dto.skillsheet;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 担当工程（スキルシートの工程列）の正規コードと、自由文からの読み取り（#830）。
 *
 * <p>DB（{@code t_engineer_career.phases}）には正規コードのカンマ区切りで保存する。
 * 履歴書取込では「要件定義」「基本設計〜製造」「詳細設計/テスト」のような日本語表記や
 * 範囲表記が来るため、ここで同義語を正規コードへ寄せる。対応付けできない語
 * （PMO・環境構築など）は工程列には出さず、説明文側に残す前提で落とす。
 */
public final class CareerPhases {

    public static final String REQUIREMENT = "REQUIREMENT";
    public static final String BASIC_DESIGN = "BASIC_DESIGN";
    public static final String DETAIL_DESIGN = "DETAIL_DESIGN";
    public static final String DEVELOPMENT = "DEVELOPMENT";
    public static final String TEST = "TEST";
    public static final String OPERATION = "OPERATION";

    /** 工程列の並び（スキルシートの列順）。 */
    public static final List<String> ORDER = List.of(
            REQUIREMENT, BASIC_DESIGN, DETAIL_DESIGN, DEVELOPMENT, TEST, OPERATION);

    /** 正規コード → スキルシートの列見出し（短縮形）。 */
    public static final Map<String, String> SHORT_LABELS = Map.of(
            REQUIREMENT, "要件",
            BASIC_DESIGN, "基本",
            DETAIL_DESIGN, "詳細",
            DEVELOPMENT, "製造",
            TEST, "試験",
            OPERATION, "運用");

    /** 正規コード → 正式名（編集画面のチェックボックス等）。 */
    public static final Map<String, String> LABELS = Map.of(
            REQUIREMENT, "要件定義",
            BASIC_DESIGN, "基本設計",
            DETAIL_DESIGN, "詳細設計",
            DEVELOPMENT, "製造",
            TEST, "試験",
            OPERATION, "運用保守");

    private static final Map<String, String> SYNONYMS = new LinkedHashMap<>();

    static {
        put(REQUIREMENT, "要件定義", "要件分析", "調査分析", "要件", "REQUIREMENT");
        put(BASIC_DESIGN, "基本設計", "外部設計", "概要設計", "基本", "BASIC_DESIGN");
        put(DETAIL_DESIGN, "詳細設計", "内部設計", "機能設計", "詳細", "DETAIL_DESIGN");
        put(DEVELOPMENT, "製造", "開発", "実装", "コーディング", "プログラミング", "PG", "DEVELOPMENT");
        put(TEST, "試験", "テスト", "単体テスト", "単体試験", "UT", "結合テスト", "結合試験", "IT",
                "総合テスト", "総合試験", "機能試験", "システムテスト", "ST", "運用テスト",
                "受入テスト", "受入試験", "UAT", "TEST");
        put(OPERATION, "運用", "保守", "運用保守", "保守運用", "移行", "導入", "OPERATION");
    }

    private static void put(String code, String... words) {
        for (String word : words) {
            SYNONYMS.put(word.toUpperCase(java.util.Locale.ROOT), code);
        }
    }

    private CareerPhases() {
    }

    /**
     * 自由文（カンマ・読点・スラッシュ区切り、範囲表記を含む）から工程コード集合を読む。
     * 「基本設計〜製造」のような範囲は両端の間の工程も含める。
     */
    public static Set<String> parse(String raw) {
        Set<String> result = new LinkedHashSet<>();
        if (raw == null || raw.isBlank()) {
            return result;
        }
        for (String token : raw.split("[,、，/／・;；\\n\\r]+")) {
            String t = token.strip();
            if (t.isEmpty()) {
                continue;
            }
            String[] range = t.split("[~〜～\\-–—]", -1);
            if (range.length == 2) {
                String from = SYNONYMS.get(range[0].strip().toUpperCase(java.util.Locale.ROOT));
                String to = SYNONYMS.get(range[1].strip().toUpperCase(java.util.Locale.ROOT));
                if (from != null && to != null) {
                    int a = ORDER.indexOf(from);
                    int b = ORDER.indexOf(to);
                    for (int i = Math.min(a, b); i <= Math.max(a, b); i++) {
                        result.add(ORDER.get(i));
                    }
                    continue;
                }
            }
            String code = SYNONYMS.get(t.toUpperCase(java.util.Locale.ROOT));
            if (code != null) {
                result.add(code);
            }
        }
        // 列順に並べ直す
        Set<String> ordered = new LinkedHashSet<>();
        for (String code : ORDER) {
            if (result.contains(code)) {
                ordered.add(code);
            }
        }
        return ordered;
    }

    /** 保存用の正規形（列順のカンマ区切り）。工程が無ければ null。 */
    public static String normalize(String raw) {
        Set<String> codes = parse(raw);
        return codes.isEmpty() ? null : String.join(",", codes);
    }

    /** 工程コード集合を保存用の正規形にする。空なら null。 */
    public static String join(Set<String> codes) {
        if (codes == null || codes.isEmpty()) {
            return null;
        }
        List<String> ordered = new ArrayList<>();
        for (String code : ORDER) {
            if (codes.contains(code)) {
                ordered.add(code);
            }
        }
        return ordered.isEmpty() ? null : String.join(",", ordered);
    }
}
