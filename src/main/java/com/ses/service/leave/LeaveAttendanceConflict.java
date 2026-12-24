package com.ses.service.leave;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.entity.AttendanceMonth;
import com.ses.entity.EmployeeAttendance;
import com.ses.entity.LeaveRequest;
import com.ses.mapper.AttendanceMonthMapper;
import com.ses.mapper.EmployeeAttendanceMapper;

import java.util.List;

/**
 * 休暇と勤怠記録の競合判定（#1134）。
 *
 * <p>出勤記録がある日の全日休暇と、勤怠が承認済の月の休暇は、申請時・承認時の双方で止める。
 * 止めないと同じ日に実働と有給が両方残り、承認済の月の {@code leave_minutes} が後から変わる。
 * 半休は残り半日の出勤と両立し得るため出勤記録だけでは止めず、時間休は出退勤時刻と
 * 重なる場合だけ止める。承認済の月は取得形態によらず止め、勤怠の差戻しを先に求める。</p>
 */
public final class LeaveAttendanceConflict {

    /** 勤怠月の承認済status（AttendanceServiceImpl.APPROVED と同じ値）。 */
    public static final String MONTH_APPROVED = "承認済";

    private LeaveAttendanceConflict() {
    }

    /** 競合があれば理由付きで拒否する。mapperが未配線のsliceでは判定できないため素通しする。 */
    public static void assertNoConflict(LeaveRequest leave, EmployeeAttendanceMapper attendanceMapper,
                                        AttendanceMonthMapper monthMapper) {
        String conflict = conflictKey(leave, attendanceMapper, monthMapper);
        if (conflict != null) {
            throw BusinessException.of(400, conflict);
        }
    }

    /** 競合の理由key（無ければnull）。承認画面の注意表示にも使う。 */
    public static String conflictKey(LeaveRequest leave, EmployeeAttendanceMapper attendanceMapper,
                                     AttendanceMonthMapper monthMapper) {
        if (leave == null || leave.getEngineerId() == null
                || leave.getStartDate() == null || leave.getEndDate() == null) {
            return null;
        }
        if (monthMapper != null) {
            List<AttendanceMonth> months = monthMapper.selectList(new LambdaQueryWrapper<AttendanceMonth>()
                    .eq(AttendanceMonth::getEngineerId, leave.getEngineerId())
                    .ge(AttendanceMonth::getWorkMonth, leave.getStartDate().withDayOfMonth(1))
                    .le(AttendanceMonth::getWorkMonth, leave.getEndDate().withDayOfMonth(1))
                    .eq(AttendanceMonth::getStatus, MONTH_APPROVED));
            if (months != null && !months.isEmpty()) {
                return "error.leave.attendanceMonthApproved";
            }
        }
        if (attendanceMapper == null) {
            return null;
        }
        String allocation = leave.getLeaveType() == null ? LeaveMinutesCalculator.FULL_DAY
                : LeaveMinutesCalculator.allocationType(leave.getLeaveType());
        if (LeaveMinutesCalculator.HALF_DAY.equals(allocation)) {
            return null;
        }
        List<EmployeeAttendance> days = attendanceMapper.selectList(new LambdaQueryWrapper<EmployeeAttendance>()
                .eq(EmployeeAttendance::getEngineerId, leave.getEngineerId())
                .ge(EmployeeAttendance::getWorkDate, leave.getStartDate())
                .le(EmployeeAttendance::getWorkDate, leave.getEndDate()));
        if (days == null) {
            return null;
        }
        for (EmployeeAttendance day : days) {
            if (!hasWorked(day)) {
                continue;
            }
            if (LeaveMinutesCalculator.HOURLY.equals(allocation)) {
                // 時刻が分からない記録は重なりを否定できないため止める。
                if (day.getClockIn() == null || day.getClockOut() == null
                        || leave.getStartTime() == null || leave.getEndTime() == null
                        || (leave.getStartTime().isBefore(day.getClockOut())
                        && day.getClockIn().isBefore(leave.getEndTime()))) {
                    return "error.leave.attendanceRecordExists";
                }
            } else {
                return "error.leave.attendanceRecordExists";
            }
        }
        return null;
    }

    /** 出勤の実績がある記録か（出勤時刻、または実働分のいずれか）。 */
    private static boolean hasWorked(EmployeeAttendance day) {
        return day.getClockIn() != null
                || positive(day.getRegularMinutes()) || positive(day.getOvertimeMinutes())
                || positive(day.getHolidayMinutes());
    }

    private static boolean positive(Integer minutes) {
        return minutes != null && minutes > 0;
    }
}
