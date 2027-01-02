package com.ses.service.leave;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.entity.ApprovalRequest;
import com.ses.entity.AttendanceMonth;
import com.ses.entity.Engineer;
import com.ses.entity.LeaveLedger;
import com.ses.entity.LeaveRequest;
import com.ses.mapper.AttendanceMonthMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.LeaveLedgerMapper;
import com.ses.mapper.LeaveRequestMapper;
import com.ses.service.MonthlyClosingService;
import com.ses.service.NotificationService;
import com.ses.service.EngineerSalesService;
import com.ses.service.SystemConfigService;
import com.ses.service.approval.ApprovalSnapshot;
import com.ses.service.approval.ApprovalTargetAdapter;
import com.ses.service.attendance.AttendanceCalculator;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * 休暇申請/取消を既存approval engineへ接続するadapter（T071）。
 * 最終承認時だけ、状態CAS・残数CAS・月次leave_minutes反映・営業通知を同一transactionで実行する。
 *
 * <p>承認は、その時の休日の表で分を計算して月へ加え、加えた分を申請の行（{@code approved_month_minutes}）に残す。取消は残した分を
 * 戻す（今の休日の表で計算し直さない。承認の後に表が変わると、戻す分が合わず月に残るか、負になる・表が見つからないために
 * 取り消せなくなる）。分が残っていない V210 より前の承認だけ、取消の時に計算する。申請の後に表が変わって申請した時間と違う時は、
 * 承認しない（{@link #assertMinutesUnchanged}）。</p>
 */
@Component
@RequiredArgsConstructor
public class LeaveApprovalAdapter implements ApprovalTargetAdapter {

    public static final String REQUEST_TYPE = "leave.request";
    public static final String CANCEL_REQUEST_TYPE = "leave.cancel";

    private static final String APPLIED = "申請中";
    private static final String RETURNED = "差戻し";
    private static final String APPROVED = "承認済";
    private static final String CANCELLED = "取消済";
    private static final String CLOSED = "締め済";
    /** {@code t_leave_request.approved_month_minutes} の列長（V210）。 */
    private static final int APPROVED_MINUTES_MAX_LENGTH = 1000;

    private final LeaveRequestMapper leaveRequestMapper;
    private final LeaveLedgerMapper leaveLedgerMapper;
    private final AttendanceMonthMapper attendanceMonthMapper;
    private final EngineerMapper engineerMapper;
    private final EngineerSalesService engineerSalesService;
    private final NotificationService notificationService;
    private final SystemConfigService systemConfigService;
    private final AttendanceCalculator attendanceCalculator;
    /** 全社の月次締め（t_monthly_closing）の承認時再判定（#741）。 */
    private final MonthlyClosingService monthlyClosingService;

    /** 出勤記録との競合判定（#1134）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.EmployeeAttendanceMapper employeeAttendanceMapper;

    @Override
    public String requestType() {
        return REQUEST_TYPE;
    }

    @Override
    public Set<String> supportedRequestTypes() {
        return Set.of(REQUEST_TYPE, CANCEL_REQUEST_TYPE);
    }

    @Override
    public ApprovalSnapshot snapshot(Long targetId, Map<String, Object> command) {
        LeaveRequest leave = leave(targetId);
        String requestType = command == null ? null : String.valueOf(command.get("requestType"));
        if (CANCEL_REQUEST_TYPE.equals(requestType)) {
            if (!APPROVED.equals(leave.getStatus())) {
                throw BusinessException.of(400, "error.leave.notApproved");
            }
        } else if (!APPLIED.equals(leave.getStatus()) && !RETURNED.equals(leave.getStatus())) {
            throw BusinessException.of(400, "error.leave.invalidTransition", leave.getStatus(), APPROVED);
        }
        // 差戻し修正後の再提出では、保存済みpayload（旧期間）を回送せず現在値から作り直す
        // （PR #1785 review 高3）。取消は理由がcommandにしか無いため従来どおり回送する。
        Map<String, Object> payload;
        if (CANCEL_REQUEST_TYPE.equals(requestType)) {
            payload = command == null ? Map.of() : Map.copyOf(command);
        } else {
            java.util.Map<String, Object> current = new java.util.LinkedHashMap<>();
            current.put("leaveType", leave.getLeaveType());
            current.put("startDate", leave.getStartDate().toString());
            current.put("endDate", leave.getEndDate().toString());
            current.put("requestedMinutes", leave.getRequestedMinutes());
            current.put("reason", leave.getReason() == null ? "" : leave.getReason());
            current.put("engineerId", leave.getEngineerId());
            if (leave.getProxyUserId() != null) {
                current.put("proxyApplicantId", leave.getProxyUserId());
            }
            payload = current;
        }
        return new ApprovalSnapshot(version(leave), null, leave.getOrganizationId(),
                payload,
                Map.of("leaveType", leave.getLeaveType(), "requestedMinutes", leave.getRequestedMinutes()));
    }

    @Override
    public long currentVersion(Long targetId) {
        return version(leave(targetId));
    }

    @Override
    public void validateBeforeRequest(ApprovalSnapshot snapshot) {
        if (snapshot == null || snapshot.targetVersion() == null) {
            throw BusinessException.of(409, "error.attendance.concurrent");
        }
    }

    @Override
    public void applyApproved(ApprovalRequest request) {
        if (request == null || request.getTargetId() == null || request.getTargetVersion() == null) {
            throw BusinessException.of(409, "error.attendance.concurrent");
        }
        LeaveRequest leave = leave(request.getTargetId());
        requireVersion(request, leave);
        if (CANCEL_REQUEST_TYPE.equals(request.getRequestType())) {
            applyCancel(leave);
        } else {
            applyRequestApproval(leave);
        }
    }

    private void applyRequestApproval(LeaveRequest leave) {
        if (!APPLIED.equals(leave.getStatus()) && !RETURNED.equals(leave.getStatus())) {
            throw BusinessException.of(400, "error.leave.invalidTransition", leave.getStatus(), APPROVED);
        }
        // 申請後に全社の月次締めが済んだ月は承認しない（#741。締め行ロックで締め確定と直列化）。
        assertCompanyMonthOpen(leave);
        // #1134: 申請後に出勤記録が入った日・勤怠が承認済になった月は承認しない
        // （承認済の月のleave_minutesを後から変えず、勤怠の差戻しを先に求める）。
        LeaveAttendanceConflict.assertNoConflict(leave, employeeAttendanceMapper, attendanceMonthMapper);
        assertBalanceAtApproval(leave);
        Map<LocalDate, Integer> byMonth = monthMinutes(leave);
        assertMinutesUnchanged(leave, byMonth);
        casStatus(leave, APPROVED);
        insertConsume(leave);
        applyMonths(leave, byMonth, true);
        rememberApproved(leave, byMonth);
        notifySalesRep(leave);
    }

    private void applyCancel(LeaveRequest leave) {
        if (!APPROVED.equals(leave.getStatus())) {
            throw BusinessException.of(400, "error.leave.notApproved");
        }
        // 締め済み月の休暇取消も承認しない（leave_minutesを締め後に変えない。#741）。
        assertCompanyMonthOpen(leave);
        casStatus(leave, CANCELLED);
        leaveLedgerMapper.delete(new LambdaQueryWrapper<LeaveLedger>()
                .eq(LeaveLedger::getLeaveRequestId, leave.getId()));
        Map<LocalDate, Integer> approved = approvedMonthMinutes(leave);
        applyMonths(leave, approved == null ? monthMinutes(leave) : approved, false);
    }

    /**
     * 休暇期間の全月が全社の月次締め済みでないことを、締め行ロック付きで確認する（#741）。
     * tenantは要員行を優先し、NULL（legacy行・論理削除で引けない場合）のときだけ
     * 認証tenantへfallbackする（申請側・経費側と同じ解決順。#741 review）。
     * 要員行のtenantが非空なら認証tenantと不一致でも要員行を正とし、跨tenantへは
     * 広げない。どちらも無ければfail-closed（403）。
     */
    private void assertCompanyMonthOpen(LeaveRequest leave) {
        Engineer engineer = engineerMapper.selectById(leave.getEngineerId());
        String tenantId = resolveClosingTenantId(engineer);
        YearMonth from = YearMonth.from(leave.getStartDate());
        YearMonth to = YearMonth.from(leave.getEndDate());
        for (YearMonth month = from; !month.isAfter(to); month = month.plusMonths(1)) {
            try {
                monthlyClosingService.assertOpenForUpdate(tenantId, month.toString());
            } catch (BusinessException e) {
                if ("error.closing.hardLocked".equals(e.getMessageKey())) {
                    throw BusinessException.of(400, "error.leave.closedMonth");
                }
                throw e;
            }
        }
    }

    /**
     * 全社締め判定のtenant解決（#741 review）: 要員行のtenant優先、NULL・空・
     * 要員行なしのときだけ認証tenant（明示context→認証principal）へfallback。
     * どちらも無ければnullを返し、締め判定側でfail-closed（403）にする。
     */
    private String resolveClosingTenantId(Engineer engineer) {
        String engineerTenantId = engineer == null ? null : engineer.getTenantId();
        if (engineerTenantId != null && !engineerTenantId.isBlank()) {
            return engineerTenantId.trim();
        }
        String explicit = com.ses.service.accounting.AccountingTenantContextHolder
                .getExplicitTenantId();
        return explicit != null ? explicit : SecurityUtils.currentTenantId();
    }

    /**
     * 承認時点でも残数を再検証する（申請〜承認の間に残数が減った場合をfail-closedにする）。
     * engineer×leaveTypeの台帳行をFOR UPDATEでロックし、unlocked check-then-insertを禁止する（S11-P1-01）。
     */
    private void assertBalanceAtApproval(LeaveRequest leave) {
        String mode = systemConfigService.getString("leave.balance.source", null);
        if (mode == null || mode.isBlank()) {
            throw BusinessException.of(400, "error.leave.balanceUnknown");
        }
        if (!"internal".equals(mode)) {
            return;
        }
        if (!isBalanceManaged(leave.getLeaveType())) {
            return;
        }
        int balance = lockAndBalanceMinutes(leave.getEngineerId(), leave.getLeaveType());
        if (leave.getRequestedMinutes() == null || leave.getRequestedMinutes() > balance) {
            throw BusinessException.of(400, "error.leave.balanceInsufficient", balance, leave.getRequestedMinutes());
        }
    }

    private void insertConsume(LeaveRequest leave) {
        leaveLedgerMapper.insert(LeaveLedger.builder()
                .engineerId(leave.getEngineerId())
                .legalEntityId(leave.getLegalEntityId())
                // #1133: 半休・時間休の消化は有給残数から引く（申請分だけ1回）。
                .leaveType(LeaveMinutesCalculator.balanceType(leave.getLeaveType()))
                .ledgerType("CONSUME")
                .amountMinutes(leave.getRequestedMinutes())
                .entryDate(leave.getStartDate())
                .leaveRequestId(leave.getId())
                .source("system")
                .version(0)
                .build());
    }

    /**
     * engineer×leaveTypeの残数を、要員行のFOR UPDATEで直列化してから算出する（S11-P1-01）。
     * 台帳行だけのロックだと空集合時に競合を防げないため、sentinelは要員行に固定する。
     * 台帳の再読込も FOR UPDATE（current read）にする — MySQL REPEATABLE READ では
     * 非ロック SELECT が tx 開始時の snapshot のまま残り、他 tx の CONSUME 確定後も
     * 古い残高を見て二重承認してしまうため。
     */
    private int lockAndBalanceMinutes(Long engineerId, String leaveType) {
        Engineer locked = engineerMapper.selectByIdForUpdate(engineerId);
        if (locked == null) {
            throw BusinessException.of(404, "error.leave.notFound");
        }
        // 要員ロック保持中に台帳を current read で再読込（他txのCONSUME確定後の残高を見る）
        List<LeaveLedger> rows = leaveLedgerMapper.selectList(new LambdaQueryWrapper<LeaveLedger>()
                .eq(LeaveLedger::getEngineerId, engineerId)
                // #1133: 旧データの半休・時間休名義の台帳も有給残数へ合算する。
                .in(LeaveLedger::getLeaveType, LeaveMinutesCalculator.balanceGroupTypes(leaveType))
                .orderByAsc(LeaveLedger::getId)
                .last("FOR UPDATE"));
        return rows.stream()
                .mapToInt(row -> "GRANT".equals(row.getLedgerType())
                        ? value(row.getAmountMinutes()) : -value(row.getAmountMinutes()))
                .sum();
    }

    /**
     * 承認/取消を対象月のleave_minutesへ反映する（calendar反映、design §5.1）。
     * 締め済み月は上書き不可（R1.4）。月行が無い場合は入力中で作成する。
     */
    private void applyMonths(LeaveRequest leave, Map<LocalDate, Integer> byMonth, boolean add) {
        // 社内の利用者（#1757）は勤怠を本システムで付けないため、勤怠の月を作らない（入力中の月が残り続けない）。
        Engineer engineer = engineerMapper.selectById(leave.getEngineerId());
        if (engineer != null && com.ses.common.constant.StatusConstants.ENGINEER_INTERNAL.equals(engineer.getStatus())) {
            return;
        }
        for (Map.Entry<LocalDate, Integer> entry : byMonth.entrySet()) {
            if (entry.getValue() == 0) {
                continue;
            }
            applyMonth(leave, entry.getKey(), entry.getValue(), add);
        }
    }

    /**
     * 申請した時間（残数の消化に使う）と、今の休日の表で計算した時間（月へ加える）が違えば、承認を止める。申請の後に休日の設定が変わると
     * 違いが生じ、止めないと残数と月の分が食い違ったまま残る。承認は transaction ごと戻り承認待ちのままなので、却下し、新しく申請して
     * もらう（差戻しの後の再提出は申請した時間を計算し直さない）。
     *
     * <p>申請の時間は同じ計算（{@link LeaveMinutesCalculator}）と同じ行の要員・組織・法人・日付から求めるため、表が変わらない限り全日・
     * 半休・差戻し後の再提出では必ず一致する。時間休は時刻の差だけで決まり、休日の表を使わないため比べない。</p>
     */
    private static void assertMinutesUnchanged(LeaveRequest leave, Map<LocalDate, Integer> byMonth) {
        if (LeaveMinutesCalculator.HOURLY.equals(LeaveMinutesCalculator.allocationType(leave.getLeaveType()))) {
            return;
        }
        int calculated = byMonth.values().stream().mapToInt(Integer::intValue).sum();
        if (leave.getRequestedMinutes() == null || leave.getRequestedMinutes() != calculated) {
            throw BusinessException.of(409, "error.leave.minutesChanged", leave.getRequestedMinutes(), calculated);
        }
    }

    /** 今の休日の表で計算した、月ごとの休暇の分。 */
    private Map<LocalDate, Integer> monthMinutes(LeaveRequest leave) {
        Map<LocalDate, Integer> byMonth = new TreeMap<>();
        LeaveMinutesCalculator.dayMinutes(leave, attendanceCalculator)
                .forEach((date, minutes) -> byMonth.merge(date.withDayOfMonth(1), minutes, Integer::sum));
        return byMonth;
    }

    /** 承認で月へ加えた分を申請の行に残す（状態のCASと同じtransaction。列に入らない長さなら残さず、取消の時に計算する）。 */
    private void rememberApproved(LeaveRequest leave, Map<LocalDate, Integer> byMonth) {
        String value = byMonth.entrySet().stream()
                .map(entry -> YearMonth.from(entry.getKey()) + "=" + entry.getValue())
                .collect(Collectors.joining(","));
        if (value.isEmpty() || value.length() > APPROVED_MINUTES_MAX_LENGTH) {
            return;
        }
        if (leaveRequestMapper.update(null, new UpdateWrapper<LeaveRequest>()
                .set("approved_month_minutes", value).eq("id", leave.getId())) != 1) {
            throw BusinessException.of(409, "error.attendance.concurrent");
        }
    }

    /** 承認の時に残した、月ごとの休暇の分（残っていなければ null）。 */
    private static Map<LocalDate, Integer> approvedMonthMinutes(LeaveRequest leave) {
        String value = leave.getApprovedMonthMinutes();
        if (value == null || value.isBlank()) {
            return null;
        }
        Map<LocalDate, Integer> byMonth = new TreeMap<>();
        for (String entry : value.split(",")) {
            int separator = entry.indexOf('=');
            byMonth.put(YearMonth.parse(entry.substring(0, separator)).atDay(1),
                    Integer.valueOf(entry.substring(separator + 1)));
        }
        return byMonth;
    }

    private void applyMonth(LeaveRequest leave, LocalDate workMonth, int minutes, boolean add) {
        AttendanceMonth month = attendanceMonthMapper.selectOne(new LambdaQueryWrapper<AttendanceMonth>()
                .eq(AttendanceMonth::getEngineerId, leave.getEngineerId())
                .eq(AttendanceMonth::getWorkMonth, workMonth)
                .last("FOR UPDATE"));
        if (month == null) {
            AttendanceMonth created = AttendanceMonth.builder()
                    .engineerId(leave.getEngineerId())
                    .legalEntityId(leave.getLegalEntityId())
                    .organizationId(leave.getOrganizationId())
                    .workMonth(workMonth)
                    .leaveMinutes(add ? minutes : 0)
                    .status("入力中")
                    .version(0)
                    .build();
            attendanceMonthMapper.insert(created);
            return;
        }
        if (CLOSED.equals(month.getStatus())) {
            throw BusinessException.of(400, "error.leave.closedMonth");
        }
        // #1134: 承認済の勤怠月のleave_minutesは承認・取消で変えない（差戻しが先）。
        if (LeaveAttendanceConflict.MONTH_APPROVED.equals(month.getStatus())) {
            throw BusinessException.of(400, "error.leave.attendanceMonthApproved");
        }
        int current = month.getLeaveMinutes() == null ? 0 : month.getLeaveMinutes();
        int next = add ? current + minutes : current - minutes;
        if (next < 0) {
            throw BusinessException.of(409, "error.leave.invalidTransition", month.getStatus(), "取消済");
        }
        int version = month.getVersion() == null ? 0 : month.getVersion();
        int updated = attendanceMonthMapper.update(null, new UpdateWrapper<AttendanceMonth>()
                .set("leave_minutes", next)
                .set("version", version + 1)
                .set("updated_at", java.time.LocalDateTime.now())
                .eq("id", month.getId())
                .eq("version", version));
        if (updated != 1) {
            throw BusinessException.of(409, "error.attendance.concurrent");
        }
    }

    /**
     * R2.3: 客先報告が必要な種別（config）の承認時、担当営業（主担当）へ個人通知する。
     * 営業は休暇管理（/leave）を開けないため、その要員の詳細へ案内する（#991）。
     */
    private void notifySalesRep(LeaveRequest leave) {
        String types = systemConfigService.getString("leave.sales-notification.types", "有給,特別休暇");
        if (types == null || !Arrays.asList(types.split(",")).contains(leave.getLeaveType())) {
            return;
        }
        Long salesUserId = engineerSalesService.findPrimarySalesUserId(leave.getEngineerId());
        if (salesUserId == null) {
            return;
        }
        String message = "[\"notification.msg.LEAVE_APPROVED_SALES\", \"" + leave.getLeaveType() + "\", \""
                + leave.getStartDate() + "\"]";
        notificationService.publishToUser(salesUserId, "LEAVE_APPROVED_SALES", "休暇承認のお知らせ",
                message, com.ses.common.constant.NotificationLinks.engineerDetail(leave.getEngineerId()), "leave-approved:" + leave.getId(), "engineer");
    }

    private boolean isBalanceManaged(String leaveType) {
        String types = systemConfigService.getString("leave.balance.types", "有給,半休,時間休,代休,特別休暇");
        // #1133: 半休・時間休は有給残数の管理対象（設定に群のいずれかがあれば対象）。
        return types != null && Arrays.asList(types.split(",")).stream()
                .anyMatch(LeaveMinutesCalculator.balanceGroupTypes(leaveType)::contains);
    }

    private LeaveRequest leave(Long targetId) {
        LeaveRequest leave = targetId == null ? null : leaveRequestMapper.selectById(targetId);
        if (leave == null) {
            throw BusinessException.of(404, "error.leave.notFound");
        }
        return leave;
    }

    private void requireVersion(ApprovalRequest request, LeaveRequest leave) {
        if (!java.util.Objects.equals(request.getTargetVersion(), version(leave))) {
            throw BusinessException.of(409, "error.attendance.concurrent");
        }
    }

    private void casStatus(LeaveRequest leave, String target) {
        int version = value(leave.getVersion());
        int updated = leaveRequestMapper.update(null, new UpdateWrapper<LeaveRequest>()
                .set("status", target)
                .set("version", version + 1)
                .set("updated_at", java.time.LocalDateTime.now())
                .eq("id", leave.getId())
                .eq("status", leave.getStatus())
                .eq("version", version));
        if (updated != 1) {
            throw BusinessException.of(409, "error.attendance.concurrent");
        }
    }

    private long version(LeaveRequest leave) {
        return leave.getVersion() == null ? 0L : leave.getVersion().longValue();
    }

    private int value(Integer value) {
        return value == null ? 0 : value;
    }
}
