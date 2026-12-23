package com.ses.controller.api;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.result.ApiResult;
import com.ses.dto.dispatch.DispatchRecordBulkTrainingRequest;
import com.ses.dto.dispatch.DispatchRecordDto;
import com.ses.dto.dispatch.DispatchRecordOptionsDto;
import com.ses.dto.dispatch.DispatchRecordSaveRequest;
import com.ses.service.DispatchRecordService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

/**
 * 「派遣管理」の記録タブAPI（#1022）。要員起点の登録（契約に付かない訓練など）と全体の一覧。
 * 到達可否はmenu・action権限（dispatch-management.*、管理者とHR）とserviceのrole確認の両方で決まる。
 */
@RestController
@RequestMapping("/api/dispatch-management/records")
@RequiredArgsConstructor
public class DispatchRecordApiController {

    private final DispatchRecordService dispatchRecordService;

    @GetMapping
    public ApiResult<Page<DispatchRecordDto>> list(
            @RequestParam(required = false) String kind,
            @RequestParam(required = false) Long workerId,
            @RequestParam(required = false) Long customerId,
            @RequestParam(required = false) Long contractId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "1") long current,
            @RequestParam(defaultValue = "20") long size) {
        return ApiResult.success(dispatchRecordService.listOverall(
                kind, workerId, customerId, contractId, from, to, current, size));
    }

    @GetMapping("/options")
    public ApiResult<DispatchRecordOptionsDto> options() {
        return ApiResult.success(dispatchRecordService.options());
    }

    @PostMapping("/trainings/bulk")
    public ApiResult<List<DispatchRecordDto>> createTrainingsBulk(
            @Valid @RequestBody DispatchRecordBulkTrainingRequest request) {
        return ApiResult.success(dispatchRecordService.createTrainingsBulk(request));
    }

    @PostMapping("/{kind}")
    public ApiResult<DispatchRecordDto> create(@PathVariable String kind,
                                               @Valid @RequestBody DispatchRecordSaveRequest request) {
        return ApiResult.success(dispatchRecordService.createOverall(kind, request));
    }

    @PostMapping("/{kind}/{eventId}/correct")
    public ApiResult<DispatchRecordDto> correct(@PathVariable String kind, @PathVariable String eventId,
                                                @Valid @RequestBody DispatchRecordSaveRequest request) {
        return ApiResult.success(dispatchRecordService.correctOverall(kind, eventId, request));
    }

    @PostMapping("/{kind}/{eventId}/cancel")
    public ApiResult<DispatchRecordDto> cancel(@PathVariable String kind, @PathVariable String eventId,
                                               @Valid @RequestBody DispatchRecordSaveRequest request) {
        return ApiResult.success(dispatchRecordService.cancelOverall(kind, eventId, request));
    }

    @GetMapping("/{kind}/{eventId}/history")
    public ApiResult<List<DispatchRecordDto>> history(@PathVariable String kind, @PathVariable String eventId) {
        return ApiResult.success(dispatchRecordService.historyOverall(kind, eventId));
    }
}
