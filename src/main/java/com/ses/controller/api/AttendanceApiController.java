package com.ses.controller.api;

import com.ses.common.result.ApiResult;
import com.ses.dto.attendance.AttendanceDayRequest;
import com.ses.dto.attendance.AttendanceOverviewDto;
import com.ses.dto.attendance.AttendanceReopenRequest;
import com.ses.dto.attendance.AttendanceWithdrawRequest;
import com.ses.service.AttendanceService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 雇用勤怠API。レスポンスはentityではなくDTOだけを返す。 */
@RestController
@RequiredArgsConstructor
public class AttendanceApiController {

    private final AttendanceService attendanceService;

    @GetMapping("/api/my/attendance")
    public ApiResult<AttendanceOverviewDto> mine(@RequestParam String month) {
        return ApiResult.success(attendanceService.mine(month));
    }

    @PostMapping("/api/my/attendance/daily")
    public ApiResult<Void> saveMyDay(@RequestBody AttendanceDayRequest request) {
        attendanceService.saveMyDay(request);
        return ApiResult.success(null);
    }

    @DeleteMapping("/api/my/attendance/daily")
    public ApiResult<Void> deleteMyDay(@RequestParam String month, @RequestParam String workDate) {
        attendanceService.deleteMyDay(month, workDate);
        return ApiResult.success(null);
    }

    @PostMapping("/api/my/attendance/submit")
    public ApiResult<Void> submitMyMonth(@RequestParam String month) {
        attendanceService.submitMyMonth(month);
        return ApiResult.success(null);
    }

    /** 本人による承認前の提出取下げ（#1779）。対象はログイン要員本人の月次だけ。 */
    @PostMapping("/api/my/attendance/withdraw")
    public ApiResult<Void> withdrawMyMonth(@RequestBody AttendanceWithdrawRequest request) {
        attendanceService.withdrawMyMonth(request == null ? null : request.getMonth(),
                request == null ? null : request.getReason());
        return ApiResult.success(null);
    }

    @GetMapping("/api/work-records/attendance")
    public ApiResult<AttendanceOverviewDto> management(
            @RequestParam String month,
            @RequestParam(required = false) Long current,
            @RequestParam(required = false) Long size) {
        return ApiResult.success(attendanceService.management(month, current, size));
    }

    @GetMapping("/api/work-records/attendance/{engineerId}/days")
    public ApiResult<java.util.List<com.ses.dto.attendance.AttendanceDayDto>> managementDays(
            @PathVariable Long engineerId, @RequestParam String month) {
        return ApiResult.success(attendanceService.managementDays(engineerId, month));
    }

    /** 代行入力（#1757）。管理者・HRのみ（serviceでロール・法人scopeを検証）。 */
    @PostMapping("/api/work-records/attendance/{engineerId}/proxy-day")
    public ApiResult<Void> saveDayOnBehalf(@PathVariable Long engineerId,
                                           @RequestBody AttendanceDayRequest request) {
        attendanceService.saveDayOnBehalf(engineerId, request);
        return ApiResult.success(null);
    }

    /** 代行提出（#1757）。管理者・HRのみ。代行者は自己承認できない。 */
    @PostMapping("/api/work-records/attendance/{engineerId}/proxy-submit")
    public ApiResult<Void> submitMonthOnBehalf(@PathVariable Long engineerId,
                                               @RequestParam String month) {
        attendanceService.submitMonthOnBehalf(engineerId, month);
        return ApiResult.success(null);
    }

    @PostMapping("/api/work-records/attendance/{engineerId}/reject")
    public ApiResult<Void> reject(@PathVariable Long engineerId, @RequestParam String month) {
        attendanceService.reject(engineerId, month);
        return ApiResult.success(null);
    }

    @PostMapping("/api/work-records/attendance/{engineerId}/approve")
    public ApiResult<Void> approve(@PathVariable Long engineerId, @RequestParam String month) {
        attendanceService.approve(engineerId, month);
        return ApiResult.success(null);
    }

    @PostMapping("/api/work-records/attendance/{engineerId}/close")
    public ApiResult<Void> close(@PathVariable Long engineerId, @RequestParam String month) {
        attendanceService.close(engineerId, month);
        return ApiResult.success(null);
    }

    @PostMapping("/api/work-records/attendance/{engineerId}/reopen")
    public ApiResult<Void> reopen(@PathVariable Long engineerId,
                                  @RequestBody AttendanceReopenRequest request) {
        attendanceService.reopen(engineerId, request == null ? null : request.getMonth(),
                request == null ? null : request.getReason());
        return ApiResult.success(null);
    }
}
