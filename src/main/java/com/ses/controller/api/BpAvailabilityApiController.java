package com.ses.controller.api;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.result.ApiResult;
import com.ses.common.util.PageUtils;
import com.ses.entity.BpAvailability;
import com.ses.entity.Engineer;
import com.ses.service.BpAvailabilityService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/**
 * 外部要員在庫 API コントローラー。
 */
@RestController
@RequestMapping("/api/bp-availabilities")
@RequiredArgsConstructor
public class BpAvailabilityApiController {

    private final BpAvailabilityService bpAvailabilityService;
    private final com.ses.service.BpCompanyService bpCompanyService;

    /**
     * 在庫一覧を取得する。
     * portal提出（未確認）と却下は内部候補に出さない（R3.2: review前のavailabilityが内部の候補に出ないこと）。
     * status指定時はそのstatusだけを返す（内部確認用）。
     */
    @GetMapping
    public ApiResult<Page<BpAvailability>> list(
            @RequestParam(defaultValue = "1") long current,
            @RequestParam(defaultValue = "10") long size,
            @RequestParam(required = false) String status) {
        Page<BpAvailability> page = PageUtils.safePage(current, size);
        return ApiResult.success(bpAvailabilityService.pageForCurrentTenant(page, status));
    }

    /** 確認待ち（未確認）の件数（#1205。一覧の既定表示では未確認を出さないため、件数で知らせる）。 */
    @GetMapping("/pending-count")
    public ApiResult<Long> pendingCount() {
        return ApiResult.success(bpAvailabilityService.pendingCountForCurrentTenant());
    }

    /**
     * 内部営業のreview（R3.1: portal提出→review→有効化）。未確認→提案可能（approved）/ 未確認→却下。
     * 状態CASはservice層（design §6.3・S13-R1-P2-10）。二重reviewの敗者は409。
     * 同一メニュー（bp-availability）のapi_prefix配下のため、既存のメニュー権限で保護される。
     */
    @PostMapping("/{id}/review")
    public ApiResult<BpAvailability> review(@PathVariable Long id, @RequestBody ReviewRequest request) {
        bpAvailabilityService.review(id, Boolean.TRUE.equals(request.isApproved()), request.getComment());
        BpAvailability availability = bpAvailabilityService.getForCurrentTenant(id);
        if (availability == null) {
            throw com.ses.common.exception.BusinessException.of(404, "error.scope.notFound");
        }
        return ApiResult.success(availability);
    }

    /** reviewリクエスト。 */
    public static class ReviewRequest {
        private boolean approved;
        private String comment;

        public boolean isApproved() {
            return approved;
        }

        public void setApproved(boolean approved) {
            this.approved = approved;
        }

        public String getComment() {
            return comment;
        }

        public void setComment(String comment) {
            this.comment = comment;
        }
    }

    /**
     * 所属BPの選択候補（稼働中のBP会社）。
     * HR は BP会社管理（/api/bp-companies）の権限を持たないが在庫編集・取込レビューはできるため、
     * 候補取得は在庫API配下に置き、会社名とIDだけを返す（#291/#292）。
     */
    @GetMapping("/bp-company-options")
    public ApiResult<java.util.List<com.ses.dto.common.OptionDto>> bpCompanyOptions() {
        // 関連付け側（BpAvailabilityServiceImpl等）と同じく同一tenantだけを候補にする。
        // tenant条件はSQL側で適用する（取得後に絞ると500件上限で自tenant分が
        // 打ち切られる）。営業データスコープは検索側で維持される。
        Long legacyTenantId = legacyBpTenantId(
                com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext());
        if (legacyTenantId == null) {
            return ApiResult.success(java.util.List.of());
        }
        return ApiResult.success(bpCompanyService.searchBpCompanies(null, null, "ACTIVE", 1, 500, legacyTenantId)
                .getRecords().stream()
                .map(c -> new com.ses.dto.common.OptionDto(c.getId(), c.getLegalName()))
                .toList());
    }

    /** BP会社のtenant_idは数値（legacy）。DocumentServiceImpl.legacyBpTenantId と同じ対応付け。 */
    private Long legacyBpTenantId(String tenantId) {
        if ("default".equals(tenantId)) {
            return 1L;
        }
        try {
            return Long.valueOf(tenantId);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * 在庫詳細を取得する。
     */
    @GetMapping("/{id}")
    public ApiResult<BpAvailability> getById(@PathVariable Long id) {
        return ApiResult.success(bpAvailabilityService.getForCurrentTenant(id));
    }

    /** 外部要員を手動で登録する（#1755。取込元のメールが無い場合の入口）。 */
    @PostMapping
    public ApiResult<BpAvailability> create(@RequestBody BpAvailability bpAvailability) {
        return ApiResult.success(bpAvailabilityService.createForCurrentTenant(bpAvailability));
    }

    /**
     * 在庫を更新する。
     */
    @PutMapping("/{id}")
    public ApiResult<Boolean> update(@PathVariable Long id, @RequestBody BpAvailability bpAvailability) {
        bpAvailability.setId(id);
        if (bpAvailability.getBpCompany() != null && !bpAvailability.getBpCompany().isBlank()
                && bpAvailability.getBpCompanyId() == null) {
            throw com.ses.common.exception.BusinessException.of(400, "error.bpAvailability.bpCompanyRequired");
        }
        com.ses.common.util.EntityProtectUtil.protectForUpdate(bpAvailability);
        boolean updated = bpAvailabilityService.updateForCurrentTenant(id, bpAvailability);
        if (!updated) {
            // 無いID（他tenant含む）を成功扱いにしない（#1191）。
            throw com.ses.common.exception.BusinessException.of(404, "error.bpAvailability.notFound");
        }
        return ApiResult.success(true);
    }

    /**
     * 在庫を削除する。
     */
    @DeleteMapping("/{id}")
    public ApiResult<Boolean> delete(@PathVariable Long id) {
        boolean removed = bpAvailabilityService.removeForCurrentTenant(id);
        if (!removed) {
            throw com.ses.common.exception.BusinessException.of(404, "error.bpAvailability.notFound");
        }
        return ApiResult.success(true);
    }

    /**
     * 外部要員を自社の要員（BP）として登録・昇格する。
     */
    @PostMapping("/{id}/promote")
    public ApiResult<Engineer> promote(@PathVariable Long id) {
        Engineer engineer = bpAvailabilityService.promoteToEngineer(id);
        return ApiResult.success(engineer);
    }
}
