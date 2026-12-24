package com.ses.controller.api;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.common.result.ApiResult;
import com.ses.common.util.EntityProtectUtil;
import com.ses.dto.organization.CostCenterSaveRequest;
import com.ses.dto.organization.OrganizationSaveRequest;
import com.ses.dto.organization.OrganizationMergeRequest;
import com.ses.dto.organization.UserOrganizationSaveRequest;
import com.ses.entity.CostCenter;
import com.ses.entity.OrganizationUnit;
import com.ses.entity.UserOrganization;
import com.ses.mapper.UserOrganizationMapper;
import com.ses.service.CostCenterService;
import com.ses.service.OrganizationService;
import com.ses.service.security.OrganizationLegalEntityGuard;
import com.ses.service.security.OrganizationScopeService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

/** 組織・所属・原価部門API。全一覧・詳細・更新は組織scopeをDBクエリ境界で適用する。 */
@RestController
@RequestMapping("/api/organizations")
@RequiredArgsConstructor
public class OrganizationApiController {

    private final OrganizationService organizationService;
    private final OrganizationScopeService organizationScopeService;
    private final CostCenterService costCenterService;
    private final UserOrganizationMapper userOrganizationMapper;
    private final OrganizationLegalEntityGuard organizationLegalEntityGuard;

    @GetMapping
    public ApiResult<List<OrganizationUnit>> list(
            @RequestParam(required = false) Long legalEntityId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf,
            @RequestParam(required = false, defaultValue = "false") boolean includeInactive) {
        // includeInactive は組織管理画面だけが使う。無効化した組織を一覧に残し、
        // 「有効化」で戻せるようにするため（#304）。既定は従来どおり有効のみ。
        return ApiResult.success(
                organizationScopeService.listVisibleOrganizations(legalEntityId, asOf, includeInactive));
    }

