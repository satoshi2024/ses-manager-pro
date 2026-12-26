package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.ses.dto.dashboard.ContractProfitDto;
import com.ses.dto.dashboard.DashboardSummaryDto;
import com.ses.entity.Contract;
import com.ses.entity.Engineer;
import com.ses.entity.Project;
import com.ses.entity.WorkRecord;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.mapper.WorkRecordMapper;
import com.ses.service.DashboardService;
import com.ses.service.SystemConfigService;
import com.ses.service.billing.MonthlyRevenueCalcService;
import com.ses.common.constant.StatusConstants;
import com.ses.entity.Proposal;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.Clock;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.Map;
import java.util.Collections;
import com.ses.mapper.EngineerSkillMapper;
import com.ses.mapper.ProposalMapper;
import com.ses.dto.engineer.EngineerSkillDetailDto;

import com.ses.service.security.DataScopeService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.UtilizationCalcService;
import com.ses.service.ai.copilot.CopilotExecutionContext;
import com.ses.service.ai.copilot.scope.EffectiveScopeSnapshot;

@Service
@RequiredArgsConstructor
public class DashboardServiceImpl implements DashboardService {

    private final EngineerMapper engineerMapper;
    private final ContractMapper contractMapper;
    private final ProjectMapper projectMapper;
    private final WorkRecordMapper workRecordMapper;
    private final EngineerSkillMapper engineerSkillMapper;
    private final ProposalMapper proposalMapper;
    private final MonthlyRevenueCalcService monthlyRevenueCalcService;
    private final SystemConfigService systemConfigService;
    private final DataScopeService dataScopeService;

    /**
     * 組織スコープ。R3.3が dashboard へも同じ母集団を求めるため、KPI・チャート・粗利分析の
     * 契約/要員取得はすべてこの実効母集団を通す。テストスライス互換のため任意注入。
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.OrganizationScopeService organizationScopeService;

    /** 未検収KPI（R4.3）。テストスライス互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.AcceptanceMapper acceptanceMapper;
    /** 原価閲覧（#626）。テストスライス互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.AuthorizationService authorizationService;
    /** 当月稼働率は将来稼働率予測(FR-07)と同一の共通集計基準サービスで算出する(Requirement 1.3)。 */
    private final UtilizationCalcService utilizationCalcService;
    private final Clock clock;

    @Override
    @org.springframework.cache.annotation.Cacheable(
            cacheNames = com.ses.config.CacheConfig.CACHE_DASHBOARD_SUMMARY,
            keyGenerator = "dashboardScopeKeyGenerator",
            // sync=true: 未キャッシュ時に算出するのは1スレッドだけにし、残りは結果を待つ。
            // これが無いと、起動直後やTTL切れの瞬間に同時アクセス分だけ重い集計が並走し
            // (キャッシュ・スタンピード)、キャッシュ有りの方が遅いという事故になる。
            sync = true)
    public DashboardSummaryDto getSummary(Integer year) {
        return getSummaryAt(year, serverToday(), null);
    }

    @Override
    public DashboardSummaryDto getSummary(Integer year, CopilotExecutionContext context) {
        EffectiveScopeSnapshot snapshot = requireSnapshot(context);
        return getSummaryAt(year, snapshot.asOf(), snapshot.legalEntityId(), snapshot);
    }

    private DashboardSummaryDto getSummaryAt(Integer year, LocalDate asOf, Long legalEntityId) {
        return getSummaryAt(year, asOf, legalEntityId, null);
    }

    private DashboardSummaryDto getSummaryAt(Integer year, LocalDate asOf, Long legalEntityId,
                                              EffectiveScopeSnapshot scopeSnapshot) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        // 粗利は売上と合わせると原価が復元できる。契約一覧で原価を伏せる利用者へは
        // 集計の粗利・粗利率・粗利前月比も返さない（#626）。明示scopeの呼出（scopeSnapshot）は
        // 呼出側が権限を判定する経路のため、閲覧者の認可では伏せない。
        boolean costVisible = scopeSnapshot != null
                || com.ses.service.security.ContractCostVisibility
                        .canViewCurrentAggregate(authorizationService);
        // 1. Calculate Charts (Dynamic) and prepare for KPIs
        List<YearMonth> targetMonths = (year != null)
                ? buildFiscalYearMonths(year)
                : buildTrailingMonths(6, asOf);

        YearMonth currentMonth = YearMonth.from(asOf);
        YearMonth previousMonth = currentMonth.minusMonths(1);

        List<YearMonth> queryMonths = new ArrayList<>(targetMonths);
        if (!queryMonths.contains(currentMonth)) queryMonths.add(currentMonth);
        if (!queryMonths.contains(previousMonth)) queryMonths.add(previousMonth);

