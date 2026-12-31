package com.ses.service.impl;

import com.ses.common.util.LikeEscape;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ses.common.exception.BusinessException;
import com.ses.entity.LicenseAssignment;
import com.ses.entity.LicensePlan;
import com.ses.mapper.LicenseAssignmentMapper;
import com.ses.mapper.LicensePlanMapper;
import com.ses.service.LicenseService;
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
public class LicenseServiceImpl extends ServiceImpl<LicensePlanMapper, LicensePlan> implements LicenseService {

    private final LicensePlanMapper licensePlanMapper;
    private final LicenseAssignmentMapper licenseAssignmentMapper;
    private final AssetAssigneeValidator assetAssigneeValidator;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public LicensePlan savePlan(LicensePlan plan, Long actorUserId) {
        if (!StringUtils.hasText(plan.getPlanCode())) {
            throw new BusinessException("プランコードは必須です。");
        }
        if (!StringUtils.hasText(plan.getPlanName())) {
            throw new BusinessException("プラン名は必須です。");
        }
        if (plan.getSeatLimit() == null || plan.getSeatLimit() <= 0) {
            throw new BusinessException("ライセンス席数上限は1以上の数値を指定してください。");
        }
        // 現在割当数はCASで管理する値。負数を保存・DB制約違反の500にしない（#1445）。
        if (plan.getAllocatedCount() != null && plan.getAllocatedCount() < 0) {
            throw BusinessException.of(400, "error.license.validation.allocatedCountNegative");
        }

        if (plan.getId() == null) {
            LicensePlan existing = getOne(new LambdaQueryWrapper<LicensePlan>()
                    .eq(LicensePlan::getPlanCode, plan.getPlanCode().trim()), false);
            if (existing != null) {
                throw new BusinessException("プランコード「" + plan.getPlanCode() + "」は既に使用されています。");
            }
            plan.setPlanCode(plan.getPlanCode().trim());
            if (plan.getAllocatedCount() == null) {
                plan.setAllocatedCount(0);
            }
            plan.setVersion(0);
            save(plan);
        } else {
            LicensePlan current = getById(plan.getId());
            if (current == null) {
                throw new BusinessException("指定されたライセンスプランが見つかりません。");
            }
            // #1696: 開いた時の版が必須。未送信は400、古い版は409。
            if (plan.getVersion() == null || plan.getVersion() < 0) {
                throw BusinessException.of(400, "error.common.versionRequired");
            }
            if (!plan.getVersion().equals(current.getVersion())) {
                throw BusinessException.of(409, "error.common.optimisticLock");
            }
            current.setPlanName(plan.getPlanName());
            current.setSystemId(plan.getSystemId());
            current.setSeatLimit(plan.getSeatLimit());
            current.setCostPerSeat(plan.getCostPerSeat());
            current.setCostCenterId(plan.getCostCenterId());
            current.setExpiryDate(plan.getExpiryDate());
            current.setStatus(plan.getStatus());
            if (!updateById(current)) {
                throw BusinessException.of(409, "error.common.optimisticLock");
            }
            return current;
        }
        return plan;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public LicenseAssignment assignLicense(Long planId,
                                           String assigneeType,
                                           Long assigneeId,
                                           Long accountReferenceId,
                                           LocalDate assignedDate,
                                           Long actorUserId) {
        if (planId == null) {
            throw new BusinessException("プランIDは必須です。");
        }
        // 資産貸与と同じく、存在しない要員・ユーザーへの割当を拒否する（#293 同類横掃）。
        assigneeType = assetAssigneeValidator.validateAndNormalize(assigneeType, assigneeId);
        if (assignedDate == null) {
            assignedDate = LocalDate.now();
        }

        // 1. プランを行ロック取得
        LicensePlan plan = licensePlanMapper.selectByIdForUpdate(planId);
        if (plan == null) {
            throw new BusinessException("指定されたライセンスプランが見つかりません。");
        }
        if (!"ACTIVE".equals(plan.getStatus())) {
            throw new BusinessException("このライセンスプランは現在有効ではありません。");
        }

        // 2. 席数上限判定とCASインクリメント。プラン行はロック済みのため、
        // 席不足と並行更新競合を区別して伝える（#1157追加コメント。汎用の競合文言にしない）。
        int allocated = plan.getAllocatedCount() == null ? 0 : plan.getAllocatedCount();
        int seatLimit = plan.getSeatLimit() == null ? 0 : plan.getSeatLimit();
        if (allocated >= seatLimit) {
            throw BusinessException.of(409, "error.license.seatFull", allocated, seatLimit);
        }
        int updated = licensePlanMapper.incrementAllocatedCountWithCas(planId, plan.getVersion());
        if (updated == 0) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }

        // 3. 割当レコード登録
        LicenseAssignment assignment = LicenseAssignment.builder()
                .planId(planId)
                .assigneeType(assigneeType)
                .assigneeId(assigneeId)
                .accountReferenceId(accountReferenceId)
                .assignedDate(assignedDate)
                .releasedDate(null)
                .status("ACTIVE")
                .build();
        licenseAssignmentMapper.insert(assignment);

        log.info("License assigned successfully: planId={}, assignee={}/{}", planId, assigneeType, assigneeId);
        return assignment;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public LicenseAssignment releaseLicense(Long assignmentId,
                                            LocalDate releasedDate,
                                            Long actorUserId) {
        // 割当行を先にロックし、同じACTIVE割当を二つのtransactionが解放できないようにする。
        LicenseAssignment assignment = licenseAssignmentMapper.selectByIdForUpdate(assignmentId);
        if (assignment == null) {
            throw new BusinessException("指定されたライセンス割当が見つかりません。");
        }
        if ("RELEASED".equals(assignment.getStatus())) {
            return assignment;
        }

        if (releasedDate == null) {
            releasedDate = LocalDate.now();
        }

        LicensePlan plan = licensePlanMapper.selectByIdForUpdate(assignment.getPlanId());
        if (plan == null) {
            throw new BusinessException(409, "ライセンスプランが見つからないため、解放を完了できません。");
        }

        int assignmentRows = licenseAssignmentMapper.releaseWithCas(
                assignment.getId(), releasedDate, assignment.getVersion());
        if (assignmentRows != 1) {
            throw new BusinessException(409, "ライセンス割当の更新が競合しました。再読み込みして解放してください。");
        }
        int planRows = licensePlanMapper.decrementAllocatedCountWithCas(plan.getId(), plan.getVersion());
        if (planRows != 1) {
            throw new BusinessException(409, "ライセンス席数の更新が競合しました。再読み込みして解放してください。");
        }

        assignment.setStatus("RELEASED");
        assignment.setReleasedDate(releasedDate);

        log.info("License released: assignmentId={}, planId={}", assignmentId, assignment.getPlanId());
        return assignment;
    }

    @Override
    public List<LicenseAssignment> getActiveAssignmentsByAssignee(String assigneeType, Long assigneeId) {
        return licenseAssignmentMapper.selectActiveByAssignee(assigneeType, assigneeId);
    }

    @Override
    public List<LicenseAssignment> getAssignmentsByPlanId(Long planId) {
        return licenseAssignmentMapper.selectList(new LambdaQueryWrapper<LicenseAssignment>()
                .eq(LicenseAssignment::getPlanId, planId)
                .orderByDesc(LicenseAssignment::getId));
    }

    @Override
    public IPage<LicensePlan> searchPlans(int page, int size, String keyword, String status) {
        return searchPlansScoped(page, size, keyword, status, null);
    }

    @Override
    public IPage<LicensePlan> searchPlansScoped(int page, int size, String keyword, String status,
                                                List<Long> accessiblePlanIds) {
        Page<LicensePlan> pageable = new Page<>(page, size);
        LambdaQueryWrapper<LicensePlan> wrapper = new LambdaQueryWrapper<>();
        if (StringUtils.hasText(keyword)) {
            wrapper.and(w -> w.like(LicensePlan::getPlanCode, LikeEscape.escape(keyword.trim()))
                    .or().like(LicensePlan::getPlanName, LikeEscape.escape(keyword.trim())));
        }
        if (StringUtils.hasText(status)) {
            wrapper.eq(LicensePlan::getStatus, status);
        }
        if (accessiblePlanIds != null) {
            if (accessiblePlanIds.isEmpty()) {
                wrapper.eq(LicensePlan::getId, -1L);
            } else {
                wrapper.in(LicensePlan::getId, accessiblePlanIds);
            }
        }
        wrapper.orderByDesc(LicensePlan::getId);
        return page(pageable, wrapper);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void softDeleteAssignment(Long assignmentId) {
        LicenseAssignment assignment = licenseAssignmentMapper.selectByIdForUpdate(assignmentId);
        if (assignment == null) {
            return;
        }
        throw new BusinessException("ライセンス割当の終端履歴を含む履歴は状態（" + assignment.getStatus() + "）にかかわらず論理削除できません。台帳上の履歴を保持してください。");
    }
}
