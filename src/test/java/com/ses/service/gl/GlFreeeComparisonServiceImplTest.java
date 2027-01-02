package com.ses.service.gl;

import com.ses.dto.accounting.canonical.CanonicalTrialBalance;
import com.ses.dto.gl.GlComparisonDtos.ComparisonView;
import com.ses.entity.IntegrationConnection;
import com.ses.entity.gl.GlAccount;
import com.ses.entity.gl.GlFreeeAccountMapping;
import com.ses.entity.gl.GlFreeeTrialRow;
import com.ses.entity.gl.GlFreeeTrialSnapshot;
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
import com.ses.service.gl.impl.GlFreeeComparisonServiceImpl;
import com.ses.service.integration.IntegrationConnectionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link GlFreeeComparisonServiceImpl} の単体テスト（PR #1586 再レビュー指摘2件の再現・回帰）。
 * マッパーと provider をモック化し、API 空区分と BS/PL 片方のみ取込の判定を直接検証する。
 */
class GlFreeeComparisonServiceImplTest {

    private static final String TENANT = "default";
    private static final Long ENTITY = 10L;
    private static final String MONTH = "2026-08";

    private GlScopeService scopeService;
    private GlAccountMapper accountMapper;
    private GlBookMapper bookMapper;
    private GlEntryMapper entryMapper;
    private GlLineMapper lineMapper;
    private GlFreeeAccountMappingMapper mappingMapper;
    private GlFreeeTrialSnapshotMapper snapshotMapper;
    private GlFreeeTrialRowMapper trialRowMapper;
    private GlFreeeJournalImportMapper journalImportMapper;
    private GlFreeeJournalLineMapper journalLineMapper;
    private GlFreeeComparisonMapper comparisonMapper;
    private GlFreeeDiffReasonMapper reasonMapper;
    private IntegrationConnectionService connectionService;
    private FreeeAccountingProvider freeeProvider;
    private PlatformTransactionManager transactionManager;
    private GlFreeeComparisonServiceImpl service;

    private final List<GlFreeeTrialSnapshot> snapshots = new ArrayList<>();
    private final Map<Long, List<GlFreeeTrialRow>> rowsBySnapshot = new HashMap<>();
    private final AtomicLong snapshotSeq = new AtomicLong(1);
    private final AtomicLong rowSeq = new AtomicLong(1);
    private GlFreeeTrialSnapshot latestInsertedSnapshot;

    @BeforeEach
    void setUp() {
        scopeService = mock(GlScopeService.class);
        accountMapper = mock(GlAccountMapper.class);
        bookMapper = mock(GlBookMapper.class);
        entryMapper = mock(GlEntryMapper.class);
        lineMapper = mock(GlLineMapper.class);
        mappingMapper = mock(GlFreeeAccountMappingMapper.class);
        snapshotMapper = mock(GlFreeeTrialSnapshotMapper.class);
        trialRowMapper = mock(GlFreeeTrialRowMapper.class);
        journalImportMapper = mock(GlFreeeJournalImportMapper.class);
        journalLineMapper = mock(GlFreeeJournalLineMapper.class);
        comparisonMapper = mock(GlFreeeComparisonMapper.class);
        reasonMapper = mock(GlFreeeDiffReasonMapper.class);
        connectionService = mock(IntegrationConnectionService.class);
        freeeProvider = mock(FreeeAccountingProvider.class);
        transactionManager = mock(PlatformTransactionManager.class);

        Clock clock = Clock.fixed(Instant.parse("2026-09-02T01:00:00Z"), ZoneId.of("Asia/Tokyo"));
        service = new GlFreeeComparisonServiceImpl(
                scopeService, accountMapper, bookMapper, entryMapper, lineMapper,
                mappingMapper, snapshotMapper, trialRowMapper, journalImportMapper,
                journalLineMapper, comparisonMapper, reasonMapper, connectionService,
                freeeProvider, transactionManager, clock);

        when(scopeService.requireTenantId()).thenReturn(TENANT);
        when(scopeService.requireLegalEntityAccess(ENTITY)).thenReturn(ENTITY);
        when(scopeService.currentUserId()).thenReturn(99L);
        when(transactionManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));