        List<String> monthStrs = queryMonths.stream().map(YearMonth::toString).collect(Collectors.toList());
        // チャート対象月の末日までを上限にする(旧: 当月末+1ヶ月だと下々月開始契約がFY図から欠落する)。
        // 月別の対象判定は MonthlyRevenueCalcService.isTargetInMonth に委ねる。
        LocalDate limitDate = targetMonths.get(targetMonths.size() - 1).atEndOfMonth();
        // 当月KPI・退場予定リストは年度セレクタと無関係に当月・今日基準のため、母集団も
        // グラフ対象年度ではなく当年度末までで固定する。過去年度を選ぶと当月KPIの契約が
        // 母集団から落ちて値が変わる不具合(#168)の再発防止。取得は両上限の大きい方で
        // 1回だけ行い、用途ごとに開始日で振り分ける。
        LocalDate kpiLimitDate = YearMonth.of(
                asOf.getMonthValue() >= 4 ? asOf.getYear() + 1 : asOf.getYear(), 3).atEndOfMonth();
        LocalDate fetchLimitDate = limitDate.isAfter(kpiLimitDate) ? limitDate : kpiLimitDate;
        // 売上・粗利もデータスコープに従う。稼働率や要員数だけを絞り込み、金額は全社値を返すと
        // 「自分の担当分の稼働率」と「全社の売上」が同じ画面に並び、担当範囲を限定されたロールに
        // 全社の財務数値が見えてしまう。同一画面の指標は同じ母集団で揃える。
        QueryWrapper<Contract> contractQuery = new QueryWrapper<Contract>()
                .in("status", Arrays.asList("稼動中", "終了", "解約"))
                .le("start_date", fetchLimitDate);
        List<Contract> allContracts = scopedContracts(contractQuery, asOf, legalEntityId, scopeSnapshot);
        // 開始日が上限より後の契約を用途別に除く。開始日nullはSQLの上限条件で通常取得されないため、
        // ここでは除外しない(取得済み母集団の振り分けに留める)。
        List<Contract> chartContracts = allContracts.stream()
                .filter(c -> c.getStartDate() == null || !c.getStartDate().isAfter(limitDate))
                .collect(Collectors.toList());
        List<Contract> kpiContracts = allContracts.stream()
                .filter(c -> c.getStartDate() == null || !c.getStartDate().isAfter(kpiLimitDate))
                .collect(Collectors.toList());
        // 確定実績は、既に解決した契約母集団とtenantの両方をSQLで限定する。
        List<Long> contractIds = allContracts.stream().map(Contract::getId).toList();
        Map<String, Map<Long, WorkRecord>> confirmedByMonth = (contractIds.isEmpty() || monthStrs.isEmpty())
                ? Collections.emptyMap()
                : workRecordMapper
                .selectConfirmedByWorkMonthsAndContractIdsForTenant(monthStrs, contractIds, tenantId)
                .stream().collect(Collectors.groupingBy(WorkRecord::getWorkMonth,
                        Collectors.toMap(WorkRecord::getContractId, w -> w, (w1, w2) -> w1)));

        List<String> monthLabels = new ArrayList<>();
        List<Long> salesData = new ArrayList<>();
        List<Long> profitData = new ArrayList<>();
        List<Boolean> isActualData = new ArrayList<>();

        // 月ラベルは表示言語に合わせる（#756: 英語表示でも「4月」のままだった）。
        // 集計結果はキャッシュされるため、キー側（CacheConfig）にも locale を含める。
        java.util.Locale labelLocale = supportedLabelLocale(
                org.springframework.context.i18n.LocaleContextHolder.getLocale());
        for (YearMonth ym : targetMonths) {
            monthLabels.add(ym.getMonth().getDisplayName(java.time.format.TextStyle.SHORT, labelLocale));
            MonthlyRevenueCalcService.MonthlyAmount amount = monthlyRevenueCalcService.calc(
                    ym, chartContracts, confirmedByMonth.getOrDefault(ym.toString(), Collections.emptyMap()));
            salesData.add(amount.getSales());
            profitData.add(amount.getProfit());
            isActualData.add(amount.isHasActual());
        }

        DashboardSummaryDto.RevenueChartDto revenueChart = DashboardSummaryDto.RevenueChartDto.builder()
                .labels(monthLabels)
                .yearMonths(targetMonths.stream().map(YearMonth::toString).toList())
                .sales(salesData)
                .profit(costVisible ? profitData : null)
                .isActual(isActualData)
                .build();

