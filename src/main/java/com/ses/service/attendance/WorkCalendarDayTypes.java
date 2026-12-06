package com.ses.service.attendance;

import java.util.Set;

/**
 * 休日の設定で登録できる日の区分。
 *
 * <p>暦を読む側は、勤怠（{@code AttendanceCalculator}: 通常・所定日・所定休日・法定休日だけを受け付ける）、サービスデスクの期限
 * （{@code ServiceSlaCalculator}: 「休」「祝」を含む値を休日、通常・所定日を稼働日に読む）、稼働の見込み
 * （{@code StaffingCapacityServiceImpl}: 通常だけを稼働日に数える）で読む値が違う。3つが同じ意味に読むのは次の3つだけなので、
 * 画面の選択肢も保存もこの3つに限る（所定日・平日・休日は登録できない。既にある所定日は複製の時に通常へ読み替える）。</p>
 */
public final class WorkCalendarDayTypes {

    /** 稼働日。 */
    public static final String WORKING = "通常";
    /** 会社が定めた休日（働いた時間は時間外として数える）。 */
    public static final String SCHEDULED_HOLIDAY = "所定休日";
    /** 法律で定められた休日（働いた時間は休日労働として数える）。 */
    public static final String LEGAL_HOLIDAY = "法定休日";

    /** 既存の行に残り得る、通常と同じ意味の値。 */
    static final String LEGACY_WORKING = "所定日";

    private static final Set<String> REGISTRABLE = Set.of(WORKING, SCHEDULED_HOLIDAY, LEGAL_HOLIDAY);

    private WorkCalendarDayTypes() {
    }

    public static boolean isRegistrable(String dayType) {
        return dayType != null && REGISTRABLE.contains(dayType);
    }

    public static boolean isHoliday(String dayType) {
        return SCHEDULED_HOLIDAY.equals(dayType) || LEGAL_HOLIDAY.equals(dayType);
    }

    /** 複製の時の読替え（所定日→通常）。登録できない値は null。 */
    public static String normalizeForCopy(String dayType) {
        if (LEGACY_WORKING.equals(dayType)) {
            return WORKING;
        }
        return isRegistrable(dayType) ? dayType : null;
    }
}
