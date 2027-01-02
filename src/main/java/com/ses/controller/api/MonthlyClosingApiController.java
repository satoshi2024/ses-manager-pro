package com.ses.controller.api;

import com.ses.common.result.ApiResult;
import com.ses.common.util.SecurityUtils;
import com.ses.service.MonthlyClosingService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/**
 * 月次締めチェックリストAPI。
 */
@RestController
@RequestMapping("/api/monthly-closing")
public class MonthlyClosingApiController {

    @Autowired
    private MonthlyClosingService monthlyClosingService;

    @Autowired
    private com.ses.service.approval.ApprovalTargetAdapterRegistry approvalTargetAdapterRegistry;

    @GetMapping("/summary")
    public ApiResult<?> summary(@RequestParam String month) {
        return ApiResult.success(monthlyClosingService.summary(month));
    }

    /** 締め・締め解除の申請は管理者・マネージャーだけ（#1848）。適用時の権限と同じ。 */
    @PreAuthorize("hasAnyRole('管理者','マネージャー')")
    @PostMapping("/confirm")
    public ApiResult<?> confirm(@RequestBody MonthRequest request) {
        java.util.Map<String, Object> command = new java.util.LinkedHashMap<>(); command.put("operation", "confirm"); command.put("month", request.getMonth());
        return ApiResult.success(approvalTargetAdapterRegistry.request("closing.confirm", "MONTHLY_CLOSING", null, command));
    }

    @PreAuthorize("hasAnyRole('管理者','マネージャー')")
    @PostMapping("/reopen")
    public ApiResult<?> reopen(@RequestBody MonthRequest request) {
        // 締め解除は理由必須（#1146）。承認者が理由を見て判断できるよう申請へ残す。
        String reason = request.getReason() == null ? "" : request.getReason().trim();
        if (reason.isEmpty()) {
            throw com.ses.common.exception.BusinessException.of(400, "error.closing.reopenReasonRequired");
        }
        if (reason.length() > 500) {
            throw com.ses.common.exception.BusinessException.of(400, "error.closing.reopenReasonTooLong");
        }
        java.util.Map<String, Object> command = new java.util.LinkedHashMap<>();
        command.put("operation", "reopen"); command.put("month", request.getMonth());
        command.put("reason", reason);
        return ApiResult.success(approvalTargetAdapterRegistry.request("closing.reopen", "MONTHLY_CLOSING", null, command));
    }

    public static class MonthRequest {
        private String month;
        private String reason;
        public String getMonth() { return month; }
        public void setMonth(String month) { this.month = month; }
        public String getReason() { return reason; }
        public void setReason(String reason) { this.reason = reason; }
    }
}
