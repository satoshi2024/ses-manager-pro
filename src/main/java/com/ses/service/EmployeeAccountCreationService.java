package com.ses.service;

import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.entity.SysUser;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 要員アカウントの作成と、要員への紐付けを1つの取引で行う（#1601）。
 * 紐付けに失敗した時はアカウントも作らない（使えないアカウントだけが残らないようにする）。
 */
@Service
@RequiredArgsConstructor
public class EmployeeAccountCreationService {

    private final SysUserService sysUserService;
    private final EngineerAccountLinkService engineerAccountLinkService;

    @Transactional(rollbackFor = Exception.class)
    public void createLinked(SysUser user, Long engineerId, Authentication authentication) {
        if (!"要員".equals(user.getRole())) {
            throw BusinessException.of(400, "error.engineerAccount.roleNotEngineer");
        }
        sysUserService.createUser(user, authentication);
        engineerAccountLinkService.link(engineerId, user.getId(), SecurityUtils.currentUserId());
    }
}
