package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.dto.approval.ApprovalDelegationRequest;
import com.ses.dto.approval.ApprovalDelegationView;
import com.ses.dto.approval.ApprovalRoutePreviewRequest;
import com.ses.dto.approval.ApprovalRoutePreviewView;
import com.ses.dto.approval.ApprovalRouteSaveRequest;
import com.ses.dto.approval.ApprovalRouteStepRequest;
import com.ses.dto.approval.ApprovalRouteStepView;
import com.ses.dto.approval.ApprovalRouteView;
import com.ses.dto.approval.ApprovalResponsibilitySaveRequest;
import com.ses.dto.approval.ApprovalResponsibilityView;
import com.ses.entity.ApprovalDelegation;
import com.ses.entity.ApprovalDelegationType;
import com.ses.entity.ApprovalRoute;
import com.ses.entity.ApprovalRouteStep;
import com.ses.entity.ApprovalResponsibility;
import com.ses.entity.OrganizationUnit;
import com.ses.entity.PermissionGroup;
import com.ses.entity.SysUser;
import com.ses.mapper.ApprovalDelegationMapper;
import com.ses.mapper.ApprovalDelegationTypeMapper;
import com.ses.mapper.ApprovalRouteMapper;
import com.ses.mapper.ApprovalRouteStepMapper;
import com.ses.mapper.ApprovalResponsibilityMapper;
import com.ses.mapper.OrganizationUnitMapper;
import com.ses.mapper.PermissionGroupMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.approval.ApprovalAdministrationService;
import com.ses.service.approval.ApprovalTargetAdapter;
import com.ses.service.approval.ResolvedRoute;
import com.ses.service.approval.RouteResolverService;
import com.ses.service.approval.RouteStepGroup;
import com.ses.service.accounting.AccountingTenantContextHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

@Service
@RequiredArgsConstructor
public class ApprovalAdministrationServiceImpl implements ApprovalAdministrationService {

    private final ApprovalRouteMapper routeMapper;
    private final ApprovalRouteStepMapper stepMapper;
    private final ApprovalResponsibilityMapper responsibilityMapper;
    private final OrganizationUnitMapper organizationUnitMapper;
    private final PermissionGroupMapper permissionGroupMapper;
    private final ApprovalDelegationMapper delegationMapper;
    private final ApprovalDelegationTypeMapper delegationTypeMapper;
    private final SysUserMapper userMapper;
    private final RouteResolverService routeResolver;
    private final ObjectMapper objectMapper;
    private final List<ApprovalTargetAdapter> adapters;

    /** 申請者ロール条件・ROLE承認者として指定できるロール（sys_user.role の値集合）。 */
    private static final Set<String> KNOWN_ROLES = Set.of("管理者", "営業", "HR", "マネージャー", "要員");

    @Override
    public List<ApprovalRouteView> listRoutes(LocalDate asOf) {
        List<ApprovalRoute> routes = routeMapper.selectList(new LambdaQueryWrapper<ApprovalRoute>()
                .in(ApprovalRoute::getTenantId, routeTenantValues())
                .orderByAsc(ApprovalRoute::getRequestType)
                .orderByDesc(ApprovalRoute::getVersionNo)
                .orderByDesc(ApprovalRoute::getValidFrom));
        if (asOf != null) {
            routes = routes.stream().filter(r -> r.getActiveFlag() != null && r.getActiveFlag() == 1)
                    .filter(r -> !r.getValidFrom().isAfter(asOf))
                    .filter(r -> r.getValidTo() == null || !r.getValidTo().isBefore(asOf)).toList();
        }
        return routes.stream().map(r -> toRouteView(r, List.of())).toList();
    }

    @Override
    public List<String> listRequestTypes() {
        Set<String> types = new TreeSet<>();
        adapters.forEach(adapter -> {
            types.addAll(adapter.supportedRequestTypes());
            types.removeAll(adapter.aliasRequestTypes());
        });
        return List.copyOf(types);
    }

