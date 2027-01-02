package com.ses.service.notification;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.MessageSource;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 保存済み通知本文の表示文言への解決。画面（閲覧者の言語）と Webhook（既定言語）で
 * 同じ規則を使うため、ここへ一本化する（PR #693 review。Webhook だけ
 * {@code ["notification.msg.…"]} の生JSONを送っていた）。
 *
 * <ul>
 *   <li>key形式（JSON配列の先頭が文言key、残りが引数）は文言と引数で解決し、
 *       内部コードの引数は表示名へ写す。</li>
 *   <li>通常の文章はそのまま返す。key形式の形なのに読めない本文（列幅で壊れた保存値）は
 *       生JSONを出さず {@code unknownKeyText} を返す。</li>
 *   <li>key形式だが文言が無い場合は呼出側の {@code unknownKeyText} を返す
 *       （画面は従来どおり保存値、外部へ送る Webhook は生JSONと引数を出さない案内）。</li>
 * </ul>
 */
public final class NotificationMessageText {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    /** 文言が見つからないことを見分けるための内部の既定値（画面・外部へは出さない）。 */
    private static final String UNRESOLVED = "\u0000unresolved-notification-message\u0000";
    private static final String LEGACY_MANAGEMENT_REPORT =
            "snapshotを確認できます（ダウンロード時に再認証が必要です）。";

    /**
     * #751 以前に保存された36協定通知の旧形式（{@code ["notification.msg.FOLLOW_UP", "RULE名(超過) actual=… limit=…"]}）。
     * 内部コードをそのまま出さないよう、表示時に rule ごとの文言keyへ読み替える。
     */
    private static final java.util.regex.Pattern LEGACY_OVERTIME_DETAIL = java.util.regex.Pattern.compile(
            "^([A-Z0-9_]+)\\((?:判定不能|超過)\\)(?: actual=(\\d+))?(?: limit=(\\d+))?$");
    private static final java.util.Set<String> OVERTIME_RULES = java.util.Set.of(
            "RULE1_MONTH_NORMAL", "RULE2_YEAR_NORMAL", "RULE3_YEAR_SPECIAL", "RULE4_MONTH_TOTAL",
            "RULE5_MULTI_MONTH_AVERAGE", "RULE6_EXCEED_MONTH_COUNT",
            "AGREEMENT_MISSING", "APPLICABILITY_UNKNOWN", "HISTORY_INSUFFICIENT");

    /**
     * 文言の引数のうち内部コードを渡しているものと、その表示名のkeyの接頭辞（#537）。
     * 保存済みの通知も表示時に置き換えるため、書込側はコードのまま残し、言語ごとの表示名へ写す。
     */
    private static final Map<String, Map<Integer, String>> CODE_ARGUMENT_LABEL_PREFIXES =
            Map.of(
                    "notification.msg.APPROVAL_REQUESTED", Map.of(1, "approval.requestType."),
                    // #537: 差戻し・承認・却下・競合・ステップ承認も申請種別を付け、表示時に言語ごとの表示名へ写す。
                    // 種別を持たない保存済みの旧通知は旧keyのまま読めるよう、新key（.withType）にだけ対応表を持つ。
                    "notification.msg.APPROVAL_RETURNED.withType", Map.of(2, "approval.requestType."),
                    "notification.msg.APPROVAL_APPROVED.withType", Map.of(2, "approval.requestType."),
                    "notification.msg.APPROVAL_REJECTED.withType", Map.of(2, "approval.requestType."),
                    "notification.msg.APPROVAL_CONFLICT.withType", Map.of(2, "approval.requestType."),
                    "notification.msg.APPROVAL_STEP_APPROVED.withType", Map.of(2, "approval.requestType."),
                    "notification.msg.APPROVAL_SLA_ESCALATED.withType", Map.of(3, "approval.requestType."),
                    // #1230: 承認ルート設定不足も申請種別コードで保存し、表示時に言語ごとの表示名へ写す。
                    "notification.msg.APPROVAL_CONFIG_GAP", Map.of(0, "approval.requestType."),
                    // #1880: 変更申請の反映は対象（プロフィール・スキル・職務経歴）をコードで保存する。
                    "notification.msg.CHANGE_REQUEST_APPLIED", Map.of(0, "changeRequest.type."));

