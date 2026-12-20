package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.entity.ApprovalResponsibility;
import com.ses.entity.ApprovalRoute;
import com.ses.entity.ApprovalRouteStep;
import com.ses.entity.SysUser;
import com.ses.entity.UserOrganization;
import com.ses.mapper.ApprovalResponsibilityMapper;
import com.ses.mapper.ApprovalRouteMapper;
import com.ses.mapper.ApprovalRouteStepMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserOrganizationMapper;
import com.ses.mapper.UserPermissionGroupMapper;
import com.ses.service.approval.ResolvedRoute;
import com.ses.service.approval.RouteResolverService;
import com.ses.service.approval.RouteSlot;
import com.ses.service.approval.RouteStepGroup;
import com.ses.service.accounting.AccountingTenantContextHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * design §6.2の金額帯境界・複数route該当時の決定順（組織の具体性→金額帯の狭さ→version_noの新しさ）と、
 * R1.4(職務分離: 申請者自身は自分の申請を承認できない)を実装するresolver。
 */
@Service
@RequiredArgsConstructor
public class RouteResolverServiceImpl implements RouteResolverService {

    /** 金額帯の無限大側を表す代用上限（円）。DECIMAL(14,0)の実用上限より十分大きい。 */
    private static final BigDecimal UNBOUNDED = new BigDecimal("999999999999999");

