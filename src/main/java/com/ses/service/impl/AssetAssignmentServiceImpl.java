package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.exception.BusinessException;
import com.ses.entity.Asset;
import com.ses.entity.AssetAssignment;
import com.ses.entity.ApprovalRequest;
import com.ses.mapper.AssetAssignmentMapper;
import com.ses.mapper.AssetMapper;
import com.ses.mapper.ApprovalRequestMapper;
import com.ses.mapper.LifecycleCaseMapper;
import com.ses.mapper.LifecycleTaskMapper;
import com.ses.service.AssetAssignmentService;
import com.ses.service.AssetEventService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class AssetAssignmentServiceImpl implements AssetAssignmentService {

    private final AssetAssignmentMapper assetAssignmentMapper;
    private final AssetMapper assetMapper;
    private final AssetEventService assetEventService;
    /** 受渡・返却証跡のlink（文書行のX lockと証跡利用可否epoch。NF01 F3）。 */
    private final com.ses.service.document.DocumentLinkCommandService documentLinkCommandService;
    private final ApprovalRequestMapper approvalRequestMapper;
    private final LifecycleTaskMapper lifecycleTaskMapper;
    private final LifecycleCaseMapper lifecycleCaseMapper;
    private final AssetAssigneeValidator assetAssigneeValidator;
    private final AssetAssigneeNameResolver assigneeNameResolver;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AssetAssignment createAssignment(Long assetId,
                                            String assigneeType,
                                            Long assigneeId,
                                            LocalDate startDate,
                                            LocalDate expectedReturnDate,
                                            Long handoverEvidenceDocId,
                                            String note,
                                            Long actorUserId) {
        if (assetId == null) {
            throw BusinessException.of(400, "error.asset.assignment.assetIdRequired");
        }
        // 存在しない要員・ユーザー（他tenant含む）への貸与を拒否する（#293）。
        assigneeType = assetAssigneeValidator.validateAndNormalize(assigneeType, assigneeId);
        if (startDate == null) {
            startDate = LocalDate.now();
        }
        if (expectedReturnDate != null && expectedReturnDate.isBefore(startDate)) {
            throw BusinessException.of(400, "error.asset.assignment.expectedReturnDateBeforeStart");
        }

        // 1. 行ロックにより対象資産を取得
        Asset asset = assetMapper.selectByIdForUpdate(assetId);
        if (asset == null) {
            throw BusinessException.of(404, "error.asset.notFound");
        }
        if (!"IN_STOCK".equals(asset.getStatus())) {
            throw BusinessException.of(400, "error.asset.assignment.notLendable");
        }

        // 2. 期間重複判定
        int overlappingCount = assetAssignmentMapper.countOverlappingAssignments(
                assetId, startDate, expectedReturnDate, null);
        if (overlappingCount > 0) {
            throw BusinessException.of(409, "error.asset.assignment.overlapping");
        }

        // 3. 貸与レコード作成
        AssetAssignment assignment = AssetAssignment.builder()
                .assetId(assetId)
                .assigneeType(assigneeType)
                .assigneeId(assigneeId)
                .startDate(startDate)
                .expectedReturnDate(expectedReturnDate)
                .actualReturnDate(null)
                .handoverEvidenceDocId(handoverEvidenceDocId)
                .status("ACTIVE")
                .note(note)
                .createdBy(actorUserId)
                .build();
        assetAssignmentMapper.insert(assignment);

        // DocumentLink 連携（受渡証跡）。資産X・貸与insertの後に文書行X → linkの順（lock順 13 → 15 → 17）。
        // linkのtenantは文書自身のtenant（F-3）。存在しない文書IDは404で貸与ごと取り消す。
        if (handoverEvidenceDocId != null) {
            documentLinkCommandService.linkExistingDocument(handoverEvidenceDocId, "ASSET_ASSIGNMENT", assignment.getId());
        }

        // 4. 資産ステータスを ASSIGNED に更新
        int updated = assetMapper.updateStatusWithCas(assetId, "IN_STOCK", "ASSIGNED", asset.getVersion());
        if (updated == 0) {
            throw BusinessException.of(409, "error.asset.assignment.statusUpdateConflict");
        }

        // 5. イベント記録
        assetEventService.recordEvent(
                assetId,
                "ASSIGNED",
                actorUserId,
                assigneeType,
                assigneeId,
                "IN_STOCK",
                "ASSIGNED",
                handoverEvidenceDocId,
                "資産を貸与しました（貸与先: " + assigneeDisplayName(assigneeType, assigneeId) + ", 開始日: " + startDate + "）",
                note
        );

        log.info("Asset assigned successfully: assignmentId={}, assetId={}, assignee={}/{}",
                assignment.getId(), assetId, assigneeType, assigneeId);
        return assignment;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AssetAssignment returnAssignment(Long assignmentId,
                                            LocalDate actualReturnDate,
                                            Long returnEvidenceDocId,
                                            String note,
                                            Long actorUserId) {
        if (actualReturnDate == null) {
            actualReturnDate = LocalDate.now();
        }

        // 1. 常に資産→貸与の順でロックする。返却と例外免除の順序を揃え、deadlockを防止する。
        AssetAssignment hint = assetAssignmentMapper.selectById(assignmentId);
        if (hint == null) {
            throw BusinessException.of(404, "error.asset.assignment.notFound");
        }
        Asset asset = assetMapper.selectByIdForUpdate(hint.getAssetId());
        if (asset == null) {
            throw BusinessException.of(404, "error.asset.notFound");
        }

        AssetAssignment assignment = assetAssignmentMapper.selectByIdForUpdate(assignmentId);
        if (assignment == null) {
            throw BusinessException.of(404, "error.asset.assignment.notFound");
        }
        if (!asset.getId().equals(assignment.getAssetId())) {
            throw BusinessException.of(409, "error.asset.assignment.assetChangedRetryReturn");
        }
        if (assignment.getActualReturnDate() != null || !List.of("ACTIVE", "OVERDUE").contains(assignment.getStatus())) {
            throw BusinessException.of(400, "error.asset.assignment.alreadyClosed");
        }
        LocalDate today = LocalDate.now();
        if (assignment.getStartDate() == null
                || actualReturnDate.isBefore(assignment.getStartDate())
                || actualReturnDate.isAfter(today)) {
            throw BusinessException.of(400, "error.asset.assignment.actualReturnDateInvalid");
        }
        if (StringUtils.hasText(note)) {
            note = StringUtils.hasText(assignment.getNote()) ? assignment.getNote() + " / " + note : note;
        } else {
            note = assignment.getNote();
        }

        // 2. 資産状態と貸与終端状態をともにCAS更新してから履歴を追記する。
        // 紛失（LOST）後に発見・返却された場合も保管中へ戻す（#789）。廃棄済み等で
        // 未返却貸与だけが残る旧データは、資産状態を変えず貸与だけを閉じて救済する。
        String assetFromStatus = asset.getStatus();
        String assetToStatus = assetFromStatus;
        if ("ASSIGNED".equals(assetFromStatus) || "LOST".equals(assetFromStatus)) {
            int assetRows = assetMapper.updateStatusWithCas(
                    asset.getId(), assetFromStatus, "IN_STOCK", asset.getVersion());
            if (assetRows != 1) {
                throw BusinessException.of(409, "error.asset.assignment.returnConflict");
            }
            assetToStatus = "IN_STOCK";
        }
        int assignmentRows = assetAssignmentMapper.markReturnedWithCas(
                assignment.getId(), actualReturnDate, returnEvidenceDocId, note, assignment.getVersion());
        if (assignmentRows != 1) {
            throw BusinessException.of(409, "error.asset.assignment.returnConflict");
        }
        assignment.setActualReturnDate(actualReturnDate);
        assignment.setReturnEvidenceDocId(returnEvidenceDocId);
        assignment.setStatus("RETURNED");
        assignment.setNote(note);

        // DocumentLink 連携（返却証跡）。資産X → 貸与X の後に文書行X → linkの順（lock順 13 → 15 → 17）。
        // linkのtenantは文書自身のtenant（F-3）。存在しない文書IDは404で返却ごと取り消す。
        if (returnEvidenceDocId != null) {
            documentLinkCommandService.linkExistingDocument(returnEvidenceDocId, "ASSET_ASSIGNMENT", assignment.getId());
        }

        // 3. イベント記録（状態更新が両方成功した後だけ記録する）
        assetEventService.recordEvent(
                asset.getId(),
                "RETURNED",
                actorUserId,
                assignment.getAssigneeType(),
                assignment.getAssigneeId(),
                assetFromStatus,
                assetToStatus,
                returnEvidenceDocId,
                "資産が返却されました（返却日: " + actualReturnDate + "）",
                note
        );

        log.info("Asset returned successfully: assignmentId={}, assetId={}, actualReturnDate={}",
                assignmentId, asset.getId(), actualReturnDate);
        return assignment;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AssetAssignment waiveAssignment(Long assignmentId,
                                            String reason,
                                            Long approvalRequestId,
                                            Long actorUserId) {
        // §3 rank 2の承認申請を資産・貸与より前にロックする。
        if (approvalRequestId == null) throw BusinessException.of(400, "error.asset.assignment.waiverApprovalRequired");
        ApprovalRequest lockedApproval = approvalRequestMapper.selectByIdForUpdate(approvalRequestId);
        AssetAssignment hint = assetAssignmentMapper.selectById(assignmentId);
        if (hint == null) {
            throw BusinessException.of(404, "error.asset.assignment.notFound");
        }
        Asset asset = assetMapper.selectByIdForUpdate(hint.getAssetId());
        if (asset == null) {
            throw BusinessException.of(404, "error.asset.notFound");
        }
        AssetAssignment assignment = assetAssignmentMapper.selectByIdForUpdate(assignmentId);
        if (assignment == null || !asset.getId().equals(assignment.getAssetId())) {
            throw BusinessException.of(409, "error.asset.assignment.assetChangedRetryWaive");
        }
        if (assignment.getActualReturnDate() != null || !List.of("ACTIVE", "OVERDUE").contains(assignment.getStatus())) {
            throw BusinessException.of(400, "error.asset.assignment.alreadyClosed");
        }
        assertWaiverApproval(assignment, lockedApproval);
        // 紛失（LOST）・廃棄済み（DISPOSED）の資産でも、承認済み例外申請があれば
        // 貸与を免除して閉じられる（#789）。その場合資産状態は変えない
        // （紛失資産が保管中に戻ったことにはならない）。
        LocalDate waivedDate = LocalDate.now();
        String updatedNote = assignment.getNote();
        if (StringUtils.hasText(reason)) {
            updatedNote = StringUtils.hasText(updatedNote) ? updatedNote + " [例外免除: " + reason + "]" : "[例外免除: " + reason + "]";
        }
        String assetFromStatus = asset.getStatus();
        String assetToStatus = assetFromStatus;
        if ("ASSIGNED".equals(assetFromStatus)) {
            int assetRows = assetMapper.updateStatusWithCas(asset.getId(), "ASSIGNED", "IN_STOCK", asset.getVersion());
            if (assetRows != 1) {
                throw BusinessException.of(409, "error.asset.assignment.waiveConflict");
            }
            assetToStatus = "IN_STOCK";
        }
        int assignmentRows = assetAssignmentMapper.markWaivedWithCas(
                assignment.getId(), waivedDate, updatedNote, assignment.getVersion());
        if (assignmentRows != 1) {
            throw BusinessException.of(409, "error.asset.assignment.waiveConflict");
        }
        assignment.setStatus("WAIVED");
        assignment.setActualReturnDate(waivedDate);
        assignment.setNote(updatedNote);

        assetEventService.recordEvent(
                assignment.getAssetId(),
                "WAIVED",
                actorUserId,
                assignment.getAssigneeType(),
                assignment.getAssigneeId(),
                assetFromStatus,
                assetToStatus,
                null,
                "貸与返却が例外免除されました (承認申請ID: " + approvalRequestId + ", 理由: " + reason + ")",
                reason
        );

        return assignment;
    }

    private void assertWaiverApproval(AssetAssignment assignment, ApprovalRequest approval) {
        if (approval == null || !"LIFECYCLE_EXCEPTION".equals(approval.getRequestType())
                || approval.getStatus() == null || !"APPROVED".equalsIgnoreCase(approval.getStatus())) {
            throw BusinessException.of(400, "error.asset.assignment.waiverApprovalInvalid");
        }
        boolean targetMatches = "ASSET_ASSIGNMENT".equals(approval.getTargetType())
                && assignment.getId().equals(approval.getTargetId());
        if (!targetMatches && "ENGINEER".equals(assignment.getAssigneeType())) {
            targetMatches = "ENGINEER".equals(approval.getTargetType())
                    && assignment.getAssigneeId().equals(approval.getTargetId());
        }
        if (!targetMatches && "LIFECYCLE_TASK".equals(approval.getTargetType()) && approval.getTargetId() != null) {
            var task = lifecycleTaskMapper.selectById(approval.getTargetId());
            var lcCase = task == null ? null : lifecycleCaseMapper.selectById(task.getCaseId());
            targetMatches = task != null && "RESIGN_ASSET_RETURN".equals(task.getTaskCode())
                    && lcCase != null && assignment.getAssigneeId().equals(lcCase.getEngineerId());
        }
        if (!targetMatches) {
            throw BusinessException.of(400, "error.asset.assignment.waiverTargetMismatch");
        }
    }

    @Override
    public List<AssetAssignment> getActiveAssignmentsByAssignee(String assigneeType, Long assigneeId) {
        return assetAssignmentMapper.selectActiveByAssignee(assigneeType, assigneeId);
    }

    @Override
    public List<AssetAssignment> getAssignmentHistoryByAssetId(Long assetId) {
        List<AssetAssignment> history = assetAssignmentMapper.selectList(new LambdaQueryWrapper<AssetAssignment>()
                .eq(AssetAssignment::getAssetId, assetId)
                .orderByDesc(AssetAssignment::getStartDate)
                .orderByDesc(AssetAssignment::getId));
        populateAssigneeNames(history);
        return history;
    }

    /** 貸与先の表示名を詰める（#297。他tenantの氏名は出さない）。 */
    private void populateAssigneeNames(List<AssetAssignment> assignments) {
        java.util.Set<AssetAssigneeNameResolver.AssigneeKey> keys = new java.util.HashSet<>();
        for (AssetAssignment assignment : assignments) {
            keys.add(new AssetAssigneeNameResolver.AssigneeKey(
                    assignment.getAssigneeType(), assignment.getAssigneeId()));
        }
        java.util.Map<AssetAssigneeNameResolver.AssigneeKey, String> names =
                assigneeNameResolver.resolveAll(keys);
        for (AssetAssignment assignment : assignments) {
            assignment.setAssigneeName(names.get(new AssetAssigneeNameResolver.AssigneeKey(
                    assignment.getAssigneeType(), assignment.getAssigneeId())));
        }
    }

    private String assigneeDisplayName(String assigneeType, Long assigneeId) {
        String name = assigneeNameResolver.resolve(assigneeType, assigneeId);
        return name != null ? name : AssetAssigneeNameResolver.typeLabel(assigneeType);
    }

    @Override
    public IPage<AssetAssignment> searchAssignments(int page, int size, String assigneeType, Long assigneeId, String status) {
        Page<AssetAssignment> pageable = new Page<>(page, size);
        LambdaQueryWrapper<AssetAssignment> wrapper = new LambdaQueryWrapper<>();
        if (StringUtils.hasText(assigneeType)) {
            wrapper.eq(AssetAssignment::getAssigneeType, assigneeType);
        }
        if (assigneeId != null) {
            wrapper.eq(AssetAssignment::getAssigneeId, assigneeId);
        }
        if (StringUtils.hasText(status)) {
            wrapper.eq(AssetAssignment::getStatus, status);
        }
        wrapper.orderByDesc(AssetAssignment::getId);
        IPage<AssetAssignment> result = assetAssignmentMapper.selectPage(pageable, wrapper);
        populateAssigneeNames(result.getRecords());
        return result;
    }

    /** 貸与履歴は返却・移管の監査証跡であり、終端状態を含め論理削除しない。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void softDeleteAssignment(Long id) {
        if (id == null || assetAssignmentMapper.selectById(id) == null) {
            return;
        }
        throw BusinessException.of(400, "error.asset.assignment.historyNotDeletable");
    }
}
