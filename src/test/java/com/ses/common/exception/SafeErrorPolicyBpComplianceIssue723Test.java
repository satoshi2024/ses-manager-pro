package com.ses.common.exception;

import org.junit.jupiter.api.Test;
import org.springframework.context.support.ResourceBundleMessageSource;

import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #723 BP発注コンプライアンス拒否の文言は messages のキーで返し、不足項目は
 * finding code から利用者の言語の項目名へ解決する。未知の文字列は通さない。
 */
class SafeErrorPolicyBpComplianceIssue723Test {

    private static String resolve(BusinessException e, Locale locale) {
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasename("messages");
        source.setDefaultEncoding("UTF-8");
        source.setFallbackToSystemLocale(false);
        source.setUseCodeAsDefaultMessage(true);
        return SafeErrorPolicy.resolveBusinessMessage(e, source, locale);
    }

    @Test
    void 稼働開始の拒否は不足項目を日本語で示す() {
        String message = resolve(BusinessException.of(400, "error.contract.bpComplianceFailed",
                "MISSING_CONTRACT_DATE,MISSING_JOB_DESCRIPTION,MISSING_PAYMENT_METHOD"), Locale.JAPANESE);
        assertTrue(message.contains("稼働開始できません"), message);
        assertTrue(message.contains("委託日が未指定です"), message);
        assertTrue(message.contains("役務内容が未指定です"), message);
        assertTrue(message.contains("支払方法が未指定です"), message);
        assertFalse(message.contains("MISSING_"), message);
    }

    @Test
    void 稼働開始の拒否は英語表示では英語になる() {
        String message = resolve(BusinessException.of(400, "error.contract.bpComplianceFailed",
                "MISSING_CONTRACT_DATE,MISSING_INSPECTION_DUE_DATE"), Locale.ENGLISH);
        assertTrue(message.contains("Cannot start work"), message);
        assertTrue(message.contains("Order date is not specified"), message);
        assertTrue(message.contains("Inspection completion deadline is not specified"), message);
    }

    @Test
    void 稼働中編集の拒否も不足項目を示す() {
        String message = resolve(BusinessException.of(400, "error.contract.bpComplianceEditFailed",
                "MISSING_WORK_LOCATION"), Locale.JAPANESE);
        assertTrue(message.contains("保存できません"), message);
        assertTrue(message.contains("提供場所が未指定です"), message);
    }

    @Test
    void 未知のcodeや任意文字列はそのまま出さない() {
        String message = resolve(BusinessException.of(400, "error.contract.bpComplianceFailed",
                "user@example.com,UNKNOWN_CODE"), Locale.JAPANESE);
        assertFalse(message.contains("user@example.com"), message);
        assertFalse(message.contains("UNKNOWN_CODE"), message);
        assertTrue(message.contains("入力値"), message);
    }

    @Test
    void 全てのfinding_codeに4言語の項目名がある() {
        String[] codes = {
                "INVALID_BP_COMPANY", "UNCHECKED_COMPLIANCE_APPLICABILITY", "MISSING_CONTRACT",
                "MISSING_CONTRACT_DATE", "MISSING_SERVICE_PERIOD", "MISSING_JOB_DESCRIPTION",
                "MISSING_WORK_LOCATION", "MISSING_INSPECTION_DUE_DATE", "MISSING_PAYMENT_METHOD",
                "MISSING_REMUNERATION", "VAGUE_PAYMENT_DAY", "MISSING_TERMS",
                "MISSING_PAYMENT_DUE_DATE", "EXCEEDS_MAX_PAYMENT_DAYS", "FEE_BEARER_PAYEE_WARNING"};
        Locale[] locales = {Locale.JAPANESE, Locale.ENGLISH, Locale.KOREAN, Locale.SIMPLIFIED_CHINESE};
        for (Locale locale : locales) {
            for (String code : codes) {
                String message = resolve(BusinessException.of(400,
                        "error.contract.bpComplianceFailed", code), locale);
                assertFalse(message.contains(code), locale + " " + code + " -> " + message);
                assertFalse(message.contains("入力値"), locale + " " + code + " -> " + message);
            }
        }
    }
}
