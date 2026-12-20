package com.ses.service.ai;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * allowlist 外を落とし、残値へ mask を適用する。
 */
public final class AiPiiMasker {

    public static final Set<String> ALLOWED_SEND = Set.of(
            "engineer.experienceYears", "engineer.expectedUnitPrice", "engineer.availableDate",
            "engineer.status", "engineer.employmentType", "engineer.prefecture",
            "engineer.nearestStation", "engineer.railwayCompany", "engineer.initialName",
            "engineer.japaneseLevel",
            "engineerSkill.skillId", "engineerSkill.skillName", "engineerSkill.proficiency",
            "engineerSkill.experienceYears",
            "career.techStack", "career.role", "career.clientIndustry", "career.periodMonths",
            "project.unitPriceMin", "project.unitPriceMax", "project.workLocation",
            "project.remoteType", "project.startDate", "project.endDate", "project.requiredCount",
            "project.projectName",
            "projectSkill.skillId", "projectSkill.skillName", "projectSkill.isMust",
            "bp.experienceYears", "bp.unitPrice", "bp.availableFrom", "bp.skillNames",
            "bp.initialName", "bp.bpCompany",
            "ruleScore.total", "ruleScore.mustCoverage", "ruleScore.priceScore", "ruleScore.dateScore",
            "ruleScore.priceVerdict",
            "catalog.queryId", "catalog.catalogVersion", "summary.claimKeys");

    public static final Set<String> NEVER_SEND = Set.of(
            "engineer.fullName", "engineer.fullNameKana", "engineer.gender", "engineer.birthDate",
            "engineer.nationality", "engineer.phone", "engineer.photoUrl", "engineer.resumeSummary",
            "engineer.remarks", "career.description", "career.projectName", "career.periodFrom",
            "career.periodTo", "project.description", "project.remarks", "bp.remarks");

    /**
     * 管理Copilotの外部送信で送ってよい最小field（G10 managementCopilot契約）。
     * {@link #maskCopilot} の呼出元（CopilotSummaryService）が渡す3項目に限り、氏名・会社名・案件名等を含めない。
     * 承認設定の data-categories はこの部分集合でなければ承認しない。
     */
    public static final Set<String> COPILOT_SEND_FIELDS = Set.of(
            "catalog.queryId", "catalog.catalogVersion", "summary.claimKeys");

    /** 未maskのPII種別（固定コード）。検出結果は種別だけを返し、値そのものは返さない。 */
    public static final String PII_EMAIL = "EMAIL";
    public static final String PII_PHONE = "PHONE";
    public static final String PII_POSTAL_CODE = "POSTAL_CODE";
    public static final String PII_PERSON_HONORIFIC = "PERSON_HONORIFIC";
    public static final String PII_CORPORATE_NAME = "CORPORATE_NAME";
    public static final String PII_WITHHELD_FIELD_VALUE = "WITHHELD_FIELD_VALUE";

    private static final Set<String> ROLE_WORDS = Set.of(
            "エンジニア", "リーダー", "マネージャー", "ディレクター", "コンサルタント",
            "アーキテクト", "営業", "PM", "PL", "SE", "PG", "テスター", "デザイナー");

    private static final Pattern HTML = Pattern.compile("(?i)<[^>]+>");

    /** 区切り判定で吸収する空白（通常の空白・Unicode空白・ゼロ幅文字）。NFKC後の文字列へ適用する。 */
    private static final String DELIMITER_WS = "[\\s\\p{Z}\\u200B-\\u200D\\uFEFF]*";

