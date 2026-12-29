package com.ses.service.security.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.support.SFunction;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.entity.OrganizationRelationHistory;
import com.ses.entity.OrganizationUnit;
import com.ses.entity.Proposal;
import com.ses.entity.UserOrganization;
import com.ses.mapper.OrganizationUnitMapper;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.EngineerAccountLinkMapper;
import com.ses.mapper.InvoiceMapper;
import com.ses.mapper.OrganizationRelationHistoryMapper;
import com.ses.mapper.UserOrganizationMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.OrganizationService;
import com.ses.service.security.DataScopeService;
import com.ses.service.security.OrganizationRelationResolver;
import com.ses.service.security.OrganizationScopeService;
import com.ses.service.security.ReportScopeContext;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 組織スコープの実装。組織ID条件はSQL wrapperへ追加し、画面後処理では絞り込まない。
 *
 * <p><b>シングルトンである理由</b>: 本サービスは{@code WorkRecordService#approve}のような
 * 業務サービスから呼ばれる。業務サービスはHTTPリクエスト以外（バッチ、{@code @Async}、
 * テストのワーカースレッド）からも実行されるため、{@code @RequestScope}にすると
 * {@code ScopeNotActiveException}（No thread-bound request found）で承認そのものが落ちる。
 * キャッシュはリクエスト属性へ退避し、リクエスト外では都度算出する（下記{@code cache()}）。
 */
@Service
@RequiredArgsConstructor
public class OrganizationScopeServiceImpl implements OrganizationScopeService {

    private static final String ROLE_ADMIN = "管理者";
    private static final String ROLE_MANAGER = "マネージャー";

    private final OrganizationUnitMapper organizationUnitMapper;
    private final EngineerAccountLinkMapper engineerAccountLinkMapper;
    private final ContractMapper contractMapper;
    private final com.ses.mapper.ProposalMapper proposalMapper;
    private final InvoiceMapper invoiceMapper;
    private final UserOrganizationMapper userOrganizationMapper;
    private final SysUserMapper sysUserMapper;
    private final OrganizationRelationHistoryMapper relationHistoryMapper;
    /**
     * {@code OrganizationServiceImpl} は上長のscope検査で本サービスを参照するため、
     * 双方をシングルトンにすると循環参照になる。遅延解決して循環を断つ。
     */
    private final ObjectProvider<OrganizationService> organizationServiceProvider;
    private final ObjectProvider<DataScopeService> dataScopeServiceProvider;

    /** 登録者による顧客の閲覧範囲（#1599）。既存の組み立て（単体テスト）を変えないため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.CustomerMapper customerMapper;

    /** 既存DBの所属backfill完了前はscopeを公開しないための明示的な rollout gate。 */
    @Value("${organization.scope.enabled:false}")
    private boolean organizationScopeEnabled;

    /** リクエスト属性へ退避するキャッシュの格納キー。 */
    private static final String CACHE_ATTRIBUTE = OrganizationScopeServiceImpl.class.getName() + ".CACHE";

    /**
     * 組織階層によるscopeを受けないか。
     *
     * <p>R3.1の三分岐をここで表現する。管理者は全件。部門責任者(マネージャー)だけが
     * 「自組織と子組織」へ絞られる。営業/HR/要員などの一般ユーザーは<b>既存のrole・DataScopeの範囲</b>が
     * 唯一の母集団であり、組織scopeで<b>さらに狭めない</b>。
     *
     * <p>組織で追加的に絞ると、営業部に所属する営業が技術部所属の要員の契約を担当している
     * 通常の運用で積集合が空になり、自分の担当データすら見えなくなる。
     * これはR3.1が意図した挙動ではないため、業務データへの組織scopeは部門責任者に限定する。
     */
    @Override
    public boolean hasFullAccess() {
        com.ses.dto.report.ReportScopeSnapshot savedScope = ReportScopeContext.current();
        if (savedScope != null) {
            return savedScope.isCompanyWide();
        }
        if (!organizationScopeEnabled) {
            return true;
        }
        String role = SecurityUtils.currentRole();
        if (ROLE_ADMIN.equals(role)) {
            return true;
        }
        return !ROLE_MANAGER.equals(role);
    }

    @Override
    public Set<Long> allowedOrganizationIds(LocalDate asOf) {
        com.ses.dto.report.ReportScopeSnapshot savedScope = ReportScopeContext.current();
        if (savedScope != null) {
            return savedScope.isCompanyWide() ? Collections.emptySet()
                    : savedScope.getOrganizationIds() == null ? Set.of()
                    : Set.copyOf(savedScope.getOrganizationIds());
        }
        LocalDate date = asOf == null ? LocalDate.now() : asOf;
        if (hasFullAccess()) {
            // 空集合は「制限なし」ではなく「組織条件を付けない」を意味する。
            // 呼び出し側は必ず hasFullAccess() を先に見ること。
            return Collections.emptySet();
        }
        Long userId = resolveCurrentUserId();
        String role = SecurityUtils.currentRole();
        if (userId == null || role == null) {
            return Collections.emptySet();
        }

        List<UserOrganization> assignments = activeAssignments(userId, date);
        List<UserOrganization> managedAssignments = ROLE_MANAGER.equals(role)
                ? userOrganizationMapper.selectActiveByManagerUserId(userId, date)
                : List.of();
        List<UserOrganization> cacheAssignments = new java.util.ArrayList<>(assignments);
        cacheAssignments.addAll(managedAssignments);
        LocalDateTime version = cacheAssignments.stream()
                .map(UserOrganization::getUpdatedAt)
                .filter(Objects::nonNull)
                .max(LocalDateTime::compareTo)
                .orElse(LocalDateTime.MIN);
        ScopeCacheKey key = new ScopeCacheKey(null, userId, role, date, version);
        ScopeCache cache = cache();
        if (cache != null && key.equals(cache.key) && cache.ids != null) {
            return cache.ids;
        }

        Set<Long> result = new HashSet<>();
        for (UserOrganization assignment : assignments) {
            if (assignment.getOrganizationId() == null) {
                continue;
            }
            // ここへ来るのは部門責任者(マネージャー)だけ。主所属の組織とその子孫が閲覧範囲になる。
            if (Integer.valueOf(1).equals(assignment.getPrimaryFlag())) {
                result.addAll(organizationServiceProvider.getObject()
                        .descendantIds(assignment.getOrganizationId(), date));
            }
        }
        Set<Long> resolved = Collections.unmodifiableSet(result);
        if (cache != null) {
            cache.key = key;
            cache.ids = resolved;
        }
        return resolved;
    }

    /**
     * リクエストスコープのキャッシュ置き場を返す。リクエスト外（バッチ・{@code @Async}・
     * ワーカースレッド）では{@code null}を返し、キャッシュせず毎回算出する。
     *
     * <p>スレッドローカルにしないのは、Tomcatのワーカースレッドが使い回されるため、
     * リクエスト境界で捨てないと別ユーザーへ許可組織が漏れる／古い権限が残るからである。
     */
    private ScopeCache cache() {
        org.springframework.web.context.request.RequestAttributes attributes =
                org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        if (attributes == null) {
            return null;
        }
        Object existing = attributes.getAttribute(CACHE_ATTRIBUTE,
                org.springframework.web.context.request.RequestAttributes.SCOPE_REQUEST);
        if (existing instanceof ScopeCache scopeCache) {
            return scopeCache;
        }
        ScopeCache created = new ScopeCache();
        attributes.setAttribute(CACHE_ATTRIBUTE, created,
                org.springframework.web.context.request.RequestAttributes.SCOPE_REQUEST);
        return created;
    }

    private static final class ScopeCache {
        private ScopeCacheKey key;
        private Set<Long> ids;
    }

    @Override
    public Set<Long> allowedDirectUserIds(LocalDate asOf) {
        com.ses.dto.report.ReportScopeSnapshot savedScope = ReportScopeContext.current();
        if (savedScope != null) {
            return savedScope.isCompanyWide() ? Set.of()
                    : savedScope.getDirectUserIds() == null ? Set.of()
                    : Set.copyOf(savedScope.getDirectUserIds());
        }
        if (!ROLE_MANAGER.equals(SecurityUtils.currentRole()) || resolveCurrentUserId() == null) {
            return Set.of();
        }
        LocalDate date = asOf == null ? LocalDate.now() : asOf;
        return userOrganizationMapper.selectActiveByManagerUserId(resolveCurrentUserId(), date)
                .stream().map(UserOrganization::getUserId).filter(Objects::nonNull).collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    @Override
    public Set<Long> allowedEngineerIds(LocalDate asOf) {
        com.ses.dto.report.ReportScopeSnapshot savedScope = ReportScopeContext.current();
        if (savedScope != null) {
            return savedScope.isCompanyWide() ? Set.of()
                    : savedScope.getEngineerIds() == null ? Set.of()
                    : Set.copyOf(savedScope.getEngineerIds());
        }
        if (hasFullAccess()) {
            return Set.of();
        }
        return Set.copyOf(engineerAccountLinkMapper.selectEngineerIdsByOrganizationScope(
                com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext(),
                new java.util.ArrayList<>(allowedOrganizationIds(asOf)),
                new java.util.ArrayList<>(allowedDirectUserIds(asOf)),
                asOf == null ? LocalDate.now() : asOf));
    }

    // ===== NF01 明示actor版（細粒度epoch計画 §4.1） =====
    // SecurityContext・ReportScopeContext（保存済みscope）・request属性のcacheを読まず、DBの現在値から毎回算出する。
    // 判定規則は上の hasFullAccess / allowedOrganizationIds / allowedDirectUserIds / allowedEngineerIds と同じ。

    @Override
    public boolean hasFullAccessFor(String role) {
        if (!organizationScopeEnabled) {
            return true;
        }
        if (ROLE_ADMIN.equals(role)) {
            return true;
        }
        return !ROLE_MANAGER.equals(role);
    }

    @Override
    public Set<Long> allowedOrganizationIdsFor(Long userId, String role, LocalDate asOf) {
        LocalDate date = asOf == null ? LocalDate.now() : asOf;
        if (hasFullAccessFor(role) || userId == null || role == null) {
            return Collections.emptySet();
        }
        Set<Long> result = new HashSet<>();
        for (UserOrganization assignment : activeAssignments(userId, date)) {
            if (assignment.getOrganizationId() != null && Integer.valueOf(1).equals(assignment.getPrimaryFlag())) {
                result.addAll(organizationServiceProvider.getObject()
                        .descendantIds(assignment.getOrganizationId(), date));
            }
        }
        return Collections.unmodifiableSet(result);
    }

    @Override
    public Set<Long> allowedDirectUserIdsFor(Long userId, String role, LocalDate asOf) {
        if (!ROLE_MANAGER.equals(role) || userId == null) {
            return Set.of();
        }
        LocalDate date = asOf == null ? LocalDate.now() : asOf;
        return userOrganizationMapper.selectActiveByManagerUserId(userId, date)
                .stream().map(UserOrganization::getUserId).filter(Objects::nonNull)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    @Override
    public boolean isAllowedUserFor(Long userId, String role, Long targetUserId, LocalDate asOf) {
        if (hasFullAccessFor(role)) {
            return true;
        }
        if (userId == null || targetUserId == null) {
            return false;
        }
        LocalDate date = asOf == null ? LocalDate.now() : asOf;
        if (allowedDirectUserIdsFor(userId, role, date).contains(targetUserId)) {
            return true;
        }
        Set<Long> allowedOrganizationIds = allowedOrganizationIdsFor(userId, role, date);
        return activeAssignments(targetUserId, date).stream()
                .map(UserOrganization::getOrganizationId)
                .filter(Objects::nonNull)
                .anyMatch(allowedOrganizationIds::contains);
    }

    @Override
    public java.util.Map<Long, Set<Long>> allowedOrganizationIdsForUsers(
            Collection<Long> userIds, String role, LocalDate asOf) {
        java.util.Map<Long, Set<Long>> result = new java.util.LinkedHashMap<>();
        List<Long> ids = userIds == null ? List.of() : userIds.stream()
                .filter(Objects::nonNull).distinct().toList();
        ids.forEach(id -> result.put(id, new HashSet<>()));
        LocalDate date = asOf == null ? LocalDate.now() : asOf;
        if (ids.isEmpty() || hasFullAccessFor(role) || role == null) {
            return result;
        }
        // 所属は1回の照会でまとめて取り、子孫展開は主所属組織ごとに1回だけ行う
        // （候補者ごとに組織ツリー全体を読み直すN+1の回避。#743 review）。
        java.util.Map<Long, Set<Long>> descendantsByOrganization = new java.util.HashMap<>();
        userOrganizationMapper.selectList(new LambdaQueryWrapper<UserOrganization>()
                        .in(UserOrganization::getUserId, ids)
                        .le(UserOrganization::getValidFrom, date)
                        .and(w -> w.isNull(UserOrganization::getValidTo)
                                .or().ge(UserOrganization::getValidTo, date)))
                .forEach(assignment -> {
                    if (assignment.getOrganizationId() == null
                            || !Integer.valueOf(1).equals(assignment.getPrimaryFlag())
                            || !result.containsKey(assignment.getUserId())) {
                        return;
                    }
                    result.get(assignment.getUserId()).addAll(descendantsByOrganization
                            .computeIfAbsent(assignment.getOrganizationId(), organizationId ->
                                    new HashSet<>(organizationServiceProvider.getObject()
                                            .descendantIds(organizationId, date))));
                });
        result.replaceAll((id, organizations) -> Collections.unmodifiableSet(organizations));
        return result;
    }

    @Override
    public java.util.Map<Long, Set<Long>> allowedDirectUserIdsForUsers(
            Collection<Long> userIds, String role, LocalDate asOf) {
        java.util.Map<Long, Set<Long>> result = new java.util.LinkedHashMap<>();
        List<Long> ids = userIds == null ? List.of() : userIds.stream()
                .filter(Objects::nonNull).distinct().toList();
        ids.forEach(id -> result.put(id, new HashSet<>()));
        if (ids.isEmpty() || !ROLE_MANAGER.equals(role)) {
            return result;
        }
        LocalDate date = asOf == null ? LocalDate.now() : asOf;
        userOrganizationMapper.selectList(new LambdaQueryWrapper<UserOrganization>()
                        .in(UserOrganization::getManagerUserId, ids)
                        .le(UserOrganization::getValidFrom, date)
                        .and(w -> w.isNull(UserOrganization::getValidTo)
                                .or().ge(UserOrganization::getValidTo, date)))
                .forEach(assignment -> {
                    if (assignment.getUserId() != null
                            && result.containsKey(assignment.getManagerUserId())) {
                        result.get(assignment.getManagerUserId()).add(assignment.getUserId());
                    }
                });
        result.replaceAll((id, users) -> Collections.unmodifiableSet(users));
        return result;
    }

    @Override
    public Set<Long> allowedEngineerIdsFor(String tenantId, Long userId, String role, LocalDate asOf) {
        if (hasFullAccessFor(role)) {
            return Set.of();
        }
        if (tenantId == null || tenantId.isBlank()) {
            // tenantを推測しない（requireTenantContextと同じくfail-closed。空集合 = 該当なし）。
            return Set.of();
        }
        LocalDate date = asOf == null ? LocalDate.now() : asOf;
        return Set.copyOf(engineerAccountLinkMapper.selectEngineerIdsByOrganizationScope(
                tenantId.trim(),
                new java.util.ArrayList<>(allowedOrganizationIdsFor(userId, role, date)),
                new java.util.ArrayList<>(allowedDirectUserIdsFor(userId, role, date)),
                date));
    }

    @Override
    public Set<Long> allowedContractIds(LocalDate asOf) {
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        com.ses.dto.report.ReportScopeSnapshot savedScope = ReportScopeContext.current();
        if (savedScope != null) {
            return savedScope.isCompanyWide() ? Set.of()
                    : savedScope.getContractIds() == null ? Set.of()
                    : Set.copyOf(savedScope.getContractIds());
        }
        if (hasFullAccess()) {
            return Set.of();
        }
        return Set.copyOf(contractMapper.selectContractIdsByOrganizationScope(
                new java.util.ArrayList<>(allowedOrganizationIds(asOf)),
                new java.util.ArrayList<>(allowedDirectUserIds(asOf)),
                asOf == null ? LocalDate.now() : asOf, tenantId));
    }

    @Override
    public Set<Long> allowedInvoiceIds(LocalDate asOf) {
        com.ses.dto.report.ReportScopeSnapshot savedScope = ReportScopeContext.current();
        if (savedScope != null) {
            return savedScope.isCompanyWide() ? Set.of()
                    : savedScope.getInvoiceIds() == null ? Set.of()
                    : Set.copyOf(savedScope.getInvoiceIds());
        }
        if (hasFullAccess()) {
            return Set.of();
        }
        return Set.copyOf(invoiceMapper.selectInvoiceIdsByOrganizationScope(
                new java.util.ArrayList<>(allowedOrganizationIds(asOf)),
                new java.util.ArrayList<>(allowedDirectUserIds(asOf)),
                asOf == null ? LocalDate.now() : asOf));
    }

    @Override
    public Set<Long> allowedCustomerIds(LocalDate asOf) {
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        if (hasFullAccess()) {
            return Set.of();
        }
        Set<Long> result = new HashSet<>(ownCreatedCustomerIds(tenantId));
        Set<Long> contractIds = allowedContractIds(asOf);
        if (!contractIds.isEmpty()) {
            result.addAll(contractMapper.selectCustomerIdsByContractIds(new java.util.ArrayList<>(contractIds), tenantId));
        }
        return Set.copyOf(result);
    }

    /**
     * 自分で登録した顧客（#1599）。登録直後は契約が無く、契約からたどるだけでは本人にも見えない。
     * 保存済みの範囲で動く帳票（{@link ReportScopeContext}）は登録者で広げない。
     */
    private Collection<Long> ownCreatedCustomerIds(String tenantId) {
        Long userId = resolveCurrentUserId();
        if (customerMapper == null || userId == null || ReportScopeContext.current() != null) {
            return List.of();
        }
        List<Long> ids = customerMapper.selectIdsCreatedBy(userId, tenantId);
        return ids == null ? List.of() : ids.stream().filter(Objects::nonNull).toList();
    }

    @Override
    public Set<Long> allowedProjectIds(LocalDate asOf) {
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        if (hasFullAccess()) {
            return Set.of();
        }
        Set<Long> contractIds = allowedContractIds(asOf);
        if (contractIds.isEmpty()) {
            return Set.of();
        }
        return Set.copyOf(contractMapper.selectProjectIdsByContractIds(new java.util.ArrayList<>(contractIds), tenantId));
    }

    @Override
    public Set<Long> allowedProposalIds(LocalDate asOf) {
        if (hasFullAccess()) {
            return Set.of();
        }
        Set<Long> engineerIds = allowedEngineerIds(asOf);
        Set<Long> projectIds = allowedProjectIds(asOf);
        if (engineerIds.isEmpty() && projectIds.isEmpty()) {
            return Set.of();
        }
        LambdaQueryWrapper<Proposal> query = new LambdaQueryWrapper<Proposal>()
                .select(Proposal::getId)
                .and(w -> {
                    if (!engineerIds.isEmpty()) {
                        w.in(Proposal::getEngineerId, engineerIds);
                    }
                    if (!projectIds.isEmpty()) {
                        if (!engineerIds.isEmpty()) {
                            w.or();
                        }
                        w.in(Proposal::getProjectId, projectIds);
                    }
                });
        return proposalMapper.selectList(query).stream()
                .map(Proposal::getId)
                .filter(Objects::nonNull)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    @Override
    public Set<Long> allowedUserIds(LocalDate asOf) {
        if (hasFullAccess()) return Set.of();
        LocalDate date = asOf == null ? LocalDate.now() : asOf;
        Set<Long> organizationIds = allowedOrganizationIds(date);
        Set<Long> result = new HashSet<>(allowedDirectUserIds(date));
        if (!organizationIds.isEmpty()) {
            result.addAll(userOrganizationMapper.selectList(new LambdaQueryWrapper<UserOrganization>()
                    .select(UserOrganization::getUserId)
                    .in(UserOrganization::getOrganizationId, organizationIds)
                    .le(UserOrganization::getValidFrom, date)
                    .and(w -> w.isNull(UserOrganization::getValidTo).or().ge(UserOrganization::getValidTo, date)))
                    .stream().map(UserOrganization::getUserId).filter(Objects::nonNull).toList());
        }
        return Set.copyOf(result);
    }

    @Override
    public boolean isAllowedUser(Long targetUserId, LocalDate asOf) {
        if (hasFullAccess()) {
            return true;
        }
        if (targetUserId == null || resolveCurrentUserId() == null) {
            return false;
        }
        LocalDate date = asOf == null ? LocalDate.now() : asOf;
        if (ROLE_MANAGER.equals(SecurityUtils.currentRole())
                && allowedDirectUserIds(date).contains(targetUserId)) {
            return true;
        }
        for (UserOrganization assignment : activeAssignments(targetUserId, date)) {
            if (assignment.getOrganizationId() != null
                    && allowedOrganizationIds(date).contains(assignment.getOrganizationId())) {
                return true;
            }
        }
        return false;
    }

    @Override
    public List<OrganizationUnit> listVisibleOrganizations(Long legalEntityId, LocalDate asOf) {
        return visibleOrganizationsAsOf(legalEntityId, asOf, false);
    }

    @Override
    public List<OrganizationUnit> listVisibleOrganizations(Long legalEntityId, LocalDate asOf,
                                                           boolean includeInactive) {
        return visibleOrganizationsAsOf(legalEntityId, asOf, includeInactive);
    }

    @Override
    public long countVisibleOrganizations(Long legalEntityId, LocalDate asOf) {
        return visibleOrganizationsAsOf(legalEntityId, asOf, false).size();
    }

    @Override
    public List<OrganizationUnit> exportVisibleOrganizations(Long legalEntityId, LocalDate asOf) {
        // exportも同じ母集団を使う。画面一覧を取得してから絞り込まない。
        return visibleOrganizationsAsOf(legalEntityId, asOf, false);
    }

    /**
     * asOf時点で「有効」な組織を、scope∩法人条件のSQL母集団から解決する。
     *
     * <p>{@code m_organization_unit.status/parent_id}は現在値しか持たないため、
     * SQL条件へ直接{@code status = '有効'}を積むと統合・無効化の前後で過去日照会の
     * 結果が変わってしまう（第十三次Review P1-1）。組織自体の有効期間
     * （{@code valid_from}/{@code valid_to}）と法人・scope条件はSQLへ渡し、
     * 状態と親IDだけは{@link OrganizationRelationResolver}でasOf解決する
     * （{@link com.ses.service.impl.OrganizationServiceImpl#listTree}と同じ規則）。
     *
     * <p>{@code includeInactive} は組織管理画面専用（#304）。無効化した組織を一覧に残して
     * 有効化に戻せるようにする。部門責任者のscopeも無効な子孫まで広げるが、通常の
     * データ参照（{@link #allowedOrganizationIds}）の母集団は変えない。
     */
    private List<OrganizationUnit> visibleOrganizationsAsOf(Long legalEntityId, LocalDate asOf,
                                                            boolean includeInactive) {
        LocalDate date = asOf == null ? LocalDate.now() : asOf;
        LambdaQueryWrapper<OrganizationUnit> query = new LambdaQueryWrapper<OrganizationUnit>()
                .eq(legalEntityId != null, OrganizationUnit::getLegalEntityId, legalEntityId)
                .le(OrganizationUnit::getValidFrom, date)
                .and(w -> w.isNull(OrganizationUnit::getValidTo)
                        .or().ge(OrganizationUnit::getValidTo, date))
                .orderByAsc(OrganizationUnit::getParentId)
                .orderByAsc(OrganizationUnit::getCode);
        if (includeInactive && !hasFullAccess()) {
            Set<Long> ids = allowedOrganizationIdsIncludingInactive(date);
            if (ids.isEmpty()) {
                query.eq(OrganizationUnit::getId, -1L);
            } else {
                query.in(OrganizationUnit::getId, ids);
            }
        } else {
            applyOrganizationScope(query, OrganizationUnit::getId, date);
        }
        java.util.Map<Long, OrganizationRelationHistory> relations =
                OrganizationRelationResolver.asOfMap(relationHistoryMapper, date);
        return organizationUnitMapper.selectList(query).stream()
                .filter(unit -> includeInactive
                        || "有効".equals(OrganizationRelationResolver.status(relations, unit)))
                .peek(unit -> {
                    unit.setParentId(OrganizationRelationResolver.parentId(relations, unit));
                    // 状態もasOf時点で解決する。現在値のままだと、過去日では有効だった
                    // 組織が「無効」表示になり、有効化ボタンまで出てしまう。
                    unit.setStatus(OrganizationRelationResolver.status(relations, unit));
                })
                .toList();
    }

    /**
     * 自組織配下の無効な組織も含めた許可ID（組織管理専用。#304）。
     * 保存済みscope（レポート）の中では広げない。
     */
    private Set<Long> allowedOrganizationIdsIncludingInactive(LocalDate date) {
        if (ReportScopeContext.current() != null) {
            return allowedOrganizationIds(date);
        }
        Long userId = resolveCurrentUserId();
        if (userId == null || !ROLE_MANAGER.equals(SecurityUtils.currentRole())) {
            return allowedOrganizationIds(date);
        }
        Set<Long> result = new HashSet<>();
        for (UserOrganization assignment : activeAssignments(userId, date)) {
            if (assignment.getOrganizationId() != null
                    && Integer.valueOf(1).equals(assignment.getPrimaryFlag())) {
                result.addAll(organizationServiceProvider.getObject()
                        .descendantIds(assignment.getOrganizationId(), date, true));
            }
        }
        return result;
    }

    @Override
    public void assertAllowedOrganizationIncludingInactive(Long organizationId) {
        if (organizationId == null || (!hasFullAccess()
                && !allowedOrganizationIdsIncludingInactive(LocalDate.now()).contains(organizationId))) {
            throw BusinessException.of(404, "error.organization.scope.notFound");
        }
    }

    @Override
    public <T> LambdaQueryWrapper<T> applyOrganizationScope(LambdaQueryWrapper<T> query,
                                                              SFunction<T, ?> organizationColumn,
                                                              LocalDate asOf) {
        if (hasFullAccess()) {
            return query;
        }
        Set<Long> ids = allowedOrganizationIds(asOf);
        if (ids.isEmpty()) {
            // ID列に存在しない値を入れ、SQL側で0件にする。取得後filterは行わない。
            return query.eq(organizationColumn, -1L);
        }
        return query.in(organizationColumn, ids);
    }

    @Override
    public Set<Long> intersectWithDataScope(Collection<Long> organizationIds,
                                             Collection<Long> dataScopeIds) {
        Set<Long> orgIds = organizationIds == null ? Set.of() : new HashSet<>(organizationIds);
        DataScopeService dataScope = dataScopeServiceProvider.getIfAvailable();
        if (dataScope == null || !dataScope.isScoped()) {
            return Collections.unmodifiableSet(orgIds);
        }
        if (dataScopeIds == null) {
            return Set.of();
        }
        orgIds.retainAll(dataScopeIds);
        return Collections.unmodifiableSet(orgIds);
    }

    @Override
    public void assertAllowedOrganization(Long organizationId, LocalDate asOf) {
        if (organizationId == null || (!hasFullAccess()
                && !allowedOrganizationIds(asOf).contains(organizationId))) {
            throw BusinessException.of(404, "error.organization.scope.notFound");
        }
    }

    private List<UserOrganization> activeAssignments(Long userId, LocalDate asOf) {
        return userOrganizationMapper.selectList(new LambdaQueryWrapper<UserOrganization>()
                .eq(UserOrganization::getUserId, userId)
                .le(UserOrganization::getValidFrom, asOf)
                .and(w -> w.isNull(UserOrganization::getValidTo)
                        .or().ge(UserOrganization::getValidTo, asOf))
                .orderByAsc(UserOrganization::getId));
    }

    private Long resolveCurrentUserId() {
        Long userId = SecurityUtils.currentUserId();
        if (userId != null || sysUserMapper == null) {
            return userId;
        }
        String username = SecurityUtils.currentUsername();
        if (username == null) {
            return null;
        }
        com.ses.entity.SysUser user = sysUserMapper.selectByUsername(username);
        return user == null ? null : user.getId();
    }

    private record ScopeCacheKey(Long tenantId, Long userId, String role,
                                 LocalDate asOf, LocalDateTime version) {
    }
}
