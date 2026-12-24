package com.ses.controller.api;

import com.ses.common.exception.BusinessException;
import com.ses.common.result.ApiResult;
import com.ses.dto.staffing.AllocationCardDto;
import com.ses.entity.AllocationPlan;
import com.ses.mapper.ProjectPositionMapper;
import com.ses.service.security.DataScopeService;
import com.ses.service.staffing.AllocationPlanService;
import com.ses.service.staffing.StaffingBoardService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 要員配置計画API（T077 A1）。
 * 要員メニューのapi_prefix（/api/engineers）配下に置き、DataScope（担当要員）を適用する。
 * 過配賦になる操作はservice層が拒否し、画面はカードを元の位置へ戻す（design §3）。
 */
@RestController
@RequestMapping("/api/engineers")
@RequiredArgsConstructor
public class AllocationApiController {

    private final AllocationPlanService allocationService;
    private final StaffingBoardService boardService;
    private final DataScopeService dataScopeService;
    private final ProjectPositionMapper positionMapper;

    /** 要員の配置タイムライン（破棄済みを除く）。 */
    @GetMapping("/{engineerId}/allocations")
    public ApiResult<List<AllocationCardDto>> timeline(@PathVariable Long engineerId) {
        dataScopeService.assertAllowedEngineer(engineerId);
        return ApiResult.success(boardService.engineerTimeline(engineerId));
    }

    /**
     * 配置の下書き保存（新規または既存下書きの更新）。過配賦は例外理由と承認が必須。
     * 入力検証はservice層で行う（engineerIdはパスから設定されるためentityの@Validは使わない）。
     * position_idの案件scopeも検証する（S12-R1-P1-06: cross-scope write防止）。
     */
    @PostMapping("/{engineerId}/allocations")
    public ApiResult<AllocationCardDto> saveDraft(@PathVariable Long engineerId,
                                                  @RequestBody AllocationPlan allocation) {
        dataScopeService.assertAllowedEngineer(engineerId);
        if (allocation.getId() != null) {
            // 既存下書きの更新は、その下書きがURLの要員のものでなければ404（#1250）。
            // bodyのidで他要員の下書きを上書きできないようにする。
            AllocationPlan existing = findOwnedOrThrow(engineerId, allocation.getId());
            if (allocation.getPositionId() == null
                    && !allocation.getPresentAlwaysFields().contains("positionId")) {
                // positionId未出現時は既存値が保持されるため、その案件scopeも確かめる。
                assertAllowedPosition(existing.getPositionId());
            }
        }
        assertAllowedPosition(allocation.getPositionId());
        allocation.setEngineerId(engineerId);
        return ApiResult.success(boardService.card(allocationService.saveDraft(allocation).getId()));
    }

    /** 配置の確定（下書き→確定・状態CAS）。過配賦はロック付き再検証し、例外は承認済みを要求。 */
    @PostMapping("/{engineerId}/allocations/{allocationId}/confirm")
    public ApiResult<AllocationCardDto> confirm(@PathVariable Long engineerId, @PathVariable Long allocationId) {
        dataScopeService.assertAllowedEngineer(engineerId);
        findOwnedOrThrow(engineerId, allocationId);
        return ApiResult.success(boardService.card(allocationService.confirm(allocationId).getId()));
    }

    /**
     * 過配賦例外の承認申請（下書きのみ・#1246）。保存時点では過配賦でなくても
     * 確定時点で過配賦になる場合や、却下後の再申請を、保存し直さずその場で行う。
     */
    @PostMapping("/{engineerId}/allocations/{allocationId}/exception-approval")
    public ApiResult<AllocationCardDto> requestExceptionApproval(@PathVariable Long engineerId,
                                                                 @PathVariable Long allocationId) {
        dataScopeService.assertAllowedEngineer(engineerId);
        // パスの要員に属さない配置への申請は受け付けない（scope外配置の存在も明かさない）。
        AllocationPlan allocation = allocationService.get(allocationId);
        if (!engineerId.equals(allocation.getEngineerId())) {
            throw com.ses.common.exception.BusinessException.of(404, "error.staffing.allocationNotFound");
        }
        return ApiResult.success(boardService.card(allocationService.requestExceptionApproval(allocationId).getId()));
    }

    /** 配置の破棄（下書き|確定→破棄・状態CAS）。実契約由来（actual）は破棄できない。 */
    @PostMapping("/{engineerId}/allocations/{allocationId}/discard")
    public ApiResult<Boolean> discard(@PathVariable Long engineerId, @PathVariable Long allocationId) {
        dataScopeService.assertAllowedEngineer(engineerId);
        findOwnedOrThrow(engineerId, allocationId);
        allocationService.discard(allocationId);
        return ApiResult.success(true);
    }

    /** 配置の変更（確定→破棄＋新区間を確定。失敗時は変更前の区間へ戻る）。 */
    @PutMapping("/{engineerId}/allocations/{allocationId}")
    public ApiResult<AllocationCardDto> revise(@PathVariable Long engineerId, @PathVariable Long allocationId,
                                               @RequestBody AllocationPlan newAllocation) {
        dataScopeService.assertAllowedEngineer(engineerId);
        findOwnedOrThrow(engineerId, allocationId);
        assertAllowedPosition(newAllocation.getPositionId());
        return ApiResult.success(boardService.card(allocationService.revise(allocationId, newAllocation).getId()));
    }

    /**
     * 指定IDの配置がURLの要員に属することを確認して返す（#1250）。
     * 属さない／存在しない場合は404。担当要員のURLに担当外要員の配置IDを
     * 組み合わせて確定・破棄・変更できてしまうIDORを防ぐ（経歴・フォロー記録と同じガード）。
     */
    private AllocationPlan findOwnedOrThrow(Long engineerId, Long allocationId) {
        AllocationPlan existing = allocationService.get(allocationId);
        if (existing == null || !engineerId.equals(existing.getEngineerId())) {
            throw BusinessException.of(404, "error.staffing.allocationNotFound");
        }
        return existing;
    }

    /** position_idが指定された場合、その案件がDataScope内か検証する（cross-scope write防止）。 */
    private void assertAllowedPosition(Long positionId) {
        if (positionId == null) {
            return;
        }
        com.ses.entity.ProjectPosition position = positionMapper.selectById(positionId);
        if (position == null) {
            throw BusinessException.of(404, "error.staffing.positionNotFound");
        }
        dataScopeService.assertAllowedProject(position.getProjectId());
    }
}
