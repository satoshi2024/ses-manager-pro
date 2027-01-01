package com.ses.service;

import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.entity.SysUser;
import com.ses.entity.UserOrganization;
import com.ses.service.security.OrganizationScopeService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;

/**
 * アカウントの作成と、要員への紐付け・主所属の登録を1つの取引で行う（#1601）。
 * 紐付けや所属の登録に失敗した時はアカウントも作らない（使えないアカウントだけが残らないようにする）。
 */
@Service
@RequiredArgsConstructor
public class EmployeeAccountCreationService {

    private final SysUserService sysUserService;
    private final EngineerAccountLinkService engineerAccountLinkService;
    private final OrganizationService organizationService;
    private final OrganizationScopeService organizationScopeService;
    private final Clock clock;

    @Transactional(rollbackFor = Exception.class)
    public void createLinked(SysUser user, Long engineerId, Authentication authentication) {
        if (!"要員".equals(user.getRole())) {
            throw BusinessException.of(400, "error.engineerAccount.roleNotEngineer");
        }
        sysUserService.createUser(user, authentication);
        engineerAccountLinkService.link(engineerId, user.getId(), SecurityUtils.currentUserId());
    }

    /** 今日からの主所属を付けて作る。ほかの所属の設定と同じ登録の処理を使う。 */
    @Transactional(rollbackFor = Exception.class)
    public void createAffiliated(SysUser user, Long organizationId, Authentication authentication) {
        if (!UserAffiliationQuery.STAFF_ROLES.contains(user.getRole())) {
            throw BusinessException.of(400, "error.user.organization.roleNotStaff");
        }
        organizationScopeService.assertAllowedOrganization(organizationId);
        sysUserService.createUser(user, authentication);
        organizationService.assignUser(UserOrganization.builder()
                .userId(user.getId())
                .organizationId(organizationId)
                .primaryFlag(1)
                .validFrom(LocalDate.now(clock))
                .build());
    }
}
