package com.ses.dto.portal;

import com.ses.entity.PortalAccessLog;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * portal管理向けアクセスログ一覧DTO（#536）。
 * どの会社のどの文書・申請への操作か分かるよう、組織名と対象の業務番号を含める。
 * 名称・番号は可視範囲を通過したログについてだけ、対象が当該組織の顧客/BP会社に
 * 属する場合に限り解決する（解決できない場合はnull）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PortalAccessLogAdminDto {
    private Long id;
    private Long portalUserId;
    private Long portalOrgId;
    private String email;
    private String orgType;
    private String action;
    private String targetType;
    private Long targetId;
    private String ipHash;
    private String userAgent;
    private LocalDateTime createdAt;
    /** 顧客名またはBP会社名（解決できない場合はnull）。 */
    private String organizationName;
    /** 対象の業務番号（見積番号・注文番号・契約番号・請求番号等。解決できない場合はnull）。 */
    private String targetNumber;

    public static PortalAccessLogAdminDto from(PortalAccessLog log, String organizationName, String targetNumber) {
        if (log == null) {
            return null;
        }
        return PortalAccessLogAdminDto.builder()
                .id(log.getId())
                .portalUserId(log.getPortalUserId())
                .portalOrgId(log.getPortalOrgId())
                .email(log.getEmail())
                .orgType(log.getOrgType())
                .action(log.getAction())
                .targetType(log.getTargetType())
                .targetId(log.getTargetId())
                .ipHash(log.getIpHash())
                .userAgent(log.getUserAgent())
                .createdAt(log.getCreatedAt())
                .organizationName(organizationName)
                .targetNumber(targetNumber)
                .build();
    }
}
