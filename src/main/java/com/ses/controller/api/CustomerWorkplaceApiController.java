package com.ses.controller.api;

import com.ses.common.result.ApiResult;
import com.ses.dto.workplace.WorkplaceDto;
import com.ses.dto.workplace.WorkplaceLimitationNoticeCreateRequest;
import com.ses.dto.workplace.WorkplaceLimitationNoticeDto;
import com.ses.dto.workplace.WorkplaceSaveRequest;
import com.ses.dto.workplace.WorkplaceUnitDto;
import com.ses.dto.workplace.WorkplaceUnitSaveRequest;
import com.ses.service.WorkplaceService;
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

import java.util.List;

/**
 * 顧客配下の就業事業所・組織単位・抵触日通知API（#1020）。
 * ロールとデータスコープの確認は service 層で行う。
 */
@RestController
@RequestMapping("/api/customers/{customerId}/workplaces")
@RequiredArgsConstructor
public class CustomerWorkplaceApiController {

    private final WorkplaceService workplaceService;

    @GetMapping
    public ApiResult<List<WorkplaceDto>> list(@PathVariable Long customerId) {
        return ApiResult.success(workplaceService.list(customerId));
    }

    @PostMapping
    public ApiResult<WorkplaceDto> create(@PathVariable Long customerId,
                                          @Valid @RequestBody WorkplaceSaveRequest request) {
        return ApiResult.success(workplaceService.create(customerId, request));
    }

    @PutMapping("/{id}")
    public ApiResult<WorkplaceDto> update(@PathVariable Long customerId, @PathVariable Long id,
                                          @Valid @RequestBody WorkplaceSaveRequest request) {
        return ApiResult.success(workplaceService.update(customerId, id, request));
    }

    @DeleteMapping("/{id}")
    public ApiResult<Void> delete(@PathVariable Long customerId, @PathVariable Long id,
                                  @RequestParam(required = false) Integer version) {
        workplaceService.delete(customerId, id, version);
        return ApiResult.success(null);
    }

    @PostMapping("/{id}/units")
    public ApiResult<WorkplaceUnitDto> createUnit(@PathVariable Long customerId, @PathVariable Long id,
                                                  @Valid @RequestBody WorkplaceUnitSaveRequest request) {
        return ApiResult.success(workplaceService.createUnit(customerId, id, request));
    }

    @PutMapping("/{id}/units/{unitId}")
    public ApiResult<WorkplaceUnitDto> updateUnit(@PathVariable Long customerId, @PathVariable Long id,
                                                  @PathVariable Long unitId,
                                                  @Valid @RequestBody WorkplaceUnitSaveRequest request) {
        return ApiResult.success(workplaceService.updateUnit(customerId, id, unitId, request));
    }

    @DeleteMapping("/{id}/units/{unitId}")
    public ApiResult<Void> deleteUnit(@PathVariable Long customerId, @PathVariable Long id,
                                      @PathVariable Long unitId,
                                      @RequestParam(required = false) Integer version) {
        workplaceService.deleteUnit(customerId, id, unitId, version);
        return ApiResult.success(null);
    }

    @GetMapping("/{id}/limitation-notices")
    public ApiResult<List<WorkplaceLimitationNoticeDto>> listLimitationNotices(
            @PathVariable Long customerId, @PathVariable Long id) {
        return ApiResult.success(workplaceService.listLimitationNotices(customerId, id));
    }

    @PostMapping("/{id}/limitation-notices")
    public ApiResult<WorkplaceLimitationNoticeDto> createLimitationNotice(
            @PathVariable Long customerId, @PathVariable Long id,
            @Valid @RequestBody WorkplaceLimitationNoticeCreateRequest request) {
        return ApiResult.success(workplaceService.createLimitationNotice(customerId, id, request));
    }
}