        // 売上着地予測（パイプライン加重）: 確定契約ベース(既存 sales)に、オープン提案の
        // 提示単価×ステージ確率を翌月以降の各月へ加算した別系列を重ねる（実績の集計基準は汚さない）。
        if ("true".equalsIgnoreCase(systemConfigService.getString("forecast.enabled", "true"))) {
            QueryWrapper<Proposal> proposalQuery = new QueryWrapper<Proposal>()
                    .in("status", Arrays.asList(
                            StatusConstants.PROPOSAL_DOCUMENT_SCREENING,
                            StatusConstants.PROPOSAL_FIRST_INTERVIEW,
                            StatusConstants.PROPOSAL_SECOND_INTERVIEW,
                            StatusConstants.PROPOSAL_WAITING_RESULT));
            // 退社済み要員の提案は売上着地予測に入れない（#697）。
            if (legalEntityId != null) {
                proposalQuery.apply("engineer_id IN (SELECT id FROM t_engineer WHERE legal_entity_id = {0} AND deleted_flag = 0 AND resigned_at IS NULL)",
                        legalEntityId);
            } else {
                proposalQuery.apply("engineer_id IN (SELECT id FROM t_engineer WHERE deleted_flag = 0 AND resigned_at IS NULL)");
            }
            Set<Long> allowedPipelineEngineerIds = effectiveEngineerIds(asOf, scopeSnapshot);
            if (allowedPipelineEngineerIds != null) {
                if (allowedPipelineEngineerIds.isEmpty()) {
                    proposalQuery.apply("1 = 0");
                } else {
                    proposalQuery.in("engineer_id", allowedPipelineEngineerIds);
                }
            }
            applyIdFilter(proposalQuery, "id", scopeSnapshot == null ? null : scopeSnapshot.proposalIds());
            List<Proposal> openProposals = proposalMapper.selectList(proposalQuery);
            Map<String, BigDecimal> rates = loadWinRates();
            long pipelinePerMonth = computePipelinePerMonth(openProposals, rates);
            if (!openProposals.isEmpty() && pipelinePerMonth > 0) {
                // 開始月仮定はドラフト規約（成約→翌月1日開始）と同一。
                YearMonth assumedStart = currentMonth.plusMonths(1);
                List<Long> forecastData = new ArrayList<>();
                for (int i = 0; i < targetMonths.size(); i++) {
                    YearMonth ym = targetMonths.get(i);
                    long base = salesData.get(i);
                    forecastData.add(!ym.isBefore(assumedStart) ? base + pipelinePerMonth : null);
                }
                revenueChart.setForecast(forecastData);
                revenueChart.setForecastPipelineCount(openProposals.size());
                revenueChart.setForecastPipelineAmount(pipelinePerMonth);
            } else {
                revenueChart.setForecast(null);
                revenueChart.setForecastPipelineCount(0);
                revenueChart.setForecastPipelineAmount(0L);
            }
        }

        // Calculate actual KPI trends (チャート当月値と同一ソース: 共通集計基準サービス)
        MonthlyRevenueCalcService.MonthlyAmount currentAmount = monthlyRevenueCalcService.calc(
                currentMonth, kpiContracts, confirmedByMonth.getOrDefault(currentMonth.toString(), Collections.emptyMap()));
        MonthlyRevenueCalcService.MonthlyAmount previousAmount = monthlyRevenueCalcService.calc(
                previousMonth, kpiContracts, confirmedByMonth.getOrDefault(previousMonth.toString(), Collections.emptyMap()));

        String revenueTrend = null;
        if (previousAmount.getSales() > 0) {
            double rate = (double) (currentAmount.getSales() - previousAmount.getSales()) / (double) previousAmount.getSales() * 100.0;
            revenueTrend = String.format("%+.1f%%", rate);
        }

        String profitTrend = null;
        if (previousAmount.getProfit() > 0) {
            double rate = (double) (currentAmount.getProfit() - previousAmount.getProfit()) / (double) previousAmount.getProfit() * 100.0;
            profitTrend = String.format("%+.1f%%", rate);
        } else if (previousAmount.getProfit() < 0) {
            double rate = (double) (currentAmount.getProfit() - previousAmount.getProfit()) / (double) Math.abs(previousAmount.getProfit()) * 100.0;
            profitTrend = String.format("%+.1f%%", rate);
        }

        List<Contract> activeContracts = kpiContracts.stream().filter(c -> "稼動中".equals(c.getStatus())).collect(Collectors.toList());

        // 退場予定は Engineer.status ではなく、下部の退場予定リストと同じ契約終了日ベースで集計する。
        LocalDate now = asOf;
        LocalDate next30Days = now.plusDays(30);
        List<Contract> retiringContracts = new ArrayList<>(activeContracts.stream()
                .filter(c -> c.getEngineerId() != null && c.getEndDate() != null
                        && !c.getEndDate().isBefore(now) && !c.getEndDate().isAfter(next30Days))
                .collect(Collectors.toMap(
                        Contract::getEngineerId,
                        Function.identity(),
                        (first, second) -> first.getEndDate().isBefore(second.getEndDate()) ? first : second,
                        LinkedHashMap::new))
                .values());
        retiringContracts.sort(Comparator.comparing(Contract::getEndDate));
        Set<Long> retiringEngineerIds = retiringContracts.stream()
                .map(Contract::getEngineerId)
                .collect(Collectors.toSet());

