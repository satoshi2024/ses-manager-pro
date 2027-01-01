package com.ses.controller.api;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.result.ApiResult;
import com.ses.service.interview.InterviewService;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/** 面談の予定API（#1254/#1255）。範囲は service で種類ごとに確かめる。 */
@RestController
@RequestMapping("/api/interviews")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('管理者','営業','HR','マネージャー')")
public class InterviewApiController {

    private final InterviewService interviewService;

    @GetMapping
    public ApiResult<Page<InterviewService.InterviewDto>> list(
            @RequestParam(required = false) String subjectType,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Long organizerUserId,
            @RequestParam(required = false) String kind,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime to,
            @RequestParam(required = false) String subjectName,
            @RequestParam(defaultValue = "1") long current,
            @RequestParam(defaultValue = "20") long size) {
        return ApiResult.success(interviewService.list(subjectType, status, organizerUserId, kind,
                from, to, subjectName, current, size));
    }

    @GetMapping("/subjects")
    public ApiResult<List<InterviewService.SubjectOption>> subjects(@RequestParam String subjectType) {
        return ApiResult.success(interviewService.subjectOptions(subjectType));
    }

    @GetMapping("/{id}")
    public ApiResult<InterviewService.InterviewDto> detail(@PathVariable Long id) {
        return ApiResult.success(interviewService.detail(id));
    }

    @PostMapping
    public ApiResult<InterviewService.InterviewDto> create(@RequestBody InterviewService.SaveRequest request) {
        return ApiResult.success(interviewService.create(request));
    }

    @PutMapping("/{id}")
    public ApiResult<InterviewService.InterviewDto> update(@PathVariable Long id,
                                                           @RequestBody InterviewService.SaveRequest request) {
        return ApiResult.success(interviewService.update(id, request));
    }

    @PostMapping("/{id}/confirm")
    public ApiResult<InterviewService.InterviewDto> confirm(@PathVariable Long id,
                                                            @RequestBody(required = false) VersionRequest request) {
        return ApiResult.success(interviewService.confirm(id, version(request)));
    }

    @PostMapping("/{id}/reschedule")
    public ApiResult<InterviewService.InterviewDto> reschedule(@PathVariable Long id,
                                                               @RequestBody RescheduleRequest request) {
        return ApiResult.success(interviewService.reschedule(id, request.startAt(), request.endAt(),
                request.version()));
    }

    @PostMapping("/{id}/complete")
    public ApiResult<InterviewService.InterviewDto> complete(@PathVariable Long id,
                                                             @RequestBody(required = false) CompleteRequest request) {
        return ApiResult.success(interviewService.complete(id,
                request == null ? null : request.resultMemo(), request == null ? null : request.version()));
    }

    @PostMapping("/{id}/cancel")
    public ApiResult<InterviewService.InterviewDto> cancel(@PathVariable Long id,
                                                           @RequestBody(required = false) VersionRequest request) {
        return ApiResult.success(interviewService.cancel(id, version(request)));
    }

    /** 取消済みの面談を一覧から削除する（#1753）。 */
    @DeleteMapping("/{id}")
    public ApiResult<Boolean> delete(@PathVariable Long id, @RequestParam(required = false) Integer version) {
        interviewService.delete(id, version);
        return ApiResult.success(true);
    }

    @PostMapping("/{id}/no-show")
    public ApiResult<InterviewService.InterviewDto> noShow(@PathVariable Long id,
                                                           @RequestBody(required = false) VersionRequest request) {
        return ApiResult.success(interviewService.noShow(id, version(request)));
    }

    @GetMapping("/next")
    public ApiResult<InterviewService.InterviewDto> next(@RequestParam String subjectType,
                                                         @RequestParam Long subjectId) {
        return ApiResult.success(interviewService.nextForSubject(subjectType, subjectId));
    }

    @GetMapping("/future-count")
    public ApiResult<Map<String, Long>> futureCount(@RequestParam String subjectType,
                                                    @RequestParam Long subjectId) {
        return ApiResult.success(Map.of("count", interviewService.futureCount(subjectType, subjectId)));
    }

    @PostMapping("/cancel-future")
    public ApiResult<Map<String, Integer>> cancelFuture(@RequestBody SubjectRequest request) {
        // 本文がnullでもNullPointerExceptionにせず、対象必須の400へ寄せる（#1437）。
        return ApiResult.success(Map.of("cancelled",
                interviewService.cancelFuture(request == null ? null : request.subjectType(),
                        request == null ? null : request.subjectId())));
    }

    @GetMapping("/{id}/slots")
    public ApiResult<List<InterviewService.SlotDto>> slots(@PathVariable Long id) {
        return ApiResult.success(interviewService.slots(id));
    }

    @PostMapping("/{id}/slots")
    public ApiResult<List<InterviewService.SlotDto>> addSlots(@PathVariable Long id,
                                                              @RequestBody SlotsRequest request) {
        return ApiResult.success(interviewService.addSlots(id, request.slots()));
    }

    @PostMapping("/{id}/slots/{slotId}/confirm")
    public ApiResult<InterviewService.InterviewDto> confirmSlot(@PathVariable Long id,
                                                                @PathVariable Long slotId,
                                                                @RequestBody(required = false) VersionRequest request) {
        return ApiResult.success(interviewService.confirmSlot(id, slotId, version(request)));
    }

    @GetMapping("/{id}/slots/copy-text")
    public ApiResult<Map<String, String>> slotCopyText(@PathVariable Long id,
                                                       @RequestParam(defaultValue = "ja") String language) {
        return ApiResult.success(Map.of("text", interviewService.slotCopyText(id, language)));
    }

    @PostMapping("/{id}/mail-preview")
    public ApiResult<InterviewService.MailPreview> mailPreview(@PathVariable Long id,
                                                               @RequestBody InterviewService.MailRequest request) {
        return ApiResult.success(interviewService.mailPreview(id, request));
    }

    @PostMapping("/{id}/mail")
    public ApiResult<List<InterviewService.MailResultDto>> sendMail(@PathVariable Long id,
                                                                    @RequestBody InterviewService.MailRequest request) {
        return ApiResult.success(interviewService.sendMail(id, request));
    }

    @GetMapping("/{id}/mail")
    public ApiResult<List<InterviewService.MailResultDto>> mailHistory(@PathVariable Long id) {
        return ApiResult.success(interviewService.mailHistory(id));
    }

    private Integer version(VersionRequest request) {
        return request == null ? null : request.version();
    }

    public record VersionRequest(Integer version) {
    }

    public record RescheduleRequest(LocalDateTime startAt, LocalDateTime endAt, Integer version) {
    }

    public record CompleteRequest(String resultMemo, Integer version) {
    }

    public record SubjectRequest(String subjectType, Long subjectId) {
    }

    public record SlotsRequest(List<InterviewService.SlotInput> slots) {
    }
}
