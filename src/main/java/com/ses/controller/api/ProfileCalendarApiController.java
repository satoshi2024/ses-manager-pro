package com.ses.controller.api;

import com.ses.common.result.ApiResult;
import com.ses.service.interview.CalendarConnectionService;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 自分のカレンダー接続（#1256）。管理者は接続の有無と失敗だけ。 */
@RestController
@RequestMapping("/api/profile/calendar-connections")
@RequiredArgsConstructor
@PreAuthorize("isAuthenticated()")
public class ProfileCalendarApiController {

    private final CalendarConnectionService calendarService;

    @GetMapping
    public ApiResult<List<CalendarConnectionService.ConnectionDto>> connections() {
        return ApiResult.success(calendarService.connections());
    }

    @GetMapping("/subscription")
    public ApiResult<CalendarConnectionService.SubscriptionDto> subscription() {
        return ApiResult.success(calendarService.subscription());
    }

    /** 発行/作り直し。URL平文はこの応答だけ（no-store）。 */
    @PostMapping("/subscription")
    public ApiResult<CalendarConnectionService.IssuedSubscription> issue(
            @RequestBody(required = false) SubscriptionOptions request,
            HttpServletResponse response) {
        response.setHeader("Cache-Control", CacheControl.noStore().getHeaderValue());
        SubscriptionOptions options = request == null
                ? new SubscriptionOptions(false, false, false) : request;
        return ApiResult.success(calendarService.issueSubscription(
                Boolean.TRUE.equals(options.includeCustomerName()),
                Boolean.TRUE.equals(options.includeEngineerName()),
                Boolean.TRUE.equals(options.includeMeetingUrl())));
    }

    @PutMapping("/subscription")
    public ApiResult<CalendarConnectionService.SubscriptionDto> updateOptions(
            @RequestBody SubscriptionOptions request) {
        return ApiResult.success(calendarService.updateSubscriptionOptions(
                Boolean.TRUE.equals(request.includeCustomerName()),
                Boolean.TRUE.equals(request.includeEngineerName()),
                Boolean.TRUE.equals(request.includeMeetingUrl())));
    }

    @DeleteMapping("/subscription")
    public ApiResult<Boolean> disable() {
        calendarService.disableSubscription();
        return ApiResult.success(true);
    }

    @DeleteMapping("/{provider}")
    public ApiResult<Boolean> disconnect(@PathVariable String provider) {
        calendarService.disconnect(provider.toUpperCase(java.util.Locale.ROOT));
        return ApiResult.success(true);
    }

    @GetMapping("/admin-overview")
    @PreAuthorize("hasRole('管理者')")
    public ApiResult<List<CalendarConnectionService.AdminConnectionDto>> adminOverview() {
        return ApiResult.success(calendarService.adminOverview());
    }

    public record SubscriptionOptions(Boolean includeCustomerName, Boolean includeEngineerName,
                                      Boolean includeMeetingUrl) {
    }
}
