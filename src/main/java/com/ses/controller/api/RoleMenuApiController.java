package com.ses.controller.api;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.result.ApiResult;
import com.ses.entity.Menu;
import com.ses.mapper.MenuMapper;
import com.ses.service.RoleMenuService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * ロール別メニュー権限APIコントローラー
 * ロールごとにアクセス可能なメニューを設定する（管理者専用、SecurityConfigでアクセス制御）
 */
@RestController
@RequestMapping("/api/role-menus")
@RequiredArgsConstructor
@org.springframework.security.access.prepost.PreAuthorize("hasRole('管理者')")
public class RoleMenuApiController {

    private final RoleMenuService roleMenuService;
    private final MenuMapper menuMapper;
    private final com.ses.service.security.MenuAccessService menuAccessService;

    /**
     * 全メニュー一覧（並び順）
     */
    @GetMapping("/menus")
    public ApiResult<List<Menu>> menus() {
        LambdaQueryWrapper<Menu> queryWrapper = new LambdaQueryWrapper<Menu>().orderByAsc(Menu::getSortOrder);
        return ApiResult.success(menuMapper.selectList(queryWrapper));
    }

    /**
     * 指定ロールにアクセス許可されているメニューキー一覧
     */
    @GetMapping
    public ApiResult<List<String>> getByRole(@RequestParam String role) {
        return ApiResult.success(roleMenuService.getMenuKeysByRole(role));
    }

    /**
     * 付けても指定ロールでは画面を開けないメニューキー一覧（#1509。設定画面で選ばせないため）
     */
    @GetMapping("/unopenable")
    public ApiResult<List<String>> unopenableByRole(@RequestParam String role) {
        return ApiResult.success(menuAccessService.unopenableMenuKeys(role));
    }

    /**
     * 指定ロールのメニュー許可を置き換える。
     * {@code expectedMenuIds} は画面を開いた時の許可一覧（必須。#1696）。
     * 旧形式（ID配列だけ）のbodyは版が無いため400になる。
     */
    @PutMapping
    public ApiResult<Boolean> update(@RequestParam String role, @RequestBody ReplaceMenusRequest request) {
        if (request == null) {
            throw com.ses.common.exception.BusinessException.of(400, "error.common.versionRequired");
        }
        roleMenuService.replaceMenus(role, request.menuIds(), request.expectedMenuIds());
        return ApiResult.success(true);
    }

    /** メニュー置換の入力。expectedMenuIds は編集の元の許可一覧。 */
    public record ReplaceMenusRequest(List<Long> menuIds, List<Long> expectedMenuIds) {
    }
}
