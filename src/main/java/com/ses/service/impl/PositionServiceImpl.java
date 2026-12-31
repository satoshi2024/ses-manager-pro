package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.entity.Project;
import com.ses.entity.ProjectPosition;
import com.ses.entity.ProjectPositionEvent;
import com.ses.mapper.ProjectMapper;
import com.ses.mapper.ProjectPositionEventMapper;
import com.ses.mapper.ProjectPositionMapper;
import com.ses.service.staffing.PositionService;
import com.ses.service.effective.EffectiveIntervalSupport;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.ses.entity.ProjectPosition.STATUS_CANDIDATE;
import static com.ses.entity.ProjectPosition.STATUS_CANCELLED;
import static com.ses.entity.ProjectPosition.STATUS_FILLED;
import static com.ses.entity.ProjectPosition.STATUS_HOLD;
import static com.ses.entity.ProjectPosition.STATUS_RECRUITING;

/**
 * 案件ポジションの状態機械実装。遷移は状態CAS（status+version条件付きUPDATE）で実行する。
 * 状態機械はdesign §5.4の確定済み表を唯一の正とする。
 */
@Service
@RequiredArgsConstructor
public class PositionServiceImpl implements PositionService {

    private static final String DEFAULT_TENANT = "default";

    /** 許可遷移表（design §5.4）。この表を唯一の正とし、呼出側で個別に判定しない。 */
    private static final Map<String, Set<String>> TRANSITIONS = new LinkedHashMap<>();

    static {
        TRANSITIONS.put(STATUS_RECRUITING, Set.of(STATUS_CANDIDATE, STATUS_CANCELLED));
        TRANSITIONS.put(STATUS_CANDIDATE, Set.of(STATUS_FILLED, STATUS_HOLD, STATUS_CANCELLED));
        TRANSITIONS.put(STATUS_FILLED, Set.of(STATUS_RECRUITING));
        TRANSITIONS.put(STATUS_HOLD, Set.of(STATUS_RECRUITING));
        TRANSITIONS.put(STATUS_CANCELLED, Set.of(STATUS_RECRUITING));
    }