    /** 保存の検証に使う種別。既存データが持つ旧い書き方の別名も受け付ける（#1760）。 */
    private Set<String> acceptedRequestTypes() {
        Set<String> types = new java.util.HashSet<>();
        adapters.forEach(adapter -> types.addAll(adapter.supportedRequestTypes()));
        return types;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ApprovalRouteView createRouteVersion(ApprovalRouteSaveRequest request, Long actorId) {
        validateRoute(request);
        ApprovalRoute base = request.routeId() == null ? null : routeMapper.selectOne(new LambdaQueryWrapper<ApprovalRoute>()
                .in(ApprovalRoute::getTenantId, routeTenantValues())
                .eq(ApprovalRoute::getId, request.routeId()));
        if (request.routeId() != null && base == null) {
            throw BusinessException.of(404, "error.approval.routeNotFound");
        }
        if (base != null && !Objects.equals(base.getRequestType(), request.requestType().trim())) {
            throw BusinessException.of(400, "error.approval.routeTypeImmutable");
        }
        String applicantRoleCondition = normalizeOptional(request.applicantRoleCondition());
        boolean conditionsChanged = base != null && !sameConditions(base, request.organizationId(),
                applicantRoleCondition, request.minAmount(), request.maxAmount());
        if (conditionsChanged && !isCurrentlyEffective(base)) {
            // 条件変更は現行有効版を起点にのみ許可する。失効・無効・将来版を起点にすると、
            // 旧条件の全版閉鎖が現在有効な別版を黙って閉じてしまう（#324 review）。
            // 条件不変の改版（失効版の復活等）は閉鎖を伴わないため従来どおり許可する。
            throw BusinessException.of(400, "error.approval.routeBaseNotCurrent");
        }
        List<ApprovalRoute> sameType = routeMapper.selectList(new LambdaQueryWrapper<ApprovalRoute>()
                .in(ApprovalRoute::getTenantId, routeTenantValues())
                .eq(ApprovalRoute::getRequestType, request.requestType().trim()));
        // 対象ルート指定時は、そのルートの改版として扱う。条件（組織・申請者ロール・金額帯）を
        // 変えた場合も別ルートの v1 にせず、対象ルートより大きい版番号を付ける（#324）。
        int version = sameType.stream()
                .filter(r -> sameConditions(r, request.organizationId(), applicantRoleCondition,
                        request.minAmount(), request.maxAmount()))
                .map(ApprovalRoute::getVersionNo).filter(Objects::nonNull)
                .max(Comparator.naturalOrder()).orElse(0) + 1;
        if (base != null && base.getVersionNo() != null) {
            version = Math.max(version, base.getVersionNo() + 1);
        }
        ApprovalRoute route = ApprovalRoute.builder()
                .tenantId(tenant()).requestType(request.requestType().trim())
                .applicantRoleCondition(applicantRoleCondition)
                .organizationId(request.organizationId())
                .minAmount(request.minAmount()).maxAmount(request.maxAmount()).versionNo(version)
                .validFrom(request.validFrom()).validTo(request.validTo()).activeFlag(1).createdBy(actorId).build();
        routeMapper.insert(route);
        if (base != null && request.validTo() != null) {
            // 終了日つきの新バージョンは「この日でルートを終える」改版（#1070）。同条件の旧版を
            // そのまま残すと、新版の終了後に無期限の旧版が復活して使われ続けるため、新版と
            // 期間が重なる同条件の有効な旧版を新版開始日の前日で閉じる（開始日以後に始まる
            // 旧版は期間を反転させないよう無効化する）。新版より後に始まる版は重ならないので残す。
            // 無期限の新版では旧版は版番号の優先で使われず、将来開始なら開始まで旧版が効くため閉じない。
            LocalDate closeOn = request.validFrom().minusDays(1);
            for (ApprovalRoute old : sameType) {
                if (!Objects.equals(old.getActiveFlag(), 1)
                        || !sameConditions(old, request.organizationId(), applicantRoleCondition,
                                request.minAmount(), request.maxAmount())
                        || old.getValidFrom() == null || old.getValidFrom().isAfter(request.validTo())
                        || (old.getValidTo() != null && old.getValidTo().isBefore(request.validFrom()))) {
                    continue;
                }
                if (old.getValidFrom().isBefore(request.validFrom())) {
                    routeMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<ApprovalRoute>()
                            .in("tenant_id", routeTenantValues())
                            .eq("id", old.getId())
                            .set("valid_to", closeOn));
                } else {
                    routeMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<ApprovalRoute>()
                            .in("tenant_id", routeTenantValues())
                            .eq("id", old.getId())
                            .set("active_flag", 0));
                }
            }
        }
        if (conditionsChanged) {
            // 条件を変えた改版では旧条件のルートが新版と並行して残り続けるため、旧条件の
            // 有効な全版の適用終了日を新版の適用開始日の前日で閉じる（V75 の「旧行は
            // valid_to を閉じて残す」運用）。旧版だけを閉じると更に古い版が復活するため全版が対象。
            // 適用開始日が将来なら旧ルートはその前日まで有効で、空白期間は生じない。
            // ただし valid_from が closeOn より後の将来適用版は閉じない。閉じると
            // valid_to < valid_from の不正期間になり、将来版が黙って消えてしまう（#324 review）。
            LocalDate closeOn = request.validFrom().minusDays(1);
            for (ApprovalRoute old : sameType) {
                if (Objects.equals(old.getActiveFlag(), 1)
                        && sameConditions(old, base.getOrganizationId(), base.getApplicantRoleCondition(),
                                base.getMinAmount(), base.getMaxAmount())
                        && old.getValidFrom() != null && !old.getValidFrom().isAfter(closeOn)
                        && (old.getValidTo() == null || !old.getValidTo().isBefore(request.validFrom()))) {
                    routeMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<ApprovalRoute>()
                            .in("tenant_id", routeTenantValues())
                            .eq("id", old.getId())
                            .set("valid_to", closeOn));
                }
            }
        }
        for (ApprovalRouteStepRequest source : request.steps()) {
            stepMapper.insert(ApprovalRouteStep.builder().routeId(route.getId()).stepNo(source.stepNo())
                    .parallelGroup(source.parallelGroup()).approverType(source.approverType().trim().toUpperCase())
                    .approverValue(normalizeApproverValue(source.approverValue())).slaHours(source.slaHours()).build());
        }
        return toRouteView(route, request.steps().stream().map(s -> new ApprovalRouteStepView(
                s.stepNo(), s.parallelGroup(), s.approverType().trim().toUpperCase(),
                normalizeApproverValue(s.approverValue()), s.slaHours(), List.of())).toList());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deactivateRoute(Long id) {
        ApprovalRoute route = id == null ? null : routeMapper.selectOne(new LambdaQueryWrapper<ApprovalRoute>()
                .in(ApprovalRoute::getTenantId, routeTenantValues())
                .eq(ApprovalRoute::getId, id));
        if (route == null) {
            throw BusinessException.of(404, "error.approval.routeNotFound");
        }
        if (!Objects.equals(route.getActiveFlag(), 1)) {
            return;
        }
        if (routeMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<ApprovalRoute>()
                .in("tenant_id", routeTenantValues())
                .eq("id", id)
                .set("active_flag", 0)) != 1) {
            throw BusinessException.of(404, "error.approval.routeNotFound");
        }
    }

    @Override
    public ApprovalRoutePreviewView preview(ApprovalRoutePreviewRequest request) {
        LocalDate asOf = request.asOf() == null ? LocalDate.now() : request.asOf();
        ResolvedRoute resolved = routeResolver.resolve(request.requestType(), request.organizationId(),
                request.amountSnapshot(), request.applicantId(), asOf);
        List<ApprovalRouteStepView> steps = resolved.steps().stream().map(this::toPreviewStep).toList();
        return new ApprovalRoutePreviewView(resolved.routeId(), resolved.versionNo(), resolved.organizationId(), steps);
    }

    private ApprovalRouteStepView toPreviewStep(RouteStepGroup step) {
        return new ApprovalRouteStepView(step.stepNo(), step.stepNo(), "RESOLVED", null,
                step.slaHours(), step.approverUserIds());
    }

    @Override
    public List<ApprovalResponsibilityView> listResponsibilities(LocalDate asOf) {
        List<ApprovalResponsibility> rows = responsibilityMapper.selectList(new LambdaQueryWrapper<ApprovalResponsibility>()
                .in(ApprovalResponsibility::getTenantId, routeTenantValues())
                .orderByAsc(ApprovalResponsibility::getResponsibilityType)
                .orderByAsc(ApprovalResponsibility::getOrganizationId)
                .orderByDesc(ApprovalResponsibility::getValidFrom)
                .orderByDesc(ApprovalResponsibility::getId));
        if (asOf != null) {
            rows = rows.stream().filter(r -> Objects.equals(r.getActiveFlag(), 1))
                    .filter(r -> !r.getValidFrom().isAfter(asOf))
                    .filter(r -> r.getValidTo() == null || !r.getValidTo().isBefore(asOf)).toList();
        }
        Map<Long, SysUser> users = new LinkedHashMap<>();
        rows.forEach(row -> users.putIfAbsent(row.getUserId(), userMapper.selectByIdAndTenant(row.getUserId(), tenant())));
        Map<Long, String> organizationNames = organizationNames(
                rows.stream().map(ApprovalResponsibility::getOrganizationId).toList());
        return rows.stream().map(row -> toResponsibilityView(row, users, organizationNames)).toList();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ApprovalResponsibilityView createResponsibility(ApprovalResponsibilitySaveRequest request, Long actorId) {
        validateResponsibility(request);
        ApprovalResponsibility row = ApprovalResponsibility.builder()
                .tenantId(tenant())
                .responsibilityType(request.responsibilityType().trim().toUpperCase())
                .organizationId(request.organizationId())
                .userId(request.userId())
                .validFrom(request.validFrom())
                .validTo(request.validTo())
                .activeFlag(1)
                .createdBy(actorId)
                .build();
        if (responsibilityMapper.insert(row) != 1) {
            throw BusinessException.of("error.approval.responsibilitySaveFailed");
        }
        SysUser user = userMapper.selectByIdAndTenant(row.getUserId(), tenant());
        return toResponsibilityView(row, Map.of(row.getUserId(), user),
                organizationNames(java.util.Collections.singletonList(row.getOrganizationId())));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteResponsibility(Long id) {
        if (responsibilityMapper.selectOne(new LambdaQueryWrapper<ApprovalResponsibility>()
                .eq(ApprovalResponsibility::getTenantId, tenant())
                .eq(ApprovalResponsibility::getId, id)) == null
                || responsibilityMapper.delete(new LambdaQueryWrapper<ApprovalResponsibility>()
                .eq(ApprovalResponsibility::getTenantId, tenant())
                .eq(ApprovalResponsibility::getId, id)) != 1) {
            throw BusinessException.of(404, "error.approval.responsibilityNotFound");
        }
    }

    @Override
    public List<ApprovalDelegationView> listDelegations() {
        Map<Long, SysUser> users = new LinkedHashMap<>();
        List<ApprovalDelegation> rows = delegationMapper.selectList(new LambdaQueryWrapper<ApprovalDelegation>()
                .eq(ApprovalDelegation::getTenantId, tenant())
                .orderByDesc(ApprovalDelegation::getValidFrom).orderByDesc(ApprovalDelegation::getId));
        rows.forEach(d -> { users.putIfAbsent(d.getFromUserId(), userMapper.selectByIdAndTenant(d.getFromUserId(), tenant()));
            users.putIfAbsent(d.getToUserId(), userMapper.selectByIdAndTenant(d.getToUserId(), tenant()));
            if (d.getApprovedBy() != null && !users.containsKey(d.getApprovedBy())) {
                users.put(d.getApprovedBy(), userMapper.selectByIdAndTenant(d.getApprovedBy(), tenant()));
            } });
        return rows.stream().map(d -> toDelegationView(d, users)).toList();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ApprovalDelegationView createDelegation(ApprovalDelegationRequest request, Long actorId) {
        // from==to のみ拒否。to=申請者 の経路は承認時 authorizeActor で selfApproveForbidden にする。
        if (Objects.equals(request.fromUserId(), request.toUserId())) {
            throw BusinessException.of(400, "error.approval.delegationSelf");
        }
        if (request.validTo() != null && request.validFrom().isAfter(request.validTo())) {
            throw BusinessException.of(400, "error.approval.delegationPeriod");
        }
        assertActiveUser(request.fromUserId());
        assertActiveUser(request.toUserId());
        List<String> types = request.requestTypes() == null ? List.of() : request.requestTypes().stream()
                .filter(Objects::nonNull).map(String::trim).filter(s -> !s.isBlank()).distinct().toList();
        if (!acceptedRequestTypes().containsAll(types)) {
            throw BusinessException.of(400, "error.approval.requestTypeInvalid");
        }
        ApprovalDelegation row = ApprovalDelegation.builder().tenantId(tenant())
                .fromUserId(request.fromUserId()).toUserId(request.toUserId())
                .validFrom(request.validFrom()).validTo(request.validTo()).requestTypesJson(types.isEmpty() ? null : writeJson(types))
                .reason(request.reason().trim()).approvedBy(actorId).createdBy(actorId).build();
        delegationMapper.insert(row);
        for (String type : types) {
            delegationTypeMapper.insert(ApprovalDelegationType.builder()
                    .tenantId(tenant()).delegationId(row.getId()).requestType(type).build());
        }
        Map<Long, SysUser> users = Map.of(request.fromUserId(), userMapper.selectByIdAndTenant(request.fromUserId(), tenant()),
                request.toUserId(), userMapper.selectByIdAndTenant(request.toUserId(), tenant()));
        return toDelegationView(row, users);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteDelegation(Long id) {
        if (delegationMapper.selectOne(new LambdaQueryWrapper<ApprovalDelegation>()
                .eq(ApprovalDelegation::getTenantId, tenant())
                .eq(ApprovalDelegation::getId, id)) == null) {
            throw BusinessException.of(404, "error.approval.delegationNotFound");
        }
        delegationTypeMapper.deleteByDelegationId(id, tenant());
        if (delegationMapper.delete(new LambdaQueryWrapper<ApprovalDelegation>()
                .eq(ApprovalDelegation::getTenantId, tenant())
                .eq(ApprovalDelegation::getId, id)) != 1) {
            throw BusinessException.of(404, "error.approval.delegationNotFound");
        }
    }

    private void assertActiveUser(Long id) {
        SysUser user = userMapper.selectByIdAndTenant(id, tenant());
        if (user == null || !Objects.equals(user.getStatus(), 1)) {
            throw BusinessException.of(400, "error.approval.userInvalid");
        }
    }

    /** ルートの適用条件（組織・申請者ロール・金額帯）が一致するか。金額は scale の違いを無視する。 */
    private boolean sameConditions(ApprovalRoute route, Long organizationId, String applicantRoleCondition,
                                   BigDecimal minAmount, BigDecimal maxAmount) {
        return Objects.equals(route.getOrganizationId(), organizationId)
                && Objects.equals(route.getApplicantRoleCondition(), applicantRoleCondition)
                && sameAmount(route.getMinAmount(), minAmount)
                && sameAmount(route.getMaxAmount(), maxAmount);
    }

    private boolean sameAmount(BigDecimal left, BigDecimal right) {
        return left == null ? right == null : right != null && left.compareTo(right) == 0;
    }

    /** 本日時点で有効な版か（失効・無効・将来版は現行有効版ではない）。 */
    private boolean isCurrentlyEffective(ApprovalRoute route) {
        LocalDate today = LocalDate.now();
        return Objects.equals(route.getActiveFlag(), 1)
                && route.getValidFrom() != null && !route.getValidFrom().isAfter(today)
                && (route.getValidTo() == null || !route.getValidTo().isBefore(today));
    }

    /**
     * approverValue の保存・表示用正規化。検証は trim 後の値で行うため、保存値も trim し、
     * 空白のみは null にする（ROLE/USER/PERMISSION_GROUP 共通。空白付きで保存されると
     * 解決時に一致せず承認者が引けなくなる）。
     */
    private String normalizeApproverValue(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private void validateRoute(ApprovalRouteSaveRequest request) {
        // 存在しない申請種別・ロールのルートは黙って適用されないまま残るため登録時点で拒否する（#328）。
        if (request.requestType() == null || !acceptedRequestTypes().contains(request.requestType().trim())) {
            throw BusinessException.of(400, "error.approval.requestTypeInvalid");
        }
        normalizeOptional(request.applicantRoleCondition());
        assertOrganizationExists(request.organizationId());
        if (request.validTo() != null && request.validFrom().isAfter(request.validTo())) {
            throw BusinessException.of(400, "error.approval.routePeriod");
        }
        if (request.minAmount() != null && request.maxAmount() != null
                && request.minAmount().compareTo(request.maxAmount()) > 0) {
            throw BusinessException.of(400, "error.approval.routeAmount");
        }
        for (ApprovalRouteStepRequest step : request.steps()) {
            String type = step.approverType().trim().toUpperCase();
            List<String> supportedTypes = List.of("USER", "ROLE", "PERMISSION_GROUP",
                    "APPLICANT_MANAGER", "ORGANIZATION_MANAGER", "FINANCE_MANAGER");
            boolean valueRequired = List.of("USER", "ROLE", "PERMISSION_GROUP").contains(type);
            if (!supportedTypes.contains(type)
                    || (valueRequired && (step.approverValue() == null || step.approverValue().isBlank()))) {
                throw BusinessException.of(400, "error.approval.approverType");
            }
            if ("ROLE".equals(type) && !KNOWN_ROLES.contains(step.approverValue().trim())) {
                throw BusinessException.of(400, "error.approval.applicantRoleInvalid");
            }
            if ("USER".equals(type)) {
                try {
                    Long userId = Long.parseLong(step.approverValue().trim());
                    assertActiveUser(userId);
                } catch (NumberFormatException e) {
                    throw BusinessException.of(400, "error.approval.approverType");
                }
            }
            if ("PERMISSION_GROUP".equals(type)) {
                PermissionGroup group = permissionGroupMapper.selectOne(new LambdaQueryWrapper<PermissionGroup>()
                        .eq(PermissionGroup::getTenantId, tenant())
                        .eq(PermissionGroup::getGroupKey, step.approverValue().trim())
                        .eq(PermissionGroup::getEnabled, 1));
                if (group == null) {
                    throw BusinessException.of(400, "error.approval.permissionGroupNotFound");
                }
            }
        }
    }

    private void validateResponsibility(ApprovalResponsibilitySaveRequest request) {
        String type = request.responsibilityType() == null
                ? "" : request.responsibilityType().trim().toUpperCase();
        if (!List.of("ORGANIZATION_MANAGER", "FINANCE_MANAGER").contains(type)) {
            throw BusinessException.of(400, "error.approval.responsibilityType");
        }
        if (request.validTo() != null && request.validFrom().isAfter(request.validTo())) {
            throw BusinessException.of(400, "error.approval.responsibilityPeriod");
        }
        if ("ORGANIZATION_MANAGER".equals(type) && request.organizationId() == null) {
            throw BusinessException.of(400, "error.approval.organizationRequired");
        }
        assertOrganizationExists(request.organizationId());
        assertActiveUser(request.userId());
    }

    private String normalizeOptional(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.trim();
        if (normalized.length() > 30 || !KNOWN_ROLES.contains(normalized)) {
            throw BusinessException.of(400, "error.approval.applicantRoleInvalid");
        }
        return normalized;
    }

    private ApprovalRouteView toRouteView(ApprovalRoute route, List<ApprovalRouteStepView> supplied) {
        List<ApprovalRouteStepView> steps = supplied.isEmpty() ? stepMapper.selectList(new LambdaQueryWrapper<ApprovalRouteStep>()
                .eq(ApprovalRouteStep::getRouteId, route.getId()).orderByAsc(ApprovalRouteStep::getStepNo)
                .orderByAsc(ApprovalRouteStep::getId)).stream().map(s -> new ApprovalRouteStepView(s.getStepNo(),
                s.getParallelGroup(), s.getApproverType(), normalizeApproverValue(s.getApproverValue()),
                s.getSlaHours(), List.of())).toList() : supplied;
        return new ApprovalRouteView(route.getId(), route.getRequestType(), route.getApplicantRoleCondition(),
                route.getOrganizationId(), route.getMinAmount(), route.getMaxAmount(), route.getVersionNo(),
                route.getValidFrom(), route.getValidTo(), route.getActiveFlag(), steps);
    }

    private ApprovalResponsibilityView toResponsibilityView(ApprovalResponsibility row, Map<Long, SysUser> users,
                                                            Map<Long, String> organizationNames) {
        SysUser user = users.get(row.getUserId());
        return new ApprovalResponsibilityView(row.getId(), row.getResponsibilityType(), row.getOrganizationId(),
                row.getUserId(), user == null ? null : user.getRealName(), row.getValidFrom(), row.getValidTo(),
                row.getActiveFlag(),
                row.getOrganizationId() == null ? null : organizationNames.get(row.getOrganizationId()));
    }

    private ApprovalDelegationView toDelegationView(ApprovalDelegation row, Map<Long, SysUser> users) {
        List<String> types = delegationTypeMapper.selectRequestTypes(row.getId(), tenant());
        if (types == null) {
            types = List.of();
        }
        SysUser from = users.get(row.getFromUserId());
        SysUser to = users.get(row.getToUserId());
        SysUser approver = row.getApprovedBy() == null ? null
                : users.containsKey(row.getApprovedBy()) ? users.get(row.getApprovedBy())
                : userMapper.selectByIdAndTenant(row.getApprovedBy(), tenant());
        return new ApprovalDelegationView(row.getId(), row.getFromUserId(), from == null ? null : from.getRealName(),
                row.getToUserId(), to == null ? null : to.getRealName(), row.getValidFrom(), row.getValidTo(), types,
                row.getReason(), row.getApprovedBy(), row.getCreatedBy(), displayName(approver));
    }

    /**
     * 保存時の組織の存在確認。組織はtenantに依存しない（V195・計画 §2.6）ため、
     * {@code m_organization_unit.tenant_id}（nullable BIGINT の将来列）で絞らない。
     * 文字列tenantを数値へ変換して照合すると、数値でないtenantでは tenant_id を持つ
     * 組織がすべて存在しない扱いになってしまう。tenantとの結び付きは所属
     * （{@code t_user_organization.tenant_id}）の解決時点で行う設計であり、
     * 組織自体のtenant分離が必要なら設計変更と移行を伴わせること。
     */
    private void assertOrganizationExists(Long organizationId) {
        if (organizationId != null && organizationUnitMapper.selectById(organizationId) == null) {
            throw BusinessException.of(404, "error.approval.organizationNotFound");
        }
    }

    /**
     * 組織名を一括解決する（#531・N+1回避）。存在確認と同じく組織はtenantに依存しない
     * （V195・計画 §2.6）ため tenant_id では絞らない。解決対象は自tenantの責任者行が
     * 指す組織IDだけで、本APIは管理者限定（組織scopeでも管理者は全組織可視）なので、
     * ここで新たに見える組織は増えない。
     */
    private Map<Long, String> organizationNames(List<Long> organizationIds) {
        List<Long> ids = organizationIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<Long, String> names = new LinkedHashMap<>();
        for (OrganizationUnit unit : organizationUnitMapper.selectList(new LambdaQueryWrapper<OrganizationUnit>()
                .in(OrganizationUnit::getId, ids))) {
            names.put(unit.getId(), unit.getName());
        }
        return names;
    }

    /** 利用者の表示名（#531）。氏名が無ければログインIDで補う。 */
    private static String displayName(SysUser user) {
        if (user == null) {
            return null;
        }
        return user.getRealName() != null && !user.getRealName().isBlank() ? user.getRealName() : user.getUsername();
    }

    private List<String> readTypes(String json) {
        try { return objectMapper.readValue(json, new TypeReference<>() {}); }
        catch (Exception e) { return List.of(); }
    }

    private String writeJson(Object value) {
        try { return objectMapper.writeValueAsString(value); }
        catch (JsonProcessingException e) { throw new IllegalStateException("代理対象のJSON化に失敗しました", e); }
    }

    private String tenant() {
        return AccountingTenantContextHolder.requireTenantContext();
    }

    private List<String> routeTenantValues() {
        String t = tenant();
        if ("default".equals(t)) {
            return List.of("default", "1");
        }
        if ("1".equals(t)) {
            return List.of("1", "default");
        }
        return List.of(t);
    }
}
