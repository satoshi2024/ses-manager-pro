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
 *   <li>通常の文章・JSONとして読めない本文はそのまま返す。</li>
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
                    "notification.msg.APPROVAL_SLA_ESCALATED.withType", Map.of(3, "approval.requestType."));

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
            "DISPATCH_REPORT_DEADLINE", "dispatchReport.notify.title");

    /**
     * 保存済み通知の題名を表示文言へ解決する。本文と同じ規則（key形式は閲覧者の言語で解決、
     * 通常の文章はそのまま）に加え、題名keyが種別で決まる通知は旧い保存値も読み替える。
     */
    public static String resolveTitle(String type, String title, MessageSource messageSource,
                                      Locale locale, String unknownKeyText) {
        if (title == null || messageSource == null) {
            return title;
        }
        String titleKey = type == null ? null : TITLE_KEYS_BY_TYPE.get(type);
        if (titleKey != null) {
            String translated = messageSource.getMessage(titleKey, null, UNRESOLVED, locale);
            if (!UNRESOLVED.equals(translated) && !titleKey.equals(translated)) {
                return translated;
            }
        }
        return resolve(title, messageSource, locale, unknownKeyText);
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
            // JSON配列でない通常の文章はそのまま
            return message;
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
            localizeCodeArguments(key, args, messageSource, locale);
            String translated = messageSource.getMessage(key, args, UNRESOLVED, locale);
            // 本番は use-code-as-default-message のため、欠落keyでは既定値でなくkey名自体が返る
            return UNRESOLVED.equals(translated) || key.equals(translated) ? unknownKeyText : translated;
        } catch (RuntimeException e) {
            // 引数の数が文言と合わない保存値でも、通知の表示・送信自体は落とさない
            return unknownKeyText;
        }
    }

    private static void localizeCodeArguments(String key, Object[] args,
                                              MessageSource messageSource, Locale locale) {
        Map<Integer, String> prefixes = CODE_ARGUMENT_LABEL_PREFIXES.get(key);
        if (prefixes == null) {
            return;
        }
        prefixes.forEach((index, prefix) -> {
            if (index < args.length && args[index] instanceof String code && !code.isBlank()) {
                // 未定義のコードは設定の確認に必要なため、コードのまま残す。
                String label = messageSource.getMessage(prefix + code, null, code, locale);
                args[index] = (prefix + code).equals(label) ? code : label;
            }
        });
    }
}
