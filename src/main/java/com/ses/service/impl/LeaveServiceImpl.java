package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.leave.LeaveApplyRequest;
import com.ses.dto.leave.LeaveApplicationResult;
import com.ses.dto.leave.LeaveBalanceDto;
import com.ses.dto.leave.LeaveDto;
import com.ses.dto.leave.LeaveGrantRequest;
import com.ses.entity.ApprovalRequest;
import com.ses.entity.AttendanceMonth;
import com.ses.entity.Engineer;
import com.ses.entity.LeaveLedger;
import com.ses.entity.LeaveRequest;
import com.ses.mapper.ApprovalRequestMapper;
import com.ses.mapper.AttendanceMonthMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.LeaveLedgerMapper;
import com.ses.mapper.LeaveRequestMapper;
import com.ses.service.EngineerAccountLinkService;
import com.ses.service.LeaveService;
import com.ses.service.MonthlyClosingService;
import com.ses.service.NotificationService;
import com.ses.service.SystemConfigService;
import com.ses.service.approval.ApprovalEngineService;
import com.ses.service.approval.ApprovalRequestCommand;
import com.ses.service.attendance.AttendanceCalculator;
import com.ses.service.attendance.AttendanceScopeResolver;
import com.ses.service.attendance.AttendanceScopeSnapshot;
import com.ses.service.leave.LeaveApprovalAdapter;
import com.ses.service.leave.LeaveAttendanceConflict;
import com.ses.service.leave.LeaveMinutesCalculator;
import com.ses.service.security.OrganizationScopeService;
import com.ses.service.security.epoch.ActorShareLock;
import com.ses.service.security.epoch.OrganizationShareLock;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 休暇申請・承認統合（T071/A2）。申請・分計算・期間重複・残数両モード・取消・付与・照会を担当する。
 * 営業は休暇scopeを持たず、客先報告が必要な休暇の通知だけを受ける（design §5.3）。
 */
@Service
@RequiredArgsConstructor
public class LeaveServiceImpl implements LeaveService {

    static final String APPLIED = "申請中";
    static final String RETURNED = "差戻し";
    static final String APPROVED = "承認済";
    static final String CANCELLED = "取消済";
    static final String CLOSED = "締め済";
    static final Set<String> LEAVE_TYPES = Set.of("有給", "半休", "時間休", "代休", "欠勤", "特別休暇");
    private static final Set<String> TERMINAL_APPROVAL = Set.of("rejected", "withdrawn");
    /** 取消申請がまだ生きている承認status（#646。二重の取消申請とボタン再表示を防ぐ）。 */
    private static final Set<String> ACTIVE_CANCEL_APPROVAL =
            Set.of("requested", "in_review", "returned", "conflict");

    private final LeaveRequestMapper leaveRequestMapper;
    private final LeaveLedgerMapper leaveLedgerMapper;
    private final ApprovalRequestMapper approvalRequestMapper;
    private final AttendanceMonthMapper attendanceMonthMapper;
    private final EngineerMapper engineerMapper;
    private final EngineerAccountLinkService engineerAccountLinkService;
    private final AttendanceScopeResolver attendanceScopeResolver;
    private final AttendanceCalculator attendanceCalculator;
    private final OrganizationScopeService organizationScopeService;
    private final ApprovalEngineService approvalEngineService;
    private final SystemConfigService systemConfigService;
    /** 申請行の外部キー参照先の組織行（rank 6）を要員行より先に共有lockする（NF01 W3-16b）。 */
    private final OrganizationShareLock organizationShareLock;
    /** 申請者本人の利用者行（rank 3）を要員行より先に共有lockする（NF01 W3-16b review P3-1）。 */
    private final ActorShareLock actorShareLock;
    /** 全社の月次締め（t_monthly_closing）の判定（#741）。 */
    private final MonthlyClosingService monthlyClosingService;

