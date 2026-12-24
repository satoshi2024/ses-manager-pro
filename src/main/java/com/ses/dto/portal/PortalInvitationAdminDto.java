package com.ses.dto.portal;

import com.ses.entity.PortalInvitation;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * portal管理向け招待DTO。tokenHash は含めない（S13-P2-03）。
 * 一覧では会社名（組織名）と状態を併せて返す（#1200。どの会社への招待か分かるように）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PortalInvitationAdminDto {
    private Long id;
    private Long portalOrgId;
    /** 会社名（顧客名/BP会社名。tenant不一致・未解決はnull） */
    private String organizationName;
    /** 組織種別: CUSTOMER / BP */
    private String orgType;
    private String email;
    private String role;
    /** 状態: ACTIVE（有効）/ USED（使用済み）/ EXPIRED（期限切れ）/ CANCELLED（取消済み） */
    private String status;
    private LocalDateTime expiresAt;
    private LocalDateTime usedAt;
    private LocalDateTime cancelledAt;
    private Long acceptedBy;
    private Long invitedBy;
    private LocalDateTime createdAt;

    public static PortalInvitationAdminDto from(PortalInvitation invitation) {
        return from(invitation, null, null, LocalDateTime.now());
    }

    public static PortalInvitationAdminDto from(PortalInvitation invitation,
                                                String organizationName, String orgType,
                                                LocalDateTime now) {
        if (invitation == null) {
            return null;
        }
        return PortalInvitationAdminDto.builder()
                .id(invitation.getId())
                .portalOrgId(invitation.getPortalOrgId())
                .organizationName(organizationName)
                .orgType(orgType)
                .email(invitation.getEmail())
                .role(invitation.getRole())
                .status(statusOf(invitation, now))
                .expiresAt(invitation.getExpiresAt())
                .usedAt(invitation.getUsedAt())
                .cancelledAt(invitation.getCancelledAt())
                .acceptedBy(invitation.getAcceptedBy())
                .invitedBy(invitation.getInvitedBy())
                .createdAt(invitation.getCreatedAt())
                .build();
    }

    /** 状態の導出。使用済み＞取消済み＞期限切れ＞有効の順で判定する。 */
    public static String statusOf(PortalInvitation invitation, LocalDateTime now) {
        if (invitation.getUsedAt() != null) {
            return "USED";
        }
        if (invitation.getCancelledAt() != null) {
            return "CANCELLED";
        }
        if (invitation.getExpiresAt() == null || !invitation.getExpiresAt().isAfter(now)) {
            return "EXPIRED";
        }
        return "ACTIVE";
    }
}
