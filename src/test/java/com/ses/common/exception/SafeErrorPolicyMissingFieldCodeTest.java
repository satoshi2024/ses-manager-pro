package com.ses.common.exception;

import org.junit.jupiter.api.Test;
import org.springframework.context.support.ResourceBundleMessageSource;

import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

/** 待遇明示書・抵触日通知の不足項目 code が4言語の項目名で出て、未知の文字列は出ないこと（#1026）。 */
class SafeErrorPolicyMissingFieldCodeTest {

    private static final String STATEMENT = "contract.compliance.missingTreatmentStatementItems";
    private static final String NOTICE = "contract.compliance.missingWorkplaceLimitationNotice";
    private static final List<Locale> LOCALES =
            List.of(Locale.JAPANESE, Locale.ENGLISH, Locale.SIMPLIFIED_CHINESE, Locale.KOREAN);

    private static String resolve(String key, String codes, Locale locale) {
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasename("messages");
        source.setDefaultEncoding("UTF-8");
        source.setFallbackToSystemLocale(false);
        return SafeErrorPolicy.resolveBusinessMessage(BusinessException.of(400, key, codes), source, locale);
    }

    @Test
    void 全部の不足項目が4言語の項目名で出る() {
        for (Locale locale : LOCALES) {
            for (String code : List.of("WORKER_NAME", "EMPLOYER_NAME", "SALARY_RAISE",
                    "RETIREMENT_ALLOWANCE", "BONUS", "AGREEMENT_TARGET", "AGREEMENT_VALID_TO",
                    "COMPLAINT_HANDLING", "EXPLANATION_CONTACT", "TREATMENT_SCHEME",
                    "WAGE_DETERMINATION", "LEAVE")) {
                assertThat(resolve(STATEMENT, code, locale)).doesNotContain("入力値", code, "{0}");
            }
            assertThat(resolve(NOTICE, "WORKPLACE_LIMITATION_NOTICE", locale))
                    .doesNotContain("入力値", "WORKPLACE_LIMITATION_NOTICE", "{0}");
        }
        assertThat(resolve(STATEMENT, "SALARY_RAISE,BONUS", Locale.JAPANESE))
                .endsWith("昇給の有無、賞与の有無");
    }

    @Test
    void 未知の文字列はそのまま出さない() {
        assertThat(resolve(STATEMENT, "user@example.com", Locale.JAPANESE))
                .doesNotContain("user@example.com").contains("入力値");
    }
}
