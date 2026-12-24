package com.ses.controller.api;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.ses.common.result.ApiResult;
import com.ses.common.util.SecurityUtils;
import com.ses.entity.AssetInventoryItem;
import com.ses.entity.AssetInventoryRun;
import com.ses.service.AssetInventoryService;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;

@Slf4j
@RestController
@RequestMapping("/api/asset-inventory")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('管理者', 'HR', 'マネージャー')")
public class AssetInventoryApiController {

    private final AssetInventoryService assetInventoryService;

    @GetMapping("/runs")
    public ApiResult<IPage<AssetInventoryRun>> listRuns(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int size,
            @RequestParam(required = false) String status) {
        IPage<AssetInventoryRun> runs = assetInventoryService.searchRuns(page, size, status);
        return ApiResult.success(runs);
    }

    @PostMapping("/runs")
    @PreAuthorize("hasAnyRole('管理者', 'HR')")
    public ApiResult<AssetInventoryRun> startRun(@jakarta.validation.Valid @RequestBody StartRunRequest req) {
        Long currentUserId = SecurityUtils.currentUserId();
        LocalDate targetDate = req.getTargetDate() != null ? req.getTargetDate() : LocalDate.now();
        AssetInventoryRun run = assetInventoryService.startInventoryRun(
                req.getInventoryCode(),
                req.getTitle(),
                targetDate,
                currentUserId
        );
        return ApiResult.success(run);
    }

    @GetMapping("/runs/{runId}/items")
    public ApiResult<List<AssetInventoryItem>> getItems(@PathVariable Long runId) {
        List<AssetInventoryItem> items = assetInventoryService.getItemsByRunId(runId);
        return ApiResult.success(items);
    }

    @PostMapping("/items/{itemId}/check")
    public ApiResult<AssetInventoryItem> recordCheck(@PathVariable Long itemId, @jakarta.validation.Valid @RequestBody ItemCheckRequest req) {
        Long currentUserId = SecurityUtils.currentUserId();
        AssetInventoryItem checked = assetInventoryService.recordItemCheck(
                itemId,
                req.getObservedStatus(),
                req.getObservedLocation(),
                req.getDiscrepancyType(),
                req.getDiscrepancyReason(),
                req.getResolutionAction(),
                currentUserId
        );
        return ApiResult.success(checked);
    }

    @PostMapping("/runs/{runId}/complete")
    @PreAuthorize("hasAnyRole('管理者', 'HR')")
    public ApiResult<AssetInventoryRun> completeRun(@PathVariable Long runId) {
        Long currentUserId = SecurityUtils.currentUserId();
        AssetInventoryRun completed = assetInventoryService.completeInventoryRun(runId, currentUserId);
        return ApiResult.success(completed);
    }

    @Data
    public static class StartRunRequest {
        // DB列長超過は500にせず項目別400にする（#1251）。
        @jakarta.validation.constraints.Size(max = 64, message = "error.asset.inventory.validation.codeTooLong")
        private String inventoryCode;
        @jakarta.validation.constraints.Size(max = 128, message = "error.asset.inventory.validation.titleTooLong")
        private String title;
        private LocalDate targetDate;
    }

    @Data
    public static class ItemCheckRequest {
        @jakarta.validation.constraints.Size(max = 32, message = "error.asset.inventory.validation.observedStatusTooLong")
        private String observedStatus;
        @jakarta.validation.constraints.Size(max = 128, message = "error.asset.inventory.validation.observedLocationTooLong")
        private String observedLocation;
        @jakarta.validation.constraints.Size(max = 32, message = "error.asset.inventory.validation.discrepancyTypeTooLong")
        private String discrepancyType;
        @jakarta.validation.constraints.Size(max = 500, message = "error.asset.inventory.validation.discrepancyReasonTooLong")
        private String discrepancyReason;
        @jakarta.validation.constraints.Size(max = 500, message = "error.asset.inventory.validation.resolutionActionTooLong")
        private String resolutionAction;
    }
}
