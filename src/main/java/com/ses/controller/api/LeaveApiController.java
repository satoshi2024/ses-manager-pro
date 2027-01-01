package com.ses.controller.api;

import com.ses.common.result.ApiResult;
import com.ses.dto.leave.LeaveApplyRequest;
import com.ses.dto.leave.LeaveApplicationResult;
import com.ses.dto.leave.LeaveBalanceDto;
import com.ses.dto.leave.LeaveDto;
import com.ses.dto.leave.LeaveGrantRequest;
import com.ses.entity.LeaveLedger;
import com.ses.service.LeaveService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 休暇申請・管理・付与・残数照会のAPI（T071/A2）。営業はSecurityConfigで到達できない。 */
@RestController
@RequiredArgsConstructor
public class LeaveApiController {

    private final LeaveService leaveService;

    @PostMapping("/api/my/leave")
    public ApiResult<LeaveApplicationResult> apply(@RequestBody LeaveApplyRequest request) {
        return ApiResult.success(leaveService.apply(request));
    }

    @GetMapping("/api/my/leave")
    public ApiResult<List<LeaveDto>> mine() {
        return ApiResult.success(leaveService.mine());
    }

    @GetMapping("/api/my/leave/balance")
    public ApiResult<List<LeaveBalanceDto>> myBalance() {
        return ApiResult.success(leaveService.myBalance());
    }

    @PostMapping("/api/my/leave/{id}/cancel")
    public ApiResult<Void> cancel(@PathVariable Long id, @RequestBody LeaveCancelRequest request) {
        leaveService.cancel(id, request == null ? null : request.getReason());
        return ApiResult.success(null);
    }

    @PostMapping("/api/my/leave/{id}/withdraw")
    public ApiResult<Void> withdraw(@PathVariable Long id,
                                    @RequestBody(required = false) LeaveCancelRequest request) {
        leaveService.withdraw(id, request == null ? null : request.getReason());
        return ApiResult.success(null);
    }

    @PostMapping("/api/my/leave/{id}/resubmit")
    public ApiResult<Void> resubmit(@PathVariable Long id) {
        leaveService.resubmit(id);
        return ApiResult.success(null);
    }

    /** 代行申請（#1757）。管理者・HRが対象要員を指定する（serviceでロール・法人scopeを検証）。 */
    @PostMapping("/api/leave/proxy")
    public ApiResult<LeaveApplicationResult> applyOnBehalf(@RequestBody LeaveApplyRequest request) {
        return ApiResult.success(leaveService.applyOnBehalf(request));
    }

    /**
     * 代行した休暇の差戻し修正（PR #1785 review 高3）。管理側経路（/api/leave/**）に置き、
     * serviceで本人かこの申請の代行者本人かを検証する（第三者は403）。
     */
    @PutMapping("/api/leave/{id}/proxy")
    public ApiResult<Void> updateReturnedOnBehalf(@PathVariable Long id,
                                                  @RequestBody LeaveApplyRequest request) {
        leaveService.updateReturned(id, request);
        return ApiResult.success(null);
    }

    /** 代行した休暇の取下げ（PR #1785 review 高3）。代行者本人だけが行える。 */
    @PostMapping("/api/leave/{id}/proxy-withdraw")
    public ApiResult<Void> withdrawOnBehalf(@PathVariable Long id,
                                            @RequestBody(required = false) LeaveCancelRequest request) {
        leaveService.withdraw(id, request == null ? null : request.getReason());
        return ApiResult.success(null);
    }

    /** 代行した休暇の差戻し再提出（PR #1785 review 高3）。代行者本人だけが行える。 */
    @PostMapping("/api/leave/{id}/proxy-resubmit")
    public ApiResult<Void> resubmitOnBehalf(@PathVariable Long id) {
        leaveService.resubmit(id);
        return ApiResult.success(null);
    }

    /**
     * 自分が代行した休暇のうち差戻し中の一覧（PR #1785 再レビュー中2）。
     * serviceで管理者・HRかつ代行者本人分だけに絞る（第三者分は出ない）。
     */
    @GetMapping("/api/leave/proxy/returned")
    public ApiResult<List<LeaveDto>> myProxyReturned() {
        return ApiResult.success(leaveService.listMyProxyReturned());
    }

    @GetMapping("/api/leave")
    public ApiResult<List<LeaveDto>> management(@RequestParam String month) {
        return ApiResult.success(leaveService.management(month));
    }

    @PostMapping("/api/leave/ledger/grants")
    public ApiResult<LeaveLedger> grant(@RequestBody LeaveGrantRequest request) {
        return ApiResult.success(leaveService.grant(request));
    }

    @GetMapping("/api/leave/ledger/balance")
    public ApiResult<List<LeaveBalanceDto>> balance(@RequestParam Long engineerId) {
        return ApiResult.success(leaveService.balance(engineerId));
    }

    /** 取消理由のcommand。内部entityへ公開しない。 */
    public static class LeaveCancelRequest {
        private String reason;

        public String getReason() {
            return reason;
        }

        public void setReason(String reason) {
            this.reason = reason;
        }
    }
}
