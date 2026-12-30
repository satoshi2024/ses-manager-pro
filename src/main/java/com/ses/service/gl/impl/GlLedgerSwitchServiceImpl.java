package com.ses.service.gl.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.dto.gl.GlSwitchDtos.DetailPart;
import com.ses.dto.gl.GlSwitchDtos.Item;
import com.ses.dto.gl.GlSwitchDtos.View;
import com.ses.entity.gl.GlCarryForward;
import com.ses.entity.gl.GlEntry;
import com.ses.entity.gl.GlLedgerSwitch;
import com.ses.entity.gl.GlPeriod;
import com.ses.entity.gl.GlSwitchCheck;
import com.ses.entity.gl.GlSwitchEvent;
import com.ses.mapper.gl.GlCarryForwardMapper;
import com.ses.mapper.gl.GlEntryMapper;
import com.ses.mapper.gl.GlLedgerSwitchMapper;
import com.ses.mapper.gl.GlPeriodMapper;
import com.ses.mapper.gl.GlSwitchCheckMapper;
import com.ses.mapper.gl.GlSwitchEventMapper;
import com.ses.service.gl.GlFreeeComparisonService;
import com.ses.service.SystemConfigService;
import com.ses.service.gl.GlLedgerSwitchService;
import com.ses.service.gl.GlScopeService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 正式帳簿の切り替え（AC-10 #1574 切り替え部分・段8）の実装。
 *
 * <ul>
 *   <li>自動項目（全月一致・繰越済み・経費の会計連携先）は保存せず、表示・切り替えの
 *       都度に実データ・実際の設定値で判定する。全月一致は保存済みの比較 status を
 *       数えず、期内の各月を比較サービスで再計算し、再計算後も AGREED の月だけを
 *       数える。一致記録の後に仕訳等が変わった月は再計算で RECHECK へ遷移する
 *       （比較サービスの既存の意味論）。再計算は同一トランザクション内で行うため、
 *       切り替え実行が 409 で終わると RECHECK への遷移も一緒に巻き戻るが、次に
 *       確認表を表示した時点で再計算されて遷移が保存される。判定は常に再計算結果で
 *       行うので、保存済み status が古いまま切り替えが通ることはない。経費の連携先
 *       （{@code expense.accounting.provider}）は法人別ではなくシステム全体で1つの
 *       設定のため、{@code ledger} でない間はどの法人も切り替えられない
 *       （複数法人の扱いは admin-guide 8.1.3。法人別providerは残課題）。</li>
 *   <li>手動項目のチェックだけを {@code t_gl_switch_check} に保存し、操作は全て
 *       {@code t_gl_switch_event}（追記専用）へ残す。更新系APIの監査ログは既存の
 *       ApiAuditFilter が担う。</li>
 *   <li>tenant・法人スコープは {@link GlScopeService} で検証し、他法人・他tenantの期は
 *       403 / 404 で閉じる（fail closed）。</li>
 *   <li>期首残高の繰越そのものは既存の決算確定（GlYearEndService）が担い、ここでは
 *       確定繰越の有無と繰越仕訳の件数・金額合計を確かめるだけにする。</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class GlLedgerSwitchServiceImpl implements GlLedgerSwitchService {

    /** 自動項目: 期内の全月が freee 比較で一致し、期が確定済み。 */
    public static final String ITEM_ALL_MONTHS_AGREED = "ALL_MONTHS_AGREED";
    /** 自動項目: 期が確定済みで、確定繰越が済んでいる。 */
    public static final String ITEM_CARRY_FORWARD_DONE = "CARRY_FORWARD_DONE";
    /** 自動項目: 経費の会計連携先が自社帳簿（{@code expense.accounting.provider=ledger}）。 */
    public static final String ITEM_EXPENSE_LEDGER_PROVIDER = "EXPENSE_LEDGER_PROVIDER";

    /** 経費の会計連携先の設定キー。既定値は経費連携側（ExpenseAccountingJobScheduler）と同じ mock。 */
    private static final String EXPENSE_PROVIDER_CONFIG_KEY = "expense.accounting.provider";

    private static final List<String> AUTO_ITEMS = List.of(
            ITEM_ALL_MONTHS_AGREED, ITEM_CARRY_FORWARD_DONE, ITEM_EXPENSE_LEDGER_PROVIDER);

    /** 手動項目（表示順）。文言は画面側が item_key から引く。 */
    private static final List<String> MANUAL_ITEMS = List.of(
            "TAX_ACCOUNTANT_CONFIRMED",
            "STATUTORY_DOCS_READY",
            "ARCHIVE_JOURNAL",
            "ARCHIVE_GENERAL_LEDGER",
            "ARCHIVE_TRIAL_BALANCE",
            "ARCHIVE_FIXED_ASSET",
            "ARCHIVE_STATEMENTS",
            "ARCHIVE_RECEIPTS",
            "DEPOSIT_CSV_IMPORT");

    private final GlScopeService scopeService;
    private final GlPeriodMapper periodMapper;
    private final GlLedgerSwitchMapper switchMapper;
    private final GlSwitchCheckMapper checkMapper;
    private final GlSwitchEventMapper eventMapper;
    private final GlFreeeComparisonService comparisonService;
    private final GlCarryForwardMapper carryForwardMapper;
    private final GlEntryMapper entryMapper;
    private final SystemConfigService systemConfigService;
    private final Clock clock;

    /** 止まったfreee連携ジョブの一覧表示用（テストslice互換のため任意注入。未配線なら一覧は空）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.IntegrationJobMapper integrationJobMapper;

    /** 画面へ出す止まったジョブ一覧の上限（件数は全件を数える）。 */
    private static final int STOPPED_JOB_LIST_LIMIT = 50;

    @Override
    // 全月一致の再計算が RECHECK 等の状態遷移を保存するため、読み取りでもトランザクションを張る
    @Transactional(rollbackFor = Exception.class)
    public View getView(Long legalEntityId, Long periodId) {
        Scope scope = requireScope(legalEntityId, periodId);
        return buildView(scope, findSwitch(scope));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public View saveCheck(Long legalEntityId, Long periodId, String itemKey, boolean done, String note,
                          Integer version) {
        Scope scope = requireScope(legalEntityId, periodId);
        if (AUTO_ITEMS.contains(itemKey)) {
            throw BusinessException.of(400, "error.gl.switch.autoItemReadOnly");
        }
        if (!MANUAL_ITEMS.contains(itemKey)) {
            throw BusinessException.of(400, "error.gl.switch.unknownItem");
        }
        GlLedgerSwitch ledgerSwitch = getOrCreateSwitch(scope);
        if ("SWITCHED".equals(ledgerSwitch.getStatus())) {
            // 切り替え済みの確認表は凍結する。変えるなら先に戻す
            throw BusinessException.of(409, "error.gl.switch.alreadySwitched");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        Long userId = scopeService.currentUserId();
        String trimmedNote = note == null || note.isBlank() ? null : note.trim();

        GlSwitchCheck check = checkMapper.selectOne(new LambdaQueryWrapper<GlSwitchCheck>()
                .eq(GlSwitchCheck::getSwitchId, ledgerSwitch.getId())
                .eq(GlSwitchCheck::getItemKey, itemKey));
        // 画面が持った version と照合する（未保存は -1）。サーバーで読み直した値同士の
        // 比較では古い画面の上書きを止められないため、画面側の値を必ず受ける
        assertVersion(version, check == null ? -1 : check.getVersion());
        if (check == null) {
            check = new GlSwitchCheck();
            check.setSwitchId(ledgerSwitch.getId());
            check.setTenantId(scope.tenantId());
            check.setLegalEntityId(scope.legalEntityId());
            check.setItemKey(itemKey);
            check.setDoneFlag(done ? 1 : 0);
            check.setDoneAt(done ? now : null);
            check.setDoneBy(done ? userId : null);
            check.setNote(trimmedNote);
            check.setCreatedAt(now);
            check.setUpdatedAt(now);
            check.setVersion(0);
            try {
                checkMapper.insert(check);
            } catch (org.springframework.dao.DuplicateKeyException ex) {
                throw BusinessException.of(409, "error.gl.switch.conflict");
            }
        } else {
            // 読み取り後に他者が更新した場合も止めるため、更新条件にも version を付ける
            int updated = checkMapper.update(null, new LambdaUpdateWrapper<GlSwitchCheck>()
                    .eq(GlSwitchCheck::getId, check.getId())
                    .eq(GlSwitchCheck::getVersion, check.getVersion())
                    .set(GlSwitchCheck::getDoneFlag, done ? 1 : 0)
                    .set(GlSwitchCheck::getDoneAt, done ? now : null)
                    .set(GlSwitchCheck::getDoneBy, done ? userId : null)
                    .set(GlSwitchCheck::getNote, trimmedNote)
                    .set(GlSwitchCheck::getUpdatedAt, now)
                    .setSql("version = version + 1"));
            if (updated == 0) {
                throw BusinessException.of(409, "error.gl.switch.conflict");
            }
        }
        recordEvent(scope, ledgerSwitch, "CHECK", itemKey,
                (done ? "DONE" : "UNDONE") + (trimmedNote == null ? "" : ": " + trimmedNote));
        return buildView(scope, ledgerSwitch);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public View executeSwitch(Long legalEntityId, Long periodId, Integer version) {
        Scope scope = requireScope(legalEntityId, periodId);
        GlLedgerSwitch ledgerSwitch = findSwitch(scope);
        if (ledgerSwitch != null && "SWITCHED".equals(ledgerSwitch.getStatus())) {
            throw BusinessException.of(409, "error.gl.switch.alreadySwitched");
        }
        assertVersion(version, ledgerSwitch == null ? -1 : ledgerSwitch.getVersion());
        if (ledgerSwitch == null) {
            ledgerSwitch = createSwitch(scope);
        }
        View view = buildView(scope, ledgerSwitch);
        if (!view.isCanSwitch()) {
            // 自動項目はこの判定で実データを再検証済み（チェックの保存値では通らない）
            throw BusinessException.of(409, "error.gl.switch.notReady");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        Long userId = scopeService.currentUserId();
        int updated = switchMapper.update(null, new LambdaUpdateWrapper<GlLedgerSwitch>()
                .eq(GlLedgerSwitch::getId, ledgerSwitch.getId())
                .eq(GlLedgerSwitch::getVersion, ledgerSwitch.getVersion())
                .ne(GlLedgerSwitch::getStatus, "SWITCHED")
                .set(GlLedgerSwitch::getStatus, "SWITCHED")
                .set(GlLedgerSwitch::getSwitchedAt, now)
                .set(GlLedgerSwitch::getSwitchedBy, userId)
                .set(GlLedgerSwitch::getUpdatedAt, now)
                .setSql("version = version + 1"));
        if (updated == 0) {
            throw BusinessException.of(409, "error.gl.switch.conflict");
        }
        recordEvent(scope, ledgerSwitch, "SWITCH", null, null);
        return buildView(scope, findSwitch(scope));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public View revertSwitch(Long legalEntityId, Long periodId, String reason, Integer version) {
        Scope scope = requireScope(legalEntityId, periodId);
        if (reason == null || reason.isBlank()) {
            throw BusinessException.of(400, "error.gl.switch.reasonRequired");
        }
        GlLedgerSwitch ledgerSwitch = findSwitch(scope);
        if (ledgerSwitch == null || !"SWITCHED".equals(ledgerSwitch.getStatus())) {
            throw BusinessException.of(409, "error.gl.switch.notSwitched");
        }
        assertVersion(version, ledgerSwitch.getVersion());
        LocalDateTime now = LocalDateTime.now(clock);
        Long userId = scopeService.currentUserId();
        String trimmedReason = reason.trim();
        int updated = switchMapper.update(null, new LambdaUpdateWrapper<GlLedgerSwitch>()
                .eq(GlLedgerSwitch::getId, ledgerSwitch.getId())
                .eq(GlLedgerSwitch::getVersion, ledgerSwitch.getVersion())
                .eq(GlLedgerSwitch::getStatus, "SWITCHED")
                .set(GlLedgerSwitch::getStatus, "REVERTED")
                .set(GlLedgerSwitch::getRevertedAt, now)
                .set(GlLedgerSwitch::getRevertedBy, userId)
                .set(GlLedgerSwitch::getRevertReason, trimmedReason)
                .set(GlLedgerSwitch::getUpdatedAt, now)
                .setSql("version = version + 1"));
        if (updated == 0) {
            throw BusinessException.of(409, "error.gl.switch.conflict");
        }
        // チェックは残す。再切り替え時に自動項目だけを再判定する
        recordEvent(scope, ledgerSwitch, "REVERT", null, trimmedReason);
        return buildView(scope, findSwitch(scope));
    }

    @Override
    public boolean isSwitched(String tenantId, Long legalEntityId) {
        if (tenantId == null || tenantId.isBlank() || legalEntityId == null) {
            return false;
        }
        Long count = switchMapper.selectCount(new LambdaQueryWrapper<GlLedgerSwitch>()
                .eq(GlLedgerSwitch::getTenantId, tenantId)
                .eq(GlLedgerSwitch::getLegalEntityId, legalEntityId)
                .eq(GlLedgerSwitch::getStatus, "SWITCHED"));
        return count != null && count > 0;
    }

    // ------------------------------------------------------------ 内部

    private record Scope(String tenantId, Long legalEntityId, GlPeriod period) {
    }

    /** tenant・法人アクセスを検証し、期がその tenant・法人のものかまで確かめる。 */
    private Scope requireScope(Long legalEntityId, Long periodId) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        if (periodId == null) {
            throw BusinessException.of(400, "error.gl.validation.periodRequired");
        }
        GlPeriod period = periodMapper.selectOne(new LambdaQueryWrapper<GlPeriod>()
                .eq(GlPeriod::getId, periodId)
                .eq(GlPeriod::getTenantId, tenantId)
                .eq(GlPeriod::getLegalEntityId, entityId));
        if (period == null) {
            // 他法人・他tenantの期は存在を明かさず 404 で閉じる
            throw BusinessException.of(404, "error.gl.period.notFound");
        }
        if (!Integer.valueOf(1).equals(period.getPeriodNumber())) {
            // 切り替えは第1期（freee が正式な帳簿だった期）だけが対象
            throw BusinessException.of(400, "error.gl.switch.notFirstPeriod");
        }
        return new Scope(tenantId, entityId, period);
    }

    private GlLedgerSwitch findSwitch(Scope scope) {
        return switchMapper.selectOne(new LambdaQueryWrapper<GlLedgerSwitch>()
                .eq(GlLedgerSwitch::getTenantId, scope.tenantId())
                .eq(GlLedgerSwitch::getLegalEntityId, scope.legalEntityId())
                .eq(GlLedgerSwitch::getPeriodId, scope.period().getId()));
    }

    private GlLedgerSwitch getOrCreateSwitch(Scope scope) {
        GlLedgerSwitch ledgerSwitch = findSwitch(scope);
        return ledgerSwitch != null ? ledgerSwitch : createSwitch(scope);
    }

    private GlLedgerSwitch createSwitch(Scope scope) {
        LocalDateTime now = LocalDateTime.now(clock);
        GlLedgerSwitch ledgerSwitch = new GlLedgerSwitch();
        ledgerSwitch.setTenantId(scope.tenantId());
        ledgerSwitch.setLegalEntityId(scope.legalEntityId());
        ledgerSwitch.setPeriodId(scope.period().getId());
        ledgerSwitch.setStatus("PREPARING");
        ledgerSwitch.setCreatedAt(now);
        ledgerSwitch.setUpdatedAt(now);
        ledgerSwitch.setVersion(0);
        try {
            switchMapper.insert(ledgerSwitch);
        } catch (org.springframework.dao.DuplicateKeyException ex) {
            // 同時の初回保存（GL-R18）。後の方は 500 ではなく読み直しにする
            throw BusinessException.of(409, "error.gl.switch.conflict");
        }
        return ledgerSwitch;
    }

    /**
     * 画面が持った version と現在の値を照合する。未送信（null）は旧クライアント互換で
     * 照合しない（固定資産台帳等の既存方式）。未保存・記録なしは呼び出し側が -1 を渡す。
     */
    private static void assertVersion(Integer expected, Integer actual) {
        if (expected != null && !Objects.equals(expected, actual)) {
            throw BusinessException.of(409, "error.gl.switch.conflict");
        }
    }

    private void recordEvent(Scope scope, GlLedgerSwitch ledgerSwitch,
                             String eventType, String itemKey, String detail) {
        GlSwitchEvent event = new GlSwitchEvent();
        event.setSwitchId(ledgerSwitch.getId());
        event.setTenantId(scope.tenantId());
        event.setLegalEntityId(scope.legalEntityId());
        event.setEventType(eventType);
        event.setItemKey(itemKey);
        event.setDetail(detail == null || detail.length() <= 1000 ? detail : detail.substring(0, 1000));
        event.setActorId(scopeService.currentUserId());
        event.setCreatedAt(LocalDateTime.now(clock));
        eventMapper.insert(event);
    }

    private View buildView(Scope scope, GlLedgerSwitch ledgerSwitch) {
        GlPeriod period = scope.period();
        boolean finalized = "FINALIZED".equals(period.getStatus());

        Map<String, GlSwitchCheck> checks = new LinkedHashMap<>();
        if (ledgerSwitch != null) {
            for (GlSwitchCheck check : checkMapper.selectList(new LambdaQueryWrapper<GlSwitchCheck>()
                    .eq(GlSwitchCheck::getSwitchId, ledgerSwitch.getId())
                    .eq(GlSwitchCheck::getTenantId, scope.tenantId())
                    .eq(GlSwitchCheck::getLegalEntityId, scope.legalEntityId()))) {
                checks.put(check.getItemKey(), check);
            }
        }

        List<Item> items = new ArrayList<>();
        items.add(allMonthsAgreedItem(scope, finalized));
        items.add(carryForwardItem(scope, finalized));
        for (String key : MANUAL_ITEMS) {
            if ("DEPOSIT_CSV_IMPORT".equals(key)) {
                // 表示順は従来どおり（保存6種の後、入金CSVの前）。判定は自動。
                // 旧・手動項目として保存されたチェック行が残っていても読まない
                items.add(expenseLedgerProviderItem());
            }
            GlSwitchCheck check = checks.get(key);
            Item item = new Item();
            item.setKey(key);
            item.setAuto(false);
            item.setDetailParts(List.of());
            item.setDone(check != null && Integer.valueOf(1).equals(check.getDoneFlag()));
            // 未保存は -1 を返し、保存時に「まだ行が無い」ことまで照合できるようにする
            item.setVersion(check == null ? -1 : check.getVersion());
            if (check != null) {
                item.setDoneAt(check.getDoneAt());
                item.setDoneBy(check.getDoneBy());
                item.setNote(check.getNote());
            }
            items.add(item);
        }

        String status = ledgerSwitch == null ? "PREPARING" : ledgerSwitch.getStatus();
        View view = new View();
        view.setLegalEntityId(scope.legalEntityId());
        view.setPeriodId(period.getId());
        view.setPeriodName(period.getName());
        view.setPeriodStatus(period.getStatus());
        view.setStatus(status);
        view.setItems(items);
        view.setCanSwitch(finalized && !"SWITCHED".equals(status)
                && items.stream().allMatch(Item::isDone));
        view.setVersion(ledgerSwitch == null ? -1 : ledgerSwitch.getVersion());
        if (ledgerSwitch != null) {
            view.setSwitchedAt(ledgerSwitch.getSwitchedAt());
            view.setSwitchedBy(ledgerSwitch.getSwitchedBy());
            view.setRevertedAt(ledgerSwitch.getRevertedAt());
            view.setRevertedBy(ledgerSwitch.getRevertedBy());
            view.setRevertReason(ledgerSwitch.getRevertReason());
        }
        List<com.ses.dto.gl.GlSwitchDtos.StoppedJob> stopped = stoppedJobs(scope);
        view.setStoppedJobCount(stopped.size());
        view.setStoppedJobs(stopped.stream().limit(STOPPED_JOB_LIST_LIMIT).toList());
        return view;
    }

    /**
     * 切り替え中に送信停止で取消され、まだ送り直されていないfreee連携ジョブ。
     * 同じ種別・対象の後継ジョブ（取消済みでないもの）があれば送り直し済みとして除く。
     * 戻しても自動では再開しないため、戻し画面で件数・一覧と送り直しの案内を出すための母集団である。
     */
    private List<com.ses.dto.gl.GlSwitchDtos.StoppedJob> stoppedJobs(Scope scope) {
        if (integrationJobMapper == null) {
            return List.of();
        }
        List<com.ses.entity.IntegrationJob> cancelled = integrationJobMapper.selectList(
                new LambdaQueryWrapper<com.ses.entity.IntegrationJob>()
                        .eq(com.ses.entity.IntegrationJob::getTenantId, scope.tenantId())
                        .eq(com.ses.entity.IntegrationJob::getLegalEntityId, scope.legalEntityId())
                        .eq(com.ses.entity.IntegrationJob::getStatus, "CANCELLED")
                        .eq(com.ses.entity.IntegrationJob::getErrorCode,
                                com.ses.service.integration.FreeeAccountingJobTypes.STOPPED_ERROR_CODE)
                        .orderByAsc(com.ses.entity.IntegrationJob::getId));
        if (cancelled == null || cancelled.isEmpty()) {
            return List.of();
        }
        // 後継ジョブの有無を1回の走査で判定する（対象ごとに問い合わせない）
        Set<String> jobTypes = cancelled.stream()
                .map(com.ses.entity.IntegrationJob::getJobType).collect(Collectors.toSet());
        long minId = cancelled.stream().mapToLong(com.ses.entity.IntegrationJob::getId).min().orElse(0L);
        List<com.ses.entity.IntegrationJob> successors = integrationJobMapper.selectList(
                new LambdaQueryWrapper<com.ses.entity.IntegrationJob>()
                        .select(com.ses.entity.IntegrationJob::getId, com.ses.entity.IntegrationJob::getJobType,
                                com.ses.entity.IntegrationJob::getTargetType,
                                com.ses.entity.IntegrationJob::getTargetId)
                        .eq(com.ses.entity.IntegrationJob::getTenantId, scope.tenantId())
                        .eq(com.ses.entity.IntegrationJob::getLegalEntityId, scope.legalEntityId())
                        .in(com.ses.entity.IntegrationJob::getJobType, jobTypes)
                        .gt(com.ses.entity.IntegrationJob::getId, minId)
                        .ne(com.ses.entity.IntegrationJob::getStatus, "CANCELLED"));
        Map<String, Long> latestSuccessorId = new LinkedHashMap<>();
        for (com.ses.entity.IntegrationJob successor : successors == null
                ? List.<com.ses.entity.IntegrationJob>of() : successors) {
            latestSuccessorId.merge(stoppedJobKey(successor), successor.getId(), Math::max);
        }
        List<com.ses.dto.gl.GlSwitchDtos.StoppedJob> stopped = new ArrayList<>();
        for (com.ses.entity.IntegrationJob job : cancelled) {
            Long successorId = latestSuccessorId.get(stoppedJobKey(job));
            if (successorId != null && successorId > job.getId()) {
                continue; // 送り直し済み（後継が処理中・成功・失敗のいずれかで残っている）
            }
            com.ses.dto.gl.GlSwitchDtos.StoppedJob dto = new com.ses.dto.gl.GlSwitchDtos.StoppedJob();
            dto.setId(job.getId());
            dto.setJobType(job.getJobType());
            dto.setTargetType(job.getTargetType());
            dto.setTargetId(job.getTargetId());
            dto.setCancelledAt(job.getUpdatedAt());
            stopped.add(dto);
        }
        return stopped;
    }

    private static String stoppedJobKey(com.ses.entity.IntegrationJob job) {
        return job.getJobType() + ":" + job.getTargetType() + ":" + job.getTargetId();
    }

    /**
     * 自動項目: 期内の全月（期首月〜期末月）の freee 比較が、再計算後も AGREED で、期が確定済み。
     * 保存済みの status は数えず各月を再計算する（理由はクラス説明を参照）。
     */
    private Item allMonthsAgreedItem(Scope scope, boolean finalized) {
        GlPeriod period = scope.period();
        List<String> months = new ArrayList<>();
        YearMonth month = YearMonth.from(period.getStartDate());
        YearMonth last = YearMonth.from(period.getEndDate());
        while (!month.isAfter(last)) {
            months.add(month.toString());
            month = month.plusMonths(1);
        }
        List<String> missing = new ArrayList<>();
        for (String targetMonth : months) {
            String status = comparisonService.getComparison(scope.legalEntityId(), targetMonth).getStatus();
            if (!"AGREED".equals(status)) {
                missing.add(targetMonth);
            }
        }

        Item item = new Item();
        item.setKey(ITEM_ALL_MONTHS_AGREED);
        item.setAuto(true);
        item.setDone(finalized && missing.isEmpty());
        List<DetailPart> parts = new ArrayList<>();
        parts.add(new DetailPart("gl.switch.detail.agreedMonths",
                List.of(String.valueOf((months.size() - missing.size())), String.valueOf(months.size()))));
        if (!missing.isEmpty()) {
            parts.add(new DetailPart("gl.switch.detail.missingMonths",
                    List.of(String.join(", ", missing))));
        }
        if (!finalized) {
            parts.add(new DetailPart("gl.switch.detail.periodNotFinalized", List.of()));
        }
        item.setDetailParts(parts);
        return item;
    }

    /** 自動項目: 期が確定済みで、確定繰越（仮でない繰越記録）が存在する。 */
    private Item carryForwardItem(Scope scope, boolean finalized) {
        GlPeriod period = scope.period();
        GlCarryForward carryForward = carryForwardMapper.selectOne(new LambdaQueryWrapper<GlCarryForward>()
                .eq(GlCarryForward::getTenantId, scope.tenantId())
                .eq(GlCarryForward::getLegalEntityId, scope.legalEntityId())
                .eq(GlCarryForward::getFromPeriodId, period.getId()));
        boolean carried = carryForward != null && Integer.valueOf(0).equals(carryForward.getIsProvisional());

        // 繰越仕訳（損益振替）の件数と借方合計。損益が無い期は仕訳が無いこともあるため、
        // 判定は確定繰越の記録で行い、仕訳は根拠として数だけ示す
        List<GlEntry> entries = entryMapper.selectList(new LambdaQueryWrapper<GlEntry>()
                .eq(GlEntry::getTenantId, scope.tenantId())
                .eq(GlEntry::getLegalEntityId, scope.legalEntityId())
                .eq(GlEntry::getPeriodId, period.getId())
                .eq(GlEntry::getEntryType, "CARRY_FORWARD"));
        BigDecimal totalDebit = entries.stream()
                .map(GlEntry::getTotalDebit)
                .filter(java.util.Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        Item item = new Item();
        item.setKey(ITEM_CARRY_FORWARD_DONE);
        item.setAuto(true);
        item.setDone(finalized && carried);
        List<DetailPart> parts = new ArrayList<>();
        parts.add(new DetailPart("gl.switch.detail.carryForwardEntries",
                List.of(String.valueOf(entries.size()), totalDebit.toPlainString())));
        if (!carried) {
            parts.add(new DetailPart("gl.switch.detail.noCarryForward", List.of()));
        }
        if (!finalized) {
            parts.add(new DetailPart("gl.switch.detail.periodNotFinalized", List.of()));
        }
        item.setDetailParts(parts);
        return item;
    }

    /**
     * 自動項目: 経費の会計連携先が自社帳簿になっているか。
     * 設定は法人別ではなくシステム全体で1つのため、{@code freee}（および
     * {@code manual} / {@code mock}）の間は手でチェックできず切り替えもできない。
     * 現在の設定値を根拠としてそのまま出す。
     */
    private Item expenseLedgerProviderItem() {
        String provider = systemConfigService.getString(EXPENSE_PROVIDER_CONFIG_KEY, "mock");
        Item item = new Item();
        item.setKey(ITEM_EXPENSE_LEDGER_PROVIDER);
        item.setAuto(true);
        item.setDone("ledger".equals(provider));
        item.setDetailParts(List.of(new DetailPart("gl.switch.detail.expenseProvider",
                List.of(provider == null || provider.isBlank() ? "mock" : provider))));
        return item;
    }
}