    /** #1880 以前に日本語の名前で保存された変更申請の対象を、表示時にコードへ読み替える。 */
    private static final Map<String, String> LEGACY_CHANGE_REQUEST_TARGETS =
            Map.of("プロフィール", "profile", "スキル", "skill", "職務経歴", "career");

    private NotificationMessageText() {
    }

    /**
     * 題名が文言keyで決まる通知種別と、そのkey（#1215）。
     * 派遣お知らせは本文だけkey形式で、題名は定時処理の言語（JVM既定）で解決して保存していたため、
     * 日本語画面でも英語の題名が出ていた。題名も本文と同じkey形式で保存し表示時に訳す。
     * 保存済みの旧い題名（生成時の言語のまま）も、種別からkeyが決まるので表示時に読み替える。
     */
    private static final Map<String, String> TITLE_KEYS_BY_TYPE = Map.of(
            "DISPATCH_MARGIN_UNCONFIRMED", "dispatchMargin.notify.title",
            "DISPATCH_REPORT_DEADLINE", "dispatchReport.notify.title",
            // #1493 / #1494: 題名が固定keyで決まる通知は、旧い保存値（生成時言語のまま）も表示時に読み替える。
            "HEALTH_NOTICE", "health.notification.title",
            "HEALTH_RESTRICTION", "health.notification.title",
            "LABOR_CONDITION_NOTICE", "notification.title.LABOR_CONDITION_NOTICE");

    /**
     * 題名に個別情報（資産名・タスク名・出来事の別など）が入る種別（#1230）。
     * 新規発行分は題名もkey形式で保存するので個別情報ごと訳せるが、保存済みの旧い題名は
     * 種別だけでは復元できない。日本語画面では保存値をそのまま出し（情報を落とさない）、
     * 他の言語では種別の汎用題名（{@code notification.title.<TYPE>}）へ読み替える。
     */
    private static final java.util.Set<String> DYNAMIC_TITLE_TYPES = java.util.Set.of(
            "ACCOUNT_SECURITY", "ASSET_OVERDUE", "ASSET_RETURN_REMINDER", "ASSET_LEASE_EXPIRING",
            "ASSET_LOST_INCIDENT", "CASE_BLOCKED", "CASE_COMPLETED",
            "DUAL_CONFIRMATION_PENDING", "DUAL_CONFIRMATION_CONFIRMED", "DUAL_CONFIRMATION_REJECTED",
            "TASK_ASSIGNED", "TASK_COMPLETED", "TASK_DUE_CHANGED", "TASK_DUE_SOON", "TASK_OVERDUE",
            "COMPLIANCE_DEADLINE", "FOLLOW_UP", "SYSTEM", "CONTRACT_RENEWAL_DRAFT",
            "CONTRACT_RENEWAL_DRAFT_ERROR", "RENEWAL_ESCALATION", "CONTRACT_END",
            "PORTAL_BP_AVAILABILITY", "PORTAL_BP_SUBMISSION", "FILE_RESCAN",
            "PRIVACY_ADMIN_GROUP_CHANGED", "EXTERNAL_ACCOUNT_REVOKE_ALERT", "BREAK_GLASS_ACTIVE",
            "LABOR_CONTRACT_DEADLINE");