    private final ApprovalRouteMapper approvalRouteMapper;
    private final ApprovalRouteStepMapper approvalRouteStepMapper;
    private final SysUserMapper sysUserMapper;
    private final UserOrganizationMapper userOrganizationMapper;
    private final UserPermissionGroupMapper userPermissionGroupMapper;
    private final ApprovalResponsibilityMapper approvalResponsibilityMapper;
    /** ROLE型承認者への組織範囲の適用（#743）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.OrganizationScopeService organizationScopeService;

    @Override
    public ResolvedRoute resolve(String requestType, Long organizationId, BigDecimal amountSnapshot,
                                  Long applicantId, LocalDate asOf) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        SysUser applicant = applicantId == null ? null : sysUserMapper.selectByIdAndTenant(applicantId, tenantId);
        String applicantRole = applicant == null ? null : applicant.getRole();
        List<ApprovalRoute> candidates = approvalRouteMapper.selectList(
                new LambdaQueryWrapper<ApprovalRoute>()
                        .in(ApprovalRoute::getTenantId, routeTenantValues(tenantId))
                        .eq(ApprovalRoute::getRequestType, requestType)
                        .eq(ApprovalRoute::getActiveFlag, 1)
                        .le(ApprovalRoute::getValidFrom, asOf)
                        .and(w -> w.isNull(ApprovalRoute::getValidTo).or().ge(ApprovalRoute::getValidTo, asOf))
        );

        BigDecimal absAmount = amountSnapshot == null ? null : amountSnapshot.abs();
        List<ApprovalRoute> matched = candidates.stream()
                .filter(r -> matchesOrganization(r, organizationId))
                .filter(r -> matchesApplicantRole(r, applicantRole))
                .filter(r -> matchesAmount(r, absAmount))
                .sorted(Comparator
                        .comparingInt((ApprovalRoute r) -> r.getApplicantRoleCondition() != null ? 0 : 1)
                        .thenComparingInt(r -> r.getOrganizationId() != null ? 0 : 1)
                        .thenComparing(this::bandWidth)
                        .thenComparing(Comparator.comparing(ApprovalRoute::getVersionNo).reversed()))
                .toList();

        if (matched.isEmpty()) {
            throw BusinessException.of("error.approval.noRouteMatch");
        }
        ApprovalRoute route = matched.get(0);

        List<ApprovalRouteStep> steps = approvalRouteStepMapper.selectList(
                new LambdaQueryWrapper<ApprovalRouteStep>()
                        .eq(ApprovalRouteStep::getRouteId, route.getId())
                        .orderByAsc(ApprovalRouteStep::getStepNo));
        if (steps.isEmpty()) {
            throw BusinessException.of("error.approval.approverUnresolved");
        }

        Map<Integer, List<ApprovalRouteStep>> byStep = steps.stream()
                .collect(Collectors.groupingBy(ApprovalRouteStep::getStepNo, java.util.LinkedHashMap::new,
                        Collectors.toList()));

        List<RouteStepGroup> stepGroups = new ArrayList<>();
        for (Map.Entry<Integer, List<ApprovalRouteStep>> entry : byStep.entrySet()) {
            List<RouteSlot> slots = new ArrayList<>();
            for (int slotIndex = 0; slotIndex < entry.getValue().size(); slotIndex++) {
                ApprovalRouteStep step = entry.getValue().get(slotIndex);
                List<Long> resolvedCandidates = resolveStepCandidates(step, applicantId, organizationId, asOf).stream()
                        .distinct().toList();
                if (resolvedCandidates.isEmpty()) {
                    throw BusinessException.of("error.approval.approverUnresolved");
                }
                slots.add(new RouteSlot(slotIndex,
                        step.getApproverType(), resolvedCandidates, 1));
            }
            List<Long> approverIds = slots.stream()
                    .flatMap(slot -> slot.candidateUserIds().stream())
                    .distinct()
                    .toList();
            Integer slaHours = entry.getValue().stream()
                    .map(ApprovalRouteStep::getSlaHours)
                    .filter(java.util.Objects::nonNull)
                    .findFirst().orElse(null);
            stepGroups.add(new RouteStepGroup(entry.getKey(), slaHours, approverIds, slots));
        }

        return new ResolvedRoute(route.getId(), route.getVersionNo(), route.getOrganizationId(), stepGroups);
    }

    private boolean matchesOrganization(ApprovalRoute route, Long organizationId) {
        return route.getOrganizationId() == null || route.getOrganizationId().equals(organizationId);
    }

    private boolean matchesApplicantRole(ApprovalRoute route, String applicantRole) {
        return route.getApplicantRoleCondition() == null
                || route.getApplicantRoleCondition().equals(applicantRole);
    }

    private boolean matchesAmount(ApprovalRoute route, BigDecimal absAmount) {
        if (absAmount == null) {
            // 金額なし申請は金額帯を持たないrouteへのみ流す（design §6.1）。
            return route.getMinAmount() == null && route.getMaxAmount() == null;
        }
        boolean minOk = route.getMinAmount() == null || absAmount.compareTo(route.getMinAmount()) >= 0;
        boolean maxOk = route.getMaxAmount() == null || absAmount.compareTo(route.getMaxAmount()) <= 0;
        return minOk && maxOk;
    }

    private BigDecimal bandWidth(ApprovalRoute route) {
        BigDecimal max = route.getMaxAmount() == null ? UNBOUNDED : route.getMaxAmount();
        BigDecimal min = route.getMinAmount() == null ? UNBOUNDED.negate() : route.getMinAmount();
        return max.subtract(min);
    }

    /** 職務分離(R1.4): 申請者自身をstepの承認候補から除外する。 */
    private List<Long> resolveStepCandidates(ApprovalRouteStep step, Long applicantId,
                                             Long organizationId, LocalDate asOf) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        List<Long> ids = switch (step.getApproverType()) {
            case "USER" -> {
                try {
                    yield activeUserIds(List.of(Long.valueOf(step.getApproverValue())));
                } catch (NumberFormatException e) {
                    yield List.of();
                }
            }
            case "ROLE" -> resolveRoleCandidates(step.getApproverValue(), applicantId,
                    organizationId, asOf);
            case "PERMISSION_GROUP" -> resolvePermissionGroup(step.getApproverValue());
            case "APPLICANT_MANAGER" -> activeUserIds(resolveApplicantManager(applicantId, asOf));
            case "ORGANIZATION_MANAGER" -> resolveResponsibilities("ORGANIZATION_MANAGER", organizationId, asOf);
            case "FINANCE_MANAGER" -> resolveResponsibilities("FINANCE_MANAGER", organizationId, asOf);
            default -> List.of();
        };
        return ids.stream().filter(id -> !id.equals(applicantId)).toList();
    }

    /**
     * ROLE型候補の解決。組織範囲で絞った結果（申請者本人を除く）が0人になる
     * マネージャーslotは、管理者（申請者を除く）へ回退させる（#743 reviewの仕様判断）。
     * マネージャーが対象組織にいない場合や、申請者が最上位組織の唯一のマネージャーの
     * 場合に申請自体が不能になるのを避けるためで、元の候補へは戻さない
     * （別組織マネージャーが承認できる#743の穴が再び開くため）。
     * 管理者もいなければ空のまま返し、呼出側でapproverUnresolvedになる。
     * マネージャー以外のROLEは設定不備として従来どおり空を返す。
     */
    private List<Long> resolveRoleCandidates(String role, Long applicantId,
                                             Long organizationId, LocalDate asOf) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        List<Long> candidateIds = sysUserMapper.selectActiveByRoleAndTenant(role, tenantId)
                .stream().map(SysUser::getId).toList();
        List<Long> scoped = filterRoleCandidatesByOrganizationScope(
                candidateIds, role, applicantId, organizationId, asOf).stream()
                .filter(id -> !id.equals(applicantId)).toList();
        if (!scoped.isEmpty() || !"マネージャー".equals(role)) {
            return scoped;
        }
        return sysUserMapper.selectActiveByRoleAndTenant("管理者", tenantId)
                .stream().map(SysUser::getId)
                .filter(id -> !id.equals(applicantId)).toList();
    }

    /**
     * ROLE型承認者には組織範囲を掛ける（#743の仕様判断）。
     * 別組織のマネージャーは承認候補に入らず、受信箱・詳細・承認のいずれにも出ない。
     * 全社範囲の承認者（管理者・組織範囲を受けないロール・範囲無効時）は従来どおり。
     * 対象組織も申請者の所属も分からない申請（全社共通の申請等）は絞り込まない。
     * 明示指定の承認者（USER / APPLICANT_MANAGER / ORGANIZATION_MANAGER等）は対象外。
     */
    private List<Long> filterRoleCandidatesByOrganizationScope(List<Long> candidateIds, String role,
                                                               Long applicantId, Long organizationId,
                                                               LocalDate asOf) {
        if (organizationScopeService == null || candidateIds.isEmpty()
                || organizationScopeService.hasFullAccessFor(role)) {
            return candidateIds;
        }
        java.util.Set<Long> targetOrganizationIds = new java.util.HashSet<>();
        if (organizationId != null) {
            targetOrganizationIds.add(organizationId);
        } else if (applicantId != null) {
            userOrganizationMapper.selectList(new LambdaQueryWrapper<UserOrganization>()
                            .eq(UserOrganization::getTenantId,
                                    AccountingTenantContextHolder.requireTenantContext())
                            .eq(UserOrganization::getUserId, applicantId)
                            .le(UserOrganization::getValidFrom, asOf)
                            .and(w -> w.isNull(UserOrganization::getValidTo)
                                    .or().ge(UserOrganization::getValidTo, asOf)))
                    .forEach(row -> {
                        if (row.getOrganizationId() != null) {
                            targetOrganizationIds.add(row.getOrganizationId());
                        }
                    });
        }
        if (targetOrganizationIds.isEmpty()) {
            return candidateIds;
        }
        // 候補者ごとの組織範囲照会（所属＋組織ツリー展開＋直属）はN+1になるため一括で引く。
        Map<Long, java.util.Set<Long>> directUserIdsByCandidate =
                organizationScopeService.allowedDirectUserIdsForUsers(candidateIds, role, asOf);
        Map<Long, java.util.Set<Long>> organizationIdsByCandidate =
                organizationScopeService.allowedOrganizationIdsForUsers(candidateIds, role, asOf);
        return candidateIds.stream()
                .filter(candidateId -> (applicantId != null
                        && directUserIdsByCandidate.getOrDefault(candidateId, java.util.Set.of())
                                .contains(applicantId))
                        || organizationIdsByCandidate.getOrDefault(candidateId, java.util.Set.of())
                                .stream().anyMatch(targetOrganizationIds::contains))
                .toList();
    }

    private List<Long> resolvePermissionGroup(String groupKey) {
        if (groupKey == null || groupKey.isBlank()) {
            return List.of();
        }
        return userPermissionGroupMapper.selectActiveUserIdsByGroupKey(
                AccountingTenantContextHolder.requireTenantContext(), groupKey.trim());
    }

    private List<Long> resolveResponsibilities(String responsibilityType, Long organizationId, LocalDate asOf) {
        if ("ORGANIZATION_MANAGER".equals(responsibilityType) && organizationId == null) {
            return List.of();
        }
        LambdaQueryWrapper<ApprovalResponsibility> query = new LambdaQueryWrapper<ApprovalResponsibility>()
                .in(ApprovalResponsibility::getTenantId,
                        routeTenantValues(AccountingTenantContextHolder.requireTenantContext()))
                .eq(ApprovalResponsibility::getResponsibilityType, responsibilityType)
                .eq(ApprovalResponsibility::getActiveFlag, 1)
                .le(ApprovalResponsibility::getValidFrom, asOf)
                .and(w -> w.isNull(ApprovalResponsibility::getValidTo)
                        .or().ge(ApprovalResponsibility::getValidTo, asOf));
        if ("ORGANIZATION_MANAGER".equals(responsibilityType)) {
            query.eq(ApprovalResponsibility::getOrganizationId, organizationId);
        } else if (organizationId == null) {
            query.isNull(ApprovalResponsibility::getOrganizationId);
        } else {
            query.and(w -> w.isNull(ApprovalResponsibility::getOrganizationId)
                    .or().eq(ApprovalResponsibility::getOrganizationId, organizationId));
        }
        return activeUserIds(approvalResponsibilityMapper.selectList(query).stream()
                .map(ApprovalResponsibility::getUserId).toList());
    }

    private List<Long> resolveApplicantManager(Long applicantId, LocalDate asOf) {
        List<UserOrganization> rows = userOrganizationMapper.selectList(
                new LambdaQueryWrapper<UserOrganization>()
                        .eq(UserOrganization::getTenantId, AccountingTenantContextHolder.requireTenantContext())
                        .eq(UserOrganization::getUserId, applicantId)
                        .eq(UserOrganization::getPrimaryFlag, 1)
                        .le(UserOrganization::getValidFrom, asOf)
                        .and(w -> w.isNull(UserOrganization::getValidTo).or().ge(UserOrganization::getValidTo, asOf)));
        return rows.stream()
                .map(UserOrganization::getManagerUserId)
                .filter(Objects::nonNull)
                .toList();
    }

    /** 固定userや申請者上長も、存在しない/無効なuserを承認候補として残さない。 */
    private List<Long> activeUserIds(List<Long> candidateIds) {
        return candidateIds.stream()
                .map(id -> sysUserMapper.selectByIdAndTenant(
                        id, AccountingTenantContextHolder.requireTenantContext()))
                .filter(Objects::nonNull)
                .filter(user -> Objects.equals(user.getStatus(), 1))
                .map(SysUser::getId)
                .toList();
    }

    private List<String> routeTenantValues(String tenantId) {
        if ("default".equals(tenantId)) {
            return List.of("default", "1");
        }
        if ("1".equals(tenantId)) {
            return List.of("1", "default");
        }
        return List.of(tenantId);
    }
}