    /**
     * promptの区切り（開閉・TASK）。判定はNFKC正規化後の文字列に対して行い、
     * 大文字小文字と空白の差（{@code [ /USER_QUESTION ]}、{@code [USER QUESTION]}、
     * 文字間の空白等）を吸収する。全角区切りはNFKCで半角へそろってからここで除去されるため、
     * 正規化の後で本物の区切りとして復活することはない（#724 AI-03）。
     */
    private static final Pattern PROMPT_DELIMITER = Pattern.compile(
            "(?i)\\[" + DELIMITER_WS + "/?" + DELIMITER_WS + "(?:"
                    + spacedDelimiterName("UNTRUSTED_DATA") + "|"
                    + spacedDelimiterName("USER_QUESTION") + "|"
                    + spacedDelimiterName("ALLOWLIST_CONTEXT")
                    + ")" + DELIMITER_WS + "]"
                    + "|(?i)\\[" + DELIMITER_WS + spacedDelimiterName("TASK")
                    + DELIMITER_WS + ":[^\\]]*]");

    /** 区切り名の各文字の間に空白を許し、{@code _} は空白でもよいpattern片を作る。 */
    private static String spacedDelimiterName(String name) {
        StringBuilder pattern = new StringBuilder();
        for (int i = 0; i < name.length(); i++) {
            if (i > 0) {
                pattern.append(DELIMITER_WS);
            }
            char c = name.charAt(i);
            pattern.append(c == '_' ? "[_\\s\\p{Z}\\u200B-\\u200D\\uFEFF]*" : Pattern.quote(String.valueOf(c)));
        }
        return pattern.toString();
    }

    /** NFKC正規化済みの文字列からprompt区切りを取り除く。置換先自体は区切りにならない。 */
    private static String stripPromptDelimiters(String normalized) {
        return PROMPT_DELIMITER.matcher(normalized).replaceAll("[REDACTED]");
    }

    private static String normalizeNfkc(String raw) {
        return Normalizer.normalize(raw, Normalizer.Form.NFKC);
    }

    /** NFKC正規化後の連絡先・氏名・会社名の検出pattern（外部送信の最終gate用。誤検出は拒否側に倒す）。 */
    private static final Pattern EMAIL = Pattern.compile("(?<![A-Za-z0-9._%+-])[A-Za-z0-9._%+-]++@[A-Za-z0-9-]++(?:\\.[A-Za-z0-9-]++)++");
    private static final String PHONE_SEPARATOR = "[-\\u2010\\u2011\\u2012\\u2013\\u2014\\u2015\\u2212\\u30FC ()]?";
    private static final Pattern PHONE = Pattern.compile("(?<![0-9])(?:\\+81" + PHONE_SEPARATOR + "|0)[0-9]{1,4}"
            + PHONE_SEPARATOR + "[0-9]{1,4}" + PHONE_SEPARATOR + "[0-9]{3,4}(?![0-9])");
    private static final Pattern POSTAL_CODE = Pattern.compile("\\u3012 ?[0-9]{3}-?[0-9]{4}(?![0-9])");
    private static final Pattern HONORIFIC_JA = Pattern.compile(
            "[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}\\u3005\\u3006\\u30F6\\u30FC]{1,12}"
                    + "(?:\\u69D8|\\u3055\\u3093|\\u6C0F(?!\\u540D)|\\u6BBF|\\u304F\\u3093|\\u3061\\u3083\\u3093)");
    private static final Pattern HONORIFIC_EN = Pattern.compile("\\b(?:Mr|Mrs|Ms|Miss|Dr)\\.?\\s+[A-Z][a-z]+");
    private static final Pattern CORPORATE = Pattern.compile(
            "\\u682A\\u5F0F\\u4F1A\\u793E|\\u6709\\u9650\\u4F1A\\u793E|\\u5408\\u540C\\u4F1A\\u793E"
                    + "|\\u5408\\u8CC7\\u4F1A\\u793E|\\u5408\\u540D\\u4F1A\\u793E|\\u793E\\u56E3\\u6CD5\\u4EBA"
                    + "|\\u8CA1\\u56E3\\u6CD5\\u4EBA|\\(\\u682A\\)|\\(\\u6709\\)|\\(\\u5408\\)"
                    + "|\\b(?:Inc\\.?|Ltd\\.?|LLC|Corp\\.|Co\\.,? ?Ltd\\.?)(?![A-Za-z])");
    /** 個人を指さない一般的な呼称（お客様・皆様・皆さん）。これで終わる敬称一致は人名とみなさない。 */
    private static final List<String> GENERIC_HONORIFIC_SUFFIXES = List.of(
            "\u304A\u5BA2\u69D8", "\u7686\u69D8", "\u7686\u3055\u3093");
    /** 送信対象から外したfield値の照合に使う最小長（1文字の値は誤検出が多いため照合しない）。 */
    private static final int MIN_WITHHELD_VALUE_LENGTH = 2;

