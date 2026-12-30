package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.dto.closing.MonthlyClosingSummaryDto;
import com.ses.dto.invoice.InvoiceBalanceDto;
import com.ses.dto.invoice.UnbilledWorkRecordDto;
import com.ses.entity.MonthlyClosing;
import com.ses.entity.SysUser;
import com.ses.mapper.BpPaymentMapper;
import com.ses.mapper.InvoiceMapper;
import com.ses.mapper.MonthlyClosingMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.WorkRecordMapper;
import com.ses.service.MonthlyClosingService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 月次締めチェックリストサービス実装。
 * 締め記録は t_monthly_closing（tenant×月）に保持し、FOR UPDATE → CAS で直列化する。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MonthlyClosingServiceImpl implements MonthlyClosingService {

    private final WorkRecordMapper workRecordMapper;
    private final InvoiceMapper invoiceMapper;
    private final BpPaymentMapper bpPaymentMapper;
    private final MonthlyClosingMapper monthlyClosingMapper;
    private final SysUserMapper sysUserMapper;
    private final com.ses.service.compliance.LaborComplianceService laborComplianceService;
    /**
     * ObjectProvider 経由。MenuCacheService が無いテストスライスでも締め処理本体を壊さないため
     * （その場合はコンプライアンス欄のみ非表示＝fail-closed になる）。
     */
    private final org.springframework.beans.factory.ObjectProvider<com.ses.service.MenuCacheService> menuCacheServiceProvider;

    /** 月次snapshotは本番Beanが存在する場合だけ締め処理へ接続する（既存テストslice互換）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.MonthlyAccountingSnapshotService monthlyAccountingSnapshotService;

    /** 未検収件数（R4.2）。既存テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.AcceptanceMapper acceptanceMapper;

    /** 未検収件数のscope母集団（閲覧者のscopeで数える。design §5.2）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.DataScopeService dataScopeService;

    /** 組織scope（#625）。DataScopeだけではマネージャーの組織母集団を表せない経路がある。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.OrganizationScopeService organizationScopeService;

    /** 未回収残高の法人範囲（請求書詳細と同じ。#1537）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.LegalEntityContextService legalEntityContextService;

    /** 原価閲覧（#626）。工数未入力の明細は勤怠グリッドと同じDTOで原価・支払額を持つ。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.AuthorizationService authorizationService;

    /** 会計月次照合サービス（R3.3/B3）。既存テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.accounting.AccountingReconciliationService accountingReconciliationService;

    /** 自社向け会計帳簿の月締めガード（#1569）。機能スイッチOFF時はno-op。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.gl.GlPeriodClosingService glPeriodClosingService;

    /** 自社帳簿への切り替え状態（#1574 段8）。既存テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.gl.GlLedgerSwitchService glLedgerSwitchService;

    /** 全法人IDの列挙（#1574 段8の照合条件停止判定）。既存テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.AttendanceScopeMapper attendanceScopeMapper;

    /**
     * 全法人が自社帳簿へ切り替え済みか（#1574 段8）。
     *
     * <p>月次締めと会計照合はどちらも tenant×月 の全社母集団で、法人単位の
     * 締め・照合は存在しない。そのため freee照合条件を止めてよいのは
     * 全法人が切り替え済みのときだけである。一部法人だけ切り替え済みの
     * 混在状態では照合条件を残す（未切り替え法人の照合は引き続き必要で、
     * 切り替え済み法人の新規データが「内部のみ」として残る問題は法人別
     * 照合への分割が要るため段8の残課題とする）。法人一覧が空・未配線の
     * 場合は切り替え済みとは判定せず、従来どおり照合する（fail-safe）。</p>
     */
    private boolean allLegalEntitiesSwitched(String tenantId) {
        if (glLedgerSwitchService == null || attendanceScopeMapper == null) {
            return false;
        }
        // 法人列挙はtenantで絞らない。m_organization_unit.tenant_idはnullable BIGINTの
        // 将来列で文字列tenantと比較できず（常時NULLのため0件／H2では型エラー）、
        // GlScopeService等と同じselectAllLegalEntityIds()を正とする。
        List<Long> legalEntityIds = attendanceScopeMapper.selectAllLegalEntityIds();
        if (legalEntityIds == null || legalEntityIds.isEmpty()) {
            return false;
        }
        return legalEntityIds.stream()
                .allMatch(id -> glLedgerSwitchService.isSwitched(tenantId, id));
    }

    /** compliance メニューを閲覧できるロールか（管理者は常に可。MenuPermissionFilter と同じ判定）。 */
    private boolean canViewCompliance() {
        org.springframework.security.core.Authentication auth =
                org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()) {
            return false;
        }
        String role = auth.getAuthorities().stream()
                .map(org.springframework.security.core.GrantedAuthority::getAuthority)
                .filter(a -> a.startsWith("ROLE_"))
                .map(a -> a.substring("ROLE_".length()))
                .findFirst()
                .orElse(null);
        if ("管理者".equals(role)) {
            return true;
        }
        com.ses.service.MenuCacheService menuCacheService = menuCacheServiceProvider.getIfAvailable();
        return menuCacheService != null && role != null
                && menuCacheService.getMenuKeysByRole(role).contains("compliance");
    }

    /**
     * 対象月の締め行を確保して FOR UPDATE でロックする。
     * tenant 欠落は requireTenantContext で fail-closed。
     */
    private MonthlyClosing lockMonth(String month) {
        return lockMonth(AccountingTenantContextHolder.requireTenantContext(), month);
    }

    private MonthlyClosing lockMonth(String tenantId, String month) {
        if (tenantId == null || tenantId.isBlank()) {
            throw BusinessException.of(403, "TENANT_CONTEXT_REQUIRED");
        }
        monthlyClosingMapper.ensureRow(tenantId, month);
        MonthlyClosing row = monthlyClosingMapper.selectForUpdate(tenantId, month);
        if (row == null) {
            throw BusinessException.of(500, "error.closing.corrupted");
        }
        return row;
    }

    private void validateMonth(String month) {
        // Use common DateUtils to share same 400 error logic.
        com.ses.common.util.DateUtils.parseYearMonth(month);
    }

    private void requireCloserRole(String role) {
        if (!"管理者".equals(role) && !"マネージャー".equals(role)) {
            throw BusinessException.of(403, "error.closing.roleDenied");
        }
    }

    private boolean isConfirmed(MonthlyClosing row) {
        return row != null && row.getConfirmedAt() != null;
    }

    @Override
    public MonthlyClosingSummaryDto summary(String month) {
        return summary(month, true);
    }

    /**
     * @param applyViewerScope 閲覧者の組織scope ∩ DataScopeで母集団を絞るか（#625）。
     *                         締め可否の判定は全社の残件で決まるため、確定経路では絞らない。
     *                         絞ったまま確定すると、範囲外に未入力・未請求が残っていても月が締まってしまう。
     */
    private MonthlyClosingSummaryDto summary(String month, boolean applyViewerScope) {
        return summary(month, applyViewerScope, true);
    }

    /**
     * @param includeAccounting 会計照合（外部API取得を伴う）まで行うか。締め可否の判定は
     *                          {@code assertReconciledForClosing} が全社母集団で別途行うため、
     *                          確定経路でここでも照合すると外部取得が1回の締めで2回走る（#625）。
     */
    private MonthlyClosingSummaryDto summary(String month, boolean applyViewerScope,
                                             boolean includeAccounting) {
        validateMonth(month);
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        String monthEnd = YearMonth.parse(month).atEndOfMonth().toString();

        MonthlyClosingSummaryDto dto = new MonthlyClosingSummaryDto();
        dto.setMonth(month);

        // 対象月末時点の実効契約母集団（null=制限なし、空=該当なし）。各明細はSQLへ渡す。
        java.time.LocalDate scopeAsOf = YearMonth.parse(month).atEndOfMonth();
        java.util.Set<Long> allowedContractIds = applyViewerScope
                && com.ses.service.security.EffectiveScopeIds.isScoped(dataScopeService, organizationScopeService)
                ? com.ses.service.security.EffectiveScopeIds.contractIds(
                        dataScopeService, organizationScopeService, scopeAsOf)
                : null;
        List<Long> allowedContractIdList = allowedContractIds == null ? null
                : new ArrayList<>(allowedContractIds);

        // (a) 工数未入力: 勤怠グリッドと完全同一条件（workRecordId==null）
        // scoped版へ契約母集団を渡す（組織条件は母集団の解決で適用済みのためfullAccess=true）。
        dto.setUnenteredWork((allowedContractIdList == null
                ? workRecordMapper.selectMonthlyGrid(month, monthEnd, tenantId)
                : workRecordMapper.selectMonthlyGridScoped(month, monthEnd, scopeAsOf, true,
                        List.of(), List.of(), allowedContractIdList, tenantId)).stream()
                .filter(g -> g.getWorkRecordId() == null)
                .toList());
        if (!com.ses.service.security.ContractCostVisibility.canViewCurrent(authorizationService)) {
            com.ses.service.security.ContractCostVisibility.maskWorkRecordGrid(dto.getUnenteredWork());
        }

        // (b) 未確定実績
        // 明細の表示項目（#596）を付けたまま、閲覧者scopeがあれば契約母集団で絞る（#625）。
        dto.setUnconfirmedRecords(allowedContractIdList == null
                ? workRecordMapper.selectUnconfirmedDetailByWorkMonthForTenant(month, tenantId)
                : workRecordMapper.selectUnconfirmedDetailByWorkMonthScoped(month, tenantId, allowedContractIdList));

        // (c) 確定済み未請求（全顧客）
        List<UnbilledWorkRecordDto> items = allowedContractIdList == null
                ? invoiceMapper.selectUnbilledWorkRecordsAll(month, tenantId)
                : invoiceMapper.selectUnbilledWorkRecordsAllScoped(month, tenantId, allowedContractIdList);
        Map<Long, MonthlyClosingSummaryDto.CustomerUnbilledDto> map = new LinkedHashMap<>();
        for (UnbilledWorkRecordDto item : items) {
            Long cid = item.getCustomerId();
            MonthlyClosingSummaryDto.CustomerUnbilledDto group = map.computeIfAbsent(cid, k -> {
                MonthlyClosingSummaryDto.CustomerUnbilledDto g = new MonthlyClosingSummaryDto.CustomerUnbilledDto();
                g.setCustomerId(cid);
                g.setCustomerName(item.getCustomerName());
                g.setSubtotal(BigDecimal.ZERO);
                g.setItems(new ArrayList<>());
                return g;
            });
            // NULL金額（旧データ等）は0として集計する（R3R-09）。
            BigDecimal amount = item.getBillingAmount() != null ? item.getBillingAmount() : BigDecimal.ZERO;
            group.setSubtotal(group.getSubtotal().add(amount));
            group.getItems().add(item);
        }
        dto.setUnbilledConfirmed(new ArrayList<>(map.values()));

        // (g) 未検収件数（R4.2）: 閲覧者のscopeで数える（design §5.2。全社件数を全員へ見せない）。
        if (acceptanceMapper != null) {
            // 未検収件数は対象月時点の契約母集団で数える（R09-P1-04: 異動前後の過去月でも一致）
            List<Long> closingContractIds = applyViewerScope ? scopedContractIdsForClosing(month) : null;
            // 明細も同じ条件・scopeで返し、件数は明細から導出して食い違いを防ぐ（#224）。
            dto.setUnaccepted(acceptanceMapper.selectUnacceptedForClosing(month, closingContractIds, tenantId));
            dto.setUnacceptedCount(dto.getUnaccepted().size());
        } else {
            dto.setUnaccepted(List.of());
            dto.setUnacceptedCount(0);
        }

        // (d) 未払BP
        dto.setUnpaidBp(allowedContractIdList == null
                ? bpPaymentMapper.selectListWithDetailsForTenant(month, "未払", tenantId)
                : bpPaymentMapper.selectListWithDetailsScoped(month, "未払", allowedContractIdList,
                        null, null, scopeAsOf));
        if (!com.ses.service.security.ContractCostVisibility.canViewCurrent(authorizationService)) {
            // BP支払額は原価から計算した支払額そのもの。原価を見られない利用者へは件数だけを残す（#626）。
            // 同じDTOの他の金額は未請求の請求額・期限超過請求の残高（売上側）で、工数未入力の
            // 原価・支払額は上で伏せ済み、未確定・未検収・コンプライアンス明細に金額は無い。
            // 税額・税込額が残ると税抜額を逆算できるため、金額と一緒に伏せる（#1565横掃）
            dto.getUnpaidBp().forEach(row -> {
                row.setAmount(null);
                row.setTaxAmount(null);
                row.setTaxInclusiveAmount(null);
            });
        }

        // (e) 期限超過請求（残高付き）: 未回収残高一覧のうち due_date<today
        // 締め可否判定（applyViewerScope=false）では (a)-(d) のみを使用し、
        // 期限超過一覧は参照しないため取得自体を省く（法人未確定で締め確定・解除を止めない。#1537）。
        LocalDate today = LocalDate.now();
        List<InvoiceBalanceDto> overdue = new ArrayList<>();
        if (applyViewerScope) {
            for (InvoiceBalanceDto b : outstandingBalances(tenantId, allowedContractIds, scopeAsOf)) {
                if (com.ses.service.InvoiceService.isOverdue(b.getStatus(), b.getDueDate(), today)) {
                    overdue.add(b);
                }
            }
        }
        dto.setOverdueInvoices(overdue);

        // (f) 労務コンプライアンスリスク（現在の状態を都度導出。月に紐づく記録ではないため月非依存）。
        // 月次締めメニューは HR にも開放されているが compliance メニューは管理者/マネージャー限定のため、
        // ここで権限を確認しないと HR が締め画面経由でリスク一覧を閲覧できてしまう。
        dto.setComplianceFindings(canViewCompliance()
                ? laborComplianceService.findCurrentRisks()
                : java.util.List.of());

        // (h) 会計連携の未解消差異件数（R3.3/B3）
        // #1574 段8: 全法人が切り替え済みならfreee照合自体を行わない
        // （外部取得を止め、差異件数・接続なし表示も出さない）。
        if (includeAccounting && accountingReconciliationService != null
                && !allLegalEntitiesSwitched(tenantId)) {
            try {
                var recon = accountingReconciliationService.reconcileMonth(month);
                dto.setAccountingDiscrepancyCount(recon.getAmountMismatchCount() + recon.getInternalOnlyCount()
                        + recon.getExternalOnlyCount());
                dto.setAccountingConnectionMissing(recon.isExternalConnectionMissing());
            } catch (Exception e) {
                log.warn("Failed to check accounting reconciliation for month={}", month, e);
                dto.setAccountingDiscrepancyCount(0);
            }
        } else {
            dto.setAccountingDiscrepancyCount(0);
        }

        dto.setUnenteredCount(dto.getUnenteredWork().size());
        dto.setUnconfirmedCount(dto.getUnconfirmedRecords().size());
        dto.setUnbilledCount(items.size());
        dto.setUnpaidBpCount(dto.getUnpaidBp().size());
        dto.setOverdueCount(overdue.size());
        dto.setComplianceCount(dto.getComplianceFindings().size());

        // (a)-(d) が全て0なら締め可能（(e)期限超過は締めを妨げない）
        dto.setReadyToClose(dto.getUnenteredCount() == 0 && dto.getUnconfirmedCount() == 0
                && dto.getUnbilledCount() == 0 && dto.getUnpaidBpCount() == 0);

        MonthlyClosing rec = findRecord(tenantId, month);
        if (isConfirmed(rec)) {
            dto.setClosed(true);
            dto.setClosedBy(rec.getConfirmedBy());
            dto.setClosedAt(rec.getConfirmedAt());
            if (rec.getConfirmedBy() != null) {
                SysUser u = sysUserMapper.selectById(rec.getConfirmedBy());
                if (u != null) {
                    dto.setClosedByName(StringUtils.hasText(u.getRealName()) ? u.getRealName() : u.getUsername());
                } else {
                    dto.setClosedByName("ID:" + rec.getConfirmedBy());
                }
            } else {
                dto.setClosedByName("");
            }
        }
        return dto;
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public void confirmClosing(String month, Long userId, String role) {
        validateMonth(month);
        requireCloserRole(role);
        // 先に締め行をロックし、confirm と保護対象更新（工数保存・請求取消）を直列化する（R3R-05）。
        MonthlyClosing locked = lockMonth(month);
        // 冪等: 既に締め済みなら実行者・締め日時を保持したまま no-op（R3R-07）。
        if (isConfirmed(locked)) {
            return;
        }
        // ロック取得後に summary を再計算する（締め成立直前の残件を確実に検出する / R3R-05）。
        // 申請時に検査済みでも、承認までの間に残件が増え得るため適用時に再検査する。
        assertReadyToClose(month);
        if (monthlyAccountingSnapshotService != null) {
            monthlyAccountingSnapshotService.snapshotMonth(month);
        }
        int updated = monthlyClosingMapper.confirmCas(
                locked.getTenantId(), month, userId, LocalDateTime.now(), locked.getVersion());
        if (updated != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public void reopenClosing(String month, Long userId, String role) {
        validateMonth(month);
        requireCloserRole(role);
        MonthlyClosing locked = lockMonth(month);
        if (!isConfirmed(locked)) {
            throw BusinessException.of(400, "error.closing.notClosed");
        }
        // #1569: 会計帳簿が有効かつ当該月に会計締め済み法人があれば、業務締めより先に会計を開けるよう案内する。
        if (glPeriodClosingService != null) {
            glPeriodClosingService.assertNoGlMonthClosedIfEnabled(locked.getTenantId(), month);
        }
        int updated = monthlyClosingMapper.reopenCas(
                locked.getTenantId(), month, locked.getVersion());
        if (updated != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
    }

    @Override
    public void validateConfirmClosing(String month) {
        validateMonth(month);
        // 締め済み月への confirm は冪等な no-op なので、申請時も残件では弾かない。
        if (isClosed(month)) {
            return;
        }
        assertReadyToClose(month);
    }

    @Override
    public void validateReopenClosing(String month) {
        validateMonth(month);
        if (!isClosed(month)) {
            throw BusinessException.of(400, "error.closing.notClosed");
        }
    }

    /**
     * 未来の月と、前の月が開いたままの締めを断る（#1275）。
     * 前の月を求めるのは、締めの運用が始まっている（より前に締めた月がある）か、
     * 前の月に実績がある場合だけ。導入した最初の月は、前の月が無くても締められる。
     */
    private void assertClosingOrder(String month) {
        YearMonth target = YearMonth.parse(month);
        if (target.isAfter(YearMonth.now())) {
            throw BusinessException.of(400, "error.closing.futureMonth", month);
        }
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        String previous = target.minusMonths(1).toString();
        if (isConfirmed(findRecord(tenantId, previous))) {
            return;
        }
        boolean closingStarted = monthlyClosingMapper.selectClosedMonths(tenantId).stream()
                .anyMatch(closed -> closed.compareTo(month) < 0);
        if (closingStarted || hasWorkRecord(tenantId, previous)) {
            throw BusinessException.of(400, "error.closing.previousOpen", previous);
        }
    }

    private boolean hasWorkRecord(String tenantId, String month) {
        return workRecordMapper.selectMonthlyGrid(
                        month, YearMonth.parse(month).atEndOfMonth().toString(), tenantId)
                .stream().anyMatch(row -> row.getWorkRecordId() != null);
    }

    /** 締め成立条件の正本。申請時（#631）と承認時（ロック取得後）の両方から同じ内容で実行する。 */
    private void assertReadyToClose(String month) {
        assertClosingOrder(month);
        // 締め可否は閲覧者scopeで狭めない全社母集団で判定する（#625）。
        // 会計照合は直後の assertReconciledForClosing（全社母集団）が正本。ここでは外部取得を繰り返さない。
        MonthlyClosingSummaryDto s = summary(month, false, false);
        if (!s.isReadyToClose()) {
            throw BusinessException.of(400, "error.closing.notReady");
        }
        // #1574 段8: 全法人が自社帳簿へ切り替え済みなら、freee照合を締め条件にしない。
        // 締め・照合ともtenant全社母集団のため、一部法人のみ切り替え済みの間は条件を残す。
        if (accountingReconciliationService != null
                && !allLegalEntitiesSwitched(
                        AccountingTenantContextHolder.requireTenantContext())) {
            accountingReconciliationService.assertReconciledForClosing(month);
        }
    }

    @Override
    public boolean isClosed(String month) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        return isConfirmed(findRecord(tenantId, month));
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public void assertOpenForUpdate(String month) {
        assertOpenForUpdate(AccountingTenantContextHolder.requireTenantContext(), month);
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public boolean lockAndIsClosed(String month) {
        validateMonth(month);
        MonthlyClosing locked = lockMonth(month);
        return isConfirmed(locked);
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public void assertOpenForUpdate(String tenantId, String month) {
        validateMonth(month);
        // 締め行を FOR UPDATE でロックし、confirm と直列化する。
        MonthlyClosing locked = lockMonth(tenantId, month);
        if (isConfirmed(locked)) {
            throw BusinessException.of(400, "error.closing.hardLocked");
        }
    }

    /**
     * 未回収残高。scope中は組織scopeでは請求書ID、営業DataScopeだけの場合は担当顧客で
     * SQL側を絞る（請求書一覧と同じ条件）。
     * 月次締めは tenant 単位のため、法人未割当・複数法人で一意に決まらない利用者や
     * LegalEntityContextService 未配線時は画面・承認申請ごと 403 にせず
     * 期限超過欄のみ fail-closed で空にする（#1537）。
     */
    private List<InvoiceBalanceDto> outstandingBalances(String tenantId,
                                                        java.util.Set<Long> allowedContractIds,
                                                        java.time.LocalDate asOf) {
        if (legalEntityContextService == null) {
            return List.of();
        }
        Long legalEntityId;
        try {
            legalEntityId = legalEntityContextService.resolveLegalEntityIdForRead();
        } catch (BusinessException e) {
            if ("LEGAL_ENTITY_CONTEXT_REQUIRED".equals(e.getMessageKey())
                    || com.ses.service.security.LegalEntityContextService.isSetupMissing(e.getMessageKey())) {
                log.debug("月次締めの未回収残高は法人を一意に確定できないため空で返します: key={}", e.getMessageKey());
                return List.of();
            }
            throw e;
        }
        if (allowedContractIds == null) {
            return invoiceMapper.selectOutstandingBalancesForTenant(tenantId, legalEntityId);
        }
        if (com.ses.service.security.EffectiveScopeIds.isOrganizationScoped(organizationScopeService)) {
            return invoiceMapper.selectOutstandingBalancesScoped(tenantId, legalEntityId,
                    new ArrayList<>(organizationScopeService.allowedInvoiceIds(asOf)), null);
        }
        java.util.Set<Long> customerIds = dataScopeService == null ? java.util.Set.of()
                : dataScopeService.allowedCustomerIds(asOf);
        return invoiceMapper.selectOutstandingBalancesScoped(tenantId, legalEntityId, null,
                customerIds == null ? List.of() : new ArrayList<>(customerIds));
    }

    /** 未検収件数のscope母集団（対象月時点。空集合=全件ではなく、条件を付けない＝全件の意図を呼出側へ明示）。 */
    private List<Long> scopedContractIdsForClosing(String month) {
        if (com.ses.common.util.SecurityUtils.isHrRole()) {
            return java.util.List.of(); // HRは未検収件数0
        }
        if (dataScopeService == null || !dataScopeService.isScoped()) {
            return null; // 全件（SQL側で条件を付けない）
        }
        java.time.LocalDate asOf = month == null || month.isBlank()
                ? java.time.LocalDate.now()
                : java.time.YearMonth.parse(month).atEndOfMonth();
        java.util.Set<Long> ids = dataScopeService.allowedContractIdsAsOf(asOf);
        return ids == null ? java.util.List.of() : new java.util.ArrayList<>(ids);
    }

    private MonthlyClosing findRecord(String tenantId, String month) {
        return monthlyClosingMapper.selectByTenantAndMonth(tenantId, month);
    }
}
