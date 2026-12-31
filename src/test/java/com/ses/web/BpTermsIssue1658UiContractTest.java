package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** #1658: BP会社詳細「取引条件」タブから締日・支払月・支払日・手数料負担を登録・変更できること。 */
class BpTermsIssue1658UiContractTest {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of("src/main/resources").resolve(relative), StandardCharsets.UTF_8);
    }

    @Test
    void 取引条件タブに登録変更フォームがあり保存APIを呼ぶ() throws Exception {
        String html = read("templates/bp-company/detail.html");
        assertThat(html).contains(
                "id=\"termsForm\"",
                "id=\"termsEffectiveFrom\"",
                "id=\"termsEffectiveTo\"",
                "id=\"termsClosingDayInput\"",
                "id=\"termsPaymentMonthInput\"",
                "id=\"termsPaymentDayInput\"",
                "id=\"termsFeeBearerInput\"",
                "id=\"termsFeeBearerPayeeHint\"",
                "th:text=\"#{bpCompany.terms.feeBearerPayeeHint}\"",
                "onclick=\"saveTerms()\"",
                "#{bpCompany.terms.formTitle}");

        String js = read("static/js/modules/bp-company.js");
        assertThat(js).contains(
                "function saveTerms()",
                "url: `/api/bp-companies/${id}/terms`",
                "type: 'POST'",
                "closingDay: Number($('#termsClosingDayInput').val())",
                "paymentMonthOffset: Number($('#termsPaymentMonthInput').val())",
                "paymentDay: Number($('#termsPaymentDayInput').val())",
                "feeBearer: $('#termsFeeBearerInput').val()",
                // 受注者(BP)負担の選択時案内と先日付条件の保存後案内。
                "function updateTermsFeeBearerHint()",
                "feeBearerInput.onchange = updateTermsFeeBearerHint",
                "bpCompany.terms.futureEffectiveSaved",
                // 末日は31（30日を末日と表示しない）。
                "day === 31")
                // 案内文言は th:text 表示で、JSは表示切替のみ（文言差し替えをしない）。
                .doesNotContain("t.paymentDay === 30", "bpCompany.terms.feeBearerPayeeHint");
    }

    @Test
    void 取引条件の文言は4言語そろう() throws Exception {
        for (String bundle : List.of("messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties")) {
            assertThat(read(bundle)).as(bundle).contains(
                    "bpCompany.terms.formTitle=",
                    "bpCompany.terms.effectiveFrom=",
                    "bpCompany.terms.sameMonth=",
                    "bpCompany.terms.monthAfterNext=",
                    "bpCompany.msg.termsSaved=",
                    "error.bpTerms.validation.closingDayInvalid=",
                    "error.bpTerms.validation.periodOverlap=");
        }
    }
}
