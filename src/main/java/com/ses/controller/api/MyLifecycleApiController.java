package com.ses.controller.api;

import com.ses.common.exception.BusinessException;
import com.ses.common.result.ApiResult;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.lifecycle.CompleteLifecycleTaskCommand;
import com.ses.dto.lifecycle.LifecycleCaseDto;
import com.ses.dto.lifecycle.LifecycleEvidenceDocumentDto;
import com.ses.dto.lifecycle.LifecycleEvidenceVersionDto;
import com.ses.dto.lifecycle.LifecycleTaskDto;
import com.ses.entity.LifecycleCase;
import com.ses.entity.LifecycleTask;
import com.ses.entity.SysUser;
import com.ses.mapper.LifecycleCaseMapper;
import com.ses.mapper.LifecycleTaskMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.EngineerMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.service.EngineerAccountLinkService;
import com.ses.service.lifecycle.LifecycleCaseService;
import com.ses.service.lifecycle.LifecycleTaskService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.stream.Collectors;

/**
 * 要員セルフサービス - マイライフサイクル REST API コントローラー
 */
@RestController
@RequestMapping("/api/my/lifecycle")
@RequiredArgsConstructor
public class MyLifecycleApiController {

    private final LifecycleCaseService caseService;
    private final LifecycleTaskService taskService;
    private final LifecycleCaseMapper caseMapper;
    private final LifecycleTaskMapper taskMapper;
    private final EngineerAccountLinkService linkService;
    private final SysUserMapper sysUserMapper;
    private final EngineerMapper engineerMapper;

    private SysUser getCurrentUser() {
        Long userId = SecurityUtils.currentUserId();
        if (userId != null) {
            return sysUserMapper.selectById(userId);
        }
        String username = SecurityUtils.currentUsername();
        if (username != null) {
            return sysUserMapper.selectByUsername(username);
        }
        return null;
    }

    private Long getCurrentUserId() {
        Long userId = SecurityUtils.currentUserId();
        if (userId != null) {
            return userId;
        }
        SysUser user = getCurrentUser();
        return user != null ? user.getId() : null;
    }

    private Long currentEngineerId() {
        SysUser user = getCurrentUser();
        if (user == null || user.getId() == null) {
            throw BusinessException.of(401, "error.unauthorized", "ログインが必要です");
        }
        String tenantId = currentTenantId(user);
        Long engineerId = linkService.findEngineerIdByUserId(user.getId());
        if (engineerId == null) {
            throw BusinessException.of(403, "error.my.notLinked", "要員アカウントが紐付けられていません");
        }
        if (engineerMapper.selectOne(new LambdaQueryWrapper<com.ses.entity.Engineer>()
                .eq(com.ses.entity.Engineer::getId, engineerId)
                .eq(com.ses.entity.Engineer::getTenantId, tenantId)) == null) {
            throw BusinessException.of(403, "error.lifecycle.accessDenied");
        }
        return engineerId;
    }

    private String currentTenantId(SysUser user) {
        String tenantId = user == null || user.getTenantId() == null || user.getTenantId().isBlank()
                ? null : user.getTenantId().trim();
        String requestTenant = SecurityUtils.currentTenantId();
        if (tenantId == null || (requestTenant != null && !requestTenant.isBlank()
                && !tenantId.equals(requestTenant.trim()))) {
            throw BusinessException.of(403, "error.lifecycle.accessDenied");
        }
        return tenantId;
    }

    /**
     * 要員本人の案件一覧取得 (社内タスクはフィルタリング済み)
     */
    @GetMapping("/cases")
    public ApiResult<List<LifecycleCaseDto>> listMyCases() {
        Long engineerId = currentEngineerId();
        SysUser user = getCurrentUser();
        List<LifecycleCaseDto> cases = caseService.listCases(null, null, engineerId, null, null, user);
        return ApiResult.success(cases);
    }

    /**
     * 要員本人の案件詳細取得 (社内タスクはフィルタリング済み)
     */
    @GetMapping("/cases/{id}")
    public ApiResult<LifecycleCaseDto> getMyCaseDetail(@PathVariable("id") Long id) {
        Long engineerId = currentEngineerId();
        SysUser user = getCurrentUser();
        LifecycleCaseDto detail = caseService.getCaseDetail(id, user);
        if (!engineerId.equals(detail.getEngineerId())) {
            throw BusinessException.of(404, "error.lifecycle.caseNotFound", "案件が見つかりません");
        }
        return ApiResult.success(detail);
    }

