package com.ses.controller.api;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.ses.common.result.ApiResult;
import com.ses.dto.attendance.calendar.WorkCalendarCreateRequest;
import com.ses.dto.attendance.calendar.WorkCalendarDaysRequest;
import com.ses.dto.attendance.calendar.WorkCalendarDetailDto;
import com.ses.dto.attendance.calendar.WorkCalendarDto;
import com.ses.dto.attendance.calendar.WorkCalendarGenerateRequest;
import com.ses.dto.attendance.calendar.WorkCalendarHolidayRequest;
import com.ses.dto.attendance.calendar.WorkCalendarSaveResult;
import com.ses.dto.attendance.calendar.WorkCalendarStatusRequest;
import com.ses.dto.attendance.calendar.WorkCalendarUpdateRequest;
import com.ses.service.attendance.WorkCalendarAdminService;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/**
 * 休日の設定（勤務の暦）の API。参照は管理者と HR、登録・変更は管理者だけ（{@code SecurityConfig} の method 別の静的制限、
 * {@code ActionPermissionResolver} の {@code work-calendar}、menu の付与と重ねる）。
 */
@RestController
@RequestMapping("/api/work-calendars")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('管理者','HR')")
public class WorkCalendarApiController {

    private final WorkCalendarAdminService workCalendarAdminService;

    @GetMapping
    public ApiResult<IPage<WorkCalendarDto>> list(
            @RequestParam(defaultValue = "1") long current,
            @RequestParam(defaultValue = "20") long size,
            @RequestParam(required = false) String scopeType,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String keyword) {
        return ApiResult.success(workCalendarAdminService.page(current, size, scopeType, status, keyword));
    }

    @GetMapping("/{id}")
    public ApiResult<WorkCalendarDetailDto> detail(
            @PathVariable Long id,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return ApiResult.success(workCalendarAdminService.detail(id, from, to));
    }

    @PostMapping
    @PreAuthorize("hasRole('管理者')")
    public ApiResult<WorkCalendarSaveResult> create(@RequestBody WorkCalendarCreateRequest request) {
        return ApiResult.success(workCalendarAdminService.create(request));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasRole('管理者')")
    public ApiResult<WorkCalendarSaveResult> update(@PathVariable Long id,
                                                    @RequestBody WorkCalendarUpdateRequest request) {
        return ApiResult.success(workCalendarAdminService.update(id, request));
    }

    @PutMapping("/{id}/status")
    @PreAuthorize("hasRole('管理者')")
    public ApiResult<WorkCalendarSaveResult> status(@PathVariable Long id,
                                                    @RequestBody WorkCalendarStatusRequest request) {
        return ApiResult.success(workCalendarAdminService.changeStatus(id, request));
    }

    @PostMapping("/{id}/days/generate")
    @PreAuthorize("hasRole('管理者')")
    public ApiResult<WorkCalendarSaveResult> generate(@PathVariable Long id,
                                                      @RequestBody WorkCalendarGenerateRequest request) {
        return ApiResult.success(workCalendarAdminService.generate(id, request));
    }

    @PutMapping("/{id}/days")
    @PreAuthorize("hasRole('管理者')")
    public ApiResult<WorkCalendarSaveResult> saveDays(@PathVariable Long id,
                                                      @RequestBody WorkCalendarDaysRequest request) {
        return ApiResult.success(workCalendarAdminService.saveDays(id, request));
    }

    @PostMapping("/{id}/holidays")
    @PreAuthorize("hasRole('管理者')")
    public ApiResult<WorkCalendarSaveResult> applyHolidays(@PathVariable Long id,
                                                           @RequestBody WorkCalendarHolidayRequest request) {
        return ApiResult.success(workCalendarAdminService.applyHolidays(id, request));
    }
}
