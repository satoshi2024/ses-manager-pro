package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.ses.dto.accounting.ManagementAccountingContractRow;
import com.ses.dto.accounting.ManagementAccountingSummaryDto;
import com.ses.entity.Contract;
import com.ses.entity.ManagementBudget;
import com.ses.entity.MonthlyAccountingDimension;
import com.ses.entity.OrganizationUnit;
import com.ses.entity.WorkRecord;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.ManagementBudgetMapper;
import com.ses.mapper.MonthlyAccountingDimensionMapper;
import com.ses.mapper.WorkRecordMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.dto.accounting.AccountingWaitCostRow;
import com.ses.service.ManagementAccountingService;
import com.ses.service.ai.copilot.CopilotExecutionContext;
import com.ses.service.ai.copilot.scope.EffectiveScopeSnapshot;
import com.ses.service.billing.MonthlyRevenueCalcService;
import com.ses.service.security.OrganizationScopeService;
import com.ses.service.security.DataScopeService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 確定実績はsnapshotを先にscopeし、予測契約だけ月初所属をfallbackにする。
 * 月次締め前でsnapshotがまだ無い確定実績は、予測契約の月初所属で計上する（#233）。
 * snapshotが存在するのにscope外で不可視な実績は、旧所属の実績を現在所属へ
 * 再表示しないため、従来どおり予測からも外す。
 */
@Service
@RequiredArgsConstructor
public class ManagementAccountingServiceImpl implements ManagementAccountingService {

    private final ContractMapper contractMapper;
    private final WorkRecordMapper workRecordMapper;
    private final MonthlyAccountingDimensionMapper dimensionMapper;
    private final ManagementBudgetMapper budgetMapper;
    private final MonthlyRevenueCalcService monthlyRevenueCalcService;
    private final OrganizationScopeService organizationScopeService;
    private final com.ses.service.OrganizationService organizationService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private DataScopeService dataScopeService;

    /** 名称解決用。既存テストスライス互換のため任意注入（未注入時はIDのみ返す）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.CostCenterMapper costCenterMapper;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.CustomerMapper customerMapper;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.ProjectMapper projectMapper;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.SysUserMapper sysUserMapper;

    /**
     * 待機原価の集計に使う。
     *
     * <p>任意注入(field)にすると、コンストラクタ注入を行う{@code @InjectMocks}のような経路で
     * nullのまま残り、待機原価のscope条件がテストで一度も評価されない。
     * 必須の依存として明示する。
     */
    private final EngineerMapper engineerMapper;

    @Override
    public ManagementAccountingSummaryDto summary(String month) {
        return summary(month, null, null, null, null, null, null);
    }

    @Override
    public ManagementAccountingSummaryDto summary(String month, CopilotExecutionContext context) {
        EffectiveScopeSnapshot snapshot = requireSnapshot(context);
        return summaryInternal(month, snapshot.legalEntityId(), null, null, null, null, null,
                snapshot.asOf(), snapshot);
    }

    @Override
    public ManagementAccountingSummaryDto summary(String month, Long legalEntityId, Long organizationId,
                                                  Long costCenterId, Long customerId, Long projectId,
                                                  Long salesUserId) {
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        YearMonth yearMonth = com.ses.common.util.DateUtils.parseYearMonth(month);
        return summaryInternal(month, legalEntityId, organizationId, costCenterId, customerId, projectId,
                salesUserId, yearMonth.atDay(1));
    }

    private ManagementAccountingSummaryDto summaryInternal(String month, Long legalEntityId, Long organizationId,
                                                           Long costCenterId, Long customerId, Long projectId,
                                                           Long salesUserId, LocalDate scopeAsOf) {
        return summaryInternal(month, legalEntityId, organizationId, costCenterId, customerId, projectId,
                salesUserId, scopeAsOf, null);
    }

