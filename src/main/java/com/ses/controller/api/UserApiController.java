package com.ses.controller.api;

import com.ses.common.util.LikeEscape;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.result.ApiResult;
import com.ses.common.util.PageUtils;
import com.ses.entity.SysUser;
import com.ses.service.SysUserService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.util.StringUtils;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

/**
 * ユーザーAPIコントローラー
 * ユーザーアカウントのCRUDおよびロール割当を管理する（管理者専用、SecurityConfigでアクセス制御）
 */
@RestController
@RequestMapping("/api/users")
@RequiredArgsConstructor
@PreAuthorize("hasRole('管理者')")
public class UserApiController {

    private final SysUserService sysUserService;
    private final com.ses.service.EngineerAccountLinkService engineerAccountLinkService;
    /** 要員アカウントの作成と紐付け（#1601）。既存の組み立て（単体テスト）を変えないため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.beans.factory.ObjectProvider<com.ses.service.EmployeeAccountCreationService> employeeAccountCreation;

    /** 一覧に出す所属組織・紐付いた要員（#1601）。上と同じ理由で任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.beans.factory.ObjectProvider<com.ses.service.UserAffiliationQuery> userAffiliationQuery;

    /** 対象が管理者の操作の確認・理由・記録・通知（ENT-AUTH-E D1）。sliceで未配線の場合は従来どおり。 */
    private final org.springframework.beans.factory.ObjectProvider<com.ses.service.security.AdministratorOperationService>
            administratorOperations;

    /**
     * ユーザー一覧（ページネーション）
     */
    @GetMapping
    public ApiResult<Page<com.ses.dto.user.SysUserListDto>> page(
            @RequestParam(defaultValue = "1") long current,
            @RequestParam(defaultValue = "10") long size,
            @RequestParam(required = false) String username,
            @RequestParam(required = false) String role,
            @RequestParam(required = false) Integer status,
            Authentication authentication) {

        // A7-11: PageUtils.safePage で size<=0 の全件取得と上限超過を防ぐ
        Page<SysUser> page = PageUtils.safePage(current, size);
        LambdaQueryWrapper<SysUser> queryWrapper = new LambdaQueryWrapper<>();

        if (StringUtils.hasText(username)) {
            queryWrapper.like(SysUser::getUsername, LikeEscape.escape(username));
        }
        if (StringUtils.hasText(role)) {
            queryWrapper.eq(SysUser::getRole, role);
        }
        if (status != null) {
            queryWrapper.eq(SysUser::getStatus, status);
        }

        queryWrapper.orderByDesc(SysUser::getId);
        Page<SysUser> result = sysUserService.page(page, queryWrapper);
        result.getRecords().forEach(u -> u.setPassword(null));

        // 要員ロールの行だけ紐付けの有無を付ける。紐付けの無い要員アカウントは
        // ログインしても何も操作できないため、一覧で気づけるようにする。
        java.util.List<Long> engineerRoleUserIds = result.getRecords().stream()
                .filter(u -> "要員".equals(u.getRole()))
                .map(SysUser::getId)
                .collect(java.util.stream.Collectors.toList());
        java.util.Set<Long> linkedUserIds = engineerAccountLinkService.findLinkedUserIds(engineerRoleUserIds);

        java.util.List<com.ses.dto.user.SysUserListDto> records = new java.util.ArrayList<>();
        for (SysUser u : result.getRecords()) {
            com.ses.dto.user.SysUserListDto dto = new com.ses.dto.user.SysUserListDto();
            org.springframework.beans.BeanUtils.copyProperties(u, dto);
            if ("要員".equals(u.getRole())) {
                dto.setEngineerLinked(linkedUserIds.contains(u.getId()));
            }
            // 本人の行は無効化・削除ボタンを無効化する（サーバー側でも拒否する。#1193）
            dto.setSelfAccount(authentication != null
                    && u.getUsername() != null && u.getUsername().equals(authentication.getName()));
            records.add(dto);
        }
        com.ses.service.UserAffiliationQuery affiliations =
                userAffiliationQuery == null ? null : userAffiliationQuery.getIfAvailable();
        if (affiliations != null) {
            affiliations.fill(records);
        }

        Page<com.ses.dto.user.SysUserListDto> dtoPage =
                new Page<>(result.getCurrent(), result.getSize(), result.getTotal());
        dtoPage.setRecords(records);
        return ApiResult.success(dtoPage);
    }

    /**
     * ユーザー詳細
     */
    @GetMapping("/{id}")
    public ApiResult<SysUser> getById(@PathVariable Long id) {
        SysUser user = sysUserService.getById(id);
        if (user != null) {
            user.setPassword(null);
        }
        return ApiResult.success(user);
    }