        // 2. Base counts and KPI (Requirement 3.2: DataScopeService / R3.3: 組織scopeに従う)
        Set<Long> allowedEngineerIds = effectiveEngineerIds(asOf, scopeSnapshot);
        // KPIの要員母集団は現在tenantに閉じる（#1407同型）。tenant_id IS NULL の見本要員や
        // 他tenantの要員が人数KPI・稼働率の母数へ混入しないよう、契約側と同じ tenantId で絞る。
        QueryWrapper<Engineer> engineerQuery = new QueryWrapper<>();
        engineerQuery.eq("tenant_id", tenantId);
        if (legalEntityId != null) {
            engineerQuery.eq("legal_entity_id", legalEntityId);
        }
        if (allowedEngineerIds != null) {
            if (allowedEngineerIds.isEmpty()) {
                engineerQuery.apply("1 = 0");
            } else {
                engineerQuery.in("id", allowedEngineerIds);
            }
        }
        List<Engineer> allEngineers = engineerMapper.selectList(engineerQuery);
        Set<Long> existingEngineerIds = allEngineers.stream()
                .map(Engineer::getId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        retiringEngineerIds.retainAll(existingEngineerIds);
        // 退社済みは当月のKPI・ステータス構成・退場予定から外す（#697）。
        // 稼働率の前月比のため allEngineers 自体には残し、calc が月ごとに外す。
        java.util.Set<Long> resignedEngineerIds = allEngineers.stream()
                .filter(Engineer::isResigned).map(Engineer::getId).collect(Collectors.toSet());
        retiringEngineerIds.removeAll(resignedEngineerIds);

        long activeCount = allEngineers.stream()
                .filter(e -> !e.isResigned() && "稼動中".equals(e.getStatus()) && !retiringEngineerIds.contains(e.getId()))
                .count();
        long benchCount = allEngineers.stream()
                .filter(e -> !e.isResigned() && "Bench".equals(e.getStatus()) && !retiringEngineerIds.contains(e.getId()))
                .count();
        long retiringCount = retiringEngineerIds.size();
        long proposingCount = allEngineers.stream()
                .filter(e -> !e.isResigned() && "提案中".equals(e.getStatus()) && !retiringEngineerIds.contains(e.getId()))
                .count();

        // 全社稼動率は契約ベースの共通集計基準サービスで算出する。将来稼働率予測(FR-07)の当月値と
        // 必ず一致させるため、Engineer.status ベースの集計(下のステータス構成チャート)とは集計基準を分ける。
        Map<Long, List<Contract>> utilizationContractsByEngineer = existingEngineerIds.isEmpty()
                ? Collections.emptyMap()
                : contractMapper.selectListForTenant(new QueryWrapper<Contract>()
                        .in("status", UtilizationCalcService.targetContractStatuses())
                        .in("engineer_id", existingEngineerIds)
                        .eq(legalEntityId != null, "legal_entity_id", legalEntityId), tenantId)
                        .stream()
                        .filter(c -> scopeSnapshot == null || scopeSnapshot.contractIds() == null
                                || scopeSnapshot.contractIds().contains(c.getId()))
                    .filter(c -> c.getEngineerId() != null)
                    .collect(Collectors.groupingBy(Contract::getEngineerId));

        boolean assumeRenew = UtilizationCalcService.resolveAssumeRenew(systemConfigService);
        UtilizationCalcService.UtilizationSnapshot utilizationSnapshot = utilizationCalcService.calc(
                currentMonth,
                allEngineers,
                utilizationContractsByEngineer,
                assumeRenew);
        double utilization = utilizationSnapshot.getUtilizationRate();

        // 稼働率の前月比も同じ契約ベースの共通集計基準で前月を計算して出す(#169)。
        // 前月の母数は稼働分析（#170）と同じ在籍開始推定（登録日と最古の対象契約開始日の
        // 早い方）で絞り、当月入社の要員を前月の契約なしとして数えない（#247）。
        // 表示は相対変化率ではなくポイント差（pt）にする。売上・粗利率の前月比（%）とは
        // 単位が違うため、値自体に pt を付けて読み違えを防ぐ。前月の在籍が0人のときだけ
        // 出さず null とし、画面側でラベルも隠す（前月0%でもポイント差は出せる）。
        String utilizationTrend = null;
        if (!allEngineers.isEmpty()) {
            LocalDate previousMonthEnd = previousMonth.atEndOfMonth();
            List<Engineer> previousEngineers = allEngineers.stream()
                    .filter(e -> {
                        LocalDate enrolledFrom = utilizationContractsByEngineer
                                .getOrDefault(e.getId(), Collections.emptyList()).stream()
                                .map(Contract::getStartDate)
                                .filter(Objects::nonNull)
                                .min(Comparator.naturalOrder())
                                .orElse(null);
                        if (e.getCreatedAt() != null
                                && (enrolledFrom == null
                                        || e.getCreatedAt().toLocalDate().isBefore(enrolledFrom))) {
                            enrolledFrom = e.getCreatedAt().toLocalDate();
                        }
                        return enrolledFrom != null && !enrolledFrom.isAfter(previousMonthEnd);
                    })
                    .collect(Collectors.toList());
            UtilizationCalcService.UtilizationSnapshot previousSnapshot = utilizationCalcService.calc(
                    previousMonth,
                    previousEngineers,
                    utilizationContractsByEngineer,
                    assumeRenew);
            if (previousSnapshot.getTotalCount() > 0) {
                utilizationTrend = String.format(java.util.Locale.ROOT, "%+.1fpt",
                        utilization - previousSnapshot.getUtilizationRate());
            }
        }

        // KPI「当月予想売上」「粗利率」はチャート当月値と同一ソース(共通の集計基準の当月 calc 結果)を使用する。
        long totalRevenue = currentAmount.getSales();
        long grossProfit = currentAmount.getProfit();
        double profitMargin = totalRevenue > 0 ? (double) grossProfit / totalRevenue * 100 : 0.0;

        boolean isScoped = scopeSnapshot != null
                ? !"COMPANY_WIDE".equals(scopeSnapshot.scopeType())
                : dataScopeService.isScoped() ||
                (organizationScopeService != null && !organizationScopeService.hasFullAccess());
        String scopeType = isScoped ? "LIMITED" : "COMPANY";
        String scopeDisplayName = isScoped ? "対象範囲" : "全社";

        // 未検収売上・検収平均日数（R4.3）。母集団は同一のscope（契約ID集合）で揃える（HRは0）。
        long unacceptedSales = 0L;
        double avgAcceptanceDays = 0.0;
        if (acceptanceMapper != null && !com.ses.common.util.SecurityUtils.isHrRole()) {
            List<Long> scopeContractIds = kpiScopeContractIds(kpiContracts, scopeSnapshot);
            java.math.BigDecimal unaccepted = acceptanceMapper.sumUnacceptedSales(scopeContractIds);
            if (unaccepted != null) {
                unacceptedSales = unaccepted.longValue();
            }
            List<com.ses.dto.acceptance.AcceptanceDurationRow> durations =
                    acceptanceMapper.selectAcceptanceDurations(scopeContractIds);
            if (durations != null && !durations.isEmpty()) {
                long totalDays = 0;
                for (com.ses.dto.acceptance.AcceptanceDurationRow row : durations) {
                    if (row.getSubmittedAt() != null && row.getAcceptedAt() != null) {
                        totalDays += java.time.Duration.between(row.getSubmittedAt(), row.getAcceptedAt()).toDays();
                    }
                }
                avgAcceptanceDays = (double) totalDays / durations.size();
            }
        }

        DashboardSummaryDto.KpiDto kpi = DashboardSummaryDto.KpiDto.builder()
                .utilization(Math.round(utilization * 10.0) / 10.0)
                .utilizationTrend(utilizationTrend)
                .benchCount((int) benchCount)
                .revenue(totalRevenue)
                .revenueTrend(revenueTrend)
                .profitTrend(costVisible ? profitTrend : null)
                .scopeType(scopeType)
                .scopeDisplayName(scopeDisplayName)
                .unacceptedSales(unacceptedSales)
                .avgAcceptanceDays(Math.round(avgAcceptanceDays * 10.0) / 10.0)
                .build();
        kpi.setProfitMargin(costVisible ? Math.round(profitMargin * 10.0) / 10.0 : null);

        DashboardSummaryDto.StatusChartDto statusChart = DashboardSummaryDto.StatusChartDto.builder()
                .labels(Arrays.asList("稼動中", "Bench", "退場予定", "提案中"))
                .data(Arrays.asList((int)activeCount, (int)benchCount, (int)retiringCount, (int)proposingCount))
                .build();

        DashboardSummaryDto.ChartsDto charts = DashboardSummaryDto.ChartsDto.builder()
                .revenue(revenueChart)
                .status(statusChart)
                .build();

        // 3. Retiring Engineers List
        List<DashboardSummaryDto.RetiringEngineerDto> retiringList = new ArrayList<>();
        DateTimeFormatter dtf = DateTimeFormatter.ofPattern("yyyy/MM/dd");

        if (!retiringEngineerIds.isEmpty()) {
            List<Long> engineerIds = retiringContracts.stream()
                    .map(Contract::getEngineerId)
                    .filter(retiringEngineerIds::contains)
                    .distinct()
                    .collect(Collectors.toList());
            List<Long> projectIds = retiringContracts.stream()
                    .filter(c -> retiringEngineerIds.contains(c.getEngineerId()))
                    .map(Contract::getProjectId)
                    .filter(Objects::nonNull)
                    .distinct()
                    .collect(Collectors.toList());

            Map<Long, Engineer> engineerMap = engineerIds.isEmpty() ? Collections.emptyMap() :
                    engineerMapper.selectBatchIds(engineerIds).stream().collect(Collectors.toMap(Engineer::getId, e -> e));
            Map<Long, Project> projectMap = projectIds.isEmpty() ? Collections.emptyMap() : projectMapper.selectBatchIds(projectIds).stream().collect(Collectors.toMap(Project::getId, p -> p));

            List<EngineerSkillDetailDto> topSkills = engineerSkillMapper.selectTopSkillCandidates(engineerIds);
            if (topSkills == null) {
                topSkills = Collections.emptyList();
            }
            Map<Long, String> topSkillMap = topSkills.stream()
                    .collect(Collectors.toMap(EngineerSkillDetailDto::getEngineerId, EngineerSkillDetailDto::getSkillName, (s1, s2) -> s1));

            QueryWrapper<com.ses.entity.Proposal> proposingQuery = new QueryWrapper<com.ses.entity.Proposal>()
                    .in("engineer_id", engineerIds)
                    .notIn("status", "成約", "見送り");
            applyIdFilter(proposingQuery, "id", scopeSnapshot == null ? null : scopeSnapshot.proposalIds());
            Map<Long, Long> proposingMap = proposalMapper.selectList(proposingQuery).stream()
                    .collect(Collectors.groupingBy(com.ses.entity.Proposal::getEngineerId, Collectors.counting()));

            for (Contract c : retiringContracts) {
                Engineer e = engineerMap.get(c.getEngineerId());
                Project p = projectMap.get(c.getProjectId());
                
                if (e != null) {
                    int daysLeft = (int) ChronoUnit.DAYS.between(now, c.getEndDate());
                    String skill = topSkillMap.getOrDefault(e.getId(), "-");
                    long proposals = proposingMap.getOrDefault(e.getId(), 0L);
                    
                    DashboardSummaryDto.RetiringEngineerDto dto = DashboardSummaryDto.RetiringEngineerDto.builder()
                            .id(e.getId())
                            .name(e.getFullName())
                            .initial(e.getInitialName())
                            .skill(skill)
                            .project(p != null ? p.getProjectName() : "不明")
                            .date(c.getEndDate().format(dtf))
                            .daysLeft(Math.max(0, daysLeft))
                            .proposals((int) proposals)
                            .build();
                    retiringList.add(dto);
                }
            }
        }

        int retiringTotal = retiringList.size();
        // 画面上の退場予定表は Top10。全件は retiringTotal と同一期間の「すべて見る」リンクへ。
        if (retiringList.size() > 10) {
            retiringList = new ArrayList<>(retiringList.subList(0, 10));
        }

        return DashboardSummaryDto.builder()
                .kpi(kpi)
                .charts(charts)
                .retiring(retiringList)
                .retiringTotal(retiringTotal)
                .retiringFrom(now.toString())
                .retiringTo(next30Days.toString())
                .build();
    }