    private ManagementAccountingSummaryDto summaryInternal(String month, Long legalEntityId, Long organizationId,
                                                           Long costCenterId, Long customerId, Long projectId,
                                                           Long salesUserId, LocalDate scopeAsOf,
                                                           EffectiveScopeSnapshot scopeSnapshot) {
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        YearMonth yearMonth = com.ses.common.util.DateUtils.parseYearMonth(month);
        LocalDate monthStart = yearMonth.atDay(1);
        LocalDate monthEnd = yearMonth.atEndOfMonth();
        boolean fullAccess = scopeSnapshot == null
                ? organizationScopeService.hasFullAccess() : scopeSnapshot.organizationFullAccess();
        Set<Long> allowedIds = scopeSnapshot == null
                ? organizationScopeService.allowedOrganizationIds(scopeAsOf) : scopeSnapshot.organizationIds();
        boolean scopedOrganization = !fullAccess;
        List<Long> queryAllowed = scopedOrganization ? copyIds(allowedIds) : null;
        List<Long> queryDirectUsers = scopedOrganization
                ? copyIds(scopeSnapshot == null
                ? organizationScopeService.allowedDirectUserIds(scopeAsOf) : scopeSnapshot.directUserIds()) : null;
        List<Long> allowedContractIds = scopeSnapshot != null
                ? copyIds(scopeSnapshot.contractIds())
                : dataScopeService != null && dataScopeService.isScoped()
                ? new ArrayList<>(dataScopeService.allowedContractIds(scopeAsOf)) : null;
        if (scopeSnapshot == null && dataScopeService != null && dataScopeService.isScoped()) {
            allowedIds = organizationScopeService.intersectWithDataScope(allowedIds,
                    dataScopeService.allowedOrganizationIds(scopeAsOf));
            queryAllowed = new ArrayList<>(allowedIds);
        }
        if (allowedContractIds != null && allowedContractIds.isEmpty()) {
            return emptySummary(month);
        }
        boolean filtered = legalEntityId != null || organizationId != null || costCenterId != null
                || customerId != null || projectId != null || salesUserId != null || allowedContractIds != null;
        List<ManagementAccountingContractRow> forecastRows = filtered
                ? organizationContractRows(monthStart, monthEnd, fullAccess, queryAllowed, queryDirectUsers, allowedContractIds, legalEntityId,
                organizationId, costCenterId, customerId, projectId, salesUserId)
                : contractMapper.selectAccountingContracts(monthStart, monthEnd, fullAccess, queryAllowed, queryDirectUsers);

        Map<Long, MonthlyAccountingDimension> snapshots = visibleSnapshots(monthStart, scopeAsOf, legalEntityId,
                organizationId, costCenterId, scopeSnapshot);
        // 確定実績の存在判定はsnapshotの可視性と独立させる。別組織へ異動した契約を
        // 現在の所属でforecastとして再表示すると、旧組織の実績と二重計上になるため。
        Map<Long, WorkRecord> confirmed = confirmedRecords(month, null,
                scopeSnapshot == null ? null : scopeSnapshot.contractIds());
        // snapshotで帰属が確定した実績だけを予測から外す。月次締め前（snapshot未作成）の
        // 確定実績まで外すと、実績が確定した月が締めまで¥0になる（#233。ダッシュボード・
        // 営業成績は確定実績をそのまま計上する）。可視snapshotに無い実績は、snapshot自体が
        // 無いのか、scope・絞り込みで不可視なのかを分ける。後者を予測へ戻すと旧所属の
        // 実績が現在所属に再出現し二重計上になるため、存在確認はscopeなしで行う。
        Set<Long> snapshotRecordIds = existingSnapshotRecordIds(monthStart, confirmed.keySet(), snapshots.keySet());
        Set<Long> snapshotContractIds = confirmed.values().stream()
                .filter(record -> snapshotRecordIds.contains(record.getId()))
                .map(WorkRecord::getContractId).filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.toSet());
        Map<Long, ContractContext> contexts = new LinkedHashMap<>();
        for (ManagementAccountingContractRow row : forecastRows) {
            if (snapshotContractIds.contains(row.getId())) {
                continue;
            }
            Contract contract = contract(row);
            contexts.put(contract.getId(), new ContractContext(contract, row.getOrganizationId(), row.getCostCenterId(),
                    row.getCustomerId(), row.getProjectId(), row.getSalesUserId()));
        }

