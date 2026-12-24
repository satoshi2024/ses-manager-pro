package com.ses.service.portal;

import com.ses.entity.PortalInvitation;
import com.ses.entity.PortalOrganization;
import com.ses.entity.PortalSession;
import com.ses.entity.PortalUser;
import jakarta.servlet.http.HttpServletRequest;

import java.util.List;
import java.util.Set;

/**
 * portal管理（B1: 内部管理者・営業がportal組織/user/招待/session/access logを管理）。
 * 管理者は全件、営業は自担当顧客のportal組織のみ（DataScope。design §6.2）。
 * HR/要員はメニュー権限で到達不可。
 */
public interface PortalAdminService {

    // ===== 組織 =====

    /** 組織一覧（組織名・所属ユーザー数付き。可視範囲の絞り込み後に名称を解決する）。 */
    com.baomidou.mybatisplus.extension.plugins.pagination.Page<com.ses.dto.portal.PortalOrganizationAdminDto> orgs(
            long current, long size, Set<Long> allowedCustomerIds, boolean fullAccess);

    /**
     * 可視組織ID集合だけを返す（名称・ユーザー数の解決はしない）。
     * 可視範囲の条件は {@link #orgs} と同一で、一覧のSQL境界など
     * IDだけが必要な判定に使う。
     */
    Set<Long> orgIds(Set<Long> allowedCustomerIds, boolean fullAccess);

    /** 単純取得（可視性判定は呼出側）。 */
    PortalOrganization orgById(Long orgId);

    PortalUser userById(Long userId);

    PortalOrganization createOrg(String type, Long customerId, Long bpCompanyId);

    /** 停止/再開。停止時は全session失効（G3）。 */
    void setOrgStatus(Long orgId, String status);

    // ===== user =====

    com.baomidou.mybatisplus.extension.plugins.pagination.Page<PortalUser> users(
            long current, long size, Long orgId);

    /** 停止/再開。停止時は全session失効。 */
    void setUserStatus(Long userId, String status);

    /** MFA reset: TOTP/recovery codeをクリアし全session失効（G3）。 */
    void resetUserMfa(Long userId);

    /** パスワード再設定リンクをuserのメールへ送る（#1202。停止中user・停止中組織は409）。 */
    void sendPasswordResetLink(Long userId);

    /** 組織管理者権限（org.admin）の付与/剥奪。 */
    void setUserOrgAdmin(Long userId, boolean orgAdmin);

    // ===== 招待 =====

    PortalInvitation createInvitation(Long orgId, String email, String role, HttpServletRequest request);

    /** 単純取得（可視性判定は呼出側）。 */
    PortalInvitation invitationById(Long invitationId);

    /** 招待DTOへの変換（会社名・状態付き。tokenHashは含めない）。 */
    com.ses.dto.portal.PortalInvitationAdminDto invitationDto(PortalInvitation invitation);

    /**
     * 招待一覧（会社名・状態付きDTO。tokenHashは含めない）。
     * allowedOrgIds=null は全件（管理者）。営業は可視の顧客組織のみ
     * （SQL境界で絞る。design §6.2）。
     */
    com.baomidou.mybatisplus.extension.plugins.pagination.Page<com.ses.dto.portal.PortalInvitationAdminDto> invitations(
            long current, long size, Long orgId, Set<Long> allowedOrgIds);

    /** 招待を取り消す（#1200。未使用のみ。使用済み・取消済みは409）。 */
    com.ses.dto.portal.PortalInvitationAdminDto cancelInvitation(Long invitationId);

    /**
     * 招待を送り直す（#1200）。tokenを差し替えて期限を72時間へ延ばし、メールを再送する。
     * 旧リンクは無効になる。期限切れの招待も再送で復活できる。使用済み・取消済みは409。
     */
    com.ses.dto.portal.PortalInvitationAdminDto resendInvitation(Long invitationId);

    // ===== session =====

    List<PortalSession> sessions(Long userId);

    void revokeSession(Long sessionId, Long userId);

    // ===== access log =====

    /**
     * 監査ログ一覧。allowedOrgIds=null は全件（管理者）。営業は可視の顧客組織のみ（design §6.2）。
     */
    com.baomidou.mybatisplus.extension.plugins.pagination.Page<com.ses.dto.portal.PortalAccessLogAdminDto> accessLogs(
            long current, long size, Long orgId, String action, Set<Long> allowedOrgIds);

    // ===== 利用規約 =====

    String currentTermsVersion();

    /** 現行版・本文・既定本文・発行履歴（#1204）。 */
    com.ses.dto.portal.PortalTermsAdminDto currentTerms();

    /**
     * 本文を編集して新versionとして発行する（#1204。現行より新しい版・本文必須・
     * 現行と同一本文は409）。未同意userへ再同意を強制する。
     */
    void publishTerms(String version, String body);
}
