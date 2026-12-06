package com.ses.dto.attendance.calendar;

import java.time.LocalDate;

/**
 * 暦の名称・有効期間の変更（範囲は変えない）。
 *
 * @param version   編集の元の版（楽観 lock）
 * @param confirmed 影響（計算済みの勤怠・当日の全社の暦）を見たうえでの保存か
 */
public record WorkCalendarUpdateRequest(String name, LocalDate validFrom, LocalDate validTo, Integer version,
                                        Boolean confirmed) {
}