    /** ステージ→受注確率(%)のマップを config から解決する。 */
    private Map<String, BigDecimal> loadWinRates() {
        Map<String, BigDecimal> rates = new LinkedHashMap<>();
        rates.put(StatusConstants.PROPOSAL_DOCUMENT_SCREENING,
                systemConfigService.getDecimal("forecast.win-rate.screening", new BigDecimal("20")));
        rates.put(StatusConstants.PROPOSAL_FIRST_INTERVIEW,
                systemConfigService.getDecimal("forecast.win-rate.first-interview", new BigDecimal("40")));
        rates.put(StatusConstants.PROPOSAL_SECOND_INTERVIEW,
                systemConfigService.getDecimal("forecast.win-rate.second-interview", new BigDecimal("60")));
        rates.put(StatusConstants.PROPOSAL_WAITING_RESULT,
                systemConfigService.getDecimal("forecast.win-rate.awaiting", new BigDecimal("80")));
        return rates;
    }

    /**
     * オープン提案の月あたり加重売上見込み合計を計算する（純関数・テスト容易化のため static）。
     * 提案ごとに 提示単価 × 確率% ÷ 100 を円未満切り捨て（DOWN）で合算する
     * （合算後には丸めない——件数内訳と一致させるため）。
     * NULL 単価・未知ステータス（rates に無い）は 0 として扱う。
     */
    static long computePipelinePerMonth(List<Proposal> openProposals, Map<String, BigDecimal> rates) {
        if (openProposals == null) {
            return 0L;
        }
        long sum = 0L;
        for (Proposal p : openProposals) {
            if (p.getProposedUnitPrice() == null) {
                continue;
            }
            BigDecimal rate = rates.getOrDefault(p.getStatus(), BigDecimal.ZERO);
            sum += p.getProposedUnitPrice()
                    .multiply(rate)
                    .divide(BigDecimal.valueOf(100), 0, RoundingMode.DOWN)
                    .longValue();
        }
        return sum;
    }