        // 確定実績は契約期間・現在所属に依存せず、snapshotが可視性と帰属の母集団になる。
        if (!snapshots.isEmpty()) {
            List<Long> actualContractIds = confirmed.values().stream().map(WorkRecord::getContractId)
                    .filter(java.util.Objects::nonNull).distinct().toList();
            if (!actualContractIds.isEmpty()) {
                List<Contract> actualContracts = contractMapper.selectListForTenant(new LambdaQueryWrapper<Contract>()
                        .in(Contract::getId, actualContractIds)
                        .eq(legalEntityId != null, Contract::getLegalEntityId, legalEntityId)
                        // selectListForTenant の SQL は t_contract に別名 c を付けている（#1891）。
                        .apply(legalEntityId != null,
                                "EXISTS (SELECT 1 FROM t_engineer e WHERE e.id = c.engineer_id "
                                        + "AND e.deleted_flag = 0 AND e.legal_entity_id = {0})", legalEntityId)
                        .apply(legalEntityId != null,
                                "EXISTS (SELECT 1 FROM t_project p WHERE p.id = c.project_id "
                                        + "AND p.deleted_flag = 0 AND p.legal_entity_id = {0})", legalEntityId)
                        .apply(legalEntityId != null,
                                "EXISTS (SELECT 1 FROM m_customer customer WHERE customer.id = c.customer_id "
                                        + "AND customer.deleted_flag = 0 AND customer.legal_entity_id = {0})", legalEntityId)
                        .eq(customerId != null, Contract::getCustomerId, customerId)
                        .eq(projectId != null, Contract::getProjectId, projectId)
                        .eq(salesUserId != null, Contract::getSalesUserId, salesUserId)
                        .in(allowedContractIds != null, Contract::getId,
                                 allowedContractIds == null ? List.of(-1L) : allowedContractIds),
                        tenantId);
                if (actualContracts != null) {
                    for (Contract actual : actualContracts) {
                        MonthlyAccountingDimension snapshot = snapshots.values().stream()
                                .filter(item -> confirmed.get(item.getSourceId()) != null
                                        && actual.getId().equals(confirmed.get(item.getSourceId()).getContractId()))
                                .findFirst().orElse(null);
                        if (snapshot != null) {
                            contexts.put(actual.getId(), new ContractContext(actual, snapshot.getOrganizationId(),
                                    snapshot.getCostCenterId(), actual.getCustomerId(), actual.getProjectId(),
                                    snapshot.getSalesUserId() == null ? actual.getSalesUserId() : snapshot.getSalesUserId()));
                        }
                    }
                }
            }
        }

        Map<Long, WorkRecord> confirmedByContract = new HashMap<>();
        confirmed.values().forEach(record -> {
            if (record.getContractId() != null) confirmedByContract.put(record.getContractId(), record);
        });
        // 予実行(組織×原価部門)と内訳行(顧客/案件/営業まで)を同じ実績から同時に積む。
        // 予算・待機原価は組織×原価部門でしか存在しないため、行の粒度をそこへ揃える。
        Map<OrganizationKey, MutableRow> rows = new LinkedHashMap<>();
        Map<DimensionKey, MutableDetail> details = new LinkedHashMap<>();
        for (ContractContext context : contexts.values()) {
            WorkRecord actual = confirmedByContract.get(context.contract.getId());
            MonthlyRevenueCalcService.ContractAmount amount = monthlyRevenueCalcService.resolveContractAmount(
                    context.contract, actual, yearMonth);
            Long orgId = context.organizationId;
            MonthlyAccountingDimension snapshot = actual == null ? null : snapshots.get(actual.getId());
            if (snapshot != null) {
                orgId = snapshot.getOrganizationId();
            }
            Long rowCostCenterId = snapshot == null ? context.costCenterId : snapshot.getCostCenterId();
            MutableRow row = rows.computeIfAbsent(new OrganizationKey(orgId, rowCostCenterId), MutableRow::new);
            row.revenue = row.revenue.add(amount.getSales());
            row.cost = row.cost.add(amount.getCost());

            DimensionKey detailKey = new DimensionKey(orgId, rowCostCenterId,
                    context.customerId, context.projectId, context.salesUserId);
            MutableDetail detail = details.computeIfAbsent(detailKey, MutableDetail::new);
            detail.revenue = detail.revenue.add(amount.getSales());
            detail.cost = detail.cost.add(amount.getCost());
        }

