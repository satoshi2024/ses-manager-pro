package com.ses.controller.api;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.result.ApiResult;
import com.ses.dto.WorkRecordGridDto;
import com.ses.dto.workrecord.PendingApprovalSummaryDto;
import com.ses.entity.WorkRecord;
import com.ses.entity.WorkRecordDaily;
import com.ses.service.TimesheetPdfService;
import com.ses.service.WorkRecordService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import jakarta.validation.Valid;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;

@RestController
@RequestMapping("/api/work-records")
@RequiredArgsConstructor
public class WorkRecordApiController {

    private final WorkRecordService workRecordService;
    private final TimesheetPdfService timesheetPdfService;

    /** 原価閲覧（#626）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.AuthorizationService authorizationService;

    private boolean canViewCost(org.springframework.security.core.Authentication authentication) {
        return com.ses.service.security.ContractCostVisibility.canView(authorizationService, authentication);
    }
    @GetMapping("/grid")
    public ApiResult<List<WorkRecordGridDto>> getGrid(@RequestParam String month,
            org.springframework.security.core.Authentication authentication) {
        List<WorkRecordGridDto> rows = workRecordService.monthlyGrid(month);
        if (!canViewCost(authentication)) {
            com.ses.service.security.ContractCostVisibility.maskWorkRecordGrid(rows);
        }
        return ApiResult.success(rows);
    }

    @GetMapping("/grid/page")
    public ApiResult<Page<WorkRecordGridDto>> getGridPage(
            @RequestParam String month,
            @RequestParam(required = false) Long current,
            @RequestParam(required = false) Long size,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String status,
            org.springframework.security.core.Authentication authentication) {
        Page<WorkRecordGridDto> page = workRecordService.monthlyGridPage(month, current, size, keyword, status);
        if (!canViewCost(authentication)) {
            com.ses.service.security.ContractCostVisibility.maskWorkRecordGrid(page.getRecords());
        }
        return ApiResult.success(page);
    }

    /**
     * 承認滞留の可視化（読み取り専用・トラックA3）。対象月の提出済（未承認）件数と滞留日数を返す。
     * 状態遷移は一切行わない。組織scopeは {@link WorkRecordService#pendingApprovalSummary} 内で
     * 月次グリッドと同じ集計基準の SQL 条件により絞り込む（全件 monthlyGrid → filter → subList は使わない）。
     * 滞留日数は t_work_record.updated_at（提出済へ遷移した際にDBのON UPDATE CURRENT_TIMESTAMPで
     * 自動更新される）を基準にする。提出済のレコードは編集不可のため、承認・差戻しされるまで
     * updated_at は提出時刻のまま変わらない。
     */
    @GetMapping("/pending-approval-summary")
    public ApiResult<PendingApprovalSummaryDto> pendingApprovalSummary(
            @RequestParam String month,
            @RequestParam(required = false) Long current,
            @RequestParam(required = false) Long size) {
        return ApiResult.success(workRecordService.pendingApprovalSummary(month, current, size));
    }

    @PutMapping
    public ApiResult<WorkRecord> saveHours(@Valid @RequestBody com.ses.dto.workrecord.WorkRecordSaveRequest request,
            org.springframework.security.core.Authentication authentication) {
        WorkRecord saved = workRecordService.saveHours(
                request.getContractId(),
                request.getWorkMonth(),
                request.getActualHours(),
                request.getRemarks(),
                request.getVersion()
        );
        // 保存応答の支払額も原価から計算されるため、閲覧権限が無ければ伏せる（#626）。
        if (saved != null && !canViewCost(authentication)) {
            saved.setPaymentAmount(null);
        }
        return ApiResult.success(saved);
    }

    @PostMapping("/confirm")
    @PreAuthorize("hasRole('管理者')")
    public ApiResult<Void> confirmMonth(@RequestParam String month) {
        workRecordService.confirmMonth(month);
        return ApiResult.success(null);
    }

    /**
     * 月次確定の解除（管理者のみ。#1111）。
     * SecurityConfig の requestMatchers でも管理者に制限しており二重防御。
     * 理由は必須で、URL（アクセスログ等）に残らないよう本文で受ける。
     * workRecordId を付けるとその1件だけ、付けなければ月の確定行すべてを解除する。
     * 理由の必須・上限は service 側でも検証するため、本文なし・空理由は400になる。
     */
    @PostMapping("/reopen")
    @PreAuthorize("hasRole('管理者')")
    public ApiResult<Void> reopenMonth(@RequestParam String month,
                                       @RequestBody(required = false) ReopenRequest request) {
        String reason = request == null ? null : request.getReason();
        if (request != null && request.getWorkRecordId() != null) {
            workRecordService.reopenOne(request.getWorkRecordId(), month, reason);
        } else {
            workRecordService.reopenMonth(month, reason);
        }
        return ApiResult.success(null);
    }

    public static class ReopenRequest {
        private Long workRecordId;
        private String reason;
        public Long getWorkRecordId() { return workRecordId; }
        public void setWorkRecordId(Long workRecordId) { this.workRecordId = workRecordId; }
        public String getReason() { return reason; }
        public void setReason(String reason) { this.reason = reason; }
    }

    // ===== 承認側（engineer-self-service-timesheet / P1） =====

    /**
     * ログイン紐付けの無い要員の代理提出（#733）。紐付けのある要員は本人の
     * マイ勤怠から提出するためservice側で拒否する。組織・担当scopeもserviceで検証する。
     */
    @PostMapping("/{id}/submit")
    @PreAuthorize("hasAnyRole('管理者', '営業', 'マネージャー')")
    public ApiResult<Void> submitOnBehalf(@PathVariable Long id) {
        workRecordService.submitOnBehalf(id);
        return ApiResult.success(null);
    }

    @PostMapping("/{id}/approve")
    public ApiResult<Void> approve(@PathVariable Long id) {
        workRecordService.approve(id);
        return ApiResult.success(null);
    }

    @PostMapping("/{id}/reject")
    public ApiResult<Void> reject(@PathVariable Long id, @RequestBody RejectRequest request) {
        workRecordService.reject(id, request.getComment());
        return ApiResult.success(null);
    }

    @GetMapping("/{id}/daily")
    public ApiResult<List<WorkRecordDaily>> daily(@PathVariable Long id) {
        return ApiResult.success(workRecordService.listDaily(id));
    }

    @GetMapping("/{id}/report.pdf")
    public ResponseEntity<byte[]> report(@PathVariable Long id,
                                         @org.springframework.web.bind.annotation.RequestParam(required = false) String lang,
                                         java.util.Locale locale) {
        workRecordService.assertAllowed(id);
        java.util.Locale target = (lang != null && !lang.isBlank())
                ? java.util.Locale.forLanguageTag(lang)
                : (locale != null ? locale : java.util.Locale.JAPANESE);
        byte[] bytes = timesheetPdfService.generate(id, target);
        String fileName = "作業報告書_" + id + ".pdf";
        String encoded = URLEncoder.encode(fileName, StandardCharsets.UTF_8).replace("+", "%20");
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename*=UTF-8''" + encoded)
                .body(bytes);
    }

    public static class RejectRequest {
        private String comment;
        public String getComment() { return comment; }
        public void setComment(String comment) { this.comment = comment; }
    }
}
