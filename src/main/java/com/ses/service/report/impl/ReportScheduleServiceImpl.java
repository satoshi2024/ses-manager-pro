package com.ses.service.report.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.report.ReportScheduleCreateRequest;
import com.ses.dto.report.ReportScopeSnapshot;
import com.ses.entity.ReportSchedule;
import com.ses.entity.ReportTemplateVersion;
import com.ses.mapper.ReportScheduleMapper;
import com.ses.mapper.ReportTemplateVersionMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.security.OrganizationScopeService;
import com.ses.service.report.ReportScheduleService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Set;
import java.util.UUID;

/** scheduleを管理し、二重実行防止用lock keyをDB一意制約へ保存する。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReportScheduleServiceImpl implements ReportScheduleService {

    private static final String TIMEZONE = "Asia/Tokyo";
    private final ReportScheduleMapper scheduleMapper;
    private final ReportTemplateVersionMapper templateVersionMapper;
    private final OrganizationScopeService organizationScopeService;
    private final ObjectMapper objectMapper;

    @Override
    public List<ReportSchedule> list() {
        QueryWrapper<ReportSchedule> query = new QueryWrapper<ReportSchedule>()
                .eq("tenant_id", tenantId());
        if ("マネージャー".equals(SecurityUtils.currentRole())) {
            Long userId = SecurityUtils.currentUserId();
            if (userId == null) throw BusinessException.of(403, "error.managementReport.roleDenied");
            query.eq("scope_owner_id", userId);
        } else if (!"管理者".equals(SecurityUtils.currentRole())) {
            throw BusinessException.of(403, "error.managementReport.roleDenied");
        }
        return scheduleMapper.selectList(query.orderByAsc("id"));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ReportSchedule create(ReportScheduleCreateRequest request) {
        if (request == null || request.getTemplateVersionId() == null
                || request.getCronExpression() == null || request.getCronExpression().isBlank()) {
            throw BusinessException.of(400, "error.managementReport.scheduleInvalid");
        }
        String cron = request.getCronExpression().trim();
        try {
            CronExpression.parse(cron);
        } catch (IllegalArgumentException ex) {
            throw BusinessException.of(400, "error.managementReport.scheduleInvalid");
        }
        String role = SecurityUtils.currentRole();
        if (!"管理者".equals(role) && !"マネージャー".equals(role)) {
            throw BusinessException.of(403, "error.managementReport.roleDenied");
        }
        ReportTemplateVersion version = templateVersionMapper.selectOne(new QueryWrapper<ReportTemplateVersion>()
                .eq("tenant_id", tenantId()).eq("id", request.getTemplateVersionId()));
        if (version == null || !"PUBLISHED".equals(version.getStatus())) {
            throw BusinessException.of(400, "error.managementReport.templateVersionNotPublished");
        }
        ZoneId zone = ZoneId.of(TIMEZONE);
        LocalDateTime next = request.getNextRunAt();
        if (next == null) {
            LocalDateTime now = LocalDateTime.now(zone);
            var nextOccurrence = CronExpression.parse(cron).next(now.atZone(zone));
            if (nextOccurrence == null) {
                throw BusinessException.of(400, "error.managementReport.scheduleInvalid");
            }
            next = nextOccurrence.toLocalDateTime();
        }
        ReportSchedule schedule = new ReportSchedule();
        schedule.setTenantId(tenantId());
        schedule.setTemplateVersionId(request.getTemplateVersionId());
        schedule.setCronExpression(cron);
        schedule.setTimezoneId(TIMEZONE);
        schedule.setEnabled(0);
        schedule.setLockKey("management-report:" + UUID.randomUUID());
        schedule.setNextRunAt(next);
        ReportScopeSnapshot scope = resolveScope(LocalDate.now(ZoneId.of(TIMEZONE)));
        schedule.setScopeOwnerType(scope.getOwnerType());
        schedule.setScopeOwnerId(scope.getOwnerId());
        schedule.setOrganizationScopeJson(scope.getJson());
        schedule.setScopePolicyVersion(scope.getPolicyVersion());
        schedule.setScopeHash(scope.getHash());
        schedule.setFailureCount(0);
        Long currentUserId = SecurityUtils.currentUserId();
        schedule.setCreatedBy(currentUserId);
        schedule.setUpdatedBy(currentUserId);
        scheduleMapper.insert(schedule);
        return schedule;
    }

    private ReportScopeSnapshot resolveScope(LocalDate asOf) {
        String role = SecurityUtils.currentRole();
        if ("管理者".equals(role)) {
            return buildScope("COMPANY", null, true, List.of(), List.of(),
                    List.of(), List.of(), List.of());
        }
        Long ownerId = SecurityUtils.currentUserId();
        if (!"マネージャー".equals(role) || ownerId == null) {
            throw BusinessException.of(403, "error.managementReport.roleDenied");
        }
        return buildScope("ORGANIZATION", ownerId, false,
                sorted(organizationScopeService.allowedOrganizationIds(asOf)),
                sorted(organizationScopeService.allowedDirectUserIds(asOf)),
                sorted(organizationScopeService.allowedEngineerIds(asOf)),
                sorted(organizationScopeService.allowedContractIds(asOf)),
                sorted(organizationScopeService.allowedInvoiceIds(asOf)));
    }

    private ReportScopeSnapshot buildScope(String ownerType, Long ownerId, boolean companyWide,
                                           List<Long> organizationIds, List<Long> directUserIds,
                                           List<Long> engineerIds, List<Long> contractIds,
                                           List<Long> invoiceIds) {
        try {
            LinkedHashMap<String, Object> map = new LinkedHashMap<>();
            map.put("ownerType", ownerType);
            map.put("ownerId", ownerId);
            map.put("companyWide", companyWide);
            map.put("organizationIds", organizationIds);
            map.put("directUserIds", directUserIds);
            map.put("engineerIds", engineerIds);
            map.put("contractIds", contractIds);
            map.put("invoiceIds", invoiceIds);
            map.put("policyVersion", "scope-policy-approved-1");
            map.put("sessionIndependent", true);
            String json = objectMapper.writeValueAsString(map);
            return new ReportScopeSnapshot(ownerType, ownerId, companyWide, organizationIds,
                    directUserIds, "scope-policy-approved-1", json, sha256(json),
                    engineerIds, contractIds, invoiceIds);
        } catch (Exception ex) {
            throw BusinessException.of(500, "error.managementReport.scopeSnapshotInvalid");
        }
    }

    private List<Long> sorted(Set<Long> values) {
        return values == null ? List.of() : values.stream().sorted().toList();
    }

    private String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(digest.length * 2);
            for (byte b : digest) result.append(String.format("%02x", b));
            return result.toString();
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256を利用できません", ex);
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ReportSchedule setEnabled(Long scheduleId, boolean enabled) {
        if (!"管理者".equals(SecurityUtils.currentRole())) {
            throw BusinessException.of(403, "error.managementReport.adminRequired");
        }
        String tenantId = tenantId();
        ReportSchedule current = scheduleMapper.selectOne(new QueryWrapper<ReportSchedule>()
                .eq("tenant_id", tenantId).eq("id", scheduleId));
        if (current == null) throw BusinessException.of(404, "error.managementReport.scheduleNotFound");
        // entity全体を書き戻すと、読取後にschedulerが更新したlease/next/retry/failure列を古い値へ戻してしまう。
        // enabledと監査列・versionと、条件を満たす場合のnext_run_atだけを専用SQLで更新し、
        // 応答は更新後の行を読み直して返す。条件判定はSQL側がDBの現在値で行うため、
        // 読取後にschedulerが進めた状態を巻き戻さない。
        // retry上限で自動停止した行の有効化は、同じSQLが連続失敗回数を0へ戻す（手動再開）。
        // 手動有効化でnext_run_atが過ぎている場合は、有効化時点より後の次回へ
        // 計算し直して渡す（#771。停止中に過ぎた回を直後に補って配布しない）。
        // 保持中の論理run・自動停止からの再開は保持した位置を使うため計算しない。
        ZoneId zone = zoneOf(current);
        LocalDateTime now = LocalDateTime.now(zone);
        LocalDateTime recomputedNextRunAt = enabled ? recomputeNextRunAt(current, zone, now) : null;
        int updated = scheduleMapper.updateEnabled(tenantId, scheduleId,
                enabled ? 1 : 0, SecurityUtils.currentUserId(), now, recomputedNextRunAt);
        if (updated == 0) throw BusinessException.of(404, "error.managementReport.scheduleNotFound");
        ReportSchedule refreshed = scheduleMapper.selectOne(new QueryWrapper<ReportSchedule>()
                .eq("tenant_id", tenantId).eq("id", scheduleId));
        if (refreshed == null) throw BusinessException.of(404, "error.managementReport.scheduleNotFound");
        if (enabled && ReportScheduleMapper.RETRY_EXHAUSTED_ERROR_CODE.equals(refreshed.getLastErrorCode())) {
            // 自動停止後の初回completion前は、手動のdisable→enableでも停止理由codeが残るため、断定しない文言にする。
            log.info("[定期管理レポート] retry上限の停止理由が残るscheduleを管理者が有効化しました。自動停止中だった場合は"
                            + "連続失敗回数を0に戻し、保持中のretryから再開します: scheduleId={} failureCount={} retryScheduledAt={}",
                    scheduleId, refreshed.getFailureCount(), refreshed.getRetryScheduledAt());
        }
        return refreshed;
    }

    /**
     * 手動有効化で {@code next_run_at} を進める場合の次回時刻（#771）。
     * 進める必要が無い場合（既に有効・未到来・保持中の論理run・自動停止からの再開）は
     * {@code null} を返し、SQL側でも同じ条件で判定して保持位置を守る。
     * cronが読めない・次回が無い場合は、有効化して過去時刻のまま即時実行させる
     * のではなく、作成時と同じく不正なscheduleとして拒否する。
     */
    private LocalDateTime recomputeNextRunAt(ReportSchedule current, ZoneId zone, LocalDateTime now) {
        boolean heldLogicalRun = current.getRetryScheduledAt() != null
                || current.getProcessingLogicalRunAt() != null;
        boolean autoStopped = ReportScheduleMapper.RETRY_EXHAUSTED_ERROR_CODE
                .equals(current.getLastErrorCode());
        if (Integer.valueOf(1).equals(current.getEnabled()) || heldLogicalRun || autoStopped) {
            return null;
        }
        if (current.getNextRunAt() != null && current.getNextRunAt().isAfter(now)) {
            return null;
        }
        String cron = current.getCronExpression();
        if (cron == null || cron.isBlank()) {
            // schedulerの次回計算と同じく、cronが無い旧行は1か月後を次回とする。
            return now.plusMonths(1);
        }
        try {
            var next = CronExpression.parse(cron.trim()).next(now.atZone(zone));
            if (next == null) {
                throw BusinessException.of(400, "error.managementReport.scheduleInvalid");
            }
            return next.toLocalDateTime();
        } catch (IllegalArgumentException ex) {
            throw BusinessException.of(400, "error.managementReport.scheduleInvalid");
        }
    }

    private ZoneId zoneOf(ReportSchedule schedule) {
        String timezoneId = schedule.getTimezoneId();
        if (timezoneId == null || timezoneId.isBlank()) {
            return ZoneId.of(TIMEZONE);
        }
        try {
            return ZoneId.of(timezoneId);
        } catch (RuntimeException ex) {
            throw BusinessException.of(400, "error.managementReport.scheduleInvalid");
        }
    }

    private String tenantId() {
        return AccountingTenantContextHolder.requireTenantContext();
    }
}
