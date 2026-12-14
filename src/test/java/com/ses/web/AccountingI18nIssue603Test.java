package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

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
                "reconcilePartnerLabel(it)", "CUSTOMER: '顧客取引先'")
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
                "accounting.objectType.CUSTOMER=Customer partner",
                "accounting.targetType.INVOICE=Invoice");
    }
}
