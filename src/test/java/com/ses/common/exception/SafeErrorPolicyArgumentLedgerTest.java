package com.ses.common.exception;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PropertiesLoaderUtils;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
            "error.customer.delete.hasOpportunities",
            // 提案を参照している契約・見積・面談の件数（#1753）。
            "error.proposal.deleteHasContracts", "error.proposal.deleteHasQuotations",
            "error.proposal.deleteHasInterviews",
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
            "error.closing.glMonthClosed", "error.gl.closing.monthClosed", "error.gl.period.monthsMustBeClosed",
            // 種別のenumか、固定の「-」だけ。
            "error.accounting.mappingVerifyFailed",
            // 健康診断CSV取込（#1362系）。引数は行番号（int）だけ、または行番号と対象者ID（Long）だけ。
            // 氏名等の個人情報は含まない。文言は {n,number,#} で桁区切りなし（PR #1424 review 高5・低1）。
            "error.health.csvRowInvalid", "error.health.csvDuplicateWorkerDetail",
            "error.health.csvWorkerNotFound", "error.health.csvWorkerIneligible",
            "error.health.csvCompleted", "error.health.csvWorkerNotInRoundDetail",
            "error.health.stressCsvTakenDateRequired", "error.health.stressCsvTakenDateNotAllowed",
            "error.health.stressCsvTakenDateFuture", "error.health.stressCsvTakenDateOutsidePeriod",
            // 外部要員メール取込の重複（#1447）。引数は既存ジョブID（Long）だけ。
            "error.bpAvailabilityIngestion.duplicate",
            // freee比較のCSV取込（#1574）。引数は行番号（int）だけで、CSVの中身は含まない。
            "error.gl.comparison.csvRowInvalid",
            // 電子申告用のファイル（#1577 #1578）。引数は直す所の件数（int）だけ。
            "error.gl.etax.hasIssues");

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
                    // {0,number,#} 形式（桁区切りなしの数値）も差し込みとして数える。
                    // "{0}" だけを見ると、形式を変えたkeyが台帳をすり抜ける。
                    if (messages.getProperty(key, "").contains("{0") && !policy.contains('"' + key + '"')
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
        assertThat(message("error.document.accountingRetention", "2037-05-31")).contains("2037-05-31");
        assertThat(message("error.bpCompany.deleteHasReferences", "注文書 2 件 / 支払 1 件")).contains("注文書 2 件 / 支払 1 件");
        assertThat(message("error.contract.requestReturned", "AR-12")).contains("AR-12");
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

    /** 健康診断CSV取込の数値だけのkey（理由は上の NUMERIC_ONLY のコメント）。 */
    private static final java.util.Map<String, String> CSV_NUMERIC_ONLY = java.util.Map.ofEntries(
            java.util.Map.entry("error.health.csvRowInvalid", "引数は行番号（int）だけ"),
            java.util.Map.entry("error.health.csvDuplicateWorkerDetail", "引数は行番号（int）と対象者ID（Long）だけ"),
            java.util.Map.entry("error.health.csvWorkerNotFound", "引数は行番号（int）と対象者ID（Long）だけ"),
            java.util.Map.entry("error.health.csvWorkerIneligible", "引数は行番号（int）と対象者ID（Long）だけ"),
            java.util.Map.entry("error.health.csvCompleted", "引数は行番号（int）と対象者ID（Long）だけ"),
            java.util.Map.entry("error.health.csvWorkerNotInRoundDetail", "引数は行番号（int）と対象者ID（Long）だけ"),
            java.util.Map.entry("error.health.stressCsvTakenDateRequired", "引数は行番号（int）だけ"),
            java.util.Map.entry("error.health.stressCsvTakenDateNotAllowed", "引数は行番号（int）だけ"),
            java.util.Map.entry("error.health.stressCsvTakenDateFuture", "引数は行番号（int）だけ"),
            java.util.Map.entry("error.health.stressCsvTakenDateOutsidePeriod", "引数は行番号（int）だけ"));

    /** 引数が行番号だけのkey。 */
    private static final java.util.Set<String> CSV_SINGLE_ARG = java.util.Set.of(
            "error.health.csvRowInvalid", "error.health.stressCsvTakenDateRequired",
            "error.health.stressCsvTakenDateNotAllowed", "error.health.stressCsvTakenDateFuture",
            "error.health.stressCsvTakenDateOutsidePeriod");

    private static org.springframework.context.support.ResourceBundleMessageSource csvSource() {
        org.springframework.context.support.ResourceBundleMessageSource source =
                new org.springframework.context.support.ResourceBundleMessageSource();
        source.setBasename("messages");
        source.setDefaultEncoding("UTF-8");
        source.setFallbackToSystemLocale(false);
        source.setUseCodeAsDefaultMessage(true);
        return source;
    }

    private static String resolveCsv(BusinessException e, java.util.Locale locale) {
        return SafeErrorPolicy.resolveBusinessMessage(e, csvSource(), locale);
    }

    @Test
    void 台帳のkeyは4言語とも桁区切りなしの数値placeholderを持つ() throws Exception {
        for (String bundle : new String[]{"messages.properties", "messages_en.properties",
                "messages_zh_CN.properties", "messages_ko.properties"}) {
            Properties properties = PropertiesLoaderUtils.loadProperties(new ClassPathResource(bundle));
            for (String key : CSV_NUMERIC_ONLY.keySet()) {
                String value = properties.getProperty(key);
                assertTrue(value != null && value.contains("{0,number,#}"),
                        bundle + " " + key + ": " + value);
                if (!CSV_SINGLE_ARG.contains(key)) {
                    assertTrue(value.contains("{1,number,#}"), bundle + " " + key + ": " + value);
                }
            }
        }
    }

    @Test
    void 行番号と対象者IDに桁区切りが付かない() {
        for (String key : CSV_NUMERIC_ONLY.keySet()) {
            BusinessException e = CSV_SINGLE_ARG.contains(key)
                    ? BusinessException.of(400, key, 1234)
                    : BusinessException.of(400, key, 1234, 12345L);
            for (Locale locale : new Locale[]{Locale.JAPANESE, Locale.ENGLISH,
                    Locale.KOREAN, Locale.SIMPLIFIED_CHINESE}) {
                String message = resolveCsv(e, locale);
                assertTrue(message.contains("1234"), key + " " + locale + ": " + message);
                assertFalse(message.contains("1,234"), key + " " + locale + ": " + message);
                assertFalse(message.contains("12,345"), key + " " + locale + ": " + message);
                if (!CSV_SINGLE_ARG.contains(key)) {
                    assertTrue(message.contains("12345"), key + " " + locale + ": " + message);
                }
            }
        }
    }

    @Test
    void 数値以外の引数は通さない() {
        String message = resolveCsv(BusinessException.of(400, "error.health.csvWorkerNotFound",
                2, "user@example.com"), Locale.JAPANESE);
        assertFalse(message.contains("user@example.com"), message);
        assertTrue(message.contains("対象者0"), message);
    }

    @Test
    void 保存形式から読み直しても数値として表示される() {
        String stored = SafeErrorPolicy.persistedBusinessMessageKey(
                BusinessException.of(400, "error.health.csvCompleted", 1234, 12345L));
        String message = SafeErrorPolicy.resolvePersistedMessage(stored, csvSource(), Locale.JAPANESE);
        assertTrue(message.contains("1234") && message.contains("12345"), message);
        assertFalse(message.contains("12,345"), message);
        assertEquals("error.health.csvCompleted", stored.split("\u001f")[0]);
    }

    @Test
    void 出力不可文字エラーは4言語で該当文字を表示し不正な形式は隠す() {
        BusinessException valid = BusinessException.of(400,
                "laborNotice.error.unsupportedCharacters", "𠮷 😀");
        for (Locale locale : new Locale[]{Locale.JAPANESE, Locale.ENGLISH,
                Locale.SIMPLIFIED_CHINESE, Locale.KOREAN}) {
            String resolved = SafeErrorPolicy.resolveBusinessMessage(valid, csvSource(), locale);
            assertTrue(resolved.contains("𠮷") && resolved.contains("😀"), locale + ": " + resolved);
            assertFalse(resolved.contains("入力値"), locale + ": " + resolved);
        }
        String twentyone = String.join(" ", java.util.Collections.nCopies(21, "𠮷"));
        for (String unsafe : List.of("a@b", "ab", "<script>", "090-1111-2222",
                "\u200B", "a  b", "@", "<", ">", twentyone)) {
            String resolved = SafeErrorPolicy.resolveBusinessMessage(
                    BusinessException.of(400, "laborNotice.error.unsupportedCharacters", unsafe),
                    csvSource(), Locale.JAPANESE);
            assertTrue(resolved.contains("入力値"), unsafe + " -> " + resolved);
            assertFalse(resolved.contains(unsafe), unsafe + " -> " + resolved);
        }
    }

    @Test
    void 銀行明細CSVのエラーは4言語で行番号と理由を残し自由文は隠す() {
        BusinessException parseErr = BusinessException.of(400, "error.gl.bank.parseFailed",
                "3:BALANCE_DISCONTINUITY,5:AMOUNT_FORMAT");
        for (Locale locale : new Locale[]{Locale.JAPANESE, Locale.ENGLISH,
                Locale.SIMPLIFIED_CHINESE, Locale.KOREAN}) {
            String resolved = resolveCsv(parseErr, locale);
            assertTrue(resolved.contains("3"), locale + ": " + resolved);
            assertTrue(resolved.contains("5"), locale + ": " + resolved);
            assertFalse(resolved.contains("BALANCE_DISCONTINUITY"), locale + ": " + resolved);
            assertFalse(resolved.contains("入力値"), locale + ": " + resolved);
        }
        String bad = resolveCsv(BusinessException.of(400, "error.gl.bank.parseFailed",
                "3:UNKNOWN_FREE_TEXT"), Locale.JAPANESE);
        assertTrue(bad.contains("入力値"), bad);
        assertFalse(bad.contains("UNKNOWN_FREE_TEXT"), bad);

        String opening = resolveCsv(BusinessException.of(400, "error.gl.bank.openingBalanceMismatch",
                "2026-09-30", "100000", "150000"), Locale.JAPANESE);
        assertTrue(opening.contains("2026-09-30") && opening.contains("100000") && opening.contains("150000"),
                opening);
        String amount = resolveCsv(BusinessException.of(400, "error.gl.bank.amountMismatch",
                "10000", "145", "10200"), Locale.JAPANESE);
        assertTrue(amount.contains("10000") && amount.contains("145") && amount.contains("10200"), amount);
        String acct = resolveCsv(BusinessException.of(400, "error.gl.bank.accountMismatch",
                "211", "7654321"), Locale.JAPANESE);
        assertTrue(acct.contains("211") && acct.contains("7654321"), acct);
    }
}
