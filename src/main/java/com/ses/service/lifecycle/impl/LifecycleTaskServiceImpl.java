package com.ses.service.lifecycle.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ses.common.audit.ActorType;
import com.ses.common.audit.ConfirmationSource;
import com.ses.common.exception.BusinessException;
import com.ses.dto.lifecycle.CompleteLifecycleTaskCommand;
import com.ses.dto.lifecycle.LifecycleEvidenceDocumentDto;
import com.ses.dto.lifecycle.LifecycleEvidenceVersionDto;
import com.ses.dto.lifecycle.LifecycleTaskDto;
import com.ses.entity.*;
import com.ses.mapper.*;
import com.ses.service.DocumentService;
import com.ses.service.lifecycle.LifecycleEventDetailsJson;
import com.ses.service.lifecycle.LifecycleScopeService;
import com.ses.service.lifecycle.LifecycleTaskService;
import com.ses.service.security.epoch.ActorShareLock;
import com.ses.service.security.epoch.AuthorizationEpochFence;
import com.ses.service.security.epoch.TaskGenerationAnchors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * ライフサイクルタスクサービス実装
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LifecycleTaskServiceImpl extends ServiceImpl<LifecycleTaskMapper, LifecycleTask>
        implements LifecycleTaskService {

    /** 証跡として固定してよい文書版のscan結果。 */
    private static final String CLEAN_SCAN_STATUS = "CLEAN";

    private final LifecycleTaskMapper taskMapper;
    private final LifecycleTaskDepMapper taskDepMapper;
    private final LifecycleTemplateTaskMapper templateTaskMapper;
    private final LifecycleCaseMapper caseMapper;
    private final LifecycleEvidenceLinkMapper evidenceLinkMapper;
    private final LifecycleEventMapper eventMapper;
    private final EngineerMapper engineerMapper;
    private final SysUserMapper sysUserMapper;
    private final LifecycleScopeService scopeService;
    private final com.ses.mapper.DocumentMapper documentMapper;
    private final DocumentLinkMapper documentLinkMapper;
    private final DocumentVersionMapper documentVersionMapper;
    private final com.ses.mapper.ApprovalRequestMapper approvalRequestMapper;
    /** タスク世代の増分（NF01 W3-16b）。 */
    private final AuthorizationEpochFence authorizationEpochFence;
    /** 担当変更の新担当（rank 3 S、NF01 W3-16b）。 */
    private final ActorShareLock actorShareLock;
    /** 証跡版一覧の文書ACL（文書のdownloadと同じ判定。NF01 W3-02 P2-2）。循環参照を避けるため遅延取得する。 */
    private final ObjectProvider<DocumentService> documentServiceProvider;

    /** 労働条件通知書の交付記録（#1258。JOINひな型のタスク完了判定）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.DocumentDeliveryMapper documentDeliveryMapper;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void startTask(Long taskId, Long userId) {
        SysUser user = requireActor(userId);
        String tenantId = scopeService.requireTenant(user);
        LockedTask locked = lockCaseThenTask(taskId, tenantId);
        LifecycleTask task = locked.task();
        LifecycleCase lcCase = locked.lcCase();
        if (!"ACTIVE".equals(lcCase.getStatus())) {
            throw BusinessException.of(400, "error.lifecycle.caseNotActive", "案件が進行中ではありません");
        }

        Engineer engineer = findEngineerInTenant(lcCase, tenantId);
        scopeService.assertCanEditTask(user, task, lcCase, engineer);

        if ("IN_PROGRESS".equals(task.getStatus())) {
            return; // 既に進行中なら冪等に成功
        }
        if (!"PENDING".equals(task.getStatus()) && !"ON_HOLD".equals(task.getStatus())) {
            throw BusinessException.of(400, "error.lifecycle.invalidStateTransition", "完了・免除・取消済みのタスクは開始できません");
        }
        assertPredecessorsCompleted(task, lcCase.getId(), tenantId);

        String before = task.getStatus();
        task.setStatus("IN_PROGRESS");
        task.setUpdatedBy(userId);
        int rows = taskMapper.updateById(task);
        if (rows == 0) {
            throw BusinessException.of(409, "error.concurrentModification", "タスクの状態が変更されました。再読み込みしてください。");
        }

        eventMapper.insert(LifecycleEvent.builder()
                .caseId(task.getCaseId())
                .taskId(taskId)
                .eventType("TASK_STARTED")
                .actorUserId(eventActorUserId(userId, user))
                .actorRoleSnapshot(user != null && user.getRole() != null ? user.getRole() : "SYSTEM")
                .actorType(eventActorType(userId, user))
                .confirmationSource(eventConfirmationSource(userId, user))
                .beforeState(before)
                .afterState("IN_PROGRESS")
                .occurredAt(LocalDateTime.now())
                .build());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void completeTask(Long taskId, Long userId, CompleteLifecycleTaskCommand cmd) {
        SysUser user = requireActor(userId);
        String tenantId = scopeService.requireTenant(user);
        LockedTask locked = lockCaseThenTask(taskId, tenantId);
        LifecycleTask task = locked.task();
        LifecycleCase lcCase = locked.lcCase();

        Engineer engineer = findEngineerInTenant(lcCase, tenantId);
        scopeService.assertCanEditTask(user, task, lcCase, engineer);

        if (isEvidenceType(task, "DUAL_CONFIRMATION")) {
            throw BusinessException.of(409, "error.lifecycle.invalidStateTransition");
        }

        if ("COMPLETED".equals(task.getStatus())) {
            return; // 認証・tenant・担当scope確認後に限り冪等成功
        }
        if ("WAIVED".equals(task.getStatus())) {
            throw BusinessException.of(400, "error.lifecycle.taskAlreadyWaived", "既に免除されたタスクです");
        }
        if (!"ACTIVE".equals(lcCase.getStatus())) {
            throw BusinessException.of(400, "error.lifecycle.caseNotActive", "案件が進行中ではありません");
        }
        if (!"IN_PROGRESS".equals(task.getStatus())) {
            throw BusinessException.of(400, "error.lifecycle.invalidStateTransition", "着手中のタスクのみ完了できます");
        }

        // 先行タスクがすべて完了しているかチェック
        assertPredecessorsCompleted(task, lcCase.getId(), tenantId);

        // 入社手続き（JOIN）の「労働条件通知書を渡す」タスク（#1258）は、
        // 交付の記録があれば完了にできる。記録が無いまま完了にはしない。
        if ("LABOR_CONDITION_NOTICE_DELIVERY".equals(task.getTaskCode())
                && documentDeliveryMapper != null) {
            Long delivered = documentDeliveryMapper.selectCount(
                    new LambdaQueryWrapper<com.ses.entity.DocumentDelivery>()
                            .eq(com.ses.entity.DocumentDelivery::getTenantId, tenantId)
                            .eq(com.ses.entity.DocumentDelivery::getEngineerId, engineer.getId())
                            .eq(com.ses.entity.DocumentDelivery::getDocumentType,
                                    "LABOR_CONDITION_NOTICE"));
            if (delivered == null || delivered == 0) {
                throw BusinessException.of(400, "laborNotice.error.deliveryRequiredForTask");
            }
        }

        // COMMENT の証跡強制（#346。証跡としてコメントを求める設定なのに空で完了できてはいけない）。
        // legacy行の小文字・前後空白（例: " comment "）でもすり抜けないよう正規化して判定する。
        if (isEvidenceType(task, "COMMENT")
                && (cmd == null || cmd.getCompletionComment() == null || cmd.getCompletionComment().isBlank())) {
            throw BusinessException.of(400, "error.lifecycle.evidenceCommentRequired", "証跡コメントの入力が必須です");
        }

        // DOCUMENT_LINK の証跡強制
        if (isEvidenceType(task, "DOCUMENT_LINK")) {
            if (cmd == null || cmd.getDocumentId() == null) {
                if (task.getIsMandatory() != null && task.getIsMandatory() == 1) {
                    throw BusinessException.of(400, "error.lifecycle.evidenceDocumentRequired", "証跡文書の添付が必須です");
                }
            }
        }

        // 証跡リンク登録 (DOCUMENT_LINK時など)
        if (cmd != null && cmd.getDocumentId() != null) {
            requireEvidenceDocumentInTenant(cmd.getDocumentId(), cmd.getDocumentVersionId(), tenantId);
            LifecycleEvidenceLink link = LifecycleEvidenceLink.builder()
                    .taskId(taskId)
                    .documentId(cmd.getDocumentId())
                    .documentVersionId(cmd.getDocumentVersionId())
                    .verifiedAt(LocalDateTime.now())
                    .verifiedBy(userId)
                    .remarks(cmd.getEvidenceRemarks())
                    .build();
            evidenceLinkMapper.insert(link);
        }

        String before = task.getStatus();
        task.setStatus("COMPLETED");
        task.setCompletedAt(LocalDateTime.now());
        task.setCompletedBy(userId);
        if (cmd != null) {
            task.setCompletionComment(cmd.getCompletionComment());
            if (cmd.getEvidenceDataJson() != null) {
                task.setEvidenceDataJson(cmd.getEvidenceDataJson());
            }
        }
        task.setUpdatedBy(userId);
        int rows = taskMapper.updateById(task);
        if (rows == 0) {
            throw BusinessException.of(409, "error.concurrentModification", "タスクの状態が変更されました。再読み込みしてください。");
        }

        eventMapper.insert(LifecycleEvent.builder()
                .caseId(task.getCaseId())
                .taskId(taskId)
                .eventType("TASK_COMPLETED")
                .actorUserId(eventActorUserId(userId, user))
                .actorRoleSnapshot(user != null && user.getRole() != null ? user.getRole() : "SYSTEM")
                .actorType(eventActorType(userId, user))
                .confirmationSource(eventConfirmationSource(userId, user))
                .beforeState(before)
                .afterState("COMPLETED")
                .detailsJson(cmd != null && cmd.getCompletionComment() != null
                        ? LifecycleEventDetailsJson.of("comment", cmd.getCompletionComment()) : null)
                .occurredAt(LocalDateTime.now())
                .build());

        // 後続タスクの自動昇格判定 (先行がすべてCOMPLETED/WAIVEDならIN_PROGRESSへ)
        promoteEligibleSuccessors(lcCase, taskId, userId, tenantId);
    }

    /**
     * 承認済みの例外申請でタスクを免除する。NF01 W3-16b（細粒度epoch計画 §3.4「waiveTask」・§4.2）: （承認確定経由では
     * 申請行 2 X の後に）4 X{案件} → 5 X{タスク} の順にlockし、免除した時だけタスク世代を1つ進める。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void waiveTask(Long taskId, Long userId, Long approvalRequestId, String reason) {
        SysUser user = requireActor(userId);
        String tenantId = scopeService.requireTenant(user);
        LockedTask locked = lockCaseThenTask(taskId, tenantId);
        LifecycleTask task = locked.task();
        LifecycleCase lcCase = locked.lcCase();
        Engineer engineer = findEngineerInTenant(lcCase, tenantId);
        scopeService.assertCanEditTask(user, task, lcCase, engineer);
        if ("COMPLETED".equals(task.getStatus()) || "WAIVED".equals(task.getStatus())) {
            return;
        }
        if (!"ACTIVE".equals(lcCase.getStatus())) {
            throw BusinessException.of(400, "error.lifecycle.caseNotActive", "進行中の案件のみタスク免除が可能です");
        }

        // 免除には必ず承認済みの ApprovalRequest (RequestType = LIFECYCLE_EXCEPTION,
        // targetType = LIFECYCLE_TASK, targetId = taskId, status = APPROVED) が必須。
        // 同じ種別でも資産貸与（ASSET_ASSIGNMENT）・要員（ENGINEER）宛ての申請があり、
        // targetId の数値がタスクIDと一致するだけでは免除の根拠にできない。
        // 作成経路は LifecycleApiController が targetType を固定し、汎用承認APIは
        // adapter を持つ種別を受け付けないため、正当な申請に値が欠けることはない
        // （target_type は NOT NULL）。null 許容にはしない。
        if (approvalRequestId == null) {
            throw BusinessException.of(400, "error.lifecycle.waiveRequiresApproval", "免除には承認済みの例外申請が必要です");
        }
        com.ses.entity.ApprovalRequest approvalReq = approvalRequestMapper.selectByIdAndTenant(approvalRequestId, tenantId);
        if (approvalReq == null || !"LIFECYCLE_EXCEPTION".equals(approvalReq.getRequestType())
                || !"LIFECYCLE_TASK".equals(approvalReq.getTargetType())
                || !taskId.equals(approvalReq.getTargetId())
                || !"APPROVED".equalsIgnoreCase(approvalReq.getStatus())) {
            throw BusinessException.of(400, "error.lifecycle.waiveRequiresApproval", "有効な承認済み例外申請が見つかりません");
        }

        String before = task.getStatus();
        task.setStatus("WAIVED");
        task.setApprovalRequestId(approvalRequestId);
        task.setCompletionComment("例外免除: " + (reason != null ? reason : ""));
        task.setCompletedAt(LocalDateTime.now());
        task.setCompletedBy(userId);
        task.setUpdatedBy(userId);
        int rows = taskMapper.updateById(task);
        if (rows == 0) {
            throw BusinessException.of(409, "error.concurrentModification");
        }
        // 免除はタスク世代を1つ進め、免除前の提出を確認できなくする（細粒度epoch計画 §2.2・§4.2。案件X → タスクX の後）。
        authorizationEpochFence.advance(TaskGenerationAnchors.of(lcCase, task));

        eventMapper.insert(LifecycleEvent.builder()
                .caseId(task.getCaseId())
                .taskId(taskId)
                .eventType("TASK_WAIVED")
                .actorUserId(eventActorUserId(userId, user))
                .actorRoleSnapshot(user != null && user.getRole() != null ? user.getRole() : "SYSTEM")
                .actorType(eventActorType(userId, user))
                .confirmationSource(eventConfirmationSource(userId, user))
                .beforeState(before)
                .afterState("WAIVED")
                .detailsJson(LifecycleEventDetailsJson.of(java.util.Map.of(
                        "approvalRequestId", approvalRequestId, "reason", reason != null ? reason : "")))
                .occurredAt(LocalDateTime.now())
                .build());

        // 後続タスクの自動昇格判定
        promoteEligibleSuccessors(lcCase, taskId, userId, tenantId);
    }

    @Override
    public void assertCanRequestWaiveException(Long taskId, Long userId) {
        SysUser user = requireActor(userId);
        String tenantId = scopeService.requireTenant(user);
        LifecycleTask task = taskMapper.selectByIdAndTenant(taskId, tenantId);
        if (task == null) {
            throw BusinessException.of(404, "error.lifecycle.taskNotFound", "タスクが見つかりません");
        }
        LifecycleCase lcCase = caseMapper.selectByIdAndTenant(task.getCaseId(), tenantId);
        if (lcCase == null) {
            throw BusinessException.of(404, "error.lifecycle.taskNotFound", "タスクが見つかりません");
        }
        Engineer engineer = findEngineerInTenant(lcCase, tenantId);
        scopeService.assertCanEditTask(user, task, lcCase, engineer);
        if (!"ACTIVE".equals(lcCase.getStatus())) {
            throw BusinessException.of(400, "error.lifecycle.caseNotActive", "進行中の案件のみ例外申請が可能です");
        }
        if ("WAIVED".equals(task.getStatus())) {
            throw BusinessException.of(400, "error.lifecycle.taskAlreadyWaived", "既に免除されたタスクです");
        }
        if ("COMPLETED".equals(task.getStatus())) {
            throw BusinessException.of(400, "error.lifecycle.invalidStateTransition", "完了済みのタスクは免除できません");
        }
    }

    @Override
    public List<com.ses.dto.common.OptionDto> listWaiveApprovals(Long taskId, Long userId) {
        SysUser user = requireActor(userId);
        String tenantId = scopeService.requireTenant(user);
        LifecycleTask task = taskMapper.selectByIdAndTenant(taskId, tenantId);
        if (task == null) {
            throw BusinessException.of(404, "error.lifecycle.taskNotFound", "タスクが見つかりません");
        }
        LifecycleCase lcCase = caseMapper.selectByIdAndTenant(task.getCaseId(), tenantId);
        if (lcCase == null) {
            throw BusinessException.of(404, "error.lifecycle.taskNotFound", "タスクが見つかりません");
        }
        Engineer engineer = findEngineerInTenant(lcCase, tenantId);
        scopeService.assertCanEditTask(user, task, lcCase, engineer);
        // waiveTask が受け付ける条件（種別・対象種別・対象タスク・承認済み）と同源にする。
        return approvalRequestMapper.selectList(new LambdaQueryWrapper<com.ses.entity.ApprovalRequest>()
                        .eq(com.ses.entity.ApprovalRequest::getTenantId, tenantId)
                        .eq(com.ses.entity.ApprovalRequest::getRequestType, "LIFECYCLE_EXCEPTION")
                        .eq(com.ses.entity.ApprovalRequest::getTargetType, "LIFECYCLE_TASK")
                        .eq(com.ses.entity.ApprovalRequest::getTargetId, taskId)
                        .in(com.ses.entity.ApprovalRequest::getStatus, List.of("approved", "APPROVED"))
                        .orderByDesc(com.ses.entity.ApprovalRequest::getId))
                .stream()
                .map(r -> new com.ses.dto.common.OptionDto(r.getId(),
                        r.getRequestNo() != null && !r.getRequestNo().isBlank()
                                ? r.getRequestNo() : "#" + r.getId()))
                .toList();
    }

    /**
     * タスクの担当者を変更する。NF01 W3-16b（細粒度epoch計画 §3.4「reassignTask」・§4.2）: 3 S{新担当（要求で既知）} →
     * 4 X{案件} → 5 X{タスク} の順にlockし、担当者が変わった時だけタスク世代を1つ進める（旧担当の提出を確認できなくする）。
     * 新担当の有効性は共有lock下の現在値で判定する（判定直後の無効化・role変更と直列化する）。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void reassignTask(Long taskId, Long newAssigneeUserId, Long actorUserId, String reason) {
        SysUser actor = requireActor(actorUserId);
        String tenantId = scopeService.requireTenant(actor);
        // rank 3 S: 新担当の利用者行は案件・タスクより先に取る（取得後に判定するのは従来どおり案件・権限の確認の後）。
        SysUser newAssignee = newAssigneeUserId == null ? null : actorShareLock.lockActive(newAssigneeUserId, tenantId);
        LockedTask locked = lockCaseThenTask(taskId, tenantId);
        LifecycleTask task = locked.task();

        // 案件がACTIVEであることを確認（終端状態の案件は担当変更不可）
        LifecycleCase lcCase = locked.lcCase();
        if (!"ACTIVE".equals(lcCase.getStatus())) {
            throw BusinessException.of(400, "error.lifecycle.caseNotActive", "進行中の案件のタスクのみ担当者を変更できます");
        }

        // 操作者のタスク編集権限チェック
        Engineer engineer = findEngineerInTenant(lcCase, tenantId);
        scopeService.assertCanEditTask(actor, task, lcCase, engineer);

        if (newAssignee == null || newAssignee.getStatus() == null || newAssignee.getStatus() != 1) {
            throw BusinessException.of(400, "error.lifecycle.invalidAssignee", "有効なユーザーを指定してください");
        }
        // 社内専用（本人非公開）のタスクは要員ロールの利用者へ割り当てない。割り当てると期日接近・超過や確認待ちの通知で
        // タスク名・案件titleが要員側へ渡り、その要員が案件の対象本人であることもある（RB-POSTLAUNCH review P3-8）。
        if ("要員".equals(newAssignee.getRole()) && !Integer.valueOf(1).equals(task.getIsEngineerVisible())) {
            throw BusinessException.of(400, "error.lifecycle.internalTaskEngineerAssignee");
        }

        Long oldAssigneeId = task.getAssigneeUserId();
        String oldAssigneeRole = task.getAssigneeRole();
        task.setAssigneeUserId(newAssignee.getId());
        task.setAssigneeRole(newAssignee.getRole());
        task.setAssigneeNameSnapshot(newAssignee.getRealName() != null ? newAssignee.getRealName() : newAssignee.getUsername());
        task.setUpdatedBy(actorUserId);
        int rows = taskMapper.updateById(task);
        if (rows == 0) {
            throw BusinessException.of(409, "error.concurrentModification");
        }
        // 担当（利用者・role）が変わった時だけ進める（同じ担当への再保存では進めない。E-4）。
        if (!Objects.equals(oldAssigneeId, newAssignee.getId()) || !Objects.equals(oldAssigneeRole, newAssignee.getRole())) {
            authorizationEpochFence.advance(TaskGenerationAnchors.of(lcCase, task));
        }

        eventMapper.insert(LifecycleEvent.builder()
                .caseId(task.getCaseId())
                .taskId(taskId)
                .eventType("TASK_REASSIGNED")
                .actorUserId(eventActorUserId(actorUserId, actor))
                .actorRoleSnapshot(actor != null && actor.getRole() != null ? actor.getRole() : "SYSTEM")
                .actorType(eventActorType(actorUserId, actor))
                .confirmationSource(eventConfirmationSource(actorUserId, actor))
                // 旧担当が未割当（null）なら文字列 "null" ではなく「-」で保存する（#349。画面に null・生IDを出さない）
                .beforeState(oldAssigneeId != null ? String.valueOf(oldAssigneeId) : "-")
                .afterState(newAssigneeUserId != null ? String.valueOf(newAssigneeUserId) : "-")
                .detailsJson(LifecycleEventDetailsJson.of("reason", reason))
                .occurredAt(LocalDateTime.now())
                .build());
    }

    /** 順序列（#347）: 案件が参照する版のテンプレート定義の並び順をタスクコードで引く。 */
    private Map<String, Integer> stepOrderByTaskCode(Long templateId) {
        if (templateId == null) {
            return Map.of();
        }
        Map<String, Integer> stepOrder = templateTaskMapper.selectByTemplateId(templateId).stream()
                .filter(t -> t.getSortOrder() != null)
                .collect(Collectors.toMap(LifecycleTemplateTask::getTaskCode, LifecycleTemplateTask::getSortOrder,
                        (left, right) -> left));
        // 起票時に補った課題（#1353）は定義に無いため、最大の次の刻みで最後に出す（#1478）。
        int nextStepOrder = stepOrder.values().stream()
                .mapToInt(Integer::intValue).max().orElse(0) + 10;
        stepOrder.putIfAbsent("LABOR_CONDITION_NOTICE_DELIVERY", nextStepOrder);
        return stepOrder;
    }

    @Override
    public List<LifecycleTaskDto> getTasksByCaseId(Long caseId, SysUser currentUser) {
        String tenantId = scopeService.requireTenant(currentUser);
        LifecycleCase lcCase = caseMapper.selectByIdAndTenant(caseId, tenantId);
        if (lcCase == null) throw BusinessException.of(404, "error.lifecycle.caseNotFound");
        Engineer engineer = findEngineerInTenant(lcCase, tenantId);
        scopeService.assertCanViewCase(currentUser, lcCase, engineer);
        List<LifecycleTask> allTasks = taskMapper.selectByCaseIdAndTenant(caseId, tenantId);
        List<LifecycleTaskDep> allDeps = taskDepMapper.selectByCaseIdAndTenant(caseId, tenantId);

        Map<Long, String> taskCodeById = allTasks.stream().collect(Collectors.toMap(LifecycleTask::getId, LifecycleTask::getTaskCode));
        Map<Long, List<String>> predCodesByTaskId = new HashMap<>();
        Map<Long, List<Long>> predTaskIdsByTaskId = new HashMap<>();
        for (LifecycleTaskDep dep : allDeps) {
            String predCode = taskCodeById.get(dep.getPredecessorTaskId());
            if (predCode != null) {
                predTaskIdsByTaskId.computeIfAbsent(dep.getSuccessorTaskId(), k -> new ArrayList<>()).add(dep.getPredecessorTaskId());
                LifecycleTask predecessor = allTasks.stream()
                        .filter(t -> Objects.equals(t.getId(), dep.getPredecessorTaskId())).findFirst().orElse(null);
                if (predecessor != null && scopeService.isTaskVisibleToUser(currentUser, predecessor)) {
                    predCodesByTaskId.computeIfAbsent(dep.getSuccessorTaskId(), k -> new ArrayList<>()).add(predCode);
                }
            }
        }

        Map<Long, LifecycleTask> taskMapById = allTasks.stream().collect(Collectors.toMap(LifecycleTask::getId, t -> t));
        Map<String, Integer> stepOrderByTaskCode = stepOrderByTaskCode(lcCase.getTemplateId());
        LocalDate today = LocalDate.now();

        return allTasks.stream()
                .filter(t -> scopeService.isTaskVisibleToUser(currentUser, t))
                .map(task -> {
                    boolean isCompleted = "COMPLETED".equals(task.getStatus()) || "WAIVED".equals(task.getStatus());
                    List<Long> predIds = predTaskIdsByTaskId.getOrDefault(task.getId(), List.of());
                    boolean ready = predIds.stream().allMatch(pId -> {
                        LifecycleTask pTask = taskMapById.get(pId);
                        return pTask != null && ("COMPLETED".equals(pTask.getStatus()) || "WAIVED".equals(pTask.getStatus()));
                    });

                    boolean overdue = task.getDueDate() != null && task.getDueDate().isBefore(today) && !isCompleted;

                    return LifecycleTaskDto.builder()
                            .id(task.getId())
                            .caseId(task.getCaseId())
                            .taskCode(task.getTaskCode())
                            .taskName(task.getTaskName())
                            .stepOrder(stepOrderByTaskCode.get(task.getTaskCode()))
                            .description(task.getDescription())
                            .dueDate(task.getDueDate())
                            .assigneeUserId(task.getAssigneeUserId())
                            .assigneeRole(task.getAssigneeRole())
                            .assigneeNameSnapshot(task.getAssigneeNameSnapshot())
                            .isMandatory(task.getIsMandatory())
                            .isBlocking(task.getIsBlocking())
                            .evidenceType(task.getEvidenceType())
                            .isEngineerVisible(task.getIsEngineerVisible())
                            .status(task.getStatus())
                            .completedAt(task.getCompletedAt())
                            .completedBy(task.getCompletedBy())
                            .completionComment(task.getCompletionComment())
                            .evidenceDataJson(task.getEvidenceDataJson())
                            .approvalRequestId(task.getApprovalRequestId())
                            .version(task.getVersion())
                            .predecessorTaskCodes(predCodesByTaskId.getOrDefault(task.getId(), List.of()))
                            .readyToStart(ready)
                            .overdue(overdue)
                            .build();
                })
                .collect(Collectors.toList());
    }

    @Override
    public LifecycleTaskDto getTaskDetail(Long taskId, SysUser currentUser) {
        String tenantId = scopeService.requireTenant(currentUser);
        LifecycleTask task = taskMapper.selectByIdAndTenant(taskId, tenantId);
        if (task == null) {
            throw BusinessException.of(404, "error.lifecycle.taskNotFound");
        }
        LifecycleCase lcCase = caseMapper.selectByIdAndTenant(task.getCaseId(), tenantId);
        if (lcCase == null) throw BusinessException.of(404, "error.lifecycle.taskNotFound");
        Engineer engineer = findEngineerInTenant(lcCase, tenantId);
        if (!scopeService.canViewCase(currentUser, lcCase, engineer)
                || !scopeService.isTaskVisibleToUser(currentUser, task)) {
            throw BusinessException.of(404, "error.lifecycle.taskNotFound");
        }

        List<LifecycleEvidenceLink> evidenceLinks = evidenceLinkMapper.selectByTaskId(taskId);
        Long docId = evidenceLinks != null && !evidenceLinks.isEmpty() ? evidenceLinks.get(0).getDocumentId() : null;

        SysUser completedUser = task.getCompletedBy() != null ? sysUserMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getId, task.getCompletedBy()).eq(SysUser::getTenantId, tenantId)) : null;

        return LifecycleTaskDto.builder()
                .id(task.getId())
                .caseId(task.getCaseId())
                .taskCode(task.getTaskCode())
                .taskName(task.getTaskName())
                .stepOrder(stepOrderByTaskCode(lcCase.getTemplateId()).get(task.getTaskCode()))
                .description(task.getDescription())
                .dueDate(task.getDueDate())
                .assigneeUserId(task.getAssigneeUserId())
                .assigneeRole(task.getAssigneeRole())
                .assigneeNameSnapshot(task.getAssigneeNameSnapshot())
                .isMandatory(task.getIsMandatory())
                .isBlocking(task.getIsBlocking())
                .evidenceType(task.getEvidenceType())
                .isEngineerVisible(task.getIsEngineerVisible())
                .status(task.getStatus())
                .completedAt(task.getCompletedAt())
                .completedBy(task.getCompletedBy())
                .completedByName(completedUser != null ? (completedUser.getRealName() != null ? completedUser.getRealName() : completedUser.getUsername()) : "")
                .completionComment(task.getCompletionComment())
                .evidenceDataJson(task.getEvidenceDataJson())
                .approvalRequestId(task.getApprovalRequestId())
                .version(task.getVersion())
                .documentId(docId)
                .build();
    }

    @Override
    public List<LifecycleTaskDto> getMyPendingTasks(SysUser currentUser) {
        String tenantId = scopeService.requireTenant(currentUser);
        List<LifecycleTask> tasks = taskMapper.selectMyPendingByTenant(tenantId, currentUser.getId(), currentUser.getRole());

        // 本人可視性チェック（案件は順序列の解決にも使うため保持する）
        Map<Long, LifecycleCase> caseById = new HashMap<>();
        Map<Long, Map<String, Integer>> stepOrderByTemplateId = new HashMap<>();
        Map<Long, String> engineerNameByCaseId = new HashMap<>();
        return tasks.stream()
                .filter(t -> {
                    LifecycleCase lcCase = caseById.computeIfAbsent(t.getCaseId(),
                            caseId -> caseMapper.selectByIdAndTenant(caseId, tenantId));
                    if (lcCase == null) return false;
                    Engineer engineer = findEngineerInTenant(lcCase, tenantId);
                    engineerNameByCaseId.putIfAbsent(lcCase.getId(),
                            engineer != null ? engineer.getFullName() : null);
                    return scopeService.canViewCase(currentUser, lcCase, engineer)
                            && scopeService.isTaskVisibleToUser(currentUser, t);
                })
                .map(t -> LifecycleTaskDto.builder()
                        .id(t.getId())
                        .caseId(t.getCaseId())
                        .caseNo(caseById.get(t.getCaseId()).getCaseNo())
                        .engineerName(engineerNameByCaseId.get(t.getCaseId()))
                        .taskCode(t.getTaskCode())
                        .taskName(t.getTaskName())
                        .stepOrder(stepOrderByTemplateId
                                .computeIfAbsent(caseById.get(t.getCaseId()).getTemplateId(), this::stepOrderByTaskCode)
                                .get(t.getTaskCode()))
                        .description(t.getDescription())
                        .dueDate(t.getDueDate())
                        .assigneeUserId(t.getAssigneeUserId())
                        .assigneeRole(t.getAssigneeRole())
                        .assigneeNameSnapshot(t.getAssigneeNameSnapshot())
                        .isMandatory(t.getIsMandatory())
                        .isBlocking(t.getIsBlocking())
                        .evidenceType(t.getEvidenceType())
                        .isEngineerVisible(t.getIsEngineerVisible())
                        .status(t.getStatus())
                        .version(t.getVersion())
                        .build())
                .collect(Collectors.toList());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void correctCompletedTask(Long taskId, Long actorUserId, String correctionNote) {
        SysUser actor = requireActor(actorUserId);
        String tenantId = scopeService.requireTenant(actor);
        LifecycleTask task = taskMapper.selectByIdAndTenant(taskId, tenantId);
        if (task == null) {
            throw BusinessException.of(404, "error.lifecycle.taskNotFound", "タスクが見つかりません");
        }

        LifecycleCase lcCase = caseMapper.selectByIdAndTenant(task.getCaseId(), tenantId);
        if (lcCase == null) {
            throw BusinessException.of(404, "error.lifecycle.caseNotFound", "案件が見つかりません");
        }
        if ("CANCELLED".equals(lcCase.getStatus())) {
            throw BusinessException.of(400, "error.lifecycle.caseCancelled", "取消済みの案件のタスクは訂正できません");
        }

        Engineer engineer = findEngineerInTenant(lcCase, tenantId);
        scopeService.assertCanEditTask(actor, task, lcCase, engineer);

        if (!"COMPLETED".equals(task.getStatus()) && !"WAIVED".equals(task.getStatus())) {
            throw BusinessException.of(400, "error.lifecycle.taskNotCompleted",
                    "完了済みまたは免除済みのタスクのみ訂正記録が可能です（現在のステータス: " + task.getStatus() + "）");
        }
        if (correctionNote == null || correctionNote.isBlank()) {
            throw BusinessException.of(400, "error.lifecycle.correctionNoteRequired", "訂正内容の記述は必須です");
        }

        // 訂正はイベント追記INSERTのみ（タスクのステータスは変更しない）
        eventMapper.insert(LifecycleEvent.builder()
                .caseId(task.getCaseId())
                .taskId(taskId)
                .eventType("TASK_CORRECTION")
                .actorUserId(eventActorUserId(actorUserId, actor))
                .actorRoleSnapshot(actor != null && actor.getRole() != null ? actor.getRole() : "SYSTEM")
                .actorType(eventActorType(actorUserId, actor))
                .confirmationSource(eventConfirmationSource(actorUserId, actor))
                .beforeState(task.getStatus())
                .afterState(task.getStatus()) // ステータスは変更なし
                .detailsJson(LifecycleEventDetailsJson.of("correctionNote", correctionNote))
                .occurredAt(LocalDateTime.now())
                .build());

        log.info("Recorded correction for task {} in case {} by user {}: {}", taskId, lcCase.getId(), actorUserId, correctionNote);
    }

    /**
     * 先行タスクの完了判定。案件ロック保持下で先行タスクをid昇順にlocking readし、
     * RR snapshotの古い状態（並行完了直後の未反映）で誤判定しない。
     */
    private void assertPredecessorsCompleted(LifecycleTask task, Long caseId, String tenantId) {
        List<LifecycleTaskDep> deps = taskDepMapper.selectBySuccessorTaskIdAndTenant(task.getId(), tenantId);
        if (deps == null || deps.isEmpty()) return;

        Map<Long, LifecycleTask> predecessors = lockTasksInIdOrder(caseId, deps.stream()
                .map(LifecycleTaskDep::getPredecessorTaskId).collect(Collectors.toList()));
        for (LifecycleTaskDep dep : deps) {
            if (!isDone(predecessors.get(dep.getPredecessorTaskId()))) {
                throw BusinessException.of(400, "error.lifecycle.predecessorNotCompleted",
                        "前提条件が未充足のため実行できません");
            }
        }
    }

    /**
     * 後続タスクの自動昇格。後続タスクとその全先行タスクを1回の掃引でid昇順に行ロックしてから判定する。
     * 依存定義順にロックすると同一案件の並行完了で取得順が揃わず、また先行タスクを
     * 非ロック読取するとRR snapshotで並行完了を見落として昇格が失われる（NF01 batch 0 L3）。
     */
    private void promoteEligibleSuccessors(LifecycleCase lcCase, Long completedTaskId, Long actorUserId, String tenantId) {
        List<LifecycleTaskDep> succDeps = taskDepMapper.selectByPredecessorTaskIdAndTenant(completedTaskId, tenantId);
        if (succDeps == null || succDeps.isEmpty()) return;

        Set<Long> successorIds = succDeps.stream()
                .map(LifecycleTaskDep::getSuccessorTaskId)
                .filter(Objects::nonNull)
                .collect(Collectors.toCollection(TreeSet::new));
        Map<Long, List<Long>> predecessorIdsBySuccessor = new TreeMap<>();
        Set<Long> lockIds = new TreeSet<>(successorIds);
        for (Long succId : successorIds) {
            List<Long> predecessorIds = taskDepMapper.selectBySuccessorTaskIdAndTenant(succId, tenantId).stream()
                    .map(LifecycleTaskDep::getPredecessorTaskId)
                    .filter(Objects::nonNull)
                    .collect(Collectors.toList());
            predecessorIdsBySuccessor.put(succId, predecessorIds);
            lockIds.addAll(predecessorIds);
        }
        Map<Long, LifecycleTask> lockedTasks = lockTasksInIdOrder(lcCase.getId(), lockIds);

        for (Long succId : successorIds) {
            LifecycleTask succ = lockedTasks.get(succId);
            if (succ == null || !"PENDING".equals(succ.getStatus())) {
                continue;
            }
            boolean allDone = predecessorIdsBySuccessor.getOrDefault(succId, List.of()).stream()
                    .allMatch(predecessorId -> isDone(lockedTasks.get(predecessorId)));
            if (!allDone) {
                continue;
            }
            // 書く列（status・updated_by・updated_at・version）だけを指名する（W3-21a review P3-13）。lock後に読んだ entity全体を
            // updateById で書き戻すと、昇格と無関係な列まで同じ値で上書きする経路になる。
            int version = succ.getVersion() == null ? 0 : succ.getVersion();
            com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<LifecycleTask> promote =
                    new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<LifecycleTask>()
                            .eq(LifecycleTask::getId, succId)
                            .eq(LifecycleTask::getCaseId, lcCase.getId())
                            .eq(LifecycleTask::getStatus, "PENDING")
                            .eq(LifecycleTask::getVersion, version)
                            .set(LifecycleTask::getStatus, "IN_PROGRESS")
                            .set(LifecycleTask::getUpdatedBy, actorUserId)
                            .set(LifecycleTask::getUpdatedAt, LocalDateTime.now())
                            .set(LifecycleTask::getVersion, version + 1);
            if (taskMapper.update(null, promote) != 1) {
                throw BusinessException.of(409, "error.common.optimisticLock");
            }

            eventMapper.insert(LifecycleEvent.builder()
                    .caseId(lcCase.getId())
                    .taskId(succId)
                    .eventType("TASK_STARTED")
                    .actorUserId(null)
                    .actorRoleSnapshot("SYSTEM")
                    .actorType(ActorType.SYSTEM.name())
                    .confirmationSource(ConfirmationSource.SCHEDULER_POLL.name())
                    .beforeState("PENDING")
                    .afterState("IN_PROGRESS")
                    .detailsJson("{\"autoPromoted\":true}")
                    .occurredAt(LocalDateTime.now())
                    .build());
        }
    }

    /**
     * タスク操作の行ロックを「案件 → タスク」の順で取得する（NF01 batch 0 L1）。
     * 所属案件IDは非ロック読取で特定するだけで、ロックは案件行を先に取る。
     * 返す案件・タスクはロック取得後の現在値であり、以後の状態判定はこの値で行う。
     */
    private LockedTask lockCaseThenTask(Long taskId, String tenantId) {
        LifecycleTask located = taskId == null ? null : taskMapper.selectByIdAndTenant(taskId, tenantId);
        if (located == null) {
            throw BusinessException.of(404, "error.lifecycle.taskNotFound", "タスクが見つかりません");
        }
        LifecycleCase lcCase = caseMapper.selectByIdForUpdateAndTenant(located.getCaseId(), tenantId);
        if (lcCase == null) {
            throw BusinessException.of(404, "error.lifecycle.taskNotFound", "タスクが見つかりません");
        }
        LifecycleTask task = taskMapper.selectByIdAndCaseIdForUpdate(taskId, lcCase.getId());
        if (task == null) {
            throw BusinessException.of(404, "error.lifecycle.taskNotFound", "タスクが見つかりません");
        }
        return new LockedTask(lcCase, task);
    }

    /**
     * ロック済み案件配下のタスクを、この呼出しの中でid昇順に行ロックする。存在しないIDは結果に含めない。
     *
     * <p>注意：transaction全体では「操作対象タスク → 他タスクをid昇順」の順になる（例：タスクBの完了後にAをロック）。
     * タスク行同士の順序が問題にならないのは、すべてのタスクロックが同一案件行のFOR UPDATE保持下で取られ、
     * 案件行が真の直列化点になっているためである。案件ロックを外す変更をしてはならない。</p>
     */
    private Map<Long, LifecycleTask> lockTasksInIdOrder(Long caseId, Collection<Long> taskIds) {
        Map<Long, LifecycleTask> locked = new TreeMap<>();
        if (taskIds == null) {
            return locked;
        }
        for (Long id : new TreeSet<>(taskIds.stream().filter(Objects::nonNull).collect(Collectors.toSet()))) {
            LifecycleTask task = taskMapper.selectByIdAndCaseIdForUpdate(id, caseId);
            if (task != null) {
                locked.put(id, task);
            }
        }
        return locked;
    }

    private boolean isDone(LifecycleTask task) {
        return task != null && ("COMPLETED".equals(task.getStatus()) || "WAIVED".equals(task.getStatus()));
    }

    /**
     * 証跡文書と固定する版をactorのtenant内に限定して解決する（決定 B-NF01-4 / Q-9）。
     * <ol>
     *   <li>文書はactorのtenant内に限る。他tenantの文書・存在しないIDは同じ「文書が見つかりません」で拒否し、存在を推測させない。</li>
     *   <li>版の指定は必須とし、版を固定しない（versionless）証跡は400で拒否する。画面は {@link #listEvidenceVersions} の
     *       CLEAN版一覧から利用者に版を選ばせ、その版IDを送る。NF01はCONFIRM完成後に公開し機能スイッチも既定OFFのため、
     *       「CONFIRM公開時に拒否」を前倒しして現時点から拒否する（判断の経緯は
     *       .kiro/specs/engineer-lifecycle-workflow/runbook.md §5.4）。</li>
     *   <li>版は同tenantかつ同文書の版に限る。別文書・他tenantの版は「文書が見つかりません」で拒否する。</li>
     *   <li>版はscan結果がCLEANのものに限る。未検査・拒否済みの版を証跡として固定しない。</li>
     * </ol>
     * 判定順は文書 → 版指定の有無 → 版の所属 → CLEANとし、他tenant文書の拒否理由を版の有無で変えない。
     */
    private void requireEvidenceDocumentInTenant(Long documentId, Long documentVersionId, String tenantId) {
        Document document = documentMapper.selectOne(new LambdaQueryWrapper<Document>()
                .eq(Document::getId, documentId)
                .eq(Document::getTenantId, tenantId));
        if (document == null) {
            throw BusinessException.of(400, "error.document.notFound");
        }
        // 文書のdownloadと同じACL（FINAL-FIX、W3-02 P2-2 と同じ）。閲覧できない文書は存在しない文書と同じ400にする
        assertEvidenceDocumentReadable(document, 400);
        if (documentVersionId == null) {
            throw BusinessException.of(400, "error.lifecycle.evidenceVersionRequired",
                    "証跡文書の版を選択してください");
        }
        DocumentVersion version = documentVersionMapper.selectOne(new LambdaQueryWrapper<DocumentVersion>()
                .eq(DocumentVersion::getId, documentVersionId)
                .eq(DocumentVersion::getTenantId, tenantId)
                .eq(DocumentVersion::getDocumentId, document.getId()));
        if (version == null) {
            throw BusinessException.of(400, "error.document.notFound");
        }
        if (!CLEAN_SCAN_STATUS.equals(version.getScanStatus())) {
            throw BusinessException.of(400, "error.lifecycle.evidenceVersionNotClean",
                    "選択した版はウイルス検査を通過していないため証跡にできません");
        }
    }

    /** 証跡系の読取り共通の認可（tenant・案件・要員・担当scope）。 */
    private record EvidenceTaskContext(String tenantId, LifecycleTask task, LifecycleCase lcCase, Engineer engineer) {
    }

    private EvidenceTaskContext requireEvidenceTask(Long taskId, SysUser currentUser) {
        String tenantId = scopeService.requireTenant(currentUser);
        LifecycleTask task = taskId == null ? null : taskMapper.selectByIdAndTenant(taskId, tenantId);
        if (task == null) {
            throw BusinessException.of(404, "error.lifecycle.taskNotFound", "タスクが見つかりません");
        }
        LifecycleCase lcCase = caseMapper.selectByIdAndTenant(task.getCaseId(), tenantId);
        if (lcCase == null) {
            throw BusinessException.of(404, "error.lifecycle.taskNotFound", "タスクが見つかりません");
        }
        Engineer engineer = engineerMapper.selectOne(new LambdaQueryWrapper<Engineer>()
                .eq(Engineer::getId, lcCase.getEngineerId()).eq(Engineer::getTenantId, tenantId));
        if (engineer == null) {
            throw BusinessException.of(404, "error.lifecycle.taskNotFound", "タスクが見つかりません");
        }
        scopeService.assertCanEditTask(currentUser, task, lcCase, engineer);
        return new EvidenceTaskContext(tenantId, task, lcCase, engineer);
    }

    @Override
    public List<LifecycleEvidenceDocumentDto> listCaseEvidenceDocuments(Long taskId, SysUser currentUser) {
        // 認可（tenant・閲覧scope・担当者）は完了操作と同じ。候補は案件の要員に紐付いた書類だけ。
        EvidenceTaskContext ctx = requireEvidenceTask(taskId, currentUser);
        return listEvidenceDocuments(taskId, ctx.lcCase().getEngineerId(), currentUser);
    }

    @Override
    public List<LifecycleEvidenceDocumentDto> listEvidenceDocuments(Long taskId, Long engineerId, SysUser currentUser) {
        EvidenceTaskContext ctx = requireEvidenceTask(taskId, currentUser);
        // 候補は案件本人の書類だけ。他要員のIDを渡されても存在しないタスクと同じ404にする。
        if (engineerId == null || !engineerId.equals(ctx.lcCase().getEngineerId())) {
            throw BusinessException.of(404, "error.lifecycle.taskNotFound", "タスクが見つかりません");
        }
        List<Long> documentIds = documentLinkMapper.findDocumentIdsByTargetForTenant(
                ctx.tenantId(), "ENGINEER", engineerId);
        if (documentIds == null || documentIds.isEmpty()) {
            return List.of();
        }
        List<Document> documents = documentMapper.selectList(new LambdaQueryWrapper<Document>()
                .eq(Document::getTenantId, ctx.tenantId())
                .in(Document::getId, documentIds.stream().distinct().toList())
                .orderByDesc(Document::getId));
        if (documents == null || documents.isEmpty()) {
            return List.of();
        }
        // 版を選べない書類（CLEAN版なし）を候補に出しても提出できないため除外する。
        Set<Long> cleanDocumentIds = documentVersionMapper.selectList(new LambdaQueryWrapper<DocumentVersion>()
                        .eq(DocumentVersion::getTenantId, ctx.tenantId())
                        .eq(DocumentVersion::getScanStatus, CLEAN_SCAN_STATUS)
                        .in(DocumentVersion::getDocumentId,
                                documents.stream().map(Document::getId).toList()))
                .stream().map(DocumentVersion::getDocumentId).collect(Collectors.toSet());
        List<LifecycleEvidenceDocumentDto> result = new ArrayList<>();
        for (Document document : documents) {
            if (!cleanDocumentIds.contains(document.getId())) {
                continue;
            }
            try {
                assertEvidenceDocumentReadable(document, 404);
            } catch (BusinessException denied) {
                // ACLを通らない書類は候補にも出さない（存在を推測させない）。
                continue;
            }
            result.add(LifecycleEvidenceDocumentDto.builder()
                    .id(document.getId())
                    .title(document.getTitle())
                    .documentNo(document.getDocumentNo())
                    .build());
        }
        return result;
    }

    /**
     * タスク証跡として選べる文書版（scan結果CLEAN）を版番号の降順で返す（Q-9: 画面で版を選択する）。
     *
     * <p>認可は完了操作と同じにする: actorのtenant、案件・要員のtenant一致、{@link LifecycleScopeService#assertCanEditTask}
     * （閲覧scope・本人公開・担当者）。文書はactorのtenant内に限り、他tenant・存在しない文書は区別せず404とする。
     * 返すのは版ID・版番号・登録日時だけで、元ファイル名・storage key・hashは返さない
     * （文書台帳の閲覧権限を持たない担当者にも、完了時に指定できる範囲以上の情報を出さない）。</p>
     *
     * <p>文書は、文書のdownloadと同じACL（{@link DocumentService#assertDocumentAccessAllowed}）も通す（W3-02 P2-2）。タスクを
     * 編集できても、閲覧できない文書（他要員・scope外のlink先・専用種別）の版の有無と版番号は出さない。要員本人の経路
     * （{@code MyLifecycleApiController}）も同じ判定を通る。ACLの拒否は存在しない文書と同じ404にし、存在を推測させない。</p>
     */
    @Override
    public List<LifecycleEvidenceVersionDto> listEvidenceVersions(Long taskId, Long documentId, SysUser currentUser) {
        String tenantId = requireEvidenceTask(taskId, currentUser).tenantId();

        Document document = documentId == null ? null : documentMapper.selectOne(new LambdaQueryWrapper<Document>()
                .eq(Document::getId, documentId)
                .eq(Document::getTenantId, tenantId));
        if (document == null) {
            throw BusinessException.of(404, "error.document.notFound");
        }
        assertEvidenceDocumentReadable(document, 404);
        List<DocumentVersion> versions = documentVersionMapper.findByTenantAndDocumentId(tenantId, document.getId());
        if (versions == null) {
            return List.of();
        }
        return versions.stream()
                .filter(version -> version != null && CLEAN_SCAN_STATUS.equals(version.getScanStatus()))
                .filter(version -> Objects.equals(version.getDocumentId(), document.getId()))
                .sorted(Comparator.comparing(DocumentVersion::getVersionNo,
                        Comparator.nullsLast(Comparator.reverseOrder())))
                .map(version -> LifecycleEvidenceVersionDto.builder()
                        .id(version.getId())
                        .documentId(version.getDocumentId())
                        .versionNo(version.getVersionNo())
                        .createdAt(version.getCreatedAt())
                        .build())
                .collect(Collectors.toList());
    }

    /**
     * 文書のdownloadと同じACLを通す。拒否（403・404）とACLを判定できない状態は、どれも呼出し経路で存在しない文書に返すのと
     * 同じ応答（{@code notFoundStatus} と {@code error.document.notFound}）にする。版一覧（404）と完了報告の証跡（400）の
     * どちらでも存在を推測させない（fail-closed）。
     */
    private void assertEvidenceDocumentReadable(Document document, int notFoundStatus) {
        DocumentService documentService = documentServiceProvider.getIfAvailable();
        if (documentService == null) {
            throw BusinessException.of(notFoundStatus, "error.document.notFound");
        }
        try {
            documentService.assertDocumentAccessAllowed(document);
        } catch (BusinessException denied) {
            throw BusinessException.of(notFoundStatus, "error.document.notFound");
        }
    }

    /** 証跡種別の判定。保存時は正規化済みだが、legacy行の大小文字・前後空白の揺れでも強制をすり抜けさせない。 */
    private static boolean isEvidenceType(LifecycleTask task, String expected) {
        return task.getEvidenceType() != null && expected.equalsIgnoreCase(task.getEvidenceType().strip());
    }

    private record LockedTask(LifecycleCase lcCase, LifecycleTask task) {
    }

    private SysUser requireActor(Long userId) {
        SysUser actor = userId == null ? null : sysUserMapper.selectById(userId);
        scopeService.requireTenant(actor);
        return actor;
    }

    private Engineer findEngineerInTenant(LifecycleCase lcCase, String tenantId) {
        Engineer engineer = engineerMapper.selectOne(new LambdaQueryWrapper<Engineer>()
                .eq(Engineer::getId, lcCase.getEngineerId()).eq(Engineer::getTenantId, tenantId));
        if (engineer == null) throw BusinessException.of(404, "error.lifecycle.caseNotFound");
        return engineer;
    }

    private String eventActorType(Long actorUserId, SysUser actor) {
        return actorUserId != null && actor != null
                ? ActorType.HUMAN.name() : ActorType.LEGACY_UNRESOLVED.name();
    }

    private Long eventActorUserId(Long actorUserId, SysUser actor) {
        return actorUserId != null && actor != null ? actorUserId : null;
    }

    private String eventConfirmationSource(Long actorUserId, SysUser actor) {
        return actorUserId != null && actor != null
                ? ConfirmationSource.MANUAL_API.name() : ConfirmationSource.LEGACY_UNRESOLVED.name();
    }
}
