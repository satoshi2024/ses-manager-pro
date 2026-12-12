package com.ses.dto.portal;

import com.ses.entity.PortalOrganization;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * portal管理向け組織一覧DTO（#262）。
 * どの顧客/BP会社の組織か分かるよう組織名と所属ユーザー数を含める。
 * 名称は、呼出側の可視範囲（管理者は全件、営業は自担当顧客の顧客組織のみ）を
 * 通過した組織についてだけ解決する。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PortalOrganizationAdminDto {
    private Long id;
    private String tenantId;
    private String type;
    private Long customerId;
    private Long bpCompanyId;
    private String status;
    /** 顧客名またはBP会社名（解決できない場合はnull）。 */
    private String organizationName;
    /** 所属ポータルユーザー数。 */
    private long userCount;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public static PortalOrganizationAdminDto from(PortalOrganization org, String organizationName, long userCount) {
        if (org == null) {
            return null;
        }
        return PortalOrganizationAdminDto.builder()
                .id(org.getId())
                .tenantId(org.getTenantId())
                .type(org.getType())
                .customerId(org.getCustomerId())
                .bpCompanyId(org.getBpCompanyId())
                .status(org.getStatus())
                .organizationName(organizationName)
                .userCount(userCount)
                .createdAt(org.getCreatedAt())
                .updatedAt(org.getUpdatedAt())
                .build();
    }
}
