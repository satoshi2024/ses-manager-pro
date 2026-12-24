package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.entity.StaffingScenario;
import com.ses.entity.StaffingScenarioAllocation;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ProjectPositionMapper;
import com.ses.mapper.StaffingScenarioAllocationMapper;
import com.ses.mapper.StaffingScenarioMapper;
import com.ses.service.staffing.StaffingClock;
import com.ses.service.staffing.StaffingScenarioService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Set;

/**
 * 仮配置シナリオの実装（R3.3・scenario isolation）。
 *
 * <p>本serviceは {@code t_staffing_scenario} / {@code t_staffing_scenario_allocation} のみを
 * 更新し、実データ（t_allocation_plan・契約・提案）へ書き込む経路を持たない。
 * 可視性: owner本人 ＋ shared_flag=1 は閲覧可（組織scopeのfilterはB2で実装）。
 */
@Service
@RequiredArgsConstructor
public class StaffingScenarioServiceImpl implements StaffingScenarioService {

    private final StaffingScenarioMapper scenarioMapper;
    private final StaffingScenarioAllocationMapper allocationMapper;
    private final EngineerMapper engineerMapper;
    private final ProjectPositionMapper positionMapper;
    private final ObjectMapper objectMapper;
    private final org.springframework.beans.factory.ObjectProvider<com.ses.service.security.OrganizationScopeService> organizationScopeProvider;
    private final StaffingClock clock;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StaffingScenario create(StaffingScenario scenario) {
        Long owner = SecurityUtils.currentUserId();
        if (owner == null) {
            throw BusinessException.of(401, "error.authFailed");
        }
        validateName(scenario.getName());
        validateSharedFlag(scenario.getSharedFlag());
        if (scenario.getBaseDate() == null) {
            // 未指定時はtenantタイムゾーンの"今日"を基準日にする（S12-R1-P2-02）
            scenario.setBaseDate(clock.today());
        }
        scenario.setId(null);
        scenario.setOwnerUserId(owner);
        scenario.setSharedFlag(scenario.getSharedFlag() == null ? 0 : scenario.getSharedFlag());
        scenarioMapper.insert(scenario);
        scenario.setEditable(true);
        return scenario;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StaffingScenario update(StaffingScenario scenario) {
        if (scenario.getId() == null) {
            throw BusinessException.of(404, "error.staffing.scenarioNotFound");
        }
        StaffingScenario existing = requireEditable(scenario.getId());
        // 部分更新（#438）: 未送信項目は既存値を保持し、明示送信された項目だけ上書きする。
        // 画面はbaseDateを送らないため、従来は既存基準日をnullで潰して常に400になっていた。
        if (scenario.isNameSpecified()) {
            existing.setName(scenario.getName());
        }
        if (scenario.isBaseDateSpecified()) {
            existing.setBaseDate(scenario.getBaseDate());
        }
        if (scenario.isSharedFlagSpecified()) {
            existing.setSharedFlag(scenario.getSharedFlag() == null ? 0 : scenario.getSharedFlag());
        }
        if (scenario.isAssumptionsJsonSpecified()) {
            existing.setAssumptionsJson(scenario.getAssumptionsJson());
        }
        validateName(existing.getName());
        validateSharedFlag(existing.getSharedFlag());
        if (existing.getBaseDate() == null) {
            // 明示的にnullへクリアされた場合のみここに来る（未送信は既存値を保持）。
            throw BusinessException.of(400, "error.staffing.baseDateRequired");
        }
        scenarioMapper.updateById(existing);
        StaffingScenario saved = scenarioMapper.selectById(existing.getId());
        saved.setEditable(true);
        return saved;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void delete(Long id) {
        StaffingScenario scenario = requireEditable(id);
        scenarioMapper.deleteById(scenario.getId());
        allocationMapper.delete(new LambdaQueryWrapper<StaffingScenarioAllocation>()
                .eq(StaffingScenarioAllocation::getScenarioId, scenario.getId()));
    }

    @Override
    public StaffingScenario get(Long id) {
        StaffingScenario scenario = scenarioMapper.selectById(id);
        if (scenario == null) {
            throw BusinessException.of(404, "error.staffing.scenarioNotFound");
        }
        requireVisible(scenario);
        Long userId = SecurityUtils.currentUserId();
        scenario.setEditable(userId != null && userId.equals(scenario.getOwnerUserId()));
        return scenario;
    }

    @Override
    public List<StaffingScenario> listVisible() {
        Long userId = SecurityUtils.currentUserId();
        if (userId == null) {
            return List.of();
        }
        LambdaQueryWrapper<StaffingScenario> query = new LambdaQueryWrapper<>();
        query.eq(StaffingScenario::getOwnerUserId, userId)
                .or(w -> {
                    w.eq(StaffingScenario::getSharedFlag, 1);
                    // 組織scope有効（マネージャー）では、共有scenarioはownerが組織scope配下の
                    // ユーザーのものだけ表示する（design §5.3・S12-R1-P1-02）
                    com.ses.service.security.OrganizationScopeService scope =
                            organizationScopeProvider.getIfAvailable();
                    if (scope != null && !scope.hasFullAccess()) {
                        Set<Long> allowedUsers = scope.allowedUserIds(LocalDate.now());
                        if (allowedUsers.isEmpty()) {
                            w.apply("1 = 0");
                        } else {
                            w.in(StaffingScenario::getOwnerUserId, allowedUsers);
                        }
                    }
                })
                .orderByDesc(StaffingScenario::getUpdatedAt);
        List<StaffingScenario> visible = scenarioMapper.selectList(query);
        // 編集・削除ボタンの表示可否（ownerのみ）。画面が403を踏んで無反応になるのを防ぐ（#439）。
        visible.forEach(s -> s.setEditable(userId.equals(s.getOwnerUserId())));
        return visible;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StaffingScenarioAllocation upsertAllocation(StaffingScenarioAllocation allocation) {
        // 仮配置の追加・編集もシナリオ本体と同じくownerのみ（共有先は閲覧のみ。#518）
        StaffingScenario scenario = requireEditable(allocation.getScenarioId());
        if (allocation.getEngineerId() == null || engineerMapper.selectById(allocation.getEngineerId()) == null) {
            throw BusinessException.of(400, "error.staffing.engineerRequired");
        }
        if (allocation.getPercent() == null
                || allocation.getPercent().compareTo(java.math.BigDecimal.ZERO) <= 0
                || allocation.getPercent().compareTo(new java.math.BigDecimal("100")) > 0) {
            throw BusinessException.of(400, "error.staffing.invalidPercent");
        }
        if (allocation.getPositionId() != null
                && positionMapper.selectById(allocation.getPositionId()) == null) {
            throw BusinessException.of(404, "error.staffing.positionNotFound");
        }
        String datesJson = normalizeDates(scenario, allocation.getDates());
        // #1167: 同じ要員の仮配置が重なる日は合計100%まで。超えたまま保存できると
        // 供給FTEに二重計上され、1人で2人分のシナリオを比較してしまう。
        validateNoOverAllocation(scenario.getId(), allocation, datesJson);

        if (allocation.getId() == null) {
            allocation.setScenarioId(scenario.getId());
            allocation.setDates(datesJson);
            allocationMapper.insert(allocation);
        } else {
            StaffingScenarioAllocation existing = allocationMapper.selectById(allocation.getId());
            if (existing == null || !scenario.getId().equals(existing.getScenarioId())) {
                throw BusinessException.of(404, "error.staffing.scenarioAllocationNotFound");
            }
            existing.setEngineerId(allocation.getEngineerId());
            existing.setPositionId(allocation.getPositionId());
            existing.setDates(datesJson);
            existing.setPercent(allocation.getPercent());
            allocationMapper.updateById(existing);
        }
        return allocationMapper.selectById(allocation.getId());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteAllocation(Long allocationId) {
        StaffingScenarioAllocation allocation = allocationMapper.selectById(allocationId);
        if (allocation == null) {
            throw BusinessException.of(404, "error.staffing.scenarioAllocationNotFound");
        }
        // 仮配置の破棄もownerのみ（#518）
        requireEditable(allocation.getScenarioId());
        allocationMapper.deleteById(allocationId);
    }

    @Override
    public List<StaffingScenarioAllocation> listAllocations(Long scenarioId) {
        requireVisibleOf(scenarioId);
        return allocationMapper.selectList(new LambdaQueryWrapper<StaffingScenarioAllocation>()
                .eq(StaffingScenarioAllocation::getScenarioId, scenarioId)
                .orderByAsc(StaffingScenarioAllocation::getId));
    }

    /**
     * 同シナリオ・同要員の他の仮配置と重なる日について、配賦率の合計が100%を超えないか検証する（#1167）。
     * 編集中の自分自身は除く。既存データが既に過配賦でも、今回触る日の合計で判定する。
     */
    private void validateNoOverAllocation(Long scenarioId, StaffingScenarioAllocation allocation,
                                          String datesJson) {
        java.util.Map<LocalDate, java.math.BigDecimal> totalByDate = new java.util.TreeMap<>();
        for (LocalDate day : parseDates(datesJson)) {
            totalByDate.merge(day, allocation.getPercent(), java.math.BigDecimal::add);
        }
        List<StaffingScenarioAllocation> others = allocationMapper.selectList(
                new LambdaQueryWrapper<StaffingScenarioAllocation>()
                        .eq(StaffingScenarioAllocation::getScenarioId, scenarioId)
                        .eq(StaffingScenarioAllocation::getEngineerId, allocation.getEngineerId()));
        for (StaffingScenarioAllocation other : others) {
            if (allocation.getId() != null && allocation.getId().equals(other.getId())) {
                continue;
            }
            if (other.getPercent() == null) {
                continue;
            }
            for (LocalDate day : parseDates(other.getDates())) {
                if (totalByDate.containsKey(day)) {
                    totalByDate.merge(day, other.getPercent(), java.math.BigDecimal::add);
                }
            }
        }
        java.math.BigDecimal limit = new java.math.BigDecimal("100");
        LocalDate firstOver = null;
        LocalDate lastOver = null;
        java.math.BigDecimal maxTotal = null;
        for (java.util.Map.Entry<LocalDate, java.math.BigDecimal> entry : totalByDate.entrySet()) {
            if (entry.getValue().compareTo(limit) > 0) {
                if (firstOver == null) {
                    firstOver = entry.getKey();
                }
                lastOver = entry.getKey();
                if (maxTotal == null || entry.getValue().compareTo(maxTotal) > 0) {
                    maxTotal = entry.getValue();
                }
            }
        }
        if (firstOver != null) {
            String period = firstOver.equals(lastOver)
                    ? firstOver.toString() : firstOver + "〜" + lastOver;
            throw BusinessException.of(400, "error.staffing.scenarioOverAllocation",
                    period, maxTotal.stripTrailingZeros().toPlainString());
        }
    }

    /** 保存済み dates JSON を日付一覧へ戻す。壊れた既存値は過配賦判定の対象外にする。 */
    private List<LocalDate> parseDates(String datesJson) {
        if (datesJson == null || datesJson.isBlank()) {
            return List.of();
        }
        try {
            List<String> raw = objectMapper.readValue(datesJson, new TypeReference<List<String>>() {
            });
            if (raw == null) {
                return List.of();
            }
            List<LocalDate> days = new java.util.ArrayList<>();
            for (String value : raw) {
                days.add(LocalDate.parse(value));
            }
            return days;
        } catch (Exception e) {
            return List.of();
        }
    }

    /** シナリオ名はDB列 VARCHAR(200) に合わせ、超過は500でなく400で案内する（#439）。 */
    private void validateName(String name) {
        if (name == null || name.isBlank()) {
            throw BusinessException.of(400, "error.staffing.scenarioNameRequired");
        }
        if (name.length() > 200) {
            throw BusinessException.of(400, "error.staffing.scenarioNameTooLong");
        }
    }

    private void validateSharedFlag(Integer sharedFlag) {
        if (sharedFlag != null && sharedFlag != 0 && sharedFlag != 1) {
            throw BusinessException.of(400, "error.staffing.scenarioSharedFlagInvalid");
        }
    }

    // ---------------------------------------------------------------
    // 可視性（design §5.3の最小gate。組織scopeのfilterはB2で実装）
    // ---------------------------------------------------------------

    private void requireVisible(StaffingScenario scenario) {
        Long userId = SecurityUtils.currentUserId();
        if (userId != null && userId.equals(scenario.getOwnerUserId())) {
            return;
        }
        if (Integer.valueOf(1).equals(scenario.getSharedFlag())) {
            return;
        }
        throw BusinessException.of(403, "error.staffing.scenarioForbidden");
    }

    private StaffingScenario requireVisibleOf(Long scenarioId) {
        StaffingScenario scenario = scenarioMapper.selectById(scenarioId);
        if (scenario == null) {
            throw BusinessException.of(404, "error.staffing.scenarioNotFound");
        }
        requireVisible(scenario);
        Long userId = SecurityUtils.currentUserId();
        scenario.setEditable(userId != null && userId.equals(scenario.getOwnerUserId()));
        return scenario;
    }

    /** 編集（ownerのみ。共有scenarioの編集はownerに限定）。 */
    private StaffingScenario requireEditable(Long scenarioId) {
        StaffingScenario scenario = scenarioMapper.selectById(scenarioId);
        if (scenario == null) {
            throw BusinessException.of(404, "error.staffing.scenarioNotFound");
        }
        Long userId = SecurityUtils.currentUserId();
        if (userId == null || !userId.equals(scenario.getOwnerUserId())) {
            throw BusinessException.of(403, "error.staffing.scenarioForbidden");
        }
        return scenario;
    }

    // ---------------------------------------------------------------
    // dates検証（ISO日付のJSON配列・昇順・重複なし・[base_date, +24か月]）
    // ---------------------------------------------------------------

    private String normalizeDates(StaffingScenario scenario, String datesJson) {
        if (datesJson == null || datesJson.isBlank()) {
            throw BusinessException.of(400, "error.staffing.invalidDates");
        }
        List<String> raw;
        try {
            raw = objectMapper.readValue(datesJson, new TypeReference<List<String>>() {
            });
        } catch (Exception e) {
            throw BusinessException.of(400, "error.staffing.invalidDates");
        }
        if (raw == null || raw.isEmpty()) {
            throw BusinessException.of(400, "error.staffing.invalidDates");
        }
        LocalDate base = scenario.getBaseDate();
        LocalDate max = base.plusMonths(StaffingClock.HORIZON_MONTHS);
        java.util.TreeSet<LocalDate> dates = new java.util.TreeSet<>();
        for (String value : raw) {
            LocalDate day;
            try {
                day = LocalDate.parse(value);
            } catch (DateTimeParseException e) {
                throw BusinessException.of(400, "error.staffing.invalidDates");
            }
            if (day.isBefore(base) || day.isAfter(max)) {
                throw BusinessException.of(400, "error.staffing.horizonExceeded");
            }
            dates.add(day);
        }
        return dates.stream().map(d -> "\"" + d + "\"")
                .collect(java.util.stream.Collectors.joining(",", "[", "]"));
    }
}
