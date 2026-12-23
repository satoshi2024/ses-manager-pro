package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.constant.StatusConstants;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.workplace.WorkplaceDto;
import com.ses.dto.workplace.WorkplaceLimitationNoticeCreateRequest;
import com.ses.dto.workplace.WorkplaceLimitationNoticeDto;
import com.ses.dto.workplace.WorkplaceSaveRequest;
import com.ses.dto.workplace.WorkplaceUnitDto;
import com.ses.dto.workplace.WorkplaceUnitSaveRequest;
import com.ses.entity.ComplianceResponsibleAssignment;
import com.ses.entity.ContractComplianceProfile;
import com.ses.entity.Workplace;
import com.ses.entity.WorkplaceLimitationNotice;
import com.ses.entity.WorkplaceUnit;
import com.ses.mapper.ComplianceResponsibleAssignmentMapper;
import com.ses.mapper.ContractComplianceProfileMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.WorkplaceLimitationNoticeMapper;
import com.ses.mapper.WorkplaceMapper;
import com.ses.mapper.WorkplaceUnitMapper;
import com.ses.service.WorkplaceService;
import com.ses.service.security.DataScopeService;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 就業事業所・組織単位・抵触日通知の実装（#1020）。
 * 他顧客の事業所・組織単位のIDは、存在を漏らさないよう404で返す。
 */
@Service
@RequiredArgsConstructor
public class WorkplaceServiceImpl implements WorkplaceService {

    private static final Set<String> READ_ROLES = Set.of(
            StatusConstants.ROLE_ADMIN, StatusConstants.ROLE_HR,
            StatusConstants.ROLE_MANAGER, StatusConstants.ROLE_SALES);
    private static final Set<String> WRITE_ROLES = Set.of(
            StatusConstants.ROLE_ADMIN, StatusConstants.ROLE_HR, StatusConstants.ROLE_MANAGER);
    private static final Set<String> STATUSES = Set.of("ACTIVE", "INACTIVE");
    private static final LocalDate DEFAULT_VALID_FROM = LocalDate.of(1970, 1, 1);

    private final WorkplaceMapper workplaceMapper;
    private final WorkplaceUnitMapper workplaceUnitMapper;
    private final WorkplaceLimitationNoticeMapper limitationNoticeMapper;
    private final CustomerMapper customerMapper;
    private final ContractComplianceProfileMapper profileMapper;
    private final ComplianceResponsibleAssignmentMapper assignmentMapper;
    private final DataScopeService dataScopeService;

