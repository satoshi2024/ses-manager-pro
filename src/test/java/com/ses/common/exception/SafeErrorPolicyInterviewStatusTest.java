package com.ses.common.exception;

import org.junit.jupiter.api.Test;
import org.springframework.context.MessageSource;
import org.springframework.context.support.ResourceBundleMessageSource;

import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** #1317: 面談の状態遷移拒否に内部の状態名（DONE 等）を出さない。 */
class SafeErrorPolicyInterviewStatusTest {

    private static MessageSource bundledMessageSource() {
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasename("messages");
        source.setDefaultEncoding("UTF-8");
        source.setFallbackToSystemLocale(false);
        source.setUseCodeAsDefaultMessage(true);
        return source;
    }

    @Test
    void 状態名は画面と同じ業務の言葉になる() {
        String ja = SafeErrorPolicy.resolveBusinessMessage(
                BusinessException.of(400, "error.interview.invalidTransition", "DONE", "CANCELLED"),
                bundledMessageSource(), Locale.JAPANESE);
        assertEquals("状態を 実施済 から 取消 へ変更できません", ja);

        String reschedule = SafeErrorPolicy.resolveBusinessMessage(
                BusinessException.of(400, "error.interview.invalidTransition", "DONE", "RESCHEDULE"),
                bundledMessageSource(), Locale.JAPANESE);
        assertEquals("状態を 実施済 から 日時を変更 へ変更できません", reschedule);

        String en = SafeErrorPolicy.resolveBusinessMessage(
                BusinessException.of(400, "error.interview.invalidTransition", "CANCELLED", "CONFIRMED"),
                bundledMessageSource(), Locale.ENGLISH);
        assertEquals("Cannot change status from Cancelled to Confirmed", en);
    }

    @Test
    void メール種類と状態の食い違いも業務の言葉になる() {
        // #1388。台帳（SafeErrorPolicyArgumentLedgerTest）にも登録済み。
        String ja = SafeErrorPolicy.resolveBusinessMessage(
                BusinessException.of(400, "error.interview.mailKindStatusMismatch",
                        "CONFIRMED", "CANCEL"),
                bundledMessageSource(), Locale.JAPANESE);
        org.junit.jupiter.api.Assertions.assertTrue(
                ja.contains("確定") && ja.contains("面談取消"), ja);
        org.junit.jupiter.api.Assertions.assertFalse(
                ja.contains("CONFIRMED") || ja.contains("CANCEL"), ja);

        String unknown = SafeErrorPolicy.resolveBusinessMessage(
                BusinessException.of(400, "error.interview.mailKindStatusMismatch",
                        "user@example.com", "INVITE"),
                bundledMessageSource(), Locale.JAPANESE);
        assertFalse(unknown.contains("user@example.com"), unknown);
    }

    @Test
    void 未知のcodeは生の文字列を出さない() {
        String message = SafeErrorPolicy.resolveBusinessMessage(
                BusinessException.of(400, "error.interview.invalidTransition",
                        "user@example.com", "DONE"),
                bundledMessageSource(), Locale.JAPANESE);
        assertFalse(message.contains("user@example.com"), message);
        assertFalse(message.contains("DONE"), message);
    }
}
