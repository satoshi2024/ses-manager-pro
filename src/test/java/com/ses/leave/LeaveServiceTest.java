package com.ses.leave;

import com.ses.common.exception.BusinessException;
import com.ses.dto.leave.LeaveApplyRequest;
import com.ses.dto.leave.LeaveBalanceDto;
import com.ses.dto.leave.LeaveGrantRequest;
import com.ses.entity.EngineerAccountLink;
import com.ses.entity.LeaveRequest;
import com.ses.mapper.EngineerAccountLinkMapper;
import com.ses.mapper.LeaveRequestMapper;
import com.ses.service.LeaveService;
import com.ses.service.SystemConfigService;
import com.ses.service.approval.ApprovalEngineService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * T071の申請・分計算・期間重複・残数両モード・取消・付与・scopeのL2対象限定test。
 * approval engineはmock（承認後のadapter動作はLeaveApprovalAdapterTestと統合testが検証する）。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class LeaveServiceTest {

    private static final long USER_ID = 92021L;

    @Autowired
    private LeaveService leaveService;

    @Autowired
    private LeaveRequestMapper leaveRequestMapper;

    @Autowired
    private EngineerAccountLinkMapper engineerAccountLinkMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockitoBean
    private ApprovalEngineService approvalEngineService;

    @MockitoBean
    private SystemConfigService systemConfigService;

    private long engineerId;
    private long organizationId;
    private long calendarId;

    @BeforeEach
    void setUp() {
        String name = "T071leave-" + System.nanoTime();
        String code = "T071leave-" + System.nanoTime();
        jdbcTemplate.update("INSERT INTO m_organization_unit (tenant_id, legal_entity_id, code, name, type, valid_from, status) "
                + "VALUES (1, 70001, ?, ?, '部門', '2026-01-01', '有効')", code, name);
        organizationId = jdbcTemplate.queryForObject("SELECT id FROM m_organization_unit WHERE code = ?", Long.class, code);
        jdbcTemplate.update("INSERT INTO t_engineer (tenant_id, full_name, employment_type, status, organization_id) VALUES ('default', ?, '正社員', 'Bench', ?)",
                name, organizationId);
        engineerId = jdbcTemplate.queryForObject("SELECT id FROM t_engineer WHERE full_name = ?", Long.class, name);
        jdbcTemplate.update("INSERT INTO m_work_calendar (legal_entity_id, organization_id, engineer_id, name, valid_from, status) "
                + "VALUES (70001, ?, ?, ?, '2026-01-01', '有効')", organizationId, engineerId, name);
        calendarId = jdbcTemplate.queryForObject("SELECT id FROM m_work_calendar WHERE engineer_id = ?", Long.class, engineerId);
        for (LocalDate date : List.of(LocalDate.of(2026, 8, 3), LocalDate.of(2026, 8, 4), LocalDate.of(2026, 8, 5),
                LocalDate.of(2026, 8, 10), LocalDate.of(2026, 8, 11))) {
            jdbcTemplate.update("INSERT INTO m_work_calendar_day (calendar_id, calendar_date, day_type, scheduled_minutes) "
                    + "VALUES (?, ?, '通常', 480)", calendarId, date);
        }
        jdbcTemplate.update("DELETE FROM t_engineer_account_link WHERE sys_user_id = ? OR engineer_id = ?", USER_ID, engineerId);
        jdbcTemplate.update("DELETE FROM sys_user WHERE id IN (?, 92023, 92024)", USER_ID);
        jdbcTemplate.update("INSERT INTO sys_user (tenant_id, id, username, password, real_name, role, status) "
                + "VALUES ('default', ?, 'T071-applicant', 'x', 'T071 Applicant', '要員', 1)", USER_ID);
        EngineerAccountLink link = new EngineerAccountLink();
        link.setTenantId("default");
        link.setEngineerId(engineerId);
        link.setSysUserId(USER_ID);
        engineerAccountLinkMapper.insert(link);
        com.ses.service.accounting.AccountingTenantContextHolder.clear();
        authenticate(USER_ID, "要員");
        when(approvalEngineService.request(any())).thenReturn(null);
        // SystemConfigServiceは起動時1回だけDBからcacheするため、testではmockでモードを制御する。
        // 既定はexternal（残数に依存しない申請動作をbaselineにする）。内部正の挙動は当該testでinternalへ切替える。
        when(systemConfigService.getString(eq("leave.balance.source"), any())).thenReturn("external");
        when(systemConfigService.getString(eq("leave.balance.types"), any()))
                .thenReturn("有給,半休,時間休,代休,特別休暇");
        when(systemConfigService.getString(eq("leave.sales-notification.types"), any()))
                .thenReturn("有給,特別休暇");
        // HR(92023)/マネージャー(92024)の担当組織を法人70001の組織へ紐付ける（R4-P1-01のscope母集団）。
        jdbcTemplate.update("INSERT INTO sys_user (tenant_id, id, username, password, real_name, role, status) "
                + "VALUES ('default', 92023, 'T071-hr', 'x', 'T071 HR', 'HR', 1)");
        jdbcTemplate.update("INSERT INTO sys_user (tenant_id, id, username, password, real_name, role, status) "
                + "VALUES ('default', 92024, 'T071-mgr', 'x', 'T071 MGR', 'マネージャー', 1)");
        for (long userId : List.of(92023L, 92024L)) {
            jdbcTemplate.update("INSERT INTO t_user_organization (tenant_id, user_id, organization_id, primary_flag, valid_from) "
                    + "VALUES ('default', ?, ?, 1, '2026-01-01')", userId, organizationId);
        }
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        com.ses.service.accounting.AccountingTenantContextHolder.clear();
        jdbcTemplate.update("DELETE FROM t_engineer_account_link WHERE sys_user_id = ? OR engineer_id = ?", USER_ID, engineerId);
        jdbcTemplate.update("DELETE FROM t_user_organization WHERE user_id IN (92023, 92024)");
        jdbcTemplate.update("DELETE FROM sys_user WHERE id IN (?, 92023, 92024)", USER_ID);
    }

    @Test
    void 有給全日と半休と時間休の分計算がcalendarの所定時間から導出される() {
        stubApproval(1L);

        LeaveApplyRequest paid = request("有給", LocalDate.of(2026, 8, 3), LocalDate.of(2026, 8, 3), null, null);
        leaveService.apply(paid);
        LeaveRequest paidRow = singleRow();
        assertEquals(480, paidRow.getRequestedMinutes());

        LeaveApplyRequest half = request("半休", LocalDate.of(2026, 8, 4), LocalDate.of(2026, 8, 4), null, null);
        leaveService.apply(half);
        assertEquals(240, singleRow().getRequestedMinutes());

        LeaveApplyRequest hourly = request("時間休", LocalDate.of(2026, 8, 5), LocalDate.of(2026, 8, 5),
                LocalTime.of(10, 0), LocalTime.of(12, 0));
        leaveService.apply(hourly);
        assertEquals(120, singleRow().getRequestedMinutes());
    }

    @Test
    void 開始日が終了日より後は専用エラーになり終了日未入力は同日扱いになる() {
        stubApproval(11L);
        BusinessException reversed = assertThrows(BusinessException.class, () ->
                leaveService.apply(request("有給", LocalDate.of(2026, 8, 5), LocalDate.of(2026, 8, 3), null, null)));
        assertEquals("error.leave.endBeforeStart", reversed.getMessageKey());

        // 時間休で終了日未入力でも時刻検証へ到達する
        BusinessException badTime = assertThrows(BusinessException.class, () ->
                leaveService.apply(request("時間休", LocalDate.of(2026, 8, 3), null,
                        LocalTime.of(15, 0), LocalTime.of(13, 0))));
        assertEquals("error.leave.invalidTime", badTime.getMessageKey());

        // 終了日未入力の時間休は同日申請として成立する
        leaveService.apply(request("時間休", LocalDate.of(2026, 8, 3), null,
                LocalTime.of(10, 0), LocalTime.of(12, 0)));
        LeaveRequest row = singleRow();
        assertEquals(LocalDate.of(2026, 8, 3), row.getEndDate());
        assertEquals(120, row.getRequestedMinutes());

        // 半休の複数日は従来どおり期間エラー
        BusinessException multiDay = assertThrows(BusinessException.class, () ->
                leaveService.apply(request("半休", LocalDate.of(2026, 8, 4), LocalDate.of(2026, 8, 5), null, null)));
        assertEquals("error.leave.invalidPeriod", multiDay.getMessageKey());
    }

    @Test
    void 期間が重複する申請は拒否する() {
        stubApproval(2L);
        leaveService.apply(request("有給", LocalDate.of(2026, 8, 3), LocalDate.of(2026, 8, 4), null, null));

        BusinessException e = assertThrows(BusinessException.class,
                () -> leaveService.apply(request("有給", LocalDate.of(2026, 8, 4), LocalDate.of(2026, 8, 5), null, null)));
        assertEquals("error.leave.overlap", e.getMessageKey());

        leaveService.apply(request("欠勤", LocalDate.of(2026, 8, 10), LocalDate.of(2026, 8, 11), null, null));
    }

    @Test
    void 本システム正モードでは残数不足を拒否し充足していれば通す() {
        when(systemConfigService.getString(eq("leave.balance.source"), any())).thenReturn("internal");
        stubApproval(3L);
        authenticate(92023L, "HR");
        grant(960);
        authenticate(USER_ID, "要員");

        BusinessException insufficient = assertThrows(BusinessException.class,
                () -> leaveService.apply(request("有給", LocalDate.of(2026, 8, 3), LocalDate.of(2026, 8, 5), null, null)));
        assertEquals("error.leave.balanceInsufficient", insufficient.getMessageKey());

        leaveService.apply(request("有給", LocalDate.of(2026, 8, 3), LocalDate.of(2026, 8, 4), null, null));
    }

    @Test
    void 外部正モードでは残数不足でも申請を拒否しない() {
        stubApproval(4L);

        leaveService.apply(request("有給", LocalDate.of(2026, 8, 3), LocalDate.of(2026, 8, 5), null, null));

        authenticate(92023L, "HR");
        List<LeaveBalanceDto> balances = leaveService.balance(engineerId);
        assertEquals("external", balances.get(0).getMode());
    }

    @Test
    void 残数の正が未設定の場合は判定不能として拒否する() {
        when(systemConfigService.getString(eq("leave.balance.source"), any())).thenReturn(null);

        BusinessException e = assertThrows(BusinessException.class,
                () -> leaveService.apply(request("有給", LocalDate.of(2026, 8, 3), LocalDate.of(2026, 8, 3), null, null)));
        assertEquals("error.leave.balanceUnknown", e.getMessageKey());
    }

    @Test
    void 締め済み月と重なる申請は拒否する() {
        jdbcTemplate.update("INSERT INTO t_attendance_month (engineer_id, legal_entity_id, organization_id, work_month, status, version) "
                + "VALUES (?, 70001, ?, '2026-08-01', '締め済', 0)", engineerId, organizationId);

        BusinessException e = assertThrows(BusinessException.class,
                () -> leaveService.apply(request("有給", LocalDate.of(2026, 8, 3), LocalDate.of(2026, 8, 4), null, null)));
        assertEquals("error.leave.closedMonth", e.getMessageKey());
    }

    @Test
    void 全社の月次締め済み月と重なる申請は勤怠月が無くても拒否する() {
        // #741: t_attendance_month に行が無くても、t_monthly_closing が締め済みなら拒否。
        // 他のテストが ensureRow で ('default','2026-08') の未締め行を残している場合があるため、
        // 先に消してから締め済み行を入れる（実行順に依存させない。テストtxのrollbackで元に戻る）。
        jdbcTemplate.update("DELETE FROM t_monthly_closing WHERE tenant_id = 'default' AND work_month = '2026-08'");
        jdbcTemplate.update("INSERT INTO t_monthly_closing (tenant_id, work_month, confirmed_by, confirmed_at, version) "
                + "VALUES ('default', '2026-08', ?, CURRENT_TIMESTAMP, 1)", USER_ID);

        BusinessException e = assertThrows(BusinessException.class,
                () -> leaveService.apply(request("有給", LocalDate.of(2026, 8, 3), LocalDate.of(2026, 8, 3), null, null)));
        assertEquals("error.leave.closedMonth", e.getMessageKey());
        assertEquals(0, leaveRequestMapper.selectCount(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<LeaveRequest>()
                        .eq(LeaveRequest::getEngineerId, engineerId)));
    }

    @Test
    void 取消は承認済みだけが理由必須で申請できる() {
        stubApproval(5L);
        leaveService.apply(request("有給", LocalDate.of(2026, 8, 3), LocalDate.of(2026, 8, 3), null, null));
        LeaveRequest applied = singleRow();

        assertThrows(BusinessException.class, () -> leaveService.cancel(applied.getId(), null));
        assertEquals("error.leave.notApproved",
                assertThrows(BusinessException.class, () -> leaveService.cancel(applied.getId(), "理由")).getMessageKey());

        applied.setStatus("承認済");
        leaveRequestMapper.updateById(applied);
        assertThrows(BusinessException.class, () -> leaveService.cancel(applied.getId(), " "));
        leaveService.cancel(applied.getId(), "承認済の取消理由");
        verify(approvalEngineService, org.mockito.Mockito.times(2)).request(any());
    }

    @Test
    void 付与は管理者とHRだけが行え営業は拒否される() {
        authenticate(92022L, "営業");
        BusinessException denied = assertThrows(BusinessException.class,
                () -> leaveService.grant(grantRequest(240)));
        assertEquals("error.leave.roleDenied", denied.getMessageKey());

        authenticate(92023L, "HR");
        when(systemConfigService.getString(eq("leave.balance.source"), any())).thenReturn("internal");
        leaveService.grant(grantRequest(240));
        assertEquals(240, leaveService.balance(engineerId).get(0).getBalanceMinutes());
    }

    @Test
    void 本人は自分の残数だけを照会でき未紐付けは拒否される() {
        when(systemConfigService.getString(eq("leave.balance.source"), any())).thenReturn("internal");
        authenticate(92023L, "HR");
        leaveService.grant(grantRequest(480));

        authenticate(USER_ID, "要員");
        List<LeaveBalanceDto> mine = leaveService.myBalance();
        assertEquals("有給", mine.get(0).getLeaveType());
        assertEquals(480, mine.get(0).getBalanceMinutes());

        // 要員リンクのない利用者は本人の残数を引けない
        authenticate(92022L, "要員");
        assertEquals(403, assertThrows(BusinessException.class,
                () -> leaveService.myBalance()).getCode());
    }

    @Test
    void 営業は管理一覧へ到達できない() {
        authenticate(92022L, "営業");
        BusinessException e = assertThrows(BusinessException.class,
                () -> leaveService.management("2026-08"));
        assertEquals(403, e.getCode());
    }

    @Test
    void 管理一覧は空月でも承認IDなし申請でも500にしない() {
        authenticate(1L, "管理者");
        assertTrue(leaveService.management("2099-01").isEmpty());

        authenticate(USER_ID, "要員");
        assertTrue(leaveService.mine().isEmpty());
        leaveService.apply(request("有給", LocalDate.of(2026, 8, 3), LocalDate.of(2026, 8, 3), null, null));

        authenticate(1L, "管理者");
        assertTrue(leaveService.management("2026-08").stream()
                .anyMatch(row -> row.getEngineerId() != null && row.getEngineerId() == engineerId));
    }

    @Test
    void HRは担当法人外の要員への付与を拒否し担当内は許可する() {
        long engineerB = engineerInOtherLegalEntity();
        authenticate(92023L, "HR");
        when(systemConfigService.getString(eq("leave.balance.source"), any())).thenReturn("internal");

        LeaveGrantRequest foreign = grantRequest(240);
        foreign.setEngineerId(engineerB);
        BusinessException denied = assertThrows(BusinessException.class,
                () -> leaveService.grant(foreign));
        assertEquals(404, denied.getCode());

        leaveService.grant(grantRequest(240));
        assertEquals(240, leaveService.balance(engineerId).get(0).getBalanceMinutes());
    }

    @Test
    void HRとマネージャーは担当外の要員の残数閲覧を拒否される() {
        long engineerB = engineerInOtherLegalEntity();
        when(systemConfigService.getString(eq("leave.balance.source"), any())).thenReturn("internal");

        authenticate(92023L, "HR");
        assertEquals(404, assertThrows(BusinessException.class,
                () -> leaveService.balance(engineerB)).getCode());
        leaveService.balance(engineerId);

        authenticate(92024L, "マネージャー");
        assertEquals(404, assertThrows(BusinessException.class,
                () -> leaveService.balance(engineerB)).getCode());
        leaveService.balance(engineerId);
    }

    @Test
    void 外部正モードでは台帳への付与を拒否する() {
        authenticate(92023L, "HR");

        BusinessException e = assertThrows(BusinessException.class,
                () -> leaveService.grant(grantRequest(240)));
        assertEquals("error.leave.grantExternalDisabled", e.getMessageKey());
    }

    @Test
    void 差戻し状態の申請は再提出でengineへ委譲する() {
        stubApproval(7L);
        leaveService.apply(request("有給", LocalDate.of(2026, 8, 3), LocalDate.of(2026, 8, 3), null, null));
        LeaveRequest applied = singleRow();

        jdbcTemplate.update("INSERT INTO t_approval_request (request_type, target_type, target_id, target_version, "
                + "applicant_id, payload_json, route_snapshot_json, status) "
                + "VALUES ('leave.request', 'LEAVE_REQUEST', ?, 0, ?, '{}', '{}', 'returned')",
                applied.getId(), USER_ID);
        long approvalId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_approval_request WHERE target_id = ? AND status = 'returned'",
                Long.class, applied.getId());
        leaveRequestMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<LeaveRequest>()
                .set(LeaveRequest::getApprovalRequestId, approvalId)
                .eq(LeaveRequest::getId, applied.getId()));

        leaveService.resubmit(applied.getId());
        verify(approvalEngineService).resubmit(eq(approvalId), eq(USER_ID), any(), any(), any());

        BusinessException notReturned = assertThrows(BusinessException.class,
                () -> leaveService.resubmit(applied.getId() + 999));
        assertEquals("error.leave.notFound", notReturned.getMessageKey());
    }

    @Test
    void 申請中の休暇は本人が取り下げでき承認済と他人は拒否される() {
        stubApproval(21L);
        leaveService.apply(request("有給", LocalDate.of(2026, 8, 3), LocalDate.of(2026, 8, 3), null, null));
        LeaveRequest applied = singleRow();
        jdbcTemplate.update("INSERT INTO t_approval_request (tenant_id, request_type, target_type, target_id, target_version, "
                + "applicant_id, payload_json, route_snapshot_json, status) "
                + "VALUES ('default', 'leave.request', 'LEAVE_REQUEST', ?, 0, ?, '{}', '{}', 'in_review')",
                applied.getId(), USER_ID);
        long approvalId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_approval_request WHERE target_id = ? AND status = 'in_review'",
                Long.class, applied.getId());
        leaveRequestMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<LeaveRequest>()
                .set(LeaveRequest::getApprovalRequestId, approvalId)
                .eq(LeaveRequest::getId, applied.getId()));
        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId("default");
        try {
            leaveService.withdraw(applied.getId(), "予定変更のため");
            verify(approvalEngineService).withdraw(eq(approvalId), eq(USER_ID), eq("予定変更のため"));

            // 承認済は取下げできず取消申請の経路を使う
            LeaveRequest approved = singleRow();
            approved.setStatus("承認済");
            leaveRequestMapper.updateById(approved);
            assertEquals("error.leave.notWithdrawable", assertThrows(BusinessException.class,
                    () -> leaveService.withdraw(applied.getId(), null)).getMessageKey());

            // 他人（未紐付け）は取下げ・取消・再提出・修正ができず、無い番号と同じ応答になる（#1871）
            authenticate(92022L, "要員");
            for (Long id : List.of(applied.getId(), applied.getId() + 999)) {
                for (org.junit.jupiter.api.function.Executable action
                        : List.<org.junit.jupiter.api.function.Executable>of(
                                () -> leaveService.withdraw(id, null), () -> leaveService.cancel(id, "理由"),
                                () -> leaveService.resubmit(id), () -> leaveService.updateReturned(id, null))) {
                    BusinessException denied = assertThrows(BusinessException.class, action);
                    assertEquals(404, denied.getCode());
                    assertEquals("error.leave.notFound", denied.getMessageKey());
                }
            }
        } finally {
            com.ses.service.accounting.AccountingTenantContextHolder.setTenantId(null);
        }
    }

    @Test
    void カレンダー未定義の日は休日扱いにせず未確定で拒否する() {
        // #639: 2026-08-06は定義行が無い。以前は0分になり「休日に当たる期間のみ」と出ていた。
        BusinessException unknown = assertThrows(BusinessException.class,
                () -> leaveService.apply(request("有給", LocalDate.of(2026, 8, 6), LocalDate.of(2026, 8, 6), null, null)));
        assertEquals("error.attendance.calendarDayUnknown", unknown.getMessageKey());

        // 定義済みの休日だけの申請は従来どおり0分で拒否する。
        jdbcTemplate.update("INSERT INTO m_work_calendar_day (calendar_id, calendar_date, day_type, scheduled_minutes) "
                + "VALUES (?, '2026-08-07', '所定休日', NULL)", calendarId);
        assertEquals("error.leave.zeroMinutes", assertThrows(BusinessException.class,
                () -> leaveService.apply(request("有給", LocalDate.of(2026, 8, 7), LocalDate.of(2026, 8, 7), null, null)))
                .getMessageKey());
    }

    @Test
    void 申請中の分を引いて残数を判定し却下された分は引かない() {
        // #644: 残数960分に480分申請中の状態で、さらに960分は申請できない。
        when(systemConfigService.getString(eq("leave.balance.source"), any())).thenReturn("internal");
        stubApproval(987654301L);
        authenticate(92023L, "HR");
        grant(960);
        authenticate(USER_ID, "要員");
        leaveService.apply(request("有給", LocalDate.of(2026, 8, 3), LocalDate.of(2026, 8, 3), null, null));
        LeaveRequest first = singleRow();

        LeaveBalanceDto balance = leaveService.myBalance().get(0);
        assertEquals(960, balance.getBalanceMinutes());
        assertEquals(480, balance.getPendingMinutes());

        assertEquals("error.leave.balanceInsufficient", assertThrows(BusinessException.class,
                () -> leaveService.apply(request("有給", LocalDate.of(2026, 8, 10), LocalDate.of(2026, 8, 11), null, null)))
                .getMessageKey());

        // 却下（承認の行だけ終端）になった分は申請中に数えず、同じ960分が申請できる。
        long approvalId = insertApproval("leave.request", first.getId(), "rejected");
        leaveRequestMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<LeaveRequest>()
                .set(LeaveRequest::getApprovalRequestId, approvalId)
                .eq(LeaveRequest::getId, first.getId()));
        assertEquals(0, leaveService.myBalance().get(0).getPendingMinutes());
        leaveService.apply(request("有給", LocalDate.of(2026, 8, 10), LocalDate.of(2026, 8, 11), null, null));
    }

    @Test
    void 取消申請中は一覧に出て二重の取消申請を拒否する() {
        // #646: 取消申請を出しても一覧が承認済のままで、何度でも「成功」になっていた。
        leaveService.apply(request("有給", LocalDate.of(2026, 8, 3), LocalDate.of(2026, 8, 3), null, null));
        LeaveRequest approved = singleRow();
        approved.setStatus("承認済");
        leaveRequestMapper.updateById(approved);
        long cancelId = insertApproval("leave.cancel", approved.getId(), "in_review");

        assertEquals("in_review", leaveService.mine().get(0).getCancelApprovalStatus());
        BusinessException again = assertThrows(BusinessException.class,
                () -> leaveService.cancel(approved.getId(), "もう一度"));
        assertEquals(409, again.getCode());
        assertEquals("error.leave.cancelAlreadyRequested", again.getMessageKey());

        // 取消が却下されたら出し直せる（申請1回＋取消1回だけengineへ行く）。
        jdbcTemplate.update("UPDATE t_approval_request SET status = 'rejected' WHERE id = ?", cancelId);
        leaveService.cancel(approved.getId(), "出し直し");
        verify(approvalEngineService, org.mockito.Mockito.times(2)).request(any());
    }

    @Test
    void 半休と時間休は有給残数から引かれる() {
        // #1133: 有給9日分（4320分）あれば半休240分・時間休120分が申請でき、
        // 残数表示は有給の1行にまとまり申請中360分になる。
        when(systemConfigService.getString(eq("leave.balance.source"), any())).thenReturn("internal");
        stubApproval(1133L);
        authenticate(92023L, "HR");
        grant(4320);
        authenticate(USER_ID, "要員");

        leaveService.apply(request("半休", LocalDate.of(2026, 8, 3), LocalDate.of(2026, 8, 3), null, null));
        leaveService.apply(request("時間休", LocalDate.of(2026, 8, 4), LocalDate.of(2026, 8, 4),
                LocalTime.of(15, 0), LocalTime.of(17, 0)));

        List<LeaveBalanceDto> balances = leaveService.myBalance();
        assertEquals(1, balances.stream().filter(b -> "有給".equals(b.getLeaveType())).count());
        assertEquals(0, balances.stream()
                .filter(b -> "半休".equals(b.getLeaveType()) || "時間休".equals(b.getLeaveType())).count());
        LeaveBalanceDto paid = balances.stream()
                .filter(b -> "有給".equals(b.getLeaveType())).findFirst().orElseThrow();
        assertEquals(4320, paid.getBalanceMinutes());
        assertEquals(360, paid.getPendingMinutes());
    }

    @Test
    void 出勤記録がある日の全日休暇と勤怠承認済の月の休暇は申請できない() {
        // #1134: 出勤記録のある日（8/3）の有給全日は止まり、半休は両立し得るため通る。
        stubApproval(1134L);
        jdbcTemplate.update("INSERT INTO t_employee_attendance (engineer_id, legal_entity_id, organization_id, "
                        + "work_date, clock_in, clock_out, regular_minutes) VALUES (?, 70001, ?, '2026-08-03', "
                        + "'09:00', '21:00', 660)", engineerId, organizationId);
        assertEquals("error.leave.attendanceRecordExists", assertThrows(BusinessException.class,
                () -> leaveService.apply(request("有給", LocalDate.of(2026, 8, 3),
                        LocalDate.of(2026, 8, 3), null, null))).getMessageKey());
        // 時間休も出退勤と重なれば止まる。
        assertEquals("error.leave.attendanceRecordExists", assertThrows(BusinessException.class,
                () -> leaveService.apply(request("時間休", LocalDate.of(2026, 8, 3),
                        LocalDate.of(2026, 8, 3), LocalTime.of(15, 0), LocalTime.of(17, 0)))).getMessageKey());
        leaveService.apply(request("半休", LocalDate.of(2026, 8, 3), LocalDate.of(2026, 8, 3), null, null));

        // 勤怠が承認済の月は取得形態によらず止まる。
        jdbcTemplate.update("INSERT INTO t_attendance_month (engineer_id, legal_entity_id, organization_id, "
                        + "work_month, status, leave_minutes) VALUES (?, 70001, ?, '2026-08-01', '承認済', 480)",
                engineerId, organizationId);
        assertEquals("error.leave.attendanceMonthApproved", assertThrows(BusinessException.class,
                () -> leaveService.apply(request("半休", LocalDate.of(2026, 8, 4),
                        LocalDate.of(2026, 8, 4), null, null))).getMessageKey());
        // 申請済みの半休は一覧で競合として見える。
        assertTrue(leaveService.mine().stream().anyMatch(dto -> dto.isAttendanceConflict()));
    }

    private long insertApproval(String requestType, long targetId, String status) {
        jdbcTemplate.update("INSERT INTO t_approval_request (tenant_id, request_type, target_type, target_id, "
                        + "target_version, applicant_id, payload_json, route_snapshot_json, status) "
                        + "VALUES ('default', ?, 'LEAVE_REQUEST', ?, 0, ?, '{}', '{}', ?)",
                requestType, targetId, USER_ID, status);
        return jdbcTemplate.queryForObject(
                "SELECT MAX(id) FROM t_approval_request WHERE request_type = ? AND target_id = ?",
                Long.class, requestType, targetId);
    }

    private long engineerInOtherLegalEntity() {
        String orgCode = "T071orgB-" + System.nanoTime();
        jdbcTemplate.update("INSERT INTO m_organization_unit (tenant_id, legal_entity_id, code, name, type, valid_from, status) "
                + "VALUES (1, 70002, ?, ?, '部門', '2026-01-01', '有効')", orgCode, orgCode);
        long orgB = jdbcTemplate.queryForObject("SELECT id FROM m_organization_unit WHERE code = ?", Long.class, orgCode);
        String engineerName = "T071engineerB-" + System.nanoTime();
        jdbcTemplate.update("INSERT INTO t_engineer (tenant_id, full_name, employment_type, status, organization_id) VALUES ('default', ?, '正社員', 'Bench', ?)",
                engineerName, orgB);
        return jdbcTemplate.queryForObject("SELECT id FROM t_engineer WHERE full_name = ?", Long.class, engineerName);
    }

    private void stubApproval(long id) {
        com.ses.entity.ApprovalRequest approval = new com.ses.entity.ApprovalRequest();
        approval.setId(id);
        when(approvalEngineService.request(any())).thenReturn(approval);
    }

    private void grant(int minutes) {
        leaveService.grant(grantRequest(minutes));
    }

    private LeaveGrantRequest grantRequest(int minutes) {
        LeaveGrantRequest grant = new LeaveGrantRequest();
        grant.setEngineerId(engineerId);
        grant.setLeaveType("有給");
        grant.setAmountMinutes(minutes);
        grant.setEntryDate(LocalDate.of(2026, 4, 1));
        return grant;
    }

    private LeaveApplyRequest request(String type, LocalDate start, LocalDate end, LocalTime startTime, LocalTime endTime) {
        LeaveApplyRequest request = new LeaveApplyRequest();
        request.setLeaveType(type);
        request.setStartDate(start);
        request.setEndDate(end);
        request.setStartTime(startTime);
        request.setEndTime(endTime);
        return request;
    }

    private LeaveRequest singleRow() {
        List<LeaveRequest> rows = leaveRequestMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<LeaveRequest>()
                        .eq(LeaveRequest::getEngineerId, engineerId)
                        .orderByDesc(LeaveRequest::getId));
        assertTrue(!rows.isEmpty(), "申請行が存在するはず");
        return rows.get(0);
    }

    private void authenticate(long userId, String role) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(String.valueOf(userId), "n/a",
                        List.of(new SimpleGrantedAuthority("ROLE_" + role))));
    }

    @Test
    void 同じ日の午前半休と午後の時間休は時刻が重ならなければ取れる() {
        LocalDate day = LocalDate.of(2026, 8, 5);
        leaveService.apply(request("半休", day, day, LocalTime.of(9, 0), LocalTime.of(13, 0)));
        leaveService.apply(request("時間休", day, day, LocalTime.of(15, 0), LocalTime.of(17, 0)));
        BusinessException ex = assertThrows(BusinessException.class, () -> leaveService.apply(
                request("時間休", day, day, LocalTime.of(12, 0), LocalTime.of(14, 0))));
        assertEquals("error.leave.overlap", ex.getMessageKey());
    }
}