    @Override
    public List<WorkplaceDto> list(Long customerId) {
        assertCustomer(customerId, false);
        List<Workplace> workplaces = workplaceMapper.selectList(new LambdaQueryWrapper<Workplace>()
                .eq(Workplace::getCustomerId, customerId)
                .orderByAsc(Workplace::getValidFrom, Workplace::getId));
        if (workplaces.isEmpty()) {
            return List.of();
        }
        List<Long> workplaceIds = workplaces.stream().map(Workplace::getId).toList();
        Map<Long, List<WorkplaceUnitDto>> unitsByWorkplace = workplaceUnitMapper.selectList(
                        new LambdaQueryWrapper<WorkplaceUnit>()
                                .in(WorkplaceUnit::getWorkplaceId, workplaceIds)
                                .orderByAsc(WorkplaceUnit::getValidFrom, WorkplaceUnit::getId))
                .stream().map(this::toUnitDto)
                .collect(Collectors.groupingBy(WorkplaceUnitDto::getWorkplaceId));
        Map<Long, List<WorkplaceLimitationNoticeDto>> noticesByWorkplace = limitationNoticeMapper.selectList(
                        new LambdaQueryWrapper<WorkplaceLimitationNotice>()
                                .in(WorkplaceLimitationNotice::getWorkplaceId, workplaceIds)
                                .orderByAsc(WorkplaceLimitationNotice::getNoticeReceivedDate,
                                        WorkplaceLimitationNotice::getId))
                .stream().map(this::toNoticeDto)
                .collect(Collectors.groupingBy(WorkplaceLimitationNoticeDto::getWorkplaceId));
        return workplaces.stream()
                .map(w -> toDto(w,
                        unitsByWorkplace.getOrDefault(w.getId(), List.of()),
                        noticesByWorkplace.getOrDefault(w.getId(), List.of())))
                .toList();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public WorkplaceDto create(Long customerId, WorkplaceSaveRequest request) {
        assertCustomer(customerId, true);
        Workplace workplace = new Workplace();
        workplace.setTenantId("default");
        workplace.setCustomerId(customerId);
        apply(workplace, request, true);
        try {
            workplaceMapper.insert(workplace);
        } catch (DuplicateKeyException e) {
            throw BusinessException.of(409, "error.workplace.duplicate");
        }
        return toDto(workplaceMapper.selectById(workplace.getId()), List.of(), List.of());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public WorkplaceDto update(Long customerId, Long workplaceId, WorkplaceSaveRequest request) {
        assertCustomer(customerId, true);
        Workplace workplace = findWorkplace(customerId, workplaceId);
        assertVersion(request.getVersion(), workplace.getVersion());
        // 旧・組織単位名は画面で編集しないため、送られていないときは今の値を残す。
        String organizationUnit = request.getOrganizationUnit() != null
                ? trimToNull(request.getOrganizationUnit()) : workplace.getOrganizationUnit();
        apply(workplace, request, false);
        workplace.setOrganizationUnit(organizationUnit);
        workplace.setVersion(request.getVersion());
        try {
            if (workplaceMapper.updateById(workplace) == 0) {
                throw BusinessException.of(409, "error.common.optimisticLock");
            }
        } catch (DuplicateKeyException e) {
            throw BusinessException.of(409, "error.workplace.duplicate");
        }
        Workplace updated = workplaceMapper.selectById(workplaceId);
        return toDto(updated, unitsOf(workplaceId), noticesOf(workplaceId));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void delete(Long customerId, Long workplaceId, Integer version) {
        assertCustomer(customerId, true);
        Workplace workplace = findWorkplace(customerId, workplaceId);
        if (version != null && !version.equals(workplace.getVersion())) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        long profileCount = profileMapper.selectCount(new LambdaQueryWrapper<ContractComplianceProfile>()
                .eq(ContractComplianceProfile::getWorkplaceId, workplaceId));
        if (profileCount > 0) {
            throw BusinessException.of(409, "error.workplace.inUseByProfile");
        }
        long assignmentCount = assignmentMapper.selectCount(
                new LambdaQueryWrapper<ComplianceResponsibleAssignment>()
                        .eq(ComplianceResponsibleAssignment::getWorkplaceId, workplaceId)
                        .eq(ComplianceResponsibleAssignment::getActiveSlot, 1));
        if (assignmentCount > 0) {
            throw BusinessException.of(409, "error.workplace.inUseByAssignment");
        }
        // 通知は追記専用の記録。事業所を消すと画面から見えなくなるため、通知がある事業所は消さない。
        long noticeCount = limitationNoticeMapper.selectCount(
                new LambdaQueryWrapper<WorkplaceLimitationNotice>()
                        .eq(WorkplaceLimitationNotice::getWorkplaceId, workplaceId));
        if (noticeCount > 0) {
            throw BusinessException.of(409, "error.workplace.hasLimitationNotice");
        }
        workplaceMapper.deleteById(workplaceId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public WorkplaceUnitDto createUnit(Long customerId, Long workplaceId, WorkplaceUnitSaveRequest request) {
        assertCustomer(customerId, true);
        findWorkplace(customerId, workplaceId);
        WorkplaceUnit unit = new WorkplaceUnit();
        unit.setTenantId("default");
        unit.setWorkplaceId(workplaceId);
        apply(unit, request, true);
        try {
            workplaceUnitMapper.insert(unit);
        } catch (DuplicateKeyException e) {
            throw BusinessException.of(409, "error.workplace.unitDuplicate");
        }
        return toUnitDto(workplaceUnitMapper.selectById(unit.getId()));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public WorkplaceUnitDto updateUnit(Long customerId, Long workplaceId, Long unitId,
                                       WorkplaceUnitSaveRequest request) {
        assertCustomer(customerId, true);
        findWorkplace(customerId, workplaceId);
        WorkplaceUnit unit = findUnit(workplaceId, unitId);
        assertVersion(request.getVersion(), unit.getVersion());
        apply(unit, request, false);
        unit.setVersion(request.getVersion());
        try {
            if (workplaceUnitMapper.updateById(unit) == 0) {
                throw BusinessException.of(409, "error.common.optimisticLock");
            }
        } catch (DuplicateKeyException e) {
            throw BusinessException.of(409, "error.workplace.unitDuplicate");
        }
        return toUnitDto(workplaceUnitMapper.selectById(unitId));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteUnit(Long customerId, Long workplaceId, Long unitId, Integer version) {
        assertCustomer(customerId, true);
        findWorkplace(customerId, workplaceId);
        WorkplaceUnit unit = findUnit(workplaceId, unitId);
        if (version != null && !version.equals(unit.getVersion())) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        long profileCount = profileMapper.selectCount(new LambdaQueryWrapper<ContractComplianceProfile>()
                .eq(ContractComplianceProfile::getWorkplaceUnitId, unitId));
        if (profileCount > 0) {
            throw BusinessException.of(409, "error.workplace.unitInUseByProfile");
        }
        workplaceUnitMapper.deleteById(unitId);
    }

    @Override
    public List<WorkplaceLimitationNoticeDto> listLimitationNotices(Long customerId, Long workplaceId) {
        assertCustomer(customerId, false);
        findWorkplace(customerId, workplaceId);
        return noticesOf(workplaceId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public WorkplaceLimitationNoticeDto createLimitationNotice(
            Long customerId, Long workplaceId, WorkplaceLimitationNoticeCreateRequest request) {
        assertCustomer(customerId, true);
        findWorkplace(customerId, workplaceId);
        if (request.getNoticeReceivedDate() == null) {
            throw BusinessException.of(400, "error.workplace.validation.noticeReceivedDateRequired");
        }
        if (request.getNoticeReceivedDate().isAfter(LocalDate.now())) {
            // まだ受けていない通知は記録できない（#1076）。通知は追記専用で後から直せないため、
            // 年の打ち間違い等を保存の時点で断る。当日は可。
            throw BusinessException.of(400, "error.workplace.validation.noticeReceivedDateFuture");
        }
        if (request.getLimitationDate() == null) {
            throw BusinessException.of(400, "error.workplace.validation.limitationDateRequired");
        }
        if (request.getPeriodStartDate() != null
                && request.getPeriodStartDate().isAfter(request.getLimitationDate())) {
            throw BusinessException.of(400, "error.workplace.validation.noticeDateOrder");
        }
        Integer extensionFlag = request.getExtensionFlag() == null ? 0 : request.getExtensionFlag();
        if (extensionFlag != 0 && extensionFlag != 1) {
            throw BusinessException.of(400, "error.workplace.validation.extensionFlagInvalid");
        }
        checkLength(request.getNoticeMethod(), 50, "error.workplace.validation.noticeMethodTooLong");
        checkLength(request.getNote(), 2000, "error.workplace.validation.noteTooLong");
        WorkplaceLimitationNotice notice = new WorkplaceLimitationNotice();
        notice.setTenantId("default");
        notice.setWorkplaceId(workplaceId);
        notice.setNoticeReceivedDate(request.getNoticeReceivedDate());
        notice.setPeriodStartDate(request.getPeriodStartDate());
        notice.setLimitationDate(request.getLimitationDate());
        notice.setExtensionFlag(extensionFlag);
        notice.setNoticeMethod(trimToNull(request.getNoticeMethod()));
        notice.setNote(trimToNull(request.getNote()));
        limitationNoticeMapper.insert(notice);
        return toNoticeDto(limitationNoticeMapper.selectById(notice.getId()));
    }

    // ---- 権限と存在確認 ----

    private void assertCustomer(Long customerId, boolean write) {
        String role = SecurityUtils.currentRole();
        if (role == null || !(write ? WRITE_ROLES : READ_ROLES).contains(role)) {
            throw BusinessException.of(403, "error.forbidden");
        }
        if (customerId == null || customerMapper.selectById(customerId) == null) {
            throw BusinessException.of(404, "error.workplace.customerNotFound");
        }
        dataScopeService.assertAllowedCustomer(customerId);
    }

    private Workplace findWorkplace(Long customerId, Long workplaceId) {
        Workplace workplace = workplaceId == null ? null : workplaceMapper.selectOne(
                new LambdaQueryWrapper<Workplace>()
                        .eq(Workplace::getId, workplaceId)
                        .eq(Workplace::getCustomerId, customerId));
        if (workplace == null) {
            throw BusinessException.of(404, "error.workplace.notFound");
        }
        return workplace;
    }

    private WorkplaceUnit findUnit(Long workplaceId, Long unitId) {
        WorkplaceUnit unit = unitId == null ? null : workplaceUnitMapper.selectOne(
                new LambdaQueryWrapper<WorkplaceUnit>()
                        .eq(WorkplaceUnit::getId, unitId)
                        .eq(WorkplaceUnit::getWorkplaceId, workplaceId));
        if (unit == null) {
            throw BusinessException.of(404, "error.workplace.unitNotFound");
        }
        return unit;
    }

    private void assertVersion(Integer requested, Integer current) {
        if (requested == null) {
            throw BusinessException.of(400, "error.workplace.validation.versionRequired");
        }
        if (!requested.equals(current)) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
    }

    // ---- 入力の反映と検証 ----

    private void apply(Workplace workplace, WorkplaceSaveRequest request, boolean create) {
        String name = trimToNull(request.getName());
        if (name == null) {
            throw BusinessException.of(400, "error.workplace.validation.nameRequired");
        }
        checkLength(name, 200, "error.workplace.validation.nameTooLong");
        checkLength(request.getAddress(), 500, "error.workplace.validation.addressTooLong");
        checkLength(request.getOrganizationUnit(), 200,
                "error.workplace.validation.organizationUnitTooLong");
        checkLength(request.getPhone(), 50, "error.workplace.validation.phoneTooLong");
        LocalDate validFrom = request.getValidFrom() != null ? request.getValidFrom()
                : create ? DEFAULT_VALID_FROM : workplace.getValidFrom();
        checkPeriod(validFrom, request.getValidTo());
        workplace.setName(name);
        workplace.setAddress(trimToNull(request.getAddress()));
        workplace.setOrganizationUnit(trimToNull(request.getOrganizationUnit()));
        workplace.setPhone(trimToNull(request.getPhone()));
        workplace.setValidFrom(validFrom);
        workplace.setValidTo(request.getValidTo());
        workplace.setStatus(normalizeStatus(request.getStatus(), create ? "ACTIVE" : workplace.getStatus()));
        if (create) {
            workplace.setVersion(0);
        }
    }

    private void apply(WorkplaceUnit unit, WorkplaceUnitSaveRequest request, boolean create) {
        String name = trimToNull(request.getName());
        if (name == null) {
            throw BusinessException.of(400, "error.workplace.validation.unitNameRequired");
        }
        checkLength(name, 200, "error.workplace.validation.unitNameTooLong");
        checkLength(request.getHeadTitle(), 100, "error.workplace.validation.headTitleTooLong");
        checkLength(request.getPhone(), 50, "error.workplace.validation.phoneTooLong");
        LocalDate validFrom = request.getValidFrom() != null ? request.getValidFrom()
                : create ? DEFAULT_VALID_FROM : unit.getValidFrom();
        checkPeriod(validFrom, request.getValidTo());
        unit.setName(name);
        unit.setHeadTitle(trimToNull(request.getHeadTitle()));
        unit.setPhone(trimToNull(request.getPhone()));
        unit.setValidFrom(validFrom);
        unit.setValidTo(request.getValidTo());
        unit.setStatus(normalizeStatus(request.getStatus(), create ? "ACTIVE" : unit.getStatus()));
        if (create) {
            unit.setVersion(0);
        }
    }

    private String normalizeStatus(String status, String fallback) {
        String value = trimToNull(status);
        if (value == null) {
            return fallback;
        }
        if (!STATUSES.contains(value)) {
            throw BusinessException.of(400, "error.workplace.validation.statusInvalid");
        }
        return value;
    }

    private void checkPeriod(LocalDate validFrom, LocalDate validTo) {
        if (validFrom != null && validTo != null && validFrom.isAfter(validTo)) {
            throw BusinessException.of(400, "error.workplace.validation.dateOrder");
        }
    }

    private void checkLength(String value, int max, String messageKey) {
        if (value != null && value.trim().length() > max) {
            throw BusinessException.of(400, messageKey);
        }
    }

    private String trimToNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }

    // ---- DTO変換 ----

    private List<WorkplaceUnitDto> unitsOf(Long workplaceId) {
        return workplaceUnitMapper.selectList(new LambdaQueryWrapper<WorkplaceUnit>()
                        .eq(WorkplaceUnit::getWorkplaceId, workplaceId)
                        .orderByAsc(WorkplaceUnit::getValidFrom, WorkplaceUnit::getId))
                .stream().map(this::toUnitDto).toList();
    }

    private List<WorkplaceLimitationNoticeDto> noticesOf(Long workplaceId) {
        return limitationNoticeMapper.selectList(new LambdaQueryWrapper<WorkplaceLimitationNotice>()
                        .eq(WorkplaceLimitationNotice::getWorkplaceId, workplaceId)
                        .orderByAsc(WorkplaceLimitationNotice::getNoticeReceivedDate,
                                WorkplaceLimitationNotice::getId))
                .stream().map(this::toNoticeDto).toList();
    }

    private WorkplaceDto toDto(Workplace workplace, List<WorkplaceUnitDto> units,
                               List<WorkplaceLimitationNoticeDto> notices) {
        WorkplaceDto dto = new WorkplaceDto();
        dto.setId(workplace.getId());
        dto.setCustomerId(workplace.getCustomerId());
        dto.setName(workplace.getName());
        dto.setAddress(workplace.getAddress());
        dto.setOrganizationUnit(workplace.getOrganizationUnit());
        dto.setPhone(workplace.getPhone());
        dto.setValidFrom(workplace.getValidFrom());
        dto.setValidTo(workplace.getValidTo());
        dto.setStatus(workplace.getStatus());
        dto.setVersion(workplace.getVersion());
        dto.setUnits(units);
        dto.setLimitationNotices(notices);
        return dto;
    }

    private WorkplaceUnitDto toUnitDto(WorkplaceUnit unit) {
        WorkplaceUnitDto dto = new WorkplaceUnitDto();
        dto.setId(unit.getId());
        dto.setWorkplaceId(unit.getWorkplaceId());
        dto.setName(unit.getName());
        dto.setHeadTitle(unit.getHeadTitle());
        dto.setPhone(unit.getPhone());
        dto.setValidFrom(unit.getValidFrom());
        dto.setValidTo(unit.getValidTo());
        dto.setStatus(unit.getStatus());
        dto.setVersion(unit.getVersion());
        return dto;
    }

    private WorkplaceLimitationNoticeDto toNoticeDto(WorkplaceLimitationNotice notice) {
        WorkplaceLimitationNoticeDto dto = new WorkplaceLimitationNoticeDto();
        dto.setId(notice.getId());
        dto.setWorkplaceId(notice.getWorkplaceId());
        dto.setNoticeReceivedDate(notice.getNoticeReceivedDate());
        dto.setPeriodStartDate(notice.getPeriodStartDate());
        dto.setLimitationDate(notice.getLimitationDate());
        dto.setExtensionFlag(notice.getExtensionFlag());
        dto.setNoticeMethod(notice.getNoticeMethod());
        dto.setNote(notice.getNote());
        return dto;
    }
}