    @GetMapping("/{id}")
    public ApiResult<OrganizationUnit> get(@PathVariable Long id,
                                           @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        organizationScopeService.assertAllowedOrganizationIncludingInactive(id);
        OrganizationUnit result = organizationService.getById(id);
        if (result == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        return ApiResult.success(result);
    }

    @PostMapping
    public ApiResult<OrganizationUnit> create(@Valid @RequestBody OrganizationSaveRequest request) {
        OrganizationUnit unit = toEntity(request);
        // 親なし(=ルート)組織は誰のscopeにも属さないため、scope制限を受けるロールには作らせない。
        // 作れてしまうと、作成者本人にも見えない孤立組織が無制限に増える。
        if (unit.getParentId() == null && !organizationScopeService.hasFullAccess()) {
            throw BusinessException.of("error.organization.rootNotAllowed");
        }
        assertParentScope(unit.getParentId());
        unit.setLegalEntityId(organizationLegalEntityGuard.forNewOrganization(request.legalEntityId(), unit.getParentId(),
                request.confirmed()));
        EntityProtectUtil.protectForCreate(unit);
        if (!organizationService.save(unit)) {
            throw BusinessException.of("error.organization.saveFailed");
        }
        return ApiResult.success(unit);
    }

    @PutMapping("/{id}")
    public ApiResult<Boolean> update(@PathVariable Long id,
                                     @Valid @RequestBody OrganizationSaveRequest request) {
        organizationScopeService.assertAllowedOrganizationIncludingInactive(id);
        OrganizationUnit unit = toEntity(request);
        unit.setId(id);
        OrganizationUnit existing = organizationService.getById(id);
        // 親が現在値と同一なら親のscope検査を免除する。親が無効化されると通常scope
        // （有効な組織のみ）から外れるため、画面が現在値を保持して送っても保存できなくなる。
        // 同じ親を保つだけでは新しい組織への付け替えにならないので、変更時だけ検査する。
        // parentId 未送信も「今のまま」なので検査不要（null でも assertParentScope は素通りする）。
        boolean parentUnchanged = existing != null
                && (!request.getPresentAlwaysFields().contains("parentId")
                        || java.util.Objects.equals(existing.getParentId(), unit.getParentId()));
        if (!parentUnchanged) {
            assertParentScope(unit.getParentId());
        }
        // 状態を省いた更新は今の状態のまま（null は書き込まない）。既定の「有効」を入れると無効の組織が復活する。
        unit.setStatus(blankToNull(request.status()));
        unit.setLegalEntityId(organizationLegalEntityGuard.forUpdate(request.legalEntityId(),
                existing == null ? null : existing.getLegalEntityId(), request.confirmed()));
        EntityProtectUtil.protectForUpdate(unit);
        if (request.version() == null) {
            throw BusinessException.of(400, "error.organization.versionRequired");
        }
        organizationService.updateOrganization(unit, request.version());
        return ApiResult.success(true);
    }

    @PostMapping("/{id}/merge")
    public ApiResult<Boolean> merge(@PathVariable Long id,
                                    @Valid @RequestBody OrganizationMergeRequest request) {
        organizationScopeService.assertAllowedOrganizationIncludingInactive(id);
        organizationScopeService.assertAllowedOrganization(request.targetOrganizationId());
        return ApiResult.success(organizationService.merge(id, request.targetOrganizationId(), request.version()));
    }

    @PutMapping("/{id}/status")
    public ApiResult<Boolean> status(@PathVariable Long id, @RequestParam String status,
                                     @RequestParam Integer version) {
        organizationScopeService.assertAllowedOrganizationIncludingInactive(id);
        if (!"有効".equals(status) && !"無効".equals(status)) {
            throw BusinessException.of("error.organization.invalid");
        }
        if (!organizationService.updateStatus(id, status, version)) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        return ApiResult.success(true);
    }

    @DeleteMapping("/{id}")
    public ApiResult<Boolean> delete(@PathVariable Long id) {
        organizationScopeService.assertAllowedOrganizationIncludingInactive(id);
        if (!organizationService.removeById(id)) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        return ApiResult.success(true);
    }

    @GetMapping("/{userId}/assignments")
    public ApiResult<List<UserOrganization>> assignments(@PathVariable Long userId,
                                                         @RequestParam(required = false)
                                                         @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf,
                                                         @RequestParam(required = false) Boolean includeHistory) {
        LocalDate date = asOf == null ? LocalDate.now() : asOf;
        LambdaQueryWrapper<UserOrganization> query = new LambdaQueryWrapper<UserOrganization>()
                .eq(UserOrganization::getUserId, userId);
        // #1140: 開始日を間違えた異動期間を直すため、過去・未来の期間も一覧できる。
        if (!Boolean.TRUE.equals(includeHistory)) {
            query.le(UserOrganization::getValidFrom, date)
                    .and(w -> w.isNull(UserOrganization::getValidTo).or().ge(UserOrganization::getValidTo, date));
        }
        query.orderByAsc(UserOrganization::getValidFrom).orderByAsc(UserOrganization::getId);
        organizationScopeService.applyOrganizationScope(query, UserOrganization::getOrganizationId, date);
        return ApiResult.success(userOrganizationMapper.selectList(query));
    }

    @PostMapping("/{userId}/assignments")
    public ApiResult<UserOrganization> assign(@PathVariable Long userId,
                                              @Valid @RequestBody UserOrganizationSaveRequest request) {
        if (!organizationScopeService.hasFullAccess()) {
            organizationScopeService.assertAllowedUser(userId, request.validFrom());
        }
        organizationScopeService.assertAllowedOrganization(request.organizationId());
        UserOrganization assignment = UserOrganization.builder()
                .userId(userId)
                .organizationId(request.organizationId())
                .positionName(request.positionName())
                .managerUserId(request.managerUserId())
                .primaryFlag(request.primaryFlag() == null ? 0 : request.primaryFlag())
                .validFrom(request.validFrom())
                .validTo(request.validTo())
                .build();
        EntityProtectUtil.protectForCreate(assignment);
        return ApiResult.success(organizationService.assignUser(assignment));
    }

    @PostMapping("/{userId}/transfer")
    public ApiResult<UserOrganization> transfer(@PathVariable Long userId,
                                                @Valid @RequestBody UserOrganizationSaveRequest request) {
        if (!organizationScopeService.hasFullAccess()) {
            organizationScopeService.assertAllowedUser(userId, request.validFrom());
        }
        organizationScopeService.assertAllowedOrganization(request.organizationId());
        UserOrganization assignment = UserOrganization.builder()
                .userId(userId).organizationId(request.organizationId()).positionName(request.positionName())
                .managerUserId(request.managerUserId()).primaryFlag(request.primaryFlag() == null ? 0 : request.primaryFlag())
                .validFrom(request.validFrom()).validTo(request.validTo()).version(0).build();
        EntityProtectUtil.protectForCreate(assignment);
        // 異動元の主所属の版番号を必須にする。画面が古い所属を見たまま異動させるのを防ぐ。
        return ApiResult.success(organizationService.transferUser(assignment, request.version()));
    }

    /** 所属期間の訂正（#1140）。組織・上長・主所属・期間を版番号CASで直す。 */
    @PutMapping("/{userId}/assignments/{assignmentId}")
    public ApiResult<Boolean> updateAssignment(@PathVariable Long userId,
                                               @PathVariable Long assignmentId,
                                               @Valid @RequestBody UserOrganizationSaveRequest request) {
        UserOrganization existing = userOrganizationMapper.selectById(assignmentId);
        if (existing == null || !java.util.Objects.equals(existing.getUserId(), userId)) {
            throw BusinessException.of(404, "error.organization.scope.notFound");
        }
        organizationScopeService.assertAllowedOrganization(existing.getOrganizationId());
        organizationScopeService.assertAllowedOrganization(request.organizationId());
        UserOrganization assignment = UserOrganization.builder()
                .userId(userId).organizationId(request.organizationId())
                .positionName(request.positionName()).managerUserId(request.managerUserId())
                .primaryFlag(request.primaryFlag() == null ? 0 : request.primaryFlag())
                .validFrom(request.validFrom()).validTo(request.validTo()).build();
        // BaseEntity.id は @Builder 対象外のため build 後に設定する。
        assignment.setId(assignmentId);
        return ApiResult.success(organizationService.updateUserOrganization(assignment, request.version()));
    }

    /** 誤登録した所属期間そのものの削除（#1140。通常の解除と違い期間が無かったことになる）。 */
    @DeleteMapping("/{userId}/assignments/{assignmentId}/period")
    public ApiResult<Boolean> deleteAssignmentPeriod(@PathVariable Long userId,
                                                     @PathVariable Long assignmentId,
                                                     @RequestParam Integer version) {
        UserOrganization assignment = userOrganizationMapper.selectById(assignmentId);
        if (assignment == null || !java.util.Objects.equals(assignment.getUserId(), userId)) {
            throw BusinessException.of(404, "error.organization.scope.notFound");
        }
        organizationScopeService.assertAllowedOrganization(assignment.getOrganizationId());
        return ApiResult.success(organizationService.deleteAssignmentPeriod(assignmentId, version));
    }

    /** 所属の解除。論理削除ではなく終了日を入れて履歴として残す（R1.3）。 */
    @DeleteMapping("/{userId}/assignments/{assignmentId}")
    public ApiResult<Boolean> releaseAssignment(@PathVariable Long userId, @PathVariable Long assignmentId,
                                                @RequestParam(required = false)
                                                @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate releaseDate,
                                                @RequestParam Integer version) {
        UserOrganization assignment = userOrganizationMapper.selectById(assignmentId);
        if (assignment == null || !java.util.Objects.equals(assignment.getUserId(), userId)) {
            throw BusinessException.of(404, "error.organization.scope.notFound");
        }
        organizationScopeService.assertAllowedOrganization(assignment.getOrganizationId());
        return ApiResult.success(organizationService.releaseAssignment(assignmentId, releaseDate, version));
    }

    @GetMapping("/cost-centers")
    public ApiResult<List<CostCenter>> costCenters(
            @RequestParam(required = false) Long legalEntityId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        LocalDate date = asOf == null ? LocalDate.now() : asOf;
        LambdaQueryWrapper<CostCenter> query = new LambdaQueryWrapper<CostCenter>()
                .eq(legalEntityId != null, CostCenter::getLegalEntityId, legalEntityId)
                .le(CostCenter::getValidFrom, date)
                .and(w -> w.isNull(CostCenter::getValidTo).or().ge(CostCenter::getValidTo, date))
                .eq(CostCenter::getStatus, "有効")
                .orderByAsc(CostCenter::getCode);
        organizationScopeService.applyOrganizationScope(query, CostCenter::getOrganizationId, date);
        return ApiResult.success(costCenterService.list(query));
    }

    @PostMapping("/cost-centers")
    public ApiResult<CostCenter> createCostCenter(@Valid @RequestBody CostCenterSaveRequest request) {
        assertOrganizationScope(request.organizationId());
        CostCenter center = toCostCenter(request);
        center.setLegalEntityId(organizationLegalEntityGuard.forNewCostCenter(request.legalEntityId(),
                request.organizationId(), request.confirmed()));
        EntityProtectUtil.protectForCreate(center);
        if (!costCenterService.save(center)) {
            throw BusinessException.of("error.organization.saveFailed");
        }
        return ApiResult.success(center);
    }

    @PutMapping("/cost-centers/{id}")
    public ApiResult<Boolean> updateCostCenter(@PathVariable Long id,
                                               @Valid @RequestBody CostCenterSaveRequest request) {
        CostCenter existing = costCenterService.getById(id);
        if (existing == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        assertOrganizationScope(existing.getOrganizationId());
        assertOrganizationScope(request.organizationId());
        Long legalEntityId = organizationLegalEntityGuard.forUpdate(request.legalEntityId(), existing.getLegalEntityId(),
                request.confirmed());
        if (request.version() == null) {
            throw BusinessException.of(400, "error.organization.versionRequired");
        }
        CostCenter center = toCostCenter(request);
        center.setLegalEntityId(legalEntityId);
        center.setStatus(blankToNull(request.status()));
        center.setId(id);
        EntityProtectUtil.protectForUpdate(center);
        if (!costCenterService.updateById(center)) {
            throw BusinessException.of(409, "error.organization.versionConflict");
        }
        return ApiResult.success(true);
    }

    @DeleteMapping("/cost-centers/{id}")
    public ApiResult<Boolean> deleteCostCenter(@PathVariable Long id) {
        CostCenter existing = costCenterService.getById(id);
        if (existing == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        assertOrganizationScope(existing.getOrganizationId());
        if (!costCenterService.removeById(id)) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        return ApiResult.success(true);
    }

    private void assertParentScope(Long parentId) {
        if (parentId != null) {
            organizationScopeService.assertAllowedOrganization(parentId);
        }
    }

    private void assertOrganizationScope(Long organizationId) {
        if (organizationId != null) {
            organizationScopeService.assertAllowedOrganization(organizationId);
        } else if (!organizationScopeService.hasFullAccess()) {
            throw BusinessException.of("error.organization.scope.notAllowed");
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private OrganizationUnit toEntity(OrganizationSaveRequest request) {
        OrganizationUnit unit = OrganizationUnit.builder()
                .legalEntityId(request.legalEntityId())
                .code(request.code())
                .name(request.name())
                .type(request.type())
                .parentId(request.parentId())
                .validFrom(request.validFrom())
                .validTo(request.validTo())
                .status(blankToNull(request.status()) == null ? "有効" : request.status())
                .version(request.version() == null ? 0 : request.version())
                .build();
        // builder では出現記録が付かないため、DTO の記録を引き継ぐ（#306）。
        unit.resetPresentAlwaysFields(request.getPresentAlwaysFields());
        return unit;
    }

    private CostCenter toCostCenter(CostCenterSaveRequest request) {
        return CostCenter.builder()
                .legalEntityId(request.legalEntityId())
                .code(request.code())
                .name(request.name())
                .organizationId(request.organizationId())
                .validFrom(request.validFrom())
                .validTo(request.validTo())
                .status(blankToNull(request.status()) == null ? "有効" : request.status())
                .version(request.version() == null ? 0 : request.version())
                .build();
    }
}
