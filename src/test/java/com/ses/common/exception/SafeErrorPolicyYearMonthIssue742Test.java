package com.ses.common.exception;

import org.junit.jupiter.api.Test;
import org.springframework.context.support.ResourceBundleMessageSource;

import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #742 対象月（yyyy-MM）が「入力値」に置き換わる問題と、#740 締め済み月の文言の回帰テスト。 */
class SafeErrorPolicyYearMonthIssue742Test {

    private static String resolve(BusinessException e, Locale locale) {
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasename("messages");
        source.setDefaultEncoding("UTF-8");
        source.setFallbackToSystemLocale(false);
        source.setUseCodeAsDefaultMessage(true);
        return SafeErrorPolicy.resolveBusinessMessage(e, source, locale);
    }

    @Test
    void 解約拒否の対象月が表示される() {
        String message = resolve(BusinessException.of(
                "error.contract.cancelHasSettledMonths", "2026-12"), Locale.JAPANESE);
        assertTrue(message.contains("対象月: 2026-12"), message);
        assertFalse(message.contains("入力値"), message);
    }

    @Test
    void 対象月の一覧も表示される() {
        String message = resolve(BusinessException.of(
                "error.contract.cancelHasSettledMonths", "2026-11, 2026-12"), Locale.JAPANESE);
        assertTrue(message.contains("対象月: 2026-11, 2026-12"), message);
    }

    @Test
    void 月の形でない値は従来どおり入力値に置き換わる() {
        for (String bad : new String[]{"2026-13", "2026-00", "2026-12, evil@example.com",
                "2026-12 ", " 2026-12", "202612", "2026-12-01"}) {
            String message = resolve(BusinessException.of(
                    "error.contract.cancelHasSettledMonths", bad), Locale.JAPANESE);
            assertTrue(message.contains("対象月: 入力値"), bad + " -> " + message);
            assertFalse(message.contains(bad), bad);
        }
    }

    @Test
    void 締め済みの月の文言が汎用文言にならない() {
        assertEquals("締め済みの月は変更できません。締めを解除してから操作してください",
                resolve(BusinessException.of(400, "error.closing.hardLocked"), Locale.JAPANESE));
        String en = resolve(BusinessException.of(400, "error.closing.hardLocked"), Locale.ENGLISH);
        assertTrue(en.contains("closed month"), en);
    }
}
