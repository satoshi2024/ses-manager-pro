package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.dto.analytics.BenchEngineerDto;
import com.ses.dto.analytics.ContractDateRangeDto;
import com.ses.dto.analytics.EngineerCreatedAtDto;
import com.ses.dto.analytics.UtilizationPointDto;
import com.ses.dto.engineer.EngineerSkillDetailDto;
import com.ses.entity.Contract;
import com.ses.entity.Engineer;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.EngineerSkillMapper;
import com.ses.mapper.EngineerSalesMapper;
import com.ses.dto.engineersales.EngineerPrimarySalesDto;
import com.ses.service.AnalyticsService;
import com.ses.service.SystemConfigService;
import com.ses.service.UtilizationCalcService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class AnalyticsServiceImpl implements AnalyticsService {

    private final EngineerMapper engineerMapper;
    private final ContractMapper contractMapper;
    private final EngineerSkillMapper engineerSkillMapper;
    private final EngineerSalesMapper engineerSalesMapper;
    private final SystemConfigService systemConfigService;
    private final UtilizationCalcService utilizationCalcService;

    /** 母集団をダッシュボードと揃えるためのデータスコープ（未配線のsliceテストでは制限なし）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.DataScopeService dataScopeService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.OrganizationScopeService organizationScopeService;

    @Override
    public List<UtilizationPointDto> utilizationTrend(int months) {
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        // Engineer/Contract の全カラムではなく、集計に必要な列だけを取得する軽量プロジェクション
        // （remarks等の大きな列を含む全件ロードを避け、大量データ時のメモリ使用量を抑える）。
        // ステータス絞り込み（稼動中/準備中/終了 = UtilizationCalcService の対象）もSQL側で行う。
        // 母集団はダッシュボードと揃える: tenantで絞り、データ/組織スコープが効くロールでは
        // スコープ内の要員だけを数える（絞らないと当月値が画面間で一致しない）。
        List<EngineerCreatedAtDto> allEngineers = engineerMapper.selectCreatedAtOnly(tenantId);
        // 営業は本人の担当要員だけで数える（#1770）。待機要員・空き予定の一覧は提案の仕事に要るため絞らない。
        java.util.Set<Long> allowedEngineerIds = com.ses.service.security.EffectiveScopeIds.figureEngineerIds(
                dataScopeService, organizationScopeService, LocalDate.now());
        if (allowedEngineerIds != null) {
            allEngineers = allEngineers.stream()
                    .filter(e -> allowedEngineerIds.contains(e.getId()))
                    .toList();
        }
        List<ContractDateRangeDto> allContracts = contractMapper.selectActiveDateRanges(tenantId);

        // 稼働判定はダッシュボード・将来稼働率予測（FR-07）と同じ共通基準へ委ねる（#247）。
        // 独自判定（月末時点で有効か等）を持つと当月値が画面間で一致しなくなるため、
        // 軽量射影を Contract へ写して contractsByEngineer を作り、calc() に渡す。
        Map<Long, List<Contract>> contractsByEngineer = new java.util.HashMap<>();
        for (ContractDateRangeDto dto : allContracts) {
            if (dto.getEngineerId() == null || dto.getStartDate() == null) {
                continue;
            }
            Contract contract = new Contract();
            contract.setEngineerId(dto.getEngineerId());
            contract.setStartDate(dto.getStartDate());
            contract.setEndDate(dto.getEndDate());
            contract.setStatus(dto.getStatus());
            contract.setAutoRenew(dto.getAutoRenew());
            contract.setRenewalDecision(dto.getRenewalDecision());
            contractsByEngineer.computeIfAbsent(dto.getEngineerId(), k -> new ArrayList<>()).add(contract);
        }
        boolean assumeRenew = UtilizationCalcService.resolveAssumeRenew(systemConfigService);

        // 在籍開始の推定日: 登録日(created_at)と最古の対象契約の開始日のうち早い方。
        // データ移行・一括登録では契約開始日より後に要員が登録されることがあり、
        // created_atだけで母数を絞ると、過去月に稼働中の契約がある要員まで在籍数から外れて
        // 稼働数 > 在籍数（稼働率・契約なし数が算出不能）になってしまう（#170）。
        // 契約が存在する以上、その開始時点では在籍していたとみなす。
        Map<Long, LocalDate> earliestContractStart = new java.util.HashMap<>();
        contractsByEngineer.forEach((engineerId, contracts) -> contracts.stream()
                .map(Contract::getStartDate)
                .min(Comparator.naturalOrder())
                .ifPresent(start -> earliestContractStart.put(engineerId, start)));

        List<YearMonth> targetMonths = buildTrailingMonths(months);
        List<UtilizationPointDto> result = new ArrayList<>();

        for (YearMonth ym : targetMonths) {
            LocalDate monthEnd = ym.atEndOfMonth();
            LocalDateTime monthEndDateTime = LocalDateTime.of(monthEnd, LocalTime.of(23, 59, 59));

            // その月の在籍要員（在籍開始推定で絞った母数）。論理削除済み要員は、過去月については
            // 従来どおり「その月に稼働していた／月末より後に更新された」場合だけ残すため、稼働判定
            // （共通基準の isActiveInMonth）を先に求めてから削除済みを絞る。
            // 当月はダッシュボード（論理削除を除く母集団）と揃えて削除済みを数えない。
            List<Engineer> enrolledEngineers = new ArrayList<>();
            for (EngineerCreatedAtDto e : allEngineers) {
                LocalDate enrolledFrom = earliestContractStart.get(e.getId());
                if (e.getCreatedAt() != null
                        && (enrolledFrom == null || e.getCreatedAt().toLocalDate().isBefore(enrolledFrom))) {
                    enrolledFrom = e.getCreatedAt().toLocalDate();
                }
                if (enrolledFrom == null || enrolledFrom.isAfter(monthEnd)) {
                    continue;
                }
                boolean deleted = e.getDeletedFlag() != null && e.getDeletedFlag() != 0;
                if (deleted && ym.equals(YearMonth.now())) {
                    continue;
                }
                if (deleted
                        && !utilizationCalcService.isActiveInMonth(
                                contractsByEngineer.getOrDefault(e.getId(), Collections.emptyList()),
                                ym, assumeRenew)
                        && !(e.getUpdatedAt() != null && e.getUpdatedAt().isAfter(monthEndDateTime))) {
                    continue;
                }
                Engineer engineer = new Engineer();
                engineer.setId(e.getId());
                engineer.setResignedAt(e.getResignedAt());
                enrolledEngineers.add(engineer);
            }

            UtilizationCalcService.UtilizationSnapshot snapshot = utilizationCalcService.calc(
                    ym, enrolledEngineers, contractsByEngineer, assumeRenew);

            UtilizationPointDto dto = new UtilizationPointDto();
            dto.setYearMonth(ym.toString());
            dto.setLabel(ym.getMonthValue() + "月");
            dto.setActiveCount(snapshot.getWorkingCount());
            dto.setBenchCount(snapshot.getBenchCount());
            dto.setTotalCount(snapshot.getTotalCount());
            // 在籍0人の月は稼働率を出さない（calc の 0.0 と区別する）
            dto.setUtilizationRate(snapshot.getTotalCount() > 0 ? snapshot.getUtilizationRate() : null);
            result.add(dto);
        }

        return result;
    }

    /** 要員の実効母集団（ダッシュボードの effectiveEngineerIds と同じ解決）。nullは「制限なし」。 */
    private java.util.Set<Long> effectiveEngineerIds(LocalDate asOf) {
        java.util.Set<Long> dataIds = dataScopeService != null && dataScopeService.isScoped()
                ? dataScopeService.allowedEngineerIds(asOf) : null;
        if (organizationScopeService == null || organizationScopeService.hasFullAccess()) {
            return dataIds;
        }
        return organizationScopeService.intersectWithDataScope(
                organizationScopeService.allowedEngineerIds(asOf), dataIds);
    }

    @Override
    public List<BenchEngineerDto> benchList() {
        // 稼働率推移・ダッシュボードと同じ実効母集団（組織scope ∩ DataScope）で絞る（#625）。
        // 絞らないと、範囲が限定されるマネージャーに全社のBench要員の氏名・希望単価が返る。
        java.util.Set<Long> allowedEngineerIds = effectiveEngineerIds(LocalDate.now());
        if (allowedEngineerIds != null && allowedEngineerIds.isEmpty()) {
            return Collections.emptyList();
        }
        LambdaQueryWrapper<Engineer> benchQuery =
                new LambdaQueryWrapper<Engineer>().eq(Engineer::getStatus, "Bench")
                        .isNull(Engineer::getResignedAt);
        if (allowedEngineerIds != null) {
            benchQuery.in(Engineer::getId, allowedEngineerIds);
        }
        List<Engineer> benchEngineers = engineerMapper.selectList(benchQuery);

        if (benchEngineers.isEmpty()) {
            return Collections.emptyList();
        }

        List<Long> engineerIds = benchEngineers.stream().map(Engineer::getId).collect(Collectors.toList());
        List<Contract> contracts = contractMapper.selectListForTenant(
                new LambdaQueryWrapper<Contract>().in(Contract::getEngineerId, engineerIds),
                AccountingTenantContextHolder.requireTenantContext());
        
        List<EngineerPrimarySalesDto> primarySales = engineerSalesMapper.selectActivePrimaryByEngineerIds(engineerIds);
        Map<Long, EngineerPrimarySalesDto> primarySalesMap = primarySales.stream()
                .collect(Collectors.toMap(EngineerPrimarySalesDto::getEngineerId, p -> p));

        Map<Long, List<Contract>> contractsByEngineer = contracts.stream()
                .filter(c -> c.getEngineerId() != null)
                .collect(Collectors.groupingBy(Contract::getEngineerId));

        LocalDate today = LocalDate.now();
        List<BenchEngineerDto> result = new ArrayList<>();

        for (Engineer e : benchEngineers) {
            List<Contract> engineerContracts = contractsByEngineer.getOrDefault(e.getId(), Collections.emptyList());

            LocalDate referenceDate = engineerContracts.stream()
                    .filter(c -> !com.ses.common.constant.StatusConstants.CONTRACT_PREPARING.equals(c.getStatus()) && !com.ses.common.constant.StatusConstants.CONTRACT_CANCELLED.equals(c.getStatus()))
                    .filter(c -> c.getStartDate() != null && !c.getStartDate().isAfter(today))
                    .map(Contract::getEndDate)
                    .filter(java.util.Objects::nonNull)
                    .max(Comparator.naturalOrder())
                    .orElseGet(() -> e.getCreatedAt() != null ? e.getCreatedAt().toLocalDate() : today);

            int benchDays = Math.max(0, (int) ChronoUnit.DAYS.between(referenceDate, today));

            BenchEngineerDto dto = new BenchEngineerDto();
            dto.setEngineerId(e.getId());
            dto.setFullName(e.getFullName());
            // 氏名アイコン用イニシャル。未設定の要員は要員一覧（engineer.js）と同じく氏名の先頭1文字で代替する
            if (e.getInitialName() != null && !e.getInitialName().isBlank()) {
                dto.setInitial(e.getInitialName());
            } else if (e.getFullName() != null && !e.getFullName().isBlank()) {
                String trimmedName = e.getFullName().trim();
                dto.setInitial(new String(Character.toChars(trimmedName.codePointAt(0))));
            }
            dto.setBenchDays(benchDays);
            dto.setExpectedUnitPrice(e.getExpectedUnitPrice());
            dto.setAvailableDate(e.getAvailableDate());
            dto.setSkillNames(resolveSkillNames(e.getId()));
            
            EngineerPrimarySalesDto salesDto = primarySalesMap.get(e.getId());
            if (salesDto != null) {
                dto.setPrimarySalesUserId(salesDto.getSalesUserId());
                dto.setPrimarySalesUserName(salesDto.getSalesUserName());
            }
            
            result.add(dto);
        }

        result.sort(Comparator.comparingInt(BenchEngineerDto::getBenchDays).reversed());
        return result;
    }

    private List<String> resolveSkillNames(Long engineerId) {
        try {
            List<EngineerSkillDetailDto> details = engineerSkillMapper.selectDetailByEngineerId(engineerId);
            if (details == null || details.isEmpty()) {
                return Collections.emptyList();
            }
            return details.stream()
                    .map(EngineerSkillDetailDto::getSkillName)
                    .filter(java.util.Objects::nonNull)
                    .collect(Collectors.toList());
        } catch (Exception ex) {
            // P1(スキル管理)未導入・データ不整合の場合でも分析画面は表示できるようにする
            return Collections.emptyList();
        }
    }

    private List<YearMonth> buildTrailingMonths(int count) {
        List<YearMonth> months = new ArrayList<>();
        YearMonth current = YearMonth.from(LocalDate.now());
        for (int i = count - 1; i >= 0; i--) {
            months.add(current.minusMonths(i));
        }
        return months;
    }

    @Override
    public com.ses.dto.analytics.AvailabilityTimelineDto getAvailabilityTimeline(String fromMonth, String toMonth, Long skillId, Long salesUserId) {
        // 期間の前後チェック（開始月 > 終了月は入力エラー。要員が0件でも先に弾く）
        YearMonth fromYearMonth = com.ses.common.util.DateUtils.parseYearMonth(fromMonth);
        YearMonth toYearMonth = com.ses.common.util.DateUtils.parseYearMonth(toMonth);
        if (fromYearMonth.isAfter(toYearMonth)) {
            throw com.ses.common.exception.BusinessException.of(400, "error.availability.invalidPeriod");
        }
        LocalDate fromDate = fromYearMonth.atDay(1);
        LocalDate toDate = toYearMonth.atEndOfMonth();

        LambdaQueryWrapper<Engineer> eqw = new LambdaQueryWrapper<>();
        eqw.eq(Engineer::getDeletedFlag, 0).isNull(Engineer::getResignedAt)
                .apply(com.ses.common.constant.StatusConstants.ENGINEER_NOT_INTERNAL_SQL);
        // Bench一覧と同じ実効母集団（#625）。空集合はSQL側で0件にする。
        java.util.Set<Long> allowedEngineerIds = effectiveEngineerIds(LocalDate.now());
        if (allowedEngineerIds != null) {
            if (allowedEngineerIds.isEmpty()) {
                eqw.eq(Engineer::getId, -1L);
            } else {
                eqw.in(Engineer::getId, allowedEngineerIds);
            }
        }

        List<Engineer> allEngineers = engineerMapper.selectList(eqw);

        if (skillId != null && !allEngineers.isEmpty()) {
            List<com.ses.entity.EngineerSkill> skills = engineerSkillMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<com.ses.entity.EngineerSkill>().eq("skill_id", skillId));
            Set<Long> engIds = skills.stream().map(com.ses.entity.EngineerSkill::getEngineerId).collect(Collectors.toSet());
            allEngineers = allEngineers.stream().filter(e -> engIds.contains(e.getId())).collect(Collectors.toList());
        }

        if (salesUserId != null && !allEngineers.isEmpty()) {
            List<Long> currentEngIds = allEngineers.stream().map(Engineer::getId).collect(Collectors.toList());
            List<EngineerPrimarySalesDto> primarySales = engineerSalesMapper.selectActivePrimaryByEngineerIds(currentEngIds);
            Set<Long> engIds = primarySales.stream().filter(s -> salesUserId.equals(s.getSalesUserId())).map(EngineerPrimarySalesDto::getEngineerId).collect(Collectors.toSet());
            allEngineers = allEngineers.stream().filter(e -> engIds.contains(e.getId())).collect(Collectors.toList());
        }

        if (allEngineers.isEmpty()) {
            com.ses.dto.analytics.AvailabilityTimelineDto dto = new com.ses.dto.analytics.AvailabilityTimelineDto();
            dto.setEngineers(Collections.emptyList());
            return dto;
        }

        List<Long> engineerIds = allEngineers.stream().map(Engineer::getId).collect(Collectors.toList());
        List<Contract> contracts = contractMapper.selectListForTenant(new LambdaQueryWrapper<Contract>()
                .in(Contract::getEngineerId, engineerIds)
                .and(wrapper -> wrapper
                        // 準備中は「稼働予定」として稼働中と分けて出す（当月の稼働には数えない。UtilizationCalcService と同じ）。
                        .in(Contract::getStatus, java.util.Arrays.asList("稼動中", "準備中", "終了"))
                        .le(Contract::getStartDate, toDate)
                        .and(w2 -> w2.isNull(Contract::getEndDate).or().ge(Contract::getEndDate, fromDate))
                )
                .orderByAsc(Contract::getStartDate), AccountingTenantContextHolder.requireTenantContext());

        Map<Long, List<Contract>> contractsByEngineer = contracts.stream()
                .collect(Collectors.groupingBy(Contract::getEngineerId));

        Set<Long> renewedFromContractIds = contracts.stream()
                .filter(c -> c.getRenewedFromContractId() != null)
                .map(Contract::getRenewedFromContractId)
                .collect(Collectors.toSet());

        int noticeDays = systemConfigService.getInt("notice.contract-end-days", 30);
        LocalDate today = LocalDate.now();
        LocalDate noticeThreshold = today.plusDays(noticeDays);

        List<com.ses.dto.analytics.EngineerTimelineDto> timelines = new ArrayList<>();
        for (Engineer eng : allEngineers) {
            com.ses.dto.analytics.EngineerTimelineDto edto = new com.ses.dto.analytics.EngineerTimelineDto();
            edto.setId(eng.getId());
            edto.setName(eng.getFullName());

            List<Contract> engContracts = contractsByEngineer.getOrDefault(eng.getId(), Collections.emptyList());
            List<com.ses.dto.analytics.TimelineBarDto> bars = new ArrayList<>();

            boolean endingSoon = false;

            for (Contract c : engContracts) {
                boolean planned = "準備中".equals(c.getStatus());
                LocalDate start = c.getStartDate();
                if (planned && !start.isAfter(today)) {
                    // 開始日を過ぎても準備中のままなら、今日までは稼働していない。
                    start = today.plusDays(1);
                    if (c.getEndDate() != null && c.getEndDate().isBefore(start)) {
                        continue;
                    }
                }
                com.ses.dto.analytics.TimelineBarDto bar = new com.ses.dto.analytics.TimelineBarDto();
                bar.setStart(start);
                bar.setEnd(c.getEndDate());
                bar.setContractId(c.getId());
                bar.setType(planned ? "planned" : "contracted");
                bars.add(bar);

                if ("稼動中".equals(c.getStatus())) {
                    if (c.getEndDate() != null && !c.getEndDate().isBefore(today) && !c.getEndDate().isAfter(noticeThreshold)) {
                        if (!renewedFromContractIds.contains(c.getId())) {
                            endingSoon = true;
                        }
                    }
                }
            }

            if ("Bench".equals(eng.getStatus())
                    || bars.stream().noneMatch(b -> "contracted".equals(b.getType()))) {
                // Determine available period
                LocalDate availableFrom = eng.getAvailableDate() != null ? eng.getAvailableDate() : today;
                bars.addAll(availableGaps(availableFrom, bars));
            } else {
                // If last contract has end date, mark available after that
                Contract lastContract = engContracts.get(engContracts.size() - 1);
                if (lastContract.getEndDate() != null && lastContract.getEndDate().isBefore(toDate)) {
                    com.ses.dto.analytics.TimelineBarDto bar = new com.ses.dto.analytics.TimelineBarDto();
                    bar.setStart(lastContract.getEndDate().plusDays(1));
                    bar.setType("available");
                    bars.add(bar);
                }
            }

            edto.setBars(bars);
            edto.setEndingSoon(endingSoon);
            timelines.add(edto);
        }

        final java.util.Map<Long, Engineer> engMap = allEngineers.stream().collect(Collectors.toMap(Engineer::getId, e -> e));
        // Sort: endingSoon first, then Bench (status='Bench'), then others
        timelines.sort((t1, t2) -> {
            if (t1.isEndingSoon() != t2.isEndingSoon()) {
                return t1.isEndingSoon() ? -1 : 1;
            }
            Engineer e1 = engMap.get(t1.getId());
            Engineer e2 = engMap.get(t2.getId());
            boolean b1 = e1 != null && "Bench".equals(e1.getStatus());
            boolean b2 = e2 != null && "Bench".equals(e2.getStatus());
            if (b1 != b2) {
                return b1 ? -1 : 1;
            }
            return t1.getName().compareTo(t2.getName());
        });

        com.ses.dto.analytics.AvailabilityTimelineDto result = new com.ses.dto.analytics.AvailabilityTimelineDto();
        result.setEngineers(timelines);
        return result;
    }

    /** 空き開始日以降で、契約（稼働中・稼働予定）と重ならない期間だけを空きバーにする。最後の空きは終わり無し。 */
    private static List<com.ses.dto.analytics.TimelineBarDto> availableGaps(
            LocalDate availableFrom, List<com.ses.dto.analytics.TimelineBarDto> busyBars) {
        List<com.ses.dto.analytics.TimelineBarDto> sorted = new ArrayList<>(busyBars);
        sorted.sort(Comparator.comparing(com.ses.dto.analytics.TimelineBarDto::getStart));
        List<com.ses.dto.analytics.TimelineBarDto> gaps = new ArrayList<>();
        LocalDate cursor = availableFrom;
        for (com.ses.dto.analytics.TimelineBarDto busy : sorted) {
            if (busy.getEnd() != null && busy.getEnd().isBefore(cursor)) {
                continue;
            }
            if (busy.getStart().isAfter(cursor)) {
                gaps.add(availableBar(cursor, busy.getStart().minusDays(1)));
            }
            if (busy.getEnd() == null) {
                return gaps;
            }
            cursor = busy.getEnd().plusDays(1);
        }
        gaps.add(availableBar(cursor, null));
        return gaps;
    }

    private static com.ses.dto.analytics.TimelineBarDto availableBar(LocalDate start, LocalDate end) {
        com.ses.dto.analytics.TimelineBarDto bar = new com.ses.dto.analytics.TimelineBarDto();
        bar.setStart(start);
        bar.setEnd(end);
        bar.setType("available");
        return bar;
    }
}