    /**
     * 要員本人の未完了タスク一覧
     */
    @GetMapping("/tasks/pending")
    public ApiResult<List<LifecycleTaskDto>> getMyPendingTasks() {
        Long engineerId = currentEngineerId();
        SysUser user = getCurrentUser();
        String tenantId = currentTenantId(user);
        List<LifecycleTaskDto> tasks = taskService.getMyPendingTasks(user).stream()
                .filter(t -> {
                    LifecycleCase c = caseMapper.selectByIdAndTenant(t.getCaseId(), tenantId);
                    return c != null && engineerId.equals(c.getEngineerId());
                })
                .collect(Collectors.toList());
        return ApiResult.success(tasks);
    }

    /**
     * 要員本人によるタスク完了報告 (自己申告・提出物添付)
     */
    @PostMapping("/tasks/{id}/complete")
    public ApiResult<Void> completeMyTask(@PathVariable("id") Long taskId,
                                          @RequestBody(required = false) CompleteLifecycleTaskCommand cmd) {
        Long engineerId = currentEngineerId();
        Long userId = getCurrentUserId();
        SysUser user = getCurrentUser();
        String tenantId = currentTenantId(user);

        LifecycleTask task = taskMapper.selectByIdAndTenant(taskId, tenantId);
        if (task == null) {
            throw BusinessException.of(404, "error.lifecycle.taskNotFound", "タスクが見つかりません");
        }

        // 社内専用タスク（非公開タスク）または他要員のタスクへの直接アクセスは404返却（存在推測防止）
        if (task.getIsEngineerVisible() == null || task.getIsEngineerVisible() == 0) {
            throw BusinessException.of(404, "error.lifecycle.taskNotFound", "タスクが見つかりません");
        }

        LifecycleCase lcCase = caseMapper.selectByIdAndTenant(task.getCaseId(), tenantId);
        if (lcCase == null || !engineerId.equals(lcCase.getEngineerId())) {
            throw BusinessException.of(404, "error.lifecycle.taskNotFound", "タスクが見つかりません");
        }

        taskService.completeTask(taskId, userId, cmd);
        return ApiResult.success("タスクを完了しました", null);
    }

    /**
     * 本人に紐付いた登録済み書類の候補（#502。数値の文書ID手入力の代わりにタイトルで選ばせる）。
     * 本人の案件・本人公開タスクに限る点は版一覧と同じ。
     */
    @GetMapping("/tasks/{id}/evidence-documents")
    public ApiResult<List<LifecycleEvidenceDocumentDto>> listMyEvidenceDocuments(
            @PathVariable("id") Long taskId) {
        Long engineerId = currentEngineerId();
        SysUser user = getCurrentUser();
        String tenantId = currentTenantId(user);

        LifecycleTask task = taskMapper.selectByIdAndTenant(taskId, tenantId);
        if (task == null || task.getIsEngineerVisible() == null || task.getIsEngineerVisible() == 0) {
            throw BusinessException.of(404, "error.lifecycle.taskNotFound", "タスクが見つかりません");
        }
        LifecycleCase lcCase = caseMapper.selectByIdAndTenant(task.getCaseId(), tenantId);
        if (lcCase == null || !engineerId.equals(lcCase.getEngineerId())) {
            throw BusinessException.of(404, "error.lifecycle.taskNotFound", "タスクが見つかりません");
        }
        return ApiResult.success(taskService.listEvidenceDocuments(taskId, engineerId, user));
    }

    /**
     * 要員本人のタスク証跡として選択できる文書版（scan結果CLEAN）の一覧（NF01 Q-9）。
     * 本人の案件・本人公開タスクに限る点は完了報告と同じで、残りの認可（tenant・担当者）はserviceで判定する。
     */
    @GetMapping("/tasks/{id}/evidence-versions")
    public ApiResult<List<LifecycleEvidenceVersionDto>> listMyEvidenceVersions(
            @PathVariable("id") Long taskId,
            @RequestParam("documentId") Long documentId) {
        Long engineerId = currentEngineerId();
        SysUser user = getCurrentUser();
        String tenantId = currentTenantId(user);

        LifecycleTask task = taskMapper.selectByIdAndTenant(taskId, tenantId);
        if (task == null || task.getIsEngineerVisible() == null || task.getIsEngineerVisible() == 0) {
            throw BusinessException.of(404, "error.lifecycle.taskNotFound", "タスクが見つかりません");
        }
        LifecycleCase lcCase = caseMapper.selectByIdAndTenant(task.getCaseId(), tenantId);
        if (lcCase == null || !engineerId.equals(lcCase.getEngineerId())) {
            throw BusinessException.of(404, "error.lifecycle.taskNotFound", "タスクが見つかりません");
        }
        return ApiResult.success(taskService.listEvidenceVersions(taskId, documentId, user));
    }
}