    private final ProjectPositionMapper positionMapper;
    private final ProjectMapper projectMapper;
    private final ProjectPositionEventMapper projectPositionEventMapper;
    private final java.time.Clock clock;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ProjectPosition create(ProjectPosition position) {
        requirePositionFieldLengths(position);
        requireProject(position.getProjectId());
        position.setId(null);
        position.setStatus(STATUS_RECRUITING);
        position.setVersion(0);
        positionMapper.insert(position);
        LocalDate effectiveFrom = position.getStartDate() != null ? position.getStartDate() : LocalDate.now(clock);
        appendPositionEvent(position, ProjectPositionEvent.TYPE_CREATE, effectiveFrom, null);
        return position;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ProjectPosition update(ProjectPosition position) {
        if (position.getId() == null) {
            throw BusinessException.of(404, "error.staffing.positionNotFound");
        }
        requirePositionFieldLengths(position);
        // #1696: 編集画面を開いた時の版が必須。未送信は400、古い版は409。
        if (position.getVersion() == null || position.getVersion() < 0) {
            throw BusinessException.of(400, "error.common.versionRequired");
        }
        ProjectPosition existing = require(position.getId());
        if (!position.getVersion().equals(existing.getVersion())) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        restoreAbsentAlwaysFields(position, existing);
        // statusは編集の更新から外す（#1696）。読んだstatusを書き戻すと、並行した状態変更が
        // 元に戻る。状態はchangeStatusだけが変え、ここでは列に触れない。
        // ALWAYS列（endDate・skillsJson・単価帯）は明示nullのクリアを保つため常にSETし、
        // それ以外は未送信（null）なら既存値を残す従来の意味を保つ。
        int rows = positionMapper.update(null, new LambdaUpdateWrapper<ProjectPosition>()
                .set(position.getPositionNo() != null, ProjectPosition::getPositionNo, position.getPositionNo())
                .set(position.getRoleName() != null, ProjectPosition::getRoleName, position.getRoleName())
                .set(position.getRequiredCount() != null, ProjectPosition::getRequiredCount, position.getRequiredCount())
                .set(ProjectPosition::getSkillsJson, position.getSkillsJson())
                .set(ProjectPosition::getUnitPriceMin, position.getUnitPriceMin())
                .set(ProjectPosition::getUnitPriceMax, position.getUnitPriceMax())
                .set(position.getStartDate() != null, ProjectPosition::getStartDate, position.getStartDate())
                .set(ProjectPosition::getEndDate, position.getEndDate())
                .set(position.getLocation() != null, ProjectPosition::getLocation, position.getLocation())
                .set(position.getAllocationPercent() != null, ProjectPosition::getAllocationPercent, position.getAllocationPercent())
                .set(position.getPriority() != null, ProjectPosition::getPriority, position.getPriority())
                .set(ProjectPosition::getVersion, position.getVersion() + 1)
                .set(ProjectPosition::getUpdatedAt, LocalDateTime.now(clock))
                .eq(ProjectPosition::getId, position.getId())
                .eq(ProjectPosition::getVersion, position.getVersion()));
        if (rows == 0) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        ProjectPosition updated = positionMapper.selectById(position.getId());
        LocalDate changeDate = LocalDate.now(clock);
        closeOpenPositionEvent(updated.getId(), changeDate);
        appendPositionEvent(updated, ProjectPositionEvent.TYPE_UPDATE, changeDate, null);
        return updated;
    }

    private void restoreAbsentAlwaysFields(ProjectPosition incoming, ProjectPosition existing) {
        Set<String> present = incoming.getPresentAlwaysFields();
        if (present == null || !present.contains("endDate")) {
            incoming.setEndDate(existing.getEndDate());
        }
        // 必須スキル・単価帯も未出現なら既存値を保持し、明示nullのときだけクリアする（#1165/#1166）
        if (present == null || !present.contains("skillsJson")) {
            incoming.setSkillsJson(existing.getSkillsJson());
        }
        if (present == null || !present.contains("unitPriceMin")) {
            incoming.setUnitPriceMin(existing.getUnitPriceMin());
        }
        if (present == null || !present.contains("unitPriceMax")) {
            incoming.setUnitPriceMax(existing.getUnitPriceMax());
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ProjectPosition changeStatus(Long id, String toStatus) {
        ProjectPosition existing = require(id);
        Set<String> allowed = TRANSITIONS.getOrDefault(existing.getStatus(), Set.of());
        if (!allowed.contains(toStatus)) {
            throw BusinessException.of(400, "error.staffing.invalidTransition",
                    existing.getStatus(), toStatus);
        }
        int version = value(existing.getVersion());
        int rows = positionMapper.update(null, new LambdaUpdateWrapper<ProjectPosition>()
                .set(ProjectPosition::getStatus, toStatus)
                .set(ProjectPosition::getVersion, version + 1)
                .set(ProjectPosition::getUpdatedAt, LocalDateTime.now(clock))
                .eq(ProjectPosition::getId, id)
                .eq(ProjectPosition::getStatus, existing.getStatus())
                .eq(ProjectPosition::getVersion, version));
        if (rows != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        ProjectPosition updated = positionMapper.selectById(id);
        LocalDate effectiveFrom = LocalDate.now(clock);
        closeOpenPositionEvent(id, effectiveFrom);
        appendPositionEvent(updated, ProjectPositionEvent.TYPE_STATUS_CHANGE, effectiveFrom, null);
        return updated;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void delete(Long id) {
        ProjectPosition existing = require(id);
        if (STATUS_FILLED.equals(existing.getStatus())) {
            throw BusinessException.of(400, "error.staffing.positionFilled");
        }
        LocalDate closeDate = LocalDate.now(clock);
        closeOpenPositionEvent(id, closeDate);
        appendPositionEvent(existing, ProjectPositionEvent.TYPE_DELETE, closeDate, closeDate);
        positionMapper.deleteById(id);
    }

    @Override
    public ProjectPosition get(Long id) {
        return require(id);
    }

    @Override
    public List<ProjectPosition> listByProject(Long projectId) {
        return positionMapper.selectList(new LambdaQueryWrapper<ProjectPosition>()
                .eq(ProjectPosition::getProjectId, projectId)
                .orderByAsc(ProjectPosition::getPositionNo));
    }

    private void closeOpenPositionEvent(Long positionId, LocalDate changeDate) {
        ProjectPositionEvent open = projectPositionEventMapper.selectOpenEvent(positionId);
        if (open == null) {
            return;
        }
        LocalDate closeTo = EffectiveIntervalSupport.closeEffectiveTo(open.getEffectiveFrom(), changeDate);
        int rows = projectPositionEventMapper.closeOpenEvent(open.getId(), closeTo);
        if (rows != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
    }

    private void appendPositionEvent(ProjectPosition position, String eventType,
                                     LocalDate effectiveFrom, LocalDate effectiveTo) {
        LocalDateTime occurredAt = LocalDateTime.now(clock);
        ProjectPositionEvent event = new ProjectPositionEvent();
        event.setTenantId(DEFAULT_TENANT);
        event.setPositionId(position.getId());
        event.setProjectId(position.getProjectId());
        event.setEventType(eventType);
        event.setPositionNo(position.getPositionNo());
        event.setRoleName(position.getRoleName());
        event.setRequiredCount(position.getRequiredCount());
        event.setSkillsJson(position.getSkillsJson());
        event.setUnitPriceMin(position.getUnitPriceMin());
        event.setUnitPriceMax(position.getUnitPriceMax());
        event.setStartDate(position.getStartDate());
        event.setEndDate(position.getEndDate());
        event.setLocation(position.getLocation());
        event.setAllocationPercent(position.getAllocationPercent());
        event.setPriority(position.getPriority());
        event.setStatus(position.getStatus());
        event.setSourceVersion(value(position.getVersion()));
        event.setEffectiveFrom(effectiveFrom);
        event.setEffectiveTo(effectiveTo);
        event.setActorUserId(SecurityUtils.currentUserId());
        event.setActorRoleSnapshot(SecurityUtils.currentRole());
        event.setOccurredAt(occurredAt);
        event.setCreatedAt(occurredAt);
        projectPositionEventMapper.insertEvent(event);
    }

    /** 長文のskillsJson/statusはDB・event保存の500にせず項目別400にする（#1445）。 */
    private void requirePositionFieldLengths(ProjectPosition position) {
        if (position.getSkillsJson() != null && position.getSkillsJson().length() > 2000) {
            throw BusinessException.of(400, "error.staffing.validation.skillsJsonTooLong");
        }
        if (position.getStatus() != null && position.getStatus().length() > 20) {
            throw BusinessException.of(400, "error.staffing.validation.statusTooLong");
        }
    }

    private void requireProject(Long projectId) {
        if (projectId == null || projectMapper.selectById(projectId) == null) {
            throw BusinessException.of(400, "error.staffing.projectRequired");
        }
    }

    private ProjectPosition require(Long id) {
        ProjectPosition position = id == null ? null : positionMapper.selectById(id);
        if (position == null) {
            throw BusinessException.of(404, "error.staffing.positionNotFound");
        }
        return position;
    }

    private int value(Integer version) {
        return version == null ? 0 : version;
    }
}
