package com.ses.controller.api;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * マイ勤怠日次登録の項目別バリデーションメッセージ（#855）。
 * 負数・上限超過・必須欠落が汎用文言ではなく項目別message keyになることを検証する。
 */
class MyTimesheetDailyRequestValidationTest {

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    private MyTimesheetApiController.DailyRequest validRequest() {
        MyTimesheetApiController.DailyRequest req = new MyTimesheetApiController.DailyRequest();
        req.setContractId(2L);
        req.setWorkMonth("2026-12");
        req.setWorkDate(LocalDate.of(2026, 12, 19));
        req.setStartTime(LocalTime.of(9, 0));
        req.setEndTime(LocalTime.of(10, 0));
        req.setBreakMinutes(0);
        return req;
    }

    private Set<String> messages(MyTimesheetApiController.DailyRequest req) {
        return validator.validate(req).stream()
                .map(ConstraintViolation::getMessage)
                .collect(Collectors.toSet());
    }

    @Test
    void breakMinutes負数は項目別メッセージキーになる() {
        MyTimesheetApiController.DailyRequest req = validRequest();
        req.setBreakMinutes(-60);
        assertThat(messages(req)).containsExactly("error.workRecord.dailyBreakMinutesRange");
    }

    @Test
    void breakMinutes上限超過も同じ項目別メッセージキーになる() {
        MyTimesheetApiController.DailyRequest req = validRequest();
        req.setBreakMinutes(1441);
        assertThat(messages(req)).containsExactly("error.workRecord.dailyBreakMinutesRange");
    }

    @Test
    void breakMinutes境界値0と1440は通る() {
        MyTimesheetApiController.DailyRequest req = validRequest();
        req.setBreakMinutes(0);
        assertThat(validator.validate(req)).isEmpty();
        req.setBreakMinutes(1440);
        assertThat(validator.validate(req)).isEmpty();
        req.setBreakMinutes(null);
        assertThat(validator.validate(req)).isEmpty();
    }

    @Test
    void 必須項目欠落は項目ごとのメッセージキーになる() {
        MyTimesheetApiController.DailyRequest req = new MyTimesheetApiController.DailyRequest();
        assertThat(messages(req)).containsExactlyInAnyOrder(
                "error.workRecord.dailyContractRequired",
                "error.workRecord.dailyWorkMonthRequired",
                "error.workRecord.dailyWorkDateRequired",
                "error.workRecord.dailyStartTimeRequired",
                "error.workRecord.dailyEndTimeRequired");
    }

    @Test
    void workMonth空文字も必須メッセージになる() {
        MyTimesheetApiController.DailyRequest req = validRequest();
        req.setWorkMonth(" ");
        assertThat(messages(req)).containsExactly("error.workRecord.dailyWorkMonthRequired");
    }

    @Test
    void 備考超過は従来の項目別メッセージのまま() {
        MyTimesheetApiController.DailyRequest req = validRequest();
        req.setRemarks("あ".repeat(201));
        assertThat(messages(req)).containsExactly("error.workRecord.dailyRemarksTooLong");
    }
}
