package com.ses.service.approval;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.entity.ApprovalAction;
import com.ses.mapper.ApprovalActionMapper;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;

/**
 * 却下・差戻しの理由（承認アクションのコメント）を申請者本人画面へ出すための共通取得（#734）。
 * 承認画面を開けない要員でも、自分の経費・休暇画面で理由を読めるようにする。
 * 表示するかどうか（承認statusが rejected / returned のときだけ）は呼出側が決める。
 */
public final class ApprovalActionComments {

    private ApprovalActionComments() {
    }

    /** 承認申請ID → 最新の REJECT / RETURN コメント（コメント無しの行は含めない）。 */
    public static Map<Long, String> latestRejectOrReturnComments(ApprovalActionMapper mapper,
                                                                 String tenantId,
                                                                 Collection<Long> approvalRequestIds) {
        Map<Long, String> result = new HashMap<>();
        if (mapper == null || approvalRequestIds == null || approvalRequestIds.isEmpty()) {
            return result;
        }
        LambdaQueryWrapper<ApprovalAction> query = new LambdaQueryWrapper<ApprovalAction>()
                .in(ApprovalAction::getRequestId, approvalRequestIds)
                .in(ApprovalAction::getAction, "REJECT", "RETURN")
                .orderByAsc(ApprovalAction::getId);
        if (tenantId != null) {
            query.eq(ApprovalAction::getTenantId, tenantId);
        }
        java.util.List<ApprovalAction> actions = mapper.selectList(query);
        for (ApprovalAction action : actions == null ? java.util.List.<ApprovalAction>of() : actions) {
            if (action.getComment() != null && !action.getComment().isBlank()) {
                result.put(action.getRequestId(), action.getComment());
            }
        }
        return result;
    }

    /** 承認申請ID → 最新の APPROVE / REJECT / RETURN（#1593。承認者・日時・コメントの表示用）。 */
    public static Map<Long, ApprovalAction> latestDecisions(ApprovalActionMapper mapper, String tenantId,
                                                            Collection<Long> approvalRequestIds) {
        Map<Long, ApprovalAction> result = new HashMap<>();
        if (mapper == null || approvalRequestIds == null || approvalRequestIds.isEmpty()) {
            return result;
        }
        LambdaQueryWrapper<ApprovalAction> query = new LambdaQueryWrapper<ApprovalAction>()
                .in(ApprovalAction::getRequestId, approvalRequestIds)
                .in(ApprovalAction::getAction, "APPROVE", "REJECT", "RETURN")
                .orderByAsc(ApprovalAction::getId);
        if (tenantId != null) {
            query.eq(ApprovalAction::getTenantId, tenantId);
        }
        java.util.List<ApprovalAction> actions = mapper.selectList(query);
        for (ApprovalAction action : actions == null ? java.util.List.<ApprovalAction>of() : actions) {
            result.put(action.getRequestId(), action);
        }
        return result;
    }
}
