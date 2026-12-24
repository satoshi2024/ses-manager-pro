package com.ses.common.util;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * テンプレートのプレースホルダをマップの値で置換する簡易レンダラ。
 *
 * 記法は後方互換のため2種を許容する（R3R-19）:
 *   - {@code {{key}}}（二重波括弧）… 未定義キーは空文字にする（従来挙動）。
 *   - {@code {key}}（一重波括弧）… パラメータに解決できた場合のみ置換し、
 *     解決できなければ原文（{key}）を残す（HTML/CSS中の無関係な波括弧を壊さないため）。
 *
 * キー解決は完全一致に加え、snake_case ↔ camelCase の相互変換も試みる。
 * 例: テンプレートが {@code {customer_name}} でも params が {@code customerName} なら解決する。
 */
public final class TemplateRenderer {

    // {{key}} を優先し、無ければ {key} を拾う。
    private static final Pattern VAR_PATTERN = Pattern.compile("\\{\\{(\\w+)\\}\\}|\\{(\\w+)\\}");

    private TemplateRenderer() {
    }

    public static String render(String template, Map<String, String> params) {
        if (template == null) {
            return "";
        }
        Map<String, String> safeParams = params != null ? params : Map.of();
        template = dropDuplicatedCompanyForm(template, safeParams);
        Matcher matcher = VAR_PATTERN.matcher(template);
        StringBuilder sb = new StringBuilder();
        while (matcher.find()) {
            boolean doubleBrace = matcher.group(1) != null;
            String key = doubleBrace ? matcher.group(1) : matcher.group(2);
            String resolved = resolve(safeParams, key);
            String replacement;
            if (resolved != null) {
                replacement = resolved;
            } else if (doubleBrace) {
                // 従来挙動: 二重波括弧の未定義キーは空文字。
                replacement = "";
            } else {
                // 一重波括弧の未解決は原文を残す（無関係な {word} を壊さない）。
                replacement = matcher.group();
            }
            matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    /**
     * 「株式会社{customer_name}」のように法人格をテンプレート側にも書いたひな形で、
     * 差し込む会社名自体に法人格（株式会社・（株）・(株)）が入っている場合の二重化を防ぐ（#1172追加指摘）。
     * 初期テンプレートは migration で直したが、利用者が複製・編集したひな形にも残り得るため、
     * 差し込み時にもテンプレート側の法人格を落とす。会社名に法人格が無い場合は従来どおり付ける。
     */
    private static String dropDuplicatedCompanyForm(String template, Map<String, String> params) {
        String result = template;
        for (String key : List.of("customer_name", "customerName", "company_name", "companyName")) {
            String value = resolve(params, key);
            if (value == null || !(value.contains("株式会社")
                    || value.contains("（株）") || value.contains("(株)"))) {
                continue;
            }
            for (String placeholder : List.of("{" + key + "}", "{{" + key + "}}")) {
                result = result.replace("株式会社" + placeholder, placeholder);
                result = result.replace("（株）" + placeholder, placeholder);
                result = result.replace("(株)" + placeholder, placeholder);
                result = result.replace(placeholder + "株式会社", placeholder);
                result = result.replace(placeholder + "（株）", placeholder);
                result = result.replace(placeholder + "(株)", placeholder);
            }
        }
        return result;
    }

    /** テンプレート中の変数キーを出現順（重複なし）で返す。 */
    public static List<String> variables(String template) {
        LinkedHashSet<String> keys = new LinkedHashSet<>();
        if (template == null) {
            return List.of();
        }
        Matcher matcher = VAR_PATTERN.matcher(template);
        while (matcher.find()) {
            keys.add(matcher.group(1) != null ? matcher.group(1) : matcher.group(2));
        }
        return new ArrayList<>(keys);
    }

    /**
     * params で置き換えられない変数キー（未定義、または値が空）を返す（#1172）。
     * 空値も「置き換えられた」とは扱わない: 「【年齢】歳」のような欠けた文面を客先へ送らないため。
     */
    public static List<String> unresolvedKeys(String template, Map<String, String> params) {
        Map<String, String> safeParams = params != null ? params : Map.of();
        List<String> unresolved = new ArrayList<>();
        for (String key : variables(template)) {
            String resolved = resolve(safeParams, key);
            if (resolved == null || resolved.isBlank()) {
                unresolved.add(key);
            }
        }
        return unresolved;
    }

    /** 閉じていない波括弧など、変数として読めない波括弧が残っているか。 */
    public static boolean hasMalformedBraces(String template) {
        if (template == null) {
            return false;
        }
        String withoutVariables = VAR_PATTERN.matcher(template).replaceAll("");
        return withoutVariables.indexOf('{') >= 0 || withoutVariables.indexOf('}') >= 0;
    }

    /** 完全一致 → snake→camel → camel→snake の順で解決する。見つからなければ null。 */
    private static String resolve(Map<String, String> params, String key) {
        if (params.containsKey(key)) {
            return params.get(key);
        }
        String camel = snakeToCamel(key);
        if (!camel.equals(key) && params.containsKey(camel)) {
            return params.get(camel);
        }
        String snake = camelToSnake(key);
        if (!snake.equals(key) && params.containsKey(snake)) {
            return params.get(snake);
        }
        return null;
    }

    private static String snakeToCamel(String s) {
        if (s.indexOf('_') < 0) {
            return s;
        }
        StringBuilder out = new StringBuilder(s.length());
        boolean upper = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '_') {
                upper = true;
            } else if (upper) {
                out.append(Character.toUpperCase(c));
                upper = false;
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    private static String camelToSnake(String s) {
        StringBuilder out = new StringBuilder(s.length() + 4);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isUpperCase(c)) {
                out.append('_').append(Character.toLowerCase(c));
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }
}
