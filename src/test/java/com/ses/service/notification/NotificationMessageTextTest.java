package com.ses.service.notification;

import org.junit.jupiter.api.Test;
import org.springframework.context.MessageSource;
import org.springframework.context.support.ResourceBundleMessageSource;

import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #751: 36協定通知の本文は rule ごとの文言keyで4言語に解決され、内部コードを出さない。
 * 保存済みの旧形式（FOLLOW_UP + 内部コード）も表示時に読み替える。
 */
class NotificationMessageTextTest {

    private static final List<Locale> LOCALES = List.of(
            Locale.JAPANESE, Locale.ENGLISH, Locale.KOREAN, Locale.SIMPLIFIED_CHINESE);

    private static MessageSource messageSource() {
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasename("messages");
        source.setDefaultEncoding("UTF-8");
        source.setFallbackToSystemLocale(false);
        source.setUseCodeAsDefaultMessage(true);
        return source;
    }

    @Test
    void 判定不能の通知は4言語とも内部コードを出さない() {
        MessageSource source = messageSource();
        String stored = "[\"notification.msg.OVERTIME_COMPLIANCE.APPLICABILITY_UNKNOWN\"]";
        for (Locale locale : LOCALES) {
            String text = NotificationMessageText.resolve(stored, source, locale, stored);
            assertFalse(text.contains("APPLICABILITY_UNKNOWN"), locale + ": " + text);
            assertFalse(text.contains("notification.msg"), locale + ": " + text);
            assertTrue(text.contains("36"), locale + ": " + text);
        }
        assertEquals("36協定の適用対象かどうかが未確認のため、時間外労働の上限を判定できません。適用区分を確認してください",
                NotificationMessageText.resolve(stored, source, Locale.JAPANESE, stored));
    }

    @Test
    void 超過の通知は実績と上限を単位付きで4言語に解決される() {
        MessageSource source = messageSource();
        String stored = "[\"notification.msg.OVERTIME_COMPLIANCE.RULE1_MONTH_NORMAL\", \"2701\", \"2700\"]";
        for (Locale locale : LOCALES) {
            String text = NotificationMessageText.resolve(stored, source, locale, stored);
            assertFalse(text.contains("RULE1"), locale + ": " + text);
            assertFalse(text.contains("actual="), locale + ": " + text);
            assertTrue(text.contains("2701") && text.contains("2700"), locale + ": " + text);
        }
        assertEquals("月の時間外労働が上限を超えています（実績 2701分、上限 2700分）",
                NotificationMessageText.resolve(stored, source, Locale.JAPANESE, stored));

        // RULE6 は分数でなく回数
        String count = "[\"notification.msg.OVERTIME_COMPLIANCE.RULE6_EXCEED_MONTH_COUNT\", \"7\", \"6\"]";
        assertEquals("月の時間外労働が上限を超えた月数が、協定年度の上限を超えています（実績 7回、上限 6回）",
                NotificationMessageText.resolve(count, source, Locale.JAPANESE, count));
    }

    @Test
    void 全ruleの文言keyが4言語で解決される() {
        MessageSource source = messageSource();
        List<String> indeterminate = List.of(
                "APPLICABILITY_UNKNOWN", "AGREEMENT_MISSING", "HISTORY_INSUFFICIENT");
        List<String> violations = List.of(
                "RULE1_MONTH_NORMAL", "RULE2_YEAR_NORMAL", "RULE3_YEAR_SPECIAL", "RULE4_MONTH_TOTAL",
                "RULE5_MULTI_MONTH_AVERAGE", "RULE6_EXCEED_MONTH_COUNT");
        for (String rule : indeterminate) {
            String stored = "[\"notification.msg.OVERTIME_COMPLIANCE." + rule + "\"]";
            for (Locale locale : LOCALES) {
                String text = NotificationMessageText.resolve(stored, source, locale, stored);
                assertFalse(text.contains(rule), locale + " " + rule + ": " + text);
                assertFalse(text.contains("notification.msg"), locale + " " + rule + ": " + text);
            }
        }
        for (String rule : violations) {
            String stored = "[\"notification.msg.OVERTIME_COMPLIANCE." + rule + "\", \"10\", \"9\"]";
            for (Locale locale : LOCALES) {
                String text = NotificationMessageText.resolve(stored, source, locale, stored);
                assertFalse(text.contains(rule), locale + " " + rule + ": " + text);
                assertTrue(text.contains("10") && text.contains("9"), locale + " " + rule + ": " + text);
            }
        }
    }