    /**
     * 月ラベル用の locale。出荷する4言語（ja/en/zh-CN/ko）以外は基底の日本語へ落とし、
     * MessageSource のフォールバック（基底バンドル＝日本語）と表示言語を揃える。
     */
    static java.util.Locale supportedLabelLocale(java.util.Locale locale) {
        if (locale == null) {
            return java.util.Locale.JAPANESE;
        }
        return switch (locale.getLanguage()) {
            case "en" -> java.util.Locale.ENGLISH;
            case "zh" -> java.util.Locale.SIMPLIFIED_CHINESE;
            case "ko" -> java.util.Locale.KOREAN;
            default -> java.util.Locale.JAPANESE;
        };
    }

    private List<YearMonth> buildFiscalYearMonths(int fiscalYear) {
        List<YearMonth> months = new ArrayList<>();
        YearMonth start = YearMonth.of(fiscalYear, 4);
        for (int i = 0; i < 12; i++) {
            months.add(start.plusMonths(i));
        }
        return months;
    }

    private List<YearMonth> buildTrailingMonths(int count, LocalDate asOf) {
        List<YearMonth> months = new ArrayList<>();
        YearMonth current = YearMonth.from(asOf);
        for (int i = count - 1; i >= 0; i--) {
            months.add(current.minusMonths(i));
        }
        return months;
    }

    /**
     * データスコープ・組織スコープ適用済みの契約一覧を返す。許可契約が空なら空リスト。
     * KPI・チャート・粗利分析が同じ母集団を見るための共通経路。
     *
     * <p>R3.3 は export/notification と並んで dashboard にも同じ組織scopeを求める。
     * 部門責任者のKPIが全社値のままだと、R4「上長が配下のKPIだけを閲覧できる」が成立しない。
     */
    /** KPIのscope母集団（契約ID）。unscopedならnull=全件。 */
    private List<Long> kpiScopeContractIds(List<Contract> contracts) {
        return kpiScopeContractIds(contracts, null);
    }

    private List<Long> kpiScopeContractIds(List<Contract> contracts, EffectiveScopeSnapshot scopeSnapshot) {
        if (scopeSnapshot != null) {
            if (scopeSnapshot.contractIds() == null
                    && "COMPANY_WIDE".equals(scopeSnapshot.scopeType())) {
                return null;
            }
            return contracts == null ? List.of() : contracts.stream().map(Contract::getId).toList();
        }
        if (!dataScopeService.isScoped()
                && (organizationScopeService == null || organizationScopeService.hasFullAccess())) {
            return null; // 全件
        }
        if (contracts == null || contracts.isEmpty()) {
            return java.util.List.of();
        }
        return contracts.stream().map(Contract::getId).collect(java.util.stream.Collectors.toList());
    }