    /** 却下・差戻し理由の取得（#734）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.ApprovalActionMapper approvalActionMapper;

    /** 代行者名の表示（#1757）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.SysUserMapper sysUserMapper;

    /** 出勤記録との競合判定（#1134）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.EmployeeAttendanceMapper employeeAttendanceMapper;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public LeaveApplicationResult apply(LeaveApplyRequest request) {
        validate(request);
        return applyInternal(currentEngineerId(), null, request);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public LeaveApplicationResult applyOnBehalf(LeaveApplyRequest request) {
        // 代行申請（#1757）: 管理者・HRだけ。対象者は法人scope内（HRは担当法人）に限る。
        Long proxyUserId = com.ses.service.proxy.ProxyApplicationGuard.requireProxyOperator();
        validate(request);
        com.ses.service.proxy.ProxyApplicationGuard.assertTargetInScope(
                attendanceScopeResolver, request.getEngineerId(), request.getStartDate());
        return applyInternal(request.getEngineerId(), proxyUserId, request);
    }

    private LeaveApplicationResult applyInternal(Long engineerId, Long proxyUserId,
                                                 LeaveApplyRequest request) {
        // 代行時は対象者の所属を代行者の所属で代用しない（fallbackは対象者の連携userだけ）。
        Long fallbackUserId = proxyUserId == null ? SecurityUtils.currentUserId()
                : applicantUserId(engineerId, null);
        AttendanceScopeSnapshot scope = attendanceScopeResolver.requireSnapshot(
                engineerId, fallbackUserId, request.getStartDate());
        LeaveRequest leave = LeaveRequest.builder()
                .engineerId(engineerId)
                .legalEntityId(scope.legalEntityId())
                .organizationId(scope.organizationId())
                .leaveType(request.getLeaveType())
                .startDate(request.getStartDate())
                .endDate(request.getEndDate())
                .startTime(request.getStartTime())
                .endTime(request.getEndTime())
                .reason(request.getReason())
                .status(APPLIED)
                .version(0)
                .createdBy(SecurityUtils.currentUserId())
                .proxyUserId(proxyUserId)
                .build();
        leave.setRequestedMinutes(totalMinutes(leave));
        if (leave.getRequestedMinutes() <= 0) {
            throw BusinessException.of(400, "error.leave.zeroMinutes");
        }
        assertNoClosedMonth(engineerId, leave);
        // #1134: 出勤記録がある日の全日休暇・勤怠承認済の月の休暇は申請時点で止める。
        LeaveAttendanceConflict.assertNoConflict(leave, employeeAttendanceMapper, attendanceMonthMapper);
        // NF01 細粒度epoch計画 §3.5 規則1: 申請行・承認申請のinsertで外部キー検査が付ける共有lockを、重複検査の要員行（rank 7）の
        // X lockより前に、rankの順（3 S{利用者} → 6 S{組織} → 7 X{要員}）で取っておく。
        // - 利用者行（rank 3）: 申請行の created_by（操作者）・承認申請の applicant_id（申請者）が参照する。後から付くと、
        //   退社完了（3 X{連携ユーザー} → 7 X{要員}）と 7 X → 3 S で循環し得た（W3-16b review P3-1）。
        //   代行申請では操作者（代行者）と対象者（申請者）が別人になるため、両方の利用者行を id 順に先に共有lockする
        //   （PR #1785 review 高1-3。操作者だけでは対象者の行が要員行より後になり、規則から外れる）。
        // - 組織行（rank 6）: 申請行の organization_id が参照する（組織統合・所属writerの 6 X → 7 X と循環させない。
        //   W3-16a後半 review P3-1）。
        Long operatorUserId = SecurityUtils.currentUserId();
        // 申請者は対象者本人（連携アカウント）。連携が無い対象者は代行者を申請者として
        // 記録し、代行者欄にも同じ操作者を残す（紙申請の代行入力。#1757）。
        Long applicantUserId = proxyUserId == null ? operatorUserId
                : (fallbackUserId != null ? fallbackUserId : proxyUserId);
        List<Long> userIdsToLock = java.util.stream.Stream.of(operatorUserId, applicantUserId)
                .filter(java.util.Objects::nonNull).distinct().sorted().toList();
        for (Long userIdToLock : userIdsToLock) {
            actorShareLock.lockActive(userIdToLock, null);
        }
        organizationShareLock.lockReferenced(leave.getOrganizationId());
        assertNoOverlap(engineerId, leave);
        assertBalance(engineerId, leave.getLeaveType(), leave.getRequestedMinutes());

        leaveRequestMapper.insert(leave);
        Long applicantId = applicantUserId;
        java.util.Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("leaveType", leave.getLeaveType());
        payload.put("startDate", leave.getStartDate().toString());
        payload.put("endDate", leave.getEndDate().toString());
        payload.put("requestedMinutes", leave.getRequestedMinutes());
        payload.put("reason", leave.getReason() == null ? "" : leave.getReason());
        payload.put("engineerId", engineerId);
        if (proxyUserId != null) {
            payload.put("proxyApplicantId", proxyUserId);
        }
        ApprovalRequest approval = approvalEngineService.request(new ApprovalRequestCommand(
                LeaveApprovalAdapter.REQUEST_TYPE,
                "LEAVE_REQUEST", leave.getId(), (long) value(leave.getVersion()),
                applicantId, leave.getOrganizationId(), null,
                payload,
                Map.of("beforeStatus", APPLIED, "afterStatus", APPROVED),
                "leave-request:" + leave.getId() + ":" + value(leave.getVersion()),
                proxyUserId));
        if (approval != null) {
            leaveRequestMapper.update(null, new LambdaUpdateWrapper<LeaveRequest>()
                    .set(LeaveRequest::getApprovalRequestId, approval.getId())
                    .eq(LeaveRequest::getId, leave.getId()));
        }
        return new LeaveApplicationResult(leave.getId(), approval == null ? null : approval.getId());
    }

    @Override
    @Transactional(readOnly = true)
    public List<LeaveDto> mine() {
        Long engineerId = currentEngineerId();
        return toDtos(leaveRequestMapper.selectList(new LambdaQueryWrapper<LeaveRequest>()
                .eq(LeaveRequest::getEngineerId, engineerId)
                .orderByDesc(LeaveRequest::getStartDate)));
    }

    @Override
    @Transactional(readOnly = true)
    public List<LeaveDto> listMyProxyReturned() {
        Long proxyUserId = com.ses.service.proxy.ProxyApplicationGuard.requireProxyOperator();
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        return toDtos(leaveRequestMapper.selectMyProxyReturned(proxyUserId, tenantId));
    }

    @Override
    @Transactional(readOnly = true)
    public List<LeaveDto> management(String month) {
        requireManagementRole();
        YearMonth target = parseMonth(month);
        LambdaQueryWrapper<LeaveRequest> query = new LambdaQueryWrapper<LeaveRequest>()
                .le(LeaveRequest::getStartDate, target.atEndOfMonth())
                .ge(LeaveRequest::getEndDate, target.atDay(1))
                .orderByDesc(LeaveRequest::getStartDate);
        String role = SecurityUtils.currentRole();
        if ("管理者".equals(role)) {
            // 全件
        } else if ("HR".equals(role)) {
            Set<Long> legalEntities = attendanceScopeResolver.allowedHrLegalEntityIds(
                    SecurityUtils.currentUserId(), target.atEndOfMonth());
            if (legalEntities.isEmpty()) {
                return List.of();
            }
            query.in(LeaveRequest::getLegalEntityId, legalEntities);
        } else {
            Set<Long> allowed = organizationScopeService.hasFullAccess()
                    ? null : organizationScopeService.allowedEngineerIds(target.atEndOfMonth());
            if (allowed != null && allowed.isEmpty()) {
                return List.of();
            }
            if (allowed != null) {
                query.in(LeaveRequest::getEngineerId, allowed);
            }
        }
        return toDtos(leaveRequestMapper.selectList(query));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void cancel(Long leaveId, String reason) {
        LeaveRequest leave = requireLeave(leaveId);
        if (!isSelfOrProxy(leave) && !"管理者".equals(SecurityUtils.currentRole())) {
            throw leaveNotFound();
        }
        if (!APPROVED.equals(leave.getStatus())) {
            throw BusinessException.of(400, "error.leave.notApproved");
        }
        if (reason == null || reason.isBlank() || reason.trim().length() > 500) {
            throw BusinessException.of(400, "error.leave.reasonRequired");
        }
        // #646: 取消申請中にもう一度押すと、冪等キーで既存申請が返り「成功」に見えていた。
        // 生きている取消申請があれば明示的に拒否する（却下・取下げ済みなら出し直せる）。
        String cancelStatus = latestCancelApprovalStatuses(List.of(leave.getId())).get(leave.getId());
        if (cancelStatus != null && ACTIVE_CANCEL_APPROVAL.contains(cancelStatus)) {
            throw BusinessException.of(409, "error.leave.cancelAlreadyRequested");
        }
        // 全社の月次締め済み月・勤怠月締め済み月の休暇は取消申請も受け付けない（#741。
        // 承認されると締め済み月のleave_minutesが変わってしまうため）。
        assertNoClosedMonth(leave.getEngineerId(), leave);
        // 本人以外（管理者・代行者）の取消申請は代行として記録し、自己承認を禁止する（#1757）。
        Long operatorId = SecurityUtils.currentUserId();
        Long applicantId = applicantUserId(leave.getEngineerId(), operatorId);
        approvalEngineService.request(new ApprovalRequestCommand(
                LeaveApprovalAdapter.CANCEL_REQUEST_TYPE,
                "LEAVE_REQUEST", leave.getId(), (long) value(leave.getVersion()),
                applicantId, leave.getOrganizationId(), null,
                Map.of("reason", reason.trim(), "leaveId", leave.getId()),
                Map.of("beforeStatus", APPROVED, "afterStatus", CANCELLED),
                "leave-cancel:" + leave.getId() + ":" + value(leave.getVersion()),
                java.util.Objects.equals(applicantId, operatorId) ? null : operatorId));
    }

    /** 差戻し（approval status=returned）からの再提出。engineのresubmitへ委譲する（R4-P2-01）。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void resubmit(Long leaveId) {
        LeaveRequest leave = requireLeave(leaveId);
        if (!isSelfOrProxy(leave)) {
            throw leaveNotFound();
        }
        if (leave.getApprovalRequestId() == null) {
            throw BusinessException.of(400, "error.leave.notReturned");
        }
        ApprovalRequest approval = approvalRequestMapper.selectByIdAndTenant(leave.getApprovalRequestId(),
                com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext());
        if (approval == null || !"returned".equals(approval.getStatus())) {
            throw BusinessException.of(400, "error.leave.notReturned");
        }
        // 差戻し後に月が締まった場合は再提出も拒否する（#741）。
        assertNoClosedMonth(leave.getEngineerId(), leave);
        LeaveAttendanceConflict.assertNoConflict(leave, employeeAttendanceMapper, attendanceMonthMapper);
        // 操作者（本人または代行者）をengineへ渡し、履歴に実際の操作者を残す
        // （#1757、PR #1785 review 高3）。申請者欄は対象者のまま変わらない。
        java.util.Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("leaveType", leave.getLeaveType());
        payload.put("startDate", leave.getStartDate().toString());
        payload.put("endDate", leave.getEndDate().toString());
        payload.put("requestedMinutes", leave.getRequestedMinutes());
        payload.put("reason", leave.getReason() == null ? "" : leave.getReason());
        payload.put("engineerId", leave.getEngineerId());
        if (leave.getProxyUserId() != null) {
            payload.put("proxyApplicantId", leave.getProxyUserId());
        }
        approvalEngineService.resubmit(approval.getId(), SecurityUtils.currentUserId(), payload,
                Map.of("beforeStatus", leave.getStatus(), "afterStatus", APPROVED), null);
    }

    /**
     * 差戻し中の休暇内容の修正（PR #1785 review 高3）。本人か、この申請の代行者だけが
     * 直してから再提出できる。対象要員・代行者は変更できない（request.engineerId は使わない）。
     * 修正は申請時と同じ検証（締め・競合・重複・残数）を通し、自分自身は重複・残数の
     * 申請中分から除く。versionを進めることで再提出時にengineが現在値からsnapshotを作り直す。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateReturned(Long leaveId, LeaveApplyRequest request) {
        LeaveRequest leave = requireLeave(leaveId);
        if (!isSelfOrProxy(leave)) {
            throw leaveNotFound();
        }
        // 対象要員は申請時に固定。別の要員を指定した修正は400で拒否する
        // （経費代行の再レビュー高3と同じ誤名義防止。本人経路の未指定は従来どおり許す）。
        if (request != null && request.getEngineerId() != null
                && !java.util.Objects.equals(leave.getEngineerId(), request.getEngineerId())) {
            throw BusinessException.of(400, "error.proxy.engineerMismatch");
        }
        validate(request);
        if (leave.getApprovalRequestId() == null) {
            throw BusinessException.of(400, "error.leave.notReturned");
        }
        ApprovalRequest approval = approvalRequestMapper.selectByIdAndTenant(leave.getApprovalRequestId(),
                com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext());
        if (approval == null || !"returned".equals(approval.getStatus())) {
            throw BusinessException.of(400, "error.leave.notReturned");
        }
        // 期間が変われば所属snapshotも申請時と同じ規則で引き直す。代行時は対象者の
        // 連携userだけをfallbackにし、代行者の所属で代用しない（applyInternalと同じ）。
        Long fallbackUserId = leave.getProxyUserId() == null ? SecurityUtils.currentUserId()
                : applicantUserId(leave.getEngineerId(), null);
        AttendanceScopeSnapshot scope = attendanceScopeResolver.requireSnapshot(
                leave.getEngineerId(), fallbackUserId, request.getStartDate());
        LeaveRequest updated = LeaveRequest.builder()
                .engineerId(leave.getEngineerId())
                .legalEntityId(scope.legalEntityId())
                .organizationId(scope.organizationId())
                .leaveType(request.getLeaveType())
                .startDate(request.getStartDate())
                .endDate(request.getEndDate())
                .startTime(request.getStartTime())
                .endTime(request.getEndTime())
                .reason(request.getReason())
                .status(leave.getStatus())
                .version(leave.getVersion())
                .build();
        updated.setId(leave.getId());
        updated.setRequestedMinutes(totalMinutes(updated));
        if (updated.getRequestedMinutes() <= 0) {
            throw BusinessException.of(400, "error.leave.zeroMinutes");
        }
        assertNoClosedMonth(leave.getEngineerId(), updated);
        LeaveAttendanceConflict.assertNoConflict(updated, employeeAttendanceMapper, attendanceMonthMapper);
        // NF01 細粒度epoch計画 §3.5 規則1（PR #1785 再レビュー低3）: organization_id の更新で
        // 外部キー検査が付ける組織行（rank 6）の共有lockを、重複検査の要員行（rank 7）の
        // X lockより前に取る。applyInternal と同じ順序（3 S{利用者} → 6 S{組織} → 7 X{要員}）にし、
        // 代行修正では操作者（代行者）と対象者（申請者）の両方の利用者行を id 順に先に共有lockする。
        // 連携が無い対象者は代行者を申請者として扱う（applyInternalと同じ）。
        Long operatorUserId = SecurityUtils.currentUserId();
        Long applicantUserId = leave.getProxyUserId() == null ? operatorUserId
                : (fallbackUserId != null ? fallbackUserId : leave.getProxyUserId());
        List<Long> userIdsToLock = java.util.stream.Stream.of(operatorUserId, applicantUserId)
                .filter(java.util.Objects::nonNull).distinct().sorted().toList();
        for (Long userIdToLock : userIdsToLock) {
            actorShareLock.lockActive(userIdToLock, null);
        }
        organizationShareLock.lockReferenced(updated.getOrganizationId());
        assertNoOverlap(leave.getEngineerId(), updated);
        assertBalance(leave.getEngineerId(), updated.getLeaveType(),
                updated.getRequestedMinutes(), leave.getId());
        int version = value(leave.getVersion());
        int rows = leaveRequestMapper.update(null, new LambdaUpdateWrapper<LeaveRequest>()
                .eq(LeaveRequest::getId, leave.getId())
                .eq(LeaveRequest::getVersion, version)
                .eq(LeaveRequest::getStatus, leave.getStatus())
                .set(LeaveRequest::getLegalEntityId, updated.getLegalEntityId())
                .set(LeaveRequest::getOrganizationId, updated.getOrganizationId())
                .set(LeaveRequest::getLeaveType, updated.getLeaveType())
                .set(LeaveRequest::getStartDate, updated.getStartDate())
                .set(LeaveRequest::getEndDate, updated.getEndDate())
                .set(LeaveRequest::getStartTime, updated.getStartTime())
                .set(LeaveRequest::getEndTime, updated.getEndTime())
                .set(LeaveRequest::getRequestedMinutes, updated.getRequestedMinutes())
                .set(LeaveRequest::getReason, updated.getReason())
                .set(LeaveRequest::getVersion, version + 1));
        if (rows != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
    }

    /** 申請中・差戻しの本人取下げ。承認済は取消申請（cancel）の経路を使う（#483）。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void withdraw(Long leaveId, String comment) {
        LeaveRequest leave = requireLeave(leaveId);
        if (!isSelfOrProxy(leave)) {
            throw leaveNotFound();
        }
        if (!APPLIED.equals(leave.getStatus()) && !RETURNED.equals(leave.getStatus())) {
            throw BusinessException.of(400, "error.leave.notWithdrawable");
        }
        if (comment != null && comment.trim().length() > 500) {
            throw BusinessException.of(400, "error.leave.commentTooLong");
        }
        if (leave.getApprovalRequestId() == null) {
            throw BusinessException.of(400, "error.leave.notWithdrawable");
        }
        ApprovalRequest approval = approvalRequestMapper.selectByIdAndTenant(leave.getApprovalRequestId(),
                com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext());
        if (approval == null || TERMINAL_APPROVAL.contains(approval.getStatus())
                || "approved".equals(approval.getStatus()) || "conflict".equals(approval.getStatus())) {
            throw BusinessException.of(400, "error.leave.notWithdrawable");
        }
        // engine側でも操作者（本人または代行者）・終端状態を再検証し、履歴へ
        // WITHDRAWを操作者名義で記録する（#1757、PR #1785 review 高3）。
        approvalEngineService.withdraw(approval.getId(), SecurityUtils.currentUserId(),
                comment == null || comment.isBlank() ? null : comment.trim());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public LeaveLedger grant(LeaveGrantRequest request) {
        String role = SecurityUtils.currentRole();
        if (!Set.of("管理者", "HR").contains(role)) {
            throw BusinessException.of(403, "error.leave.roleDenied");
        }
        if (request == null || request.getEngineerId() == null
                || request.getLeaveType() == null || !LEAVE_TYPES.contains(request.getLeaveType())) {
            throw BusinessException.of(400, "error.leave.invalidType");
        }
        if (request.getAmountMinutes() == null || request.getAmountMinutes() <= 0) {
            throw BusinessException.of(400, "error.leave.grantInvalid");
        }
        if (request.getEntryDate() == null) {
            throw BusinessException.of(400, "error.leave.invalidPeriod");
        }
        Engineer engineer = engineerMapper.selectById(request.getEngineerId());
        if (engineer == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        // NOTE-R4-02: 本システム正（internal）以外では台帳が正でないため付与を拒否する。
        String mode = systemConfigService.getString("leave.balance.source", null);
        if (!"internal".equals(mode)) {
            throw BusinessException.of(400, "error.leave.grantExternalDisabled");
        }
        // R4-P1-01: HRは担当法人内の要員のみ付与できる（管理者は全件）。
        // 法人は付与日の要員snapshotを正とし、台帳行へも同じsnapshotを保存する。
        AttendanceScopeSnapshot snapshot = attendanceScopeResolver.requireSnapshot(
                request.getEngineerId(), null, request.getEntryDate());
        if ("HR".equals(role)) {
            Set<Long> allowed = attendanceScopeResolver.allowedHrLegalEntityIds(
                    SecurityUtils.currentUserId(), request.getEntryDate());
            if (allowed == null || !allowed.contains(snapshot.legalEntityId())) {
                throw BusinessException.of(404, "error.scope.notFound");
            }
        }
        LeaveLedger row = LeaveLedger.builder()
                .engineerId(request.getEngineerId())
                .legalEntityId(snapshot.legalEntityId())
                // #1133: 半休・時間休名義の付与は有給残数として記録する（独立残数を作らない）。
                .leaveType(LeaveMinutesCalculator.balanceType(request.getLeaveType()))
                .ledgerType("GRANT")
                .amountMinutes(request.getAmountMinutes())
                .entryDate(request.getEntryDate())
                .source("manual")
                .remarks(request.getRemarks())
                .version(0)
                .build();
        leaveLedgerMapper.insert(row);
        return row;
    }

    @Override
    @Transactional(readOnly = true)
    public List<LeaveBalanceDto> balance(Long engineerId) {
        assertBalanceViewable(engineerId);
        return balanceFor(engineerId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<LeaveBalanceDto> myBalance() {
        // 本人scope: 他人のengineerIdを指定する経路を作らない（#481）。
        return balanceFor(currentEngineerId());
    }

    private List<LeaveBalanceDto> balanceFor(Long engineerId) {
        String mode = systemConfigService.getString("leave.balance.source", null);
        if (mode == null || mode.isBlank()) {
            throw BusinessException.of(400, "error.leave.balanceUnknown");
        }
        List<LeaveBalanceDto> result = new ArrayList<>();
        String types = systemConfigService.getString("leave.balance.types", "有給,半休,時間休,代休,特別休暇");
        List<String> typeList = types == null ? List.<String>of() : Arrays.asList(types.split(","));
        // #1133: 半休・時間休は有給残数を共有するため、残数表示は有給の1行にまとめる
        // （半休・時間休の残数0行を並べると、使える残数が無いように見える）。
        java.util.LinkedHashSet<String> balanceTypes = new java.util.LinkedHashSet<>();
        for (String type : typeList) {
            if (type != null && !type.isBlank()) {
                balanceTypes.add(LeaveMinutesCalculator.balanceType(type.trim()));
            }
        }
        for (String type : balanceTypes) {
            LeaveBalanceDto dto = new LeaveBalanceDto();
            dto.setLeaveType(type);
            if ("internal".equals(mode)) {
                dto.setMode("internal");
                dto.setBalanceMinutes(balanceMinutes(engineerId, type, false));
                dto.setPendingMinutes(pendingMinutes(engineerId, type, false));
            } else {
                dto.setMode("external");
                dto.setBalanceMinutes(null);
            }
            result.add(dto);
        }
        return result;
    }

    /**
     * R4-P1-01: 残数照会の母集団を主体別にSQL境界で制限する。
     * 管理者=全件、HR=担当法人内（asOf今日）、マネージャー=組織scope（hasFullAccess先判定）。
     * 所属不明・履歴ありNULLはfail-closedで404。
     */
    private void assertBalanceViewable(Long engineerId) {
        if (engineerId == null) {
            throw BusinessException.of(400, "error.leave.engineerRequired");
        }
        String role = SecurityUtils.currentRole();
        if ("管理者".equals(role)) {
            return;
        }
        if (engineerMapper.selectById(engineerId) == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        LocalDate today = LocalDate.now();
        if ("HR".equals(role)) {
            Set<Long> allowed = attendanceScopeResolver.allowedHrLegalEntityIds(
                    SecurityUtils.currentUserId(), today);
            AttendanceScopeSnapshot snapshot = attendanceScopeResolver.resolveSnapshot(
                    engineerId, null, today);
            if (snapshot == null || allowed == null || !allowed.contains(snapshot.legalEntityId())) {
                throw BusinessException.of(404, "error.scope.notFound");
            }
            return;
        }
        if ("マネージャー".equals(role)) {
            if (organizationScopeService.hasFullAccess()) {
                return;
            }
            if (!organizationScopeService.allowedEngineerIds(today).contains(engineerId)) {
                throw BusinessException.of(404, "error.scope.notFound");
            }
            return;
        }
        throw BusinessException.of(403, "error.leave.roleDenied");
    }

    private void validate(LeaveApplyRequest request) {
        if (request == null || request.getStartDate() == null
                || request.getLeaveType() == null || !LEAVE_TYPES.contains(request.getLeaveType())) {
            throw BusinessException.of(400, "error.leave.invalidType");
        }
        // 終了日は任意入力のため、未入力は開始日と同日（1日申請）として扱う（#482）。
        if (request.getEndDate() == null) {
            request.setEndDate(request.getStartDate());
        }
        if (request.getEndDate().isBefore(request.getStartDate())) {
            throw BusinessException.of(400, "error.leave.endBeforeStart");
        }
        String allocation = LeaveMinutesCalculator.allocationType(request.getLeaveType());
        if (!"full".equals(allocation) && !request.getStartDate().equals(request.getEndDate())) {
            throw BusinessException.of(400, "error.leave.invalidPeriod");
        }
        if ("時間休".equals(request.getLeaveType())
                && (request.getStartTime() == null || request.getEndTime() == null
                || !request.getEndTime().isAfter(request.getStartTime()))) {
            throw BusinessException.of(400, "error.leave.invalidTime");
        }
        if (request.getReason() != null && request.getReason().trim().length() > 500) {
            // 新規申請の理由超過に取消申請用の文言を使わない（#591）。
            throw BusinessException.of(400, "error.leave.reasonTooLong");
        }
    }

    private int totalMinutes(LeaveRequest leave) {
        return LeaveMinutesCalculator.dayMinutes(leave, attendanceCalculator).values().stream()
                .mapToInt(Integer::intValue).sum();
    }

    /**
     * 休暇期間が締め済み月と重なる場合は拒否する（R1.4 / design §5.1）。
     * 要員ごとの勤怠月（t_attendance_month）だけでなく、全社の月次締め
     * （t_monthly_closing）が締め済みの月も拒否する（#741）。全社締めは
     * 締め行をFOR UPDATEでロックして判定するため、締め確定と直列化される。
     * tenantは対象要員の行を優先する（申請者にtenant contextが無い経路でも
     * 判定できる）。要員行のtenantがNULL（legacy行・論理削除で引けない場合）
     * のときだけ認証tenantへfallbackする（経費側の締め判定と同じ解決順。
     * #741 review）。要員行のtenantが非空なら認証tenantと不一致でも要員行を
     * 正とし、跨tenantへは広げない。どちらも無ければfail-closed（403）。
     */
    private void assertNoClosedMonth(Long engineerId, LeaveRequest leave) {
        List<AttendanceMonth> months = attendanceMonthMapper.selectList(new LambdaQueryWrapper<AttendanceMonth>()
                .eq(AttendanceMonth::getEngineerId, engineerId)
                .ge(AttendanceMonth::getWorkMonth, leave.getStartDate().withDayOfMonth(1))
                .le(AttendanceMonth::getWorkMonth, leave.getEndDate().withDayOfMonth(1)));
        for (AttendanceMonth month : months) {
            if (CLOSED.equals(month.getStatus())) {
                throw BusinessException.of(400, "error.leave.closedMonth");
            }
        }
        Engineer engineer = engineerMapper.selectById(engineerId);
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
        return tenantIdOrNull();
    }

    /**
     * 期間重複の拒否。却下・取下げ済みの承認requestは占有と見なさない。
     * 申請前に要員行をFOR UPDATEでロックし、並行する重複「申請中」insertを防ぐ（S11-P2-01）。
     */
    private void assertNoOverlap(Long engineerId, LeaveRequest leave) {
        Engineer locked = engineerMapper.selectByIdForUpdate(engineerId);
        if (locked == null) {
            throw BusinessException.of(404, "error.leave.notFound");
        }
        List<LeaveRequest> candidates = leaveRequestMapper.selectList(new LambdaQueryWrapper<LeaveRequest>()
                .eq(LeaveRequest::getEngineerId, engineerId)
                .in(LeaveRequest::getStatus, List.of(APPLIED, RETURNED, APPROVED))
                .le(LeaveRequest::getStartDate, leave.getEndDate())
                .ge(LeaveRequest::getEndDate, leave.getStartDate())
                .last("FOR UPDATE"));
        if (candidates.isEmpty()) {
            return;
        }
        Map<Long, ApprovalRequest> approvals = loadApprovals(candidates.stream()
                .map(LeaveRequest::getApprovalRequestId)
                .filter(java.util.Objects::nonNull)
                .collect(Collectors.toSet()));
        Set<LocalDate> mineDays = daysOf(leave);
        for (LeaveRequest candidate : candidates) {
            // 差戻し修正（updateReturned）では自分自身の旧期間と重なっても重複にしない。
            if (leave.getId() != null && leave.getId().equals(candidate.getId())) {
                continue;
            }
            ApprovalRequest approval = candidate.getApprovalRequestId() == null
                    ? null : approvals.get(candidate.getApprovalRequestId());
            if (approval != null && TERMINAL_APPROVAL.contains(approval.getStatus())) {
                continue;
            }
            Set<LocalDate> candidateDays = daysOf(candidate);
            for (LocalDate day : candidateDays) {
                if (mineDays.contains(day) && overlapsOnDay(leave, candidate)) {
                    throw BusinessException.of(400, "error.leave.overlap");
                }
            }
        }
    }

    private boolean overlapsOnDay(LeaveRequest left, LeaveRequest right) {
        // 半休・時間休は時刻が決まっていれば時刻で比べる。同じ日でも重ならなければ取れる（#1133）。
        if (hasTimeRange(left) && hasTimeRange(right)) {
            return left.getStartTime().isBefore(right.getEndTime())
                    && right.getStartTime().isBefore(left.getEndTime());
        }
        return true;
    }

    /** 1日の一部を取る休暇で、開始・終了時刻が正しく入っているか（無ければ1日全体とみなす）。 */
    private boolean hasTimeRange(LeaveRequest leave) {
        return !"full".equals(LeaveMinutesCalculator.allocationType(leave.getLeaveType()))
                && leave.getStartTime() != null && leave.getEndTime() != null
                && leave.getStartTime().isBefore(leave.getEndTime());
    }

    private Set<LocalDate> daysOf(LeaveRequest leave) {
        Set<LocalDate> days = new LinkedHashSet<>();
        for (LocalDate date = leave.getStartDate(); !date.isAfter(leave.getEndDate()); date = date.plusDays(1)) {
            days.add(date);
        }
        return days;
    }

    private void assertBalance(Long engineerId, String leaveType, int requestedMinutes) {
        assertBalance(engineerId, leaveType, requestedMinutes, null);
    }

    /** {@code excludeLeaveId} は差戻し修正で自分自身の旧申請分を二重に引かないための除外。 */
    private void assertBalance(Long engineerId, String leaveType, int requestedMinutes,
                               Long excludeLeaveId) {
        String mode = systemConfigService.getString("leave.balance.source", null);
        if (mode == null || mode.isBlank()) {
            throw BusinessException.of(400, "error.leave.balanceUnknown");
        }
        if (!"internal".equals(mode)) {
            return;
        }
        String types = systemConfigService.getString("leave.balance.types", "有給,半休,時間休,代休,特別休暇");
        // #1133: 半休・時間休は有給残数で判定する。設定に有給・半休・時間休のいずれかが
        // 含まれていれば有給残数の管理対象とする。
        List<String> configured = types == null ? List.of() : Arrays.asList(types.split(","));
        if (configured.stream().noneMatch(LeaveMinutesCalculator.balanceGroupTypes(leaveType)::contains)) {
            return;
        }
        // #644: 台帳の残数だけでは申請中の分が二重に使え、承認の時点で初めて失敗していた。
        // 申請の時点で申請中・差戻しの分を差し引いた利用可能分で判定する
        // （呼び出し元の assertNoOverlap が要員行を FOR UPDATE 済みのため、並行申請でも直列化される）。
        // 台帳も申請中分と同じく FOR UPDATE の current read にする。MySQL REPEATABLE READ の
        // 非ロック SELECT は transaction 開始時の snapshot のままで、要員行ロックの待ちの間に
        // 確定した他 transaction の CONSUME（承認）を見落として残数を多めに判定し得るため
        // （LeaveApprovalAdapter.lockAndBalanceMinutes と同じ理由。#644）。
        // ロック順は申請行 → 台帳行（取消承認の 申請行CAS → 台帳削除 と同順にし、循環させない）。
        int pending = pendingMinutes(engineerId, leaveType, true, excludeLeaveId);
        int available = balanceMinutes(engineerId, leaveType, true) - pending;
        if (requestedMinutes > available) {
            throw BusinessException.of(400, "error.leave.balanceInsufficient", available, requestedMinutes);
        }
    }

    /**
     * 申請中・差戻しの合計分（#644）。却下・取下げは承認の行だけが終端になり休暇の行は
     * 申請中のままのため、承認statusで除く。承認済みは台帳の消化に含まれるので二重に引かない。
     * 承認行が引けない申請は、残数を多めに見せないよう申請中として数える。
     * 申請時の判定（{@code lock}）は FOR UPDATE の current read にする — MySQL REPEATABLE READ の
     * 非ロック SELECT は transaction 開始時の snapshot のままで、要員行ロックの待ちの間に確定した
     * 並行申請を見落とすため。照会は readOnly transaction なのでロックしない。
     */
    private int pendingMinutes(Long engineerId, String leaveType, boolean lock) {
        return pendingMinutes(engineerId, leaveType, lock, null);
    }

    private int pendingMinutes(Long engineerId, String leaveType, boolean lock,
                               Long excludeLeaveId) {
        LambdaQueryWrapper<LeaveRequest> query = new LambdaQueryWrapper<LeaveRequest>()
                .eq(LeaveRequest::getEngineerId, engineerId)
                // #1133: 有給・半休・時間休の申請中分は同じ有給残数を引くため合算する。
                .in(LeaveRequest::getLeaveType, LeaveMinutesCalculator.balanceGroupTypes(leaveType))
                .in(LeaveRequest::getStatus, List.of(APPLIED, RETURNED));
        if (excludeLeaveId != null) {
            query.ne(LeaveRequest::getId, excludeLeaveId);
        }
        if (lock) {
            query.last("FOR UPDATE");
        }
        List<LeaveRequest> pending = leaveRequestMapper.selectList(query);
        if (pending.isEmpty()) {
            return 0;
        }
        Map<Long, ApprovalRequest> approvals = loadApprovalsIfTenantKnown(pending.stream()
                .map(LeaveRequest::getApprovalRequestId)
                .filter(java.util.Objects::nonNull)
                .collect(Collectors.toSet()));
        return pending.stream()
                .filter(leave -> {
                    ApprovalRequest approval = leave.getApprovalRequestId() == null
                            ? null : approvals.get(leave.getApprovalRequestId());
                    return approval == null || (!TERMINAL_APPROVAL.contains(approval.getStatus())
                            && !"approved".equals(approval.getStatus()));
                })
                .mapToInt(leave -> value(leave.getRequestedMinutes()))
                .sum();
    }

    /** 休暇ごとの最新の取消申請（leave.cancel）の承認status（#646）。 */
    private Map<Long, String> latestCancelApprovalStatuses(List<Long> leaveIds) {
        if (leaveIds == null || leaveIds.isEmpty()) {
            return Map.of();
        }
        LambdaQueryWrapper<ApprovalRequest> query = new LambdaQueryWrapper<ApprovalRequest>()
                .eq(ApprovalRequest::getRequestType, LeaveApprovalAdapter.CANCEL_REQUEST_TYPE)
                .eq(ApprovalRequest::getTargetType, "LEAVE_REQUEST")
                .in(ApprovalRequest::getTargetId, leaveIds)
                .orderByAsc(ApprovalRequest::getId);
        String tenantId = tenantIdOrNull();
        if (tenantId != null) {
            query.eq(ApprovalRequest::getTenantId, tenantId);
        }
        Map<Long, String> latest = new java.util.HashMap<>();
        for (ApprovalRequest approval : approvalRequestMapper.selectList(query)) {
            latest.put(approval.getTargetId(), approval.getStatus());
        }
        return latest;
    }

    /** 休暇ごとの最新の取消申請（leave.cancel）の承認申請そのもの（#734の理由表示用）。 */
    private Map<Long, ApprovalRequest> latestCancelApprovals(List<Long> leaveIds) {
        if (leaveIds == null || leaveIds.isEmpty()) {
            return Map.of();
        }
        LambdaQueryWrapper<ApprovalRequest> query = new LambdaQueryWrapper<ApprovalRequest>()
                .eq(ApprovalRequest::getRequestType, LeaveApprovalAdapter.CANCEL_REQUEST_TYPE)
                .eq(ApprovalRequest::getTargetType, "LEAVE_REQUEST")
                .in(ApprovalRequest::getTargetId, leaveIds)
                .orderByAsc(ApprovalRequest::getId);
        String tenantId = tenantIdOrNull();
        if (tenantId != null) {
            query.eq(ApprovalRequest::getTenantId, tenantId);
        }
        Map<Long, ApprovalRequest> latest = new java.util.HashMap<>();
        for (ApprovalRequest approval : approvalRequestMapper.selectList(query)) {
            latest.put(approval.getTargetId(), approval);
        }
        return latest;
    }

    /** 却下・差戻しの理由（#734）。再申請後に古い理由が残らないよう、その2状態のときだけ出す。 */
    private Map<Long, String> approvalCommentsOf(java.util.Collection<ApprovalRequest> approvals) {
        List<Long> ids = approvals.stream()
                .filter(a -> "rejected".equals(a.getStatus()) || "returned".equals(a.getStatus()))
                .map(ApprovalRequest::getId)
                .toList();
        return com.ses.service.approval.ApprovalActionComments.latestRejectOrReturnComments(
                approvalActionMapper, tenantIdOrNull(), ids);
    }

    /**
     * 明示tenantまたは認証tenant。どちらも無い呼び出し（tenant文脈を持たない単体・統合test等）では
     * nullを返し、対象IDで既に絞られた照会だけを許す。本番の画面・APIでは常にどちらかが入る。
     */
    private String tenantIdOrNull() {
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.getExplicitTenantId();
        return tenantId != null ? tenantId : SecurityUtils.currentTenantId();
    }

    private Map<Long, ApprovalRequest> loadApprovalsIfTenantKnown(Set<Long> approvalIds) {
        if (approvalIds == null || approvalIds.isEmpty()) {
            return Map.of();
        }
        LambdaQueryWrapper<ApprovalRequest> query = new LambdaQueryWrapper<ApprovalRequest>()
                .in(ApprovalRequest::getId, approvalIds);
        String tenantId = tenantIdOrNull();
        if (tenantId != null) {
            query.eq(ApprovalRequest::getTenantId, tenantId);
        }
        return approvalRequestMapper.selectList(query).stream()
                .collect(Collectors.toMap(ApprovalRequest::getId, a -> a));
    }

    /**
     * 台帳の残数。申請判定（{@code lock}）は要員行ロック保持中の FOR UPDATE current read とし、
     * snapshot の古い残高で超額申請を受けない（#644）。照会は readOnly のためロックしない。
     * ロック順は要員行 → 申請行 → 台帳行。承認側とは要員行を先頭に共有し、
     * 要員行を取らない取消承認（申請行 → 台帳行）とも同順のため循環しない。
     */
    private int balanceMinutes(Long engineerId, String leaveType, boolean lock) {
        LambdaQueryWrapper<LeaveLedger> query = new LambdaQueryWrapper<LeaveLedger>()
                .eq(LeaveLedger::getEngineerId, engineerId)
                // #1133: 旧データの半休・時間休名義の台帳も有給残数へ合算する。
                .in(LeaveLedger::getLeaveType, LeaveMinutesCalculator.balanceGroupTypes(leaveType))
                .orderByAsc(LeaveLedger::getId);
        if (lock) {
            query.last("FOR UPDATE");
        }
        return leaveLedgerMapper.selectList(query)
                .stream()
                .mapToInt(row -> "GRANT".equals(row.getLedgerType())
                        ? value(row.getAmountMinutes()) : -value(row.getAmountMinutes()))
                .sum();
    }

    private List<LeaveDto> toDtos(List<LeaveRequest> leaves) {
        if (leaves == null || leaves.isEmpty()) {
            return List.of();
        }
        Set<Long> engineerIds = leaves.stream()
                .map(LeaveRequest::getEngineerId)
                .filter(java.util.Objects::nonNull)
                .collect(Collectors.toSet());
        Map<Long, String> names = engineerIds.isEmpty() ? Map.of()
                : engineerMapper.selectBatchIds(engineerIds).stream()
                .collect(Collectors.toMap(Engineer::getId,
                        e -> e.getFullName() == null ? "" : e.getFullName()));
        Map<Long, ApprovalRequest> approvals = loadApprovals(leaves.stream()
                .map(LeaveRequest::getApprovalRequestId)
                .filter(java.util.Objects::nonNull)
                .collect(Collectors.toSet()));
        Map<Long, ApprovalRequest> cancelApprovals = latestCancelApprovals(leaves.stream()
                .map(LeaveRequest::getId).filter(java.util.Objects::nonNull).toList());
        Map<Long, String> cancelStatuses = cancelApprovals.entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue().getStatus()));
        // #734: 却下・差戻しの理由を本人画面へ出す（承認画面を開けない要員のため）。
        Map<Long, String> approvalComments = approvalCommentsOf(approvals.values());
        Map<Long, String> cancelApprovalComments = approvalCommentsOf(cancelApprovals.values());
        // 代行者名（#1757）。mapper未配線のsliceでは名前なしでIDだけ返す。
        Map<Long, String> proxyNames = Map.of();
        if (sysUserMapper != null) {
            Set<Long> proxyIds = leaves.stream().map(LeaveRequest::getProxyUserId)
                    .filter(java.util.Objects::nonNull).collect(Collectors.toSet());
            if (!proxyIds.isEmpty()) {
                proxyNames = sysUserMapper.selectBatchIds(proxyIds).stream()
                        .collect(Collectors.toMap(com.ses.entity.SysUser::getId,
                                u -> u.getRealName() == null ? "" : u.getRealName()));
            }
        }
        Map<Long, String> finalProxyNames = proxyNames;
        return leaves.stream().sorted(Comparator.comparing(LeaveRequest::getStartDate).reversed())
                .map(leave -> {
                    LeaveDto dto = new LeaveDto();
                    dto.setId(leave.getId());
                    dto.setEngineerId(leave.getEngineerId());
                    dto.setEngineerName(names.getOrDefault(leave.getEngineerId(), ""));
                    dto.setLeaveType(leave.getLeaveType());
                    dto.setStartDate(leave.getStartDate());
                    dto.setEndDate(leave.getEndDate());
                    dto.setStartTime(leave.getStartTime());
                    dto.setEndTime(leave.getEndTime());
                    dto.setRequestedMinutes(leave.getRequestedMinutes());
                    dto.setReason(leave.getReason());
                    dto.setStatus(leave.getStatus());
                    dto.setApprovalRequestId(leave.getApprovalRequestId());
                    dto.setProxyUserId(leave.getProxyUserId());
                    dto.setProxyUserName(leave.getProxyUserId() == null ? null
                            : finalProxyNames.get(leave.getProxyUserId()));
                    // #1134: 申請後に出勤記録・勤怠承認が入った競合を一覧で見せる。
                    dto.setAttendanceConflict((APPLIED.equals(leave.getStatus())
                            || RETURNED.equals(leave.getStatus()))
                            && LeaveAttendanceConflict.conflictKey(
                            leave, employeeAttendanceMapper, attendanceMonthMapper) != null);
                    dto.setVersion(leave.getVersion());
                    ApprovalRequest approval = leave.getApprovalRequestId() == null
                            ? null : approvals.get(leave.getApprovalRequestId());
                    dto.setApprovalStatus(approval == null ? null : approval.getStatus());
                    dto.setCancelApprovalStatus(cancelStatuses.get(leave.getId()));
                    dto.setApprovalComment(approval == null ? null : approvalComments.get(approval.getId()));
                    ApprovalRequest cancelApproval = cancelApprovals.get(leave.getId());
                    dto.setCancelApprovalComment(cancelApproval == null
                            ? null : cancelApprovalComments.get(cancelApproval.getId()));
                    return dto;
                }).toList();
    }

    /**
     * BaseMapper.selectBatchIds は空集合で {@code IN ()} を発行し MySQL が構文エラーになる。
     * シード休暇は approval_request_id が全て NULL なので、管理一覧のたびにここに入る。
     */
    private Map<Long, ApprovalRequest> loadApprovals(Set<Long> approvalIds) {
        if (approvalIds == null || approvalIds.isEmpty()) {
            return Map.of();
        }
        return approvalRequestMapper.selectList(new LambdaQueryWrapper<ApprovalRequest>()
                        .in(ApprovalRequest::getId, approvalIds)
                        .eq(ApprovalRequest::getTenantId,
                                com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext())).stream()
                .collect(Collectors.toMap(ApprovalRequest::getId, a -> a));
    }

    private LeaveRequest requireLeave(Long leaveId) {
        LeaveRequest leave = leaveId == null ? null : leaveRequestMapper.selectById(leaveId);
        if (leave == null) {
            throw leaveNotFound();
        }
        return leave;
    }

    /** 他人の申請の番号も、無い番号と同じ応答にする。違いがあると、他人の申請があるかが分かる（#1871）。 */
    private static BusinessException leaveNotFound() {
        return BusinessException.of(404, "error.leave.notFound");
    }

    /** 本人（連携要員）か、この申請の代行者本人か（#1757）。未連携の管理者でも判定できる。 */
    private boolean isSelfOrProxy(LeaveRequest leave) {
        Long userId = SecurityUtils.currentUserId();
        if (userId != null && userId.equals(leave.getProxyUserId())) {
            return true;
        }
        Long engineerId = userId == null ? null
                : engineerAccountLinkService.findEngineerIdByUserId(userId);
        return engineerId != null && engineerId.equals(leave.getEngineerId());
    }

    /** 対象要員の連携アカウント。無ければfallback（代行者）を申請者にする。 */
    private Long applicantUserId(Long engineerId, Long fallback) {
        com.ses.entity.EngineerAccountLink link = engineerId == null ? null
                : engineerAccountLinkService.findByEngineerId(engineerId);
        return link != null && link.getSysUserId() != null ? link.getSysUserId() : fallback;
    }

    private Long currentEngineerId() {
        Long userId = SecurityUtils.currentUserId();
        Long engineerId = userId == null ? null : engineerAccountLinkService.findEngineerIdByUserId(userId);
        if (engineerId == null) {
            throw BusinessException.of(403, "error.attendance.notLinked");
        }
        return engineerId;
    }

    private void requireManagementRole() {
        String role = SecurityUtils.currentRole();
        if (!Set.of("管理者", "HR", "マネージャー").contains(role)) {
            throw BusinessException.of(403, "error.attendance.roleDenied");
        }
    }

    private YearMonth parseMonth(String month) {
        try {
            return YearMonth.parse(month);
        } catch (DateTimeParseException | NullPointerException e) {
            throw BusinessException.of(400, "error.attendance.invalidMonth");
        }
    }

    private int value(Integer value) {
        return value == null ? 0 : value;
    }
}
