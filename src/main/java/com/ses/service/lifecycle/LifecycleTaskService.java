package com.ses.service.lifecycle;

import com.baomidou.mybatisplus.spring.service.IService;
import com.ses.dto.lifecycle.CompleteLifecycleTaskCommand;
import com.ses.dto.lifecycle.LifecycleEvidenceDocumentDto;
import com.ses.dto.lifecycle.LifecycleEvidenceVersionDto;
import com.ses.dto.lifecycle.LifecycleTaskDto;
import com.ses.entity.LifecycleTask;
import com.ses.entity.SysUser;

import java.util.List;

/**
 * ライフサイクルタスクサービス
 */
public interface LifecycleTaskService extends IService<LifecycleTask> {

    void startTask(Long taskId, Long userId);

    void completeTask(Long taskId, Long userId, CompleteLifecycleTaskCommand cmd);

    void waiveTask(Long taskId, Long userId, Long approvalRequestId, String reason);

    /**
     * 例外免除の承認申請（LIFECYCLE_EXCEPTION）を作成してよいか検証する（#350）。
     * 申請作成自体は承認engine側（adapter経由）で行うため、ここではtenant・権限・scope・状態だけを確認する。
     */
    void assertCanRequestWaiveException(Long taskId, Long userId);

    /**
     * タスク免除に使える承認済み例外申請の選択肢（#1746。申請番号で選ばせ、数値IDを手入力させない）。
     * 免除操作と同じtenant・権限・scopeで判定し、このタスク宛てで承認済みの申請だけを返す。
     */
    List<com.ses.dto.common.OptionDto> listWaiveApprovals(Long taskId, Long userId);

    void reassignTask(Long taskId, Long newAssigneeUserId, Long actorUserId, String reason);

    List<LifecycleTaskDto> getTasksByCaseId(Long caseId, SysUser currentUser);

    LifecycleTaskDto getTaskDetail(Long taskId, SysUser currentUser);

    List<LifecycleTaskDto> getMyPendingTasks(SysUser currentUser);

    /**
     * タスク証跡として選択できる文書版（scan結果CLEAN）の一覧。完了操作と同じtenant・権限・scopeで判定する。
     * 完了時は版IDの指定が必須で、版を固定しない（versionless）証跡は400で拒否される。
     */
    List<LifecycleEvidenceVersionDto> listEvidenceVersions(Long taskId, Long documentId, SysUser currentUser);

    /**
     * 本人（案件の要員）に紐付いた登録済み書類のうち、証跡として選択できるものの一覧（#502）。
     * 数値の文書IDを手入力させず、タイトルで選ばせるための候補。CLEAN版が無い書類と
     * 文書ACLを通らない書類は含めない。
     */
    List<LifecycleEvidenceDocumentDto> listEvidenceDocuments(Long taskId, Long engineerId, SysUser currentUser);

    /**
     * 管理画面（/lifecycle/{id}）のタスク完了で選べる証跡書類の一覧（#562）。候補は案件の要員に紐付いた書類で、
     * 権限・CLEAN版・文書ACLの判定は {@link #listEvidenceDocuments} と同じ。
     */
    List<LifecycleEvidenceDocumentDto> listCaseEvidenceDocuments(Long taskId, SysUser currentUser);

    /**
     * 完了済みタスクの訂正記録。
     * タスク自体のステータスは変更せず、{@code t_lifecycle_event} に
     * {@code TASK_CORRECTION} イベントを追記する（イミュータブル監査台帳への追記のみ）。
     */
    void correctCompletedTask(Long taskId, Long actorUserId, String correctionNote);
}
