package com.ses.service.gl.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.CsvUtils;
import com.ses.dto.accounting.canonical.CanonicalTrialBalance;
import com.ses.dto.gl.GlComparisonDtos;
import com.ses.dto.gl.GlComparisonDtos.Amounts;
import com.ses.dto.gl.GlComparisonDtos.ComparisonRow;
import com.ses.dto.gl.GlComparisonDtos.ComparisonView;
import com.ses.dto.gl.GlComparisonDtos.JournalComparison;
import com.ses.dto.gl.GlComparisonDtos.JournalLineView;
import com.ses.dto.gl.GlComparisonDtos.MappingSaveRequest;
import com.ses.dto.gl.GlComparisonDtos.MappingView;
import com.ses.dto.gl.GlComparisonDtos.ReasonSaveRequest;
import com.ses.dto.gl.GlComparisonDtos.SnapshotTypeView;
import com.ses.dto.gl.GlComparisonDtos.UnmappedAccount;
import com.ses.entity.IntegrationConnection;
import com.ses.entity.gl.GlAccount;
import com.ses.entity.gl.GlEntry;
import com.ses.entity.gl.GlFreeeAccountMapping;
import com.ses.entity.gl.GlFreeeComparison;
import com.ses.entity.gl.GlFreeeDiffReason;
import com.ses.entity.gl.GlFreeeJournalImport;
import com.ses.entity.gl.GlFreeeJournalLine;
import com.ses.entity.gl.GlFreeeTrialRow;
import com.ses.entity.gl.GlFreeeTrialSnapshot;
import com.ses.entity.gl.GlLine;
import com.ses.mapper.gl.GlAccountMapper;
import com.ses.mapper.gl.GlBookMapper;
import com.ses.mapper.gl.GlEntryMapper;
import com.ses.mapper.gl.GlFreeeAccountMappingMapper;
import com.ses.mapper.gl.GlFreeeComparisonMapper;
import com.ses.mapper.gl.GlFreeeDiffReasonMapper;
import com.ses.mapper.gl.GlFreeeJournalImportMapper;
import com.ses.mapper.gl.GlFreeeJournalLineMapper;
import com.ses.mapper.gl.GlFreeeTrialRowMapper;
import com.ses.mapper.gl.GlFreeeTrialSnapshotMapper;
import com.ses.mapper.gl.GlLineMapper;
import com.ses.service.accounting.provider.FreeeAccountingProvider;
import com.ses.service.gl.GlFreeeComparisonService;
import com.ses.service.gl.GlScopeService;
import com.ses.service.integration.IntegrationConnectionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * freee との月次比較（AC-10 #1574 比較部分）の実装。
 *
 * <p>判定の決まり:</p>
 * <ul>
 *   <li>freee の集計が最新でない（{@code up_to_date=false}）取込では「差なし」としない。</li>
 *   <li>対応表に無い freee 科目が取込値にあれば比較は未完了（一致を記録できない）。</li>
 *   <li>BS と PL の両方の区分がそろうまでは比較未完了（一致を記録できない）。
 *       freee 側に科目行が無い区分は CSV 運用で「0件として記録」できる。</li>
 *   <li>API 取込（{@code source=API}）は行の有無にかかわらず BS と PL の両方を含むもの
 *       として扱い、0行や片方のみの応答で前の取込の古い値・{@code up_to_date=1} を引き継がない。</li>
 *   <li>差の理由は付けた時点の数値の指紋と一緒に保存し、数値が変わると効かなくなる。</li>
 *   <li>理由の無い差が0件（かつ両区分が揃い・対応なし科目なし・集計が最新）で「一致」を記録できる。
 *       記録後に freee 側か自社側の数値・揃い状態が変わると「もう一度確認」に戻る。</li>
 *   <li>仕訳明細の理由と指紋は行IDではなく内容の安定キーで持つため、同じCSVを
 *       取り込み直しても理由と一致記録は消えない。自社・freee とも4数字が0の科目は
 *       指紋に入れない（科目を足しただけで「もう一度確認」に戻らない）。</li>
 *   <li>試算表は区分（BS / PL）ごとに最新の取込を組み合わせる。片方だけ取り込み直すと、
 *       もう片方は前の取込の値・取込日時のまま「引き継ぎ」として表示する。</li>
 * </ul>
 * 金額はすべて {@link BigDecimal}。確定仕訳は読むだけで、変更・削除はしない。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GlFreeeComparisonServiceImpl implements GlFreeeComparisonService {

    private static final Charset MS932 = Charset.forName("MS932");
    private static final int MAX_CSV_ROWS = 100_000;

    private final GlScopeService scopeService;
    private final GlAccountMapper accountMapper;
    private final GlBookMapper bookMapper;
    private final GlEntryMapper entryMapper;
    private final GlLineMapper lineMapper;
    private final GlFreeeAccountMappingMapper mappingMapper;
    private final GlFreeeTrialSnapshotMapper snapshotMapper;
    private final GlFreeeTrialRowMapper trialRowMapper;
    private final GlFreeeJournalImportMapper journalImportMapper;
    private final GlFreeeJournalLineMapper journalLineMapper;
    private final GlFreeeComparisonMapper comparisonMapper;
    private final GlFreeeDiffReasonMapper reasonMapper;
    private final IntegrationConnectionService connectionService;
    private final FreeeAccountingProvider freeeProvider;
    private final PlatformTransactionManager transactionManager;
    private final Clock clock;

    // ------------------------------------------------------------ 科目対応表

    @Override
    public List<MappingView> listMappings(Long legalEntityId) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        Map<Long, GlAccount> accounts = accountsById(tenantId, entityId);
        return mappingMapper.selectList(new LambdaQueryWrapper<GlFreeeAccountMapping>()
                        .eq(GlFreeeAccountMapping::getTenantId, tenantId)
                        .eq(GlFreeeAccountMapping::getLegalEntityId, entityId)
                        .orderByAsc(GlFreeeAccountMapping::getFreeeAccountName))
                .stream().map(m -> toMappingView(m, accounts)).toList();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public MappingView saveMapping(MappingSaveRequest request) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(request.getLegalEntityId());
        GlAccount account = accountMapper.selectById(request.getGlAccountId());
        if (account == null) {
            throw BusinessException.of("error.gl.account.notFound");
        }
        scopeService.assertEntityAccess(account.getTenantId(), account.getLegalEntityId());
        if (!entityId.equals(account.getLegalEntityId())) {
            throw BusinessException.of(403, "LEGAL_ENTITY_MISMATCH");
        }
        String name = request.getFreeeAccountName().trim();
        GlFreeeAccountMapping existing = findMapping(tenantId, entityId, request.getFreeeAccountItemId(), name);
        LocalDateTime now = LocalDateTime.now(clock);
        if (existing == null) {
            GlFreeeAccountMapping m = new GlFreeeAccountMapping();
            m.setTenantId(tenantId);
            m.setLegalEntityId(entityId);
            m.setFreeeAccountItemId(request.getFreeeAccountItemId());
            m.setFreeeAccountName(name);
            m.setGlAccountId(account.getId());
            m.setCreatedBy(scopeService.currentUserId());
            m.setCreatedAt(now);
            m.setUpdatedBy(scopeService.currentUserId());
            m.setUpdatedAt(now);
            m.setVersion(0);
            insertOrConflict(() -> mappingMapper.insert(m));
            existing = m;
        } else {
            existing.setFreeeAccountName(name);
            if (request.getFreeeAccountItemId() != null) {
                existing.setFreeeAccountItemId(request.getFreeeAccountItemId());
            }
            existing.setGlAccountId(account.getId());
            existing.setUpdatedBy(scopeService.currentUserId());
            existing.setUpdatedAt(now);
            requireOneRow(mappingMapper.updateById(existing));
        }
        return toMappingView(existing, accountsById(tenantId, entityId));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteMapping(Long mappingId) {
        GlFreeeAccountMapping m = mappingMapper.selectById(mappingId);
        if (m == null) {
            throw BusinessException.of("error.gl.comparison.mappingNotFound");
        }
        scopeService.assertEntityAccess(m.getTenantId(), m.getLegalEntityId());
        mappingMapper.deleteById(mappingId);
    }

    private GlFreeeAccountMapping findMapping(String tenantId, Long entityId, Long itemId, String name) {
        if (itemId != null) {
            GlFreeeAccountMapping byId = mappingMapper.selectOne(new LambdaQueryWrapper<GlFreeeAccountMapping>()
                    .eq(GlFreeeAccountMapping::getTenantId, tenantId)
                    .eq(GlFreeeAccountMapping::getLegalEntityId, entityId)
                    .eq(GlFreeeAccountMapping::getFreeeAccountItemId, itemId));
            if (byId != null) {
                return byId;
            }
        }
        List<GlFreeeAccountMapping> byName = mappingMapper.selectList(new LambdaQueryWrapper<GlFreeeAccountMapping>()
                .eq(GlFreeeAccountMapping::getTenantId, tenantId)
                .eq(GlFreeeAccountMapping::getLegalEntityId, entityId)
                .eq(GlFreeeAccountMapping::getFreeeAccountName, name));
        // 同名が複数あるとき、または別の勘定科目IDの対応があるときは勝手に上書きせず新規として扱う
        if (byName.size() != 1) {
            return null;
        }
        GlFreeeAccountMapping named = byName.get(0);
        if (itemId != null && named.getFreeeAccountItemId() != null
                && !itemId.equals(named.getFreeeAccountItemId())) {
            return null;
        }
        return named;
    }

    private MappingView toMappingView(GlFreeeAccountMapping m, Map<Long, GlAccount> accounts) {
        MappingView v = new MappingView();
        v.setId(m.getId());
        v.setLegalEntityId(m.getLegalEntityId());
        v.setFreeeAccountItemId(m.getFreeeAccountItemId());
        v.setFreeeAccountName(m.getFreeeAccountName());
        v.setGlAccountId(m.getGlAccountId());
        GlAccount a = accounts.get(m.getGlAccountId());
        if (a != null) {
            v.setGlAccountCode(a.getCode());
            v.setGlAccountName(a.getName());
        }
        return v;
    }

    // ------------------------------------------------------------ 取込

    @Override
    public ComparisonView importTrialFromApi(Long legalEntityId, String targetMonth) {
        // freee への HTTP 呼出しは DB transaction の外で行い、保存だけを transaction に入れる
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        YearMonth month = parseMonth(targetMonth);
        IntegrationConnection connection = resolveFreeeConnection(tenantId, entityId);
        // freee から取っている間にほかの人が取り込んだかを、保存の時に確かめる（#1903）
        GlFreeeTrialSnapshot before = latestSnapshot(tenantId, entityId, month);
        CanonicalTrialBalance fetched;
        try {
            fetched = freeeProvider.fetchTrialBalance(connection, month.atDay(1), month.atEndOfMonth());
        } catch (BusinessException e) {
            throw e;
        } catch (RuntimeException e) {
            // 応答本文・例外文言は画面へ出さない。CSV 取込へ案内する。
            log.warn("freee trial balance fetch failed: error_code={}", e.getClass().getSimpleName());
            throw BusinessException.of("error.gl.comparison.freeeFetchFailed");
        }
        TransactionTemplate saving = new TransactionTemplate(transactionManager);
        // lock を取った後に、ほかの取込が commit した行を読む
        saving.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return saving.execute(status -> {
            lockMonthForImport(tenantId, entityId, month);
            GlFreeeTrialSnapshot now = latestSnapshot(tenantId, entityId, month);
            if (!Objects.equals(before == null ? null : before.getId(), now == null ? null : now.getId())) {
                throw BusinessException.of(409, "error.common.optimisticLock");
            }
            // API 取込は常に trial_bs と trial_pl の両方を取るため、行が0件でも両区分を含む
            GlFreeeTrialSnapshot snapshot = newSnapshot(tenantId, entityId, month, "API",
                    fetched.isUpToDate() ? 1 : 0, truncate(fetched.getUpToDateReasons(), 1000),
                    connection.getExternalCompanyId(), "BS,PL");
            snapshotMapper.insert(snapshot);
            if (fetched.getRows() != null) {
                for (CanonicalTrialBalance.Row row : fetched.getRows()) {
                    // 合計・利益の行は科目ではないため取り込まない（CSV取込と同じ扱い）
                    if (row.getAccountItemName() == null || row.getAccountItemName().isBlank()
                            || isTotalRow(row.getAccountItemName())) {
                        continue;
                    }
                    GlFreeeTrialRow r = new GlFreeeTrialRow();
                    r.setTenantId(tenantId);
                    r.setSnapshotId(snapshot.getId());
                    r.setReportType(row.getReportType());
                    r.setFreeeAccountItemId(row.getAccountItemId());
                    r.setFreeeAccountName(row.getAccountItemName() == null ? "" : row.getAccountItemName());
                    r.setOpeningBalance(nz(row.getOpeningBalance()));
                    r.setDebitAmount(nz(row.getDebitAmount()));
                    r.setCreditAmount(nz(row.getCreditAmount()));
                    r.setClosingBalance(nz(row.getClosingBalance()));
                    trialRowMapper.insert(r);
                }
            }
            return buildComparison(tenantId, entityId, month, null);
        });
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ComparisonView importTrialFromCsv(Long legalEntityId, String targetMonth, InputStream csv) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        YearMonth month = parseMonth(targetMonth);
        lockMonthForImport(tenantId, entityId, month);
        List<List<String>> rows = parseCsv(csv);
        if (rows.isEmpty()) {
            throw BusinessException.of("error.gl.comparison.csvEmpty");
        }
        Map<String, Integer> header = headerIndex(rows.get(0));
        int nameCol = requireColumn(header, "勘定科目名", "科目名", "account_item_name");
        // 区分列が無いと BS / PL を判別できず、別ファイル取込で片方が消えるため必須にする
        int reportCol = requireColumn(header, "区分", "report_type", "貸借/損益");
        int itemIdCol = column(header, "勘定科目ID", "account_item_id", "freee勘定科目ID");
        int openingCol = requireColumn(header, "期首残高", "開始残高", "opening_balance");
        int debitCol = requireColumn(header, "借方金額", "借方", "debit_amount");
        int creditCol = requireColumn(header, "貸方金額", "貸方", "credit_amount");
        int closingCol = requireColumn(header, "期末残高", "残高", "closing_balance");

        List<GlFreeeTrialRow> parsed = new ArrayList<>();
        for (int i = 1; i < rows.size(); i++) {
            List<String> row = rows.get(i);
            String name = cell(row, nameCol);
            if (name == null || name.isBlank() || isTotalRow(name)) {
                continue;
            }
            GlFreeeTrialRow r = new GlFreeeTrialRow();
            r.setTenantId(tenantId);
            r.setReportType(parseReportType(cell(row, reportCol), i + 1));
            r.setFreeeAccountItemId(parseLongOrNull(cell(row, itemIdCol)));
            r.setFreeeAccountName(name.trim());
            r.setOpeningBalance(parseAmount(cell(row, openingCol), i + 1));
            r.setDebitAmount(parseAmount(cell(row, debitCol), i + 1));
            r.setCreditAmount(parseAmount(cell(row, creditCol), i + 1));
            r.setClosingBalance(parseAmount(cell(row, closingCol), i + 1));
            parsed.add(r);
        }
        if (parsed.isEmpty()) {
            throw BusinessException.of("error.gl.comparison.csvEmpty");
        }
        // freee の画面出力は BS と PL が別ファイルになるため、今回取り込んだ区分だけを
        // 保存する。もう一方の区分は比較の組み立て時に前の取込から引き継ぎ、その区分の
        // 取込日時のまま表示する（新しい取込日時の値に見せない）。
        boolean hasBs = parsed.stream().anyMatch(r -> "BS".equals(r.getReportType()));
        boolean hasPl = parsed.stream().anyMatch(r -> "PL".equals(r.getReportType()));
        String includedTypes = (hasBs && hasPl) ? "BS,PL" : (hasBs ? "BS" : "PL");
        GlFreeeTrialSnapshot snapshot = newSnapshot(tenantId, entityId, month, "CSV", 1, null, null, includedTypes);
        snapshotMapper.insert(snapshot);
        for (GlFreeeTrialRow r : parsed) {
            r.setSnapshotId(snapshot.getId());
            trialRowMapper.insert(r);
        }
        return buildComparison(tenantId, entityId, month, null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ComparisonView recordEmptyTrial(Long legalEntityId, String targetMonth, String reportType) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        YearMonth month = parseMonth(targetMonth);
        lockMonthForImport(tenantId, entityId, month);
        String normalized = normalizeReportType(reportType);
        // 集計途中（up_to_date=0）の区分を0件で上書きすると、手動で最新扱いにできてしまうため拒否する
        ResolvedSnapshots current = resolveCurrentSnapshots(tenantId, entityId, month);
        GlFreeeTrialSnapshot currentTypeSnapshot = current.snapshotByType().get(normalized);
        if (currentTypeSnapshot != null
                && (currentTypeSnapshot.getUpToDate() == null || currentTypeSnapshot.getUpToDate() != 1)) {
            throw BusinessException.of("error.gl.comparison.cannotRecordEmptyNotUpToDate");
        }
        GlFreeeTrialSnapshot snapshot = newSnapshot(tenantId, entityId, month, "CSV", 1, null, null, normalized);
        snapshotMapper.insert(snapshot);
        return buildComparison(tenantId, entityId, month, null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ComparisonView importJournalFromCsv(Long legalEntityId, String targetMonth, InputStream csv) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        YearMonth month = parseMonth(targetMonth);
        lockMonthForImport(tenantId, entityId, month);
        List<List<String>> rows = parseCsv(csv);
        if (rows.isEmpty()) {
            throw BusinessException.of("error.gl.comparison.csvEmpty");
        }
        Map<String, Integer> header = headerIndex(rows.get(0));
        // freee 仕訳帳CSV（generic_v2 想定）と単純形式の両方を受ける:
        //   単純形式: 取引日 / 借貸 / 勘定科目名 / 金額 / 摘要
        //   借方・貸方を列で分ける形式: 取引日 / 借方勘定科目名 / 借方金額 / 貸方勘定科目名 / 貸方金額 / 摘要
        int dateCol = requireColumn(header, "取引日", "日付", "発生日", "transaction_date", "date");
        int summaryCol = column(header, "摘要", "summary", "内容");
        int sideCol = column(header, "借貸", "side");
        int nameCol = column(header, "勘定科目名", "勘定科目", "科目名", "account_item_name");
        int amountCol = column(header, "金額", "金額（円）", "amount");
        int debitNameCol = column(header, "借方勘定科目名", "借方勘定科目", "借方科目名", "借方科目");
        int debitAmountCol = column(header, "借方金額", "借方金額（円）", "借方");
        int creditNameCol = column(header, "貸方勘定科目名", "貸方勘定科目", "貸方科目名", "貸方科目");
        int creditAmountCol = column(header, "貸方金額", "貸方金額（円）", "貸方");
        boolean splitForm = debitNameCol >= 0 || creditNameCol >= 0;
        if (splitForm) {
            // 金額列が無いとその側の明細が黙って全部捨てられるため、4列すべて必須にする
            if (debitNameCol < 0 || creditNameCol < 0 || debitAmountCol < 0 || creditAmountCol < 0) {
                throw BusinessException.of("error.gl.comparison.csvHeaderMissing");
            }
        } else if (sideCol < 0 || nameCol < 0 || amountCol < 0) {
            throw BusinessException.of("error.gl.comparison.csvHeaderMissing");
        }

        List<GlFreeeJournalLine> parsed = new ArrayList<>();
        int excludedOutOfMonth = 0;
        for (int i = 1; i < rows.size(); i++) {
            List<String> row = rows.get(i);
            String dateText = cell(row, dateCol);
            if (dateText == null || dateText.isBlank()) {
                continue;
            }
            LocalDate date = parseDate(dateText.trim(), i + 1);
            if (!YearMonth.from(date).equals(month)) {
                // 対象月以外の明細（年度分の仕訳帳など）は取り込まず、除外件数を画面に出す
                excludedOutOfMonth++;
                continue;
            }
            String summary = truncate(trimOrNull(cell(row, summaryCol)), 500);
            if (splitForm) {
                addJournalLine(parsed, tenantId, i + 1, date, "DEBIT",
                        cell(row, debitNameCol), cell(row, debitAmountCol), summary);
                addJournalLine(parsed, tenantId, i + 1, date, "CREDIT",
                        cell(row, creditNameCol), cell(row, creditAmountCol), summary);
            } else {
                String sideText = Objects.toString(cell(row, sideCol), "").trim();
                String side = switch (sideText) {
                    case "借方", "DEBIT", "借" -> "DEBIT";
                    case "貸方", "CREDIT", "貸" -> "CREDIT";
                    default -> throw BusinessException.of("error.gl.comparison.csvRowInvalid", i + 1);
                };
                addJournalLine(parsed, tenantId, i + 1, date, side,
                        cell(row, nameCol), cell(row, amountCol), summary);
            }
        }
        if (parsed.isEmpty()) {
            if (excludedOutOfMonth > 0) {
                throw BusinessException.of("error.gl.comparison.journalAllOutOfMonth");
            }
            throw BusinessException.of("error.gl.comparison.csvEmpty");
        }
        GlFreeeJournalImport imp = new GlFreeeJournalImport();
        imp.setTenantId(tenantId);
        imp.setLegalEntityId(entityId);
        imp.setTargetMonth(month.toString());
        imp.setSource("CSV");
        imp.setFetchedAt(LocalDateTime.now(clock));
        imp.setFetchedBy(scopeService.currentUserId());
        imp.setCreatedAt(imp.getFetchedAt());
        journalImportMapper.insert(imp);
        for (GlFreeeJournalLine line : parsed) {
            line.setImportId(imp.getId());
            journalLineMapper.insert(line);
        }
        ComparisonView view = buildComparison(tenantId, entityId, month, null);
        view.getJournal().setExcludedOutOfMonthCount(excludedOutOfMonth);
        return view;
    }

    private void addJournalLine(List<GlFreeeJournalLine> parsed, String tenantId, int lineNo,
                                LocalDate date, String side, String name, String amountText, String summary) {
        if (name == null || name.isBlank()) {
            return;
        }
        BigDecimal amount = parseAmount(amountText, lineNo);
        if (amount.signum() == 0) {
            return;
        }
        if (amount.signum() < 0) {
            throw BusinessException.of("error.gl.comparison.csvRowInvalid", lineNo);
        }
        GlFreeeJournalLine line = new GlFreeeJournalLine();
        line.setTenantId(tenantId);
        line.setLineNo(lineNo);
        line.setTransactionDate(date);
        line.setSide(side);
        line.setFreeeAccountName(name.trim());
        line.setAmount(amount);
        line.setSummary(summary);
        parsed.add(line);
    }

    private IntegrationConnection resolveFreeeConnection(String tenantId, Long entityId) {
        IntegrationConnection connection = connectionService.getConnection(tenantId, entityId, "freee", "accounting");
        if (connection == null) {
            // 会計接続は通常、全社共通（legal_entity_id NULL）。法人別が無ければ共通を使う。
            connection = connectionService.getConnection(tenantId, null, "freee", "accounting");
        }
        if (connection == null || connection.getExternalCompanyId() == null) {
            throw BusinessException.of("error.gl.comparison.freeeNotConnected");
        }
        if (connection.getLegalEntityId() != null && !entityId.equals(connection.getLegalEntityId())) {
            throw BusinessException.of(403, "LEGAL_ENTITY_MISMATCH");
        }
        return connection;
    }

    private record ResolvedSnapshots(
            GlFreeeTrialSnapshot latest,
            Map<String, GlFreeeTrialSnapshot> snapshotByType,
            Map<String, Integer> rowCountByType,
            List<GlFreeeTrialRow> trialRows) {
    }

    /**
     * 区分（BS / PL）ごとに、その区分を含む最新の取込を解決する。
     * 片方だけ取り込み直したとき、もう片方は前の取込の値・取込日時のまま引き継ぎとして扱う。
     */
    private ResolvedSnapshots resolveCurrentSnapshots(String tenantId, Long entityId, YearMonth month) {
        List<GlFreeeTrialSnapshot> snapshots = snapshotMapper.selectList(
                new LambdaQueryWrapper<GlFreeeTrialSnapshot>()
                        .eq(GlFreeeTrialSnapshot::getTenantId, tenantId)
                        .eq(GlFreeeTrialSnapshot::getLegalEntityId, entityId)
                        .eq(GlFreeeTrialSnapshot::getTargetMonth, month.toString())
                        .orderByDesc(GlFreeeTrialSnapshot::getFetchedAt)
                        .orderByDesc(GlFreeeTrialSnapshot::getId));
        GlFreeeTrialSnapshot latest = snapshots.isEmpty() ? null : snapshots.get(0);
        Map<String, GlFreeeTrialSnapshot> snapshotByType = new LinkedHashMap<>();
        Map<String, Integer> rowCountByType = new HashMap<>();
        List<GlFreeeTrialRow> trialRows = new ArrayList<>();
        for (GlFreeeTrialSnapshot candidate : snapshots) {
            if (snapshotByType.size() >= 2) {
                break;
            }
            List<GlFreeeTrialRow> rows = trialRowMapper.selectList(new LambdaQueryWrapper<GlFreeeTrialRow>()
                    .eq(GlFreeeTrialRow::getTenantId, tenantId)
                    .eq(GlFreeeTrialRow::getSnapshotId, candidate.getId())
                    .orderByAsc(GlFreeeTrialRow::getId));
            if (rows == null) {
                rows = List.of();
            }
            Set<String> coveredTypes = includedTypesOf(candidate, rows);
            Set<String> adoptedTypes = new LinkedHashSet<>();
            for (String type : coveredTypes) {
                if (!snapshotByType.containsKey(type)) {
                    snapshotByType.put(type, candidate);
                    rowCountByType.put(type, 0);
                    adoptedTypes.add(type);
                }
            }
            for (GlFreeeTrialRow row : rows) {
                if (adoptedTypes.contains(row.getReportType())) {
                    trialRows.add(row);
                    rowCountByType.merge(row.getReportType(), 1, Integer::sum);
                }
            }
        }
        return new ResolvedSnapshots(latest, snapshotByType, rowCountByType, trialRows);
    }

    private GlFreeeTrialSnapshot newSnapshot(String tenantId, Long entityId, YearMonth month, String source,
                                             int upToDate, String reasons, Long companyId,
                                             String includedReportTypes) {
        GlFreeeTrialSnapshot s = new GlFreeeTrialSnapshot();
        s.setTenantId(tenantId);
        s.setLegalEntityId(entityId);
        s.setTargetMonth(month.toString());
        s.setSource(source);
        s.setUpToDate(upToDate);
        s.setUpToDateReasons(reasons);
        s.setIncludedReportTypes(includedReportTypes);
        s.setFreeeCompanyId(companyId);
        s.setFetchedAt(LocalDateTime.now(clock));
        s.setFetchedBy(scopeService.currentUserId());
        s.setCreatedAt(s.getFetchedAt());
        return s;
    }

    /**
     * その取込がどの区分（BS / PL）を対象にしたかを返す。
     * API 取込は毎回 trial_bs と trial_pl の両方を取るため、行が0件でも両区分を返す。
     * CSV 取込は included_report_types を優先し、NULL の既存行だけ行の有無から判定する。
     */
    private static Set<String> includedTypesOf(GlFreeeTrialSnapshot candidate, List<GlFreeeTrialRow> rows) {
        if ("API".equals(candidate.getSource())) {
            return Set.of("BS", "PL");
        }
        String included = candidate.getIncludedReportTypes();
        if (included != null && !included.isBlank()) {
            Set<String> result = new LinkedHashSet<>();
            for (String token : included.split(",")) {
                String t = token.trim().toUpperCase();
                if ("BS".equals(t) || "PL".equals(t)) {
                    result.add(t);
                }
            }
            if (!result.isEmpty()) {
                return result;
            }
        }
        Set<String> fromRows = new LinkedHashSet<>();
        for (GlFreeeTrialRow row : rows) {
            if ("BS".equals(row.getReportType()) || "PL".equals(row.getReportType())) {
                fromRows.add(row.getReportType());
            }
        }
        return fromRows;
    }

    private static String normalizeReportType(String reportType) {
        if (reportType == null || reportType.isBlank()) {
            throw BusinessException.of("error.gl.validation.reportTypeRequired");
        }
        String normalized = reportType.trim().toUpperCase();
        if ("BS".equals(normalized) || "PL".equals(normalized)) {
            return normalized;
        }
        throw BusinessException.of("error.gl.validation.reportTypeInvalid");
    }

    // ------------------------------------------------------------ 比較の組み立て

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ComparisonView getComparison(Long legalEntityId, String targetMonth) {
        return getComparison(legalEntityId, targetMonth, null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ComparisonView getComparison(Long legalEntityId, String targetMonth, Long accountId) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        return buildComparison(tenantId, entityId, parseMonth(targetMonth), accountId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ComparisonView saveReason(ReasonSaveRequest request) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(request.getLegalEntityId());
        YearMonth month = parseMonth(request.getTargetMonth());
        if (!GlComparisonDtos.REASON_CODES.contains(request.getReasonCode())) {
            throw BusinessException.of("error.gl.validation.diffReasonRequired");
        }
        ComparisonView view = buildComparison(tenantId, entityId, month, null);
        String fingerprint = diffFingerprintOf(view, request.getTargetType(), request.getTargetKey());
        if (fingerprint == null) {
            throw BusinessException.of("error.gl.comparison.diffNotFound");
        }
        GlFreeeDiffReason existing = reasonMapper.selectOne(new LambdaQueryWrapper<GlFreeeDiffReason>()
                .eq(GlFreeeDiffReason::getTenantId, tenantId)
                .eq(GlFreeeDiffReason::getLegalEntityId, entityId)
                .eq(GlFreeeDiffReason::getTargetMonth, month.toString())
                .eq(GlFreeeDiffReason::getTargetType, request.getTargetType())
                .eq(GlFreeeDiffReason::getTargetKey, request.getTargetKey()));
        LocalDateTime now = LocalDateTime.now(clock);
        if (existing == null) {
            GlFreeeDiffReason r = new GlFreeeDiffReason();
            r.setTenantId(tenantId);
            r.setLegalEntityId(entityId);
            r.setTargetMonth(month.toString());
            r.setTargetType(request.getTargetType());
            r.setTargetKey(request.getTargetKey());
            r.setReasonCode(request.getReasonCode());
            r.setMemo(trimOrNull(request.getMemo()));
            r.setDiffFingerprint(fingerprint);
            r.setCreatedBy(scopeService.currentUserId());
            r.setCreatedAt(now);
            r.setUpdatedBy(scopeService.currentUserId());
            r.setUpdatedAt(now);
            insertOrConflict(() -> reasonMapper.insert(r));
        } else {
            // #1866: 画面で見せていた理由・メモと違えば、ほかの人が先に直している。上書きせず知らせる。
            // 確かめた値を更新の条件にも付け、同時の保存でも片方だけを通す。
            // 今の値が保存したい値と同じ（同じ保存の 2 回目）なら、そのまま通す。
            if (!sameReason(existing, request.getShownReasonCode(), request.getShownMemo())
                    && !sameReason(existing, request.getReasonCode(), request.getMemo())) {
                throw BusinessException.of(409, "error.gl.comparison.reasonChanged");
            }
            LambdaUpdateWrapper<GlFreeeDiffReason> update = new LambdaUpdateWrapper<GlFreeeDiffReason>()
                    .eq(GlFreeeDiffReason::getId, existing.getId())
                    .eq(GlFreeeDiffReason::getReasonCode, existing.getReasonCode())
                    .set(GlFreeeDiffReason::getReasonCode, request.getReasonCode())
                    .set(GlFreeeDiffReason::getMemo, trimOrNull(request.getMemo()))
                    .set(GlFreeeDiffReason::getDiffFingerprint, fingerprint)
                    .set(GlFreeeDiffReason::getUpdatedBy, scopeService.currentUserId())
                    .set(GlFreeeDiffReason::getUpdatedAt, now);
            if (existing.getMemo() == null) {
                update.isNull(GlFreeeDiffReason::getMemo);
            } else {
                update.eq(GlFreeeDiffReason::getMemo, existing.getMemo());
            }
            if (reasonMapper.update(null, update) != 1) {
                throw BusinessException.of(409, "error.gl.comparison.reasonChanged");
            }
        }
        return buildComparison(tenantId, entityId, month, null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ComparisonView agree(Long legalEntityId, String targetMonth) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        YearMonth month = parseMonth(targetMonth);
        ComparisonView view = buildComparison(tenantId, entityId, month, null);
        if (!view.isCanAgree()) {
            throw BusinessException.of("error.gl.comparison.cannotAgree");
        }
        GlFreeeComparison record = ensureComparisonRecord(tenantId, entityId, month);
        record.setStatus("AGREED");
        record.setAgreedAt(LocalDateTime.now(clock));
        record.setAgreedBy(scopeService.currentUserId());
        GlFreeeTrialSnapshot snapshot = latestSnapshot(tenantId, entityId, month);
        record.setAgreedSnapshotId(snapshot == null ? null : snapshot.getId());
        record.setAgreedFingerprint(fingerprint(view));
        record.setUpdatedAt(LocalDateTime.now(clock));
        requireOneRow(comparisonMapper.updateById(record));
        return buildComparison(tenantId, entityId, month, null);
    }

    private ComparisonView buildComparison(String tenantId, Long entityId, YearMonth month, Long accountId) {
        Map<Long, GlAccount> accounts = accountsById(tenantId, entityId);
        List<GlFreeeAccountMapping> mappings = mappingMapper.selectList(
                new LambdaQueryWrapper<GlFreeeAccountMapping>()
                        .eq(GlFreeeAccountMapping::getTenantId, tenantId)
                        .eq(GlFreeeAccountMapping::getLegalEntityId, entityId));
        Map<Long, GlFreeeAccountMapping> mappingByItemId = new HashMap<>();
        Map<String, List<GlFreeeAccountMapping>> mappingsByName = new HashMap<>();
        for (GlFreeeAccountMapping m : mappings) {
            if (m.getFreeeAccountItemId() != null) {
                mappingByItemId.put(m.getFreeeAccountItemId(), m);
            }
            mappingsByName.computeIfAbsent(m.getFreeeAccountName(), k -> new ArrayList<>()).add(m);
        }

        ResolvedSnapshots resolved = resolveCurrentSnapshots(tenantId, entityId, month);
        GlFreeeTrialSnapshot snapshot = resolved.latest();
        Map<String, GlFreeeTrialSnapshot> snapshotByType = resolved.snapshotByType();
        Map<String, Integer> rowCountByType = resolved.rowCountByType();
        List<GlFreeeTrialRow> trialRows = resolved.trialRows();
        List<SnapshotTypeView> snapshotTypes = new ArrayList<>();
        for (String reportType : List.of("BS", "PL")) {
            GlFreeeTrialSnapshot typeSnapshot = snapshotByType.get(reportType);
            if (typeSnapshot == null) {
                continue;
            }
            SnapshotTypeView typeView = new SnapshotTypeView();
            typeView.setReportType(reportType);
            typeView.setSource(typeSnapshot.getSource());
            typeView.setFetchedAt(typeSnapshot.getFetchedAt());
            typeView.setUpToDate(typeSnapshot.getUpToDate() != null && typeSnapshot.getUpToDate() == 1);
            typeView.setCarried(snapshot == null
                    || (typeSnapshot != snapshot && !Objects.equals(typeSnapshot.getId(), snapshot.getId())));
            typeView.setRowCount(rowCountByType.getOrDefault(reportType, 0));
            snapshotTypes.add(typeView);
        }
        boolean bothTypesImported = snapshotByType.containsKey("BS") && snapshotByType.containsKey("PL");
        boolean allTypesUpToDate = !snapshotTypes.isEmpty()
                && snapshotTypes.stream().allMatch(SnapshotTypeView::isUpToDate);
        String upToDateReasons = snapshotByType.values().stream()
                .filter(s -> s.getUpToDate() == null || s.getUpToDate() != 1)
                .map(GlFreeeTrialSnapshot::getUpToDateReasons)
                .filter(Objects::nonNull)
                .distinct()
                .reduce((a, b) -> a + " / " + b)
                .orElse(null);

        Map<Long, Amounts> freeeByAccount = new HashMap<>();
        Map<Long, List<String>> freeeNamesByAccount = new HashMap<>();
        List<UnmappedAccount> unmapped = new ArrayList<>();
        for (GlFreeeTrialRow row : trialRows) {
            Amounts amounts = amounts(row.getOpeningBalance(), row.getDebitAmount(),
                    row.getCreditAmount(), row.getClosingBalance());
            GlFreeeAccountMapping mapping = resolveMapping(mappingByItemId, mappingsByName,
                    row.getFreeeAccountItemId(), row.getFreeeAccountName());
            if (mapping == null || !accounts.containsKey(mapping.getGlAccountId())) {
                UnmappedAccount u = new UnmappedAccount();
                u.setFreeeAccountItemId(row.getFreeeAccountItemId());
                u.setFreeeAccountName(row.getFreeeAccountName());
                u.setReportType(row.getReportType());
                u.setFreee(amounts);
                unmapped.add(u);
            } else {
                // 控除科目（区分の通常側と正常残高側が逆）は freee が控除としてマイナスで
                // 返すため、期首・期末の符号を反転して自社側（正常残高側を正）にそろえる。
                // 期間の借方・貸方金額はそのまま比べる。
                if (isContraAccount(accounts.get(mapping.getGlAccountId()))) {
                    amounts.setOpening(amounts.getOpening().negate());
                    amounts.setClosing(amounts.getClosing().negate());
                }
                addInto(freeeByAccount.computeIfAbsent(mapping.getGlAccountId(), k -> new Amounts()), amounts);
                freeeNamesByAccount.computeIfAbsent(mapping.getGlAccountId(), k -> new ArrayList<>())
                        .add(row.getFreeeAccountName());
            }
        }

        Map<Long, Amounts> localByAccount = localAmounts(tenantId, entityId, month, accounts);
        Map<String, GlFreeeDiffReason> reasons = reasonsByTarget(tenantId, entityId, month);

        List<ComparisonRow> rows = new ArrayList<>();
        List<GlAccount> sorted = accounts.values().stream()
                .sorted(Comparator.comparing(GlAccount::getSortOrder,
                                Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(GlAccount::getCode))
                .toList();
        int unexplained = unmapped.size();
        boolean anyDiff = false;
        for (GlAccount account : sorted) {
            Amounts local = localByAccount.getOrDefault(account.getId(), new Amounts());
            Amounts freee = freeeByAccount.getOrDefault(account.getId(), new Amounts());
            Amounts diff = subtract(local, freee);
            boolean hasDiff = snapshot != null && !isZero(diff);
            ComparisonRow row = new ComparisonRow();
            row.setGlAccountId(account.getId());
            row.setGlAccountCode(account.getCode());
            row.setGlAccountName(account.getName());
            row.setCategory(account.getCategory());
            row.setNormalBalance(account.getNormalBalance());
            row.setFreeeAccountNames(freeeNamesByAccount.getOrDefault(account.getId(), List.of()));
            row.setLocal(local);
            row.setFreee(freee);
            row.setDiff(diff);
            row.setHasDiff(hasDiff);
            row.setLocalJournalPath("/general-ledger/books?legalEntityId=" + entityId
                    + "&accountId=" + account.getId()
                    + "&dateFrom=" + month.atDay(1) + "&dateTo=" + month.atEndOfMonth());
            row.setFreeeJournalPath("/general-ledger/comparison?legalEntityId=" + entityId
                    + "&targetMonth=" + month + "&accountId=" + account.getId() + "#journal");
            if (hasDiff) {
                anyDiff = true;
                GlFreeeDiffReason reason = reasons.get("ACCOUNT:" + account.getId());
                if (reason != null) {
                    row.setReasonCode(reason.getReasonCode());
                    row.setMemo(reason.getMemo());
                    row.setReasonEffective(reason.getDiffFingerprint().equals(accountDiffFingerprint(row)));
                }
                if (!row.isReasonEffective()) {
                    unexplained++;
                }
            }
            rows.add(row);
        }

        JournalComparison journal = buildJournalComparison(tenantId, entityId, month, accounts,
                mappingByItemId, mappingsByName, reasons, accountId);
        if (journal.isImported()) {
            unexplained += countUnexplained(journal.getFreeeOnly()) + countUnexplained(journal.getLocalOnly());
            if (!journal.getFreeeOnly().isEmpty() || !journal.getLocalOnly().isEmpty()) {
                anyDiff = true;
            }
        }

        ComparisonView view = new ComparisonView();
        view.setLegalEntityId(entityId);
        view.setTargetMonth(month.toString());
        view.setSnapshotImported(snapshot != null);
        view.setBothTypesImported(bothTypesImported);
        view.setSnapshotTypes(snapshotTypes);
        if (snapshot != null) {
            view.setSnapshotSource(snapshot.getSource());
            view.setSnapshotFetchedAt(snapshot.getFetchedAt());
            // 引き継いだ区分が集計途中の値なら、全体も最新とは判定しない
            view.setUpToDate(allTypesUpToDate);
            view.setUpToDateReasons(upToDateReasons);
        }
        view.setRows(rows);
        view.setUnmappedAccounts(unmapped);
        view.setUnexplainedDiffCount(unexplained);
        view.setJournal(journal);

        GlFreeeComparison record = comparisonMapper.selectOne(new LambdaQueryWrapper<GlFreeeComparison>()
                .eq(GlFreeeComparison::getTenantId, tenantId)
                .eq(GlFreeeComparison::getLegalEntityId, entityId)
                .eq(GlFreeeComparison::getTargetMonth, month.toString()));
        boolean upToDate = snapshot != null && Boolean.TRUE.equals(view.getUpToDate());
        boolean canAgree = snapshot != null && bothTypesImported && upToDate && unmapped.isEmpty() && unexplained == 0;
        String status;
        if (record != null && record.getAgreedFingerprint() != null
                && ("AGREED".equals(record.getStatus()) || "RECHECK".equals(record.getStatus()))) {
            view.setAgreedAt(record.getAgreedAt());
            if (bothTypesImported && upToDate && unmapped.isEmpty()
                    && record.getAgreedFingerprint().equals(fingerprint(view))) {
                status = "AGREED";
                canAgree = false;
                if (!"AGREED".equals(record.getStatus())) {
                    record.setStatus("AGREED");
                    record.setUpdatedAt(LocalDateTime.now(clock));
                    comparisonMapper.updateById(record);
                }
            } else {
                // 一致記録の後に freee 側か自社側の数値・揃い状態が変わった
                status = "RECHECK";
                if (!"RECHECK".equals(record.getStatus())) {
                    record.setStatus("RECHECK");
                    record.setUpdatedAt(LocalDateTime.now(clock));
                    comparisonMapper.updateById(record);
                }
            }
        } else if (snapshot == null) {
            status = "NOT_IMPORTED";
        } else if (!bothTypesImported || !upToDate || !unmapped.isEmpty()) {
            status = "INCOMPLETE";
        } else if (anyDiff) {
            status = "DIFF";
        } else {
            status = "NO_DIFF";
        }
        view.setStatus(status);
        view.setCanAgree(canAgree && !"AGREED".equals(status));
        return view;
    }

    private JournalComparison buildJournalComparison(String tenantId, Long entityId, YearMonth month,
                                                     Map<Long, GlAccount> accounts,
                                                     Map<Long, GlFreeeAccountMapping> mappingByItemId,
                                                     Map<String, List<GlFreeeAccountMapping>> mappingsByName,
                                                     Map<String, GlFreeeDiffReason> reasons, Long accountId) {
        JournalComparison result = new JournalComparison();
        result.setFreeeOnly(new ArrayList<>());
        result.setLocalOnly(new ArrayList<>());
        if (accountId != null) {
            result.setAccountId(accountId);
            GlAccount filterAccount = accounts.get(accountId);
            if (filterAccount != null) {
                result.setAccountCode(filterAccount.getCode());
                result.setAccountName(filterAccount.getName());
            }
            result.setAccountLines(new ArrayList<>());
        }
        GlFreeeJournalImport imp = journalImportMapper.selectOne(new LambdaQueryWrapper<GlFreeeJournalImport>()
                .eq(GlFreeeJournalImport::getTenantId, tenantId)
                .eq(GlFreeeJournalImport::getLegalEntityId, entityId)
                .eq(GlFreeeJournalImport::getTargetMonth, month.toString())
                .orderByDesc(GlFreeeJournalImport::getFetchedAt)
                .orderByDesc(GlFreeeJournalImport::getId)
                .last("LIMIT 1"));
        if (imp == null) {
            result.setImported(false);
            return result;
        }
        result.setImported(true);
        result.setFetchedAt(imp.getFetchedAt());
        List<GlFreeeJournalLine> freeeLines = journalLineMapper.selectList(
                new LambdaQueryWrapper<GlFreeeJournalLine>()
                        .eq(GlFreeeJournalLine::getTenantId, tenantId)
                        .eq(GlFreeeJournalLine::getImportId, imp.getId())
                        .orderByAsc(GlFreeeJournalLine::getLineNo)
                        .orderByAsc(GlFreeeJournalLine::getId));

        // 自社確定仕訳の明細（対象月）。確定仕訳は読むだけ。
        List<GlEntry> entries = entryMapper.selectList(new LambdaQueryWrapper<GlEntry>()
                .eq(GlEntry::getTenantId, tenantId)
                .eq(GlEntry::getLegalEntityId, entityId)
                .ge(GlEntry::getTransactionDate, month.atDay(1))
                .le(GlEntry::getTransactionDate, month.atEndOfMonth())
                .orderByAsc(GlEntry::getTransactionDate)
                .orderByAsc(GlEntry::getEntryNumber));
        Map<Long, GlEntry> entryById = new HashMap<>();
        for (GlEntry e : entries) {
            entryById.put(e.getId(), e);
        }
        List<GlLine> localLines = entries.isEmpty() ? List.of() : lineMapper.selectList(
                new LambdaQueryWrapper<GlLine>()
                        .eq(GlLine::getTenantId, tenantId)
                        .in(GlLine::getEntryId, entryById.keySet())
                        .orderByAsc(GlLine::getEntryId)
                        .orderByAsc(GlLine::getLineNo));

        // 理由の対象キーは行IDではなく内容の安定キー（日付・借貸・科目・金額・摘要＋
        // 同一内容内の連番）。同じCSVを取り込み直して行IDが変わっても理由が残る。
        // 連番は対応付けの結果ではなく全明細の中で数える（対応が付いてもずれない）。
        Map<Long, String> localTargetKeys = new HashMap<>();
        Map<String, Integer> localSeq = new HashMap<>();
        for (GlLine line : localLines) {
            GlEntry entry = entryById.get(line.getEntryId());
            if (entry == null) {
                continue;
            }
            String content = entry.getTransactionDate() + "|" + line.getSide() + "|" + line.getAccountId()
                    + "|" + nz(line.getAmount()).stripTrailingZeros().toPlainString()
                    + "|" + Objects.toString(entry.getSummary(), "");
            int seq = localSeq.merge(content, 1, Integer::sum);
            localTargetKeys.put(line.getId(), sha256("JOURNAL_LOCAL|" + content + "|" + seq));
        }

        // 日付・借貸・科目・金額で1件ずつ対応させる（同額が複数あれば件数で対応）
        Map<String, Deque<GlLine>> localByKey = new LinkedHashMap<>();
        for (GlLine line : localLines) {
            GlEntry entry = entryById.get(line.getEntryId());
            if (entry == null) {
                continue;
            }
            String key = journalKey(entry.getTransactionDate(), line.getSide(), line.getAccountId(), line.getAmount());
            localByKey.computeIfAbsent(key, k -> new ArrayDeque<>()).add(line);
        }
        int matched = 0;
        int unmappedLines = 0;
        Map<String, Integer> freeeSeq = new HashMap<>();
        for (GlFreeeJournalLine freeeLine : freeeLines) {
            String content = freeeLine.getTransactionDate() + "|" + freeeLine.getSide()
                    + "|" + freeeLine.getFreeeAccountName()
                    + "|" + nz(freeeLine.getAmount()).stripTrailingZeros().toPlainString()
                    + "|" + Objects.toString(freeeLine.getSummary(), "");
            int seq = freeeSeq.merge(content, 1, Integer::sum);
            String targetKey = sha256("JOURNAL_FREEE|" + content + "|" + seq);
            GlFreeeAccountMapping mapping = resolveMapping(mappingByItemId, mappingsByName,
                    freeeLine.getFreeeAccountItemId(), freeeLine.getFreeeAccountName());
            Long glAccountId = mapping == null ? null : mapping.getGlAccountId();
            boolean mapped = glAccountId != null && accounts.containsKey(glAccountId);
            JournalLineView view = toJournalView(freeeLine, mapped ? glAccountId : null, accounts, targetKey);
            if (!mapped) {
                unmappedLines++;
                applyReason(view, reasons.get("JOURNAL_FREEE:" + targetKey));
                result.getFreeeOnly().add(view);
                continue;
            }
            String key = journalKey(freeeLine.getTransactionDate(), freeeLine.getSide(),
                    glAccountId, freeeLine.getAmount());
            Deque<GlLine> queue = localByKey.get(key);
            if (queue != null && !queue.isEmpty()) {
                queue.poll();
                matched++;
                view.setMatched(true);
            } else {
                applyReason(view, reasons.get("JOURNAL_FREEE:" + targetKey));
                result.getFreeeOnly().add(view);
            }
            if (accountId != null && accountId.equals(glAccountId)) {
                result.getAccountLines().add(view);
            }
        }
        for (Deque<GlLine> queue : localByKey.values()) {
            for (GlLine line : queue) {
                GlEntry entry = entryById.get(line.getEntryId());
                JournalLineView v = new JournalLineView();
                v.setId(line.getId());
                v.setTargetKey(localTargetKeys.get(line.getId()));
                v.setTransactionDate(entry.getTransactionDate());
                v.setSide(line.getSide());
                v.setGlAccountId(line.getAccountId());
                v.setGlAccountCode(line.getAccountCode());
                v.setAccountName(line.getAccountName());
                v.setAmount(line.getAmount());
                v.setSummary(entry.getSummary());
                v.setEntryNumber(entry.getEntryNumber());
                applyReason(v, reasons.get("JOURNAL_LOCAL:" + v.getTargetKey()));
                result.getLocalOnly().add(v);
            }
        }
        result.getLocalOnly().sort(Comparator.comparing(JournalLineView::getTransactionDate)
                .thenComparing(JournalLineView::getId));
        result.setMatchedCount(matched);
        result.setUnmappedLineCount(unmappedLines);
        return result;
    }

    private JournalLineView toJournalView(GlFreeeJournalLine line, Long glAccountId,
                                          Map<Long, GlAccount> accounts, String targetKey) {
        JournalLineView v = new JournalLineView();
        v.setId(line.getId());
        v.setTargetKey(targetKey);
        v.setTransactionDate(line.getTransactionDate());
        v.setSide(line.getSide());
        v.setGlAccountId(glAccountId);
        GlAccount account = glAccountId == null ? null : accounts.get(glAccountId);
        if (account != null) {
            v.setGlAccountCode(account.getCode());
            v.setAccountName(account.getName());
        }
        v.setFreeeAccountName(line.getFreeeAccountName());
        v.setAmount(line.getAmount());
        v.setSummary(line.getSummary());
        return v;
    }

    private void applyReason(JournalLineView view, GlFreeeDiffReason reason) {
        if (reason == null) {
            return;
        }
        view.setReasonCode(reason.getReasonCode());
        view.setMemo(reason.getMemo());
        view.setReasonEffective(reason.getDiffFingerprint().equals(journalDiffFingerprint(view)));
    }

    private static int countUnexplained(List<JournalLineView> lines) {
        int count = 0;
        for (JournalLineView line : lines) {
            if (!line.isReasonEffective()) {
                count++;
            }
        }
        return count;
    }

    private static String journalKey(LocalDate date, String side, Long accountId, BigDecimal amount) {
        return date + "|" + side + "|" + accountId + "|" + nz(amount).stripTrailingZeros().toPlainString();
    }

    private Map<Long, Amounts> localAmounts(String tenantId, Long entityId, YearMonth month,
                                            Map<Long, GlAccount> accounts) {
        List<Map<String, Object>> agg = bookMapper.aggregateTrialBalance(
                tenantId, entityId, month.atDay(1), month.atEndOfMonth(), true);
        Map<Long, Amounts> result = new HashMap<>();
        if (agg == null) {
            return result;
        }
        for (Map<String, Object> row : agg) {
            Long accountId = asLong(col(row, "accountId"));
            GlAccount account = accounts.get(accountId);
            if (account == null) {
                continue;
            }
            BigDecimal priorDebit = asBd(col(row, "priorDebit"));
            BigDecimal priorCredit = asBd(col(row, "priorCredit"));
            BigDecimal periodDebit = asBd(col(row, "periodDebit"));
            BigDecimal periodCredit = asBd(col(row, "periodCredit"));
            boolean debitNormal = "DEBIT".equals(account.getNormalBalance());
            BigDecimal opening = debitNormal
                    ? priorDebit.subtract(priorCredit) : priorCredit.subtract(priorDebit);
            BigDecimal closing = debitNormal
                    ? opening.add(periodDebit).subtract(periodCredit)
                    : opening.add(periodCredit).subtract(periodDebit);
            result.put(accountId, amounts(opening, periodDebit, periodCredit, closing));
        }
        return result;
    }

    /** 控除科目か（区分の通常側と正常残高側が逆。例: 資産区分で貸方が正常残高の減価償却累計額）。 */
    private static boolean isContraAccount(GlAccount account) {
        if (account == null || account.getCategory() == null || account.getNormalBalance() == null) {
            return false;
        }
        String categoryNormalSide = switch (account.getCategory()) {
            case "ASSET", "EXPENSE" -> "DEBIT";
            case "LIABILITY", "EQUITY", "REVENUE" -> "CREDIT";
            default -> null;
        };
        return categoryNormalSide != null && !categoryNormalSide.equals(account.getNormalBalance());
    }

    private GlFreeeAccountMapping resolveMapping(Map<Long, GlFreeeAccountMapping> byItemId,
                                                 Map<String, List<GlFreeeAccountMapping>> byName,
                                                 Long itemId, String name) {
        if (itemId != null && byItemId.containsKey(itemId)) {
            return byItemId.get(itemId);
        }
        List<GlFreeeAccountMapping> named = byName.getOrDefault(name, List.of()).stream()
                .filter(m -> itemId == null || m.getFreeeAccountItemId() == null
                        || itemId.equals(m.getFreeeAccountItemId()))
                .toList();
        // 同名の対応が複数あるときは勝手に選ばず未対応として止める
        return named.size() == 1 ? named.get(0) : null;
    }

    private Map<Long, GlAccount> accountsById(String tenantId, Long entityId) {
        Map<Long, GlAccount> result = new LinkedHashMap<>();
        for (GlAccount account : accountMapper.selectList(new LambdaQueryWrapper<GlAccount>()
                .eq(GlAccount::getTenantId, tenantId)
                .eq(GlAccount::getLegalEntityId, entityId))) {
            result.put(account.getId(), account);
        }
        return result;
    }

    private GlFreeeTrialSnapshot latestSnapshot(String tenantId, Long entityId, YearMonth month) {
        return snapshotMapper.selectOne(new LambdaQueryWrapper<GlFreeeTrialSnapshot>()
                .eq(GlFreeeTrialSnapshot::getTenantId, tenantId)
                .eq(GlFreeeTrialSnapshot::getLegalEntityId, entityId)
                .eq(GlFreeeTrialSnapshot::getTargetMonth, month.toString())
                .orderByDesc(GlFreeeTrialSnapshot::getFetchedAt)
                .orderByDesc(GlFreeeTrialSnapshot::getId)
                .last("LIMIT 1"));
    }

    private GlFreeeComparison ensureComparisonRecord(String tenantId, Long entityId, YearMonth month) {
        GlFreeeComparison record = comparisonMapper.selectOne(new LambdaQueryWrapper<GlFreeeComparison>()
                .eq(GlFreeeComparison::getTenantId, tenantId)
                .eq(GlFreeeComparison::getLegalEntityId, entityId)
                .eq(GlFreeeComparison::getTargetMonth, month.toString()));
        if (record != null) {
            return record;
        }
        GlFreeeComparison created = new GlFreeeComparison();
        created.setTenantId(tenantId);
        created.setLegalEntityId(entityId);
        created.setTargetMonth(month.toString());
        created.setStatus("IN_PROGRESS");
        created.setCreatedAt(LocalDateTime.now(clock));
        created.setUpdatedAt(created.getCreatedAt());
        created.setVersion(0);
        insertOrConflict(() -> comparisonMapper.insert(created));
        return created;
    }

    /**
     * 月の比較の記録を作るか lock し、同じ月の取込を 1 本ずつにする（#1903）。
     * 取込は追記で、控えに一意キーが無いため、同時の取込は後の方を 409 で断る。取込が終わった後の取り直しは、今までどおりできる。
     */
    private void lockMonthForImport(String tenantId, Long entityId, YearMonth month) {
        GlFreeeComparison record = ensureComparisonRecord(tenantId, entityId, month);
        try {
            comparisonMapper.lockForImport(record.getId());
        } catch (org.springframework.dao.PessimisticLockingFailureException ex) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
    }

    private static boolean sameReason(GlFreeeDiffReason saved, String reasonCode, String memo) {
        return Objects.equals(saved.getReasonCode(), trimOrNull(reasonCode))
                && Objects.equals(trimOrNull(saved.getMemo()), trimOrNull(memo));
    }

    /** 同時の初回保存で一意キーに当たった方は、500 ではなく「読み直してください」にする（GL-R18）。 */
    private static void insertOrConflict(java.util.function.IntSupplier insert) {
        try {
            insert.getAsInt();
        } catch (org.springframework.dao.DuplicateKeyException ex) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
    }

    /** 版が合わず 0 件になった保存を成功にしない（GL-R17）。 */
    private static void requireOneRow(int updated) {
        if (updated != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
    }

    private Map<String, GlFreeeDiffReason> reasonsByTarget(String tenantId, Long entityId, YearMonth month) {
        Map<String, GlFreeeDiffReason> result = new HashMap<>();
        for (GlFreeeDiffReason reason : reasonMapper.selectList(new LambdaQueryWrapper<GlFreeeDiffReason>()
                .eq(GlFreeeDiffReason::getTenantId, tenantId)
                .eq(GlFreeeDiffReason::getLegalEntityId, entityId)
                .eq(GlFreeeDiffReason::getTargetMonth, month.toString()))) {
            result.put(reason.getTargetType() + ":" + reason.getTargetKey(), reason);
        }
        return result;
    }

    // ------------------------------------------------------------ 指紋

    /** 比較全体の指紋。一致記録後に数値（自社・freee・対応なし・片方のみ仕訳）が変われば合わなくなる。 */
    static String fingerprint(ComparisonView view) {
        StringBuilder sb = new StringBuilder();
        sb.append(view.getTargetMonth()).append('|').append(view.getUpToDate())
                .append('|').append(view.isBothTypesImported()).append('\n');
        for (ComparisonRow row : view.getRows()) {
            // 自社・freee とも4数字が0の科目は入れない（科目を足しただけで一致が戻らない）
            if (isZero(row.getLocal()) && isZero(row.getFreee())) {
                continue;
            }
            sb.append("A|").append(row.getGlAccountId())
                    .append('|').append(amountsText(row.getLocal()))
                    .append('|').append(amountsText(row.getFreee()))
                    .append('|').append(String.join(",", row.getFreeeAccountNames()))
                    .append('\n');
        }
        for (UnmappedAccount u : view.getUnmappedAccounts()) {
            sb.append("U|").append(u.getFreeeAccountItemId()).append('|').append(u.getFreeeAccountName())
                    .append('|').append(amountsText(u.getFreee())).append('\n');
        }
        if (view.getJournal() != null && view.getJournal().isImported()) {
            for (JournalLineView line : view.getJournal().getFreeeOnly()) {
                sb.append("JF|").append(journalLineText(line)).append('\n');
            }
            for (JournalLineView line : view.getJournal().getLocalOnly()) {
                sb.append("JL|").append(journalLineText(line)).append('\n');
            }
            sb.append("JM|").append(view.getJournal().getMatchedCount()).append('\n');
        }
        return sha256(sb.toString());
    }

    private String diffFingerprintOf(ComparisonView view, String targetType, String targetKey) {
        switch (targetType) {
            case "ACCOUNT" -> {
                for (ComparisonRow row : view.getRows()) {
                    if (row.isHasDiff() && targetKey.equals(String.valueOf(row.getGlAccountId()))) {
                        return accountDiffFingerprint(row);
                    }
                }
            }
            case "JOURNAL_FREEE" -> {
                for (JournalLineView line : view.getJournal().getFreeeOnly()) {
                    if (targetKey.equals(line.getTargetKey())) {
                        return journalDiffFingerprint(line);
                    }
                }
            }
            case "JOURNAL_LOCAL" -> {
                for (JournalLineView line : view.getJournal().getLocalOnly()) {
                    if (targetKey.equals(line.getTargetKey())) {
                        return journalDiffFingerprint(line);
                    }
                }
            }
            default -> {
                return null;
            }
        }
        return null;
    }

    private static String accountDiffFingerprint(ComparisonRow row) {
        return sha256("ACCOUNT|" + row.getGlAccountId()
                + "|" + amountsText(row.getLocal()) + "|" + amountsText(row.getFreee()));
    }

    private static String journalDiffFingerprint(JournalLineView line) {
        return sha256("JOURNAL|" + journalLineText(line));
    }

    private static String journalLineText(JournalLineView line) {
        // 行IDは使わない（取込のたびに変わるため）。targetKey が内容＋連番の安定キー。
        return line.getTargetKey() + "|" + line.getTransactionDate() + "|" + line.getSide()
                + "|" + line.getGlAccountId() + "|" + nz(line.getAmount()).stripTrailingZeros().toPlainString()
                + "|" + Objects.toString(line.getFreeeAccountName(), "")
                + "|" + Objects.toString(line.getSummary(), "");
    }

    private static String amountsText(Amounts a) {
        return nz(a.getOpening()).stripTrailingZeros().toPlainString() + ","
                + nz(a.getDebit()).stripTrailingZeros().toPlainString() + ","
                + nz(a.getCredit()).stripTrailingZeros().toPlainString() + ","
                + nz(a.getClosing()).stripTrailingZeros().toPlainString();
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------ CSV・小物

    private List<List<String>> parseCsv(InputStream csv) {
        byte[] bytes;
        try {
            bytes = csv.readAllBytes();
        } catch (IOException e) {
            throw BusinessException.of("error.gl.comparison.csvUnreadable");
        }
        String text = decodeCsv(bytes);
        try {
            List<List<String>> rows = CsvUtils.parse(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
            if (rows.size() > MAX_CSV_ROWS) {
                throw BusinessException.of("error.gl.comparison.csvTooLarge");
            }
            return rows;
        } catch (IOException e) {
            throw BusinessException.of("error.gl.comparison.csvUnreadable");
        }
    }

    /** UTF-8（BOM可）を優先し、読めなければ Shift-JIS（MS932）として読む。 */
    private static String decodeCsv(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            return new String(bytes, MS932);
        }
    }

    private static Map<String, Integer> headerIndex(List<String> headerRow) {
        Map<String, Integer> index = new HashMap<>();
        for (int i = 0; i < headerRow.size(); i++) {
            String name = headerRow.get(i) == null ? "" : headerRow.get(i).trim();
            if (!name.isEmpty()) {
                index.putIfAbsent(name, i);
            }
        }
        return index;
    }

    private static int column(Map<String, Integer> header, String... names) {
        for (String name : names) {
            Integer idx = header.get(name);
            if (idx != null) {
                return idx;
            }
        }
        return -1;
    }

    private static int requireColumn(Map<String, Integer> header, String... names) {
        int idx = column(header, names);
        if (idx < 0) {
            throw BusinessException.of("error.gl.comparison.csvHeaderMissing");
        }
        return idx;
    }

    private static String cell(List<String> row, int col) {
        if (col < 0 || col >= row.size()) {
            return null;
        }
        return row.get(col);
    }

    /** 合計・小計・利益の行（科目ではない）。取り込むと対応なし科目や二重計上になるため除外する。 */
    private static boolean isTotalRow(String name) {
        String n = name.trim();
        if (n.equals("合計") || n.endsWith("合計") || n.endsWith("小計")) {
            return true;
        }
        // PLの利益・損失の行（freeeの実際の行名は実データで未確認のため、一般的な名称を並べる）
        return switch (n) {
            case "売上総利益", "売上総損失", "営業利益", "営業損失",
                 "経常利益", "経常損失", "税引前当期純利益", "税引前当期純損失",
                 "当期純利益", "当期純損失" -> true;
            default -> false;
        };
    }

    /** 区分は BS / PL と判別できる値だけを受ける。判別できない値は黙ってBSにせず拒否する。 */
    private static String parseReportType(String text, int lineNo) {
        String t = text == null ? "" : text.trim().toUpperCase();
        if (t.equals("BS") || t.contains("貸借")) {
            return "BS";
        }
        if (t.equals("PL") || t.contains("損益")) {
            return "PL";
        }
        throw BusinessException.of("error.gl.comparison.csvRowInvalid", lineNo);
    }

    private static BigDecimal parseAmount(String text, int lineNo) {
        if (text == null || text.isBlank() || text.trim().equals("-")) {
            return BigDecimal.ZERO;
        }
        String cleaned = text.trim().replace(",", "").replace("，", "").replace("¥", "").replace("円", "");
        boolean negative = false;
        if (cleaned.startsWith("(") && cleaned.endsWith(")")) {
            negative = true;
            cleaned = cleaned.substring(1, cleaned.length() - 1);
        }
        if (cleaned.startsWith("△") || cleaned.startsWith("▲")) {
            negative = true;
            cleaned = cleaned.substring(1);
        }
        try {
            BigDecimal value = new BigDecimal(cleaned);
            // 金額列は DECIMAL(18,0)。19桁以上はDB例外(500)にせず行エラーにする（#1677）
            if (value.abs().compareTo(new BigDecimal("999999999999999999")) > 0) {
                throw BusinessException.of("error.gl.comparison.csvRowInvalid", lineNo);
            }
            if (value.stripTrailingZeros().scale() > 0) {
                throw BusinessException.of("error.gl.comparison.csvRowInvalid", lineNo);
            }
            return negative ? value.negate() : value;
        } catch (NumberFormatException e) {
            throw BusinessException.of("error.gl.comparison.csvRowInvalid", lineNo);
        }
    }

    private static LocalDate parseDate(String text, int lineNo) {
        // Excelで開いて保存し直すと月日が1桁（2026/8/1）になるため、1桁も読める形式にする。
        // STRICT で 2026/2/30 のような無い日付は繰り上げずに拒否する。
        for (String pattern : List.of("uuuu-M-d", "uuuu/M/d", "uuuuMMdd")) {
            try {
                return LocalDate.parse(text, DateTimeFormatter.ofPattern(pattern)
                        .withResolverStyle(java.time.format.ResolverStyle.STRICT));
            } catch (DateTimeParseException ignored) {
                // 次の形式を試す
            }
        }
        throw BusinessException.of("error.gl.comparison.csvRowInvalid", lineNo);
    }

    private static Long parseLongOrNull(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(text.trim().replace(",", ""));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static YearMonth parseMonth(String targetMonth) {
        if (targetMonth == null || targetMonth.isBlank()) {
            throw BusinessException.of("error.gl.validation.targetMonthRequired");
        }
        try {
            return YearMonth.parse(targetMonth.trim());
        } catch (DateTimeParseException e) {
            throw BusinessException.of("error.gl.validation.targetMonthInvalid");
        }
    }

    private static Amounts amounts(BigDecimal opening, BigDecimal debit, BigDecimal credit, BigDecimal closing) {
        Amounts a = new Amounts();
        a.setOpening(nz(opening));
        a.setDebit(nz(debit));
        a.setCredit(nz(credit));
        a.setClosing(nz(closing));
        return a;
    }

    private static void addInto(Amounts target, Amounts add) {
        target.setOpening(target.getOpening().add(add.getOpening()));
        target.setDebit(target.getDebit().add(add.getDebit()));
        target.setCredit(target.getCredit().add(add.getCredit()));
        target.setClosing(target.getClosing().add(add.getClosing()));
    }

    private static Amounts subtract(Amounts local, Amounts freee) {
        return amounts(local.getOpening().subtract(freee.getOpening()),
                local.getDebit().subtract(freee.getDebit()),
                local.getCredit().subtract(freee.getCredit()),
                local.getClosing().subtract(freee.getClosing()));
    }

    private static boolean isZero(Amounts a) {
        return a.getOpening().signum() == 0 && a.getDebit().signum() == 0
                && a.getCredit().signum() == 0 && a.getClosing().signum() == 0;
    }

    private static BigDecimal nz(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private static String trimOrNull(String text) {
        return text == null || text.isBlank() ? null : text.trim();
    }

    private static String truncate(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max);
    }

    private static Object col(Map<String, Object> row, String key) {
        if (row.containsKey(key)) {
            return row.get(key);
        }
        for (Map.Entry<String, Object> e : row.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(key)) {
                return e.getValue();
            }
        }
        return null;
    }

    private static Long asLong(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        try {
            return Long.parseLong(value.toString());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static BigDecimal asBd(Object value) {
        if (value == null) {
            return BigDecimal.ZERO;
        }
        if (value instanceof BigDecimal bd) {
            return bd;
        }
        if (value instanceof Number number) {
            return new BigDecimal(number.toString());
        }
        try {
            return new BigDecimal(value.toString());
        } catch (NumberFormatException e) {
            return BigDecimal.ZERO;
        }
    }
}