    private AiPiiMasker() {
    }

    public static Map<String, Object> mask(Map<String, Object> input) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (input == null) {
            return out;
        }
        for (Map.Entry<String, Object> entry : input.entrySet()) {
            String id = entry.getKey();
            if (id == null || NEVER_SEND.contains(id) || !ALLOWED_SEND.contains(id)) {
                continue;
            }
            Object value = entry.getValue();
            if (value == null) {
                continue;
            }
            if ("project.workLocation".equals(id)) {
                String grain = WorkLocationNormalizer.normalize(sanitizeAllowlistValue(String.valueOf(value)));
                if (grain != null) {
                    out.put(id, grain);
                }
                continue;
            }
            if ("career.role".equals(id)) {
                out.put(id, maskRole(sanitizeAllowlistValue(String.valueOf(value))));
                continue;
            }
            if (value instanceof String str) {
                // allow-list field値も自由文と同じ順（NFKC → 区切り除去）を通す（#724 AI-03）。
                // 全角区切りが後段のNFKC（連絡先伏せ字）で本物の区切りになる経路をここで閉じる。
                // HTML判定もNFKC後に行い、全角の＜＞で書かれたtagを素通りさせない。
                String sanitized = sanitizeAllowlistValue(str);
                if (HTML.matcher(sanitized).find()) {
                    continue;
                }
                out.put(id, sanitized);
                continue;
            }
            if (value instanceof Number || value instanceof Boolean
                    || value instanceof java.time.temporal.TemporalAccessor) {
                out.put(id, value);
                continue;
            }
            // Map/List/任意objectはtoStringがpromptへそのまま入るため、文字列化して同じ除去を通す。
            String sanitized = sanitizeAllowlistValue(String.valueOf(value));
            if (!HTML.matcher(sanitized).find()) {
                out.put(id, sanitized);
            }
        }
        return out;
    }

    /**
     * allow-list field値の正規化（NFKC → 区切り除去）。連絡先の伏せ字は用途で分けるため
     * ここでは行わず、外部送信する通常用途で {@link #maskContacts} が後段で適用する。
     */
    public static String sanitizeAllowlistValue(String raw) {
        if (raw == null) {
            return "";
        }
        return stripPromptDelimiters(normalizeNfkc(raw));
    }

    /** management copilot summary 用の allowlist（G10 managementCopilot 契約）。 */
    public static Map<String, Object> maskCopilot(Map<String, Object> input) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (input == null) {
            return out;
        }
        for (Map.Entry<String, Object> entry : input.entrySet()) {
            String id = entry.getKey();
            if (id == null || !ALLOWED_SEND.contains(id)) {
                continue;
            }
            Object value = entry.getValue();
            if (value == null) {
                continue;
            }
            if (value instanceof String str) {
                String sanitized = sanitizeAllowlistValue(str);
                if (HTML.matcher(sanitized).find()) {
                    continue;
                }
                out.put(id, sanitized);
                continue;
            }
            out.put(id, value);
        }
        return out;
    }

    /**
     * 自由文の正規化（NFKC → HTML除去 → 区切り除去。#724 AI-03）。
     * 区切り除去をNFKCの後に必ずかけることで、全角・混在・空白入りの区切り
     * （{@code ［／ＵＳＥＲ＿ＱＵＥＳＴＩＯＮ］}、{@code [ /USER_QUESTION ]}、
     * {@code ［ＴＡＳＫ：Ｘ］}）が後段の正規化で本物の区切りに変わらない。
     * 連絡先の伏せ字は用途で分けるためここでは行わない（取込原文は連絡先を残す）。
     */
    public static String sanitizeUntrusted(String raw) {
        if (raw == null) {
            return "";
        }
        String text = HTML.matcher(normalizeNfkc(raw)).replaceAll("");
        // promptの区切りそのものを本文から閉じ・偽装できないようにする（#662、#724 AI-03）。
        return stripPromptDelimiters(text);
    }

    /**
     * 自由文中の連絡先（mail・電話・〒付き郵便番号）を伏せ字にする（#657）。
     * 検出は最終gateと同じpatternを使い、誤検出は伏せる側に倒す。
     * patternはNFKC正規化後を前提とするため、ここでも先にNFKCへそろえる
     * （全角数字・{@code ＠}・全角ハイフンの電話/mailがそのまま外部へ出ないようにする）。
     * 対価として本文全体の表記もNFKCになる（半角カナ・丸数字・{@code ㈱} 等）が、
     * 適用先は外部送信するprompt（チャット・マッチング・提案文）だけで、保存値は変えない。
     * <p>限界: allow-list（{@link #mask}）が落とすのは構造化fieldの氏名・会社名だけであり、
     * 自由文に書かれた氏名・会社名はここでも確実には除去できない（人名・社名の自由文検出は
     * 誤検出と取りこぼしの両方が避けられないため、伏せたことにはしない）。
     * 自由文へ氏名・会社名を書かないことが運用上の前提になる。</p>
     * 原文の解析が目的の取込用途には適用しない（用途ごとの明示許可で分ける）。
     * 順序は「NFKC → 区切り除去 → 連絡先伏せ字」にそろえる（#724 AI-03）。
     * このメソッド単体で呼んでも、全角区切りがNFKCで本物の区切りになって残ることはない。
     */
    public static String maskContacts(String raw) {
        if (raw == null || raw.isEmpty()) {
            return raw;
        }
        String normalized = stripPromptDelimiters(normalizeNfkc(raw));
        String text = EMAIL.matcher(normalized).replaceAll("[MASKED]");
        text = POSTAL_CODE.matcher(text).replaceAll("[MASKED]");
        return PHONE.matcher(text).replaceAll("[MASKED]");
    }

    public static String stripHtml(String raw) {
        if (raw == null) {
            return "";
        }
        return HTML.matcher(raw).replaceAll("");
    }

    /**
     * 管理Copilotの送信契約外として送信しなかったfield（NEVER_SEND・allow-list外・legacy allow-listの氏名/会社名等）を返す。
     * 外部送信の最終gateで、これらの値がuntrusted textや送信field値へ紛れ込んでいないかの照合に使う。
     * 契約内のfield（{@link #COPILOT_SEND_FIELDS}。HTMLを含むため送らなかった値を含む）はPIIの分類ではないため含めない。
     */
    public static Map<String, Object> withheldFields(Map<String, Object> input, Collection<String> sentKeys) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (input == null) {
            return out;
        }
        for (Map.Entry<String, Object> entry : input.entrySet()) {
            String key = entry.getKey();
            if (key != null && entry.getValue() != null && !COPILOT_SEND_FIELDS.contains(key)
                    && (sentKeys == null || !sentKeys.contains(key))) {
                out.put(key, entry.getValue());
            }
        }
        return out;
    }

    /**
     * 未maskのPIIを検出し、種別の固定コード（{@code PII_*}）だけを昇順で返す。値そのものは返さない。
     * <p>対象はNFKC正規化後の文字列（Map/Listは要素を再帰的に検査）。検出するのは、連絡先（mail・電話・〒付き郵便番号）、
     * 敬称付きの人名、法人格付きの会社名、および送信対象から外したfield値（氏名・会社名・電話等）の再出現である。
     * 伏せ字（例: {@code ***}、イニシャル）は検出しない。外部送信の最終gate用であり、誤検出は拒否側に倒す。</p>
     */
    public static List<String> findUnmaskedPii(Object value, Map<String, Object> withheld) {
        Set<String> found = new TreeSet<>();
        List<String> withheldValues = normalizedWithheldValues(withheld);
        collectPii(value, withheldValues, found, 0);
        return List.copyOf(found);
    }

    private static void collectPii(Object value, List<String> withheldValues, Set<String> found, int depth) {
        if (value == null || depth > 8) {
            return;
        }
        if (value instanceof Map<?, ?> map) {
            map.values().forEach(v -> collectPii(v, withheldValues, found, depth + 1));
            return;
        }
        if (value instanceof Collection<?> list) {
            list.forEach(v -> collectPii(v, withheldValues, found, depth + 1));
            return;
        }
        if (!(value instanceof CharSequence)) {
            return;
        }
        String text = Normalizer.normalize(value.toString(), Normalizer.Form.NFKC);
        if (text.isBlank()) {
            return;
        }
        if (EMAIL.matcher(text).find()) {
            found.add(PII_EMAIL);
        }
        if (PHONE.matcher(text).find()) {
            found.add(PII_PHONE);
        }
        if (POSTAL_CODE.matcher(text).find()) {
            found.add(PII_POSTAL_CODE);
        }
        if (CORPORATE.matcher(text).find()) {
            found.add(PII_CORPORATE_NAME);
        }
        if (HONORIFIC_EN.matcher(text).find() || containsPersonalHonorific(text)) {
            found.add(PII_PERSON_HONORIFIC);
        }
        String compact = compact(text);
        for (String withheldValue : withheldValues) {
            if (compact.contains(withheldValue)) {
                found.add(PII_WITHHELD_FIELD_VALUE);
                break;
            }
        }
    }

    private static boolean containsPersonalHonorific(String text) {
        Matcher matcher = HONORIFIC_JA.matcher(text);
        while (matcher.find()) {
            String token = matcher.group();
            if (GENERIC_HONORIFIC_SUFFIXES.stream().noneMatch(token::endsWith)) {
                return true;
            }
        }
        return false;
    }

    private static List<String> normalizedWithheldValues(Map<String, Object> withheld) {
        List<String> values = new ArrayList<>();
        if (withheld == null) {
            return values;
        }
        for (Object value : withheld.values()) {
            collectWithheld(value, values, 0);
        }
        return values;
    }

    private static void collectWithheld(Object value, List<String> values, int depth) {
        if (value == null || depth > 8) {
            return;
        }
        if (value instanceof Map<?, ?> map) {
            map.values().forEach(v -> collectWithheld(v, values, depth + 1));
            return;
        }
        if (value instanceof Collection<?> list) {
            list.forEach(v -> collectWithheld(v, values, depth + 1));
            return;
        }
        if (value instanceof CharSequence) {
            // HTMLを含むため送信しなかった値も、HTML除去後の本文で照合する。
            String compact = compact(Normalizer.normalize(stripHtml(value.toString()), Normalizer.Form.NFKC));
            if (compact.codePointCount(0, compact.length()) >= MIN_WITHHELD_VALUE_LENGTH) {
                values.add(compact);
            }
        }
    }

    /** 照合用の正規化（空白除去・小文字化）。NFKC後の文字列を渡す。 */
    private static String compact(String normalized) {
        return normalized.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }

    public static boolean containsCanary(Object value) {
        if (value == null) {
            return false;
        }
        if (value instanceof Map<?, ?> map) {
            return map.values().stream().anyMatch(AiPiiMasker::containsCanary);
        }
        if (value instanceof List<?> list) {
            return list.stream().anyMatch(AiPiiMasker::containsCanary);
        }
        return String.valueOf(value).contains(AiGatewayRequest.CANARY);
    }

    static String maskRole(String role) {
        StringBuilder out = new StringBuilder();
        for (String token : role.split("[\\s　・/]+")) {
            if (token.isBlank()) {
                continue;
            }
            if (out.length() > 0) {
                out.append(' ');
            }
            if (token.matches("[\\p{Alnum}._\\-]+")
                    || ROLE_WORDS.contains(token)
                    || ROLE_WORDS.contains(token.toUpperCase(Locale.ROOT))) {
                out.append(token);
            } else {
                out.append("***");
            }
        }
        return out.toString();
    }
}