    private List<Contract> scopedContracts(QueryWrapper<Contract> query) {
        return scopedContracts(query, serverToday());
    }

    private List<Contract> scopedContracts(QueryWrapper<Contract> query, LocalDate asOf) {
        return scopedContracts(query, asOf, null);
    }

    private List<Contract> scopedContracts(QueryWrapper<Contract> query, LocalDate asOf, Long legalEntityId) {
        return scopedContracts(query, asOf, legalEntityId, null);
    }

    private List<Contract> scopedContracts(QueryWrapper<Contract> query, LocalDate asOf, Long legalEntityId,
                                           EffectiveScopeSnapshot scopeSnapshot) {
        if (legalEntityId != null) {
            query.eq("legal_entity_id", legalEntityId);
        }
        Set<Long> allowed = scopeSnapshot == null ? effectiveContractIds(asOf) : scopeSnapshot.contractIds();
        if (allowed != null) {
            if (allowed.isEmpty()) {
                return Collections.emptyList();
            }
            query.in("id", allowed);
        }
        if (scopeSnapshot != null) {
            applyIdFilter(query, "engineer_id", scopeSnapshot.engineerIds());
            applyIdFilter(query, "project_id", scopeSnapshot.projectIds());
            applyIdFilter(query, "customer_id", scopeSnapshot.customerIds());
        }
        return contractMapper.selectListForTenant(query,
                AccountingTenantContextHolder.requireTenantContext());
    }

    /**
     * 契約の実効母集団。nullは「制限なし」。組織scopeとDataScopeは同一ID母集団同士の積集合にする
     * （{@code OrganizationScopeService} の結合規則）。
     */
    private Set<Long> effectiveContractIds() {
        return effectiveContractIds(serverToday());
    }

    private Set<Long> effectiveContractIds(LocalDate asOf) {
        Set<Long> dataIds = dataScopeService != null && dataScopeService.isScoped()
                ? dataScopeService.allowedContractIds(asOf) : null;
        if (organizationScopeService == null || organizationScopeService.hasFullAccess()) {
            return dataIds;
        }
        return organizationScopeService.intersectWithDataScope(
                organizationScopeService.allowedContractIds(asOf), dataIds);
    }

    /** 要員の実効母集団。nullは「制限なし」。 */
    private Set<Long> effectiveEngineerIds() {
        return effectiveEngineerIds(serverToday());
    }

    private Set<Long> effectiveEngineerIds(LocalDate asOf) {
        return effectiveEngineerIds(asOf, null);
    }

    private Set<Long> effectiveEngineerIds(LocalDate asOf, EffectiveScopeSnapshot scopeSnapshot) {
        if (scopeSnapshot != null) {
            return scopeSnapshot.engineerIds();
        }
        Set<Long> dataIds = dataScopeService != null && dataScopeService.isScoped()
                ? dataScopeService.allowedEngineerIds(asOf) : null;
        if (organizationScopeService == null || organizationScopeService.hasFullAccess()) {
            return dataIds;
        }
        return organizationScopeService.intersectWithDataScope(
                organizationScopeService.allowedEngineerIds(asOf), dataIds);
    }

    @Override
    public List<ContractProfitDto> getProfitAnalysis() {
        return getProfitAnalysisAt(serverToday());
    }

    @Override
    public List<ContractProfitDto> getProfitAnalysis(YearMonth month) {
        if (month == null) {
            return getProfitAnalysis();
        }
        // 対象月末時点のscopeで、その月の契約別粗利を出す（#1163）
        return getProfitAnalysisAt(month.atEndOfMonth(), null, null, month);
    }

    @Override
    public List<ContractProfitDto> getProfitAnalysis(
            CopilotExecutionContext context) {
        EffectiveScopeSnapshot snapshot = requireSnapshot(context);
        return getProfitAnalysisAt(snapshot.asOf(), snapshot.legalEntityId(), snapshot);
    }

    private List<ContractProfitDto> getProfitAnalysisAt(LocalDate asOf) {
        return getProfitAnalysisAt(asOf, null);
    }

    private List<ContractProfitDto> getProfitAnalysisAt(LocalDate asOf, Long legalEntityId) {
        return getProfitAnalysisAt(asOf, legalEntityId, null);
    }

    private List<ContractProfitDto> getProfitAnalysisAt(LocalDate asOf, Long legalEntityId,
                                                        EffectiveScopeSnapshot scopeSnapshot) {
        return getProfitAnalysisAt(asOf, legalEntityId, scopeSnapshot, null);
    }

