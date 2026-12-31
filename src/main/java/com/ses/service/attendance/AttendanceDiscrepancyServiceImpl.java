package com.ses.service.attendance;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.attendance.discrepancy.AttendanceDiscrepancyDto;
import com.ses.entity.AttendanceDiscrepancyConfirmation;
import com.ses.entity.AttendanceMonth;
import com.ses.entity.Contract;
import com.ses.entity.Engineer;
import com.ses.entity.SystemConfig;
import com.ses.entity.WorkRecord;
import com.ses.mapper.AttendanceDiscrepancyConfirmationMapper;
import com.ses.mapper.AttendanceMonthMapper;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.SystemConfigMapper;
import com.ses.mapper.WorkRecordMapper;
import com.ses.service.security.OrganizationScopeService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 客先工数差異（S11 B2 / R4.1・R4.2）。
 *
 * <p>雇用勤怠合計（t_attendance_month.worked_minutes、分）と契約工数（t_work_record.actual_hours×60）を
 * 月次で比較する。read-only DTOであり、{@code WorkRecordServiceImpl}の金額計算・請求ロジックへ
 * 一切接続しない。差異を確認・理由保存しても請求金額は変わらない（R4.2 / design §5.4）。</p>
 *
 * <p>理由の保存先は専用表 {@code t_attendance_discrepancy_confirmation}（tenant×要員×月で1行）。
 * 以前はm_system_configのJSON全体を読んで書き戻していたため、同時保存で片方の確認記録が
 * 消えた（#1689）。V305で既存JSONを移行し、旧キーは参照しない。work record系テーブルへの
 * 書込みは「請求ロジックへの接続」と見なされるため避ける。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AttendanceDiscrepancyServiceImpl implements AttendanceDiscrepancyService {

    static final String CONFIG_THRESHOLD = "attendance.discrepancy.threshold-minutes";

    private final AttendanceMonthMapper attendanceMonthMapper;
    private final WorkRecordMapper workRecordMapper;
    private final ContractMapper contractMapper;
    private final EngineerMapper engineerMapper;
    private final SystemConfigMapper systemConfigMapper;
    private final AttendanceDiscrepancyConfirmationMapper confirmationMapper;
    private final AttendanceScopeResolver attendanceScopeResolver;
    private final OrganizationScopeService organizationScopeService;

    @Override
    @Transactional(readOnly = true)
    public AttendanceDiscrepancyDto list(String month) {
        YearMonth target = parseMonth(month);
        int threshold = systemConfigServiceThreshold();
        Set<Long> scopedEngineerIds = scopedEngineerIds(target);
        LambdaQueryWrapper<AttendanceMonth> query = new LambdaQueryWrapper<AttendanceMonth>()
                .eq(AttendanceMonth::getWorkMonth, target.atDay(1))
                .orderByAsc(AttendanceMonth::getEngineerId);
        // R6-P2-01: scopeはSQL境界で適用する（platform-invariants §2.2。取得後のJava filter禁止）。
        // 空集合は「該当0件」としてDB側で0件にする（id=-1 sentinel）。
        if (scopedEngineerIds != null) {
            query.in(AttendanceMonth::getEngineerId, scopedEngineerIds.isEmpty()
                    ? List.of(-1L) : new ArrayList<>(scopedEngineerIds));
        }
        List<AttendanceMonth> months = attendanceMonthMapper.selectList(query);
        if (months.isEmpty()) {
            return AttendanceDiscrepancyDto.empty(month, threshold);
        }
        Set<Long> engineerIds = months.stream().map(AttendanceMonth::getEngineerId).collect(Collectors.toSet());
        Map<Long, Engineer> engineers = engineerMapper.selectBatchIds(engineerIds).stream()
                .collect(Collectors.toMap(Engineer::getId, e -> e));

        // 契約工数（分）: engineer_idで稼働中契約を引き、work_recordのactual_hours×60を合算
        Map<Long, Integer> contractMinutesByEngineer = contractMinutesByEngineer(target, engineerIds);
        Map<String, AttendanceDiscrepancyConfirmation> confirmed = readConfirmed(engineerIds, target);

        AttendanceDiscrepancyDto dto = AttendanceDiscrepancyDto.empty(month, threshold);
        for (AttendanceMonth m : months) {
            int attendanceMinutes = value(m.getWorkedMinutes());
            int contractMinutes = contractMinutesByEngineer.getOrDefault(m.getEngineerId(), 0);
            int diffMinutes = attendanceMinutes - contractMinutes;
            boolean overThreshold = Math.abs(diffMinutes) >= threshold;
            AttendanceDiscrepancyConfirmation c = confirmed.get(key(m.getEngineerId(), target));
            Engineer engineer = engineers.get(m.getEngineerId());
            dto.getItems().add(AttendanceDiscrepancyDto.Item.builder()
                    .engineerId(m.getEngineerId())
                    .engineerName(engineer == null ? null : engineer.getFullName())
                    .legalEntityId(m.getLegalEntityId())
                    .organizationId(m.getOrganizationId())
                    .attendanceMinutes(attendanceMinutes)
                    .contractMinutes(contractMinutes)
                    .diffMinutes(diffMinutes)
                    .overThreshold(overThreshold)
                    .confirmed(c != null)
                    .reason(c == null ? null : c.getReason())
                    .confirmedAt(c == null || c.getConfirmedAt() == null ? null : c.getConfirmedAt().toString())
                    .confirmedBy(c == null || c.getConfirmedBy() == null ? null : String.valueOf(c.getConfirmedBy()))
                    .build());
        }
        return dto;
    }

    @Override
    public AttendanceDiscrepancyDto pendingWarnings(String month) {
        YearMonth target = parseMonth(month);
        int threshold = systemConfigServiceThreshold();
        List<AttendanceMonth> months = attendanceMonthMapper.selectList(
                new LambdaQueryWrapper<AttendanceMonth>()
                        .eq(AttendanceMonth::getWorkMonth, target.atDay(1))
                        .orderByAsc(AttendanceMonth::getEngineerId));
        if (months.isEmpty()) {
            return AttendanceDiscrepancyDto.empty(month, threshold);
        }
        Set<Long> engineerIds = months.stream().map(AttendanceMonth::getEngineerId).collect(Collectors.toSet());
        Map<Long, Engineer> engineers = engineerMapper.selectBatchIds(engineerIds).stream()
                .collect(Collectors.toMap(Engineer::getId, e -> e));
        Map<Long, Integer> contractMinutesByEngineer = contractMinutesByEngineer(target, engineerIds);
        Map<String, AttendanceDiscrepancyConfirmation> confirmed = readConfirmed(engineerIds, target);

        AttendanceDiscrepancyDto dto = AttendanceDiscrepancyDto.empty(month, threshold);
        for (AttendanceMonth m : months) {
            int attendanceMinutes = value(m.getWorkedMinutes());
            int contractMinutes = contractMinutesByEngineer.getOrDefault(m.getEngineerId(), 0);
            int diffMinutes = attendanceMinutes - contractMinutes;
            boolean overThreshold = Math.abs(diffMinutes) >= threshold;
            if (!overThreshold || confirmed.containsKey(key(m.getEngineerId(), target))) {
                continue; // 閾値以内・確認済みはwarning対象外
            }
            Engineer engineer = engineers.get(m.getEngineerId());
            dto.getItems().add(AttendanceDiscrepancyDto.Item.builder()
                    .engineerId(m.getEngineerId())
                    .engineerName(engineer == null ? null : engineer.getFullName())
                    .legalEntityId(m.getLegalEntityId())
                    .organizationId(m.getOrganizationId())
                    .attendanceMinutes(attendanceMinutes)
                    .contractMinutes(contractMinutes)
                    .diffMinutes(diffMinutes)
                    .overThreshold(true)
                    .confirmed(false)
                    .build());
        }
        return dto;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void confirm(Long engineerId, String month, String reason) {
        YearMonth target = parseMonth(month);
        if (engineerId == null) {
            throw BusinessException.of(400, "error.attendance.discrepancy.engineerRequired");
        }
        if (reason == null || reason.isBlank() || reason.trim().length() > 500) {
            throw BusinessException.of(400, "error.attendance.discrepancy.reasonRequired");
        }
        // scope確認: 対象エンジニアがcallerのscope内か（管理者=全件、HR=法人、マネージャー=組織）
        AttendanceMonth monthRow = attendanceMonthMapper.selectOne(new LambdaQueryWrapper<AttendanceMonth>()
                .eq(AttendanceMonth::getEngineerId, engineerId)
                .eq(AttendanceMonth::getWorkMonth, target.atDay(1))
                .last("LIMIT 1"));
        if (monthRow == null) {
            throw BusinessException.of(404, "error.attendance.monthNotFound");
        }
        assertScope(monthRow, target);

        // #1689: 1件1行で保存する。別要員・別月の同時保存は行が違うため互いを消さない。
        // tenantは要員の所有tenant（legacyのNULL行は呼出元のtenant文脈）。
        Engineer engineer = engineerMapper.selectById(engineerId);
        String tenantId = engineer != null && engineer.getTenantId() != null && !engineer.getTenantId().isBlank()
                ? engineer.getTenantId()
                : com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        LocalDateTime now = LocalDateTime.now();
        AttendanceDiscrepancyConfirmation confirmation = AttendanceDiscrepancyConfirmation.builder()
                .tenantId(tenantId)
                .engineerId(engineerId)
                .workMonth(target.toString())
                .reason(reason.trim())
                .confirmedBy(SecurityUtils.currentUserId())
                .confirmedAt(now)
                .createdAt(now)
                .updatedAt(now)
                .build();
        if (updateConfirmation(confirmation) == 0) {
            try {
                confirmationMapper.insert(confirmation);
            } catch (org.springframework.dao.DuplicateKeyException e) {
                // 同じ要員・月を同時に初回保存した競合。先行行がcommit済みなので更新で上書きする
                // （再確認と同じ意味。別要員の行には触れない）。
                if (updateConfirmation(confirmation) == 0) {
                    throw BusinessException.of(500, "error.attendance.discrepancy.saveFailed");
                }
            }
        }
    }

    private int updateConfirmation(AttendanceDiscrepancyConfirmation c) {
        return confirmationMapper.update(null, new LambdaUpdateWrapper<AttendanceDiscrepancyConfirmation>()
                .eq(AttendanceDiscrepancyConfirmation::getTenantId, c.getTenantId())
                .eq(AttendanceDiscrepancyConfirmation::getEngineerId, c.getEngineerId())
                .eq(AttendanceDiscrepancyConfirmation::getWorkMonth, c.getWorkMonth())
                .set(AttendanceDiscrepancyConfirmation::getReason, c.getReason())
                .set(AttendanceDiscrepancyConfirmation::getConfirmedBy, c.getConfirmedBy())
                .set(AttendanceDiscrepancyConfirmation::getConfirmedAt, c.getConfirmedAt())
                .set(AttendanceDiscrepancyConfirmation::getUpdatedAt, c.getUpdatedAt()));
    }

    private void assertScope(AttendanceMonth monthRow, YearMonth target) {
        String role = SecurityUtils.currentRole();
        if ("管理者".equals(role)) {
            return;
        }
        if ("HR".equals(role)) {
            Set<Long> legalEntityIds = attendanceScopeResolver.allowedHrLegalEntityIds(
                    SecurityUtils.currentUserId(), target.atEndOfMonth());
            if (monthRow.getLegalEntityId() == null || !legalEntityIds.contains(monthRow.getLegalEntityId())) {
                throw BusinessException.of(404, "error.scope.notFound");
            }
            return;
        }
        if ("マネージャー".equals(role)) {
            if (!organizationScopeService.hasFullAccess()
                    && !organizationScopeService.allowedEngineerIds(target.atEndOfMonth())
                    .contains(monthRow.getEngineerId())) {
                throw BusinessException.of(404, "error.scope.notFound");
            }
            return;
        }
        throw BusinessException.of(403, "error.attendance.roleDenied");
    }

    private Set<Long> scopedEngineerIds(YearMonth target) {
        String role = SecurityUtils.currentRole();
        if ("管理者".equals(role)) {
            return null;
        }
        if ("HR".equals(role)) {
            Set<Long> ids = attendanceScopeResolver.allowedHrEngineerIds(
                    SecurityUtils.currentUserId(), target.atEndOfMonth());
            return ids == null ? Set.of() : ids;
        }
        if ("マネージャー".equals(role)) {
            if (organizationScopeService.hasFullAccess()) {
                return null;
            }
            Set<Long> ids = organizationScopeService.allowedEngineerIds(target.atEndOfMonth());
            return ids == null ? Set.of() : ids;
        }
        throw BusinessException.of(403, "error.attendance.roleDenied");
    }

    /** 対象月に稼働中の契約（engineer_id）のactual_hours合計を分へ換算して返す。 */
    private Map<Long, Integer> contractMinutesByEngineer(YearMonth target, Set<Long> engineerIds) {
        Map<Long, Integer> result = new HashMap<>();
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        if (engineerIds.isEmpty()) {
            return result;
        }
        List<Contract> contracts = contractMapper.selectListForTenant(new LambdaQueryWrapper<Contract>()
                .in(Contract::getEngineerId, engineerIds)
                .le(Contract::getStartDate, target.atEndOfMonth())
                .and(w -> w.isNull(Contract::getEndDate)
                        .or().ge(Contract::getEndDate, target.atDay(1)))
                .in(Contract::getStatus, "稼動中", "終了"),
                tenantId);
        if (contracts.isEmpty()) {
            return result;
        }
        List<Long> contractIds = contracts.stream().map(Contract::getId).toList();
        List<WorkRecord> records = workRecordMapper.selectByContractIdsAndWorkMonthForTenant(
                contractIds, target.toString(), tenantId);
        Map<Long, Long> engineerByContract = contracts.stream()
                .collect(Collectors.toMap(Contract::getId, Contract::getEngineerId, (a, b) -> a));
        for (WorkRecord record : records) {
            Long engineerId = engineerByContract.get(record.getContractId());
            if (engineerId == null || record.getActualHours() == null) {
                continue;
            }
            int minutes = record.getActualHours().multiply(BigDecimal.valueOf(60)).intValue();
            result.merge(engineerId, minutes, Integer::sum);
        }
        return result;
    }

    private int systemConfigServiceThreshold() {
        SystemConfig config = systemConfigMapper.selectById(CONFIG_THRESHOLD);
        if (config == null || config.getConfigValue() == null) {
            return 480; // 既定8時間（tasks.md B2 Demo）
        }
        try {
            int value = Integer.parseInt(config.getConfigValue().trim());
            return Math.max(0, value);
        } catch (NumberFormatException e) {
            log.warn("attendance.discrepancy.threshold-minutesの値が不正なため480を使います: {}", config.getConfigValue());
            return 480;
        }
    }

    /** 対象要員・月の確認記録を専用表から読む（#1689）。要員IDは全tenantで一意なためtenantで絞らない。 */
    private Map<String, AttendanceDiscrepancyConfirmation> readConfirmed(Set<Long> engineerIds, YearMonth target) {
        if (engineerIds.isEmpty()) {
            return Map.of();
        }
        Map<String, AttendanceDiscrepancyConfirmation> result = new HashMap<>();
        for (AttendanceDiscrepancyConfirmation c : confirmationMapper.selectList(
                new LambdaQueryWrapper<AttendanceDiscrepancyConfirmation>()
                        .in(AttendanceDiscrepancyConfirmation::getEngineerId, engineerIds)
                        .eq(AttendanceDiscrepancyConfirmation::getWorkMonth, target.toString()))) {
            result.put(key(c.getEngineerId(), target), c);
        }
        return result;
    }

    private String key(Long engineerId, YearMonth target) {
        return engineerId + ":" + target;
    }

    private YearMonth parseMonth(String month) {
        try {
            return YearMonth.parse(month);
        } catch (DateTimeParseException | NullPointerException e) {
            throw BusinessException.of(400, "error.attendance.invalidMonth");
        }
    }

    private int value(Integer v) {
        return v == null ? 0 : v;
    }

}
