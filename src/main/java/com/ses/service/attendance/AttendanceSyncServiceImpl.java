package com.ses.service.attendance;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.CsvUtils;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.attendance.sync.AttendanceMonthlyPayload;
import com.ses.dto.attendance.sync.AttendanceSyncPersonDto;
import com.ses.dto.attendance.sync.AttendanceSyncResultDto;
import com.ses.dto.attendance.sync.AttendanceSyncRunDto;
import com.ses.dto.attendance.sync.ExternalAttendanceRecord;
import com.ses.entity.AttendanceMonth;
import com.ses.entity.AttendanceSyncPerson;
import com.ses.entity.AttendanceSyncRun;
import com.ses.entity.EmployeeAttendance;
import com.ses.entity.Engineer;
import com.ses.entity.FreeeEmployeeLink;
import com.ses.entity.OvertimeFollowup;
import com.ses.entity.SysUser;
import com.ses.mapper.AttendanceMonthMapper;
import com.ses.mapper.AttendanceSyncLeaseMapper;
import com.ses.mapper.AttendanceSyncPersonMapper;
import com.ses.mapper.AttendanceSyncRunMapper;
import com.ses.mapper.EmployeeAttendanceMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.FreeeEmployeeLinkMapper;
import com.ses.mapper.OvertimeFollowupMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.NotificationService;
import com.ses.service.SystemConfigService;
import com.ses.service.security.OrganizationScopeService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 雇用勤怠の外部provider同期（S11 B1）。
 *
 * <p>G6決定により本システムを正とし、外部データはread-only照合に使う。DBへの書込みは
 * 承認/締め済みデータの外部送信（push）を除いて行わない。締め済み・承認済み月への
 * 外部更新は拒否し、t_overtime_followupへwarning_code='EXT_OVERWRITE_REJECTED'で
 * findingを記録してHR/管理者へ通知する（黙って上書きも、黙って無視もしない）。</p>
 *
 * <p>cursorと直近の実行結果はm_system_configのJSONキー（SYSTEM_MANAGED）へ保存する。
 * timezoneは{@code attendance.sync.timezone}（既定Asia/Tokyo）をtenant設定として読む。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AttendanceSyncServiceImpl implements AttendanceSyncService {

    static final String APPROVED = "承認済";
    static final String CLOSED = "締め済";
    /** 外部上書き拒否のfinding warning_code（t_overtime_followup）。 */
    static final String WARNING_CODE_EXT_OVERWRITE_REJECTED = "EXT_OVERWRITE_REJECTED";
    static final String CONFIG_PROVIDER = "attendance.sync.provider";
    static final String CONFIG_TIMEZONE = "attendance.sync.timezone";
    static final String CONFIG_CURSOR = "attendance.sync.freee.cursor";
    static final String CONFIG_CURSOR_LE_PREFIX = "attendance.sync.freee.cursor.le.";
    static final String CONFIG_LAST_RESULT = "attendance.sync.last-result";
    static final String STATUS_PENDING = "PENDING";
    static final String STATUS_RUNNING = "RUNNING";
    static final String STATUS_SUCCEEDED = "SUCCEEDED";
    static final String STATUS_FAILED = "FAILED";
    static final String STATUS_UNKNOWN = "UNKNOWN";
    static final String STATUS_NOT_LINKED = "NOT_LINKED";
    static final String STATUS_SKIPPED = "SKIPPED";
    /** 法人・月・方向リースの期限（分）。1人ごとに延ばすので、落ちた実行だけが期限切れになる。 */
    static final int LEASE_MINUTES = 10;
    /** 制限（429・制限の可能性がある403）で待つ合計時間の上限（時間。会計側と同じ72時間。#1711）。 */
    static final int SEND_WAIT_MAX_HOURS = 72;

    private final List<AttendanceProvider> providers;
    private final AttendanceMonthMapper attendanceMonthMapper;
    private final AttendanceSyncRunMapper attendanceSyncRunMapper;
    private final AttendanceSyncPersonMapper attendanceSyncPersonMapper;
    private final AttendanceSyncLeaseMapper attendanceSyncLeaseMapper;
    private final EmployeeAttendanceMapper employeeAttendanceMapper;
    private final EngineerMapper engineerMapper;
    private final FreeeEmployeeLinkMapper freeeEmployeeLinkMapper;
    private final OvertimeFollowupMapper overtimeFollowupMapper;
    private final SysUserMapper sysUserMapper;
    private final AttendanceScopeResolver attendanceScopeResolver;
    private final OrganizationScopeService organizationScopeService;
    private final com.ses.mapper.OrganizationUnitMapper organizationUnitMapper;
    private final SystemConfigService systemConfigService;
    private final com.ses.mapper.SystemConfigMapper systemConfigMapper;
    private final NotificationService notificationService;
    private final ObjectMapper objectMapper;

    /** 本番判定（#1180）。未配線sliceでは本番扱いしない。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.core.env.Environment environment;

    /** CSV見出し・勤務区分表示名を表示言語で出す（#1010）。未配線sliceでは日本語表示名。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.context.MessageSource messageSource;

    private String message(String key, String japaneseDefault) {
        return messageSource == null ? japaneseDefault
                : messageSource.getMessage(key, null, japaneseDefault,
                        org.springframework.context.i18n.LocaleContextHolder.getLocale());
    }

    /** 勤怠画面（workTypeLabel）と同じ表示名。未知はそのまま。 */
    private String workTypeLabel(String workType) {
        if (workType == null || workType.isBlank()) return "";
        return switch (workType) {
            case "通常" -> message("attendance.workType.normal", "通常");
            case "所定休日" -> message("attendance.workType.scheduledHoliday", "所定休日");
            case "法定休日" -> message("attendance.workType.legalHoliday", "法定休日");
            default -> workType;
        };
    }

    /** CSV出力の最大行数（黙って切り捨てず、超過時は BusinessException）。 */
    @Value("${app.export.max-rows:50000}")
    private int configuredMaxRows;

    @Override
    public AttendanceSyncResultDto syncPush(String month) {
        YearMonth target = parseMonth(month);
        AttendanceProvider provider = resolveUsableProvider();
        AttendanceSyncResultDto result = newResult(provider.source(), "push", target);
        List<SyncTarget> targets = new ArrayList<>();
        for (AttendanceMonth monthRow : monthsForScope(target)) {
            if (APPROVED.equals(monthRow.getStatus()) || CLOSED.equals(monthRow.getStatus())) {
                targets.add(new SyncTarget(monthRow.getEngineerId(), monthRow.getLegalEntityId()));
            }
        }
        // 送信は人ごと結果を保存する経路だけを通す（#1714）。旧来の一括ループを
        // 併走させると二重送信になるため、ここでは対象者の列挙だけを行う。
        runPushTargets(target, provider, targets, result);
        finish(result);
        return result;
    }

    @Override
    public AttendanceSyncResultDto retryFailed(String month, String direction) {
        YearMonth target = parseMonth(month);
        if ("all".equals(direction)) {
            AttendanceSyncResultDto push = retryFailed(month, "push");
            AttendanceSyncResultDto pull = retryFailed(month, "pull");
            AttendanceSyncResultDto combined = combineResults(push, pull, target);
            saveLastResult(combined);
            return combined;
        }
        if (!"push".equals(direction) && !"pull".equals(direction)) {
            throw BusinessException.of(400, "error.attendance.sync.invalidDirection");
        }
        AttendanceProvider provider = resolveUsableProvider();
        AttendanceSyncResultDto result = newResult(provider.source(), direction, target);
        List<SyncTarget> targets = retryTargets(target, direction);
        if (targets.isEmpty()) {
            finish(result);
            return result;
        }
        if ("push".equals(direction)) {
            runPushTargets(target, provider, targets, result);
        } else {
            runPullTargets(target, provider, targets, result);
        }
        finish(result);
        return result;
    }

    /**
     * 送り直しの対象（#1714）: 失敗・確認できていない・未完了の人と、送信後に勤怠が
     * 変わって送り直しが必要な人。成功したままの人・未対応付けの人は含めない。
     * caller scope外の行は含めない。
     */
    private List<SyncTarget> retryTargets(YearMonth target, String direction) {
        List<AttendanceSyncPersonDto> people = persons(target.toString(), direction);
        List<SyncTarget> targets = new ArrayList<>();
        for (AttendanceSyncPersonDto person : people) {
            boolean retryable = switch (person.getStatus() == null ? "" : person.getStatus()) {
                case STATUS_FAILED, STATUS_UNKNOWN, STATUS_PENDING, STATUS_RUNNING -> true;
                case STATUS_SUCCEEDED -> person.isResendRequired();
                default -> false;
            };
            if (retryable) {
                targets.add(new SyncTarget(person.getEngineerId(), person.getLegalEntityId()));
            }
        }
        return targets;
    }

    /**
     * 対象者を法人ごとの実行に分け、1人終わるごとに結果を保存しながら送る（#1714）。
     * 同じ法人・月・方向の実行が既に動いていれば、誰にも送らずに断る。
     */
    private void runPushTargets(YearMonth target, AttendanceProvider provider,
                                List<SyncTarget> targets, AttendanceSyncResultDto result) {
        Map<Long, List<SyncTarget>> byLegalEntity = groupByLegalEntity(targets);
        assertNoActiveLease(target, "push", byLegalEntity.keySet());
        for (Map.Entry<Long, List<SyncTarget>> entry : byLegalEntity.entrySet()) {
            AttendanceSyncRun run = createRun(target, "push", provider.source(),
                    legalEntityIdOrNull(entry.getKey()), entry.getValue().size(), STATUS_RUNNING);
            for (SyncTarget syncTarget : entry.getValue()) {
                upsertPersonPending(run, syncTarget, target, "push");
            }
            processPushRun(run, target, provider, result);
        }
    }

    /**
     * 実行の未完了の人を順に送る（#1715）。制限に当たったら残りを止めて待機に入り、
     * 時刻が来たらWorkerが続きから進める。送信済みの人には送らない。
     *
     * @return 待機に入った場合true
     */
    private boolean processPushRun(AttendanceSyncRun run, YearMonth target, AttendanceProvider provider,
                                   AttendanceSyncResultDto result) {
        for (AttendanceSyncPerson person : pendingPersonsOfRun(run)) {
            if (!renewLease(run, target, "push")) {
                result.getErrors().add("run=" + run.getId() + ": error.attendance.sync.leaseLost");
                cancelRunLeaseLost(run);
                return false;
            }
            PauseSignal pause = pushOne(run,
                    new SyncTarget(person.getEngineerId(), person.getLegalEntityId()),
                    target, provider, result);
            refreshRunCounts(run);
            if (pause != null) {
                return handlePause(run, target, "push", pause, result);
            }
        }
        finishRun(run, target, "push");
        return false;
    }

    /** 要員1人を送り、結果をその場で保存する。送る直前に勤怠を読み直す（#1714）。 */
    private PauseSignal pushOne(AttendanceSyncRun run, SyncTarget syncTarget, YearMonth target,
                                AttendanceProvider provider, AttendanceSyncResultDto result) {
        AttendanceSyncPerson person = findPerson(syncTarget.engineerId(), target, "push");
        markPersonRunning(person);
        try {
            AttendanceMonth monthRow = attendanceMonthMapper.selectOne(new LambdaQueryWrapper<AttendanceMonth>()
                    .eq(AttendanceMonth::getEngineerId, syncTarget.engineerId())
                    .eq(AttendanceMonth::getWorkMonth, target.atDay(1))
                    .last("LIMIT 1"));
            if (monthRow == null || (!APPROVED.equals(monthRow.getStatus()) && !CLOSED.equals(monthRow.getStatus()))) {
                savePersonResult(person, STATUS_SKIPPED, null, null, null,
                        "error.attendance.sync.notApproved", null);
                result.setSkippedCount(value(result.getSkippedCount()) + 1);
                return null;
            }
            AttendanceMonthlyPayload payload = buildPayload(monthRow, target);
            String hash = payloadHash(payload);
            String snapshot = objectMapper.writeValueAsString(payload);
            boolean accepted = provider.pushMonthly(payload, hash, result.getCorrelationId());
            savePersonResult(person, STATUS_SUCCEEDED, accepted ? "PUSHED" : "DUPLICATE",
                    hash, snapshot, null, LocalDateTime.now());
            if (accepted) {
                result.setPushedCount(value(result.getPushedCount()) + 1);
            } else {
                // freee側の値が既に同じ（タイムアウト後に反映済みだった場合を含む）。
                // PUTを重ねずに成功として確定する（#1714）。
                result.setDuplicateSkippedCount(value(result.getDuplicateSkippedCount()) + 1);
            }
        } catch (BusinessException e) {
            if (AttendanceProvider.NOT_LINKED_KEY.equals(e.getMessage())) {
                savePersonResult(person, STATUS_NOT_LINKED, null, null, null, e.getMessage(), null);
                result.setNotLinkedSkippedCount(value(result.getNotLinkedSkippedCount()) + 1);
            } else if (isPermissionDenied(e)) {
                // 権限誤りと確定している。待っても回復しないので、残りを送らず
                // 失敗にして終える（60秒・600秒の空振り待機をしない）。
                savePersonResult(person, STATUS_FAILED, null, null, null, safeMessage(e), null);
                return new PauseSignal(person.getId(), 0, false, true, safeMessage(e));
            } else if (e.getCode() == 429) {
                // 制限に当たったら次の人へ進まず、Retry-Afterの間その接続の残りを止める（#1715）。
                // 403抑制（rateLimitSuspected）は秒数が無くても抑制の約10分を待つ。
                revertPersonPending(person, safeMessage(e));
                return new PauseSignal(person.getId(), pauseWaitSeconds(e, 60), false, false, safeMessage(e));
            } else if (e.getCode() == 403) {
                // 制限の403の可能性がある。まず約10分止め、待った後も403なら権限の誤りとする（#1715）
                revertPersonPending(person, safeMessage(e));
                return new PauseSignal(person.getId(), pauseWaitSeconds(e, 600), true, false, safeMessage(e));
            } else {
                String status = isUnconfirmed(e) ? STATUS_UNKNOWN : STATUS_FAILED;
                savePersonResult(person, status, null, null, null, safeMessage(e), null);
                result.getErrors().add("engineer=" + syncTarget.engineerId() + ": " + safeMessage(e));
            }
        } catch (Exception e) {
            // 送信できたか分からない失敗は「確認できていない」として残す。
            // 送り直し時にproviderがfreeeの値を読み、同じならPUTを重ねず成功になる。
            savePersonResult(person, STATUS_UNKNOWN, null, null, null, safeMessage(e), null);
            result.getErrors().add("engineer=" + syncTarget.engineerId() + ": " + safeMessage(e));
        }
        return null;
    }

    /**
     * タイムアウト・5xx等、freeeに反映されたか分からない失敗か。
     * 429・403・400・404は「送れていない」ことが分かるので通常の失敗にする。
     */
    private boolean isUnconfirmed(BusinessException e) {
        return switch (e.getCode()) {
            case 400, 401, 403, 404, 409, 429 -> false;
            default -> true;
        };
    }

    /** 権限誤りと確定した失敗か。制限の可能性がある403（rateLimitSuspected）とは区別する。 */
    private boolean isPermissionDenied(BusinessException e) {
        String messageKey = e.getMessageKey() != null ? e.getMessageKey() : e.getMessage();
        return "error.payroll.permissionDenied".equals(messageKey);
    }

    /**
     * 制限で待つ秒数。例外が運ぶ残り秒数を優先し、無ければ403抑制の約10分、
     * それ以外は既定値を使う（抑制が解ける前に60秒刻みで空振りしないため）。
     */
    private int pauseWaitSeconds(BusinessException e, int defaultSeconds) {
        if (e.getRetryAfterSeconds() != null) {
            return Math.max(1, e.getRetryAfterSeconds());
        }
        String messageKey = e.getMessageKey() != null ? e.getMessageKey() : e.getMessage();
        return "error.payroll.rateLimitSuspected".equals(messageKey) ? 600 : defaultSeconds;
    }


    @Override
    public AttendanceSyncResultDto syncPull(String month) {
        YearMonth target = parseMonth(month);
        AttendanceProvider provider = resolveUsableProvider();
        AttendanceSyncResultDto result = newResult(provider.source(), "pull", target);
        // R5-P1-01: caller scopeを解決する（管理者=全件(null)、HR=担当法人の要員、マネージャー=組織scope）。
        // R5-P2-03: cursorはlegal entity別（attendance.sync.freee.cursor.le.<id>）に保持する。
        List<Long> providerTargets = provider.pullTargetEngineerIds();
        if (providerTargets == null) {
            // 対象者を列挙できないproviderは一括取得し、要員ごとに分けて保存する。
            pullGrouped(target, provider, result, null, pullScopeEngineerIds(target), pullScopeLegalEntityIds(target));
        } else {
            List<SyncTarget> targets = pullTargetsInScope(target, providerTargets);
            runPullTargets(target, provider, targets, result);
        }
        finish(result);
        return result;
    }

    /** providerの対象者をcaller scope（要員・法人）で絞る。scope外の人は取得もしない。 */
    private List<SyncTarget> pullTargetsInScope(YearMonth target, List<Long> providerTargets) {
        Set<Long> scopedEngineerIds = pullScopeEngineerIds(target);
        Set<Long> scopeLegalEntityIds = pullScopeLegalEntityIds(target);
        List<SyncTarget> targets = new ArrayList<>();
        for (Long engineerId : providerTargets) {
            if (engineerId == null || (scopedEngineerIds != null && !scopedEngineerIds.contains(engineerId))) {
                continue;
            }
            Long legalEntityId = legalEntityIdOfEngineer(engineerId, target);
            if (legalEntityId == null || !scopeLegalEntityIds.contains(legalEntityId)) {
                continue;
            }
            targets.add(new SyncTarget(engineerId, legalEntityId));
        }
        return targets;
    }

    /**
     * 対象者を法人ごとの実行に分け、1人ごとに取得して結果を保存する（#1714）。
     * 1人の取得失敗でほかの人の分を捨てない。cursorは失敗の無かった法人だけ進める
     * （失敗した人の分を飛ばして進めると、その人の外部更新を二度と取れなくなるため）。
     */
    private void runPullTargets(YearMonth target, AttendanceProvider provider,
                                List<SyncTarget> targets, AttendanceSyncResultDto result) {
        Map<Long, List<SyncTarget>> byLegalEntity = groupByLegalEntity(targets);
        assertNoActiveLease(target, "pull", byLegalEntity.keySet());
        Map<Long, Map<LocalDate, EmployeeAttendance>> internalByEngineer = new HashMap<>();
        AttendanceAdminHrRecipients[] recipients = new AttendanceAdminHrRecipients[1];
        for (Map.Entry<Long, List<SyncTarget>> entry : byLegalEntity.entrySet()) {
            AttendanceSyncRun run = createRun(target, "pull", provider.source(),
                    legalEntityIdOrNull(entry.getKey()), entry.getValue().size(), STATUS_RUNNING);
            for (SyncTarget syncTarget : entry.getValue()) {
                upsertPersonPending(run, syncTarget, target, "pull");
            }
            processPullRun(run, target, provider, result, internalByEngineer, recipients);
        }
    }

    /**
     * 実行の未完了の人を順に取得する（#1715）。制限に当たったら残りを止めて待機に入る。
     * cursorは失敗・待機の無かった場合だけ進める（失敗した人の分を飛ばさないため）。
     *
     * @return 待機に入った場合true
     */
    private boolean processPullRun(AttendanceSyncRun run, YearMonth target, AttendanceProvider provider,
                                   AttendanceSyncResultDto result,
                                   Map<Long, Map<LocalDate, EmployeeAttendance>> internalByEngineer,
                                   AttendanceAdminHrRecipients[] recipients) {
        Long legalEntityId = run.getLegalEntityId();
        String cursorBefore = readCursor(legalEntityId);
        String[] cursorAfter = {cursorBefore};
        boolean[] anyFailure = {false};
        ZoneId zone = tenantZone();
        boolean leaseLost = false;
        for (AttendanceSyncPerson person : pendingPersonsOfRun(run)) {
            if (!renewLease(run, target, "pull")) {
                result.getErrors().add("run=" + run.getId() + ": error.attendance.sync.leaseLost");
                anyFailure[0] = true;
                leaseLost = true;
                break;
            }
            PauseSignal pause = pullOne(run,
                    new SyncTarget(person.getEngineerId(), person.getLegalEntityId()),
                    target, provider, cursorBefore, zone,
                    internalByEngineer, recipients, cursorAfter, anyFailure, result);
            refreshRunCounts(run);
            if (pause != null) {
                return handlePause(run, target, "pull", pause, result);
            }
        }
        if (leaseLost) {
            cancelRunLeaseLost(run);
        } else {
            finishRun(run, target, "pull");
        }
        if (!anyFailure[0] && cursorAfter[0] != null && !cursorAfter[0].equals(cursorBefore)) {
            saveCursor(legalEntityId, cursorAfter[0]);
        }
        if (cursorAfter[0] != null && (result.getCursor() == null
                || cursorAfter[0].compareTo(result.getCursor()) > 0)) {
            result.setCursor(cursorAfter[0]);
        }
        return false;
    }

    /** 要員1人分を取得・照合し、結果をその場で保存する（#1714）。 */
    private PauseSignal pullOne(AttendanceSyncRun run, SyncTarget syncTarget, YearMonth target,
                         AttendanceProvider provider, String cursor, ZoneId zone,
                         Map<Long, Map<LocalDate, EmployeeAttendance>> internalByEngineer,
                         AttendanceAdminHrRecipients[] recipients, String[] cursorAfter,
                         boolean[] anyFailure, AttendanceSyncResultDto result) {
        AttendanceSyncPerson person = findPerson(syncTarget.engineerId(), target, "pull");
        markPersonRunning(person);
        AttendanceSyncResultDto personResult = AttendanceSyncResultDto.empty();
        try {
            List<ExternalAttendanceRecord> records =
                    provider.fetchForMonthEngineer(target, cursor, syncTarget.engineerId());
            personResult.setPulledCount(records.size());
            processPullRecords(records, target, syncTarget.legalEntityId(), cursor, zone,
                    internalByEngineer, recipients, cursorAfter, personResult);
            String snapshot = objectMapper.writeValueAsString(records);
            savePullPersonResult(person, STATUS_SUCCEEDED, personResult,
                    payloadHashOf(snapshot), snapshot, null);
        } catch (BusinessException e) {
            if (isPermissionDenied(e)) {
                // 権限誤りと確定している。待機せず残りを失敗にして終える。
                anyFailure[0] = true;
                savePullPersonResult(person, STATUS_FAILED, personResult, null, null, safeMessage(e));
                return new PauseSignal(person.getId(), 0, false, true, safeMessage(e));
            }
            if (e.getCode() == 429 || e.getCode() == 403) {
                // 制限に当たったら次の人へ進まず残りを止める（#1715）。取得できていないので失敗にはしない。
                // 403抑制（rateLimitSuspected）は秒数が無くても抑制の約10分を待つ。
                revertPersonPending(person, safeMessage(e));
                int wait = pauseWaitSeconds(e, e.getCode() == 429 ? 60 : 600);
                return new PauseSignal(person.getId(), wait, e.getCode() == 403, false, safeMessage(e));
            }
            anyFailure[0] = true;
            savePullPersonResult(person, STATUS_FAILED, personResult, null, null, safeMessage(e));
            personResult.getErrors().add("engineer=" + syncTarget.engineerId() + ": " + safeMessage(e));
        } catch (Exception e) {
            anyFailure[0] = true;
            savePullPersonResult(person, STATUS_FAILED, personResult, null, null, safeMessage(e));
            personResult.getErrors().add("engineer=" + syncTarget.engineerId() + ": " + safeMessage(e));
        }
        mergePullResult(result, personResult);
        return null;
    }

    /**
     * 対象者を列挙できないproviderの一括取得。取得後に要員ごとに分けて保存するので、
     * 1人の処理失敗でほかの人の分は捨てない（取得自体の失敗は全体のエラーになる）。
     */
    private void pullGrouped(YearMonth target, AttendanceProvider provider, AttendanceSyncResultDto result,
                             AttendanceSyncRun existingRun, Set<Long> scopedEngineerIds,
                             Set<Long> scopeLegalEntityIds) {
        Map<Long, String> cursorByLegalEntity = new HashMap<>();
        String fetchCursor = null;
        for (Long legalEntityId : scopeLegalEntityIds) {
            String c = readCursor(legalEntityId);
            cursorByLegalEntity.put(legalEntityId, c);
            if (c != null && (fetchCursor == null || c.compareTo(fetchCursor) < 0)) {
                fetchCursor = c;
            }
        }
        List<ExternalAttendanceRecord> records;
        try {
            records = provider.fetchForMonth(target, fetchCursor);
        } catch (Exception e) {
            result.getErrors().add("pull: " + safeMessage(e));
            return;
        }
        result.setPulledCount(records.size());
        Map<Long, List<ExternalAttendanceRecord>> byEngineer = new java.util.LinkedHashMap<>();
        Map<Long, Long> legalByEngineer = new HashMap<>();
        for (ExternalAttendanceRecord record : records) {
            if (record.getWorkDate() == null || !YearMonth.from(record.getWorkDate()).equals(target)) {
                continue;
            }
            if (record.getEngineerId() == null) {
                resolveEngineer(record);
            }
            if (record.getEngineerId() == null
                    || (scopedEngineerIds != null && !scopedEngineerIds.contains(record.getEngineerId()))) {
                continue;
            }
            Long legalEntityId = legalEntityIdOf(record, target);
            if (legalEntityId == null || !scopeLegalEntityIds.contains(legalEntityId)) {
                continue;
            }
            byEngineer.computeIfAbsent(record.getEngineerId(), k -> new ArrayList<>()).add(record);
            legalByEngineer.put(record.getEngineerId(), legalEntityId);
        }
        List<SyncTarget> targets = byEngineer.keySet().stream()
                .map(id -> new SyncTarget(id, legalByEngineer.get(id)))
                .toList();
        Map<Long, List<SyncTarget>> byLegalEntity = groupByLegalEntity(targets);
        if (existingRun == null) {
            assertNoActiveLease(target, "pull", byLegalEntity.keySet());
        } else {
            attendanceSyncRunMapper.update(null,
                    new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<AttendanceSyncRun>()
                            .eq(AttendanceSyncRun::getId, existingRun.getId())
                            .set(AttendanceSyncRun::getTotalCount, targets.size()));
            existingRun.setTotalCount(targets.size());
        }
        ZoneId zone = tenantZone();
        Map<Long, Map<LocalDate, EmployeeAttendance>> internalByEngineer = new HashMap<>();
        AttendanceAdminHrRecipients[] recipients = new AttendanceAdminHrRecipients[1];
        for (Map.Entry<Long, List<SyncTarget>> entry : byLegalEntity.entrySet()) {
            Long legalEntityId = legalEntityIdOrNull(entry.getKey());
            AttendanceSyncRun run = existingRun != null ? existingRun
                    : createRun(target, "pull", provider.source(),
                    legalEntityId, entry.getValue().size(), STATUS_RUNNING);
            String cursorBefore = cursorByLegalEntity.get(legalEntityId);
            String[] cursorAfter = {cursorBefore};
            boolean[] anyFailure = {false};
            try {
                for (SyncTarget syncTarget : entry.getValue()) {
                    upsertPersonPending(run, syncTarget, target, "pull");
                }
                for (SyncTarget syncTarget : entry.getValue()) {
                    AttendanceSyncPerson person = findPerson(syncTarget.engineerId(), target, "pull");
                    markPersonRunning(person);
                    AttendanceSyncResultDto personResult = AttendanceSyncResultDto.empty();
                    List<ExternalAttendanceRecord> own = byEngineer.get(syncTarget.engineerId());
                    personResult.setPulledCount(own.size());
                    try {
                        processPullRecords(own, target, legalEntityId, cursorBefore, zone,
                                internalByEngineer, recipients, cursorAfter, personResult);
                        String snapshot = objectMapper.writeValueAsString(own);
                        savePullPersonResult(person, STATUS_SUCCEEDED, personResult,
                                payloadHashOf(snapshot), snapshot, null);
                    } catch (Exception e) {
                        anyFailure[0] = true;
                        savePullPersonResult(person, STATUS_FAILED, personResult, null, null, safeMessage(e));
                        personResult.getErrors().add("engineer=" + syncTarget.engineerId() + ": " + safeMessage(e));
                    }
                    // pulledCountは全体で数え済みのため、ここでは合算しない
                    personResult.setPulledCount(0);
                    mergePullResult(result, personResult);
                    refreshRunCounts(run);
                }
            } finally {
                if (existingRun == null) {
                    finishRun(run, target, "pull");
                }
            }
            if (!anyFailure[0] && cursorAfter[0] != null && !cursorAfter[0].equals(cursorBefore)) {
                saveCursor(legalEntityId, cursorAfter[0]);
            }
            if (cursorAfter[0] != null && (result.getCursor() == null
                    || cursorAfter[0].compareTo(result.getCursor()) > 0)) {
                result.setCursor(cursorAfter[0]);
            }
        }
    }

    /**
     * 外部レコードを照合する（締め済み・承認済み月への外部更新は拒否してfinding）。
     * cursor以前のレコードは処理済みとして飛ばし、処理した分だけcursor候補を進める。
     */
    private void processPullRecords(List<ExternalAttendanceRecord> records, YearMonth target,
                                    Long legalEntityId, String initialCursor, ZoneId zone,
                                    Map<Long, Map<LocalDate, EmployeeAttendance>> internalByEngineer,
                                    AttendanceAdminHrRecipients[] recipients, String[] cursorAfter,
                                    AttendanceSyncResultDto personResult) {
        for (ExternalAttendanceRecord record : records) {
            if (record.getWorkDate() == null || !YearMonth.from(record.getWorkDate()).equals(target)) {
                continue;
            }
            if (record.getEngineerId() == null) {
                resolveEngineer(record);
            }
            if (record.getEngineerId() == null) {
                continue;
            }
            String normalizedUpdated = normalizeUpdatedAt(record.getUpdatedAt(), zone);
            // 開始時点のcursor以前は前回処理済み。同じ取得内の同値・順不同レコードは飛ばさない。
            if (normalizedUpdated != null && initialCursor != null
                    && normalizedUpdated.compareTo(initialCursor) <= 0) {
                continue;
            }
            AttendanceMonth monthRow = findAttendanceMonth(record, target);
            boolean closedOrApproved = monthRow != null
                    && (APPROVED.equals(monthRow.getStatus()) || CLOSED.equals(monthRow.getStatus()));
            if (closedOrApproved && isSnapshotOfInternal(record, target, internalByEngineer)) {
                personResult.setMatchedCount(value(personResult.getMatchedCount()) + 1);
            } else if (closedOrApproved) {
                if (recipients[0] == null) {
                    recipients[0] = AttendanceAdminHrRecipients.load(
                            sysUserMapper,
                            attendanceScopeResolver,
                            com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext(),
                            target);
                }
                rejectExternalUpdate(record, target,
                        monthRow.getLegalEntityId() != null ? monthRow.getLegalEntityId() : legalEntityId,
                        recipients[0]);
                personResult.setRejectedCount(value(personResult.getRejectedCount()) + 1);
            } else {
                reconcile(record, target, internalByEngineer, personResult);
            }
            if (normalizedUpdated != null
                    && (cursorAfter[0] == null || normalizedUpdated.compareTo(cursorAfter[0]) > 0)) {
                cursorAfter[0] = normalizedUpdated;
            }
        }
    }

    private void mergePullResult(AttendanceSyncResultDto result, AttendanceSyncResultDto personResult) {
        result.setPulledCount(value(result.getPulledCount()) + value(personResult.getPulledCount()));
        result.setRegisteredCount(value(result.getRegisteredCount()) + value(personResult.getRegisteredCount()));
        result.setRejectedCount(value(result.getRejectedCount()) + value(personResult.getRejectedCount()));
        result.setMatchedCount(value(result.getMatchedCount()) + value(personResult.getMatchedCount()));
        result.setDiffCount(value(result.getDiffCount()) + value(personResult.getDiffCount()));
        result.setUnmatchedCount(value(result.getUnmatchedCount()) + value(personResult.getUnmatchedCount()));
        if (personResult.getDifferences() != null) {
            for (AttendanceSyncResultDto.ReconciliationItem item : personResult.getDifferences()) {
                if (result.getDifferences().size() < 20) {
                    result.getDifferences().add(item);
                }
            }
        }
        result.getErrors().addAll(personResult.getErrors());
    }


    /**
     * R5-P2-03: pullのcaller scope法人集合（design §5.3）。
     * 管理者=全法人、HR=担当法人、マネージャー=組織scope要員の属する法人。
     */
    private Set<Long> pullScopeLegalEntityIds(YearMonth target) {
        String role = SecurityUtils.currentRole();
        if ("管理者".equals(role)) {
            return attendanceScopeResolver.allLegalEntityIds();
        }
        if ("HR".equals(role)) {
            Set<Long> ids = attendanceScopeResolver.allowedHrLegalEntityIds(
                    SecurityUtils.currentUserId(), target.atEndOfMonth());
            return ids == null ? Set.of() : ids;
        }
        if ("マネージャー".equals(role)) {
            Set<Long> engineerIds = organizationScopeService.hasFullAccess()
                    ? null : organizationScopeService.allowedEngineerIds(target.atEndOfMonth());
            if (engineerIds == null) {
                return attendanceScopeResolver.allLegalEntityIds();
            }
            if (engineerIds.isEmpty()) {
                return Set.of();
            }
            List<AttendanceMonth> months = attendanceMonthMapper.selectList(
                    new LambdaQueryWrapper<AttendanceMonth>()
                            .eq(AttendanceMonth::getWorkMonth, target.atDay(1))
                            .in(AttendanceMonth::getEngineerId, engineerIds)
                            .isNotNull(AttendanceMonth::getLegalEntityId));
            Set<Long> legalEntityIds = new HashSet<>();
            for (AttendanceMonth m : months) {
                legalEntityIds.add(m.getLegalEntityId());
            }
            return legalEntityIds;
        }
        throw BusinessException.of(403, "error.attendance.roleDenied");
    }

    /** レコードの所属法人を解決する（対象月のmonth行→要員の現在所属組織→不明）。 */
    private Long legalEntityIdOf(ExternalAttendanceRecord record, YearMonth target) {
        AttendanceMonth month = attendanceMonthMapper.selectOne(new LambdaQueryWrapper<AttendanceMonth>()
                .eq(AttendanceMonth::getEngineerId, record.getEngineerId())
                .eq(AttendanceMonth::getWorkMonth, target.atDay(1))
                .last("LIMIT 1"));
        if (month != null && month.getLegalEntityId() != null) {
            return month.getLegalEntityId();
        }
        Engineer engineer = engineerMapper.selectById(record.getEngineerId());
        if (engineer != null && engineer.getOrganizationId() != null) {
            Long legalEntityId = organizationLegalEntityId(engineer.getOrganizationId());
            if (legalEntityId != null) {
                return legalEntityId;
            }
        }
        return null;
    }

    private Long organizationLegalEntityId(Long organizationId) {
        com.ses.entity.OrganizationUnit org = organizationUnitMapper.selectById(organizationId);
        return org == null ? null : org.getLegalEntityId();
    }

    /**
     * R5-P1-01: pullのcaller scope要員集合（design §5.3）。
     * 管理者=null（全件）、HR=担当法人の要員（対象月末asOf）、マネージャー=組織scope
     * （hasFullAccess先判定＋対象月末asOf）。営業・要員は403。
     */
    private Set<Long> pullScopeEngineerIds(YearMonth target) {
        String role = SecurityUtils.currentRole();
        if ("管理者".equals(role)) {
            return null;
        }
        if ("HR".equals(role)) {
            return attendanceScopeResolver.allowedHrEngineerIds(
                    SecurityUtils.currentUserId(), target.atEndOfMonth());
        }
        if ("マネージャー".equals(role)) {
            if (organizationScopeService.hasFullAccess()) {
                return null;
            }
            return organizationScopeService.allowedEngineerIds(target.atEndOfMonth());
        }
        throw BusinessException.of(403, "error.attendance.roleDenied");
    }

    /**
     * R5-P2-02: 外部レコードと本システムの該当日次（source=manual/system）を比較し、
     * 一致/差異/対応なしを結果へ集計する。DBへは登録しない（read-only照合）。
     */
    private void reconcile(ExternalAttendanceRecord record, YearMonth target,
                           Map<Long, Map<LocalDate, EmployeeAttendance>> internalByEngineer,
                           AttendanceSyncResultDto result) {
        if (record.getEngineerId() == null) {
            resolveEngineer(record);
        }
        if (record.getEngineerId() == null || record.getWorkDate() == null) {
            result.setUnmatchedCount(value(result.getUnmatchedCount()) + 1);
            return;
        }
        Map<LocalDate, EmployeeAttendance> days = internalByEngineer.computeIfAbsent(
                record.getEngineerId(), id -> loadInternalDays(id, target));
        EmployeeAttendance internal = days.get(record.getWorkDate());
        String externalValue = externalValue(record);
        if (internal == null) {
            result.setUnmatchedCount(value(result.getUnmatchedCount()) + 1);
            // 本システムに該当日次が無いことは internalValue=null で返し、画面が表示言語で表す。
            addDifference(result, record, externalValue, null);
            return;
        }
        String internalValue = internalValue(internal);
        if (externalValue.equals(internalValue)) {
            result.setMatchedCount(value(result.getMatchedCount()) + 1);
        } else {
            result.setDiffCount(value(result.getDiffCount()) + 1);
            addDifference(result, record, externalValue, internalValue);
        }
    }

    /**
     * 更新日時を持たない外部レコード（月単位のスナップショット）が本システムの日次と同じ値か。
     * 更新日時のある外部（cursor差分）は、差分として届いた時点で外部更新とみなすため対象外。
     */
    private boolean isSnapshotOfInternal(ExternalAttendanceRecord record, YearMonth target,
                                         Map<Long, Map<LocalDate, EmployeeAttendance>> internalByEngineer) {
        if (record.getUpdatedAt() != null || record.getEngineerId() == null || record.getWorkDate() == null) {
            return false;
        }
        EmployeeAttendance internal = internalByEngineer
                .computeIfAbsent(record.getEngineerId(), id -> loadInternalDays(id, target))
                .get(record.getWorkDate());
        return internal != null && externalValue(record).equals(internalValue(internal));
    }

    private Map<LocalDate, EmployeeAttendance> loadInternalDays(Long engineerId, YearMonth target) {
        Map<LocalDate, EmployeeAttendance> result = new HashMap<>();
        List<EmployeeAttendance> days = employeeAttendanceMapper.selectList(
                new LambdaQueryWrapper<EmployeeAttendance>()
                        .eq(EmployeeAttendance::getEngineerId, engineerId)
                        .ge(EmployeeAttendance::getWorkDate, target.atDay(1))
                        .le(EmployeeAttendance::getWorkDate, target.atEndOfMonth())
                        .in(EmployeeAttendance::getSource, "manual", "system"));
        for (EmployeeAttendance day : days) {
            result.put(day.getWorkDate(), day);
        }
        return result;
    }

    /** 外部レコードと本システム日次の比較文字列（R5-P2-02）。nullは0として扱う。 */
    private String externalValue(ExternalAttendanceRecord record) {
        return "in=" + time(record.getClockIn()) + " out=" + time(record.getClockOut())
                + " break=" + value(record.getBreakMinutes())
                + " reg=" + value(record.getRegularMinutes())
                + " ot=" + value(record.getOvertimeMinutes())
                + " hol=" + value(record.getHolidayMinutes())
                + " ln=" + value(record.getLateNightMinutes());
    }

    private String internalValue(EmployeeAttendance day) {
        return "in=" + time(day.getClockIn()) + " out=" + time(day.getClockOut())
                + " break=" + value(day.getBreakMinutes())
                + " reg=" + value(day.getRegularMinutes())
                + " ot=" + value(day.getOvertimeMinutes())
                + " hol=" + value(day.getHolidayMinutes())
                + " ln=" + value(day.getLateNightMinutes());
    }

    private String time(java.time.LocalTime t) {
        return t == null ? "" : t.toString();
    }

    private void addDifference(AttendanceSyncResultDto result, ExternalAttendanceRecord record,
                               String externalValue, String internalValue) {
        if (result.getDifferences() == null) {
            result.setDifferences(new ArrayList<>());
        }
        if (result.getDifferences().size() >= 20) {
            return;
        }
        result.getDifferences().add(AttendanceSyncResultDto.ReconciliationItem.builder()
                .sourceExternalId(record.getSourceExternalId())
                .engineerId(record.getEngineerId())
                .workDate(record.getWorkDate() == null ? null : record.getWorkDate().toString())
                .externalValue(externalValue)
                .internalValue(internalValue)
                .build());
    }

    /**
     * R5-P2-01: tenant timezone（attendance.sync.timezone、既定Asia/Tokyo）を返す。
     * design §3「timezoneはAsia/Tokyo固定ではなくtenant設定」の実体。
     * SystemConfigServiceのキャッシュはafterCommit更新のため、同一tx内のreadはmapper直読みにする。
     */
    private ZoneId tenantZone() {
        com.ses.entity.SystemConfig config = systemConfigMapper.selectById(CONFIG_TIMEZONE);
        String configured = config == null || config.getConfigValue() == null
                ? "Asia/Tokyo" : config.getConfigValue();
        try {
            return ZoneId.of(configured);
        } catch (Exception e) {
            log.warn("attendance.sync.timezoneの値が不正なためAsia/Tokyoを使います: {}", configured);
            return ZoneId.of("Asia/Tokyo");
        }
    }

    /**
     * R5-P2-01: 外部updated_at（ISO-8601）をtenant timezoneで正規化したISO文字列へ変換する。
     * zone無し文字列はtenant timezoneで解釈し、zone付きはそのまま正規化する。
     */
    private String normalizeUpdatedAt(String updatedAt, ZoneId zone) {
        if (updatedAt == null || updatedAt.isBlank()) {
            return null;
        }
        try {
            if (updatedAt.endsWith("Z") || updatedAt.indexOf('+') > 10 && updatedAt.contains(":")) {
                return java.time.OffsetDateTime.parse(updatedAt).toInstant().toString();
            }
            return java.time.LocalDateTime.parse(updatedAt).atZone(zone).toInstant().toString();
        } catch (DateTimeParseException e) {
            return updatedAt;
        }
    }



    // ===== #1715: 裏ジョブとしての受付と実行 =====

    /**
     * 制限で残りを止める合図。permissionSuspectedは制限の可能性がある403。
     * terminalFailureは権限誤りが確定した等、待っても回復しないため残りを
     * 失敗にして終える合図（待機には入らない）。
     */
    private record PauseSignal(Long personId, int waitSeconds, boolean permissionSuspected,
                               boolean terminalFailure, String errorMessage) {
    }

    /**
     * 受付は1つの取引で登録する（#1715）。実行行・リース・対象者行（と一括取得の
     * scope控え）がそろう前にWorkerへ見えると、対象者0人の実行を成功として
     * 終えてしまうため、commitまでは他から見えない形にする。途中で失敗すれば
     * 片方向だけ・対象者だけが残ることもない。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public List<AttendanceSyncRunDto> enqueue(String month, String direction, boolean retryFailed) {
        YearMonth target = parseMonth(month);
        if (!Set.of("push", "pull", "all").contains(direction)) {
            throw BusinessException.of(400, "error.attendance.sync.invalidDirection");
        }
        AttendanceProvider provider = resolveUsableProvider();
        List<String> directions = "all".equals(direction) ? List.of("push", "pull") : List.of(direction);
        // 両方向とも対象と排他を先に確かめ、片方だけ登録される状態を作らない
        Map<String, List<SyncTarget>> targetsByDirection = new HashMap<>();
        Map<String, Boolean> groupedPull = new HashMap<>();
        for (String dir : directions) {
            List<SyncTarget> targets;
            if (retryFailed) {
                targets = retryTargets(target, dir);
            } else if ("push".equals(dir)) {
                targets = new ArrayList<>();
                for (AttendanceMonth monthRow : monthsForScope(target)) {
                    if (APPROVED.equals(monthRow.getStatus()) || CLOSED.equals(monthRow.getStatus())) {
                        targets.add(new SyncTarget(monthRow.getEngineerId(), monthRow.getLegalEntityId()));
                    }
                }
            } else {
                List<Long> providerTargets = provider.pullTargetEngineerIds();
                if (providerTargets == null) {
                    // 対象者を列挙できないproviderは、Workerが取得後に人ごとに分ける
                    groupedPull.put(dir, true);
                    targets = List.of(new SyncTarget(null, null));
                } else {
                    targets = pullTargetsInScope(target, providerTargets);
                }
            }
            targetsByDirection.put(dir, targets);
            if (!targets.isEmpty()) {
                if (groupedPull.getOrDefault(dir, false)) {
                    // 一括取得は法人をまたぐため、scope内の全法人について排他を確かめる
                    Set<Long> keys = new HashSet<>();
                    pullScopeLegalEntityIds(target).forEach(id -> keys.add(id == null ? 0L : id));
                    keys.add(0L);
                    assertNoActiveLease(target, dir, keys);
                } else {
                    assertNoActiveLease(target, dir, groupByLegalEntity(targets).keySet());
                }
            }
        }
        List<AttendanceSyncRunDto> runs = new ArrayList<>();
        for (String dir : directions) {
            List<SyncTarget> targets = targetsByDirection.get(dir);
            if (targets.isEmpty()) {
                continue;
            }
            if (groupedPull.getOrDefault(dir, false)) {
                AttendanceSyncRun run = createRun(target, dir, provider.source(), null, 0, STATUS_PENDING);
                // Workerでscopeを広げないよう、受付時のcaller scopeを控える
                Map<String, Object> scope = new HashMap<>();
                Set<Long> scopedEngineers = pullScopeEngineerIds(target);
                scope.put("engineerIds", scopedEngineers == null ? null : new ArrayList<>(scopedEngineers));
                scope.put("legalEntityIds", new ArrayList<>(pullScopeLegalEntityIds(target)));
                try {
                    String snapshot = objectMapper.writeValueAsString(scope);
                    attendanceSyncRunMapper.update(null,
                            new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<AttendanceSyncRun>()
                                    .eq(AttendanceSyncRun::getId, run.getId())
                                    .set(AttendanceSyncRun::getScopeSnapshot, snapshot));
                    run.setScopeSnapshot(snapshot);
                } catch (Exception e) {
                    throw BusinessException.of(500, "error.attendance.sync.hashFailed");
                }
                runs.add(toRunDto(run));
                continue;
            }
            for (Map.Entry<Long, List<SyncTarget>> entry : groupByLegalEntity(targets).entrySet()) {
                AttendanceSyncRun run = createRun(target, dir, provider.source(),
                        legalEntityIdOrNull(entry.getKey()), entry.getValue().size(), STATUS_PENDING);
                for (SyncTarget syncTarget : entry.getValue()) {
                    upsertPersonPending(run, syncTarget, target, dir);
                }
                runs.add(toRunDto(run));
            }
        }
        return runs;
    }

    @Override
    public int processDueRuns(int limit) {
        // 再開予定が未来のWAITINGはSQLで除く。取得後に除くと、待機中の実行が
        // 取得枠を埋めて期限の来た実行がいつまでも進まなくなるため。
        List<AttendanceSyncRun> candidates = attendanceSyncRunMapper.selectList(
                new LambdaQueryWrapper<AttendanceSyncRun>()
                        .in(AttendanceSyncRun::getStatus, STATUS_PENDING, "WAITING", STATUS_RUNNING)
                        .and(w -> w.ne(AttendanceSyncRun::getStatus, "WAITING")
                                .or().isNull(AttendanceSyncRun::getNextAttemptAt)
                                .or().le(AttendanceSyncRun::getNextAttemptAt, LocalDateTime.now()))
                        .orderByAsc(AttendanceSyncRun::getId)
                        .last("LIMIT " + Math.max(1, Math.min(limit, 50) * 4)));
        int processed = 0;
        for (AttendanceSyncRun candidate : candidates) {
            if (processed >= limit) {
                break;
            }
            if (processRun(candidate.getId())) {
                processed++;
            }
        }
        return processed;
    }

    /**
     * 裏ジョブ1件を実行する（#1715）。画面を閉じても・アプリを再起動しても、
     * 人ごとの行の未完了分だけを続きから進める。送信済みの人には送らない。
     */
    boolean processRun(Long runId) {
        AttendanceSyncRun run = attendanceSyncRunMapper.selectById(runId);
        if (run == null || STATUS_SUCCEEDED.equals(run.getStatus())
                || STATUS_FAILED.equals(run.getStatus()) || "PARTIAL".equals(run.getStatus())
                || "CANCELLED".equals(run.getStatus())) {
            return false;
        }
        if ("WAITING".equals(run.getStatus()) && run.getNextAttemptAt() != null
                && run.getNextAttemptAt().isAfter(LocalDateTime.now())) {
            return false;
        }
        YearMonth target = YearMonth.parse(run.getWorkMonth());
        long legalKey = run.getLegalEntityId() == null ? 0L : run.getLegalEntityId();
        if (STATUS_RUNNING.equals(run.getStatus())
                && attendanceSyncLeaseMapper.countActive(run.getTenantId(), legalKey,
                run.getWorkMonth(), run.getDirection(), LocalDateTime.now()) > 0) {
            // リースが生きているRUNNINGは別のWorkerが処理中。再起動後の滞留だけを回収する
            return false;
        }
        // version CASでclaimし、2つのWorkerが同じ実行を同時に進めないようにする
        int claimed = attendanceSyncRunMapper.update(null,
                new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<AttendanceSyncRun>()
                        .eq(AttendanceSyncRun::getId, run.getId())
                        .eq(AttendanceSyncRun::getVersion, value(run.getVersion()))
                        .in(AttendanceSyncRun::getStatus, STATUS_PENDING, "WAITING", STATUS_RUNNING)
                        .set(AttendanceSyncRun::getStatus, STATUS_RUNNING)
                        .set(AttendanceSyncRun::getVersion, value(run.getVersion()) + 1)
                        .set(AttendanceSyncRun::getNextAttemptAt, null)
                        .set(AttendanceSyncRun::getStartedAt,
                                run.getStartedAt() == null ? LocalDateTime.now() : run.getStartedAt()));
        if (claimed == 0) {
            return false;
        }
        run = attendanceSyncRunMapper.selectById(runId);
        String previousTenant = com.ses.service.accounting.AccountingTenantContextHolder.getExplicitTenantId();
        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId(run.getTenantId());
        try {
            if (!acquireLeaseForRun(run, target)) {
                // リースを別の実行が持っている（期限切れ後に新しい受付が引き継いだ）。
                // この実行は進めずに取り消す。未完了の人は新しい実行・送り直しで進む。
                attendanceSyncRunMapper.update(null,
                        new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<AttendanceSyncRun>()
                                .eq(AttendanceSyncRun::getId, run.getId())
                                .set(AttendanceSyncRun::getStatus, "CANCELLED")
                                .set(AttendanceSyncRun::getFinishedAt, LocalDateTime.now()));
                return true;
            }
            AttendanceProvider provider;
            try {
                provider = resolveUsableProvider();
            } catch (BusinessException e) {
                failRemainingPersons(run, safeMessage(e));
                finishRun(run, target, run.getDirection());
                saveLastResult(resultFromRun(run));
                return true;
            }
            AttendanceSyncResultDto result = newResult(provider.source(), run.getDirection(), target);
            boolean paused;
            if ("push".equals(run.getDirection())) {
                paused = processPushRun(run, target, provider, result);
            } else if (pendingPersonsOfRun(run).isEmpty()
                    && value(run.getTotalCount()) == 0) {
                // 対象者を列挙できないproviderの一括取得（取得後に人ごとに分ける）。
                // scopeは受付時の控えを使い、Workerで広げない。
                Set<Long> scopedEngineers = null;
                Set<Long> scopeLegals = Set.of();
                try {
                    var scopeNode = objectMapper.readTree(
                            run.getScopeSnapshot() == null ? "{}" : run.getScopeSnapshot());
                    if (scopeNode.hasNonNull("engineerIds")) {
                        scopedEngineers = new HashSet<>();
                        for (var node : scopeNode.get("engineerIds")) {
                            scopedEngineers.add(node.asLong());
                        }
                    }
                    scopeLegals = new HashSet<>();
                    if (scopeNode.hasNonNull("legalEntityIds")) {
                        for (var node : scopeNode.get("legalEntityIds")) {
                            scopeLegals.add(node.asLong());
                        }
                    }
                } catch (Exception e) {
                    log.warn("attendance sync scope snapshot unreadable: runId={}", run.getId());
                }
                pullGrouped(target, provider, result, run, scopedEngineers, scopeLegals);
                paused = false;
                finishRun(run, target, run.getDirection());
                if (!result.getErrors().isEmpty()
                        && pendingPersonsOfRun(run).isEmpty()
                        && value(attendanceSyncRunMapper.selectById(run.getId()).getFailedCount()) == 0) {
                    // 取得自体が失敗した場合は成功に見せない
                    attendanceSyncRunMapper.update(null,
                            new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<AttendanceSyncRun>()
                                    .eq(AttendanceSyncRun::getId, run.getId())
                                    .set(AttendanceSyncRun::getStatus, STATUS_FAILED));
                }
            } else {
                paused = processPullRun(run, target, provider, result,
                        new HashMap<>(), new AttendanceAdminHrRecipients[1]);
            }
            if (!paused) {
                saveLastResult(resultFromRun(attendanceSyncRunMapper.selectById(run.getId())));
            }
            return true;
        } finally {
            com.ses.service.accounting.AccountingTenantContextHolder.setTenantId(previousTenant);
        }
    }

    /** 自分のリースを延ばすか、期限切れ・不在なら取り直す。別の実行が持っていればfalse。 */
    private boolean acquireLeaseForRun(AttendanceSyncRun run, YearMonth target) {
        long key = run.getLegalEntityId() == null ? 0L : run.getLegalEntityId();
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime expiresAt = now.plusMinutes(LEASE_MINUTES);
        if (attendanceSyncLeaseMapper.renew(run.getTenantId(), key, target.toString(),
                run.getDirection(), run.getLeaseToken(), expiresAt) == 1) {
            return true;
        }
        try {
            return attendanceSyncLeaseMapper.insertLease(run.getTenantId(), key, target.toString(),
                    run.getDirection(), run.getId(), run.getLeaseToken(), expiresAt) == 1;
        } catch (DuplicateKeyException duplicate) {
            return attendanceSyncLeaseMapper.takeOverExpired(run.getTenantId(), key, target.toString(),
                    run.getDirection(), run.getId(), run.getLeaseToken(), expiresAt, now) == 1;
        }
    }

    private List<AttendanceSyncPerson> pendingPersonsOfRun(AttendanceSyncRun run) {
        return attendanceSyncPersonMapper.selectList(new LambdaQueryWrapper<AttendanceSyncPerson>()
                .eq(AttendanceSyncPerson::getRunId, run.getId())
                .in(AttendanceSyncPerson::getStatus, STATUS_PENDING, STATUS_RUNNING)
                .orderByAsc(AttendanceSyncPerson::getEngineerId));
    }

    /**
     * 制限（429・制限の可能性がある403）で残りを止める（#1715）。
     * 待った後の403がもう一度返れば権限の誤りとして、残りを失敗にして終える。
     * 権限誤りが確定した失敗（terminalFailure）は待たずに同じく失敗にして終える。
     * 制限で待つ合計時間が上限（{@link #SEND_WAIT_MAX_HOURS}時間、会計側と同じ考え方）を
     * 超えたら、WAITINGのまま終わらなくならないよう失敗として確定する（#1711）。
     *
     * @return 待機に入った場合true（実行は終端にしない）
     */
    private boolean handlePause(AttendanceSyncRun run, YearMonth target, String direction,
                                PauseSignal signal, AttendanceSyncResultDto result) {
        LocalDateTime now = LocalDateTime.now();
        boolean waitExceeded = run.getSendWaitStartedAt() != null
                && run.getSendWaitStartedAt().plusHours(SEND_WAIT_MAX_HOURS).isBefore(now);
        if (signal.terminalFailure() || waitExceeded
                || (signal.permissionSuspected() && value(run.getRateLimitPauseCount()) >= 1)) {
            String errorMessage = waitExceeded && !signal.terminalFailure()
                    ? "error.accounting.freeeRateLimitWaitExceeded" : signal.errorMessage();
            failRemainingPersons(run, errorMessage);
            result.getErrors().add("run=" + run.getId() + ": " + errorMessage);
            finishRun(run, target, direction);
            return false;
        }
        LocalDateTime nextAttemptAt = now.plusSeconds(signal.waitSeconds());
        var update = new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<AttendanceSyncRun>()
                .eq(AttendanceSyncRun::getId, run.getId())
                .set(AttendanceSyncRun::getStatus, "WAITING")
                .set(AttendanceSyncRun::getNextAttemptAt, nextAttemptAt);
        if (run.getSendWaitStartedAt() == null) {
            // 待機の合計上限の起算点。最初の待機でだけ刻み、再開後も引き継ぐ
            update.set(AttendanceSyncRun::getSendWaitStartedAt, now);
            run.setSendWaitStartedAt(now);
        }
        if (signal.permissionSuspected()) {
            update.set(AttendanceSyncRun::getRateLimitPauseCount,
                    value(run.getRateLimitPauseCount()) + 1);
            run.setRateLimitPauseCount(value(run.getRateLimitPauseCount()) + 1);
        }
        attendanceSyncRunMapper.update(null, update);
        run.setStatus("WAITING");
        run.setNextAttemptAt(nextAttemptAt);
        // 待っている間も同じ法人・月の受付を断れるよう、リースを再開予定の先まで延ばす
        long key = run.getLegalEntityId() == null ? 0L : run.getLegalEntityId();
        attendanceSyncLeaseMapper.renew(run.getTenantId(), key, target.toString(), direction,
                run.getLeaseToken(), nextAttemptAt.plusMinutes(LEASE_MINUTES));
        refreshRunCounts(run);
        result.getErrors().add("run=" + run.getId() + ": " + signal.errorMessage());
        return true;
    }

    private void failRemainingPersons(AttendanceSyncRun run, String errorMessage) {
        for (AttendanceSyncPerson person : pendingPersonsOfRun(run)) {
            savePersonResult(person, STATUS_FAILED, null, null, null, errorMessage, null);
        }
    }

    /** 制限で止めた人を未完了へ戻す。試行回数には数えない。 */
    private void revertPersonPending(AttendanceSyncPerson person, String errorMessage) {
        if (person == null) {
            return;
        }
        attendanceSyncPersonMapper.update(null,
                new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<AttendanceSyncPerson>()
                        .eq(AttendanceSyncPerson::getId, person.getId())
                        .set(AttendanceSyncPerson::getStatus, STATUS_PENDING)
                        .set(AttendanceSyncPerson::getAttemptCount,
                                Math.max(0, value(person.getAttemptCount()) - 1))
                        .set(AttendanceSyncPerson::getErrorMessage, truncate(errorMessage, 500)));
    }

    /** 人ごとの行から実行全体の結果を組み立てる（再開後の直近結果表示用）。 */
    private AttendanceSyncResultDto resultFromRun(AttendanceSyncRun run) {
        AttendanceSyncResultDto result = AttendanceSyncResultDto.empty();
        if (run == null) {
            return result;
        }
        result.setProvider(run.getProvider());
        result.setDirection(run.getDirection());
        result.setWorkMonth(run.getWorkMonth());
        result.setCorrelationId(run.getCorrelationId());
        result.setStartedAt(run.getStartedAt());
        result.setFinishedAt(run.getFinishedAt() == null ? LocalDateTime.now() : run.getFinishedAt());
        List<AttendanceSyncPerson> people = attendanceSyncPersonMapper.selectList(
                new LambdaQueryWrapper<AttendanceSyncPerson>()
                        .eq(AttendanceSyncPerson::getRunId, run.getId()));
        boolean unfinished = false;
        for (AttendanceSyncPerson person : people) {
            if (STATUS_PENDING.equals(person.getStatus()) || STATUS_RUNNING.equals(person.getStatus())) {
                unfinished = true;
            }
            if ("PUSHED".equals(person.getOutcome())) {
                result.setPushedCount(value(result.getPushedCount()) + 1);
            } else if ("DUPLICATE".equals(person.getOutcome())) {
                result.setDuplicateSkippedCount(value(result.getDuplicateSkippedCount()) + 1);
            }
            if (STATUS_NOT_LINKED.equals(person.getStatus())) {
                result.setNotLinkedSkippedCount(value(result.getNotLinkedSkippedCount()) + 1);
            }
            if (STATUS_SKIPPED.equals(person.getStatus())) {
                result.setSkippedCount(value(result.getSkippedCount()) + 1);
            }
            if (STATUS_FAILED.equals(person.getStatus()) || STATUS_UNKNOWN.equals(person.getStatus())) {
                result.getErrors().add("engineer=" + person.getEngineerId() + ": " + person.getErrorMessage());
            }
            result.setPulledCount(value(result.getPulledCount()) + value(person.getPulledCount()));
            result.setMatchedCount(value(result.getMatchedCount()) + value(person.getMatchedCount()));
            result.setDiffCount(value(result.getDiffCount()) + value(person.getDiffCount()));
            result.setUnmatchedCount(value(result.getUnmatchedCount()) + value(person.getUnmatchedCount()));
            result.setRejectedCount(value(result.getRejectedCount()) + value(person.getRejectedCount()));
            for (AttendanceSyncResultDto.ReconciliationItem item : readDifferences(person.getDifferencesSnapshot())) {
                if (result.getDifferences().size() < 20) {
                    result.getDifferences().add(item);
                }
            }
        }
        // 未完了の人が残る実行は、エラーが無くても成功として表示しない
        result.setSuccess(result.getErrors().isEmpty() && !unfinished);
        return result;
    }

    // ===== #1714: 人ごと結果・実行・リース =====

    private record SyncTarget(Long engineerId, Long legalEntityId) {
    }

    private String tenantId() {
        return com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
    }

    private Map<Long, List<SyncTarget>> groupByLegalEntity(List<SyncTarget> targets) {
        Map<Long, List<SyncTarget>> byLegalEntity = new java.util.TreeMap<>();
        for (SyncTarget target : targets) {
            long key = target.legalEntityId() == null ? 0L : target.legalEntityId();
            byLegalEntity.computeIfAbsent(key, k -> new ArrayList<>()).add(target);
        }
        return byLegalEntity;
    }

    private Long legalEntityIdOrNull(long key) {
        return key == 0L ? null : key;
    }

    /** 同じ法人・月・方向の実行が動いていれば、誰にも送る前に断る（#1714）。 */
    private void assertNoActiveLease(YearMonth target, String direction, Set<Long> legalEntityKeys) {
        LocalDateTime now = LocalDateTime.now();
        for (Long key : legalEntityKeys) {
            if (attendanceSyncLeaseMapper.countActive(tenantId(), key, target.toString(), direction, now) > 0) {
                throw BusinessException.of(409, "error.attendance.sync.alreadyRunning");
            }
        }
    }

    /** 実行行を作り、法人・月・方向のリースを取る。取れなければ実行行を消して断る。 */
    private AttendanceSyncRun createRun(YearMonth target, String direction, String provider,
                                        Long legalEntityId, int totalCount, String status) {
        AttendanceSyncRun run = AttendanceSyncRun.builder()
                .tenantId(tenantId())
                .legalEntityId(legalEntityId)
                .workMonth(target.toString())
                .direction(direction)
                .provider(provider)
                .status(status)
                .correlationId(UUID.randomUUID().toString())
                .leaseToken(UUID.randomUUID().toString())
                .requestedBy(SecurityUtils.currentUserId())
                .totalCount(totalCount)
                .successCount(0)
                .failedCount(0)
                .startedAt(STATUS_RUNNING.equals(status) ? LocalDateTime.now() : null)
                .rateLimitPauseCount(0)
                .version(0)
                .build();
        attendanceSyncRunMapper.insert(run);
        long key = legalEntityId == null ? 0L : legalEntityId;
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime expiresAt = now.plusMinutes(LEASE_MINUTES);
        boolean acquired;
        try {
            acquired = attendanceSyncLeaseMapper.insertLease(tenantId(), key, target.toString(),
                    direction, run.getId(), run.getLeaseToken(), expiresAt) == 1;
        } catch (DuplicateKeyException duplicate) {
            acquired = attendanceSyncLeaseMapper.takeOverExpired(tenantId(), key, target.toString(),
                    direction, run.getId(), run.getLeaseToken(), expiresAt, now) == 1;
        }
        if (!acquired) {
            attendanceSyncRunMapper.deleteById(run.getId());
            throw BusinessException.of(409, "error.attendance.sync.alreadyRunning");
        }
        return run;
    }

    private boolean renewLease(AttendanceSyncRun run, YearMonth target, String direction) {
        long key = run.getLegalEntityId() == null ? 0L : run.getLegalEntityId();
        return attendanceSyncLeaseMapper.renew(tenantId(), key, target.toString(), direction,
                run.getLeaseToken(), LocalDateTime.now().plusMinutes(LEASE_MINUTES)) == 1;
    }

    /**
     * リースを別の実行に引き継がれた実行を取り消す（#1715）。
     * 対象者の行は引き継いだ側の実行へ移っていることがあり、未完了の人が残っていない
     * ように見えても、この実行が全員を進めたわけではない。finishRunで成功と表示せず、
     * 再開時にリースを取れなかった場合と同じCANCELLEDにする。未完了の人は
     * 引き継いだ側の実行・送り直しで進む。リースは自分のものではないので解放しない。
     */
    private void cancelRunLeaseLost(AttendanceSyncRun run) {
        refreshRunCounts(run);
        attendanceSyncRunMapper.update(null,
                new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<AttendanceSyncRun>()
                        .eq(AttendanceSyncRun::getId, run.getId())
                        .set(AttendanceSyncRun::getStatus, "CANCELLED")
                        .set(AttendanceSyncRun::getNextAttemptAt, null)
                        .set(AttendanceSyncRun::getFinishedAt, LocalDateTime.now()));
        run.setStatus("CANCELLED");
        run.setNextAttemptAt(null);
    }

    /**
     * 実行を終端状態にし、リースを解放する。人数は人ごと行から数え直す。
     * 未完了（PENDING / RUNNING）の人が残っている場合は成功にせず、
     * WAITINGにしてWorkerに続きを進めさせる。
     * リースを失った経路では呼ばない（{@link #cancelRunLeaseLost}）。
     */
    private void finishRun(AttendanceSyncRun run, YearMonth target, String direction) {
        refreshRunCounts(run);
        long key = run.getLegalEntityId() == null ? 0L : run.getLegalEntityId();
        if (!pendingPersonsOfRun(run).isEmpty()) {
            LocalDateTime nextAttemptAt = LocalDateTime.now();
            attendanceSyncRunMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<AttendanceSyncRun>()
                    .eq(AttendanceSyncRun::getId, run.getId())
                    .set(AttendanceSyncRun::getStatus, "WAITING")
                    .set(AttendanceSyncRun::getNextAttemptAt, nextAttemptAt)
                    .set(AttendanceSyncRun::getFinishedAt, null));
            run.setStatus("WAITING");
            run.setNextAttemptAt(nextAttemptAt);
            // 自分がまだ持っているリースは再開予定の先まで延ばす。失っている場合は
            // トークンが合わず何も起きない（引き継いだ側のリースを延ばさない）。
            attendanceSyncLeaseMapper.renew(tenantId(), key, target.toString(), direction,
                    run.getLeaseToken(), nextAttemptAt.plusMinutes(LEASE_MINUTES));
            return;
        }
        AttendanceSyncRun current = attendanceSyncRunMapper.selectById(run.getId());
        int success = current == null ? 0 : value(current.getSuccessCount());
        int failed = current == null ? 0 : value(current.getFailedCount());
        int total = current == null ? 0 : value(current.getTotalCount());
        String status = failed == 0 ? STATUS_SUCCEEDED
                : (success > 0 || total > failed ? "PARTIAL" : STATUS_FAILED);
        attendanceSyncRunMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<AttendanceSyncRun>()
                .eq(AttendanceSyncRun::getId, run.getId())
                .set(AttendanceSyncRun::getStatus, status)
                .set(AttendanceSyncRun::getNextAttemptAt, null)
                .set(AttendanceSyncRun::getFinishedAt, LocalDateTime.now()));
        attendanceSyncLeaseMapper.release(tenantId(), key, target.toString(), direction, run.getLeaseToken());
    }

    private void refreshRunCounts(AttendanceSyncRun run) {
        List<AttendanceSyncPerson> people = attendanceSyncPersonMapper.selectList(
                new LambdaQueryWrapper<AttendanceSyncPerson>()
                        .eq(AttendanceSyncPerson::getRunId, run.getId()));
        int success = 0;
        int failed = 0;
        for (AttendanceSyncPerson person : people) {
            if (STATUS_SUCCEEDED.equals(person.getStatus())) {
                success++;
            } else if (STATUS_FAILED.equals(person.getStatus()) || STATUS_UNKNOWN.equals(person.getStatus())) {
                failed++;
            }
        }
        attendanceSyncRunMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<AttendanceSyncRun>()
                .eq(AttendanceSyncRun::getId, run.getId())
                .set(AttendanceSyncRun::getSuccessCount, success)
                .set(AttendanceSyncRun::getFailedCount, failed));
    }

    /**
     * 対象者の行を用意し、未完了（PENDING）にする。前回の送信内容の控え・ハッシュ・
     * 送信日時は残す（途中で止まっても、前回どこまで送れたかが消えないため）。
     */
    private void upsertPersonPending(AttendanceSyncRun run, SyncTarget syncTarget,
                                     YearMonth target, String direction) {
        AttendanceSyncPerson existing = findPerson(syncTarget.engineerId(), target, direction);
        if (existing == null) {
            try {
                attendanceSyncPersonMapper.insert(AttendanceSyncPerson.builder()
                        .tenantId(tenantId())
                        .runId(run.getId())
                        .legalEntityId(syncTarget.legalEntityId())
                        .engineerId(syncTarget.engineerId())
                        .workMonth(target.toString())
                        .direction(direction)
                        .status(STATUS_PENDING)
                        .attemptCount(0)
                        .pulledCount(0).matchedCount(0).diffCount(0).unmatchedCount(0).rejectedCount(0)
                        .version(0)
                        .build());
                return;
            } catch (DuplicateKeyException duplicate) {
                existing = findPerson(syncTarget.engineerId(), target, direction);
                if (existing == null) {
                    throw duplicate;
                }
            }
        }
        attendanceSyncPersonMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<AttendanceSyncPerson>()
                .eq(AttendanceSyncPerson::getId, existing.getId())
                .set(AttendanceSyncPerson::getRunId, run.getId())
                .set(AttendanceSyncPerson::getLegalEntityId, syncTarget.legalEntityId())
                .set(AttendanceSyncPerson::getStatus, STATUS_PENDING)
                .set(AttendanceSyncPerson::getOutcome, null)
                .set(AttendanceSyncPerson::getErrorMessage, null));
    }

    private AttendanceSyncPerson findPerson(Long engineerId, YearMonth target, String direction) {
        return attendanceSyncPersonMapper.selectOne(new LambdaQueryWrapper<AttendanceSyncPerson>()
                .eq(AttendanceSyncPerson::getTenantId, tenantId())
                .eq(AttendanceSyncPerson::getEngineerId, engineerId)
                .eq(AttendanceSyncPerson::getWorkMonth, target.toString())
                .eq(AttendanceSyncPerson::getDirection, direction)
                .last("LIMIT 1"));
    }

    private void markPersonRunning(AttendanceSyncPerson person) {
        if (person == null) {
            return;
        }
        attendanceSyncPersonMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<AttendanceSyncPerson>()
                .eq(AttendanceSyncPerson::getId, person.getId())
                .set(AttendanceSyncPerson::getStatus, STATUS_RUNNING)
                .set(AttendanceSyncPerson::getAttemptCount, value(person.getAttemptCount()) + 1)
                .set(AttendanceSyncPerson::getAttemptedAt, LocalDateTime.now()));
        person.setAttemptCount(value(person.getAttemptCount()) + 1);
    }

    /** pushの結果を1人分保存する。失敗時は前回の控え・ハッシュ・送信日時を残す。 */
    private void savePersonResult(AttendanceSyncPerson person, String status, String outcome,
                                  String hash, String snapshot, String errorMessage, LocalDateTime sentAt) {
        if (person == null) {
            return;
        }
        var update = new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<AttendanceSyncPerson>()
                .eq(AttendanceSyncPerson::getId, person.getId())
                .set(AttendanceSyncPerson::getStatus, status)
                .set(AttendanceSyncPerson::getOutcome, outcome)
                .set(AttendanceSyncPerson::getErrorMessage,
                        errorMessage == null ? null : truncate(errorMessage, 500))
                .set(AttendanceSyncPerson::getFinishedAt, LocalDateTime.now());
        if (hash != null) {
            update.set(AttendanceSyncPerson::getPayloadHash, hash);
        }
        if (snapshot != null) {
            update.set(AttendanceSyncPerson::getPayloadSnapshot, snapshot);
        }
        if (sentAt != null) {
            update.set(AttendanceSyncPerson::getSentAt, sentAt);
        }
        attendanceSyncPersonMapper.update(null, update);
    }

    /** pullの結果（照合の内訳・差異の控え）を1人分保存する。 */
    private void savePullPersonResult(AttendanceSyncPerson person, String status,
                                      AttendanceSyncResultDto personResult, String hash, String snapshot,
                                      String errorMessage) {
        if (person == null) {
            return;
        }
        String differences = null;
        try {
            differences = objectMapper.writeValueAsString(
                    personResult.getDifferences() == null ? List.of() : personResult.getDifferences());
        } catch (Exception e) {
            log.warn("attendance sync differences snapshot failed: {}", e.getMessage());
        }
        var update = new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<AttendanceSyncPerson>()
                .eq(AttendanceSyncPerson::getId, person.getId())
                .set(AttendanceSyncPerson::getStatus, status)
                .set(AttendanceSyncPerson::getOutcome, STATUS_SUCCEEDED.equals(status) ? "PULLED" : null)
                .set(AttendanceSyncPerson::getErrorMessage,
                        errorMessage == null ? null : truncate(errorMessage, 500))
                .set(AttendanceSyncPerson::getPulledCount, value(personResult.getPulledCount()))
                .set(AttendanceSyncPerson::getMatchedCount, value(personResult.getMatchedCount()))
                .set(AttendanceSyncPerson::getDiffCount, value(personResult.getDiffCount()))
                .set(AttendanceSyncPerson::getUnmatchedCount, value(personResult.getUnmatchedCount()))
                .set(AttendanceSyncPerson::getRejectedCount, value(personResult.getRejectedCount()))
                .set(AttendanceSyncPerson::getDifferencesSnapshot, differences)
                .set(AttendanceSyncPerson::getFinishedAt, LocalDateTime.now());
        if (hash != null) {
            update.set(AttendanceSyncPerson::getPayloadHash, hash);
        }
        if (snapshot != null) {
            update.set(AttendanceSyncPerson::getPayloadSnapshot, snapshot);
        }
        if (STATUS_SUCCEEDED.equals(status)) {
            update.set(AttendanceSyncPerson::getSentAt, LocalDateTime.now());
        }
        attendanceSyncPersonMapper.update(null, update);
    }

    private String truncate(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max);
    }

    private String payloadHashOf(String snapshot) {
        try {
            return "att-sync-" + hex(MessageDigest.getInstance("SHA-256")
                    .digest(snapshot.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw BusinessException.of(500, "error.attendance.sync.hashFailed");
        }
    }

    /** 要員の所属法人（対象月のmonth行→現在所属組織）。 */
    private Long legalEntityIdOfEngineer(Long engineerId, YearMonth target) {
        AttendanceMonth month = attendanceMonthMapper.selectOne(new LambdaQueryWrapper<AttendanceMonth>()
                .eq(AttendanceMonth::getEngineerId, engineerId)
                .eq(AttendanceMonth::getWorkMonth, target.atDay(1))
                .last("LIMIT 1"));
        if (month != null && month.getLegalEntityId() != null) {
            return month.getLegalEntityId();
        }
        Engineer engineer = engineerMapper.selectById(engineerId);
        if (engineer != null && engineer.getOrganizationId() != null) {
            return organizationLegalEntityId(engineer.getOrganizationId());
        }
        return null;
    }

    @Override
    public List<AttendanceSyncPersonDto> persons(String month, String direction) {
        YearMonth target = parseMonth(month);
        if (!"push".equals(direction) && !"pull".equals(direction)) {
            throw BusinessException.of(400, "error.attendance.sync.invalidDirection");
        }
        Set<Long> scopedEngineerIds = pullScopeEngineerIds(target);
        Set<Long> scopeLegalEntityIds = pullScopeLegalEntityIds(target);
        List<AttendanceSyncPerson> rows = attendanceSyncPersonMapper.selectList(
                new LambdaQueryWrapper<AttendanceSyncPerson>()
                        .eq(AttendanceSyncPerson::getTenantId, tenantId())
                        .eq(AttendanceSyncPerson::getWorkMonth, target.toString())
                        .eq(AttendanceSyncPerson::getDirection, direction)
                        .orderByAsc(AttendanceSyncPerson::getEngineerId));
        rows.removeIf(row -> (scopedEngineerIds != null && !scopedEngineerIds.contains(row.getEngineerId()))
                || (row.getLegalEntityId() != null && !scopeLegalEntityIds.contains(row.getLegalEntityId())));
        Map<Long, String> names = new HashMap<>();
        if (!rows.isEmpty()) {
            engineerMapper.selectBatchIds(rows.stream().map(AttendanceSyncPerson::getEngineerId).toList())
                    .forEach(e -> names.put(e.getId(), e.getFullName()));
        }
        Set<Long> resendRequired = "push".equals(direction)
                ? resendRequiredEngineerIds(rows, target) : Set.of();
        List<AttendanceSyncPersonDto> result = new ArrayList<>();
        for (AttendanceSyncPerson row : rows) {
            result.add(AttendanceSyncPersonDto.builder()
                    .engineerId(row.getEngineerId())
                    .engineerName(names.get(row.getEngineerId()))
                    .legalEntityId(row.getLegalEntityId())
                    .workMonth(row.getWorkMonth())
                    .direction(row.getDirection())
                    .status(row.getStatus())
                    .outcome(row.getOutcome())
                    .attemptCount(row.getAttemptCount())
                    .errorMessage(row.getErrorMessage())
                    .attemptedAt(row.getAttemptedAt())
                    .sentAt(row.getSentAt())
                    .finishedAt(row.getFinishedAt())
                    .resendRequired(resendRequired.contains(row.getEngineerId()))
                    .pulledCount(row.getPulledCount())
                    .matchedCount(row.getMatchedCount())
                    .diffCount(row.getDiffCount())
                    .unmatchedCount(row.getUnmatchedCount())
                    .rejectedCount(row.getRejectedCount())
                    .differences(readDifferences(row.getDifferencesSnapshot()))
                    .build());
        }
        return result;
    }

    /**
     * 送信後に勤怠が変わった人（#1714）。現在の勤怠から作り直した内容のハッシュが
     * 送信時のハッシュと違う成功行が「送り直しが必要」になる。
     */
    private Set<Long> resendRequiredEngineerIds(List<AttendanceSyncPerson> rows, YearMonth target) {
        List<AttendanceSyncPerson> succeeded = rows.stream()
                .filter(r -> STATUS_SUCCEEDED.equals(r.getStatus()) && r.getPayloadHash() != null)
                .toList();
        if (succeeded.isEmpty()) {
            return Set.of();
        }
        Set<Long> engineerIds = new HashSet<>();
        succeeded.forEach(r -> engineerIds.add(r.getEngineerId()));
        Map<Long, AttendanceMonth> months = new HashMap<>();
        attendanceMonthMapper.selectList(new LambdaQueryWrapper<AttendanceMonth>()
                        .eq(AttendanceMonth::getWorkMonth, target.atDay(1))
                        .in(AttendanceMonth::getEngineerId, engineerIds))
                .forEach(m -> months.put(m.getEngineerId(), m));
        Map<Long, List<EmployeeAttendance>> daysByEngineer = new HashMap<>();
        employeeAttendanceMapper.selectList(new LambdaQueryWrapper<EmployeeAttendance>()
                        .in(EmployeeAttendance::getEngineerId, engineerIds)
                        .ge(EmployeeAttendance::getWorkDate, target.atDay(1))
                        .le(EmployeeAttendance::getWorkDate, target.atEndOfMonth())
                        .orderByAsc(EmployeeAttendance::getWorkDate))
                .forEach(d -> daysByEngineer.computeIfAbsent(d.getEngineerId(), k -> new ArrayList<>()).add(d));
        Map<Long, String> names = new HashMap<>();
        engineerMapper.selectBatchIds(engineerIds).forEach(e -> names.put(e.getId(), e.getFullName()));
        Set<Long> stale = new HashSet<>();
        for (AttendanceSyncPerson row : succeeded) {
            AttendanceMonth monthRow = months.get(row.getEngineerId());
            if (monthRow == null
                    || (!APPROVED.equals(monthRow.getStatus()) && !CLOSED.equals(monthRow.getStatus()))) {
                continue;
            }
            AttendanceMonthlyPayload current = buildPayload(monthRow, target,
                    daysByEngineer.getOrDefault(row.getEngineerId(), List.of()),
                    names.get(row.getEngineerId()));
            if (!row.getPayloadHash().equals(payloadHash(current))) {
                stale.add(row.getEngineerId());
            }
        }
        return stale;
    }

    private List<AttendanceSyncResultDto.ReconciliationItem> readDifferences(String snapshot) {
        if (snapshot == null || snapshot.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(snapshot,
                    new com.fasterxml.jackson.core.type.TypeReference<>() {
                    });
        } catch (Exception e) {
            return List.of();
        }
    }

    @Override
    public List<AttendanceSyncRunDto> latestRuns(String month) {
        YearMonth target = parseMonth(month);
        Set<Long> scopeLegalEntityIds = pullScopeLegalEntityIds(target);
        List<AttendanceSyncRun> runs = attendanceSyncRunMapper.selectList(
                new LambdaQueryWrapper<AttendanceSyncRun>()
                        .eq(AttendanceSyncRun::getTenantId, tenantId())
                        .eq(AttendanceSyncRun::getWorkMonth, target.toString())
                        .orderByDesc(AttendanceSyncRun::getId)
                        .last("LIMIT 100"));
        Map<String, AttendanceSyncRun> latest = new java.util.LinkedHashMap<>();
        for (AttendanceSyncRun run : runs) {
            if (run.getLegalEntityId() != null && !scopeLegalEntityIds.contains(run.getLegalEntityId())) {
                continue;
            }
            latest.putIfAbsent(run.getDirection() + ":" + run.getLegalEntityId(), run);
        }
        List<AttendanceSyncRunDto> result = new ArrayList<>();
        for (AttendanceSyncRun run : latest.values()) {
            result.add(toRunDto(run));
        }
        return result;
    }

    private AttendanceSyncRunDto toRunDto(AttendanceSyncRun run) {
        List<AttendanceSyncPerson> people = attendanceSyncPersonMapper.selectList(
                new LambdaQueryWrapper<AttendanceSyncPerson>()
                        .eq(AttendanceSyncPerson::getRunId, run.getId()));
        int done = 0;
        int success = 0;
        int failed = 0;
        for (AttendanceSyncPerson person : people) {
            switch (person.getStatus() == null ? "" : person.getStatus()) {
                case STATUS_SUCCEEDED -> {
                    done++;
                    success++;
                }
                case STATUS_FAILED, STATUS_UNKNOWN -> {
                    done++;
                    failed++;
                }
                case STATUS_NOT_LINKED, STATUS_SKIPPED -> done++;
                default -> {
                }
            }
        }
        boolean terminal = STATUS_SUCCEEDED.equals(run.getStatus())
                || STATUS_FAILED.equals(run.getStatus()) || "PARTIAL".equals(run.getStatus());
        return AttendanceSyncRunDto.builder()
                .runId(run.getId())
                .legalEntityId(run.getLegalEntityId())
                .workMonth(run.getWorkMonth())
                .direction(run.getDirection())
                .provider(run.getProvider())
                .status(run.getStatus())
                .totalCount(run.getTotalCount())
                .doneCount(terminal && people.isEmpty() ? value(run.getTotalCount()) : done)
                .successCount(terminal && people.isEmpty() ? value(run.getSuccessCount()) : success)
                .failedCount(terminal && people.isEmpty() ? value(run.getFailedCount()) : failed)
                .nextAttemptAt(run.getNextAttemptAt())
                .startedAt(run.getStartedAt())
                .finishedAt(run.getFinishedAt())
                .build();
    }

    private AttendanceSyncResultDto combineResults(AttendanceSyncResultDto push,
                                                   AttendanceSyncResultDto pull, YearMonth target) {
        AttendanceSyncResultDto combined = newResult(push.getProvider(), "all", target);
        combined.setPushedCount(push.getPushedCount());
        combined.setDuplicateSkippedCount(push.getDuplicateSkippedCount());
        combined.setNotLinkedSkippedCount(push.getNotLinkedSkippedCount());
        combined.setSkippedCount(push.getSkippedCount());
        combined.setPulledCount(pull.getPulledCount());
        combined.setRegisteredCount(pull.getRegisteredCount());
        combined.setRejectedCount(pull.getRejectedCount());
        combined.setMatchedCount(pull.getMatchedCount());
        combined.setDiffCount(pull.getDiffCount());
        combined.setUnmatchedCount(pull.getUnmatchedCount());
        combined.setDifferences(pull.getDifferences());
        combined.setCursor(pull.getCursor());
        combined.getErrors().addAll(push.getErrors());
        combined.getErrors().addAll(pull.getErrors());
        combined.setSuccess(push.isSuccess() && pull.isSuccess());
        combined.setFinishedAt(LocalDateTime.now());
        return combined;
    }

    @Override
    public AttendanceSyncResultDto syncAll(String month) {
        AttendanceSyncResultDto push = syncPush(month);
        AttendanceSyncResultDto pull = syncPull(month);
        AttendanceSyncResultDto combined = combineResults(push, pull, parseMonth(month));
        saveLastResult(combined);
        return combined;
    }

    @Override
    public AttendanceSyncResultDto lastResult() {
        // SystemConfigServiceのキャッシュはafterCommit更新のため、同一tx内のreadはmapper直読みにする
        com.ses.entity.SystemConfig config = systemConfigMapper.selectById(CONFIG_LAST_RESULT);
        if (config == null || config.getConfigValue() == null) {
            return AttendanceSyncResultDto.empty();
        }
        try {
            return objectMapper.readValue(config.getConfigValue(), AttendanceSyncResultDto.class);
        } catch (Exception e) {
            log.warn("attendance sync last result is unreadable, returning empty");
            return AttendanceSyncResultDto.empty();
        }
    }

    @Override
    public boolean providerAvailable() {
        AttendanceProvider provider = resolveProvider();
        return !isMockBlockedInProduction(provider) && provider.available();
    }

    @Override
    public boolean mockBlockedInProduction() {
        return isMockBlockedInProduction(resolveProvider());
    }

    /** 本番（prod profile）かつ連携先が模擬連携（mock）か。判定はEnvironmentで行う。 */
    private boolean isMockBlockedInProduction(AttendanceProvider provider) {
        return "mock".equalsIgnoreCase(provider.source())
                && environment != null
                && environment.acceptsProfiles(org.springframework.core.env.Profiles.of("prod"));
    }

    @Override
    public String providerSource() {
        return resolveProvider().source();
    }

    @Override
    public void exportCsv(String month, OutputStream out) {
        YearMonth target = parseMonth(month);
        List<AttendanceMonth> months = monthsForScope(target);
        Map<Long, Engineer> engineers = new HashMap<>();
        Set<Long> ids = new HashSet<>();
        for (AttendanceMonth monthRow : months) {
            if (!APPROVED.equals(monthRow.getStatus()) && !CLOSED.equals(monthRow.getStatus())) {
                continue;
            }
            ids.add(monthRow.getEngineerId());
        }
        if (!ids.isEmpty()) {
            engineerMapper.selectBatchIds(ids).forEach(e -> engineers.put(e.getId(), e));
        }
        List<EmployeeAttendance> days = ids.isEmpty() ? List.of()
                : employeeAttendanceMapper.selectList(new LambdaQueryWrapper<EmployeeAttendance>()
                        .in(EmployeeAttendance::getEngineerId, ids)
                        .ge(EmployeeAttendance::getWorkDate, target.atDay(1))
                        .le(EmployeeAttendance::getWorkDate, target.atEndOfMonth())
                        .orderByAsc(EmployeeAttendance::getEngineerId)
                        .orderByAsc(EmployeeAttendance::getWorkDate));
        int maxRows = configuredMaxRows > 0 ? configuredMaxRows : 50000;
        if (days.size() > maxRows) {
            throw BusinessException.of("error.export.maxRows", maxRows);
        }
        try {
            BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8));
            writer.write(CsvUtils.UTF8_BOM);
            CsvUtils.appendLine(writer,
                    message("certGap.csv.engineerId", "要員ID"),
                    message("certGap.filter.engineerName", "要員名"),
                    message("attendance.csv.date", "日付"), message("attendance.csv.clockIn", "出勤"),
                    message("attendance.csv.clockOut", "退勤"),
                    message("attendance.csv.breakMinutes", "休憩(分)"),
                    message("attendance.csv.regularMinutes", "法定内(分)"),
                    message("attendance.csv.overtimeMinutes", "時間外(分)"),
                    message("attendance.csv.holidayMinutes", "休日(分)"),
                    message("attendance.csv.lateNightMinutes", "深夜(分)"),
                    message("attendance.workType", "勤務区分"));
            for (EmployeeAttendance day : days) {
                Engineer engineer = engineers.get(day.getEngineerId());
                CsvUtils.appendLine(writer,
                        String.valueOf(day.getEngineerId()),
                        engineer == null ? "" : engineer.getFullName(),
                        day.getWorkDate() == null ? "" : day.getWorkDate().toString(),
                        day.getClockIn() == null ? "" : day.getClockIn().toString(),
                        day.getClockOut() == null ? "" : day.getClockOut().toString(),
                        String.valueOf(value(day.getBreakMinutes())),
                        String.valueOf(value(day.getRegularMinutes())),
                        String.valueOf(value(day.getOvertimeMinutes())),
                        String.valueOf(value(day.getHolidayMinutes())),
                        String.valueOf(value(day.getLateNightMinutes())),
                        workTypeLabel(day.getWorkType()));
            }
            writer.flush();
        } catch (IOException e) {
            throw BusinessException.of(500, "error.attendance.sync.csvFailed");
        }
    }

    private AttendanceMonth findAttendanceMonth(ExternalAttendanceRecord record, YearMonth target) {
        if (record.getEngineerId() == null) {
            resolveEngineer(record);
        }
        if (record.getEngineerId() == null || record.getWorkDate() == null) {
            return null;
        }
        return attendanceMonthMapper.selectOne(new LambdaQueryWrapper<AttendanceMonth>()
                .eq(AttendanceMonth::getEngineerId, record.getEngineerId())
                .eq(AttendanceMonth::getWorkMonth, target.atDay(1))
                .last("LIMIT 1"));
    }

    private void resolveEngineer(ExternalAttendanceRecord record) {
        if (record.getExternalEngineerId() == null) {
            return;
        }
        FreeeEmployeeLink link = freeeEmployeeLinkMapper.selectOne(new LambdaQueryWrapper<FreeeEmployeeLink>()
                .eq(FreeeEmployeeLink::getFreeeEmployeeId, record.getExternalEngineerId())
                .last("LIMIT 1"));
        if (link != null) {
            record.setEngineerId(link.getEngineerId());
        }
    }

    /**
     * 締め済み・承認済み月への外部更新を拒否し、finding（t_overtime_followup）をUPSERTして
     * HR/管理者へ通知する。「黙って上書きも、黙って無視もしない」（design §5.4 / R1.3）。
     */
    private void rejectExternalUpdate(ExternalAttendanceRecord record, YearMonth target,
                                      Long monthLegalEntityId,
                                      AttendanceAdminHrRecipients adminHrRecipients) {
        Long engineerId = record.getEngineerId();
        OvertimeFollowup existing = overtimeFollowupMapper.selectOne(new LambdaQueryWrapper<OvertimeFollowup>()
                .eq(OvertimeFollowup::getEngineerId, engineerId)
                .eq(OvertimeFollowup::getPeriodMonth, target.atDay(1))
                .eq(OvertimeFollowup::getWarningCode, WARNING_CODE_EXT_OVERWRITE_REJECTED)
                .last("LIMIT 1"));
        if (existing == null) {
            try {
                overtimeFollowupMapper.insert(OvertimeFollowup.builder()
                        .engineerId(engineerId)
                        .periodMonth(target.atDay(1))
                        .warningCode(WARNING_CODE_EXT_OVERWRITE_REJECTED)
                        .status("未対応")
                        .notifiedAt(LocalDateTime.now())
                        .build());
            } catch (DuplicateKeyException duplicate) {
                // UNIQUE(engineer_id, period_month, warning_code)競合は冪等として無視
            }
        }
        notifyRejection(engineerId, target, monthLegalEntityId, adminHrRecipients);
    }

    private void notifyRejection(Long engineerId, YearMonth target, Long monthLegalEntityId,
                                 AttendanceAdminHrRecipients adminHrRecipients) {
        String dedupeKey = "ATT_SYNC_REJECTED:" + engineerId + ":" + target;
        String message = "[\"notification.msg.ATT_SYNC_REJECTED\", \"" + engineerId + "\", \""
                + target + "\"]";
        for (SysUser user : adminHrRecipients.forLegalEntity(monthLegalEntityId)) {
            notificationService.publishToUser(user.getId(), "ATT_SYNC_REJECTED",
                    "外部勤怠更新の拒否", message, com.ses.common.constant.NotificationLinks.attendance(target.toString(), engineerId),
                    dedupeKey, "work-record");
        }
    }

    private AttendanceMonthlyPayload buildPayload(AttendanceMonth monthRow, YearMonth target) {
        Engineer engineer = engineerMapper.selectById(monthRow.getEngineerId());
        List<EmployeeAttendance> days = employeeAttendanceMapper.selectList(
                new LambdaQueryWrapper<EmployeeAttendance>()
                        .eq(EmployeeAttendance::getEngineerId, monthRow.getEngineerId())
                        .ge(EmployeeAttendance::getWorkDate, target.atDay(1))
                        .le(EmployeeAttendance::getWorkDate, target.atEndOfMonth())
                        .orderByAsc(EmployeeAttendance::getWorkDate));
        return buildPayload(monthRow, target, days, engineer == null ? null : engineer.getFullName());
    }

    private AttendanceMonthlyPayload buildPayload(AttendanceMonth monthRow, YearMonth target,
                                                  List<EmployeeAttendance> days, String engineerName) {
        List<AttendanceMonthlyPayload.Day> payloadDays = new ArrayList<>();
        for (EmployeeAttendance day : days) {
            payloadDays.add(AttendanceMonthlyPayload.Day.builder()
                    .workDate(day.getWorkDate() == null ? null : day.getWorkDate().toString())
                    .clockIn(day.getClockIn() == null ? null : day.getClockIn().toString())
                    .clockOut(day.getClockOut() == null ? null : day.getClockOut().toString())
                    .breakMinutes(value(day.getBreakMinutes()))
                    .regularMinutes(value(day.getRegularMinutes()))
                    .overtimeMinutes(value(day.getOvertimeMinutes()))
                    .holidayMinutes(value(day.getHolidayMinutes()))
                    .lateNightMinutes(value(day.getLateNightMinutes()))
                    .workType(day.getWorkType())
                    .build());
        }
        return AttendanceMonthlyPayload.builder()
                .engineerId(monthRow.getEngineerId())
                .engineerName(engineerName)
                .workMonth(target.toString())
                .status(monthRow.getStatus())
                .scheduledMinutes(value(monthRow.getScheduledMinutes()))
                .workedMinutes(value(monthRow.getWorkedMinutes()))
                .regularMinutes(value(monthRow.getRegularMinutes()))
                .overtimeMinutes(value(monthRow.getOvertimeMinutes()))
                .holidayMinutes(value(monthRow.getHolidayMinutes()))
                .lateNightMinutes(value(monthRow.getLateNightMinutes()))
                .leaveMinutes(value(monthRow.getLeaveMinutes()))
                .days(payloadDays)
                .build();
    }

    /**
     * 対象月の月次勤怠をscope（design §5.3: 管理者=全件、HR=法人scope、マネージャー=組織scope）で返す。
     */
    private List<AttendanceMonth> monthsForScope(YearMonth target) {
        String role = SecurityUtils.currentRole();
        LambdaQueryWrapper<AttendanceMonth> query = new LambdaQueryWrapper<AttendanceMonth>()
                .eq(AttendanceMonth::getWorkMonth, target.atDay(1))
                .orderByAsc(AttendanceMonth::getEngineerId);
        if ("管理者".equals(role)) {
            // 全件
        } else if ("HR".equals(role)) {
            Set<Long> legalEntityIds = attendanceScopeResolver.allowedHrLegalEntityIds(
                    SecurityUtils.currentUserId(), target.atEndOfMonth());
            if (legalEntityIds.isEmpty()) {
                return List.of();
            }
            query.in(AttendanceMonth::getLegalEntityId, legalEntityIds);
        } else if ("マネージャー".equals(role)) {
            if (organizationScopeService.hasFullAccess()) {
                // 組織条件なし
            } else {
                Set<Long> engineerIds = organizationScopeService.allowedEngineerIds(target.atEndOfMonth());
                if (engineerIds.isEmpty()) {
                    return List.of();
                }
                query.in(AttendanceMonth::getEngineerId, engineerIds);
            }
        } else {
            throw BusinessException.of(403, "error.attendance.roleDenied");
        }
        return attendanceMonthMapper.selectList(query);
    }

    /**
     * 送信・照合取得の前に、選択中providerが利用可能かを確認する。利用不可のまま実行すると、
     * 要員ごとに同じエラーが積み上がるだけで原因が分からないため、1件の明確なエラーで止める。
     */
    private AttendanceProvider resolveUsableProvider() {
        AttendanceProvider provider = resolveProvider();
        if (isMockBlockedInProduction(provider)) {
            // #1180: 本番で模擬連携のまま「送信」できると、どこにも届かないのに成功に見える。
            // システム設定 attendance.sync.provider を freee に切り替えるまで実行させない。
            throw BusinessException.of(400, "error.attendance.sync.mockInProduction");
        }
        if (!provider.available()) {
            throw BusinessException.of(400, "error.attendance.sync.providerUnavailable");
        }
        return provider;
    }

    private AttendanceProvider resolveProvider() {
        String configured = systemConfigService.getString(CONFIG_PROVIDER, "mock");
        for (AttendanceProvider provider : providers) {
            if (configured.equalsIgnoreCase(provider.source())) {
                return provider;
            }
        }
        throw BusinessException.of(400, "error.attendance.sync.providerUnknown");
    }

    private String readCursor(Long legalEntityId) {
        // SystemConfigServiceのキャッシュはafterCommit更新のため、同一tx内のreadはmapper直読みにする
        String key = cursorKey(legalEntityId);
        com.ses.entity.SystemConfig config = systemConfigMapper.selectById(key);
        return config == null ? null : config.getConfigValue();
    }

    private void saveCursor(Long legalEntityId, String cursor) {
        if (cursor == null) {
            return;
        }
        // 法人別cursorキーは動的（SCHEMAS未登録）のためSystemConfigService.putは使えない。
        // cursorはmapper直読（readCursor）のため、キャッシュ整合は問題にならない。
        String key = cursorKey(legalEntityId);
        com.ses.entity.SystemConfig config = systemConfigMapper.selectById(key);
        if (config == null) {
            systemConfigMapper.insert(new com.ses.entity.SystemConfig(key, cursor, "外部勤怠同期のupdated_at cursor（法人別）"));
        } else {
            config.setConfigValue(cursor);
            systemConfigMapper.updateById(config);
        }
    }

    /** R5-P2-03: cursor keyは法人別（管理者用は従来のグローバルkey）。 */
    private String cursorKey(Long legalEntityId) {
        return legalEntityId == null ? CONFIG_CURSOR : CONFIG_CURSOR_LE_PREFIX + legalEntityId;
    }

    private void saveLastResult(AttendanceSyncResultDto result) {
        try {
            systemConfigService.put(CONFIG_LAST_RESULT, objectMapper.writeValueAsString(result),
                    "直近の外部勤怠同期実行結果");
        } catch (Exception e) {
            log.warn("attendance sync result save failed: {}", e.getMessage());
        }
    }

    private AttendanceSyncResultDto newResult(String provider, String direction, YearMonth target) {
        AttendanceSyncResultDto result = AttendanceSyncResultDto.empty();
        result.setProvider(provider);
        result.setDirection(direction);
        result.setWorkMonth(target.toString());
        result.setCorrelationId(UUID.randomUUID().toString());
        result.setStartedAt(LocalDateTime.now());
        return result;
    }

    private void finish(AttendanceSyncResultDto result) {
        result.setFinishedAt(LocalDateTime.now());
        result.setSuccess(result.getErrors().isEmpty());
        saveLastResult(result);
    }

    private String payloadHash(AttendanceMonthlyPayload payload) {
        try {
            byte[] bytes = objectMapper.writeValueAsBytes(payload);
            return "att-sync-" + hex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception e) {
            throw BusinessException.of(500, "error.attendance.sync.hashFailed");
        }
    }

    private String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }


    private String safeMessage(Exception e) {
        String message = e.getMessage();
        if (message == null || message.isBlank()) {
            return e.getClass().getSimpleName();
        }
        return message;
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
