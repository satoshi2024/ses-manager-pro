package com.ses.dto.attendance.calendar;

import lombok.Data;

import java.util.List;

/**
 * 保存の結果。{@code saved=false} は、影響の確認（{@code confirmed}）が無いため何も書いていないことを表す。
 */
@Data
public class WorkCalendarSaveResult {
    private boolean saved;
    private Long id;
    private Integer version;
    /** 変わった日の件数。 */
    private int changedDays;
    /** 変わる日に、この暦で計算済みの勤怠の件数（計算済みの値は変わらない）。 */
    private long attendanceDays;
    /** そのうち、提出済み・承認済み・締め済みの月の件数。 */
    private long confirmedAttendanceDays;
    /**
     * 変わる日に掛かる、この範囲の申請中・差戻しの休暇の件数（上の範囲の暦が優先される分を除いた上限）。承認の時に、変わった後の暦で
     * 休暇の分を計算する。
     */
    private long pendingLeaves;
    /** 同じく承認済みの休暇の件数。月へ加えた分は変わらない（取消は承認した時の分を戻す）。 */
    private long approvedLeaves;
    /** 保存すると、今日を含む有効な全社の暦が無くなる。 */
    private boolean companyWideUncovered;
    /** 保存すると、この範囲（法人・組織・個人）の今日を含む有効な暦が無くなる。 */
    private boolean scopeUncovered;
    /** 期間を変えた後・有効にした後の、日が未登録の日数（未登録の日は、勤怠を入力できず、休暇は0分になる）。 */
    private long missingDays;
    /** 祝日の一覧のうち、暦の有効期間の外で使わなかった件数。 */
    private int skippedHolidays;
    /** 祝日の一覧の読めなかった行（行番号）。 */
    private List<Integer> invalidHolidayLines;
}
