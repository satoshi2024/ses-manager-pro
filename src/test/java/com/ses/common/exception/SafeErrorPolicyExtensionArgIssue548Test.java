package com.ses.common.exception;

import com.ses.common.enums.FileKind;
import org.junit.jupiter.api.Test;
import org.springframework.context.MessageSource;
import org.springframework.context.support.ResourceBundleMessageSource;

import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** #548 許可外拡張子のエラーで許可拡張子の一覧が「入力値」に置き換わる問題の回帰テスト。 */
class SafeErrorPolicyExtensionArgIssue548Test {

    private static MessageSource bundledMessageSource() {
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasename("messages");
        source.setDefaultEncoding("UTF-8");
        source.setFallbackToSystemLocale(false);
        source.setUseCodeAsDefaultMessage(true);
        return source;
    }

    private static String resolve(BusinessException exception, Locale locale) {
        return SafeErrorPolicy.resolveBusinessMessage(exception, bundledMessageSource(), locale);
    }

    @Test
    void スキルシートの許可拡張子が宣言順で表示される() {
        BusinessException e = BusinessException.of("error.file.extensionInvalid",
                FileKind.SKILL_SHEET.allowedExtensionsLabel());
        assertEquals("許可されていない拡張子です（許可: pdf, xlsx, xls, docx）", resolve(e, Locale.JAPANESE));
        assertEquals("Extension not allowed (Allowed: pdf, xlsx, xls, docx)", resolve(e, Locale.ENGLISH));
    }

    @Test
    void 経費の領収書の許可拡張子も表示される() {
        BusinessException e = BusinessException.of(400, "error.file.extensionInvalid",
                SafeErrorPolicy.RECEIPT_EXTENSIONS_LABEL);
        assertEquals("許可されていない拡張子です（許可: pdf, png, jpg, jpeg）", resolve(e, Locale.JAPANESE));
    }

    @Test
    void 既知の許可拡張子でない文字列は従来どおり入力値に置き換わる() {
        String message = resolve(BusinessException.of("error.file.extensionInvalid", "user@example.com"),
                Locale.JAPANESE);
        assertEquals("許可されていない拡張子です（許可: 入力値）", message);
        assertFalse(message.contains("user@example.com"));
    }

    @Test
    void 他のkeyでは許可拡張子の形をした文字列も通さない() {
        String message = resolve(BusinessException.of(409, "error.order.notEditable",
                FileKind.SKILL_SHEET.allowedExtensionsLabel()), Locale.JAPANESE);
        assertFalse(message.contains("xlsx"));
    }
}
