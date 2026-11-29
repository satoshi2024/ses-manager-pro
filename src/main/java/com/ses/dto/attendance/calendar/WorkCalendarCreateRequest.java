package com.ses.dto.attendance.calendar;

import java.time.LocalDate;
import java.util.List;

/**
 * 暦の登録。
 *
 * @param scopeType      範囲（COMPANY・LEGAL_ENTITY・ORGANIZATION・ENGINEER）
 * @param legalEntityId  法人の番号（LEGAL_ENTITY の時だけ）
 * @param organizationId 組織（ORGANIZATION の時だけ）
 * @param engineerId     要員（ENGINEER の時だけ）
 * @param name           名称
 * @param validFrom      有効期間の始まり
 * @param validTo        有効期間の終わり（必須）
 * @param weekRules      曜日の規則（7件）
 * @param holidayCsv     祝日の一覧（任意。日付,名称）
 * @param holidayDayType 祝日の区分（祝日の一覧がある時）
 * @param copyFromId     複製の元の暦（任意。期間の中にある日を写す）
 * @param confirmed      影響（この範囲の休暇・計算済みの勤怠）を見たうえでの登録か
 */
public record WorkCalendarCreateRequest(
        String scopeType, Long legalEntityId, Long organizationId, Long engineerId, String name,
        LocalDate validFrom, LocalDate validTo, List<WorkCalendarWeekRule> weekRules, String holidayCsv,
        String holidayDayType, Long copyFromId, Boolean confirmed) {
}
