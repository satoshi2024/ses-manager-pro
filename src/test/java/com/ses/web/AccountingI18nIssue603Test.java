package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/** #603: 会計連携の選択肢・一覧・ボタン・照合理由を表示名で出す回帰テスト。 */
class AccountingI18nIssue603Test {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of("src/main/resources").resolve(relative), StandardCharsets.UTF_8);
    }

    @Test
    void 選択肢と一覧ラベルとボタンは表示名キーを使う() throws Exception {
        String html = read("templates/accounting/integration.html");
        assertThat(html).contains("#{accounting.jobStatus.PENDING}", "#{accounting.jobStatus.CANCELLED}",
                "#{accounting.objectType.CUSTOMER_PARTNER}", "#{accounting.objectType.SECTION}")
                .doesNotContain("<option value=\"PENDING\">待機中</option>",
                        "<option value=\"CUSTOMER_PARTNER\">顧客取引先</option>");
        String js = read("static/js/modules/accounting-integration.js");
        assertThat(js).contains("'accounting.objectType.' + code", "'accounting.jobType.' + code",
                "'accounting.targetType.' + targetType", "jobStatusLabel(j.status)",
                "t('btnDetail')", "t('btnRetry')", "t('btnCancelDealShort')",
                "t('btnPaymentSyncShort')", "t('btnCancel')", "reconcileReasonLabel(it)",
                "reconcilePartnerLabel(it)", "CUSTOMER: '顧客取引先（旧種別）'")
                .doesNotContain("JOB_STATUS_LABELS.SUCCEEDED", "></i>詳細</button>",
                        "></i>取引取消</button>", "></i>支払同期</button>");
        for (String bundle : List.of("messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties")) {
            assertThat(read(bundle)).as(bundle).contains(
                    "accounting.objectType.CUSTOMER=", "accounting.objectType.CUSTOMER_PARTNER=",
                    "accounting.jobType.INVOICE_EXPORT=", "accounting.targetType.INVOICE=",
                    "accounting.btn.cancelDealShort=", "accounting.btn.paymentSyncShort=",
                    "accounting.reconcile.externalService=",
                    "accounting.reconcileReason.salesNotSent=",
                    "accounting.reconcileReason.unauthorized=");
        }
        assertThat(read("messages_en.properties")).contains(
                "accounting.objectType.CUSTOMER=Customer partner (legacy type)",
                "accounting.targetType.INVOICE=Invoice");
    }

    @Test
    void 照合差異の表示名キーは差異を作る側が全件設定し4言語bundleにある() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/com/ses/service/accounting/impl/AccountingReconciliationServiceImpl.java"),
                StandardCharsets.UTF_8);
        // 日本語の理由文言・取引先名の一致で後からキーを決めると、文言変更で黙って翻訳されなくなる
        assertThat(source).doesNotContain("annotateDisplayKeys");
        long reasons = source.lines().filter(line -> line.contains(".discrepancyReason(")).count();
        long reasonKeys = source.lines().filter(line -> line.contains(".discrepancyReasonKey(")).count();
        assertThat(reasons).isPositive();
        assertThat(reasonKeys).as("差異理由を作る箇所はすべて表示名キーも設定すること").isEqualTo(reasons);

        Set<String> keys = new TreeSet<>();
        Matcher matcher = Pattern.compile("\"(accounting\\.(?:reconcile|reconcileReason)\\.[A-Za-z0-9]+)\"")
                .matcher(source);
        while (matcher.find()) {
            keys.add(matcher.group(1));
        }
        assertThat(keys).isNotEmpty();
        for (String bundle : List.of("messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties")) {
            String text = read(bundle);
            for (String key : keys) {
                assertThat(text).as("%s に %s があること", bundle, key).contains("\n" + key + "=");
            }
        }
    }
}
