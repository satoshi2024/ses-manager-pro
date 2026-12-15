package com.ses.common.exception;

import org.junit.jupiter.api.Test;
import org.springframework.context.support.ResourceBundleMessageSource;

import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #672 取込CSVの列名・行番号・列数だけを通し、PII形・制御文字・長文字列は伏せる。 */
class SafeErrorPolicyImportCsvIssue672Test {

    private static String resolve(BusinessException e) {
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasename("messages");
        source.setDefaultEncoding("UTF-8");
        source.setFallbackToSystemLocale(false);
        source.setUseCodeAsDefaultMessage(true);
        return SafeErrorPolicy.resolveBusinessMessage(e, source, Locale.JAPANESE);
    }

    @Test
    void 列名と行番号と列数が表示される() {
        assertTrue(resolve(BusinessException.of(400, "error.import.csv.unknownHeader", "unknownColumn"))
                .contains("unknownColumn"));
        assertTrue(resolve(BusinessException.of(400, "error.import.csv.missingRequiredHeader", "externalKey"))
                .contains("externalKey"));
        assertTrue(resolve(BusinessException.of(400, "error.import.csv.duplicateHeader", "companyName"))
                .contains("companyName"));
        assertTrue(resolve(BusinessException.of(400, "error.import.csv.columnCountMismatch", "2"))
                .startsWith("2行目"));
        assertTrue(resolve(BusinessException.of(400, "error.import.csv.structure", "17")).startsWith("17行目"));
        String mapping = resolve(BusinessException.of(409, "error.import.mappingHeaderMismatch", "3", "5"));
        assertTrue(mapping.contains("3列") && mapping.contains("5列"), mapping);
        // 日本語の見出しも通す
        assertTrue(resolve(BusinessException.of(400, "error.import.csv.unknownHeader", "会社名（正式）"))
                .contains("会社名（正式）"));
    }

    @Test
    void PII形や制御文字や長すぎる列名は入力値に倒す() {
        for (String bad : new String[]{"user@example.com", "09012345678", "口座12345678",
                "a\nb", "a\u0000b", "<script>", "x".repeat(65), ""}) {
            String message = resolve(BusinessException.of(400, "error.import.csv.unknownHeader", bad));
            assertTrue(message.contains("入力値"), bad + " -> " + message);
            if (!bad.isEmpty()) {
                assertFalse(message.contains(bad), bad);
            }
        }
    }

    @Test
    void 行番号keyに数字以外は通さない() {
        String message = resolve(BusinessException.of(400, "error.import.csv.columnCountMismatch",
                "user@example.com"));
        assertTrue(message.startsWith("入力値行目"), message);
        // 他のkeyでは列名の形でも通さない
        assertFalse(resolve(BusinessException.of(409, "error.order.notEditable", "unknownColumn"))
                .contains("unknownColumn"));
    }
}
