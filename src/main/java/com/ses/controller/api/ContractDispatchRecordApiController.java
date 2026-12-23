package com.ses.controller.api;

import com.ses.common.result.ApiResult;
import com.ses.dto.dispatch.DispatchRecordDto;
import com.ses.dto.dispatch.DispatchRecordSaveRequest;
import com.ses.service.DispatchRecordService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 契約詳細「派遣の記録」API（#1022）。
 * kind は complaints / trainings / consultings / stability。
 * 権限はserviceでも確かめる（管理者・HRは全部、マネージャーは区分と日付だけ、営業・要員は403）。
 */
@RestController
@RequestMapping("/api/contracts/{contractId}/dispatch-records")
@RequiredArgsConstructor
public class ContractDispatchRecordApiController {

    private final DispatchRecordService dispatchRecordService;

    @GetMapping("/{kind}")
    public ApiResult<List<DispatchRecordDto>> list(@PathVariable Long contractId, @PathVariable String kind) {
        return ApiResult.success(dispatchRecordService.listByContract(contractId, kind));
    }

    @PostMapping("/{kind}")
    public ApiResult<DispatchRecordDto> create(@PathVariable Long contractId, @PathVariable String kind,
                                               @Valid @RequestBody DispatchRecordSaveRequest request) {
        return ApiResult.success(dispatchRecordService.createByContract(contractId, kind, request));
    }

    @PostMapping("/{kind}/{eventId}/correct")
    public ApiResult<DispatchRecordDto> correct(@PathVariable Long contractId, @PathVariable String kind,
                                                @PathVariable String eventId,
                                                @Valid @RequestBody DispatchRecordSaveRequest request) {
        return ApiResult.success(dispatchRecordService.correctByContract(contractId, kind, eventId, request));
    }

    @PostMapping("/{kind}/{eventId}/cancel")
    public ApiResult<DispatchRecordDto> cancel(@PathVariable Long contractId, @PathVariable String kind,
                                               @PathVariable String eventId,
                                               @Valid @RequestBody DispatchRecordSaveRequest request) {
        return ApiResult.success(dispatchRecordService.cancelByContract(contractId, kind, eventId, request));
    }

    @GetMapping("/{kind}/{eventId}/history")
    public ApiResult<List<DispatchRecordDto>> history(@PathVariable Long contractId, @PathVariable String kind,
                                                      @PathVariable String eventId) {
        return ApiResult.success(dispatchRecordService.historyByContract(contractId, kind, eventId));
    }
}
