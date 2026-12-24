package com.ses.service.approval;

import com.ses.dto.approval.ApprovalRequestListResponse;
import com.ses.dto.approval.ApprovalRequestView;
import org.springframework.security.core.Authentication;

/** A1の一覧・詳細表示を担当する読み取り専用サービス。状態遷移はengineへ委譲する。 */
public interface ApprovalViewService {
    ApprovalRequestListResponse list(String view, String status, long current, long size,
                                     Long userId, String role, Authentication authentication);

    ApprovalRequestView detail(Long requestId, Long userId, String role,
                               Authentication authentication);

    /**
     * 閲覧者が今この申請を承認・却下できるか（現在の段の承認者か）。
     * 専用画面が「押しても403になるボタン」を出さないための判定（#1151）。
     * 判定できない実装・申請が無い場合は false（fail-closed）。
     */
    default boolean canActOn(Long requestId, Long userId, String role) {
        return false;
    }
}