    /**
     * ユーザー登録
     */
    @PostMapping
    public ApiResult<Boolean> save(@Valid @RequestBody com.ses.dto.user.SysUserWriteRequest sysUser,
                                   Authentication authentication, jakarta.servlet.http.HttpServletRequest request) {
        com.ses.service.security.AdministratorOperationService operations = administratorOperations.getIfAvailable();
        SysUser created = sysUser.toEntity();
        if (sysUser.getEngineerId() != null) {
            employeeAccountCreation.getObject().createLinked(created, sysUser.getEngineerId(), authentication);
            return ApiResult.success(true);
        }
        if (sysUser.getOrganizationId() != null) {
            employeeAccountCreation.getObject().createAffiliated(created, sysUser.getOrganizationId(), authentication);
            return ApiResult.success(true);
        }
        if (operations == null || !"管理者".equals(sysUser.getRole())) {
            sysUserService.createUser(created, authentication);
            return ApiResult.success(true);
        }
        // 管理者の作成は role の付与として、確認・理由・記録・通知を通す（対象の id は作成の後に決まる）
        operations.runForNewAdministrator(sysUser.getOperationReason(), authentication, request, () -> {
            sysUserService.createUser(created, authentication);
            return created.getId();
        });
        return ApiResult.success(true);
    }

    /**
     * ユーザー更新
     * パスワードが空の場合は既存パスワードを維持する
     */
    @PutMapping("/{id}")
    public ApiResult<Boolean> update(@PathVariable Long id, @Valid @RequestBody com.ses.dto.user.SysUserWriteRequest sysUser,
                                     Authentication authentication, jakarta.servlet.http.HttpServletRequest request) {
        com.ses.service.security.AdministratorOperationService operations = administratorOperations.getIfAvailable();
        SysUser old = operations == null ? null : sysUserService.getById(id);
        SysUser changed = sysUser.toEntity();
        boolean roleChanged = old != null && StringUtils.hasText(sysUser.getRole()) && !sysUser.getRole().equals(old.getRole());
        boolean passwordSet = StringUtils.hasText(sysUser.getPassword());
        boolean administrator = old != null && ("管理者".equals(old.getRole()) || "管理者".equals(sysUser.getRole()));
        if (operations == null || old == null) {
            sysUserService.updateUser(id, changed, authentication);
            return ApiResult.success(true);
        }
        changed.setExpectedRole(old.getRole());
        if (!roleChanged) {
            // 画面は変えない role も送る。書くと、並んだ降格を記録なしに戻してしまう（ENT-AUTH-E3 P3-5）
            changed.setRole(null);
        }
        if (!administrator || !roleChanged && !passwordSet) {
            return ApiResult.success(operations.runOrdinary(id, administrator, () -> {
                sysUserService.updateUser(id, changed, authentication);
                return true;
            }));
        }
        operations.run(roleChanged ? com.ses.service.security.AccountSecurityEventType.ROLE_CHANGED
                        : com.ses.service.security.AccountSecurityEventType.PASSWORD_SET, id, true, sysUser.getOperationReason(),
                authentication, request, () -> {
                    sysUserService.updateUser(id, changed, authentication);
                    return true;
                });
        return ApiResult.success(true);
    }

    /**
     * ユーザー有効/無効切替
     */
    @PutMapping("/{id}/status")
    public ApiResult<Boolean> updateStatus(@PathVariable Long id, @RequestParam Integer status,
                                           @RequestBody(required = false) com.ses.dto.user.UserStatusRequest body,
                                           Authentication authentication,
                                           jakarta.servlet.http.HttpServletRequest request) {
        com.ses.service.security.AdministratorOperationService operations = administratorOperations.getIfAvailable();
        // 有効化は管理者の能力を戻す操作。無効化（止める側）には確認を求めない
        if (operations == null || !Integer.valueOf(1).equals(status)) {
            sysUserService.updateUserStatus(id, status, authentication);
            return ApiResult.success(true);
        }
        if (!operations.isAdministrator(id)) {
            return ApiResult.success(operations.runOrdinary(id, () -> {
                sysUserService.updateUserStatus(id, status, authentication);
                return true;
            }));
        }
        operations.run(com.ses.service.security.AccountSecurityEventType.ENABLED, id, true,
                body == null ? null : body.operationReason(), authentication, request, () -> {
            sysUserService.updateUserStatus(id, status, authentication);
            return true;
        });
        return ApiResult.success(true);
    }

    /**
     * ユーザー削除
     */
    @DeleteMapping("/{id}")
    public ApiResult<Boolean> delete(@PathVariable Long id, Authentication authentication) {
        sysUserService.deleteUser(id, authentication);
        return ApiResult.success(true);
    }
}