        // 予算・待機原価は組織×原価部門（法人）単位でしか存在しない。顧客・案件・営業で
        // 絞り込んだ実績と全社予算を比べると予算差が過大なマイナスになるため、その場合は
        // 予算・待機原価を集計せず、予算差はnull（画面・CSVでは「—」/空欄）にする（#234）。
        boolean budgetComparable = customerId == null && projectId == null && salesUserId == null;
        if (budgetComparable) {
            LambdaQueryWrapper<ManagementBudget> budgetQuery = new LambdaQueryWrapper<ManagementBudget>()
                    .eq(ManagementBudget::getBudgetMonth, monthStart)
                    .eq(costCenterId != null, ManagementBudget::getCostCenterId, costCenterId)
                    .eq(organizationId != null, ManagementBudget::getOrganizationId, organizationId);
            if (scopeSnapshot != null) {
                applySnapshotOrganizationFilter(budgetQuery, ManagementBudget::getOrganizationId, scopeSnapshot);
            } else if (legalEntityId != null) {
                List<Long> legalOrganizationIds = organizationScopeService.listVisibleOrganizations(legalEntityId, scopeAsOf)
                        .stream().map(OrganizationUnit::getId).toList();
                if (legalOrganizationIds.isEmpty()) {
                    budgetQuery.in(ManagementBudget::getOrganizationId, List.of(-1L));
                } else {
                    budgetQuery.in(ManagementBudget::getOrganizationId, legalOrganizationIds);
                }
            }
            if (scopeSnapshot == null) {
                organizationScopeService.applyOrganizationScope(budgetQuery, ManagementBudget::getOrganizationId, scopeAsOf);
            }
            budgetMapper.selectList(budgetQuery).forEach(budget -> {
                MutableRow row = rows.computeIfAbsent(
                        new OrganizationKey(budget.getOrganizationId(), budget.getCostCenterId()), MutableRow::new);
                row.budgetRegistered = true;
                row.budgetRevenue = row.budgetRevenue.add(budget.getRevenue());
                row.budgetGrossProfit = row.budgetGrossProfit.add(budget.getGrossProfit());
                row.utilizationCount += budget.getUtilizationCount();
                row.hireCount += budget.getHireCount();
            });

            List<MonthlyAccountingDimension> waitSnapshots = visibleWaitSnapshots(monthStart, scopeAsOf, legalEntityId,
                    organizationId, costCenterId, scopeSnapshot);
            boolean hasWaitSnapshots = hasWaitSnapshots(monthStart);
            if (!waitSnapshots.isEmpty() || hasWaitSnapshots) {
                // Benchは月次snapshotを正とし、後日の要員異動・原価部門変更を参照しない。
                // scope外にだけsnapshotが存在する場合も「snapshotなし」とみなさず、
                // 可視行が空のままにする。そうしないと現在の要員所属SQLで再出現する。
                for (MonthlyAccountingDimension snapshot : waitSnapshots) {
                    MutableRow row = rows.computeIfAbsent(
                            new OrganizationKey(snapshot.getOrganizationId(), snapshot.getCostCenterId()), MutableRow::new);
                    row.waitCost = row.waitCost.add(snapshot.getCost() == null ? BigDecimal.ZERO : snapshot.getCost());
                }
            } else {
                // snapshot導入前のlegacy/未締め月だけ従来SQLをfallbackとして利用する。
                List<AccountingWaitCostRow> waitCosts = scopeSnapshot == null
                        ? engineerMapper.selectAccountingWaitCost(
                        monthStart, monthEnd, fullAccess, queryAllowed, legalEntityId, organizationId, costCenterId)
                        : List.of();
                if (waitCosts != null) {
                    for (AccountingWaitCostRow wait : waitCosts) {
                        MutableRow row = rows.computeIfAbsent(
                                new OrganizationKey(wait.getOrganizationId(), wait.getCostCenterId()), MutableRow::new);
                        row.waitCost = row.waitCost.add(wait.getWaitCost() == null ? BigDecimal.ZERO : wait.getWaitCost());
                    }
                }
        }
        }
        // 組織名は有効期間・状態で絞らずIDから直接引く。統合済み・無効化・期間外の組織にも
        // 過去実績がぶら下がっており、名前が引けないと組織別合計の突合(R4)ができなくなる。
        Set<Long> nameIds = new java.util.HashSet<>();
        rows.keySet().forEach(key -> nameIds.add(key.organizationId()));
        details.keySet().forEach(key -> nameIds.add(key.organizationId()));
        Map<Long, String> names = new HashMap<>(organizationService.namesByIds(nameIds));
        // 原価部門・顧客・案件・営業はIDのままだと業務帳票として読めない。
        // 行を組み立てる前に一括で名称解決する（行ごとの都度SELECTにしない）。
        Map<Long, String> costCenterNames = costCenterNames(rows.keySet().stream()
                .map(OrganizationKey::costCenterId).collect(java.util.stream.Collectors.toSet()),
                details.keySet().stream().map(DimensionKey::costCenterId).toList());
        Map<Long, String> customerNames = customerNames(details.keySet().stream()
                .map(DimensionKey::customerId).toList());
        Map<Long, String> projectNames = projectNames(details.keySet().stream()
                .map(DimensionKey::projectId).toList());
        Map<Long, String> salesUserNames = salesUserNames(details.keySet().stream()
                .map(DimensionKey::salesUserId).toList());

