package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ses.dto.WorkRecordGridDto;
import com.ses.dto.workrecord.PendingApprovalItemDto;
import com.ses.dto.workrecord.PendingApprovalSummaryDto;
import com.ses.entity.BpPayment;
import com.ses.entity.Contract;
import com.ses.entity.WorkRecord;
import com.ses.common.exception.BusinessException;
import com.ses.entity.WorkRecordDaily;
import com.ses.mapper.BpPaymentMapper;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.InvoiceItemMapper;
import com.ses.mapper.WorkRecordDailyMapper;
import com.ses.mapper.WorkRecordMapper;
import com.ses.common.constant.NotificationLinks;
import com.ses.common.util.PageUtils;
import com.ses.service.MonthlyClosingService;
import com.ses.service.NotificationService;
import com.ses.service.WorkRecordService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.billing.SettlementCalculator;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.dao.DuplicateKeyException;

import com.ses.common.constant.StatusConstants;

import java.math.BigDecimal;
import java.io.Serializable;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class WorkRecordServiceImpl extends ServiceImpl<WorkRecordMapper, WorkRecord> implements WorkRecordService {

    private static final Logger log = LoggerFactory.getLogger(WorkRecordServiceImpl.class);

    // 勤怠状態遷移の唯一の権威。差戻しは入力可否では入力中と同扱い（saveHours/日次入力で許可）。
    private static final Map<String, Set<String>> ALLOWED_STATUS = Map.of(
            "入力中", Set.of("提出済"),
            "差戻し", Set.of("提出済"),
            "提出済", Set.of("確定", "差戻し"),
            "確定", Set.of());

    private final ContractMapper contractMapper;
    private final BpPaymentMapper bpPaymentMapper;
    private final InvoiceItemMapper invoiceItemMapper;
    private final NotificationService notificationService;
    private final WorkRecordDailyMapper workRecordDailyMapper;
    private final MonthlyClosingService monthlyClosingService;
    private final com.ses.mapper.EngineerAccountLinkMapper engineerAccountLinkMapper;

    /** 確定時点の組織・原価部門を勤怠へ凍結するための任意依存。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.EngineerMapper engineerMapper;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.UserOrganizationMapper userOrganizationMapper;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.EngineerAccountingHistoryMapper engineerAccountingHistoryMapper;
    /** 確定者表示名の解決（#858項目8）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.SysUserMapper sysUserMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.OrganizationScopeService organizationScopeService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.DataScopeService dataScopeService;

    /** 検収済work recordの再open/金額変更ガード（R3.4）。任意依存。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.AcceptanceMapper acceptanceMapper;

    /** 確定解除の理由を残す必須監査（#1111）。未配線時は解除自体を失敗させる（理由なし解除を作らない）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.AuditLogService auditLogService;

    /** BP支払自動生成時の所属BP解決（任意依存。未配線時はID必須ルールにより生成失敗）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.EngineerBpAffiliationService engineerBpAffiliationService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.BpCompanyMapper bpCompanyMapper;

    /** 自社向け会計帳簿・自動仕訳（#1571）。スイッチOFF時はBP税計算・仕訳依頼を行わない。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.config.gl.GeneralLedgerProperties generalLedgerProperties;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.gl.GlAutoPostingService glAutoPostingService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.gl.GlRevenueDateResolver glRevenueDateResolver;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.gl.GlFoundationService glFoundationService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.gl.GlSettingMapper glSettingMapper;

    /**
     * 単価改定履歴のリゾルバ（任意依存）。本番では {@code ContractPriceResolverImpl}(@Service)が
     * 常に配線される。未配線は既存 {@code @InjectMocks} テストの全緑維持のための緩和であり、
     * その場合は契約の現在単価へフォールバックする（＝改定履歴が精算に反映されない）。
     * 誤って Bean 定義が外れた事故に気づけるよう起動時に1回 warn する（下記 {@link #warnIfResolverMissing()}）。
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.billing.ContractPriceResolver priceResolver;

    /** 共通Clock Bean（Asia/Tokyo）。未来月判定をJVMのタイムゾーンや実時刻の直読みに依存させない。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private java.time.Clock clock;

    /** 業務日。共通Clock Bean（Asia/Tokyo）で決める。 */
    private LocalDate today() {
        return com.ses.common.util.DateUtils.currentDate(clock);
    }

    private void assertMonthNotFuture(String workMonth) {
        com.ses.common.util.DateUtils.assertMonthNotFuture(workMonth,
                today(), "error.workRecord.futureMonth");
    }

    /**
     * 月合計の実績時間が対象月の総時間（日数×24時間）を超えていないか（#1124）。
     * 31日の月に745時間のような物理的にあり得ない合計を保存・提出・確定させない。
     * 小数時間も同じ上限で判定し、上限ちょうど（例: 10月の744時間）は許可する。
     * actualHours が null の既存行（提出・承認・確定の対象）はここでは弾かない。
     * 日次入力の合計は1日24時間以下×月内日付のため構造上この上限を超えない。
     */
    private void assertActualHoursWithinMonth(String workMonth, BigDecimal actualHours) {
        if (actualHours == null) {
            return;
        }
        int maxHours = com.ses.common.util.DateUtils.parseYearMonth(workMonth).lengthOfMonth() * 24;
        if (actualHours.compareTo(BigDecimal.valueOf(maxHours)) > 0) {
            throw BusinessException.of(400, "error.workRecord.actualHoursExceedsMonth", maxHours);
        }
    }

    /**
     * 既存の日次行に今日より後の日が混ざっていないか（#887）。
     * 入力ガード（saveDaily）導入前に保存された未来日行や取込分が、
     * 提出・承認・月次確定を通って請求対象になるのを止める。当日の行は可。
     * 後始末は未来日行の削除（deleteDaily は未来日でも許可する）。
     */
    private void assertNoFutureDaily(Long workRecordId) {
        if (workRecordId == null) {
            return;
        }
        long futureCount = workRecordDailyMapper.selectCount(new QueryWrapper<WorkRecordDaily>()
                .eq("work_record_id", workRecordId)
                .gt("work_date", today()));
        if (futureCount > 0) {
            throw BusinessException.of(400, "error.workRecord.futureDate");
        }
    }

    @jakarta.annotation.PostConstruct
    void warnIfResolverMissing() {
        if (priceResolver == null) {
            log.warn("ContractPriceResolver が未配線です。精算は契約の現在単価にフォールバックします"
                    + "（テスト専用の緩和。本番では配線されているべき）。");
        }
    }

    private void checkClosing(String month) {
        // 締め設定行をロックして直列化し、締め成立後の工数変更を防ぐ（R3R-05）。
        // 呼び出し元はいずれも @Transactional のため FOR UPDATE ロックが呼び出し側commitまで保持される。
        monthlyClosingService.assertOpenForUpdate(month);
    }

    /** 対象月の末日文字列(yyyy-MM-dd)。方言依存の CONCAT(...,'-31') を避けるため Java 側で確定する。 */
    private static String monthEndOf(String workMonth) {
        return com.ses.common.util.DateUtils.parseYearMonth(workMonth).atEndOfMonth().toString();
    }

    /**
     * 勤怠一覧のscope条件。組織scopeが無くても営業DataScopeが発動していれば scoped SQL へ回す。
     * 組織の full access だけで全件SQLを選ぶと、担当範囲を限定された営業に全社の勤怠が返る。
     */
    private record GridScope(boolean organizationFullAccess, List<Long> organizationIds,
                             List<Long> directUserIds, List<Long> dataScopeContractIds) {
        boolean unrestricted() {
            return organizationFullAccess && dataScopeContractIds == null;
        }
    }

    private GridScope gridScope(String workMonth) {
        LocalDate asOf = com.ses.common.util.DateUtils.parseYearMonth(workMonth).atDay(1);
        boolean organizationFullAccess =
                organizationScopeService == null || organizationScopeService.hasFullAccess();
        return new GridScope(organizationFullAccess,
                organizationFullAccess ? List.of()
                        : new java.util.ArrayList<>(organizationScopeService.allowedOrganizationIds(asOf)),
                organizationFullAccess ? List.of()
                        : new java.util.ArrayList<>(organizationScopeService.allowedDirectUserIds(asOf)),
                isSalesDataScoped()
                        ? new java.util.ArrayList<>(dataScopeService.allowedContractIds()) : null);
    }

    @Override
    public List<WorkRecordGridDto> monthlyGrid(String workMonth) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        GridScope scope = gridScope(workMonth);
        if (scope.unrestricted()) {
            return baseMapper.selectMonthlyGrid(workMonth, monthEndOf(workMonth), tenantId);
        }
        LocalDate asOf = com.ses.common.util.DateUtils.parseYearMonth(workMonth).atDay(1);
        return baseMapper.selectMonthlyGridScoped(workMonth, monthEndOf(workMonth), asOf,
                scope.organizationFullAccess(), scope.organizationIds(), scope.directUserIds(),
                scope.dataScopeContractIds(), tenantId);
    }

    @Override
    public com.baomidou.mybatisplus.extension.plugins.pagination.Page<WorkRecordGridDto> monthlyGridPage(String workMonth, Long current, Long size, String keyword, String status) {
        // keyword / status / ページ境界を SQL へ下す。月次確定(confirmMonth)は別経路で全月を対象にする。
        com.baomidou.mybatisplus.extension.plugins.pagination.Page<WorkRecordGridDto> page =
                PageUtils.safePage(current == null ? 1L : current, size == null ? 50L : size, 50L, 100L);
        String keywordFilter = (keyword == null || keyword.isBlank()) ? null : keyword.trim();
        String statusFilter = (status == null || status.isBlank()) ? null : status.trim();
        String monthEnd = monthEndOf(workMonth);
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        GridScope scope = gridScope(workMonth);
        if (scope.unrestricted()) {
            return baseMapper.selectMonthlyGridPage(page, workMonth, monthEnd, keywordFilter, statusFilter, tenantId);
        }
        LocalDate asOf = com.ses.common.util.DateUtils.parseYearMonth(workMonth).atDay(1);
        return baseMapper.selectMonthlyGridScopedPage(page, workMonth, monthEnd, asOf,
                scope.organizationFullAccess(), scope.organizationIds(), scope.directUserIds(),
                scope.dataScopeContractIds(), keywordFilter, statusFilter, tenantId);
    }

    @Override
    public PendingApprovalSummaryDto pendingApprovalSummary(String workMonth, Long current, Long size) {
        // 提出済のみを SQL でページングする。全件 monthlyGrid → filter → subList は禁止。
        com.baomidou.mybatisplus.extension.plugins.pagination.Page<PendingApprovalItemDto> page = PageUtils.safePage(
                current == null ? 1L : current,
                size == null ? PageUtils.DEFAULT_PAGE_SIZE : size,
                PageUtils.DEFAULT_PAGE_SIZE);
        String monthEnd = monthEndOf(workMonth);
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        com.baomidou.mybatisplus.extension.plugins.pagination.Page<PendingApprovalItemDto> result;
        LocalDateTime oldestUpdatedAt;
        GridScope scope = gridScope(workMonth);
        if (scope.unrestricted()) {
            result = baseMapper.selectPendingApprovalPage(page, workMonth, monthEnd, tenantId);
            oldestUpdatedAt = result.getTotal() == 0 ? null
                    : baseMapper.selectOldestPendingUpdatedAt(workMonth, monthEnd, tenantId);
        } else {
            LocalDate asOf = com.ses.common.util.DateUtils.parseYearMonth(workMonth).atDay(1);
            result = baseMapper.selectPendingApprovalScopedPage(
                    page, workMonth, monthEnd, asOf, scope.organizationFullAccess(),
                    scope.organizationIds(), scope.directUserIds(), scope.dataScopeContractIds(), tenantId);
            oldestUpdatedAt = result.getTotal() == 0 ? null
                    : baseMapper.selectOldestPendingUpdatedAtScoped(
                            workMonth, monthEnd, asOf, scope.organizationFullAccess(),
                            scope.organizationIds(), scope.directUserIds(),
                            scope.dataScopeContractIds(), tenantId);
        }

        LocalDate today = LocalDate.now();
        if (result.getTotal() == 0) {
            return new PendingApprovalSummaryDto(0, null, List.of());
        }

        List<PendingApprovalItemDto> items = result.getRecords();
        for (PendingApprovalItemDto item : items) {
            LocalDateTime updatedAt = item.getUpdatedAt();
            int daysPending = updatedAt == null ? 0
                    : (int) Math.max(0, ChronoUnit.DAYS.between(updatedAt.toLocalDate(), today));
            item.setDaysPending(daysPending);
            item.setUpdatedAt(null);
        }

        Integer maxPendingDays = oldestUpdatedAt == null ? null
                : (int) Math.max(0, ChronoUnit.DAYS.between(oldestUpdatedAt.toLocalDate(), today));
        return new PendingApprovalSummaryDto((int) result.getTotal(), maxPendingDays, items);
    }

    /** テストおよび保守ツールからリフレクション経由で利用する互換エントリーポイント。 */
    @SuppressWarnings("unused")
    private void assertContractScope(Contract contract, String workMonth) {
        assertContractScope(contract, workMonth, null);
    }

    private void assertContractScope(Contract contract, String workMonth, WorkRecord record) {
        if (contract == null) {
            throw BusinessException.of("error.workRecord.notFound2");
        }
        if (isSalesDataScoped()) {
            dataScopeService.assertAllowedContract(contract.getId());
        }
        if (organizationScopeService == null || organizationScopeService.hasFullAccess()) {
            return;
        }
        LocalDate asOf = com.ses.common.util.DateUtils.parseYearMonth(workMonth).atDay(1);
        Set<Long> allowedOrganizationIds = organizationScopeService.allowedOrganizationIds(asOf);

        if (record != null && Integer.valueOf(1).equals(record.getAccountingDimensionFrozen())) {
            // #681: 履歴を見ずにNULLで凍結された既存行だけ、対象月の要員会計履歴（証明できる帰属）で補う。
            // 対象月が初期履歴（登録・投入日開始）より前なら初期履歴の組織を使う（#731/#732）。
            // 履歴が無い・UNKNOWN・NULLの行は現在の所属へ推測で広げない（mapper側のscope条件と同じ規則）。
            Long frozenOrganizationId = record.getOrganizationId() != null ? record.getOrganizationId()
                    : historyOrganizationId(contract.getEngineerId(), asOf);
            if (frozenOrganizationId != null && allowedOrganizationIds.contains(frozenOrganizationId)) {
                return;
            }
            if (isDirectUserAllowed(contract, asOf)) {
                return;
            }
            throw BusinessException.of(404, "error.workRecord.notFound2");
        }

        com.ses.entity.EngineerAccountingHistory history = engineerAccountingHistoryMapper == null
                ? null : engineerAccountingHistoryMapper.selectAtOrInitial(contract.getEngineerId(), asOf);
        if (history != null) {
            // 対象月の要員履歴に組織がある場合、account-linkの所属で上書きしない。
            // 直属上長だけは組織scopeへの追加許可として扱う。
            if (!"UNKNOWN".equals(history.getOrganizationHistoryStatus())
                    && history.getOrganizationId() != null) {
                if (allowedOrganizationIds.contains(history.getOrganizationId())
                        || isDirectUserAllowed(contract, asOf)) {
                    return;
                }
                throw BusinessException.of(404, "error.workRecord.notFound2");
            }
            // 履歴行が存在する場合は、NULL/UNKNOWNを現在のaccount-linkへ補完しない。
            // 明示NULLも履歴値そのものとして扱い、推測による過去月の可視化を防ぐ。
            throw BusinessException.of(404, "error.workRecord.notFound2");
        }

        // 履歴が未作成の過去月へ現在の Engineer 所属を補完しない。
        // 現在値は当月の新規入力に限って利用し、過去月は明示された履歴または
        // platform-invariantsで定めた既知の直属account-linkだけを参照する。
        if (YearMonth.from(asOf).equals(YearMonth.now())) {
            String tenantId = AccountingTenantContextHolder.requireTenantContext();
            com.ses.entity.Engineer engineer = engineerMapper == null ? null
                    : engineerMapper.selectByIdForTenant(contract.getEngineerId(), tenantId);
            if (engineer != null && engineer.getOrganizationId() != null) {
                if (allowedOrganizationIds.contains(engineer.getOrganizationId())) {
                    return;
                }
                throw BusinessException.of(404, "error.workRecord.notFound2");
            }
            if (isDirectUserAllowed(contract, asOf)) {
                return;
            }
        }

        throw BusinessException.of(404, "error.workRecord.notFound2");
    }

    private boolean isDirectUserAllowed(Contract contract, LocalDate asOf) {
        if (engineerAccountLinkMapper == null) {
            return false;
        }
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        com.ses.entity.EngineerAccountLink link = engineerAccountLinkMapper
                .selectByEngineerIdAndTenant(contract.getEngineerId(), tenantId);
        Set<Long> directUserIds = organizationScopeService.allowedDirectUserIds(asOf);
        return link != null && directUserIds != null && directUserIds.contains(link.getSysUserId());
    }

    @Override
    public void assertAllowed(Long workRecordId) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        if (organizationScopeService == null && !isSalesDataScoped()) {
            if (baseMapper.selectByIdForTenant(workRecordId, tenantId) == null) {
                throw BusinessException.of("error.workRecord.notFound2");
            }
            return;
        }
        String workMonth = baseMapper.selectWorkMonthByIdForTenant(workRecordId, tenantId);
        if (workMonth == null) {
            throw BusinessException.of("error.workRecord.notFound2");
        }
        LocalDate asOf = com.ses.common.util.DateUtils.parseYearMonth(workMonth).atDay(1);
        boolean fullAccess = organizationScopeService == null || organizationScopeService.hasFullAccess();
        List<Long> organizationIds = organizationScopeService == null ? List.of()
                : new java.util.ArrayList<>(organizationScopeService.allowedOrganizationIds(asOf));
        List<Long> directUserIds = organizationScopeService == null ? List.of()
                : new java.util.ArrayList<>(organizationScopeService.allowedDirectUserIds(asOf));
        List<Long> dataScopeIds = isSalesDataScoped()
                ? new java.util.ArrayList<>(dataScopeService.allowedContractIds()) : null;
        if (baseMapper.selectByIdScoped(workRecordId, asOf, fullAccess, organizationIds,
                directUserIds, dataScopeIds, tenantId) == null) {
            throw BusinessException.of("error.workRecord.notFound2");
        }
    }

    /** WorkRecordのID取得も必ず契約・顧客ownershipを経由する。 */
    @Override
    public WorkRecord getById(Serializable id) {
        if (id == null) {
            return null;
        }
        return baseMapper.selectByIdForTenant(Long.valueOf(id.toString()),
                AccountingTenantContextHolder.requireTenantContext());
    }

    /** 営業固有のDataScopeだけを勤怠へ渡す。マネージャーは対象月の組織scopeを正とする。 */
    private boolean isSalesDataScoped() {
        return dataScopeService != null && dataScopeService.isSalesDataScoped();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public WorkRecord saveHours(Long contractId, String workMonth, BigDecimal actualHours, String remarks) {
        return saveHours(contractId, workMonth, actualHours, remarks, null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public WorkRecord saveHours(Long contractId, String workMonth, BigDecimal actualHours, String remarks,
                                Integer expectedVersion) {
        // 管理者の月合計入力も日次入力・提出・確定と同じく未来月を拒否する（#1124。
        // 従来はここだけ素通りで、未来月の「入力中」行が作れて画面から消せなかった）。
        assertMonthNotFuture(workMonth);
        // 対象月の総時間を超える合計も保存させない（#1124）。
        assertActualHoursWithinMonth(workMonth, actualHours);
        checkClosing(workMonth);
        return saveHoursInternal(contractId, workMonth, actualHours, remarks, false, expectedVersion);
    }

    /**
     * 月次合計の保存本体。fromDaily=false（手動入力）で日次行が存在する月は拒否する（R2-5）。
     * 日次入力（fromDaily=true）は合計の生成元が日次のため許可する。
     */
    private WorkRecord saveHoursInternal(Long contractId, String workMonth, BigDecimal actualHours,
                                         String remarks, boolean fromDaily) {
        // 日次再集計は FOR UPDATE 済み行の現行 version を用いる。
        return saveHoursInternal(contractId, workMonth, actualHours, remarks, fromDaily, null);
    }

    private WorkRecord saveHoursInternal(Long contractId, String workMonth, BigDecimal actualHours,
                                         String remarks, boolean fromDaily, Integer expectedVersion) {
        Contract contract = contractMapper.selectByIdForUpdateForTenant(contractId,
                AccountingTenantContextHolder.requireTenantContext());
        if (contract == null) {
            throw BusinessException.of("error.workRecord.noContract");
        }
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        WorkRecord record = baseMapper.selectByContractIdAndMonthForUpdateForTenant(contractId, workMonth, tenantId);
        assertContractScope(contract, workMonth, record);
        assertAcceptanceNotAccepted(contractId, workMonth);


        // 保存許可状態は「入力中」「差戻し」のみ（提出済・確定は編集不可）。
        if (record != null && "確定".equals(record.getStatus())) {
            throw BusinessException.of("error.workRecord.confirmedEdit2");
        }
        if (record != null && "提出済".equals(record.getStatus())) {
            throw BusinessException.of("error.workRecord.submittedEdit");
        }

        // 日次管理されている月は手動合計入力を禁止する。
        if (!fromDaily && record != null) {
            long dailyCount = workRecordDailyMapper.selectCount(new QueryWrapper<WorkRecordDaily>()
                    .eq("work_record_id", record.getId()));
            if (dailyCount > 0) {
                throw BusinessException.of("error.workRecord.dailyManaged");
            }
        }

        if (record != null) {
            List<String> nos = invoiceItemMapper.selectActiveInvoiceNosByWorkRecordIds(List.of(record.getId()));
            if (!nos.isEmpty()) {
                throw BusinessException.of("error.workRecord.invoicedEdit2", nos.get(0));
            }
        }

        // 縦深防御: グリッド外からのAPI直叩きで契約期間外・非稼動契約に実績を作られないよう検証する。
        // 判定条件は勤怠グリッド(selectMonthlyGrid の WHERE)と同一に揃える。
        YearMonth ym = com.ses.common.util.DateUtils.parseYearMonth(workMonth);
        LocalDate monthStart = ym.atDay(1);
        LocalDate monthEnd = ym.atEndOfMonth();
        boolean inPeriod = contract.getStartDate() != null && !contract.getStartDate().isAfter(monthEnd)
                && (contract.getEndDate() == null || !contract.getEndDate().isBefore(monthStart));
        // 解約済みも解約日（書き換え済み end_date）までの月は実績を入力できる（#629）。
        // 期間外は inPeriod が弾くため、状態だけで解約を除かない。
        boolean statusOk = StatusConstants.CONTRACT_ACTIVE.equals(contract.getStatus())
                || StatusConstants.CONTRACT_ENDED.equals(contract.getStatus())
                || StatusConstants.CONTRACT_CANCELLED.equals(contract.getStatus());
        // ガードは「新規に」期間外・非稼動の実績を作らせないための縦深防御。既存レコードの更新は
        // 免除する（解約で end_date が短縮された契約の既存実績が編集不可・自動再確定の三すくみに
        // なるのを防ぐ。review-fixes G2）。
        if (record == null && (!inPeriod || !statusOk)) {
            throw BusinessException.of("error.workRecord.contractNotBillable");
        }

        // 対象月に有効な単価を解決する（履歴があれば期間別単価、無ければ契約の現在単価）。
        BigDecimal sellingPrice = contract.getSellingPrice();
        BigDecimal costPrice = contract.getCostPrice();
        if (priceResolver != null) {
            com.ses.service.billing.ContractPriceResolver.ResolvedPrice rp = priceResolver.resolve(contract, ym);
            sellingPrice = rp.getSellingPrice();
            costPrice = rp.getCostPrice();
        }

        // 精算単位（#828）: 合計実績を単位へ丸めた時間を精算対象とする。
        // actual_hours には丸める前の値を保存し、金額・超過控除内訳だけ丸め後で計算する
        // （作業報告書の超過・不足時間と請求明細を一致させる）。
        BigDecimal settlementHours = SettlementCalculator.roundToUnit(
                actualHours, contract.getSettlementUnitMinutes());
        // 精算内訳（超過・控除の時間と単価）も請求明細用に落庫する（#824）。金額は calc と同一。
        // 精算方式（#858/#993）: 売単価側は契約の方式・直接指定単価、原価側は原価単価が
        // 両方あれば直接指定、無ければ売側方式（直接指定時は上下割。SettlementCalculator.costMethod）。
        com.ses.service.billing.SettlementMethod settlementMethod =
                com.ses.service.billing.SettlementMethod.parseOrUpDown(contract.getSettlementMethod());
        SettlementCalculator.Breakdown breakdown = SettlementCalculator.breakdown(
                sellingPrice,
                contract.getSettlementHoursMin(),
                contract.getSettlementHoursMax(),
                settlementHours, settlementMethod,
                contract.getOverUnitPrice(), contract.getUnderUnitPrice()
        );
        BigDecimal billingAmount = breakdown.amount();

        BigDecimal paymentAmount = null;
        if (costPrice != null) {
            paymentAmount = SettlementCalculator.calc(
                    costPrice,
                    contract.getSettlementHoursMin(),
                    contract.getSettlementHoursMax(),
                    settlementHours,
                    SettlementCalculator.costMethod(settlementMethod,
                            contract.getCostOverUnitPrice(), contract.getCostUnderUnitPrice()),
                    contract.getCostOverUnitPrice(), contract.getCostUnderUnitPrice()
            );
        }

        boolean isNew = (record == null || record.getId() == null);
        if (isNew) {
            record = new WorkRecord();
            record.setContractId(contractId);
            record.setWorkMonth(workMonth);
            record.setStatus("入力中");
            // DB既定値0に任せるとINSERT後のentityはversion=nullのままで、画面が次の保存に
            // 版を送れず必ず楽観ロック競合になる（#620）。明示して応答にも載せる。
            record.setVersion(0);
        } else {
            // 既存行: API はクライアント版必須。日次再集計は FOR UPDATE 済みの現行版を使う。
            Integer versionToUse = fromDaily ? record.getVersion() : expectedVersion;
            if (versionToUse == null) {
                throw BusinessException.of(409, "error.common.optimisticLock");
            }
            record.setVersion(versionToUse);
        }

        record.setActualHours(actualHours);
        record.setBillingAmount(billingAmount);
        record.setAppliedSellingPrice(sellingPrice);
        record.setOverHours(breakdown.overHours());
        record.setUnderHours(breakdown.underHours());
        record.setOverUnitPrice(breakdown.overUnitPrice());
        record.setUnderUnitPrice(breakdown.underUnitPrice());
        record.setPaymentAmount(paymentAmount);
        record.setRemarks(remarks);
        // 入力レコード作成時点で帰属を固定する。後日の異動後に過去月を遅延承認しても
        // 当時の帰属を維持し、明示的にNULLだった帰属もfallbackで再解決しない。
        freezeAccountingDimension(record, contract);

        try {
            if (isNew) {
                this.save(record);
            } else if (baseMapper.updateByIdForTenant(record, record.getVersion(), tenantId) != 1) {
                throw BusinessException.of(409, "error.common.optimisticLock");
            } else {
                // SQL側で version = version + 1 済み。entityにも反映しないと、画面が古い版を
                // 保持して次の編集が必ず競合する（#620）。
                record.setVersion(record.getVersion() + 1);
            }
        } catch (DuplicateKeyException e) {
            throw BusinessException.of("error.workRecord.userNotFound2");
        }

        if (!isNew && record.getPaymentAmount() != null) {
            String employmentType = baseMapper.selectEmploymentTypeByContractIdForTenant(record.getContractId(), tenantId);
            if ("BP".equals(employmentType)) {
                syncRootBpAmount(record);
            }
        }

        return record;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void confirmMonth(String workMonth) {
        com.ses.common.util.DateUtils.parseYearMonth(workMonth);
        // まだ来ていない月の実績は確定できない。当月は可（#621/#737）。
        assertMonthNotFuture(workMonth);
        checkClosing(workMonth);
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        // 入力中・提出済 を一括確定対象とする。差戻し（＝数値誤りの明示フラグ）は黙って確定させない。
        List<WorkRecord> records = baseMapper.selectByWorkMonthAndStatusesForTenant(
                workMonth, List.of("入力中", "提出済"), tenantId);

        if (records.isEmpty()) {
            return;
        }

        // ロック順序の統一: Contract -> WorkRecord。デッドロック防止のため contractId 順でロック
        List<Long> contractIds = records.stream().map(WorkRecord::getContractId).distinct().sorted().collect(Collectors.toList());
        Map<Long, Contract> lockedContracts = new java.util.HashMap<>();
        for (Long cid : contractIds) {
            Contract lockedContract = contractMapper.selectByIdForUpdateForTenant(cid, tenantId);
            if (lockedContract == null) {
                throw BusinessException.of(404, "error.workRecord.notFound2");
            }
            lockedContracts.put(cid, lockedContract);
        }

        // ロック後に再取得し、並行する revisePrice や saveHours の最新単価・状態を反映する。
        // InnoDB REPEATABLE READ では最初の SELECT で snapshot が固定されるため、
        // FOR UPDATE による current read が必要（ロック待ち中に commit された値を確実に読む）。
        List<Long> recordIds = records.stream().map(WorkRecord::getId).distinct().sorted().collect(Collectors.toList());
        records = recordIds.stream()
                .map(id -> baseMapper.selectByIdForUpdateForTenant(id, tenantId))
                .filter(r -> r != null && ("入力中".equals(r.getStatus()) || "提出済".equals(r.getStatus())))
                .collect(Collectors.toList());

        // 契約ロック後に判定する（並行する日次入力と競合しない）。未来日行を含む実績が
        // 1件でもあれば月次確定全体を止め、未来日の分を請求対象にしない（#887）。
        for (WorkRecord record : records) {
            assertNoFutureDaily(record.getId());
            // 入力ガード（#1124）導入前に保存された月総時間超過の行も確定させない。
            assertActualHoursWithinMonth(workMonth, record.getActualHours());
        }

        for (WorkRecord record : records) {
            // 勤怠を確定した瞬間に組織・原価部門を凍結する。月次締めが翌月に行われても、
            // その間の異動・契約単価/原価部門変更で過去月の帰属が変わらないようにする。
            freezeAccountingDimension(record, lockedContracts.get(record.getContractId()));
            // updateById ではなく、ステータスのみを条件付き(CAS)で安全に更新する。
            // 組織・原価部門は明示的にSETし、NULLも「未配賦」として凍結する。
            int updated = baseMapper.updateToConfirmedForTenant(record.getId(), record.getVersion(),
                    record.getOrganizationId(), record.getCostCenterId(), tenantId);
            if (updated != 1) {
                throw BusinessException.of(409, "error.common.optimisticLock");
            }
            recordConfirmer(record, tenantId);
            record.setStatus("確定");
        }

        // BP支払を生成(雇用形態がBPの要員に紐づく契約の確定実績について)
        for (WorkRecord record : records) {
            if ("確定".equals(record.getStatus())) {
                String employmentType = baseMapper.selectEmploymentTypeByContractIdForTenant(record.getContractId(), tenantId);
                if ("BP".equals(employmentType)) {
                    generateOrSyncBpFor(record);
                }
            }
        }
    }

    /**
     * 対象日時点の要員会計履歴の所属組織。対象月が初期履歴より前なら初期履歴の組織
     * （#731/#732）。履歴なし・UNKNOWN・NULLはいずれもnull（推測しない。#681）。
     */
    private Long historyOrganizationId(Long engineerId, LocalDate asOf) {
        if (engineerAccountingHistoryMapper == null || engineerId == null) {
            return null;
        }
        com.ses.entity.EngineerAccountingHistory history =
                engineerAccountingHistoryMapper.selectAtOrInitial(engineerId, asOf);
        return history == null || "UNKNOWN".equals(history.getOrganizationHistoryStatus())
                ? null : history.getOrganizationId();
    }

    /** 確定時点の帰属を勤怠レコードへ保存する。旧データはsnapshot側のfallbackを許容する。 */
    private void freezeAccountingDimension(WorkRecord record, Contract contract) {
        if (record == null || contract == null || Integer.valueOf(1).equals(record.getAccountingDimensionFrozen())) {
            return;
        }
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        com.ses.entity.Engineer engineer = engineerMapper == null || contract.getEngineerId() == null
                ? null : engineerMapper.selectByIdForTenant(contract.getEngineerId(), tenantId);
        LocalDate asOf = record.getWorkMonth() == null || record.getWorkMonth().isBlank()
                ? LocalDate.now().withDayOfMonth(1)
                : com.ses.common.util.DateUtils.parseYearMonth(record.getWorkMonth()).atDay(1);
        // 対象月の要員会計履歴を正とする（#681。以前はアカウント連携しか見ず、連携の無い
        // 大半の要員の過去月がorganization_id=NULLで凍結され、組織scopeから全滅した）。
        // 対象月が初期履歴（登録・投入日開始）より前なら初期履歴の組織で凍結する（#731/#732。
        // 登録が遅れた要員の過去月が未配賦のまま組織マネージャーから見えなくなっていた）。
        // 履歴行がある場合はUNKNOWN/NULLも履歴値そのものとして扱い、連携・現在値で補完しない。
        com.ses.entity.EngineerAccountingHistory history = engineerAccountingHistoryMapper == null
                || contract.getEngineerId() == null ? null
                : engineerAccountingHistoryMapper.selectAtOrInitial(contract.getEngineerId(), asOf);
        Long organizationId = history == null || "UNKNOWN".equals(history.getOrganizationHistoryStatus())
                ? null : history.getOrganizationId();
        if (history == null && engineerAccountLinkMapper != null && userOrganizationMapper != null
                && contract.getEngineerId() != null) {
            com.ses.entity.EngineerAccountLink link = engineerAccountLinkMapper
                    .selectByEngineerIdAndTenant(contract.getEngineerId(), tenantId);
            if (link != null && link.getSysUserId() != null) {
                organizationId = userOrganizationMapper.selectPrimaryOrganizationIdByTenant(
                        tenantId, link.getSysUserId(), asOf);
            }
        }
        // 直接所属しか持たない要員は当月分だけ現在マスタを使う。過去月に履歴が
        // 無い場合は誤った現組織へ付け替えず「未配賦」のまま凍結する。
        if (history == null && organizationId == null && engineer != null
                && !YearMonth.from(asOf).isBefore(YearMonth.now())) {
            organizationId = engineer.getOrganizationId();
        }
        // 原価部門は組織と違い契約単位の指定が正（PR #693 review）。#681 は組織の回復が目的で、
        // 履歴行があるだけで契約の原価部門を要員の原価部門（やNULL）へ置き換えない。
        // 当月以降は従来どおり契約→要員（凍結しない snapshot 経路と同じ順）で、どちらにも
        // 無い時だけ対象月の履歴で補う。過去月は現在の契約・要員マスタを使わず履歴だけを見る。
        boolean currentOrLater = !YearMonth.from(asOf).isBefore(YearMonth.now());
        Long costCenterId = currentOrLater ? contract.getCostCenterId() : null;
        if (costCenterId == null && currentOrLater && engineer != null) {
            costCenterId = engineer.getCostCenterId();
        }
        if (costCenterId == null && history != null) {
            costCenterId = history.getCostCenterId();
        }
        record.setOrganizationId(organizationId);
        record.setCostCenterId(costCenterId);
        record.setAccountingDimensionFrozen(1);
    }

    /**
     * BP要員の確定実績1件についてBP支払を生成または同期する（confirmMonth と approve の共通合流点）。
     * 未生成なら1階層目を作成、既存があれば syncRootBpAmount で金額同期する（二重実装禁止）。
     * 新規生成は常に有効な bpCompanyId + 名称snapshot を必須とする（S06-P1-01）。
     */
    private void generateOrSyncBpFor(WorkRecord record) {
        if (record.getPaymentAmount() == null) {
            return;
        }
        Long count = bpPaymentMapper.selectCount(new QueryWrapper<BpPayment>()
                .eq("work_record_id", record.getId()));
        if (count == 0) {
            ResolvedBpPayee payee = resolveBpPayeeForWorkRecord(record);
            BpPayment bp = new BpPayment();
            bp.setWorkRecordId(record.getId());
            bp.setLayerOrder(1);
            bp.setAmount(record.getPaymentAmount());
            bp.setStatus("未払");
            bp.setBpCompanyId(payee.bpCompanyId());
            bp.setBpCompanyNameSnapshot(payee.nameSnapshot());
            bp.setPayeeCompanyName(payee.nameSnapshot());
            bp.setCompanyBearsPaymentFlag(1);
            // 確定した実績の原価部門を引き継ぐ。承認の経路は原価部門の組織を先に見る（#1892）。
            bp.setCostCenterId(record.getCostCenterId());
            Long glEntityId = applyGlBpTaxSnapshot(record, bp);
            bpPaymentMapper.insert(bp);
            if (isGlEnabled() && glAutoPostingService != null && glEntityId != null) {
                glAutoPostingService.enqueue(AccountingTenantContextHolder.requireTenantContext(), glEntityId,
                        com.ses.service.gl.GlAutoPostingService.SRC_BP_PAYMENT, bp.getId(),
                        com.ses.service.gl.GlAutoPostingService.EVT_BP_ACCRUED,
                        bp.getServiceEndDate(), null, com.ses.common.util.SecurityUtils.currentUserId());
            }
        } else {
            // 既存のBP支払がある(入力中段階で手動登録済み等)。1階層目(parent NULL)の金額が
            // 最新の payment_amount とずれていれば、未払なら追従更新し、支払済なら更新せず通知する。
            syncRootBpAmount(record);
        }
    }

    private boolean isGlEnabled() {
        return generalLedgerProperties != null && generalLedgerProperties.isEnabled();
    }

    /** #1571: スイッチON時のみ、役務提供終了日・税額・インボイス登録状況・経過措置控除割合をスナップショット保存する。 */
    private Long applyGlBpTaxSnapshot(WorkRecord record, BpPayment bp) {
        if (!isGlEnabled() || bp.getAmount() == null) {
            return null;
        }
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        Contract contract = record.getContractId() == null ? null : contractMapper.selectByIdForTenant(record.getContractId(), tenantId);
        Long entityId = contract == null ? null : contract.getLegalEntityId();
        LocalDate serviceEndDate = glRevenueDateResolver != null
                ? glRevenueDateResolver.resolveFromWorkRecord(record.getId(), tenantId)
                : (record.getWorkMonth() == null ? null : YearMonth.parse(record.getWorkMonth()).atEndOfMonth());
        if (serviceEndDate == null) {
            return entityId;
        }
        com.ses.entity.gl.GlSetting setting = (glSettingMapper == null || entityId == null) ? null
                : glSettingMapper.selectEffective(tenantId, entityId, serviceEndDate);
        if (setting == null && glSettingMapper != null && entityId != null) {
            setting = glSettingMapper.selectLatest(tenantId, entityId);
        }
        RoundingMode mode = com.ses.service.gl.GlTaxCalculator.parseRoundingMode(
                setting == null ? null : setting.getTaxRoundingMode());
        BigDecimal rate = new BigDecimal("0.1000");
        BigDecimal taxAmt = bp.getAmount().multiply(rate).setScale(0, mode);
        com.ses.entity.BpCompany company = (bpCompanyMapper == null || bp.getBpCompanyId() == null) ? null
                : bpCompanyMapper.selectById(bp.getBpCompanyId());
        boolean registered = com.ses.service.gl.GlBpTaxCalculator.isInvoiceRegisteredAsOf(company, serviceEndDate);
        BigDecimal deductibleRatio = BigDecimal.ONE;
        boolean ratioResolved = true;
        if (taxAmt.signum() > 0 && !registered) {
            if (glFoundationService == null) {
                deductibleRatio = null;
                ratioResolved = false;
            } else {
                try {
                    BigDecimal resolved = glFoundationService.resolveTaxCode(tenantId, "PUR_10_NO_INV", serviceEndDate)
                            .getDeductibleRatio();
                    if (resolved == null) {
                        deductibleRatio = null;
                        ratioResolved = false;
                    } else {
                        deductibleRatio = resolved;
                    }
                } catch (RuntimeException ex) {
                    // 中8: 経過措置割合を引けない場合は100%控除・確認済にせず、未確認のまま止める
                    log.warn("[BP自動仕訳] 経過措置控除割合の解決に失敗（未確認に設定）: bpCompanyId={} err={}",
                            bp.getBpCompanyId(), ex.getMessage());
                    deductibleRatio = null;
                    ratioResolved = false;
                }
            }
        }
        bp.setTaxRate(rate);
        bp.setTaxAmount(taxAmt);
        bp.setTaxInclusiveAmount(bp.getAmount().add(taxAmt));
        bp.setTaxConfirmedFlag(ratioResolved ? 1 : 0);
        bp.setTaxAmountFromInvoice(0);
        bp.setServiceEndDate(serviceEndDate);
        bp.setInvoiceRegNoSnapshot(company == null ? null : company.getInvoiceRegistrationNumber());
        bp.setInvoiceRegisteredFlag(registered ? 1 : 0);
        bp.setDeductibleRatio(deductibleRatio);
        bp.setTransitionalMeasureFlag((!registered && taxAmt.signum() > 0) ? 1 : 0);
        return entityId;
    }

    /**
     * 勤怠に紐づく契約要員の所属BPから支払先を解決する。
     * 所属未設定・マスタ欠落は会社名自由入力へフォールバックせず拒否する。
     */
    private ResolvedBpPayee resolveBpPayeeForWorkRecord(WorkRecord record) {
        if (record.getContractId() == null
                || engineerBpAffiliationService == null
                || bpCompanyMapper == null) {
            throw BusinessException.of(400, "error.bpPayment.bpCompanyRequired");
        }
        Contract contract = contractMapper.selectByIdForTenant(record.getContractId(),
                AccountingTenantContextHolder.requireTenantContext());
        if (contract == null || contract.getEngineerId() == null) {
            throw BusinessException.of(400, "error.bpPayment.bpCompanyRequired");
        }
        LocalDate asOf = record.getWorkMonth() == null || record.getWorkMonth().isBlank()
                ? LocalDate.now()
                : com.ses.common.util.DateUtils.parseYearMonth(record.getWorkMonth()).atEndOfMonth();
        com.ses.entity.EngineerBpAffiliation affiliation =
                engineerBpAffiliationService.getActiveAffiliationAsOf(contract.getEngineerId(), asOf);
        if (affiliation == null || affiliation.getBpCompanyId() == null) {
            com.ses.entity.Engineer engineer = engineerMapper == null ? null
                    : engineerMapper.selectByIdForTenant(contract.getEngineerId(),
                            AccountingTenantContextHolder.requireTenantContext());
            String engineerName = engineer == null ? "-" : engineer.getFullName();
            // 所属そのものはあるが対象月を覆っていない場合（開始日が対象月より後・
            // 終了日が対象月より前）は、「未設定」ではなく対象月と期間確認を案内する（#1659）。
            java.util.List<com.ses.entity.EngineerBpAffiliation> history =
                    engineerBpAffiliationService.getAffiliationHistory(contract.getEngineerId());
            if (history != null && !history.isEmpty()) {
                throw BusinessException.of(400, "error.bpPayment.noBpAffiliationForMonth",
                        engineerName, java.time.YearMonth.from(asOf).toString());
            }
            throw BusinessException.of(400, "error.bpPayment.noBpAffiliation", engineerName);
        }
        com.ses.entity.BpCompany company = bpCompanyMapper.selectById(affiliation.getBpCompanyId());
        if (company == null || !org.springframework.util.StringUtils.hasText(company.getLegalName())) {
            throw BusinessException.of(400, "error.bpPayment.bpCompanyInvalid");
        }
        return new ResolvedBpPayee(company.getId(), company.getLegalName());
    }

    private record ResolvedBpPayee(Long bpCompanyId, String nameSnapshot) {}

    /**
     * 自動生成1階層目(parent_payment_id IS NULL)のBP支払金額を最新の payment_amount に同期する。
     * 未払の1階層目のみ更新し、支払済で不一致の場合は更新せず warn ログ + 通知に留める(確定済み金額を保護)。
     */
    private void syncRootBpAmount(WorkRecord record) {
        List<BpPayment> roots = bpPaymentMapper.selectList(new QueryWrapper<BpPayment>()
                .eq("work_record_id", record.getId())
                .isNull("parent_payment_id")
                .eq("layer_order", 1));
        for (BpPayment root : roots) {
            if (root.getAmount() == null || root.getAmount().compareTo(record.getPaymentAmount()) == 0) {
                continue;
            }
            if ("未払".equals(root.getStatus())) {
                UpdateWrapper<BpPayment> uw = new UpdateWrapper<BpPayment>()
                        .eq("id", root.getId())
                        .eq("status", "未払")
                        .set("amount", record.getPaymentAmount())
                        .setSql("version = version + 1");
                Long glEntityId = null;
                boolean fromInvoice = Integer.valueOf(1).equals(root.getTaxAmountFromInvoice());
                if (!isGlEnabled()) {
                    // 税抜額が変われば保存済みの税額・税込額は古くなる。会計帳簿が
                    // 後で有効化されても古い税込額で計上しないよう未確認に戻す（#1565）。
                    uw.set("tax_confirmed_flag", 0);
                }
                if (isGlEnabled()) {
                    if (fromInvoice) {
                        // 中8: 請求書から転記した税額がある行は10%で上書きせず、未確認に戻して再確認を促す
                        Contract contract = record.getContractId() == null ? null
                                : contractMapper.selectByIdForTenant(record.getContractId(),
                                        AccountingTenantContextHolder.requireTenantContext());
                        glEntityId = contract == null ? null : contract.getLegalEntityId();
                        uw.set("tax_confirmed_flag", 0);
                    } else {
                        BpPayment snap = new BpPayment();
                        snap.setAmount(record.getPaymentAmount());
                        snap.setBpCompanyId(root.getBpCompanyId());
                        glEntityId = applyGlBpTaxSnapshot(record, snap);
                        if (snap.getTaxAmount() != null) {
                            uw.set("tax_rate", snap.getTaxRate())
                                    .set("tax_amount", snap.getTaxAmount())
                                    .set("tax_inclusive_amount", snap.getTaxInclusiveAmount())
                                    .set("tax_confirmed_flag", snap.getTaxConfirmedFlag())
                                    .set("service_end_date", snap.getServiceEndDate())
                                    .set("invoice_reg_no_snapshot", snap.getInvoiceRegNoSnapshot())
                                    .set("invoice_registered_flag", snap.getInvoiceRegisteredFlag())
                                    .set("deductible_ratio", snap.getDeductibleRatio())
                                    .set("transitional_measure_flag", snap.getTransitionalMeasureFlag());
                        }
                        root.setServiceEndDate(snap.getServiceEndDate());
                        root.setTaxConfirmedFlag(snap.getTaxConfirmedFlag());
                    }
                }
                int updated = bpPaymentMapper.update(null, uw);
                if (updated == 0) {
                    throw BusinessException.of("error.common.optimisticLock");
                }
                if (isGlEnabled() && glAutoPostingService != null && glEntityId != null) {
                    String tenantId = AccountingTenantContextHolder.requireTenantContext();
                    Long actorId = com.ses.common.util.SecurityUtils.currentUserId();
                    // 中2: 未確認に戻った時も必ず EVT_BP_ACCRUAL_REPLACE を出し、取消のみ先行させて原価を消さず止まった一覧に残す
                    glAutoPostingService.enqueue(tenantId, glEntityId,
                            com.ses.service.gl.GlAutoPostingService.SRC_BP_PAYMENT, root.getId(),
                            com.ses.service.gl.GlAutoPostingService.EVT_BP_ACCRUAL_REPLACE,
                            root.getServiceEndDate(), null, actorId);
                }
            } else {
                log.warn("支払済BP支払(id={})の金額 {} が最新の支払額 {} と不一致ですが、確定済みのため更新しません",
                        root.getId(), root.getAmount(), record.getPaymentAmount());
                publishToRecordOrganizations(record,
                        "BP_AMOUNT_MISMATCH",
                        "BP支払金額の不一致",
                        "[\"notification.msg.BP_AMOUNT_MISMATCH\", \"" + root.getId() + "\"]",
                        com.ses.common.constant.NotificationLinks.bpPayment(record.getWorkMonth(), root.getId()),
                        "bp-amount-mismatch-" + root.getId());
            }
        }
    }

    /** 確定解除の理由の上限。監査ログ after_state（VARCHAR(255)）へ理由全文を残せる長さに限る（#1111）。 */
    static final int REOPEN_REASON_MAX_LENGTH = 200;

    /** 解除理由の必須・上限検証（#1111）。画面の入力検証に頼らず、API直呼びでも理由なし解除を通さない。 */
    private static String requireReopenReason(String reason) {
        String trimmed = reason == null ? "" : reason.trim();
        if (trimmed.isEmpty()) {
            throw BusinessException.of(400, "error.workRecord.reopenReasonRequired");
        }
        if (trimmed.length() > REOPEN_REASON_MAX_LENGTH) {
            throw BusinessException.of(400, "error.workRecord.reopenReasonTooLong");
        }
        return trimmed;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void reopenMonth(String workMonth, String reason) {
        String reopenReason = requireReopenReason(reason);
        com.ses.common.util.DateUtils.parseYearMonth(workMonth);
        checkClosing(workMonth);
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        List<WorkRecord> initialRecords = baseMapper.selectByWorkMonthAndStatusesForTenant(
                workMonth, List.of("確定"), tenantId);

        if (initialRecords.isEmpty()) {
            // 確定行が無い月に「解除しました」と返さない（#1111。画面の成功表示と実態を一致させる）。
            throw BusinessException.of(409, "error.workRecord.reopenNotConfirmed");
        }

        List<Long> contractIds = initialRecords.stream().map(WorkRecord::getContractId).distinct().sorted().collect(Collectors.toList());
        for (Long cid : contractIds) {
            if (contractMapper.selectByIdForUpdateForTenant(cid, tenantId) == null) {
                throw BusinessException.of(404, "error.workRecord.notFound2");
            }
        }

        List<Long> recordIds = initialRecords.stream().map(WorkRecord::getId).sorted().collect(Collectors.toList());
        List<WorkRecord> records = recordIds.stream()
                .map(id -> baseMapper.selectByIdForUpdateForTenant(id, tenantId))
                .filter(r -> r != null && "確定".equals(r.getStatus()))
                .collect(Collectors.toList());

        if (records.isEmpty()) {
            throw BusinessException.of(409, "error.workRecord.reopenNotConfirmed");
        }
        reopenRecords(records, workMonth, reopenReason, null, tenantId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void reopenOne(Long workRecordId, String workMonth, String reason) {
        String reopenReason = requireReopenReason(reason);
        com.ses.common.util.DateUtils.parseYearMonth(workMonth);
        if (workRecordId == null) {
            throw BusinessException.of(404, "error.workRecord.notFound2");
        }
        checkClosing(workMonth);
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        // ロック順序は月次解除と同じ Contract -> WorkRecord。契約IDの特定だけ先に読む（契約IDは不変）。
        WorkRecord target = baseMapper.selectByIdForTenant(workRecordId, tenantId);
        if (target == null || !workMonth.equals(target.getWorkMonth())) {
            throw BusinessException.of(404, "error.workRecord.notFound2");
        }
        if (contractMapper.selectByIdForUpdateForTenant(target.getContractId(), tenantId) == null) {
            throw BusinessException.of(404, "error.workRecord.notFound2");
        }
        WorkRecord record = baseMapper.selectByIdForUpdateForTenant(workRecordId, tenantId);
        if (record == null || !workMonth.equals(record.getWorkMonth())) {
            throw BusinessException.of(404, "error.workRecord.notFound2");
        }
        if (!"確定".equals(record.getStatus())) {
            throw BusinessException.of(409, "error.workRecord.reopenNotConfirmed");
        }
        reopenRecords(List.of(record), workMonth, reopenReason, workRecordId, tenantId);
    }

    /**
     * 確定解除の共通本体（月次・1件共通。#1111）。対象行は呼び出し側で
     * Contract -> WorkRecord の順に FOR UPDATE 済みであること。
     * 請求済み・支払済BP・手動BP階層・検収済みのガードは対象範囲によらず同じに効かせる。
     */
    private void reopenRecords(List<WorkRecord> records, String workMonth, String reason,
                               Long referenceId, String tenantId) {
        if (auditLogService == null) {
            // 理由を残せない状態で解除だけ進めない（監査必須・fail-closed）。
            throw new IllegalStateException("確定解除の監査を記録できません");
        }
        // 検収済みwork recordの再openには検収取消承認が必要（R3.4）。
        for (WorkRecord record : records) {
            assertAcceptanceNotAccepted(record.getContractId(), record.getWorkMonth());
        }

        List<Long> ids = records.stream().map(WorkRecord::getId).collect(Collectors.toList());

        List<String> nos = invoiceItemMapper.selectActiveInvoiceNosByWorkRecordIds(ids);
        if (!nos.isEmpty()) {
            throw BusinessException.of("error.workRecord.invoicedDelete2", String.join(", ", nos));
        }

        Long paidCount = bpPaymentMapper.selectCount(new QueryWrapper<BpPayment>()
                .in("work_record_id", ids)
                .eq("status", "支払済"));
        if (paidCount > 0) {
            throw BusinessException.of("error.workRecord.paidBpDelete", paidCount);
        }

        // 手動登録された多段BP階層(2次請以降=layer_order>1、または親を持つ行)は自動再生成で復元できないため、
        // 未払であっても黙って物理削除せず、存在すれば解除を拒否する(手動データの破壊防止)。
        List<BpPayment> manualTiers = bpPaymentMapper.selectList(new QueryWrapper<BpPayment>()
                .in("work_record_id", ids)
                .eq("status", "未払")
                .and(w -> w.gt("layer_order", 1).or().isNotNull("parent_payment_id")));
        if (!manualTiers.isEmpty()) {
            throw BusinessException.of("error.workRecord.manualBpDelete", manualTiers.size());
        }

        for (WorkRecord record : records) {
            if (baseMapper.updateToInputForTenant(record.getId(), record.getVersion(), tenantId) != 1) {
                throw BusinessException.of(409, "error.common.optimisticLock");
            }
            record.setStatus("入力中");
        }

        if (isGlEnabled() && glAutoPostingService != null) {
            List<BpPayment> deletingBps = bpPaymentMapper.selectList(new QueryWrapper<BpPayment>()
                    .in("work_record_id", ids)
                    .eq("status", "未払"));
            if (deletingBps != null) {
                Map<Long, WorkRecord> recordById = records.stream()
                        .collect(Collectors.toMap(WorkRecord::getId, r -> r, (a, b) -> a));
                Long actorId = com.ses.common.util.SecurityUtils.currentUserId();
                for (BpPayment bp : deletingBps) {
                    WorkRecord wr = recordById.get(bp.getWorkRecordId());
                    Contract c = (wr == null || wr.getContractId() == null) ? null
                            : contractMapper.selectByIdForTenant(wr.getContractId(), tenantId);
                    Long entityId = c == null ? null : c.getLegalEntityId();
                    if (entityId != null) {
                        glAutoPostingService.enqueue(tenantId, entityId,
                                com.ses.service.gl.GlAutoPostingService.SRC_BP_PAYMENT, bp.getId(),
                                com.ses.service.gl.GlAutoPostingService.EVT_BP_ACCRUAL_CANCELLED,
                                bp.getServiceEndDate(), null, actorId);
                    }
                }
            }
        }
        bpPaymentMapper.delete(new QueryWrapper<BpPayment>()
                .in("work_record_id", ids)
                .eq("status", "未払"));

        // 理由は解除と同じトランザクションで必須監査へ残す（#1111）。
        // ApiAuditFilter の通常監査は理由を持たないため、こちらが理由の正本になる。
        com.ses.entity.AuditLog entry = new com.ses.entity.AuditLog();
        entry.setUsername(com.ses.common.util.SecurityUtils.currentUsername());
        entry.setMethod("POST");
        entry.setUri("/api/work-records/reopen");
        entry.setStatus(200);
        entry.setApplicationCode("WORK_RECORD_REOPEN");
        entry.setSuccessFlag(true);
        entry.setReferenceType("WORK_RECORD");
        entry.setReferenceId(referenceId);
        entry.setActorType(com.ses.common.audit.ActorType.HUMAN.name());
        entry.setConfirmationSource(com.ses.common.audit.ConfirmationSource.MANUAL_API.name());
        entry.setHumanUserId(com.ses.common.util.SecurityUtils.currentUserId());
        entry.setCorrelationId(java.util.UUID.randomUUID().toString());
        entry.setBeforeState("確定 " + workMonth + " " + records.size() + "件");
        entry.setAfterState("入力中 理由: " + reason);
        auditLogService.recordDomainEventRequired(entry);
    }

    /**
     * 検収済み・提出済み work record の再open/金額変更を拒否する（R3.4, R9-P1-03）。
     * ロック獲得順序: Step 1 Contract FOR UPDATE -> Step 2 WorkRecord FOR UPDATE -> Step 3 Acceptance FOR UPDATE。
     */
    private void assertAcceptanceNotAccepted(Long contractId, String workMonth) {
        if (acceptanceMapper == null || contractId == null || workMonth == null) {
            return;
        }
        com.ses.entity.Acceptance acceptance = acceptanceMapper.selectByContractAndMonthForUpdate(contractId, workMonth);
        if (acceptance != null) {
            if ("検収済".equals(acceptance.getStatus())) {
                throw BusinessException.of(409, "error.acceptance.approvalRequiredForEdit");
            }
            if ("提出済".equals(acceptance.getStatus())) {
                throw BusinessException.of(409, "error.acceptance.alreadySubmittedOrAccepted");
            }
        }
    }

    // ===== 要員セルフサービス勤怠（engineer-self-service-timesheet / P1） =====

    @Override
    @Transactional(rollbackFor = Exception.class)
    public WorkRecord saveDaily(Long contractId, String workMonth, WorkRecordDaily daily) {
        // DTO検証を通らない入口（PWA等）でも必須欠落を500（NPE）にせず項目別400にする（#855）。
        if (contractId == null) {
            throw BusinessException.of(400, "error.workRecord.dailyContractRequired");
        }
        if (workMonth == null || workMonth.isBlank()) {
            throw BusinessException.of(400, "error.workRecord.dailyWorkMonthRequired");
        }
        if (daily == null || daily.getWorkDate() == null) {
            throw BusinessException.of(400, "error.workRecord.dailyWorkDateRequired");
        }
        // t_work_record_daily.remarks は VARCHAR(200)。超過をDB例外（500）にせず入力エラー（400）にする（#467）。
        if (daily != null && daily.getRemarks() != null && daily.getRemarks().length() > 200) {
            throw BusinessException.of(400, "error.workRecord.dailyRemarksTooLong");
        }
        // まだ来ていない月の日次実績は入力できない（#737。当月は可）。
        assertMonthNotFuture(workMonth);
        checkClosing(workMonth);
        if (!YearMonth.from(daily.getWorkDate()).equals(com.ses.common.util.DateUtils.parseYearMonth(workMonth))) {
            throw BusinessException.of("error.workRecord.invalidMonth");
        }
        // 当月でも今日より後の日は実績として入力できない（#887。当日・過去日は可）。
        // マイ勤怠・PWAのどちらの入口でもここで止める。月単位の未来月判定（#737）の次に置き、
        // 翌月以降は従来どおり未来月エラーにする。
        com.ses.common.util.DateUtils.assertDateNotFuture(daily.getWorkDate(), today(),
                "error.workRecord.futureDate");
        
        Contract contract = contractMapper.selectByIdForUpdateForTenant(contractId,
                AccountingTenantContextHolder.requireTenantContext());
        if (contract == null) {
            throw BusinessException.of("error.workRecord.noContract");
        }
        WorkRecord record = baseMapper.selectByContractIdAndMonthForUpdateForTenant(contractId, workMonth,
                AccountingTenantContextHolder.requireTenantContext());
        assertContractScope(contract, workMonth, record);
        assertAcceptanceNotAccepted(contractId, workMonth);


        if (contract.getStartDate() != null && daily.getWorkDate().isBefore(contract.getStartDate())) {
            throw BusinessException.of("error.workRecord.contractNotBillable");
        }
        if (contract.getEndDate() != null && daily.getWorkDate().isAfter(contract.getEndDate())) {
            throw BusinessException.of("error.workRecord.contractNotBillable");
        }
        if (daily.getStartTime() == null || daily.getEndTime() == null) {
            throw BusinessException.of("error.workRecord.dailyInvalidTime");
        }
        if (daily.getBreakMinutes() == null) {
            daily.setBreakMinutes(0);
        }
        if (daily.getBreakMinutes() < 0 || daily.getBreakMinutes() > 1440) {
            // #855: PWA経由などDTO検証を通らない入口でも項目が分かる文言にする。
            throw BusinessException.of(400, "error.workRecord.dailyBreakMinutesRange");
        }



        if (record != null && "確定".equals(record.getStatus())) {
            throw BusinessException.of("error.workRecord.confirmedEdit2");
        }
        if (record != null && "提出済".equals(record.getStatus())) {
            throw BusinessException.of("error.workRecord.submittedEdit");
        }

        BigDecimal worked = computeWorkedHours(daily);

        // レコードが無ければ日次由来で作成（合計0で採番・期間検証を通す）。
        if (record == null) {
            record = saveHoursInternal(contractId, workMonth, BigDecimal.ZERO, null, true);
        }

        WorkRecordDaily existing = workRecordDailyMapper.selectOne(new QueryWrapper<WorkRecordDaily>()
                .eq("work_record_id", record.getId())
                .eq("work_date", daily.getWorkDate()));
        if (existing == null) {
            daily.setId(null);
            daily.setWorkRecordId(record.getId());
            daily.setWorkedHours(worked);
            daily.setBreakMinutes(daily.getBreakMinutes() != null ? daily.getBreakMinutes() : 0);
            workRecordDailyMapper.insert(daily);
        } else {
            existing.setStartTime(daily.getStartTime());
            existing.setEndTime(daily.getEndTime());
            existing.setBreakMinutes(daily.getBreakMinutes() != null ? daily.getBreakMinutes() : 0);
            existing.setWorkedHours(worked);
            existing.setRemarks(daily.getRemarks());
            workRecordDailyMapper.updateById(existing);
        }

        // 合計を再計算し既存精算ロジックへ連動する。
        BigDecimal total = sumDaily(record.getId());
        return saveHoursInternal(contractId, workMonth, total, record.getRemarks(), true);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteDaily(Long contractId, String workMonth, LocalDate workDate) {
        checkClosing(workMonth);
        Contract contract = contractMapper.selectByIdForUpdateForTenant(contractId,
                AccountingTenantContextHolder.requireTenantContext());
        if (contract == null) {
            throw BusinessException.of("error.workRecord.noContract");
        }
        WorkRecord record = baseMapper.selectByContractIdAndMonthForUpdateForTenant(contractId, workMonth,
                AccountingTenantContextHolder.requireTenantContext());
        if (record == null) {
            return;
        }
        if ("確定".equals(record.getStatus())) {
            throw BusinessException.of("error.workRecord.confirmedEdit2");
        }
        if ("提出済".equals(record.getStatus())) {
            throw BusinessException.of("error.workRecord.submittedEdit");
        }
        workRecordDailyMapper.delete(new QueryWrapper<WorkRecordDaily>()
                .eq("work_record_id", record.getId())
                .eq("work_date", workDate));
        BigDecimal total = sumDaily(record.getId());
        saveHoursInternal(contractId, workMonth, total, record.getRemarks(), true);
    }

    @Override
    public List<WorkRecordDaily> listDaily(Long workRecordId) {
        assertAllowed(workRecordId);
        return workRecordDailyMapper.selectList(new QueryWrapper<WorkRecordDaily>()
                .eq("work_record_id", workRecordId)
                .orderByAsc("work_date"));
    }

    private BigDecimal sumDaily(Long workRecordId) {
        BigDecimal total = BigDecimal.ZERO;
        for (WorkRecordDaily d : listDaily(workRecordId)) {
            if (d.getWorkedHours() != null) {
                total = total.add(d.getWorkedHours());
            }
        }
        return total;
    }

    /** 開始/終了/休憩、または直接入力の稼働時間から worked_hours を確定・検証する。 */
    private BigDecimal computeWorkedHours(WorkRecordDaily daily) {
        BigDecimal hours;
        if (daily.getStartTime() != null && daily.getEndTime() != null) {
            long minutes = Duration.between(daily.getStartTime(), daily.getEndTime()).toMinutes();
            if (minutes < 0) {
                minutes += 24 * 60; // 翌日跨ぎ対応
            }
            minutes -= (daily.getBreakMinutes() != null ? daily.getBreakMinutes() : 0);
            if (minutes < 0) {
                throw BusinessException.of("error.workRecord.dailyInvalidTime");
            }
            hours = BigDecimal.valueOf(minutes).divide(BigDecimal.valueOf(60), 2, RoundingMode.HALF_UP);
        } else if (daily.getWorkedHours() != null) {
            hours = daily.getWorkedHours();
        } else {
            throw BusinessException.of("error.workRecord.dailyInvalidTime");
        }
        if (hours.signum() < 0 || hours.compareTo(BigDecimal.valueOf(24)) > 0) {
            throw BusinessException.of("error.workRecord.dailyInvalidTime");
        }
        return hours;
    }

    private void requireTransition(WorkRecord record, String newStatus) {
        if (!ALLOWED_STATUS.getOrDefault(record.getStatus(), Set.of()).contains(newStatus)) {
            throw BusinessException.of("error.workRecord.statusTransitionInvalid",
                    record.getStatus(), newStatus);
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void submitByMonth(Long contractId, String workMonth) {
        // 未来月の提出は、0h提出で新規行を作る前に拒否する（#737）。
        assertMonthNotFuture(workMonth);
        checkClosing(workMonth);
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        WorkRecord w = baseMapper.selectByContractIdAndMonthForTenant(contractId, workMonth, tenantId);
        if (w == null) {
            // 0h提出も契約期間・状態検証済みの内部保存経路を通す（R3R-15）。
            w = saveHoursInternal(contractId, workMonth, BigDecimal.ZERO, null, false);
        }
        submit(w.getId());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void submit(Long workRecordId) {
        assertAllowed(workRecordId);
        WorkRecord record = this.getById(workRecordId);
        if (record == null) {
            throw BusinessException.of("error.workRecord.notFound2");
        }
        checkClosing(record.getWorkMonth());

        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        Contract contract = contractMapper.selectByIdForUpdateForTenant(record.getContractId(), tenantId);
        if (contract == null) {
            throw BusinessException.of("error.workRecord.noContract");
        }
        record = baseMapper.selectByIdForTenant(workRecordId, tenantId); // 再取得して最新状態を反映
        if (record == null) {
            throw BusinessException.of(404, "error.workRecord.notFound2");
        }

        requireTransition(record, "提出済");
        // 未来月の実績は提出できない（#737。既存の未来月行の後始末は削除・差戻しで）。
        assertMonthNotFuture(record.getWorkMonth());
        // 月総時間を超える既存行も提出させない（#1124）。
        assertActualHoursWithinMonth(record.getWorkMonth(), record.getActualHours());
        // 当月でも今日より後の日の行を含む実績は提出できない（#887）。
        // 代理提出（submitOnBehalf）・月指定提出（submitByMonth）もここを通る。
        assertNoFutureDaily(workRecordId);
        // 条件付きUPDATE（CAS）。再提出で差戻しコメントをクリアする（R3R-10/R3R-12）。
        int updated = baseMapper.updateToSubmittedForTenant(workRecordId, record.getVersion(), tenantId);
        if (updated != 1) {
            throw BusinessException.of(409, "error.workRecord.concurrentModified");
        }
        publishToRecordOrganizations(record,
                "TIMESHEET_SUBMITTED",
                "勤怠が提出されました",
                "[\"notification.msg.TIMESHEET_SUBMITTED\", \"" + record.getWorkMonth() + "\"]",
                NotificationLinks.workRecord(record.getWorkMonth(), record.getContractId()),
                "timesheet-submitted-" + record.getId() + "-" + System.currentTimeMillis());
    }

    /**
     * ログイン紐付けの無い要員の代理提出（#733）。紐付けのある要員は本人の
     * マイ勤怠から提出するため、代理提出では拒否する。組織・担当scopeは
     * {@link #submit} と同じく assertAllowed で検証する。呼出元のロール制限
     * （管理者・営業・マネージャー）はcontrollerの {@code @PreAuthorize} が担う。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void submitOnBehalf(Long workRecordId) {
        assertAllowed(workRecordId);
        WorkRecord record = this.getById(workRecordId);
        if (record == null) {
            throw BusinessException.of(404, "error.workRecord.notFound2");
        }
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        Contract contract = contractMapper.selectByIdForUpdateForTenant(record.getContractId(), tenantId);
        if (contract == null || contract.getEngineerId() == null) {
            throw BusinessException.of("error.workRecord.noContract");
        }
        com.ses.entity.EngineerAccountLink link = engineerAccountLinkMapper == null ? null
                : engineerAccountLinkMapper.selectByEngineerIdAndTenant(contract.getEngineerId(), tenantId);
        if (link != null && link.getSysUserId() != null) {
            throw BusinessException.of(400, "error.workRecord.proxySubmitLinked");
        }
        submit(workRecordId);
    }

    private void publishToRecordOrganizations(WorkRecord record, String type, String title, String message,
                                              String linkUrl, String dedupeKey) {
        if (record == null || record.getContractId() == null) {
            return;
        }
        List<Long> organizationIds = contractMapper.selectOrganizationIdsByContractIds(
                List.of(record.getContractId()), AccountingTenantContextHolder.requireTenantContext());
        if (organizationIds == null) {
            return;
        }
        for (Long organizationId : organizationIds) {
            notificationService.publishToOrganization(organizationId, type, title, message, linkUrl,
                    dedupeKey + "#o" + organizationId);
        }
    }

    /**
     * 確定操作ユーザー・表示名・確定日時を記録する（#858項目8）。
     * 表示名は確定時点の real_name を snapshot し、後日の改名で作業報告書が
     * 変わらないようにする。認証ユーザーが解決できない場合（バッチ等）は
     * ID・名前を NULL のまま確定日時だけを残す。
     */
    private void recordConfirmer(WorkRecord record, String tenantId) {
        Long userId = com.ses.common.util.SecurityUtils.currentUserId();
        String name = null;
        if (userId != null && sysUserMapper != null) {
            com.ses.entity.SysUser user = sysUserMapper.selectById(userId);
            if (user != null && (user.getTenantId() == null || tenantId.equals(user.getTenantId()))) {
                name = user.getRealName() != null && !user.getRealName().isBlank()
                        ? user.getRealName().trim() : user.getUsername();
            } else {
                // 別tenantのユーザーを確定者として残さない
                userId = null;
            }
        }
        LocalDateTime now = LocalDateTime.now();
        baseMapper.updateConfirmerForTenant(record.getId(), userId, name, now, tenantId);
        record.setConfirmedBy(userId);
        record.setConfirmedByName(name);
        record.setConfirmedAt(now);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void approve(Long workRecordId) {
        assertAllowed(workRecordId);
        WorkRecord record = this.getById(workRecordId);
        if (record == null) {
            throw BusinessException.of("error.workRecord.notFound2");
        }
        checkClosing(record.getWorkMonth());
        // 単件承認（＝確定）も月次確定と同じく未来月を拒否する（#621）。
        assertMonthNotFuture(record.getWorkMonth());
        // 月総時間を超える既存行も承認（確定）させない（#1124。提出済の時間は編集不可で安定）。
        assertActualHoursWithinMonth(record.getWorkMonth(), record.getActualHours());
        // 今日より後の日の行を含む実績は承認（確定）できない（#887）。
        // 提出済の実績へ日次行は追加できないため、ここでの判定で競合しない。
        assertNoFutureDaily(workRecordId);

        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        Contract contract = contractMapper.selectByIdForUpdateForTenant(record.getContractId(), tenantId);
        if (contract == null) {
            throw BusinessException.of("error.workRecord.noContract");
        }
        // Contractロック後に再度行ロックを取得して、月次締めや他者との競合を防ぐ（A7-06/R7-03）
        record = baseMapper.selectByIdForUpdateForTenant(workRecordId, tenantId);
        if (record == null) {
            throw BusinessException.of(404, "error.workRecord.notFound2");
        }

        // 並行 approve/reject の敗者は、先勝ちで 確定/差戻し になった後にここに来る。
        // 遷移不正ではなく楽観競合（409）として返す（REV-RP-P2-003）。
        if ("確定".equals(record.getStatus()) || "差戻し".equals(record.getStatus())) {
            throw BusinessException.of(409, "error.workRecord.concurrentModified");
        }
        requireTransition(record, "確定");
        // 単件承認も月次一括確定と同じ帰属凍結を行い、NULLを含む次元を明示的に保存する。
        freezeAccountingDimension(record, contract);
        int updated = baseMapper.updateToConfirmedForTenant(workRecordId, record.getVersion(),
                record.getOrganizationId(), record.getCostCenterId(), tenantId);
        if (updated != 1) {
            // 再試行。状態が変わったか、他のトランザクションが確定した
            throw BusinessException.of(409, "error.workRecord.concurrentModified");
        }
        recordConfirmer(record, tenantId);
        record.setStatus("確定");

        // confirmMonth と同じBP生成後続処理を単契約分行う（BP要員のみ）。
        String employmentType = baseMapper.selectEmploymentTypeByContractIdForTenant(record.getContractId(), tenantId);
        if ("BP".equals(employmentType)) {
            generateOrSyncBpFor(record);
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void reject(Long workRecordId, String comment) {
        assertAllowed(workRecordId);
        WorkRecord record = this.getById(workRecordId);
        if (record == null) {
            throw BusinessException.of("error.workRecord.notFound2");
        }
        checkClosing(record.getWorkMonth());
        
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        Contract contract = contractMapper.selectByIdForUpdateForTenant(record.getContractId(), tenantId);
        if (contract == null) {
            throw BusinessException.of("error.workRecord.noContract");
        }
        // Contractロック後に再度行ロックを取得して、月次締めや他者との競合を防ぐ（A7-06/R7-03）
        record = baseMapper.selectByIdForUpdateForTenant(workRecordId, tenantId);
        if (record == null) {
            throw BusinessException.of(404, "error.workRecord.notFound2");
        }

        // 差戻しコメントはtrim後必須・最大500文字（R3R-12）。
        String trimmed = comment == null ? "" : comment.trim();
        if (trimmed.isEmpty()) {
            throw BusinessException.of(400, "error.workRecord.rejectCommentRequired");
        }
        if (trimmed.length() > 500) {
            throw BusinessException.of(400, "error.workRecord.rejectCommentTooLong");
        }
        // 並行 approve/reject の敗者は 409（REV-RP-P2-003）。
        if ("確定".equals(record.getStatus()) || "差戻し".equals(record.getStatus())) {
            throw BusinessException.of(409, "error.workRecord.concurrentModified");
        }
        requireTransition(record, "差戻し");
        // 条件付きUPDATE（CAS）で差戻しコメントを保存する（R3R-10/R3R-12）。
        int updated = baseMapper.updateToRejectedForTenant(workRecordId, record.getVersion(), trimmed, tenantId);
        if (updated != 1) {
            throw BusinessException.of(409, "error.workRecord.concurrentModified");
        }
        // 差戻し通知は対象要員本人だけに配信する（R3R-11）。
        Long engineerUserId = resolveEngineerUserId(record.getContractId());
        if (engineerUserId != null) {
            notificationService.publishToUser(
                    engineerUserId,
                    "TIMESHEET_REJECTED",
                    "勤怠が差し戻されました",
                    "[\"notification.msg.TIMESHEET_REJECTED\", \"" + record.getWorkMonth() + "\"]",
                    NotificationLinks.myTimesheet(record.getWorkMonth()),
                    "timesheet-rejected-" + record.getId() + "-" + System.currentTimeMillis(),
                    "my-timesheet");
        } else {
            // 紐付け不明の場合は全体配信せず警告ログに留める（他要員への漏洩防止）。
            log.warn("勤怠差戻し通知の宛先要員アカウントが解決できません: workRecordId={}", workRecordId);
        }
    }

    /** 契約IDから稼働要員に紐付くログインユーザーIDを解決する（未紐付けは null）。 */
    private Long resolveEngineerUserId(Long contractId) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        Contract contract = contractMapper.selectByIdForTenant(contractId, tenantId);
        if (contract == null || contract.getEngineerId() == null) {
            return null;
        }
        com.ses.entity.EngineerAccountLink link =
                engineerAccountLinkMapper.selectByEngineerIdAndTenant(contract.getEngineerId(), tenantId);
        return link == null ? null : link.getSysUserId();
    }
}
