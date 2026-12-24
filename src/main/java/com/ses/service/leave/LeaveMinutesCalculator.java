package com.ses.service.leave;

import com.ses.common.exception.BusinessException;
import com.ses.entity.LeaveRequest;
import com.ses.service.attendance.AttendanceCalculator;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 休暇申請の分計算（T071）。所定時間は勤務日asOfの勤務カレンダーを正とし、
 * 半休は所定の半分、時間休は時刻差、全日種別は所定分の合計で算定する。
 * カレンダー未解決・不正区間はfail-closedで拒否する。
 */
public final class LeaveMinutesCalculator {

    public static final String FULL_DAY = "full";
    public static final String HALF_DAY = "half";
    public static final String HOURLY = "hourly";

    private LeaveMinutesCalculator() {
    }

    /** 有給の残数を共有する種別（#1133）。半休・時間休は有給の取得形態であり、独立した残数を持たない。 */
    public static final String PAID_LEAVE = "有給";
    private static final java.util.List<String> PAID_LEAVE_GROUP = java.util.List.of("有給", "半休", "時間休");

    /**
     * 残数台帳上の種別（#1133）。半休・時間休は有給残数から申請分（240分・120分等）を引くため、
     * 付与・残数判定・消化はすべて有給として扱う。他の種別はそのまま。
     */
    public static String balanceType(String leaveType) {
        return PAID_LEAVE_GROUP.contains(leaveType) ? PAID_LEAVE : leaveType;
    }

    /**
     * 同じ残数を共有する種別群（#1133）。旧データの半休・時間休名義の付与／消化／申請中分も
     * 有給残数へ合算するため、残数・申請中分の集計はこの群で引く。
     */
    public static java.util.List<String> balanceGroupTypes(String leaveType) {
        return PAID_LEAVE.equals(balanceType(leaveType)) ? PAID_LEAVE_GROUP : java.util.List.of(leaveType);
    }

    /** 休暇種別ごとの日次計上区分。時間休のみ時刻を持つ。 */
    public static String allocationType(String leaveType) {
        return switch (leaveType) {
            case "半休" -> HALF_DAY;
            case "時間休" -> HOURLY;
            default -> FULL_DAY;
        };
    }

    /**
     * 申請の日次分（日付→分）を計算する。全日種別は所定分（NULL=休日は0）、
     * 半休は所定の半分（切り捨て）、時間休は当日の時刻差。
     */
    public static Map<LocalDate, Integer> dayMinutes(LeaveRequest leave, AttendanceCalculator calculator) {
        String type = allocationType(leave.getLeaveType());
        Map<LocalDate, Integer> result = new LinkedHashMap<>();
        if (HOURLY.equals(type)) {
            if (leave.getStartTime() == null || leave.getEndTime() == null
                    || !leave.getEndTime().isAfter(leave.getStartTime())) {
                throw BusinessException.of(400, "error.leave.invalidTime");
            }
            // #639: 時間休もカレンダーを通す。当日の定義行が無い・区分不正・カレンダー未解決は
            // 全日・半休と同じく fail-closed で拒否する（未定義日だけ時間休が素通りしていた）。
            // 定義済みの休日（所定なし=null）は従来どおり時刻差で受け付ける口径を変えない。
            calculator.scheduledMinutesOrNull(leave.getStartDate(), leave.getEngineerId(),
                    leave.getLegalEntityId(), leave.getOrganizationId());
            int minutes = (int) ChronoUnit.MINUTES.between(leave.getStartTime(), leave.getEndTime());
            result.put(leave.getStartDate(), minutes);
            return result;
        }
        for (LocalDate date = leave.getStartDate(); !date.isAfter(leave.getEndDate()); date = date.plusDays(1)) {
            Integer scheduled = calculator.scheduledMinutesOrNull(date, leave.getEngineerId(),
                    leave.getLegalEntityId(), leave.getOrganizationId());
            int minutes = HALF_DAY.equals(type) ? (scheduled == null ? 0 : scheduled) / 2
                    : (scheduled == null ? 0 : scheduled);
            result.put(date, minutes);
        }
        return result;
    }
}
