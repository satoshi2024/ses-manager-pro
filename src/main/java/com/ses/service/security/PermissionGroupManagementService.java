package com.ses.service.security;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.ses.dto.user.PermissionAssignmentDto;
import com.ses.dto.user.PrivacyAdministratorCountDto;
import com.ses.entity.PermissionGroup;
import org.springframework.security.core.Authentication;

import java.util.List;
import java.util.Set;

/** 権限グループ参照とユーザー割当を管理する。 */
public interface PermissionGroupManagementService {

    List<PermissionGroup> listGroups();

    Set<Long> assignedGroupIds(Long userId);

    void replaceAssignments(Long userId, Set<Long> groupIds, Authentication authentication);

    /**
     * 割当の置換。{@code expectedGroupIds} は編集の元の割当で、lock の後の割当と違えば 409 で何も書かない（他の管理者が先に変えた
     * 割当を、見ていないまま上書きしない）。{@code null} は照合しない。
     */
    void replaceAssignments(Long userId, Set<Long> groupIds, Set<Long> expectedGroupIds, Authentication authentication);

    /**
     * 健康管理の指名（#1260）を含む置換。stress-check-operator を新しく割り当てるときは
     * 「解雇・昇進・異動を決める権限が無い」ことの確認と理由が必須で、監査に残す。
     */
    default void replaceAssignments(Long userId, Set<Long> groupIds, Set<Long> expectedGroupIds,
                                    Authentication authentication, HealthAssignmentConfirmation confirmation) {
        replaceAssignments(userId, groupIds, expectedGroupIds, authentication);
    }

    /** stress-check-operator 割当時の確認。 */
    record HealthAssignmentConfirmation(boolean noPersonnelAuthorityConfirmed, String reason) {
    }

    /** 利用者と割当の一覧（設定 tenant の、論理削除されていない利用者）。 */
    IPage<PermissionAssignmentDto> pageAssignments(long current, long size, String keyword, String role);

    /** 個人情報の機能を使える管理者（privacy-admin・role-admin）の今の人数。 */
    PrivacyAdministratorCountDto privacyAdministratorCount();
}