    /**
     * 保存済み通知の題名を表示文言へ解決する（#1230）。
     *
     * <ul>
     *   <li>key形式の題名は閲覧者の言語で解決する。</li>
     *   <li>題名が種別で決まる通知（派遣）は旧い保存値も読み替える。</li>
     *   <li>それ以外は種別の汎用題名 {@code notification.title.<TYPE>} があればそれを出す。
     *       ただし個別情報を含む種別（{@link #DYNAMIC_TITLE_TYPES}）の旧い題名は、
     *       日本語画面では保存値を残し、他の言語でのみ汎用題名へ読み替える。</li>
     *   <li>汎用題名が無い種別は従来どおり保存値をそのまま出す。</li>
     * </ul>
     */
    public static String resolveTitle(String type, String title, MessageSource messageSource,
                                      Locale locale, String unknownKeyText) {
        if (title == null || messageSource == null) {
            return title;
        }
        if (title.startsWith("[")) {
            String resolved = resolve(title, messageSource, locale, unknownKeyText);
            if (!java.util.Objects.equals(resolved, unknownKeyText)) {
                return resolved;
            }
            // 列幅で切り詰められて読めなくなったkey形式などは、生JSONを出さず種別の汎用題名へ落とす。
            if (type != null && type.matches("[A-Z][A-Z0-9_]*")) {
                String genericKey = TITLE_KEYS_BY_TYPE.getOrDefault(type, "notification.title." + type);
                String generic = messageSource.getMessage(genericKey, null, UNRESOLVED, locale);
                if (!UNRESOLVED.equals(generic) && !genericKey.equals(generic)) {
                    return generic;
                }
            }
            return resolved;
        }
        String titleKey = type == null ? null : TITLE_KEYS_BY_TYPE.get(type);
        if (titleKey == null && type != null && type.matches("[A-Z][A-Z0-9_]*")) {
            titleKey = "notification.title." + type;
        }
        if (titleKey != null) {
            boolean japanese = locale == null || "ja".equals(locale.getLanguage());
            if (!japanese || !DYNAMIC_TITLE_TYPES.contains(type)) {
                String translated = messageSource.getMessage(titleKey, null, UNRESOLVED, locale);
                if (!UNRESOLVED.equals(translated) && !titleKey.equals(translated)) {
                    return translated;
                }
            }
        }
        return title;
    }

    /**
     * 題名・本文を「文言key＋引数」のkey形式（JSON配列）へ組み立てる（#1230）。
     * 発行側は生成時の言語で解決して保存せず、この形で保存し、表示時に閲覧者の言語で解決する。
     * 引数は文字列化し、nullは空文字にする（JSON配列の要素は文字列で統一する）。
     */
    public static String keyForm(String key, Object... args) {
        java.util.List<String> parts = new java.util.ArrayList<>();
        parts.add(key);
        if (args != null) {
            for (Object arg : args) {
                parts.add(arg == null ? "" : String.valueOf(arg));
            }
        }
        try {
            return OBJECT_MAPPER.writeValueAsString(parts);
        } catch (Exception e) {
            // 文字列だけの配列なので通常は失敗しない。失敗時はkeyだけの形へ落とす。
            return "[\"" + key + "\"]";
        }
    }

    /**
     * 保存列の幅（題名200・本文500文字）へ収める。key形式はJSONを壊さずに引数側を
     * 「…」で切り詰める（列幅で単純に切るとJSONが壊れ、生JSONが表示されてしまう）。
     * 通常の文章は従来どおり末尾「…」で切り詰める。
     */
    public static String truncateForColumn(String value, int maxCodePoints) {
        if (value == null || codePoints(value) <= maxCodePoints) {
            return value;
        }
        if (value.startsWith("[\"")) {
            List<String> parts;
            try {
                parts = OBJECT_MAPPER.readValue(value, new TypeReference<List<String>>() {
                });
            } catch (Exception e) {
                parts = null;
            }
            if (parts != null && !parts.isEmpty() && parts.get(0) != null && !parts.get(0).isBlank()) {
                return truncateKeyForm(parts, maxCodePoints);
            }
        }
        return truncatePlain(value, maxCodePoints);
    }

    private static String truncateKeyForm(List<String> parts, int maxCodePoints) {
        java.util.List<String> shrunk = new java.util.ArrayList<>(parts);
        String serialized = serialize(shrunk);
        while (serialized != null && codePoints(serialized) > maxCodePoints) {
            int excess = codePoints(serialized) - maxCodePoints;
            int index = longestArgumentIndex(shrunk);
            if (index < 0) {
                break;
            }
            String arg = shrunk.get(index);
            if (codePoints(arg) <= 1) {
                shrunk.set(index, "");
            } else if (arg.startsWith("[\"")) {
                // 入れ子のkey形式は途中で切らず、丸ごと「…」へ落とす（壊れたJSONを埋め込まない）。
                shrunk.set(index, "…");
            } else {
                boolean ellipsis = arg.endsWith("…");
                String core = ellipsis ? arg.substring(0, arg.offsetByCodePoints(0, codePoints(arg) - 1)) : arg;
                int keep = Math.max(0, codePoints(core) - excess - (ellipsis ? 0 : 1));
                if (keep >= codePoints(core)) {
                    keep = Math.max(0, codePoints(core) - 1);
                }
                shrunk.set(index, keep == 0 ? "…"
                        : core.substring(0, core.offsetByCodePoints(0, keep)) + "…");
            }
            serialized = serialize(shrunk);
        }
        if (serialized != null && codePoints(serialized) <= maxCodePoints) {
            return serialized;
        }
        // 引数を空にしても収まらない（key自体が長い）場合は、keyだけの形・それでも駄目なら単純切り詰め。
        String keyOnly = serialize(List.of(parts.get(0)));
        if (keyOnly != null && codePoints(keyOnly) <= maxCodePoints) {
            return keyOnly;
        }
        return truncatePlain(keyOnly != null ? keyOnly : parts.get(0), maxCodePoints);
    }

