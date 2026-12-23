package com.ses.controller.api;

import com.ses.common.result.ApiResult;
import com.ses.dto.dispatch.EngineerDispatchEmploymentListDto;
import com.ses.dto.dispatch.EngineerDispatchEmploymentSaveRequest;
import com.ses.entity.EngineerDispatchEmployment;
import com.ses.service.EngineerDispatchEmploymentService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 派遣労働者の雇用条件API（#1021）。要員詳細の「派遣の雇用条件」欄から使う。
 * 既存 engineer メニューの api_prefix（/api/engineers）配下に置き、
 * 編集は管理者・HR、参照はマネージャーまで、営業は不可という細分は
 * serviceのrole確認とDataScopeで決める。
 */
@RestController
@RequestMapping("/api/engineers/{engineerId}/dispatch-employment")
@RequiredArgsConstructor
public class EngineerDispatchEmploymentApiController {

    private final EngineerDispatchEmploymentService employmentService;

    @GetMapping
    public ApiResult<EngineerDispatchEmploymentListDto> list(@PathVariable Long engineerId) {
        return ApiResult.success(employmentService.list(engineerId));
    }

    @PostMapping
    public ApiResult<EngineerDispatchEmployment> create(
            @PathVariable Long engineerId,
            @Valid @RequestBody EngineerDispatchEmploymentSaveRequest request) {
        return ApiResult.success(employmentService.create(engineerId, request));
    }

    @PutMapping("/{id}")
    public ApiResult<EngineerDispatchEmployment> update(
            @PathVariable Long engineerId,
            @PathVariable Long id,
            @Valid @RequestBody EngineerDispatchEmploymentSaveRequest request) {
        return ApiResult.success(employmentService.update(engineerId, id, request));
    }

    @DeleteMapping("/{id}")
    public ApiResult<Boolean> delete(@PathVariable Long engineerId, @PathVariable Long id,
                                     @RequestParam(required = false) Integer version) {
        employmentService.delete(engineerId, id, version);
        return ApiResult.success(true);
    }
}
