package com.ses.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TS-01: マイ勤怠は裸 fetch/alert を使わず SES.api + Toast/Swal に統一する。
 * 日次6列圧縮レイアウトと table-responsive も静的に固定する。
 */
@DisplayName("TS-01 my-timesheet.js UI contract")
class MyTimesheetJsContractTest {

    private static final Path MY_TIMESHEET_JS =
            Path.of("src/main/resources/static/js/modules/my-timesheet.js");

    @Test
    @DisplayName("裸の fetch/alert/confirm を使わず SES.api と Swal/Toast を使う")
    void usesSesApiWithoutBareFetchOrAlert() throws Exception {
        String js = Files.readString(MY_TIMESHEET_JS, StandardCharsets.UTF_8);

        assertFalse(js.contains("fetch("), "裸の fetch( を使わないこと");
        assertFalse(js.contains("alert("), "alert( を使わないこと");
        assertFalse(js.matches("(?s).*\\bconfirm\\s*\\(.*"), "window.confirm を使わないこと");

        assertTrue(js.contains("SES.api.get"), "一覧取得は SES.api.get");
        assertTrue(js.contains("SES.api.post"), "保存/提出は SES.api.post");
        assertTrue(js.contains("SES.api.delete") || js.contains("SES.pwaQueue.request"),
                "日次削除は既存APIまたはPWAキュー経由");
        assertTrue(js.contains("SES.toast."), "成功/検証エラーは Toast");
        assertTrue(js.contains("Swal.fire"), "確認は Swal");
    }

    @Test
    @DisplayName("日次明細は table-responsive で包み、入力は6列圧縮レイアウトを維持")
    void keepsDailyTableResponsiveAndSixColumnForm() throws Exception {
        String js = Files.readString(MY_TIMESHEET_JS, StandardCharsets.UTF_8);

        assertTrue(js.contains("table-responsive"), "日次表を table-responsive で包むこと");
        assertTrue(js.contains("col-12 col-md"), "日付列の圧縮クラスを維持");
        assertTrue(js.contains("col-6 col-md"), "開始/終了等の圧縮クラスを維持");
        assertTrue(js.contains("col-12 col-md-auto"), "追加ボタン列を維持");
        assertFalse(js.contains("row g-1"), "旧 g-1 一列レイアウトへ戻さない");
    }

    @Test
    @DisplayName("「今日」は端末ローカルではなくAsia/Tokyo基準で判定する")
    void todayIsAsiaTokyo() throws Exception {
        String js = Files.readString(MY_TIMESHEET_JS, StandardCharsets.UTF_8);

        // 海外TZでJST当日が入力不可になったり明日が上限になったりしないよう、
        // 初期月・提出期限・日付上限・未来日検証はすべてJSTの今日を使う。
        assertTrue(js.contains("timeZone: 'Asia/Tokyo'"), "Intl.DateTimeFormatでAsia/Tokyoを指定すること");
        assertTrue(js.contains("function myTodayJst()"), "JSTの今日を返す関数があること");
        assertFalse(js.contains("getLocalDateString"), "端末ローカル日付を使わないこと");
        assertTrue(js.contains("myTodayJst().slice(0, 7)"), "初期月もJST基準であること");
        assertTrue(js.contains("body.workDate > myTodayJst()"), "未来日検証もJST基準であること");
    }

    @Test
    @DisplayName("提出時の未入力平日警告は未来日を数えない")
    void missingWeekdayWarningStopsAtToday() throws Exception {
        String js = Files.readString(MY_TIMESHEET_JS, StandardCharsets.UTF_8);

        // 未来日は入力できないため、月中提出で未来の平日が警告に並ばないよう
        // 集計上限を min(月末, JSTの今日) にし、未来月は0日とする。
        int submit = js.indexOf("function submitMyByMonth(");
        String body = js.substring(submit, js.indexOf("function submitMy(", submit));
        assertTrue(body.contains("Math.min(daysInMonth, Number(today.slice(8, 10)))"),
                "当月は今日までを数えること");
        assertTrue(body.contains("myMonthValue < today.slice(0, 7) ? daysInMonth"),
                "過去月は月末まで数えること");
        assertTrue(body.contains("for (let i = 1; i <= lastDay; i++)"),
                "集計ループが上限日で止まること");
    }

    @Test
    @DisplayName("スマホ幅でもバッジが伸びず日次入力欄にラベルがある（#469）")
    void mobileBadgeAndDailyLabels() throws Exception {
        String js = Files.readString(MY_TIMESHEET_JS, StandardCharsets.UTF_8);

        assertTrue(js.contains("card-header d-flex justify-content-between align-items-center"),
                "カードヘッダは中央揃えでバッジを縦に伸ばさないこと");
        assertTrue(js.contains("badge bg-info align-self-center flex-shrink-0"),
                "ステータスバッジは通常サイズを保つこと");
        for (String name : new String[]{"workDate", "startTime", "endTime", "breakMinutes", "remarks"}) {
            assertTrue(js.contains("id=\"${id('" + name + "')}\""),
                    name + " 入力にラベルと対応するidがあること");
        }
        assertTrue(js.contains("<label class=\"form-label small mb-1\" for=\"${id(name)}\">"),
                "各入力欄にlabel要素があること");
    }
}