        when(accountMapper.selectList(any())).thenReturn(List.of(
                account(1L, "1120", "普通預金", "ASSET", "DEBIT", 10),
                account(2L, "4110", "売上高", "REVENUE", "CREDIT", 20)));
        when(mappingMapper.selectList(any())).thenReturn(List.of(
                mapping(1L, 101L, "普通預金", 1L),
                mapping(2L, 301L, "売上高", 2L)));
        when(reasonMapper.selectList(any())).thenReturn(List.of());
        when(journalImportMapper.selectOne(any())).thenReturn(null);
        when(comparisonMapper.selectOne(any())).thenReturn(null);

        IntegrationConnection conn = new IntegrationConnection();
        conn.setTenantId(TENANT);
        conn.setLegalEntityId(ENTITY);
        conn.setExternalCompanyId(777L);
        when(connectionService.getConnection(TENANT, ENTITY, "freee", "accounting")).thenReturn(conn);

        when(snapshotMapper.insert(any(GlFreeeTrialSnapshot.class))).thenAnswer(inv -> {
            GlFreeeTrialSnapshot s = inv.getArgument(0);
            if (s.getId() == null) {
                s.setId(snapshotSeq.getAndIncrement());
            }
            snapshots.add(s);
            latestInsertedSnapshot = s;
            rowsBySnapshot.computeIfAbsent(s.getId(), k -> new ArrayList<>());
            return 1;
        });
        when(trialRowMapper.insert(any(GlFreeeTrialRow.class))).thenAnswer(inv -> {
            GlFreeeTrialRow r = inv.getArgument(0);
            if (r.getId() == null) {
                r.setId(rowSeq.getAndIncrement());
            }
            rowsBySnapshot.computeIfAbsent(r.getSnapshotId(), k -> new ArrayList<>()).add(r);
            return 1;
        });
        when(snapshotMapper.selectList(any())).thenAnswer(inv -> snapshots.stream()
                .sorted(Comparator.comparing(GlFreeeTrialSnapshot::getFetchedAt, Comparator.reverseOrder())
                        .thenComparing(GlFreeeTrialSnapshot::getId, Comparator.reverseOrder()))
                .toList());
        when(trialRowMapper.selectList(any())).thenAnswer(inv -> {
            // 直近の候補を順に引き当てるための補助: selectList に渡される wrapper のパラメータから snapshotId を特定する
            var wrapper = inv.getArgument(0);
            if (wrapper instanceof com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<?> lw) {
                Object id = lw.getParamNameValuePairs().values().stream()
                        .filter(Long.class::isInstance)
                        .findFirst().orElse(null);
                if (id instanceof Long snapshotId) {
                    return rowsBySnapshot.getOrDefault(snapshotId, List.of());
                }
            }
            return List.of();
        });
    }

    /** #1903: freee から取っている間にほかの人が取り込んだら、後の方は控えを増やさず知らせる。 */
    @Test
    void importTrialFromApiは取得中にほかの取込が終わっていたら409で控えを増やさない() {
        GlFreeeTrialSnapshot other = new GlFreeeTrialSnapshot();
        other.setId(77L);
        when(snapshotMapper.selectOne(any())).thenReturn(null, other);
        when(freeeProvider.fetchTrialBalance(any(), any(LocalDate.class), any(LocalDate.class)))
                .thenReturn(CanonicalTrialBalance.builder().upToDate(true).rows(List.of()).build());

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.importTrialFromApi(ENTITY, MONTH))
                .isInstanceOf(com.ses.common.exception.BusinessException.class)
                .hasMessageContaining("optimisticLock");
        verify(snapshotMapper, never()).insert(any(GlFreeeTrialSnapshot.class));
    }

    @Test
    void importTrialFromApiがup_to_date0かつ0行のとき前の取込で差なしにしない() {
        stubLocalAmounts(bd("100000"), bd("100000"));
        addFullSnapshot(1L, "API", 1, "BS,PL", LocalDateTime.of(2026, 9, 1, 10, 0),
                trialRow(1L, "BS", 101L, "普通預金", "0", "100000", "0", "100000"),
                trialRow(1L, "PL", 301L, "売上高", "0", "0", "100000", "100000"));

        when(freeeProvider.fetchTrialBalance(any(), any(LocalDate.class), any(LocalDate.class)))
                .thenReturn(CanonicalTrialBalance.builder()
                        .upToDate(false)
                        .upToDateReasons("depreciation_creating: 償却仕訳作成中")
                        .rows(List.of())
                        .build());

        ComparisonView view = service.importTrialFromApi(ENTITY, MONTH);
        assertThat(latestInsertedSnapshot.getIncludedReportTypes()).isEqualTo("BS,PL");
        assertThat(view.getStatus()).isEqualTo("INCOMPLETE");
        assertThat(view.getUpToDate()).isFalse();
        assertThat(view.isCanAgree()).isFalse();
        assertThat(view.getUpToDateReasons()).contains("depreciation_creating");
    }

    @Test
    void importTrialFromApiがBS行のみでPL0行のとき前のPL行を引き継がない() {
        stubLocalAmounts(bd("100000"), bd("100000"));
        addFullSnapshot(1L, "API", 1, "BS,PL", LocalDateTime.of(2026, 9, 1, 10, 0),
                trialRow(1L, "BS", 101L, "普通預金", "0", "100000", "0", "100000"),
                trialRow(1L, "PL", 301L, "売上高", "0", "0", "100000", "100000"));

        when(freeeProvider.fetchTrialBalance(any(), any(LocalDate.class), any(LocalDate.class)))
                .thenReturn(CanonicalTrialBalance.builder()
                        .upToDate(true)
                        .rows(List.of(CanonicalTrialBalance.Row.builder()
                                .reportType("BS")
                                .accountItemId(101L)
                                .accountItemName("普通預金")
                                .openingBalance(BigDecimal.ZERO)
                                .debitAmount(bd("100000"))
                                .creditAmount(BigDecimal.ZERO)
                                .closingBalance(bd("100000"))
                                .build()))
                        .build());

        ComparisonView view = service.importTrialFromApi(ENTITY, MONTH);
        assertThat(view.getStatus()).isEqualTo("DIFF");
        assertThat(view.isCanAgree()).isFalse();
        assertThat(view.isBothTypesImported()).isTrue();
        var sales = view.getRows().stream()
                .filter(r -> "4110".equals(r.getGlAccountCode())).findFirst().orElseThrow();
        assertThat(sales.getFreee().getClosing()).isEqualByComparingTo("0");
        assertThat(sales.isHasDiff()).isTrue();
        var pl = view.getSnapshotTypes().stream()
                .filter(t -> "PL".equals(t.getReportType())).findFirst().orElseThrow();
        assertThat(pl.isCarried()).isFalse();
        assertThat(pl.getRowCount()).isZero();
    }

    @Test
    void API取込のincludedReportTypesがNULLでも0行かつup_to_date0なら最新扱いしない() {
        stubLocalAmounts(bd("100000"), bd("100000"));
        addFullSnapshot(1L, "API", 1, null, LocalDateTime.of(2026, 9, 1, 10, 0),
                trialRow(1L, "BS", 101L, "普通預金", "0", "100000", "0", "100000"),
                trialRow(1L, "PL", 301L, "売上高", "0", "0", "100000", "100000"));
        addFullSnapshot(2L, "API", 0, null, LocalDateTime.of(2026, 9, 2, 10, 0));

        ComparisonView view = service.getComparison(ENTITY, MONTH);
        assertThat(view.getStatus()).isEqualTo("INCOMPLETE");
        assertThat(view.getUpToDate()).isFalse();
        assertThat(view.isCanAgree()).isFalse();
    }

    @Test
    void CSVのincludedReportTypesがNULLでBSのみかつ損益0円の月は未完了となる() {
        stubLocalAmounts(bd("100000"), BigDecimal.ZERO);
        addFullSnapshot(1L, "CSV", 1, null, LocalDateTime.of(2026, 9, 1, 10, 0),
                trialRow(1L, "BS", 101L, "普通預金", "0", "100000", "0", "100000"));

        ComparisonView view = service.getComparison(ENTITY, MONTH);
        assertThat(view.getStatus()).isEqualTo("INCOMPLETE");
        assertThat(view.isBothTypesImported()).isFalse();
        assertThat(view.isCanAgree()).isFalse();
    }

    @Test
    void 集計途中のAPI取込がある区分ではrecordEmptyTrialが拒否される() {
        addFullSnapshot(1L, "API", 0, null, LocalDateTime.of(2026, 9, 2, 10, 0));

        assertThatThrownBy(() -> service.recordEmptyTrial(ENTITY, MONTH, "PL"))
                .isInstanceOf(com.ses.common.exception.BusinessException.class)
                .hasMessageContaining("cannotRecordEmptyNotUpToDate");
        assertThatThrownBy(() -> service.recordEmptyTrial(ENTITY, MONTH, "BS"))
                .isInstanceOf(com.ses.common.exception.BusinessException.class)
                .hasMessageContaining("cannotRecordEmptyNotUpToDate");
        verify(snapshotMapper, never()).insert(any(GlFreeeTrialSnapshot.class));
    }

    private void stubLocalAmounts(BigDecimal bankDebit, BigDecimal salesCredit) {
        List<Map<String, Object>> agg = new ArrayList<>();
        agg.add(Map.of(
                "accountId", 1L,
                "priorDebit", BigDecimal.ZERO,
                "priorCredit", BigDecimal.ZERO,
                "periodDebit", bankDebit,
                "periodCredit", BigDecimal.ZERO));
        if (salesCredit.signum() != 0) {
            agg.add(Map.of(
                    "accountId", 2L,
                    "priorDebit", BigDecimal.ZERO,
                    "priorCredit", BigDecimal.ZERO,
                    "periodDebit", BigDecimal.ZERO,
                    "periodCredit", salesCredit));
        }
        when(bookMapper.aggregateTrialBalance(eq(TENANT), eq(ENTITY), any(), any(), anyBoolean()))
                .thenReturn(agg);
    }

    private void addFullSnapshot(Long id, String source, int upToDate, String includedTypes,
                                 LocalDateTime fetchedAt, GlFreeeTrialRow... rows) {
        GlFreeeTrialSnapshot s = new GlFreeeTrialSnapshot();
        s.setId(id);
        s.setTenantId(TENANT);
        s.setLegalEntityId(ENTITY);
        s.setTargetMonth(MONTH);
        s.setSource(source);
        s.setUpToDate(upToDate);
        s.setIncludedReportTypes(includedTypes);
        s.setFetchedAt(fetchedAt);
        snapshots.add(s);
        rowsBySnapshot.put(id, new ArrayList<>(List.of(rows)));
        if (snapshotSeq.get() <= id) {
            snapshotSeq.set(id + 1);
        }
    }

    private static GlAccount account(Long id, String code, String name, String category,
                                     String normalBalance, int sortOrder) {
        GlAccount a = new GlAccount();
        a.setId(id);
        a.setTenantId(TENANT);
        a.setLegalEntityId(ENTITY);
        a.setCode(code);
        a.setName(name);
        a.setCategory(category);
        a.setNormalBalance(normalBalance);
        a.setSortOrder(sortOrder);
        return a;
    }

    private static GlFreeeAccountMapping mapping(Long id, Long freeeItemId, String freeeName, Long glAccountId) {
        GlFreeeAccountMapping m = new GlFreeeAccountMapping();
        m.setId(id);
        m.setTenantId(TENANT);
        m.setLegalEntityId(ENTITY);
        m.setFreeeAccountItemId(freeeItemId);
        m.setFreeeAccountName(freeeName);
        m.setGlAccountId(glAccountId);
        return m;
    }

    private static GlFreeeTrialRow trialRow(Long snapshotId, String reportType, Long itemId, String name,
                                            String opening, String debit, String credit, String closing) {
        GlFreeeTrialRow r = new GlFreeeTrialRow();
        r.setTenantId(TENANT);
        r.setSnapshotId(snapshotId);
        r.setReportType(reportType);
        r.setFreeeAccountItemId(itemId);
        r.setFreeeAccountName(name);
        r.setOpeningBalance(bd(opening));
        r.setDebitAmount(bd(debit));
        r.setCreditAmount(bd(credit));
        r.setClosingBalance(bd(closing));
        return r;
    }

    private static BigDecimal bd(String value) {
        return new BigDecimal(value);
    }
}