    /** 一番長い引数の位置。入れ子のkey形式は最後に回す（短いコード引数より先に切らない）。 */
    private static int longestArgumentIndex(List<String> parts) {
        int best = -1;
        int bestLength = 0;
        for (int i = 1; i < parts.size(); i++) {
            String arg = parts.get(i) == null ? "" : parts.get(i);
            int length = codePoints(arg);
            boolean nested = arg.startsWith("[\"");
            if (length > bestLength && !nested) {
                best = i;
                bestLength = length;
            }
        }
        if (best >= 0) {
            return best;
        }
        for (int i = 1; i < parts.size(); i++) {
            String arg = parts.get(i) == null ? "" : parts.get(i);
            if (arg.startsWith("[\"") && codePoints(arg) > 1) {
                return i;
            }
        }
        return -1;
    }

    private static String serialize(List<String> parts) {
        try {
            return OBJECT_MAPPER.writeValueAsString(parts);
        } catch (Exception e) {
            return null;
        }
    }

    private static int codePoints(String value) {
        return value.codePointCount(0, value.length());
    }

    /** 列幅（文字数）以内へcode point単位で切り、切った場合は末尾を「…」にする。代理対は割らない。 */
    private static String truncatePlain(String value, int maxCodePoints) {
        if (value == null || codePoints(value) <= maxCodePoints) {
            return value;
        }
        if (maxCodePoints <= 0) {
            return "";
        }
        return value.substring(0, value.offsetByCodePoints(0, maxCodePoints - 1)) + "…";
    }

    public static String resolve(String message, MessageSource messageSource, Locale locale,
                                 String unknownKeyText) {
        if (message == null || messageSource == null) {
            return message;
        }
        // #680: 旧い配布通知に残る内部用語（snapshot）は、保存済みの行も業務の言葉へ読み替える。
        if (LEGACY_MANAGEMENT_REPORT.equals(message)) {
            return messageSource.getMessage("notification.msg.MANAGEMENT_REPORT", null,
                    "月次管理レポートを確認できます（ダウンロード時に再認証が必要です）。", locale);
        }
        if (!message.startsWith("[")) {
            return message;
        }
        List<String> parts;
        try {
            parts = OBJECT_MAPPER.readValue(message, new TypeReference<List<String>>() {
            });
        } catch (Exception e) {
            // key形式（["…）の形をしているのに読めない保存値は、列幅で切り詰められて壊れたもの。
            // 生JSONを出さず unknownKeyText へ落とす（題名は種別の汎用題名へ落ちる）。
            // それ以外のJSON配列でない通常の文章はそのまま。
            return message.startsWith("[\"") ? unknownKeyText : message;
        }
        if (parts == null || parts.isEmpty() || parts.get(0) == null || parts.get(0).isBlank()) {
            return unknownKeyText;
        }
        String key = parts.get(0);
        Object[] args = parts.subList(1, parts.size()).toArray();
        // #751: 旧形式の36協定通知は rule ごとの文言keyへ読み替える（保存済みの行も内部コードを出さない）
        if ("notification.msg.FOLLOW_UP".equals(key) && parts.size() == 2 && parts.get(1) != null) {
            java.util.regex.Matcher legacy = LEGACY_OVERTIME_DETAIL.matcher(parts.get(1));
            if (legacy.matches() && OVERTIME_RULES.contains(legacy.group(1))) {
                key = "notification.msg.OVERTIME_COMPLIANCE." + legacy.group(1);
                args = legacy.group(2) == null || legacy.group(3) == null
                        ? new Object[0]
                        : new Object[]{legacy.group(2), legacy.group(3)};
            }
        }
        try {
            localizeDateTimeArguments(key, args, locale);
            localizeCodeArguments(key, args, messageSource, locale);
            localizeNestedKeyArguments(key, args, messageSource, locale);
            String translated = messageSource.getMessage(key, args, UNRESOLVED, locale);
            // 本番は use-code-as-default-message のため、欠落keyでは既定値でなくkey名自体が返る
            return UNRESOLVED.equals(translated) || key.equals(translated) ? unknownKeyText : translated;
        } catch (RuntimeException e) {
            // 引数の数が文言と合わない保存値でも、通知の表示・送信自体は落とさない
            return unknownKeyText;
        }
    }

