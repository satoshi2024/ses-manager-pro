package com.ses.common.exception;

import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #1267: 業務エラーの差し込み値は、形を登録しない限り「入力値」に置き換わり、
 * 利用者に何が悪いか伝わらない。文言に差し込みのあるkeyは、SafeErrorPolicy で扱いを決めるか、
 * ここに「そのままでよい」理由とともに載せることを固定する。
 */
class SafeErrorPolicyArgumentLedgerTest {

    /** 数値（Number型）だけ、または enum だけを差し込むため、形の登録が要らないkey。 */
    private static final Set<String> NUMERIC_ONLY = Set.of(
            "error.passwordPolicy.localLength",
            "error.export.maxRows",
            "error.export.maxScanRows",
            "error.accounting.reconciliationNotReadyForClosing",
            "error.workCalendar.tooManyDays",
            "error.changeRequest.fieldTooLong",
            "compliance.gate.groupReviewersShort",
            "error.asset.inventory.uncheckedRemain",
            "error.customer.delete.hasProjects",
            "error.customer.delete.hasContracts",
            "error.customer.delete.hasInvoices",
            "error.fileQuarantine.tooMany",
            "error.file.sizeOver",
            "error.leave.balanceInsufficient",
            "error.leave.minutesChanged",
            "error.license.seatFull",
            "error.user.hasActiveSalesAssignments",
            "error.task.notFound",
            "error.workRecord.actualHoursExceedsMonth",
            "error.workRecord.paidBpDelete",
            "error.workRecord.manualBpDelete",
            "error.portal.admin.termsBodyTooLong",
            "error.mfaReset.confirmationRequired",
            // 対象月（yyyy-MM）はkeyを問わず通る。
            "error.closing.futureMonth", "error.closing.previousOpen",
            // 種別のenumか、固定の「-」だけ。
            "error.accounting.mappingVerifyFailed");

    /** 利用者の入力や外部の値を差し込むため、わざと「入力値」のままにするkey。 */
    private static final Set<String> DELIBERATELY_MASKED = Set.of(
            "error.skillsheet.invalidTemplate", "error.candidate.stageInvalid", "error.invoice.statusInvalid");

    private static final Pattern THROW = Pattern.compile(
            "BusinessException(?:\\.of)?\\s*\\(\\s*(?:[0-9]{3}\\s*,\\s*)?\"([a-zA-Z][\\w.\\-]+)\"\\s*,");

    @Test
    void 差し込みのある業務エラーは扱いが決まっている() throws Exception {
        Properties messages = new Properties();
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("messages.properties")) {
            messages.load(in);
        }
        String policy = Files.readString(Path.of("src/main/java/com/ses/common/exception/SafeErrorPolicy.java"));
        Set<String> undecided = new TreeSet<>();
        try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                Matcher matcher = THROW.matcher(Files.readString(file));
                while (matcher.find()) {
                    String key = matcher.group(1);
                    if (messages.getProperty(key, "").contains("{0}") && !policy.contains('"' + key + '"')
                            && !key.startsWith("error.config.invalidValue.") && !NUMERIC_ONLY.contains(key) && !DELIBERATELY_MASKED.contains(key)) {
                        undecided.add(key);
                    }
                }
            }
        }
        assertThat(undecided).as("SafeErrorPolicy で形を登録するか、この試験の一覧に理由つきで載せる").isEmpty();
    }

    @Test
    void 登録した形の値は見え形に合わない値は隠れる() {
        assertThat(message("error.survey.duplicateQuestionKey", "q1_reason")).contains("q1_reason");
        assertThat(message("error.workCalendar.holidayInvalidLines", "3, 7")).contains("3, 7");
        for (String unsafe : List.of("<script>alert(1)</script>", "taro@example.invalid", "090-1111-2222 山田")) {
            assertThat(message("error.survey.duplicateQuestionKey", unsafe)).doesNotContain(unsafe);
        }
    }

    private static String message(String key, Object arg) {
        org.springframework.context.support.ResourceBundleMessageSource source =
                new org.springframework.context.support.ResourceBundleMessageSource();
        source.setBasename("messages");
        source.setDefaultEncoding("UTF-8");
        source.setFallbackToSystemLocale(false);
        return SafeErrorPolicy.resolveBusinessMessage(BusinessException.of(400, key, arg), source,
                java.util.Locale.JAPANESE);
    }
}
