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
        // #1230: 題名が種別で決まる通知は、保存済みの日本語題名も閲覧者の言語へ読み替える
        assertEquals("Approval request received",
                NotificationMessageText.resolveTitle("APPROVAL_REQUESTED",
                        "承認申請が届きました", source, Locale.ENGLISH, "承認申請が届きました"));
        assertEquals("承認申請が届きました",
                NotificationMessageText.resolveTitle("APPROVAL_REQUESTED",
                        "承認申請が届きました", source, Locale.JAPANESE, "承認申請が届きました"));
        assertEquals(null, NotificationMessageText.resolveTitle(
                "DISPATCH_MARGIN_UNCONFIRMED", null, source, Locale.JAPANESE, null));
    }

    /**
     * #1230: 題名は種別の汎用題名で4言語に解決される。個別情報を含む旧い題名は
     * 日本語画面では保存値を残し、他の言語では汎用題名へ読み替える。
     */
    @Test
    void 題名は種別ごとに4言語で解決される_1230() {
        MessageSource source = messageSource();
        assertEquals("タスクが割り当てられました", NotificationMessageText.resolveTitle(
                "TASK_ASSIGNED", "タスクが割り当てられました", source, Locale.JAPANESE, "x"));
        assertEquals("Task assigned", NotificationMessageText.resolveTitle(
                "TASK_ASSIGNED", "タスクが割り当てられました", source, Locale.ENGLISH, "x"));
        assertEquals("已分配任务", NotificationMessageText.resolveTitle(
                "TASK_ASSIGNED", "タスクが割り当てられました", source, Locale.SIMPLIFIED_CHINESE, "x"));
        assertEquals("작업이 할당되었습니다", NotificationMessageText.resolveTitle(
                "TASK_ASSIGNED", "タスクが割り当てられました", source, Locale.KOREAN, "x"));
        // 個別情報を含む旧題名: 日本語は保存値のまま、英語は汎用題名
        String legacy = "【緊急: 資産紛失インシデント】資産「PC-1」の紛失が報告されました";
        assertEquals(legacy, NotificationMessageText.resolveTitle(
                "ASSET_LOST_INCIDENT", legacy, source, Locale.JAPANESE, legacy));
        assertEquals("Lost asset incident", NotificationMessageText.resolveTitle(
                "ASSET_LOST_INCIDENT", legacy, source, Locale.ENGLISH, legacy));
        // key形式の題名は個別情報ごと訳せる
        String keyTitle = NotificationMessageText.keyForm(
                "notification.msg.ASSET_LOST_INCIDENT.title", "PC-1");
        assertEquals("[Urgent: lost asset incident] Loss of asset \"PC-1\" was reported",
                NotificationMessageText.resolveTitle("ASSET_LOST_INCIDENT", keyTitle, source, Locale.ENGLISH, "x"));
        // 汎用題名が無い種別は保存値のまま
        assertEquals("何か", NotificationMessageText.resolveTitle(
                "UNKNOWN_TYPE_XYZ", "何か", source, Locale.ENGLISH, "何か"));
    }

    /** #1230: 日本語文で保存していた本文の種類が、key形式で4言語に解決される。 */
    @Test
    void 日本語保存だった本文が4言語で解決される_1230() {
        MessageSource source = messageSource();
        // 承認ルート設定不足: 申請種別コードは表示名へ写る
        String gap = NotificationMessageText.keyForm("notification.msg.APPROVAL_CONFIG_GAP", "bp_bank_account.change");
        assertEquals("「BP口座情報の変更」の承認ルートまたは承認者が解決できませんでした。設定を確認してください。",
                NotificationMessageText.resolve(gap, source, Locale.JAPANESE, gap));
        String gapEn = NotificationMessageText.resolve(gap, source, Locale.ENGLISH, gap);
        assertFalse(gapEn.contains("bp_bank_account"), gapEn);
        assertFalse(gapEn.contains("承認"), gapEn);
        // 資産紛失・手続き完了・二者確認・ポータル問い合わせ・タスク
        String[][] cases = {
                {"notification.msg.ASSET_LOST_INCIDENT", "PC-1", "山田"},
                {"notification.msg.CASE_COMPLETED", "入社手続き", "LC-1"},
                {"notification.msg.DUAL_CONFIRMATION_PENDING", "LC-1", "書類確認"},
                {"notification.msg.DUAL_CONFIRMATION_CONFIRMED", "LC-1", "書類確認"},
                {"notification.msg.DUAL_CONFIRMATION_REJECTED", "LC-1", "書類確認"},
                {"notification.msg.PORTAL_INVOICE_INQUIRY", "INV-1"},
                {"notification.msg.TASK_ASSIGNED", "資料作成"},
                {"notification.msg.TASK_COMPLETED", "資料作成"},
        };
        for (String[] c : cases) {
            String stored = NotificationMessageText.keyForm(c[0], (Object[]) java.util.Arrays.copyOfRange(c, 1, c.length));
            for (Locale locale : LOCALES) {
                String text = NotificationMessageText.resolve(stored, source, locale, stored);
                assertFalse(text.contains("notification.msg"), locale + " " + c[0] + ": " + text);
                assertFalse(text.equals(stored), locale + " " + c[0]);
            }
            String en = NotificationMessageText.resolve(stored, source, Locale.ENGLISH, stored);
            assertFalse(en.contains("が"), c[0] + ": " + en);
        }
        // アカウント安全（securityNotice key）もkey形式で解決される
        String security = NotificationMessageText.keyForm("securityNotice.recoveryCodeUsed.message", 3);
        for (Locale locale : LOCALES) {
            String text = NotificationMessageText.resolve(security, source, locale, security);
            assertFalse(text.contains("securityNotice"), locale + ": " + text);
            assertTrue(text.contains("3"), locale + ": " + text);
        }
        // コンプライアンス期限: 指摘名の文言key引数も表示言語で解決される
        String compliance = NotificationMessageText.keyForm("compliance.deadline.notification.message",
                "C-1", "compliance.deadline.label.unknown", 30, "2027-01-31");
        String complianceEn = NotificationMessageText.resolve(compliance, source, Locale.ENGLISH, compliance);
        assertFalse(complianceEn.contains("compliance.deadline"), complianceEn);
        assertTrue(complianceEn.contains("C-1") && complianceEn.contains("30"), complianceEn);
        String complianceJa = NotificationMessageText.resolve(compliance, source, Locale.JAPANESE, compliance);
        assertTrue(complianceJa.contains("コンプライアンス指摘の期限"), complianceJa);
    }

    /**
     * 自review P2: key形式が列幅（題名200・本文500）を超えても、JSONを壊さず引数側を
     * 「…」で切り詰める。壊れた保存値が残っていても生JSONは出さない。
     */
    @Test
    void key形式は列幅へ引数側を切り詰めて収める() {
        MessageSource source = messageSource();
        String longTask = "あ".repeat(300);
        String title = NotificationMessageText.keyForm("notification.msg.ASSET_LOST_INCIDENT.title", longTask);
        String truncatedTitle = NotificationMessageText.truncateForColumn(title, 200);
        assertTrue(truncatedTitle.codePointCount(0, truncatedTitle.length()) <= 200, truncatedTitle);
        assertTrue(truncatedTitle.endsWith("\"]"), truncatedTitle);
        String resolvedTitle = NotificationMessageText.resolveTitle(
                "ASSET_LOST_INCIDENT", truncatedTitle, source, Locale.JAPANESE, "x");
        assertFalse(resolvedTitle.contains("notification.msg"), resolvedTitle);
        assertTrue(resolvedTitle.contains("…"), resolvedTitle);

        String message = NotificationMessageText.keyForm("notification.msg.TASK_ASSIGNED", "い".repeat(600));
        String truncatedMessage = NotificationMessageText.truncateForColumn(message, 500);
        assertTrue(truncatedMessage.codePointCount(0, truncatedMessage.length()) <= 500, truncatedMessage);
        String resolvedMessage = NotificationMessageText.resolve(
                truncatedMessage, source, Locale.JAPANESE, "x");
        assertFalse(resolvedMessage.contains("notification.msg"), resolvedMessage);
        assertTrue(resolvedMessage.contains("…"), resolvedMessage);

        // 短い引数（コード等）は残し、長い引数だけを切る。代理対も割らない。
        String mixed = NotificationMessageText.keyForm(
                "notification.msg.APPROVAL_CONFIG_GAP", "bp_bank_account.change");
        assertEquals(mixed, NotificationMessageText.truncateForColumn(mixed, 500));
        String emoji = NotificationMessageText.keyForm("notification.msg.TASK_ASSIGNED", "😀".repeat(300));
        String truncatedEmoji = NotificationMessageText.truncateForColumn(emoji, 200);
        assertTrue(truncatedEmoji.codePointCount(0, truncatedEmoji.length()) <= 200, truncatedEmoji);
        assertFalse(NotificationMessageText.resolve(truncatedEmoji, source, Locale.JAPANESE, "x")
                .contains("notification.msg"));

        // 通常の文章は従来どおり末尾「…」で切り詰める。
        assertEquals("あ".repeat(199) + "…",
                NotificationMessageText.truncateForColumn("あ".repeat(300), 200));
        assertEquals(null, NotificationMessageText.truncateForColumn(null, 200));
    }

    @Test
    void 壊れたkey形式は生JSONを出さず汎用題名へ落ちる() {
        MessageSource source = messageSource();
        // 列幅で単純切り詰めされて壊れた保存値（末尾が欠けたJSON）。
        String broken = "[\"notification.msg.ASSET_LOST_INCIDENT.title\",\"" + "あ".repeat(150);
        assertEquals("汎用", NotificationMessageText.resolve(broken, source, Locale.JAPANESE, "汎用"));
        String title = NotificationMessageText.resolveTitle(
                "ASSET_LOST_INCIDENT", broken, source, Locale.JAPANESE, "汎用");
        assertFalse(title.contains("notification.msg"), title);
        assertFalse(title.startsWith("["), title);
        // key形式でない通常の文章は従来どおりそのまま。
        assertEquals("[重要] 確認してください",
                NotificationMessageText.resolve("[重要] 確認してください", source, Locale.JAPANESE, "汎用"));
    }

    @Test
    void 面談通知の本文と日付は4言語で解決される() {
        // #1391: 本文は文言key＋ISO日時の形で保存し、表示時に言語ごとの日付表記にする。
        MessageSource source = messageSource();
        String stored = NotificationMessageText.keyForm(
                "notification.msg.INTERVIEW_REMINDER", "2027-02-08T10:00");
        assertEquals("面談が近づいています: 2月8日（月）10:00",
                NotificationMessageText.resolve(stored, source, Locale.JAPANESE, stored));
        String english = NotificationMessageText.resolve(stored, source, Locale.ENGLISH, stored);
        assertTrue(english.startsWith("Upcoming interview: "), english);
        assertTrue(english.contains("Feb 8"), english);
        assertFalse(english.contains("面談"), english);
        for (Locale locale : LOCALES) {
            String text = NotificationMessageText.resolve(stored, source, locale, stored);
            assertFalse(text.contains("notification.msg"), locale + ": " + text);
            assertFalse(text.contains("2027-02-08T"), locale + ": " + text);
        }
        String oneOnOne = NotificationMessageText.keyForm("notification.msg.ONE_ON_ONE_UPDATED");
        assertFalse(NotificationMessageText.resolve(oneOnOne, source, Locale.ENGLISH, oneOnOne)
                .contains("状態"), "1on1本文も英語で出る");
    }

    /** #1880: 変更申請の反映は、対象の名前も読む人の言語で出す。以前に日本語で保存した分も同じ。 */
    @Test
    void 変更申請の反映は対象の名前も読む人の言語になる() {
        MessageSource source = messageSource();
        for (String[] target : new String[][]{{"profile", "プロフィール"}, {"skill", "スキル"}, {"career", "職務経歴"}}) {
            for (Locale locale : LOCALES) {
                String name = source.getMessage("changeRequest.type." + target[0], null, locale);
                for (String saved : target) {
                    String stored = "[\"notification.msg.CHANGE_REQUEST_APPLIED\", \"" + saved + "\"]";
                    String text = NotificationMessageText.resolve(stored, source, locale, stored);
                    assertTrue(text.contains(name), locale + ": " + text);
                    if (!Locale.JAPANESE.equals(locale)) {
                        assertFalse(text.contains(target[1]), locale + ": " + text);
                    }
                }
            }
        }
    }
}
