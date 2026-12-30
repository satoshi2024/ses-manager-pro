package com.ses.service.gl.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.dto.gl.GlSwitchDtos.Item;
import com.ses.dto.gl.GlSwitchDtos.View;
import com.ses.entity.gl.GlCarryForward;
import com.ses.entity.gl.GlEntry;
import com.ses.entity.gl.GlFreeeComparison;
import com.ses.entity.gl.GlLedgerSwitch;
import com.ses.entity.gl.GlPeriod;
import com.ses.entity.gl.GlSwitchCheck;
import com.ses.entity.gl.GlSwitchEvent;
import com.ses.mapper.gl.GlCarryForwardMapper;
import com.ses.mapper.gl.GlEntryMapper;
import com.ses.mapper.gl.GlFreeeComparisonMapper;
import com.ses.mapper.gl.GlLedgerSwitchMapper;
import com.ses.mapper.gl.GlPeriodMapper;
import com.ses.mapper.gl.GlSwitchCheckMapper;
import com.ses.mapper.gl.GlSwitchEventMapper;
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
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 正式帳簿の切り替え（AC-10 #1574 切り替え部分・段8）の実装。
 *
 * <ul>
 *   <li>自動項目（全月一致・繰越済み）は保存せず、表示・切り替えの都度に実データで判定する。</li>
 *   <li>手動項目の勾選だけを {@code t_gl_switch_check} に保存し、操作は全て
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

    private static final List<String> AUTO_ITEMS = List.of(ITEM_ALL_MONTHS_AGREED, ITEM_CARRY_FORWARD_DONE);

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
            "EXPENSE_LEDGER_PROVIDER",
            "DEPOSIT_CSV_IMPORT");

    private final GlScopeService scopeService;
    private final GlPeriodMapper periodMapper;
    private final GlLedgerSwitchMapper switchMapper;
    private final GlSwitchCheckMapper checkMapper;
    private final GlSwitchEventMapper eventMapper;
    private final GlFreeeComparisonMapper comparisonMapper;
    private final GlCarryForwardMapper carryForwardMapper;
    private final GlEntryMapper entryMapper;
    private final Clock clock;

    @Override
    public View getView(Long legalEntityId, Long periodId) {
        Scope scope = requireScope(legalEntityId, periodId);
        return buildView(scope, findSwitch(scope));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public View saveCheck(Long legalEntityId, Long periodId, String itemKey, boolean done, String note) {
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
            checkMapper.insert(check);
        } else {
            // 楽観ロック付きで更新し、競合時は再読込を促す（上書きで他人の勾選を消さない）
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
    public View executeSwitch(Long legalEntityId, Long periodId) {
        Scope scope = requireScope(legalEntityId, periodId);
        GlLedgerSwitch ledgerSwitch = getOrCreateSwitch(scope);
        if ("SWITCHED".equals(ledgerSwitch.getStatus())) {
            throw BusinessException.of(409, "error.gl.switch.alreadySwitched");
        }
        View view = buildView(scope, ledgerSwitch);
        if (!view.isCanSwitch()) {
            // 自動項目はこの判定で実データを再検証済み（勾選の保存値では通らない）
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
    public View revertSwitch(Long legalEntityId, Long periodId, String reason) {
        Scope scope = requireScope(legalEntityId, periodId);
        if (reason == null || reason.isBlank()) {
            throw BusinessException.of(400, "error.gl.switch.reasonRequired");
        }
        GlLedgerSwitch ledgerSwitch = findSwitch(scope);
        if (ledgerSwitch == null || !"SWITCHED".equals(ledgerSwitch.getStatus())) {
            throw BusinessException.of(409, "error.gl.switch.notSwitched");
        }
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
        // 勾選は残す。再切り替え時に自動項目だけを再判定する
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
        if (ledgerSwitch != null) {
            return ledgerSwitch;
        }
        LocalDateTime now = LocalDateTime.now(clock);
        ledgerSwitch = new GlLedgerSwitch();
        ledgerSwitch.setTenantId(scope.tenantId());
        ledgerSwitch.setLegalEntityId(scope.legalEntityId());
        ledgerSwitch.setPeriodId(scope.period().getId());
        ledgerSwitch.setStatus("PREPARING");
        ledgerSwitch.setCreatedAt(now);
        ledgerSwitch.setUpdatedAt(now);
        ledgerSwitch.setVersion(0);
        switchMapper.insert(ledgerSwitch);
        return ledgerSwitch;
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
            GlSwitchCheck check = checks.get(key);
            Item item = new Item();
            item.setKey(key);
            item.setAuto(false);
            item.setDone(check != null && Integer.valueOf(1).equals(check.getDoneFlag()));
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
        if (ledgerSwitch != null) {
            view.setSwitchedAt(ledgerSwitch.getSwitchedAt());
            view.setSwitchedBy(ledgerSwitch.getSwitchedBy());
            view.setRevertedAt(ledgerSwitch.getRevertedAt());
            view.setRevertedBy(ledgerSwitch.getRevertedBy());
            view.setRevertReason(ledgerSwitch.getRevertReason());
        }
        return view;
    }

    /** 自動項目: 期内の全月（期首月〜期末月）の freee 比較が AGREED で、期が確定済み。 */
    private Item allMonthsAgreedItem(Scope scope, boolean finalized) {
        GlPeriod period = scope.period();
        List<String> months = new ArrayList<>();
        YearMonth month = YearMonth.from(period.getStartDate());
        YearMonth last = YearMonth.from(period.getEndDate());
        while (!month.isAfter(last)) {
            months.add(month.toString());
            month = month.plusMonths(1);
        }
        Set<String> agreedMonths = comparisonMapper.selectList(new LambdaQueryWrapper<GlFreeeComparison>()
                        .eq(GlFreeeComparison::getTenantId, scope.tenantId())
                        .eq(GlFreeeComparison::getLegalEntityId, scope.legalEntityId())
                        .in(GlFreeeComparison::getTargetMonth, months)
                        .eq(GlFreeeComparison::getStatus, "AGREED"))
                .stream().map(GlFreeeComparison::getTargetMonth).collect(Collectors.toSet());
        List<String> missing = months.stream().filter(m -> !agreedMonths.contains(m)).toList();

        Item item = new Item();
        item.setKey(ITEM_ALL_MONTHS_AGREED);
        item.setAuto(true);
        item.setDone(finalized && missing.isEmpty());
        item.setDetail(agreedMonths.size() + "/" + months.size() + "か月一致"
                + (missing.isEmpty() ? "" : "（未一致: " + String.join(", ", missing) + "）")
                + (finalized ? "" : "・期未確定"));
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
        item.setDetail("繰越仕訳 " + entries.size() + "件・借方合計 " + totalDebit.toPlainString() + "円"
                + (carried ? "" : "・確定繰越なし")
                + (finalized ? "" : "・期未確定"));
        return item;
    }
}
