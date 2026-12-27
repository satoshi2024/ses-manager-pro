package com.ses.dto.dispatch;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 派遣管理の入力範囲（#1115・#1117）: 未来の提出日、範囲外の事業年度、
 * DBのDECIMAL(14,2)を超える賃金は、500でなく入力エラーで止める。
 */
class DispatchInputValidationTest {

    private static ValidatorFactory factory;
    private static Validator validator;

    @BeforeAll
    static void setUpValidator() {
        factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
    }

    @AfterAll
    static void closeValidator() {
        factory.close();
    }

    private Set<String> messages(Object bean) {
        return validator.validate(bean).stream()
                .map(ConstraintViolation::getMessage)
                .collect(Collectors.toSet());
    }

    private DispatchMarginDtos.WageSaveRequest wage(String amount) {
        DispatchMarginDtos.WageSaveRequest request = new DispatchMarginDtos.WageSaveRequest();
        request.setEngineerId(1L);
        request.setTargetMonth("2026-04");
        request.setWageAmount(new BigDecimal(amount));
        request.setLaborHours(new BigDecimal("160"));
        return request;
    }

    @Test
    void 賃金が上限を超えると入力エラーになる() {
        assertThat(messages(wage("99999999999999")))
                .contains("dispatchMargin.validation.wageMax");
        assertThat(messages(wage("100.123")))
                .contains("dispatchMargin.validation.wageMax");
        assertThat(messages(wage("999999999999.99"))).isEmpty();
        assertThat(messages(wage("320000"))).isEmpty();
    }

    @Test
    void 事業年度が範囲外だと入力エラーになる() {
        for (int year : new int[]{9999, 0, -1, 1999, 2101}) {
            DispatchAnnualReportDtos.SaveRequest request =
                    new DispatchAnnualReportDtos.SaveRequest();
            request.setDispatchOfficeId(1L);
            request.setFiscalYear(year);
            assertThat(messages(request))
                    .contains("dispatchReport.error.fiscalYearRange");
            DispatchMarginDtos.ConfirmRequest margin =
                    new DispatchMarginDtos.ConfirmRequest();
            margin.setDispatchOfficeId(1L);
            margin.setFiscalYear(year);
            assertThat(messages(margin))
                    .contains("dispatchMargin.error.fiscalYearRange");
        }
        DispatchAnnualReportDtos.SaveRequest ok =
                new DispatchAnnualReportDtos.SaveRequest();
        ok.setDispatchOfficeId(1L);
        ok.setFiscalYear(2026);
        assertThat(messages(ok)).isEmpty();
    }

    @Test
    void 提出した日が未来だと入力エラーになる() {
        DispatchAnnualReportDtos.SubmissionRequest request =
                new DispatchAnnualReportDtos.SubmissionRequest();
        request.setDispatchOfficeId(1L);
        request.setFiscalYear(2026);
        request.setReportKind("FORM11");
        request.setReceiptNumber("架空受付1115");
        request.setSubmittedDate(LocalDate.now().plusDays(1));
        assertThat(messages(request))
                .contains("dispatchReport.error.submittedDateFuture");
        request.setSubmittedDate(LocalDate.now());
        assertThat(messages(request)).isEmpty();
    }

    @Test
    void 公開の記録は場所と公開日と版が無いと入力エラーになる() {
        DispatchMarginDtos.PublicationRequest request = new DispatchMarginDtos.PublicationRequest();
        assertThat(messages(request)).containsExactlyInAnyOrder(
                "dispatchMargin.validation.placeTypeRequired",
                "dispatchMargin.validation.publishedDateRequired",
                "dispatchMargin.validation.versionRequired");
        request.setPublishedDate(LocalDate.of(2027, 4, 15));
        request.setVersion(0);
        // 移行した記録の「種類の記録なし」は、入力では選べない
        for (String placeType : new String[]{"UNSPECIFIED", "", "BLOG"}) {
            request.setPlaceType(placeType);
            assertThat(messages(request))
                    .containsExactly("dispatchMargin.validation.placeTypeRequired");
        }
        request.setPlaceType("JINZAI_SERVICE_SITE");
        assertThat(messages(request)).isEmpty();
        request.setPublishedUrl("https://example.invalid/" + "a".repeat(1000));
        assertThat(messages(request)).containsExactly("dispatchMargin.validation.urlTooLong");
    }
}
