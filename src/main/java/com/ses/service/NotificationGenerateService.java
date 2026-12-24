package com.ses.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.ses.common.constant.NotificationLinks;
import com.ses.common.constant.StatusConstants;
import com.ses.entity.Contract;
import com.ses.entity.Customer;
import com.ses.entity.Engineer;
import com.ses.entity.Project;
import com.ses.entity.Proposal;
import com.ses.entity.SalesActivity;
import com.ses.entity.SysUser;
import com.ses.entity.Invoice;
import com.ses.entity.EngineerAccountLink;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.mapper.ProposalMapper;
import com.ses.mapper.SalesActivityMapper;
import com.ses.mapper.InvoiceMapper;
import com.ses.mapper.EngineerSalesMapper;
import com.ses.mapper.EngineerFollowupMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.WorkRecordMapper;
import com.ses.mapper.EngineerAccountLinkMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.dto.WorkRecordGridDto;
import com.ses.entity.EngineerSales;
import com.ses.entity.EngineerFollowup;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class NotificationGenerateService {

    private final ContractMapper contractMapper;
    private final EngineerMapper engineerMapper;
    private final ProposalMapper proposalMapper;
    private final ProjectMapper projectMapper;
    private final SalesActivityMapper salesActivityMapper;
    private final CustomerMapper customerMapper;
    private final InvoiceMapper invoiceMapper;
    private final EngineerSalesMapper engineerSalesMapper;
    private final EngineerFollowupMapper engineerFollowupMapper;
    private final SysUserMapper sysUserMapper;
    private final WorkRecordMapper workRecordMapper;
    private final EngineerAccountLinkMapper engineerAccountLinkMapper;
    private final com.ses.service.billing.CashFlowForecastService cashFlowForecastService;
    private final NotificationService notificationService;
    private final com.ses.mapper.SalesOrderMapper salesOrderMapper;
    private final com.ses.mapper.SalesOrderLineMapper salesOrderLineMapper;
    private final com.ses.mapper.AcceptanceMapper acceptanceMapper;
    private final com.ses.mapper.UserOrganizationMapper userOrganizationMapper;
    private final com.ses.mapper.EngineerAccountingHistoryMapper engineerAccountingHistoryMapper;
    private final SystemConfigService systemConfigService;
    private final com.ses.service.attendance.AttendanceDiscrepancyService attendanceDiscrepancyService;

    /** 労使協定の期限通知（#1026）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private LaborAgreementService laborAgreementService;

    /** マージン率等の未確定通知（#1027）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private DispatchMarginService dispatchMarginService;

    /** 事業報告書など年3報告の期限通知（#1028）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private DispatchAnnualReportService dispatchAnnualReportService;

    public void generateAll() {
        // 通知生成はHTTP主体の暗黙tenantにも、無指定のdefaultにも依存しない。
        tenant();
        contractEnding();
        proposalStale();
        benchLong();
        projectUrgent();
        followUpDue();
        invoiceOverdue();
        followupOverdue();
        cashflowAlert();
        attendanceUnsubmitted();
        orderReceiptPending();
        orderAckPending();
        acceptanceUnsubmitted();
        acceptanceOverdue();
        acceptanceRejected();
        attendanceDiscrepancyWarning();
        laborAgreementExpiry();
        dispatchMarginUnconfirmed();
        dispatchReportDeadlines();
    }

    /**
     * 労使協定の有効期間が終わる90・60・30日前にHRへ通知する（#1026）。
     * 重複防止は協定・段階・末日を含むdedupe keyで行う。
     */
    public void laborAgreementExpiry() {
        if (laborAgreementService == null) {
            return;
        }
        try {
            laborAgreementService.notifyExpiringAgreements(LocalDate.now());
        } catch (Exception e) {
            log.warn("労使協定の期限通知の生成に失敗しました: {}", e.getMessage());
        }
    }

    /**
     * マージン率等の情報提供が事業年度終了から設定月数を過ぎても未確定ならHRへ通知する（#1027）。
     * 重複防止は事業所・年度を含むdedupe keyで行う。
     */
    public void dispatchMarginUnconfirmed() {
        if (dispatchMarginService == null) {
            return;
        }
        try {
            dispatchMarginService.notifyOverdueUnconfirmed();
        } catch (Exception e) {
            log.warn("マージン率等の未確定通知の生成に失敗しました: {}", e.getMessage());
        }
    }

    /**
     * 年3報告（様式第11号・第12号・第12号-2）の期限の60・30・7日前に
     * 管理者とHRへ通知する（#1028）。提出済みは止まる。
     * 重複防止は事業所・報告・年度・段階を含むdedupe keyで行う。
     */
    public void dispatchReportDeadlines() {
        if (dispatchAnnualReportService == null) {
            return;
        }
        try {
            dispatchAnnualReportService.notifyReportDeadlines();
        } catch (Exception e) {
            log.warn("事業報告の期限通知の生成に失敗しました: {}", e.getMessage());
        }
    }

    /**
     * T073/B2: 客先工数差異が閾値超過かつ未確認の要員を管理者/HRへ通知する。
     *
     * <p>scheduler principal（全件）として日次バッチから呼ぶ。dedupe key =
     * {@code ATT_DISCREPANCY:{engineerId}:{workMonth}} で冪等（確認されるまで再通知しない）。</p>
     */
    public void attendanceDiscrepancyWarning() {
        String tenantId = tenant();
        try {
            YearMonth target = YearMonth.now().minusMonths(1);
            var pending = attendanceDiscrepancyService.pendingWarnings(target.toString());
            if (pending == null || pending.getItems() == null || pending.getItems().isEmpty()) {
                return;
            }
            List<SysUser> recipients = sysUserMapper.selectList(new LambdaQueryWrapper<SysUser>()
                    .in(SysUser::getRole, "管理者", "HR")
                    .eq(SysUser::getTenantId, tenantId)
                    .eq(SysUser::getStatus, 1));
            for (var item : pending.getItems()) {
                String dedupeKey = "ATT_DISCREPANCY:" + item.getEngineerId() + ":" + target;
                String message = "[\"notification.msg.ATT_DISCREPANCY\", \"" + item.getEngineerName() + "\", \""
                        + target + "\", \"" + item.getDiffMinutes() + "\"]";
                for (SysUser user : recipients) {
                    notificationService.publishToUser(user.getId(), "ATT_DISCREPANCY",
                            "客先工数差異の確認依頼", message, NotificationLinks.attendance(target.toString(), item.getEngineerId()),
                            dedupeKey, "work-record");
                }
            }
        } catch (Exception e) {
            log.warn("客先工数差異の通知生成に失敗しました: {}", e.getMessage());
        }
    }

    /**
     * トラックA2: 対象月の勤怠が未提出の要員本人へリマインドする。
     *
     * <p>対象抽出は既存の勤怠グリッド（{@link WorkRecordMapper#selectMonthlyGrid}）と同一条件
     * （契約期間内・status が 稼動中/終了）に揃える。LEFT JOIN のため勤怠レコードが存在しない
     * 契約も status=null の行として返ってくるので、これも未提出として扱う。
     *
     * <p>締め日（{@code attendance.submission-closing-day}、コード既定値のみで migration は
     * 作らない）を過ぎた分は本タスクの対象外（本人への事前リマインドのみに縮小）。
     *
     * <p>宛先は要員本人のみ。要員↔アカウント未紐付けは他要員への漏洩防止のため全体配信へ
     * フォールバックせず、warnログに留める（{@code WorkRecordServiceImpl} の差戻し通知と同じ方針）。
     *
     * <p>冪等性: dedupe_key = ATTENDANCE_UNSUBMITTED:{contractId}:{workMonth}
     * （対象月が変わらない限り一度だけ発行し、提出されればグリッドから外れて再発行されない）。
     */
    public void attendanceUnsubmitted() {
        String tenantId = tenant();
        int closingDay = systemConfigService.getInt("attendance.submission-closing-day", 5);
        LocalDate today = LocalDate.now();
        if (today.getDayOfMonth() > closingDay) {
            return;
        }

        YearMonth targetMonth = YearMonth.from(today).minusMonths(1);
        String workMonth = targetMonth.toString();
        String monthEnd = targetMonth.atEndOfMonth().toString();
        List<WorkRecordGridDto> rows = workRecordMapper.selectMonthlyGrid(workMonth, monthEnd, tenantId);
        for (WorkRecordGridDto row : rows) {
            if (isSubmitted(row.getStatus())) {
                continue;
            }
            Contract contract = contractMapper.selectByIdForTenant(row.getContractId(), tenantId);
            if (contract == null || contract.getEngineerId() == null) {
                continue;
            }
            EngineerAccountLink link = engineerAccountLinkMapper.selectByEngineerIdAndTenant(
                    contract.getEngineerId(), tenantId);
            if (link == null || link.getSysUserId() == null) {
                log.warn("勤怠未提出リマインドの宛先要員アカウントが解決できません: contractId={}, engineerId={}",
                        row.getContractId(), contract.getEngineerId());
                continue;
            }
            String dedupeKey = "ATTENDANCE_UNSUBMITTED:" + row.getContractId() + ":" + workMonth;
            String message = "[\"notification.msg.ATTENDANCE_UNSUBMITTED\", \"" + workMonth + "\"]";
            // menuKeyを明示指定する。省略するとNotificationServiceImpl.menuKeyForTypeが未知の
            // typeをnullへ解決し、n.menu_key IS NULLの通知は非管理者から不可視になる
            // （NotificationMapperの可視性条件）。TIMESHEET_REJECTEDと同じ"my-timesheet"を使う。
            notificationService.publishToUser(link.getSysUserId(), "ATTENDANCE_UNSUBMITTED", "勤怠未提出のお知らせ",
                    message, NotificationLinks.myTimesheet(workMonth), dedupeKey, "my-timesheet");
        }
    }

    private boolean isSubmitted(String status) {
        return "提出済".equals(status) || "確定".equals(status);
    }

    /**
     * FR-05: 資金繰り予測で残高が警戒ラインを割り込む月を管理者・マネージャーへ通知する。
     *
     * <p>以前は {@code CashFlowForecastService.forecast()} の内部（＝ダッシュボード参照時）で
     * 発行していたが、GETが通知を書き込む副作用を持つのは望ましくなく、誰も画面を開かない日は
     * 警告が出ないという抜けもあった。他の通知と同じく日次バッチで発行する。
     * 冪等性: dedupe_key = CASHFLOW_ALERT:{yyyy-MM}
     */
    public void cashflowAlert() {
        String tenantId = tenant();
        int months = systemConfigService.getInt("cashflow.alert-months", 6);
        java.math.BigDecimal threshold = systemConfigService.getDecimal("cashflow.alert-threshold", java.math.BigDecimal.ZERO);

        com.ses.dto.billing.CashFlowForecastDto forecast =
                cashFlowForecastService.forecast(YearMonth.now(), Math.max(1, months), null);
        if (forecast == null || forecast.getMonths() == null) {
            return;
        }

        List<SysUser> recipients = null;
        for (com.ses.dto.billing.CashFlowForecastDto.CashFlowMonthDto m : forecast.getMonths()) {
            if (m.getBalance() == null || m.getBalance().compareTo(threshold) >= 0) {
                continue;
            }
            if (recipients == null) {
                recipients = sysUserMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .in(SysUser::getRole, StatusConstants.ROLE_ADMIN, StatusConstants.ROLE_MANAGER)
                        .eq(SysUser::getTenantId, tenantId)
                        .eq(SysUser::getStatus, 1));
            }
            String dedupeKey = "CASHFLOW_ALERT:" + m.getMonth();
            String message = "[\"dashboard.msg.cashflowAlert\", \"" + m.getMonth() + "\", \""
                    + m.getBalance().toPlainString() + "\"]";
            for (SysUser user : recipients) {
                notificationService.publishToUser(user.getId(), "CASHFLOW_ALERT", "資金ショート警告",
                        message, NotificationLinks.DASHBOARD, dedupeKey);
            }
        }
    }

    /**
     * 支払期限を超過した未入金請求書を通知する。
     * 冪等性: dedupe_key = INVOICE_OVERDUE:{invoiceId}:{today}
     * （取消済み請求書は MyBatis-Plus の論理削除フィルタで自動除外される）
     */
    public void invoiceOverdue() {
        LocalDate today = LocalDate.now();
        QueryWrapper<Invoice> qw = new QueryWrapper<>();
        qw.in("status", "送付済", "一部入金", "一部返還")
          .isNotNull("due_date")
          .lt("due_date", today)
          // 返還請求書は期限超過通知の対象にしない（旧行はinvoice_typeがNULL）。
          .and(w -> w.isNull("invoice_type").or().ne("invoice_type", "RETURN"));
        List<Invoice> invoices = invoiceMapper.selectList(qw);
        for (Invoice inv : invoices) {
            String customerName = getCustomerName(inv.getCustomerId());
            long days = ChronoUnit.DAYS.between(inv.getDueDate(), today);
            String dedupeKey = "INVOICE_OVERDUE:" + inv.getId() + ":" + today;
            String message = "[\"notification.msg.INVOICE_OVERDUE\", \"" + inv.getInvoiceNo() + "\", \"" + customerName + "\", \"" + days + "日\"]";
            for (Long organizationId : invoiceMapper.selectOrganizationIdsByInvoiceId(inv.getId(), today)) {
                notificationService.publishToOrganization(organizationId, "INVOICE_OVERDUE", "支払期限超過",
                        message, NotificationLinks.invoice(inv.getId()), dedupeKey + "#o" + organizationId);
            }
        }
    }

    // テスト可視性のためパッケージプライベート（S4 検証用）。外部からは generateAll 経由で呼ばれる。
    void contractEnding() {
        int days = systemConfigService.getInt("notice.contract-end-days", 30);
        LocalDate today = LocalDate.now();
        String tenantId = tenant();
        List<Contract> contracts = contractMapper.selectEndingForTenant(today, today.plusDays(days), tenantId);

        // 自動更新ドラフト生成済み(renewed_from_contract_id = 当該契約ID)の契約は更新手続きが
        // 進行中のため通知しない。判定基準は ContractRenewalServiceImpl.hasExistingDraft と同一。
        Set<Long> renewedFromIds = new java.util.HashSet<>(contractMapper.selectRenewedOriginalIdsForTenant(tenantId));
        contracts = contracts.stream()
                .filter(c -> !renewedFromIds.contains(c.getId()))
                .collect(Collectors.toList());

        Set<Long> resignedIds = resignedEngineerIds(contracts.stream().map(Contract::getEngineerId).toList());
        for (Contract c : contracts) {
            if (resignedIds.contains(c.getEngineerId())) continue;
            String name = getEngineerName(c.getEngineerId());
            String dedupeKey = "CONTRACT_END:" + c.getId() + ":" + c.getEndDate().toString();
            String message = "[\"notification.msg.CONTRACT_END\", \"" + name + "\", \"" + days + "\", \"" + c.getEndDate() + "\"]";
            notificationService.publishToUser(c.getSalesUserId(), "CONTRACT_END", "稼動終了間近", message, NotificationLinks.contract(c.getId()), dedupeKey);
        }
    }

    private void proposalStale() {
        int days = systemConfigService.getInt("notice.proposal-stale-days", 7);
        LocalDate threshold = LocalDate.now().minusDays(days);
        QueryWrapper<Proposal> qw = new QueryWrapper<>();
        qw.in("status", "書類選考中", "一次面接", "二次面接", "結果待ち")
          .le("updated_at", threshold.atStartOfDay());
        List<Proposal> proposals = proposalMapper.selectList(qw);
        Set<Long> resignedIds = resignedEngineerIds(proposals.stream().map(Proposal::getEngineerId).toList());
        for (Proposal p : proposals) {
            if (resignedIds.contains(p.getEngineerId())) continue;
            String dedupeKey = "PROPOSAL_STALE:" + p.getId() + ":" + todayString();
            String message = "[\"notification.msg.PROPOSAL_STALE\", \"" + p.getId() + "\", \"" + days + "\", \"" + p.getStatus() + "\"]";
            notificationService.publishToUser(p.getProposedBy(), "PROPOSAL_STALE", "提案ステータス停滞", message, NotificationLinks.proposal(p.getId()), dedupeKey);
        }
    }

    private void benchLong() {
        int days = systemConfigService.getInt("notice.bench-warn-days", 30);
        QueryWrapper<Engineer> qw = new QueryWrapper<>();
        qw.eq("status", "Bench").isNull("resigned_at");
        List<Engineer> engineers = engineerMapper.selectList(qw);
        for (Engineer e : engineers) {
            // Find latest contract end_date or created_at
            QueryWrapper<Contract> cQw = new QueryWrapper<>();
            cQw.eq("engineer_id", e.getId()).orderByDesc("end_date").last("LIMIT 1");
            Contract lastContract = contractMapper.selectLatestByEngineerForTenant(e.getId(), tenant());
            LocalDate dateToCheck = (lastContract != null && lastContract.getEndDate() != null) ? lastContract.getEndDate() : (e.getCreatedAt() != null ? e.getCreatedAt().toLocalDate() : null);
            if (dateToCheck != null && dateToCheck.plusDays(days).isBefore(LocalDate.now())) {
                String name = getEngineerName(e.getId());
                String dedupeKey = "BENCH_LONG:" + e.getId() + ":" + LocalDate.now().getYear() + "-" + LocalDate.now().getMonthValue();
                String message = "[\"notification.msg.BENCH_LONG\", \"" + name + "\", \"" + days + "\"]";
                // 待機警告は現任の主担当営業へ個別配信する（全体通知にしない / R3R-33）。
                Long primarySalesUserId = resolvePrimarySalesUserId(e.getId());
                notificationService.publishToUser(primarySalesUserId, "BENCH_LONG", "待機期間警告", message,
                        NotificationLinks.engineerDetail(e.getId()), dedupeKey);
            }
        }
    }

    private void projectUrgent() {
        QueryWrapper<Project> qw = new QueryWrapper<>();
        qw.eq("priority", "急募").eq("status", "募集中");
        List<Project> projects = projectMapper.selectList(qw);
        for (Project p : projects) {
            String dedupeKey = "PROJECT_URGENT:" + p.getId() + ":" + todayString();
            String message = "[\"notification.msg.PROJECT_URGENT\", \"" + p.getProjectName() + "\"]";
            for (Long organizationId : contractMapper.selectOrganizationIdsByProjectId(p.getId(), LocalDate.now(),
                    com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext())) {
                notificationService.publishToOrganization(organizationId, "PROJECT_URGENT", "急募案件",
                        message, NotificationLinks.project(p.getId()), dedupeKey + "#o" + organizationId);
            }
        }
    }

    /** 要員の現任主担当営業のユーザーIDを解決する（未割当は null=全体通知フォールバック）。 */
    private Long resolvePrimarySalesUserId(Long engineerId) {
        EngineerSales primary = engineerSalesMapper.selectOne(new QueryWrapper<EngineerSales>()
                .eq("engineer_id", engineerId)
                .eq("primary_flag", 1)
                .isNull("released_at")
                .last("LIMIT 1"));
        return primary == null ? null : primary.getSalesUserId();
    }

    /**
     * 退社済み要員への・退社済み要員についての業務通知は生成しない（#697）。
     * 対象の要員IDをまとめて1回で引き、行ごとの selectById（N+1）にしない。
     */
    private Set<Long> resignedEngineerIds(java.util.Collection<Long> engineerIds) {
        List<Long> ids = engineerIds.stream().filter(java.util.Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) return Set.of();
        return engineerMapper.selectBatchIds(ids).stream()
                .filter(Engineer::isResigned)
                .map(Engineer::getId)
                .collect(Collectors.toSet());
    }

    private String getEngineerName(Long engineerId) {
        Engineer eng = engineerMapper.selectById(engineerId);
        if (eng == null) return "不明";
        return (eng.getInitialName() != null && !eng.getInitialName().isEmpty()) ? eng.getInitialName() : eng.getFullName();
    }

    /**
     * タスク5: 期限到来の未完了フォローアップ活動を通知する（P6連携）
     * 冪等性: dedupe_key = FOLLOW_UP:{activityId}:{nextActionDate}
     */
    public void followUpDue() {
        LocalDate today = LocalDate.now();
        QueryWrapper<SalesActivity> qw = new QueryWrapper<>();
        qw.le("next_action_date", today)
          .eq("completed_flag", 0)
          .eq("deleted_flag", 0);
        List<SalesActivity> activities = salesActivityMapper.selectList(qw);
        for (SalesActivity a : activities) {
            String customerName = getCustomerName(a.getCustomerId());
            String dedupeKey = "FOLLOW_UP:" + a.getId() + ":" + a.getNextActionDate();
            String title = "【フォロー】" + customerName;
            String message = a.getTitle();
            String linkUrl = NotificationLinks.customer(a.getCustomerId());
            Long recipientUserId = a.getAssigneeUserId() != null ? a.getAssigneeUserId() : a.getCreatedBy();
            if (recipientUserId != null) {
                notificationService.publishToUser(recipientUserId, "FOLLOW_UP", title, message, linkUrl, dedupeKey);
            }
        }
    }

    /**
     * FR-11: 次回フォロー予定日(next_date)を超過した要員フォローを担当営業へ通知する。
     * 要員ごとに最新のフォロー記録（followup_date降順）のnext_dateのみを見る
     * （その後に新しいフォローが登録されていれば期日超過とは扱わない）。
     * 冪等性: dedupe_key = FOLLOWUP_OVERDUE:{engineerId}:{nextDate}
     */
    public void followupOverdue() {
        LocalDate today = LocalDate.now();
        QueryWrapper<EngineerFollowup> qw = new QueryWrapper<>();
        qw.isNotNull("next_date").orderByDesc("followup_date", "id");
        List<EngineerFollowup> all = engineerFollowupMapper.selectList(qw);
        java.util.Map<Long, EngineerFollowup> latestByEngineer = new java.util.LinkedHashMap<>();
        for (EngineerFollowup f : all) {
            latestByEngineer.putIfAbsent(f.getEngineerId(), f);
        }
        Set<Long> resignedIds = resignedEngineerIds(
                latestByEngineer.values().stream().map(EngineerFollowup::getEngineerId).toList());
        for (EngineerFollowup f : latestByEngineer.values()) {
            if (resignedIds.contains(f.getEngineerId())) continue;
            if (f.getNextDate() != null && f.getNextDate().isBefore(today)) {
                String name = getEngineerName(f.getEngineerId());
                String dedupeKey = "FOLLOWUP_OVERDUE:" + f.getEngineerId() + ":" + f.getNextDate();
                String message = "[\"notification.msg.FOLLOWUP_OVERDUE\", \"" + name + "\"]";
                Long primarySalesUserId = resolvePrimarySalesUserId(f.getEngineerId());
                notificationService.publishToUser(primarySalesUserId, "FOLLOWUP_OVERDUE", "フォロー期日超過", message,
                        NotificationLinks.engineerDetail(f.getEngineerId()), dedupeKey);
            }
        }
    }

    private String getCustomerName(Long customerId) {
        if (customerId == null) return "不明";
        Customer customer = customerMapper.selectById(customerId);
        return customer != null ? customer.getCompanyName() : "不明";
    }

    private String todayString() {
        return LocalDate.now().toString();
    }

    /**
     * 注文未受領（R4.1）: 下書きのまま受領確認期限（config order.receipt-notify-days、既定3日）を
     * 過ぎた注文を担当営業（その顧客の契約sales_user_id）と管理者へ通知する。
     * 冪等: ORDER_RECEIVED_PENDING:{orderId}:{today}
     */
    public void orderReceiptPending() {
        int days = systemConfigService.getInt("order.receipt-notify-days", 3);
        LocalDate today = LocalDate.now();
        List<com.ses.entity.SalesOrder> orders = salesOrderMapper.selectList(
                new QueryWrapper<com.ses.entity.SalesOrder>()
                        .eq("status", "下書き")
                        .isNotNull("order_date")
                        .le("order_date", today.minusDays(days)));
        for (com.ses.entity.SalesOrder order : orders) {
            String customerName = getCustomerName(order.getCustomerId());
            String dedupeKey = "ORDER_RECEIVED_PENDING:" + order.getId() + ":" + today;
            String message = "[\"notification.msg.ORDER_RECEIVED_PENDING\", \"" + order.getOrderNo() + "\", \"" + customerName + "\"]";
            for (Long userId : resolveCustomerSalesUserIds(order.getCustomerId())) {
                notificationService.publishToUser(userId, "ORDER_RECEIVED_PENDING", "注文未受領",
                        message, NotificationLinks.salesOrder(order.getId()), dedupeKey + "#u" + userId, "sales-order");
            }
        }
    }

    /**
     * 注文請未返送（R4.1）: 受領確認のまま期限（config order.ack-notify-days、既定3日）を過ぎた注文を通知。
     * 冪等: ORDER_ACK_PENDING:{orderId}:{today}
     */
    public void orderAckPending() {
        int days = systemConfigService.getInt("order.ack-notify-days", 3);
        LocalDate today = LocalDate.now();
        List<com.ses.entity.SalesOrder> orders = salesOrderMapper.selectList(
                new QueryWrapper<com.ses.entity.SalesOrder>()
                        .eq("status", "受領確認")
                        .isNotNull("order_date")
                        .le("order_date", today.minusDays(days)));
        for (com.ses.entity.SalesOrder order : orders) {
            String customerName = getCustomerName(order.getCustomerId());
            String dedupeKey = "ORDER_ACK_PENDING:" + order.getId() + ":" + today;
            String message = "[\"notification.msg.ORDER_ACK_PENDING\", \"" + order.getOrderNo() + "\", \"" + customerName + "\"]";
            for (Long userId : resolveCustomerSalesUserIds(order.getCustomerId())) {
                notificationService.publishToUser(userId, "ORDER_ACK_PENDING", "注文請未返送",
                        message, NotificationLinks.salesOrder(order.getId()), dedupeKey + "#u" + userId, "sales-order");
            }
        }
    }

    /**
     * 月次検収未提出（R4.1）: 対象月（config acceptance.submission-target-month-offset、既定1=前月）の
     * 確定済み・検収要・未提出/未検収の実績を担当営業と管理者へ通知する。
     * 冪等: ACCEPTANCE_UNSUBMITTED:{contractId}:{workMonth}
     */
    public void acceptanceUnsubmitted() {
        int offset = systemConfigService.getInt("acceptance.submission-target-month-offset", 1);
        String workMonth = YearMonth.from(LocalDate.now()).minusMonths(offset).toString();
        List<Long> contractIds = unacceptedContractIds(workMonth);
        for (Long contractId : contractIds) {
            Contract contract = contractMapper.selectByIdForTenant(contractId, tenant());
            if (contract == null) {
                continue;
            }
            String name = getEngineerName(contract.getEngineerId());
            String dedupeKey = "ACCEPTANCE_UNSUBMITTED:" + contractId + ":" + workMonth;
            String message = "[\"notification.msg.ACCEPTANCE_UNSUBMITTED\", \"" + workMonth + "\", \"" + name + "\"]";
            for (Long userId : resolveContractSalesUserIds(contract, monthEnd(workMonth))) {
                notificationService.publishToUser(userId, "ACCEPTANCE_UNSUBMITTED", "検収未提出",
                        message, NotificationLinks.acceptance(workMonth), dedupeKey + "#u" + userId, "acceptance");
            }
        }
    }

    /**
     * 月次検収の期限超過（R4.1）: 提出済のまま期限（config acceptance.accept-notify-days、既定7日）を
     * 過ぎた検収を担当営業と管理者へ通知する。冪等: ACCEPTANCE_OVERDUE:{acceptanceId}:{today}
     */
    public void acceptanceOverdue() {
        int days = systemConfigService.getInt("acceptance.accept-notify-days", 7);
        LocalDate today = LocalDate.now();
        List<com.ses.entity.Acceptance> pending = acceptanceMapper.selectList(
                new QueryWrapper<com.ses.entity.Acceptance>()
                        .eq("status", "提出済")
                        .isNotNull("submitted_at")
                        .le("submitted_at", today.minusDays(days).atStartOfDay()));
        for (com.ses.entity.Acceptance acceptance : pending) {
            Contract contract = contractMapper.selectByIdForTenant(acceptance.getContractId(), tenant());
            if (contract == null) {
                continue;
            }
            String name = getEngineerName(contract.getEngineerId());
            String dedupeKey = "ACCEPTANCE_OVERDUE:" + acceptance.getId() + ":" + today;
            String message = "[\"notification.msg.ACCEPTANCE_OVERDUE\", \"" + acceptance.getWorkMonth() + "\", \"" + name + "\", \"" + days + "日\"]";
            for (Long userId : resolveContractSalesUserIds(contract, monthEnd(acceptance.getWorkMonth()))) {
                notificationService.publishToUser(userId, "ACCEPTANCE_OVERDUE", "検収期限超過",
                        message, NotificationLinks.acceptance(acceptance.getWorkMonth(), acceptance.getId()), dedupeKey + "#u" + userId, "acceptance");
            }
        }
    }

    /**
     * 月次検収の差戻し（R4.1）: 差戻し状態の検収を担当営業と管理者へ通知する。
     * 冪等: ACCEPTANCE_REJECTED:{acceptanceId}:v{version}（#1196。顧客ポータルの
     * 差戻し時に即時通知する経路と同じdedupeにし、二重通知を防ぐ。versionは
     * 差戻しのたびに進むため、再提出後の再差戻しでは新しい通知が出る）
     */
    public void acceptanceRejected() {
        List<com.ses.entity.Acceptance> rejected = acceptanceMapper.selectList(
                new QueryWrapper<com.ses.entity.Acceptance>().eq("status", "差戻し"));
        for (com.ses.entity.Acceptance acceptance : rejected) {
            Contract contract = contractMapper.selectByIdForTenant(acceptance.getContractId(), tenant());
            if (contract == null) {
                continue;
            }
            String name = getEngineerName(contract.getEngineerId());
            String dedupeKey = "ACCEPTANCE_REJECTED:" + acceptance.getId() + ":v" + acceptance.getVersion();
            String message = "[\"notification.msg.ACCEPTANCE_REJECTED\", \"" + acceptance.getWorkMonth() + "\", \"" + name + "\"]";
            for (Long userId : resolveContractSalesUserIds(contract, monthEnd(acceptance.getWorkMonth()))) {
                notificationService.publishToUser(userId, "ACCEPTANCE_REJECTED", "検収差戻し",
                        message, NotificationLinks.acceptance(acceptance.getWorkMonth(), acceptance.getId()), dedupeKey + "#u" + userId, "acceptance");
            }
        }
    }

    /** 未提出/未検収の契約ID（確定済み・検収要・検収済acceptanceが無い実績の契約）。 */
    private List<Long> unacceptedContractIds(String workMonth) {
        List<com.ses.entity.WorkRecord> records = workRecordMapper.selectByWorkMonthAndStatusesForTenant(
                workMonth, List.of("確定"), tenant());
        Set<Long> result = new java.util.LinkedHashSet<>();
        for (com.ses.entity.WorkRecord record : records) {
            Contract contract = contractMapper.selectByIdForTenant(record.getContractId(), tenant());
            if (contract == null || Boolean.FALSE.equals(contract.getAcceptanceRequired())) {
                continue;
            }
            com.ses.entity.Acceptance acceptance = acceptanceMapper.selectByContractAndMonth(
                    record.getContractId(), workMonth);
            if (acceptance == null) {
                result.add(record.getContractId());
            }
        }
        return new java.util.ArrayList<>(result);
    }

    /** 顧客の担当営業（その顧客の契約sales_user_idの有効営業）＋管理者。 */
    private List<Long> resolveCustomerSalesUserIds(Long customerId) {
        List<Long> salesIds = contractMapper.selectSalesUserIdsByCustomerForTenant(customerId, tenant());
        return resolveSalesRecipients(salesIds);
    }

    /** 契約の担当営業＋管理者。 */
    private List<Long> resolveContractSalesUserIds(Contract contract, LocalDate asOf) {
        List<Long> salesIds = new java.util.ArrayList<>();
        if (contract.getSalesUserId() != null) {
            salesIds.add(contract.getSalesUserId());
        }
        List<Long> recipients = resolveSalesRecipients(salesIds);
        // 決定表 §5.2: マネージャーへ自組織の未検収/差戻しを通知する（R09-P2-01対応）。
        // 組織・マネージャーの有効期間は通知対象のworkMonth（月末）時点で解決する（R09-P1-04）。
        // 要員が月末前後に異動しても、履歴月の検収通知は旧組織マネージャーへ届き、
        // 新組織マネージャーへは届かない（検収一覧/詳細のasOf scopeと同一母集団）。
        Long orgId = resolveContractOrganizationId(contract, asOf);
        if (orgId != null) {
            recipients.addAll(resolveOrgManagerUserIds(orgId, asOf));
        }
        return recipients.stream().distinct().collect(Collectors.toList());
    }

    /**
     * 契約の所属組織を対象日(asOf)時点で解決する（R09-P1-04）。
     *
     * <p>解決順（platform-invariants §1.1の「履歴行の存在で分岐」に従う）:
     * <ol>
     *   <li>要員会計履歴（V62）の対象日時点の所属組織を正とする。履歴行が存在する場合は
     *       履歴値が正であり、明示NULL/UNKNOWN（当時所属不明）は現在値へフォールバックしない。</li>
     *   <li>履歴行が無い環境のみ、現在の {@code t_engineer.organization_id} へフォールバック。</li>
     *   <li>それも無ければアカウント連携ユーザーの対象日時点の主所属（フォールバック限定）。</li>
     * </ol>
     */
    private Long resolveContractOrganizationId(Contract contract, LocalDate asOf) {
        if (contract == null || contract.getEngineerId() == null) {
            return null;
        }
        LocalDate date = asOf == null ? LocalDate.now() : asOf;
        com.ses.entity.EngineerAccountingHistory history =
                engineerAccountingHistoryMapper.selectAt(contract.getEngineerId(), date);
        if (history != null) {
            return history.getOrganizationId();
        }
        com.ses.entity.Engineer engineer = engineerMapper.selectByIdForTenant(contract.getEngineerId(), tenant());
        if (engineer != null && engineer.getOrganizationId() != null) {
            return engineer.getOrganizationId();
        }
        String tenantId = tenant();
        com.ses.entity.EngineerAccountLink link = engineerAccountLinkMapper.selectByEngineerIdAndTenant(
                contract.getEngineerId(), tenantId);
        if (link != null && link.getSysUserId() != null) {
            com.ses.entity.UserOrganization primary = userOrganizationMapper.selectOne(
                            new QueryWrapper<com.ses.entity.UserOrganization>()
                            .eq("tenant_id", tenantId)
                            .eq("user_id", link.getSysUserId())
                            .eq("primary_flag", 1)
                            .le("valid_from", date)
                            .and(w -> w.isNull("valid_to").or().ge("valid_to", date))
                            .last("LIMIT 1"));
            return primary == null ? null : primary.getOrganizationId();
        }
        return null;
    }

    /**
     * 所属組織のマネージャー（role=マネージャーの有効ユーザー）を対象日(asOf)時点で返す（R09-P1-04）。
     * マネージャー自身の所属有効期間もasOfで判定するため、異動前後の履歴月で
     * 旧組織マネージャーへは届き、新組織マネージャーへは届かない。
     */
    private List<Long> resolveOrgManagerUserIds(Long orgId, LocalDate asOf) {
        if (orgId == null) {
            return java.util.List.of();
        }
        LocalDate date = asOf == null ? LocalDate.now() : asOf;
        String tenantId = tenant();
        List<Long> userIds = userOrganizationMapper.selectList(
                        new QueryWrapper<com.ses.entity.UserOrganization>()
                                .eq("tenant_id", tenantId)
                                .eq("organization_id", orgId)
                                .eq("primary_flag", 1)
                                .le("valid_from", date)
                                .and(w -> w.isNull("valid_to").or().ge("valid_to", date)))
                .stream().map(com.ses.entity.UserOrganization::getUserId)
                .filter(java.util.Objects::nonNull).collect(Collectors.toList());
        if (userIds.isEmpty()) {
            return java.util.List.of();
        }
        return sysUserMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .in(SysUser::getId, userIds)
                        .eq(SysUser::getTenantId, tenantId)
                        .eq(SysUser::getRole, "マネージャー")
                        .eq(SysUser::getStatus, 1))
                .stream().map(SysUser::getId).collect(Collectors.toList());
    }

    /** 対象月の月末日（asOf解決の基準日）。 */
    private static LocalDate monthEnd(String workMonth) {
        return workMonth == null || workMonth.isBlank()
                ? LocalDate.now()
                : YearMonth.parse(workMonth).atEndOfMonth();
    }

    private List<Long> resolveSalesRecipients(List<Long> salesIds) {
        String tenantId = tenant();
        List<Long> recipients = new java.util.ArrayList<>();
        for (Long salesId : salesIds) {
            SysUser user = salesId == null ? null : sysUserMapper.selectByIdAndTenant(salesId, tenantId);
            if (user != null && "営業".equals(user.getRole()) && Integer.valueOf(1).equals(user.getStatus())) {
                recipients.add(salesId);
            }
        }
        // 管理者へも常時通知（design §5.2 scheduler: 宛先は担当営業/管理者）
        recipients.addAll(sysUserMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getTenantId, tenantId)
                        .eq(SysUser::getRole, "管理者")
                        .eq(SysUser::getStatus, 1))
                .stream().map(SysUser::getId).collect(Collectors.toList()));
        return recipients.stream().distinct().collect(Collectors.toList());
    }

    private String tenant() {
        return AccountingTenantContextHolder.requireTenantContext();
    }
}