    private List<ContractProfitDto> getProfitAnalysisAt(LocalDate asOf, Long legalEntityId,
                                                        EffectiveScopeSnapshot scopeSnapshot,
                                                        YearMonth targetMonth) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        // 月指定時は締めた月の終了・解約契約も対象になるためstatusで絞らず、
        // 共通集計基準（MonthlyRevenueCalcService）で対象月該当を判定する（#1163）
        QueryWrapper<Contract> query = targetMonth == null
                ? new QueryWrapper<Contract>().in("status", "稼動中", "終了")
                : new QueryWrapper<Contract>();
        List<Contract> contracts = scopedContracts(query, asOf, legalEntityId, scopeSnapshot);
        Map<Long, MonthlyRevenueCalcService.ContractAmount> amountByContract = Collections.emptyMap();
        if (targetMonth != null) {
            List<Long> contractIds = contracts.stream().map(Contract::getId)
                    .filter(Objects::nonNull).toList();
            Map<Long, WorkRecord> confirmed = contractIds.isEmpty() ? Collections.emptyMap()
                    : workRecordMapper.selectConfirmedByWorkMonthsAndContractIdsForTenant(
                            List.of(targetMonth.toString()), contractIds, tenantId)
                            .stream().collect(Collectors.toMap(WorkRecord::getContractId, w -> w, (w1, w2) -> w1));
            contracts = contracts.stream()
                    .filter(c -> monthlyRevenueCalcService.isTargetInMonthWithActual(
                            c, targetMonth, confirmed.get(c.getId())))
                    .collect(Collectors.toList());
            amountByContract = monthlyRevenueCalcService.resolveContractAmountBatch(
                    contracts, confirmed, targetMonth);
        }
        List<ContractProfitDto> result = new ArrayList<>();

        List<Long> engineerIds = contracts.stream()
                .map(Contract::getEngineerId)
                .filter(Objects::nonNull)
                .distinct()
                .collect(Collectors.toList());
        List<Long> projectIds = contracts.stream()
                .map(Contract::getProjectId)
                .filter(Objects::nonNull)
                .distinct()
                .collect(Collectors.toList());

        Map<Long, Engineer> engineerMap = engineerIds.isEmpty() ? Collections.emptyMap() :
                (legalEntityId == null
                        ? engineerMapper.selectBatchIds(engineerIds)
                        : engineerMapper.selectList(new QueryWrapper<Engineer>()
                                .in("id", engineerIds)
                                .eq("legal_entity_id", legalEntityId)))
                        .stream().collect(Collectors.toMap(Engineer::getId, e -> e));
        Map<Long, Project> projectMap = projectIds.isEmpty() ? Collections.emptyMap() :
                (legalEntityId == null
                        ? projectMapper.selectBatchIds(projectIds)
                        : projectMapper.selectList(new QueryWrapper<Project>()
                                .in("id", projectIds)
                                .eq("legal_entity_id", legalEntityId)))
                        .stream().collect(Collectors.toMap(Project::getId, p -> p));

        for (Contract c : contracts) {
            Engineer e = c.getEngineerId() != null ? engineerMap.get(c.getEngineerId()) : null;
            Project p = c.getProjectId() != null ? projectMap.get(c.getProjectId()) : null;

            MonthlyRevenueCalcService.ContractAmount amount = amountByContract.get(c.getId());
            long sell = amount != null ? amount.getSales().longValue()
                    : (c.getSellingPrice() != null ? c.getSellingPrice().longValue() : 0L);
            long cost = amount != null ? amount.getCost().longValue()
                    : (c.getCostPrice() != null ? c.getCostPrice().longValue() : 0L);
            long grossProfit = sell - cost;
            String rateStr = "N/A";

            if (sell > 0) {
                double rate = (double) grossProfit / sell * 100;
                rateStr = String.format("%.1f%%", rate);
            }

            ContractProfitDto dto = new ContractProfitDto();
            dto.setContractNo(c.getContractNo());
            dto.setEngineerName(e != null ? e.getFullName() : "不明");
            dto.setProjectName(p != null ? p.getProjectName() : "不明");
            dto.setSellingPrice(sell);
            dto.setCostPrice(cost);
            dto.setGrossProfitAmount(grossProfit);
            dto.setGrossProfitRate(rateStr);
            dto.setStartDate(c.getStartDate());
            if (targetMonth != null) {
                dto.setTargetMonth(targetMonth.toString());
                dto.setActual(amount != null && amount.isActual());
            }

            result.add(dto);
        }

        // Sort by StartDate desc
        result.sort(Comparator.comparing(ContractProfitDto::getStartDate,
                Comparator.nullsLast(Comparator.reverseOrder())));

        return result;
    }

    private LocalDate serverToday() {
        Clock source = clock == null ? Clock.system(ZoneId.of("Asia/Tokyo")) : clock;
        return LocalDate.ofInstant(source.instant(), ZoneId.of("Asia/Tokyo"));
    }

    private EffectiveScopeSnapshot requireSnapshot(CopilotExecutionContext context) {
        if (context == null) {
            throw com.ses.common.exception.BusinessException.of(403, "EXECUTION_CONTEXT_REQUIRED");
        }
        EffectiveScopeSnapshot snapshot = context.effectiveScopeSnapshot();
        if (snapshot == null) {
            throw com.ses.common.exception.BusinessException.of(403, "EXECUTION_CONTEXT_REQUIRED");
        }
        if (context.scope() != snapshot.scope()
                || !context.tenantId().equals(snapshot.tenantId())
                || !context.legalEntityId().equals(snapshot.legalEntityId())
                || !context.asOfDate().equals(snapshot.asOf())) {
            throw com.ses.common.exception.BusinessException.of(403, "EXECUTION_CONTEXT_SCOPE_MISMATCH");
        }
        return snapshot;
    }

    private void applyIdFilter(QueryWrapper<?> query, String column, Set<Long> ids) {
        if (ids == null) {
            return;
        }
        if (ids.isEmpty()) {
            query.apply("1 = 0");
        } else {
            query.in(column, ids);
        }
    }
}