    /**
     * 引数自体が文言keyのもの（#1230。コンプライアンス期限通知の指摘名・抵触日の種類）。
     * 発行側は日本語の表示名でなくkeyを保存し、表示時に閲覧者の言語で解決する。
     */
    private static final Map<String, java.util.Set<Integer>> NESTED_KEY_ARGUMENTS = Map.of(
            "compliance.deadline.notification.message", java.util.Set.of(1),
            "compliance.deadline.limitation.message", java.util.Set.of(1),
            "compliance.deadline.limitation.overdueMessage", java.util.Set.of(1));

    private static void localizeNestedKeyArguments(String key, Object[] args,
                                                   MessageSource messageSource, Locale locale) {
        // 引数自体がkey形式（例: 期限なし）のものも、表示言語で解決してから埋め込む。
        for (int i = 0; i < args.length; i++) {
            if (args[i] instanceof String nested && nested.startsWith("[\"notification.")) {
                args[i] = resolve(nested, messageSource, locale, nested);
            }
        }
        java.util.Set<Integer> indexes = NESTED_KEY_ARGUMENTS.get(key);
        if (indexes == null) {
            return;
        }
        for (int index : indexes) {
            if (index < args.length && args[index] instanceof String nestedKey
                    && nestedKey.startsWith("compliance.deadline.")) {
                String label = messageSource.getMessage(nestedKey, null, UNRESOLVED, locale);
                if (!UNRESOLVED.equals(label) && !nestedKey.equals(label)) {
                    args[index] = label;
                }
            }
        }
    }

    /**
     * 面談通知の日時はISO形式（{@code 2027-02-08T10:00}）で保存し、
     * 表示時に閲覧者の言語の日付表記へ直す（#1391）。
     * 旧形式（日本語で保存済み）は引数でないためそのまま出る。
     */
    private static final java.util.Set<String> DATE_TIME_ARGUMENT_KEYS = java.util.Set.of(
            "notification.msg.INTERVIEW", "notification.msg.INTERVIEW_REMINDER");

    private static void localizeDateTimeArguments(String key, Object[] args, Locale locale) {
        if (!DATE_TIME_ARGUMENT_KEYS.contains(key) || args.length == 0
                || !(args[0] instanceof String value)) {
            return;
        }
        try {
            java.time.LocalDateTime dateTime = java.time.LocalDateTime.parse(value);
            Locale effective = locale == null ? Locale.JAPANESE : locale;
            String pattern = switch (effective.getLanguage()) {
                case "en" -> "EEE, MMM d HH:mm";
                case "zh" -> "M月d日（EEE）HH:mm";
                case "ko" -> "M월 d일 (EEE) HH:mm";
                default -> "M月d日（EEE）HH:mm";
            };
            args[0] = dateTime.format(
                    java.time.format.DateTimeFormatter.ofPattern(pattern, effective));
        } catch (RuntimeException e) {
            // 日時として読めない保存値はそのまま出す（表示を落とさない）。
        }
    }

    private static void localizeCodeArguments(String key, Object[] args,
                                              MessageSource messageSource, Locale locale) {
        Map<Integer, String> prefixes = CODE_ARGUMENT_LABEL_PREFIXES.get(key);
        if (prefixes == null) {
            return;
        }
        prefixes.forEach((index, prefix) -> {
            if (index < args.length && args[index] instanceof String saved && !saved.isBlank()) {
                String code = "changeRequest.type.".equals(prefix)
                        ? LEGACY_CHANGE_REQUEST_TARGETS.getOrDefault(saved, saved) : saved;
                // 未定義のコードは設定の確認に必要なため、コードのまま残す。
                String label = messageSource.getMessage(prefix + code, null, code, locale);
                args[index] = (prefix + code).equals(label) ? code : label;
            }
        });
    }
}