    @Test
    void 保存済みの旧形式も表示時に文言へ読み替えられる() {
        MessageSource source = messageSource();
        String legacyIndeterminate = "[\"notification.msg.FOLLOW_UP\", \"APPLICABILITY_UNKNOWN(判定不能)\"]";
        assertEquals("36協定の適用対象かどうかが未確認のため、時間外労働の上限を判定できません。適用区分を確認してください",
                NotificationMessageText.resolve(legacyIndeterminate, source, Locale.JAPANESE, legacyIndeterminate));

        String legacyViolation = "[\"notification.msg.FOLLOW_UP\", \"RULE1_MONTH_NORMAL(超過) actual=2701 limit=2700\"]";
        String text = NotificationMessageText.resolve(legacyViolation, source, Locale.ENGLISH, legacyViolation);
        assertFalse(text.contains("RULE1"), text);
        assertFalse(text.contains("actual="), text);
        assertTrue(text.contains("2701") && text.contains("2700"), text);

        // 36協定でない FOLLOW_UP の自由文は従来どおりそのまま出す
        String freeText = "[\"notification.msg.FOLLOW_UP\", \"担当者フォロー\"]";
        assertEquals("担当者フォロー",
                NotificationMessageText.resolve(freeText, source, Locale.JAPANESE, freeText));
    }

    /**
     * #1215: 派遣お知らせの題名はkey形式で保存され、表示時に閲覧者の言語で解決される。
     * 生成時の言語で解決して保存していた頃は、日本語画面でも英語の題名が出ていた。
     */
    @Test
    void 派遣お知らせの題名は4言語で表示時に解決される() {
        MessageSource source = messageSource();
        assertEquals("マージン率等の情報提供が未確定です",
                NotificationMessageText.resolveTitle("DISPATCH_MARGIN_UNCONFIRMED",
                        "[\"dispatchMargin.notify.title\"]", source, Locale.JAPANESE, "x"));
        assertEquals("Margin rate disclosure not finalized",
                NotificationMessageText.resolveTitle("DISPATCH_MARGIN_UNCONFIRMED",
                        "[\"dispatchMargin.notify.title\"]", source, Locale.ENGLISH, "x"));
        assertEquals("사업 보고 기한 알림",
                NotificationMessageText.resolveTitle("DISPATCH_REPORT_DEADLINE",
                        "[\"dispatchReport.notify.title\"]", source, Locale.KOREAN, "x"));
        assertEquals("事业报告期限通知",
                NotificationMessageText.resolveTitle("DISPATCH_REPORT_DEADLINE",
                        "[\"dispatchReport.notify.title\"]", source, Locale.SIMPLIFIED_CHINESE, "x"));
        for (Locale locale : LOCALES) {
            String title = NotificationMessageText.resolveTitle("DISPATCH_MARGIN_UNCONFIRMED",
                    "[\"dispatchMargin.notify.title\"]", source, locale, "x");
            assertFalse(title.contains("dispatchMargin"), locale + ": " + title);
        }
    }

    /** #1215: 保存済みの旧い英語題名も、種別からkeyが決まるため表示言語へ読み替えられる。 */
    @Test
    void 保存済みの英語題名も表示言語へ読み替えられる() {
        MessageSource source = messageSource();
        assertEquals("マージン率等の情報提供が未確定です",
                NotificationMessageText.resolveTitle("DISPATCH_MARGIN_UNCONFIRMED",
                        "Margin rate disclosure not finalized", source, Locale.JAPANESE,
                        "Margin rate disclosure not finalized"));
        assertEquals("事業報告の期限のお知らせ",
                NotificationMessageText.resolveTitle("DISPATCH_REPORT_DEADLINE",
                        "Annual report deadline notice", source, Locale.JAPANESE,
                        "Annual report deadline notice"));
        // 題名keyが種別で決まらない通知の通常の題名は従来どおりそのまま
        assertEquals("承認申請が届きました",
                NotificationMessageText.resolveTitle("APPROVAL_REQUESTED",
                        "承認申請が届きました", source, Locale.ENGLISH, "承認申請が届きました"));
        assertEquals(null, NotificationMessageText.resolveTitle(
                "DISPATCH_MARGIN_UNCONFIRMED", null, source, Locale.JAPANESE, null));
    }
}
