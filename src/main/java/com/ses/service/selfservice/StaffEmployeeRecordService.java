package com.ses.service.selfservice;

import com.ses.common.constant.StatusConstants;
import com.ses.common.util.SecurityUtils;
import com.ses.entity.Engineer;
import com.ses.entity.OrganizationUnit;
import com.ses.entity.SysUser;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.OrganizationUnitMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserOrganizationMapper;
import com.ses.service.EngineerAccountLinkService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.util.Set;

/**
 * 営業・HR・マネージャー本人の休暇・経費申請（#1757）に使う「社内」の行を用意する。
 * 休暇・経費は要員行へ紐づくため、利用者1人に1件だけ作って紐付ける。
 */
@Service
@RequiredArgsConstructor
public class StaffEmployeeRecordService {

    /** 自分の休暇・経費を申請できる社内のロール。 */
    public static final Set<String> STAFF_ROLES = Set.of(
            StatusConstants.ROLE_SALES, StatusConstants.ROLE_HR, StatusConstants.ROLE_MANAGER);

    private final SysUserMapper sysUserMapper;
    private final EngineerMapper engineerMapper;
    private final UserOrganizationMapper userOrganizationMapper;
    private final OrganizationUnitMapper organizationUnitMapper;
    private final EngineerAccountLinkService engineerAccountLinkService;
    private final Clock clock;

    public static boolean isStaff(String role) {
        return role != null && STAFF_ROLES.contains(role);
    }

    /**
     * 今の利用者の行を用意する。同時に開いても1件になるよう、利用者行をlockしてから確かめる。
     *
     * @return 申請できる状態なら true。主所属（法人のある組織）が無く用意できない時は false
     */
    @Transactional(rollbackFor = Exception.class, propagation = Propagation.REQUIRES_NEW,
            isolation = Isolation.READ_COMMITTED)
    public boolean ensureForCurrentUser() {
        Long userId = SecurityUtils.currentUserId();
        if (userId == null || !isStaff(SecurityUtils.currentRole())) {
            return userId != null;
        }
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        if (engineerAccountLinkService.findEngineerIdByUserId(userId) != null) {
            return true;
        }
        SysUser user = sysUserMapper.selectByIdAndTenantForUpdate(userId, tenantId);
        if (user == null || !isStaff(user.getRole()) || !Integer.valueOf(1).equals(user.getStatus())) {
            return false;
        }
        if (engineerAccountLinkService.findEngineerIdByUserId(userId) != null) {
            return true;
        }
        LocalDate today = LocalDate.now(clock);
        Long organizationId = userOrganizationMapper.selectPrimaryOrganizationIdByTenant(tenantId, userId, today);
        OrganizationUnit organization = organizationId == null ? null
                : organizationUnitMapper.selectAt(organizationId, today);
        if (organization == null || organization.getLegalEntityId() == null) {
            return false;
        }
        // 所属組織は写さない。空のままにすると、利用者の主所属（異動を含む）で解決される。
        Engineer record = Engineer.builder()
                .tenantId(tenantId)
                .legalEntityId(organization.getLegalEntityId())
                .fullName(user.getRealName() == null || user.getRealName().isBlank()
                        ? user.getUsername() : user.getRealName())
                .employmentType("正社員")
                .status(StatusConstants.ENGINEER_INTERNAL)
                .build();
        engineerMapper.insert(record);
        engineerAccountLinkService.link(record.getId(), userId, userId);
        return true;
    }
}
