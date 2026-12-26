package com.ses.common.exception;

import org.junit.jupiter.api.Test;
import org.springframework.context.support.ResourceBundleMessageSource;

import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 長さ超過の項目名が内部のfield名（vendorName・wageClosingDay等）でなく、
 * 画面の項目名で利用者の言語で出ること（PR #1424 第3回レビュー低2）。
 * 未知のkey・内部名はそのまま出さず「入力値」に倒す。
 */
class SafeErrorPolicyFieldTooLongLabelTest {

    private static final String KEY = "error.validation.fieldTooLong";
    private static final List<Locale> LOCALES =
            List.of(Locale.JAPANESE, Locale.ENGLISH, Locale.SIMPLIFIED_CHINESE, Locale.KOREAN);
    /** HealthServiceImpl / LaborConditionServiceImpl が渡す画面ラベルのkey全部。 */
    private static final List<String> LABEL_KEYS = List.of(
            "health.field.name", "health.field.address", "health.field.industry",
            "health.field.physician", "health.field.physicianAffiliation", "health.field.referral",
            "health.field.status", "health.field.checkupType", "health.field.restrictionNote",
            "health.field.doctorOpinion", "health.field.measure", "health.field.item",
            "health.field.triggerType", "health.field.opinionMethod", "health.field.vendor",
            "health.field.implementer", "health.field.qualification", "health.field.resultCustodian",
            "health.field.groupName", "health.field.improvementNote", "health.field.workerName",
            "health.override.Checkup", "health.override.Stress", "health.override.Specific",
            "health.override.reason",
            "laborTemplate.name", "laborCondition.wageClosingDay", "laborCondition.wagePaymentDay",
            "laborCondition.wagePaymentMethod", "laborCondition.holidaysDetail",
            "laborCondition.leaveDetail", "laborCondition.retirementDetail",
            "laborCondition.continuedEmploymentDetail", "laborCondition.dismissalGroundsDetail",
            "laborCondition.consultationContactDetail",
            "laborCondition.explanationRequestContactDetail", "laborCondition.workRulesLocation",
            "laborCondition.socialInsuranceDetail", "laborCondition.employmentInsuranceDetail");

    private static ResourceBundleMessageSource source() {
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasename("messages");
        source.setDefaultEncoding("UTF-8");
        source.setFallbackToSystemLocale(false);
        return source;
    }

    private static String resolve(String labelKey, int max, Locale locale) {
        return SafeErrorPolicy.resolveBusinessMessage(
                BusinessException.of(400, KEY, labelKey, max), source(), locale);
    }

    @Test
    void 全部の項目が4言語の画面の項目名で出る() {
        for (Locale locale : LOCALES) {
            for (String labelKey : LABEL_KEYS) {
                assertThat(resolve(labelKey, 300, locale))
                        .as("%s / %s", locale, labelKey)
                        .doesNotContain("入力値", labelKey, "{0}", "{1")
                        .contains("300");
            }
        }
        // レビューで挙がった例そのもの。
        assertThat(resolve("health.field.vendor", 300, Locale.JAPANESE))
                .isEqualTo("委託先は300文字以内で入力してください");
        assertThat(resolve("laborCondition.wageClosingDay", 50, Locale.JAPANESE))
                .isEqualTo("賃金締切日は50文字以内で入力してください");
        assertThat(resolve("health.field.vendor", 300, Locale.ENGLISH))
                .isEqualTo("Vendor must be at most 300 characters");
    }

    /** 呼出し側が渡すkeyが増えたら、解決できないまま「入力値」にならないようここで落とす。 */
    @Test
    void 呼出し側の全部のラベルkeyが項目名へ解決できる() throws Exception {
        java.util.Set<String> used = new java.util.TreeSet<>();
        for (String file : List.of(
                "src/main/java/com/ses/service/health/HealthServiceImpl.java",
                "src/main/java/com/ses/service/labor/LaborConditionServiceImpl.java")) {
            String source = java.nio.file.Files.readString(java.nio.file.Path.of(file),
                    java.nio.charset.StandardCharsets.UTF_8);
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("require(?:Field|Template)MaxLength\\(\"([^\"]+)\"")
                    .matcher(source);
            while (m.find()) {
                used.add(m.group(1));
            }
        }
        assertThat(used).containsExactlyInAnyOrderElementsOf(LABEL_KEYS);
        for (String labelKey : used) {
            assertThat(resolve(labelKey, 300, Locale.JAPANESE))
                    .as(labelKey).doesNotContain("入力値", labelKey);
        }
    }

    @Test
    void 内部のfield名や未知の文字列はそのまま出さない() {
        for (String raw : List.of("vendorName", "wageClosingDay", "user@example.com",
                "health.field.unknownLabel")) {
            assertThat(resolve(raw, 300, Locale.JAPANESE))
                    .as(raw)
                    .doesNotContain(raw)
                    .isEqualTo("入力値は300文字以内で入力してください");
        }
    }

    @Test
    void 保存形式から読み直しても項目名と上限が出る() {
        String stored = SafeErrorPolicy.persistedBusinessMessageKey(
                BusinessException.of(400, KEY, "health.field.vendor", 300));
        assertThat(SafeErrorPolicy.resolvePersistedMessage(stored, source(), Locale.JAPANESE))
                .isEqualTo("委託先は300文字以内で入力してください");
        assertThat(SafeErrorPolicy.resolvePersistedMessage(stored, source(), Locale.ENGLISH))
                .isEqualTo("Vendor must be at most 300 characters");
    }
}
