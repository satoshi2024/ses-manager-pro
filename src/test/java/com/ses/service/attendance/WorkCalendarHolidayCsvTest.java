package com.ses.service.attendance;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/** ENT-UI-A 2: 祝日の一覧（CSV。日付,名称）の読取り。 */
class WorkCalendarHolidayCsvTest {

    @Test
    void 日付の書式とタブと引用符を読み見出しと空行を飛ばす() {
        WorkCalendarHolidayCsv.Parsed parsed = WorkCalendarHolidayCsv.parse("﻿国民の祝日・休日月日,国民の祝日・休日名称\r\n"
                + "2027/1/1,元日\r\n\r\n2027-01-11\t成人の日\n2027年2月11日,\"建国記念の日\"\n2027.2.23 , \"天皇,誕生日\"\n2027-03-21");

        assertThat(parsed.holidays()).containsExactly(
                java.util.Map.entry(LocalDate.of(2027, 1, 1), "元日"),
                java.util.Map.entry(LocalDate.of(2027, 1, 11), "成人の日"),
                java.util.Map.entry(LocalDate.of(2027, 2, 11), "建国記念の日"),
                java.util.Map.entry(LocalDate.of(2027, 2, 23), "天皇,誕生日"),
                java.util.Map.entry(LocalDate.of(2027, 3, 21), ""));
        assertThat(parsed.invalidLines()).isEmpty();
    }

    @Test
    void 読めない行は行番号を返し存在しない日付も読めない行にする() {
        WorkCalendarHolidayCsv.Parsed parsed = WorkCalendarHolidayCsv.parse("2027-01-01,元日\n1月11日,成人の日\n2027-02-30,無い日\n");

        assertThat(parsed.holidays()).containsOnlyKeys(LocalDate.of(2027, 1, 1));
        assertThat(parsed.invalidLines()).containsExactly(2, 3);
    }

    @Test
    void 誤りと重なりは行番号を返し重なった日は最初の名称を残す() {
        // #1073 の再現入力そのまま
        WorkCalendarHolidayCsv.Parsed parsed = WorkCalendarHolidayCsv.parse(
                "2026-01-01,元日\n2026-13-40,誤り\n\n2026-01-12,成人の日\n2026-01-12,成人の日その2\nabc\n");

        assertThat(parsed.invalidLines()).containsExactly(2, 6);
        assertThat(parsed.duplicateLines()).containsExactly(5);
        assertThat(parsed.holidays()).containsEntry(LocalDate.of(2026, 1, 12), "成人の日");
    }

    @Test
    void 数字で始まる読めない先頭行は見出しとして飛ばさない() {
        WorkCalendarHolidayCsv.Parsed parsed = WorkCalendarHolidayCsv.parse(
                "2026-13-40,誤り\n2026-01-01,元日\n");

        assertThat(parsed.invalidLines()).containsExactly(1);
        assertThat(parsed.holidays()).containsOnlyKeys(LocalDate.of(2026, 1, 1));
    }

    @Test
    void 空と長い名称() {
        assertThat(WorkCalendarHolidayCsv.parse(null).holidays()).isEmpty();
        assertThat(WorkCalendarHolidayCsv.parse("  \n ").holidays()).isEmpty();
        assertThat(WorkCalendarHolidayCsv.parse("2027-01-01," + "あ".repeat(150)).holidays().values())
                .allSatisfy(name -> assertThat(name).hasSize(100));
    }

    @Test
    void 登録できる区分は3つの読み手が同じ意味に読む値だけにする() {
        assertThat(WorkCalendarDayTypes.isRegistrable("通常")).isTrue();
        assertThat(WorkCalendarDayTypes.isRegistrable("所定休日")).isTrue();
        assertThat(WorkCalendarDayTypes.isRegistrable("法定休日")).isTrue();
        for (String unsupported : new String[]{"所定日", "平日", "休日", "祝日", "WORKING", "", null}) {
            assertThat(WorkCalendarDayTypes.isRegistrable(unsupported)).as(String.valueOf(unsupported)).isFalse();
        }
        assertThat(WorkCalendarDayTypes.normalizeForCopy("所定日")).isEqualTo("通常");
        assertThat(WorkCalendarDayTypes.normalizeForCopy("法定休日")).isEqualTo("法定休日");
        assertThat(WorkCalendarDayTypes.normalizeForCopy("平日")).isNull();
    }
}