        List<ManagementAccountingSummaryDto.Row> resultRows = rows.values().stream()
                .map(row -> row.toDto(nameOf(names, row.key.organizationId()),
                        nameOf(costCenterNames, row.key.costCenterId()), budgetComparable)).toList();
        List<ManagementAccountingSummaryDto.Detail> resultDetails = details.values().stream()
                .map(detail -> detail.toDto(nameOf(names, detail.key.organizationId()),
                        nameOf(costCenterNames, detail.key.costCenterId()),
                        nameOf(customerNames, detail.key.customerId()),
                        nameOf(projectNames, detail.key.projectId()),
                        nameOf(salesUserNames, detail.key.salesUserId()))).toList();
        BigDecimal revenue = sum(resultRows, ManagementAccountingSummaryDto.Row::getRevenue);
        BigDecimal cost = sum(resultRows, ManagementAccountingSummaryDto.Row::getCost);
        BigDecimal budgetRevenue = budgetComparable
                ? sum(resultRows, ManagementAccountingSummaryDto.Row::getBudgetRevenue) : null;
        BigDecimal budgetGrossProfit = budgetComparable
                ? sum(resultRows, ManagementAccountingSummaryDto.Row::getBudgetGrossProfit) : null;
        BigDecimal grossProfit = revenue.subtract(cost);
        return ManagementAccountingSummaryDto.builder().month(month).rows(resultRows).details(resultDetails)
                .totalRevenue(revenue).totalCost(cost).totalGrossProfit(grossProfit)
                .totalBudgetRevenue(budgetRevenue).totalBudgetGrossProfit(budgetGrossProfit)
                .revenueVariance(budgetComparable ? revenue.subtract(budgetRevenue) : null)
                .grossProfitVariance(budgetComparable ? grossProfit.subtract(budgetGrossProfit) : null).build();
    }

    private List<ManagementAccountingContractRow> organizationContractRows(LocalDate start, LocalDate end,
                                                                            boolean full, List<Long> ids, List<Long> directUserIds,
                                                                            List<Long> allowedContractIds,
                                                                            Long legalEntityId, Long organizationId,
                                                                            Long costCenterId, Long customerId,
                                                                            Long projectId, Long salesUserId) {
        return contractMapper.selectAccountingContractsFiltered(start, end, full, ids, directUserIds, allowedContractIds, legalEntityId,
                organizationId, costCenterId, customerId, projectId, salesUserId);
    }

    private ManagementAccountingSummaryDto emptySummary(String month) {
        return ManagementAccountingSummaryDto.builder().month(month).rows(List.of()).details(List.of())
                .totalRevenue(BigDecimal.ZERO).totalCost(BigDecimal.ZERO).totalGrossProfit(BigDecimal.ZERO)
                .totalBudgetRevenue(BigDecimal.ZERO).totalBudgetGrossProfit(BigDecimal.ZERO)
                .revenueVariance(BigDecimal.ZERO).grossProfitVariance(BigDecimal.ZERO).build();
    }

    private Map<Long, MonthlyAccountingDimension> visibleSnapshots(LocalDate month, LocalDate scopeAsOf,
                                                                    Long legalEntityId,
                                                                    Long organizationId, Long costCenterId) {
        return visibleSnapshots(month, scopeAsOf, legalEntityId, organizationId, costCenterId, null);
    }

    private Map<Long, MonthlyAccountingDimension> visibleSnapshots(LocalDate month, LocalDate scopeAsOf,
                                                                    Long legalEntityId,
                                                                    Long organizationId, Long costCenterId,
                                                                    EffectiveScopeSnapshot scopeSnapshot) {
        LambdaQueryWrapper<MonthlyAccountingDimension> query = new LambdaQueryWrapper<MonthlyAccountingDimension>()
                .eq(MonthlyAccountingDimension::getWorkMonth, month)
                .eq(MonthlyAccountingDimension::getSourceType, "work-record")
                .eq(organizationId != null, MonthlyAccountingDimension::getOrganizationId, organizationId)
                .eq(costCenterId != null, MonthlyAccountingDimension::getCostCenterId, costCenterId);
        if (scopeSnapshot != null) {
            applySnapshotOrganizationFilter(query, MonthlyAccountingDimension::getOrganizationId, scopeSnapshot);
        } else if (legalEntityId != null) {
            List<Long> legalOrganizationIds = organizationScopeService.listVisibleOrganizations(legalEntityId, scopeAsOf)
                    .stream().map(OrganizationUnit::getId).toList();
            if (legalOrganizationIds.isEmpty()) {
                query.eq(MonthlyAccountingDimension::getOrganizationId, -1L);
            } else {
                query.in(MonthlyAccountingDimension::getOrganizationId, legalOrganizationIds);
            }
        }
        if (scopeSnapshot == null) {
            organizationScopeService.applyOrganizationScope(query, MonthlyAccountingDimension::getOrganizationId, scopeAsOf);
        }
        Map<Long, MonthlyAccountingDimension> result = new HashMap<>();
        dimensionMapper.selectList(query).forEach(snapshot -> result.put(snapshot.getSourceId(), snapshot));
        return result;
    }

    /**
     * 確定実績のうち月次snapshotが存在する実績ID。可視snapshotに無い分だけを
     * scope・絞り込みなしで存在確認する（返すのはIDだけで、金額・所属は返さない）。
     */
    private Set<Long> existingSnapshotRecordIds(LocalDate monthStart, Set<Long> confirmedRecordIds,
                                                Set<Long> visibleSnapshotRecordIds) {
        Set<Long> result = new java.util.HashSet<>(visibleSnapshotRecordIds);
        List<Long> missing = confirmedRecordIds.stream()
                .filter(id -> !visibleSnapshotRecordIds.contains(id)).toList();
        if (missing.isEmpty()) {
            return result;
        }
        List<MonthlyAccountingDimension> existing = dimensionMapper.selectList(
                new LambdaQueryWrapper<MonthlyAccountingDimension>()
                        .eq(MonthlyAccountingDimension::getWorkMonth, monthStart)
                        .eq(MonthlyAccountingDimension::getSourceType, "work-record")
                        .in(MonthlyAccountingDimension::getSourceId, missing));
        if (existing != null) {
            existing.forEach(snapshot -> result.add(snapshot.getSourceId()));
        }
        return result;
    }

    private List<MonthlyAccountingDimension> visibleWaitSnapshots(LocalDate month, LocalDate scopeAsOf,
                                                                   Long legalEntityId,
                                                                   Long organizationId, Long costCenterId) {
        return visibleWaitSnapshots(month, scopeAsOf, legalEntityId, organizationId, costCenterId, null);
    }

    private List<MonthlyAccountingDimension> visibleWaitSnapshots(LocalDate month, LocalDate scopeAsOf,
                                                                   Long legalEntityId,
                                                                   Long organizationId, Long costCenterId,
                                                                   EffectiveScopeSnapshot scopeSnapshot) {
        LambdaQueryWrapper<MonthlyAccountingDimension> query = new LambdaQueryWrapper<MonthlyAccountingDimension>()
                .eq(MonthlyAccountingDimension::getWorkMonth, month)
                .eq(MonthlyAccountingDimension::getSourceType, "bench-engineer")
                .eq(organizationId != null, MonthlyAccountingDimension::getOrganizationId, organizationId)
                .eq(costCenterId != null, MonthlyAccountingDimension::getCostCenterId, costCenterId);
        if (scopeSnapshot != null) {
            applySnapshotOrganizationFilter(query, MonthlyAccountingDimension::getOrganizationId, scopeSnapshot);
        } else if (legalEntityId != null) {
            List<Long> legalOrganizationIds = organizationScopeService.listVisibleOrganizations(legalEntityId, scopeAsOf)
                    .stream().map(OrganizationUnit::getId).toList();
            if (legalOrganizationIds.isEmpty()) {
                query.eq(MonthlyAccountingDimension::getOrganizationId, -1L);
            } else {
                query.in(MonthlyAccountingDimension::getOrganizationId, legalOrganizationIds);
            }
        }
        if (scopeSnapshot == null) {
            organizationScopeService.applyOrganizationScope(query, MonthlyAccountingDimension::getOrganizationId, scopeAsOf);
        }
        List<MonthlyAccountingDimension> snapshots = dimensionMapper.selectList(query);
        if (snapshots == null) {
            return List.of();
        }
        return snapshots.stream().filter(snapshot -> "bench-engineer".equals(snapshot.getSourceType())).toList();
    }

    /** 可視性と無関係に、対象月がsnapshot集計へ移行済みかを判定する。 */
    private boolean hasWaitSnapshots(LocalDate month) {
        LambdaQueryWrapper<MonthlyAccountingDimension> query = new LambdaQueryWrapper<MonthlyAccountingDimension>()
                .eq(MonthlyAccountingDimension::getWorkMonth, month)
                .eq(MonthlyAccountingDimension::getSourceType, "bench-engineer");
        Long count = dimensionMapper.selectCount(query);
        return count != null && count > 0;
    }

    private Map<Long, WorkRecord> confirmedRecords(String month, java.util.Collection<Long> sourceIds) {
        return confirmedRecords(month, sourceIds, null);
    }

    private Map<Long, WorkRecord> confirmedRecords(String month, java.util.Collection<Long> sourceIds,
                                                   java.util.Collection<Long> contractIds) {
        Map<Long, WorkRecord> result = new HashMap<>();
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        if (sourceIds != null && sourceIds.isEmpty()) return result;
        if (contractIds != null && contractIds.isEmpty()) return result;

        List<WorkRecord> records;
        if (sourceIds != null) {
            records = workRecordMapper.selectConfirmedByWorkMonthAndIdsForTenant(month,
                    new ArrayList<>(sourceIds), tenantId);
        } else if (contractIds != null) {
            records = workRecordMapper.selectConfirmedByWorkMonthsAndContractIdsForTenant(
                    List.of(month), new ArrayList<>(contractIds), tenantId);
        } else {
            records = workRecordMapper.selectConfirmedByWorkMonthsForTenant(List.of(month), tenantId);
        }
        if (contractIds != null && sourceIds != null) {
            records = records.stream().filter(r -> contractIds.contains(r.getContractId())).toList();
        }
        records.forEach(record -> result.put(record.getId(), record));
        return result;
    }

    private Contract contract(ManagementAccountingContractRow row) {
        Contract contract = new Contract();
        contract.setId(row.getId()); contract.setEngineerId(row.getEngineerId()); contract.setCustomerId(row.getCustomerId());
        contract.setProjectId(row.getProjectId()); contract.setSalesUserId(row.getSalesUserId());
        contract.setStartDate(row.getStartDate()); contract.setEndDate(row.getEndDate());
        contract.setSellingPrice(row.getSellingPrice()); contract.setCostPrice(row.getCostPrice()); contract.setStatus(row.getStatus());
        contract.setCostCenterId(row.getCostCenterId());
        return contract;
    }

    /**
     * 名称の引き当て。未設定の次元（costCenterIdがnull等）は素直にnullを返す。
     * {@code Map.of()} は {@code get(null)} でNPEになるため、必ずここを通す。
     */
    private String nameOf(Map<Long, String> names, Long id) {
        return id == null ? null : names.get(id);
    }

    /** 複数の集合から非nullのIDだけを1つのリストへまとめる。 */
    @SafeVarargs
    private List<Long> mergeIds(java.util.Collection<Long>... sources) {
        Set<Long> ids = new java.util.HashSet<>();
        for (java.util.Collection<Long> source : sources) {
            source.stream().filter(java.util.Objects::nonNull).forEach(ids::add);
        }
        return new ArrayList<>(ids);
    }

    @SafeVarargs
    private Map<Long, String> costCenterNames(java.util.Collection<Long>... sources) {
        List<Long> ids = mergeIds(sources);
        if (ids.isEmpty() || costCenterMapper == null) {
            return Map.of();
        }
        Map<Long, String> result = new HashMap<>();
        costCenterMapper.selectBatchIds(ids).forEach(center -> result.put(center.getId(), center.getName()));
        return result;
    }

    private Map<Long, String> customerNames(java.util.Collection<Long> source) {
        List<Long> ids = mergeIds(source);
        if (ids.isEmpty() || customerMapper == null) {
            return Map.of();
        }
        Map<Long, String> result = new HashMap<>();
        customerMapper.selectBatchIds(ids).forEach(customer -> result.put(customer.getId(), customer.getCompanyName()));
        return result;
    }

    private Map<Long, String> projectNames(java.util.Collection<Long> source) {
        List<Long> ids = mergeIds(source);
        if (ids.isEmpty() || projectMapper == null) {
            return Map.of();
        }
        Map<Long, String> result = new HashMap<>();
        projectMapper.selectBatchIds(ids).forEach(project -> result.put(project.getId(), project.getProjectName()));
        return result;
    }

    private Map<Long, String> salesUserNames(java.util.Collection<Long> source) {
        List<Long> ids = mergeIds(source);
        if (ids.isEmpty() || sysUserMapper == null) {
            return Map.of();
        }
        Map<Long, String> result = new HashMap<>();
        // sys_user の氏名列は real_name（full_name ではない）。
        sysUserMapper.selectBatchIds(ids).forEach(user -> result.put(user.getId(), user.getRealName()));
        return result;
    }

    private BigDecimal sum(List<ManagementAccountingSummaryDto.Row> rows,
                           java.util.function.Function<ManagementAccountingSummaryDto.Row, BigDecimal> getter) {
        return rows.stream().map(getter).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private EffectiveScopeSnapshot requireSnapshot(CopilotExecutionContext context) {
        if (context == null) {
            throw com.ses.common.exception.BusinessException.of(403, "EXECUTION_CONTEXT_REQUIRED");
        }
        EffectiveScopeSnapshot snapshot = context.effectiveScopeSnapshot();
        if (snapshot == null || context.scope() != snapshot.scope()
                || !context.tenantId().equals(snapshot.tenantId())
                || !context.legalEntityId().equals(snapshot.legalEntityId())
                || !context.asOfDate().equals(snapshot.asOf())
                || !snapshot.scopeHash().equals(context.scopeHash())) {
            throw com.ses.common.exception.BusinessException.of(403, "EXECUTION_CONTEXT_SCOPE_MISMATCH");
        }
        return snapshot;
    }

    private List<Long> copyIds(java.util.Collection<Long> ids) {
        return ids == null ? null : new ArrayList<>(ids);
    }

    private <T> void applyIdFilter(LambdaQueryWrapper<T> query,
                                   com.baomidou.mybatisplus.core.toolkit.support.SFunction<T, ?> column,
                                   java.util.Collection<Long> ids) {
        if (ids == null) {
            return;
        }
        if (ids.isEmpty()) {
            query.apply("1 = 0");
        } else {
            query.in(column, ids);
        }
    }

    private <T> void applySnapshotOrganizationFilter(
            LambdaQueryWrapper<T> query,
            com.baomidou.mybatisplus.core.toolkit.support.SFunction<T, ?> column,
            EffectiveScopeSnapshot snapshot) {
        if ("COMPANY_WIDE".equals(snapshot.scopeType())) {
            return;
        }
        if (snapshot.organizationIds() == null) {
            query.apply("1 = 0");
            return;
        }
        applyIdFilter(query, column, snapshot.organizationIds());
    }

    /** 予実行のキー。予算・待機原価が存在する粒度と一致させる。 */
    private record OrganizationKey(Long organizationId, Long costCenterId) {}
    private record DimensionKey(Long organizationId, Long costCenterId, Long customerId, Long projectId, Long salesUserId) {}
    private record ContractContext(Contract contract, Long organizationId, Long costCenterId, Long customerId, Long projectId, Long salesUserId) {}

    private static class MutableRow {
        private final OrganizationKey key;
        private BigDecimal revenue = BigDecimal.ZERO, cost = BigDecimal.ZERO, budgetRevenue = BigDecimal.ZERO, budgetGrossProfit = BigDecimal.ZERO;
        private BigDecimal waitCost = BigDecimal.ZERO;
        private int utilizationCount, hireCount;
        private boolean budgetRegistered;
        private MutableRow(OrganizationKey key) { this.key = key; }
        private ManagementAccountingSummaryDto.Row toDto(String name, String costCenterName,
                                                         boolean budgetComparable) {
            BigDecimal profit = revenue.subtract(cost);
            return ManagementAccountingSummaryDto.Row.builder()
                    .organizationId(key.organizationId()).organizationName(name == null ? "未配賦" : name)
                    .costCenterId(key.costCenterId()).costCenterName(costCenterName)
                    .revenue(revenue).cost(cost).grossProfit(profit)
                    .budgetRegistered(budgetComparable ? budgetRegistered : null)
                    .budgetRevenue(budgetComparable ? budgetRevenue : null)
                    .budgetGrossProfit(budgetComparable ? budgetGrossProfit : null)
                    .revenueVariance(budgetComparable ? revenue.subtract(budgetRevenue) : null)
                    .grossProfitVariance(budgetComparable ? profit.subtract(budgetGrossProfit) : null)
                    .utilizationCount(budgetComparable ? utilizationCount : null)
                    .hireCount(budgetComparable ? hireCount : null)
                    .waitCost(budgetComparable ? waitCost : null).build();
        }
    }

    private static class MutableDetail {
        private final DimensionKey key;
        private BigDecimal revenue = BigDecimal.ZERO, cost = BigDecimal.ZERO;
        private MutableDetail(DimensionKey key) { this.key = key; }
        private ManagementAccountingSummaryDto.Detail toDto(String name, String costCenterName,
                                                             String customerName, String projectName,
                                                             String salesUserName) {
            return ManagementAccountingSummaryDto.Detail.builder()
                    .organizationId(key.organizationId()).organizationName(name == null ? "未配賦" : name)
                    .costCenterId(key.costCenterId()).costCenterName(costCenterName)
                    .customerId(key.customerId()).customerName(customerName)
                    .projectId(key.projectId()).projectName(projectName)
                    .salesUserId(key.salesUserId()).salesUserName(salesUserName)
                    .revenue(revenue).cost(cost).grossProfit(revenue.subtract(cost)).build();
        }
    }
}
