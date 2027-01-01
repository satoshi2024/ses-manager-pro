package com.ses.service.gl;

import com.ses.common.exception.BusinessException;
import com.ses.common.util.CsvUtils;
import com.ses.config.gl.GeneralLedgerProperties;
import com.ses.dto.gl.GlBookDtos.TrialBalanceResponse;
import com.ses.dto.gl.GlBookDtos.TrialBalanceRow;
import com.ses.dto.gl.GlFixedAssetDtos.FixedAssetSaveRequest;
import com.ses.dto.gl.GlFixedAssetDtos.FixedAssetView;
import com.ses.dto.gl.GlFoundationDtos.AccountView;
import com.ses.dto.gl.GlFoundationDtos.PeriodSaveRequest;
import com.ses.dto.gl.GlFoundationDtos.SettingSaveRequest;
import com.ses.dto.gl.GlJournalDtos.DraftSaveRequest;
import com.ses.dto.gl.GlJournalDtos.EntryView;
import com.ses.dto.gl.GlJournalDtos.LineRequest;
import com.ses.dto.gl.GlJournalDtos.CorrectRequest;
import com.ses.dto.gl.GlJournalDtos.ReverseRequest;
import com.ses.entity.BpCompany;
import com.ses.entity.Customer;
import com.ses.entity.IssuerProfile;
import com.ses.entity.gl.GlAuditExport;
import com.ses.entity.gl.GlMasterHistory;
import com.ses.mapper.gl.GlAuditExportDataset;
import com.ses.mapper.gl.GlAuditExportMapper;
import com.ses.mapper.gl.GlMasterHistoryMapper;
import com.ses.service.BpCompanyService;
import com.ses.service.CustomerService;
import com.ses.service.gl.audit.GlAccountingDocumentService;
import com.ses.service.gl.audit.GlAuditExportService;
import com.ses.test.TenantTestSecurity;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 電子帳簿保存（AC-15 #1579）: 調査用ZIP・マスタ履歴・削除の拒否・4つの書類のH2結合テスト。 */
@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "app.general-ledger.enabled=true")
@Sql(scripts = "/sql/permission-group-seed-h2.sql")
@Transactional
class GlElectronicBooksH2Test {

    private static final Long ENTITY = 9501L;
    private static final LocalDate FROM = LocalDate.of(2026, 4, 1);
    private static final LocalDate TO = LocalDate.of(2027, 3, 31);

    @Autowired private GlFoundationService foundationService;
    @Autowired private GlEntryService entryService;
    @Autowired private GlBookService bookService;
    @Autowired private GlFixedAssetService fixedAssetService;
    @Autowired private GlAuditExportService exportService;
    @Autowired private GlAccountingDocumentService documentService;
    @Autowired private GlSourceDeletionGuard deletionGuard;
    @Autowired private GlBusinessMasterHistoryRecorder historyRecorder;
    @Autowired private GeneralLedgerProperties properties;
    @Autowired private GlAuditExportMapper exportMapper;
    @Autowired private GlMasterHistoryMapper historyMapper;
    @Autowired private CustomerService customerService;
    @Autowired private BpCompanyService bpCompanyService;
    @Autowired private JdbcTemplate jdbcTemplate;

    private Map<String, AccountView> accounts;

    @BeforeEach
    void setUp() {
        TenantTestSecurity.bindAs(1L, "調査担当", "default", "管理者");
        // 管理者の法人は全組織から一意に決まる。他のtestが共有H2へ残した法人をこのtransaction内だけ隠す
        jdbcTemplate.update("UPDATE m_organization_unit SET deleted_flag = 1 WHERE legal_entity_id <> ?", ENTITY);
        jdbcTemplate.update("INSERT INTO m_organization_unit (legal_entity_id, code, name, type, valid_from, status, deleted_flag) "
                + "VALUES (?, 'GL-9501', '架空電帳法人', '法人', '2020-01-01', '有効', 0)", ENTITY);
        SettingSaveRequest setting = new SettingSaveRequest();
        setting.setLegalEntityId(ENTITY);
        setting.setEffectiveFrom(FROM);
        setting.setBookkeepingStartDate(FROM);
        setting.setTaxPayerType("TAXABLE");
        setting.setTaxAccountingMethod("EXCLUSIVE");
        setting.setTaxCalculationMethod("GENERAL");
        setting.setTaxRoundingMode("DOWN");
        setting.setNormalBusinessCycleMonths(2);
        foundationService.saveSetting(setting);
        foundationService.initializeDefaultAccounts(ENTITY);
        PeriodSaveRequest period = new PeriodSaveRequest();
        period.setLegalEntityId(ENTITY);
        period.setPeriodNumber(1);
        period.setName("第1期");
        period.setStartDate(FROM);
        period.setEndDate(TO);
        foundationService.createPeriod(period);
        accounts = foundationService.listAccounts(ENTITY, true).stream()
                .collect(Collectors.toMap(AccountView::getCode, a -> a));
    }

    @AfterEach
    void tearDown() {
        properties.setEnabled(true);
        com.ses.service.accounting.AccountingTenantContextHolder.clear();
        SecurityContextHolder.clearContext();
    }

    @Test
    void ZIPの仕訳帳の合計が試算表と一致しCSVだけで元帳の残高まで追える() throws IOException {
        post("OPENING", LocalDate.of(2026, 4, 1), "資本金", "1120", "3110", "1000000", null);
        // 区切り・引用符・改行・先頭の記号が入っても、数え間違えない
        post("NORMAL", LocalDate.of(2026, 5, 31), "売上, \"架空\"\n2行目", "1130", "4110", "500000", "架空顧客, 株式会社");
        EntryView wrong = post("NORMAL", LocalDate.of(2026, 6, 10), "=誤入力", "6150", "1120", "3000", null);
        ReverseRequest reverse = new ReverseRequest();
        reverse.setReason("金額誤り");
        entryService.reverseEntry(wrong.getId(), reverse);
        long entries = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_gl_entry WHERE legal_entity_id = ?", Long.class, ENTITY);
        assertThat(entries).isEqualTo(4);

        Map<String, byte[]> zip = export(FROM, TO);

        assertThat(zip.keySet()).contains("README.txt", "columns.csv", "journal/journal.csv", "books/general_ledger.csv",
                "books/trial_balance.csv", "books/fixed_assets.csv", "books/subledger_accounts_receivable.csv",
                "documents/system-overview.pdf", "documents/system-specification.pdf", "documents/operation-manual.pdf",
                "documents/office-procedure.pdf", "documents/requirement-matrix.pdf");
        for (GlAuditExportDataset dataset : GlAuditExportDataset.values()) {
            assertThat(csv(zip, dataset.fileName()).get(0)).as(dataset.fileName())
                    .containsExactlyElementsOf(dataset.columns().stream().map(GlAuditExportDataset.Column::header).toList());
        }

        List<Map<String, String>> journal = rows(zip, "journal/journal.csv");
        BigDecimal debit = sum(journal, "借方");
        BigDecimal credit = sum(journal, "貸方");
        assertThatThrownBy(() -> bookService.getTrialBalance(ENTITY, TO, FROM, true))
                .as("開始日が終了日より後の期間は結果を返さない（#1808）")
                .hasMessageContaining("error.gl.validation.dateOrder");
        TrialBalanceResponse screen = bookService.getTrialBalance(ENTITY, FROM, TO, true);
        assertThat(debit).isEqualByComparingTo("1506000").isEqualByComparingTo(screen.getSumPeriodDebit());
        assertThat(credit).isEqualByComparingTo(debit).isEqualByComparingTo(screen.getSumPeriodCredit());
        assertThat(journal.stream().map(r -> r.get("仕訳番号")).distinct().count()).isEqualTo(entries);
        assertThat(journal).hasSize(8);

        // 仕訳帳のCSVだけから科目ごとの残高を作り、元帳のCSVの最後の残高・画面の試算表と比べる
        Map<String, BigDecimal> fromJournal = new HashMap<>();
        for (Map<String, String> row : journal) {
            BigDecimal amount = new BigDecimal(row.get("金額"));
            fromJournal.merge(row.get("科目コード"), "借方".equals(row.get("借貸")) ? amount : amount.negate(), BigDecimal::add);
        }
        Map<String, BigDecimal> fromLedger = new LinkedHashMap<>();
        for (Map<String, String> row : rows(zip, "books/general_ledger.csv")) {
            BigDecimal balance = new BigDecimal(row.get("残高"));
            fromLedger.put(row.get("科目コード"), "借方".equals(row.get("残高の側")) ? balance : balance.negate());
        }
        assertThat(fromLedger.keySet()).containsExactlyInAnyOrderElementsOf(fromJournal.keySet());
        fromJournal.forEach((code, net) -> assertThat(fromLedger.get(code)).as(code).isEqualByComparingTo(net));
        for (TrialBalanceRow row : screen.getRows()) {
            BigDecimal net = row.getClosingDebit().subtract(row.getClosingCredit());
            assertThat(fromJournal.getOrDefault(row.getAccountCode(), BigDecimal.ZERO))
                    .as(row.getAccountCode()).isEqualByComparingTo(net);
        }

        // 全ての列に説明の行がある
        Set<String> described = new HashSet<>();
        rows(zip, "columns.csv").forEach(r -> described.add(r.get("ファイル") + "#" + r.get("列")));
        for (String name : zip.keySet()) {
            if (name.endsWith(".csv") && !name.equals("columns.csv") && !name.startsWith("statements/")
                    && !name.equals("books/fixed_assets.csv")) {
                csv(zip, name).get(0).forEach(h -> assertThat(described).contains(name + "#" + h));
            }
        }
        assertThat(new String(zip.get("README.txt"), StandardCharsets.UTF_8))
                .contains("法人: 架空電帳法人", "出力した人: 調査担当", "仕訳の件数: 4", "仕訳帳の借方合計: 1506000",
                        "決算書をまだ保存していない");

        // だれがいつ何を出したかが残る
        GlAuditExport log = exportMapper.selectList(new LambdaQueryWrapper<GlAuditExport>()
                .eq(GlAuditExport::getLegalEntityId, ENTITY)).get(0);
        assertThat(log.getExportedByName()).isEqualTo("調査担当");
        assertThat(log.getExportedAt()).isNotNull();
        assertThat(log.getEntryCount()).isEqualTo(4);
        assertThat(log.getLineCount()).isEqualTo(8);
        assertThat(log.getTotalDebit()).isEqualByComparingTo("1506000");
        assertThat(log.getManualVersion()).isEqualTo(GlAccountingDocumentService.BUNDLE_VERSION);
    }

    @Test
    void 出力対象のSQLは全てtest用のschemaで動く() {
        List<String> broken = new java.util.ArrayList<>();
        for (GlAuditExportDataset dataset : GlAuditExportDataset.values()) {
            try {
                exportMapper.selectDatasetPage(dataset, "default", ENTITY, FROM, TO, 0, 1);
            } catch (org.springframework.dao.DataAccessException e) {
                broken.add(dataset + ": " + e.getMostSpecificCause().getMessage().split(";")[0]);
            }
        }
        assertThat(broken).isEmpty();
    }

    @Test
    void 自動仕訳の規則と経費区分は全法人共通の初期値も出て他法人と他tenantは出ない() throws IOException {
        // #1665: 共通の初期値（legal_entity_id=0）だけで自動仕訳している法人でも 0 行にならない
        jdbcTemplate.update("INSERT INTO m_gl_posting_rule (tenant_id, legal_entity_id, rule_code, event_type, name,"
                + " debit_account_code, credit_account_code, date_basis, sort_order, enabled) VALUES"
                + " ('default', 0, 'AUDIT_COMMON_RULE', 'INVOICE_SENT', '共通の規則', '1130', '4110', 'TX_DATE', 900, 1),"
                + " ('default', ?, 'AUDIT_ENTITY_RULE', 'INVOICE_SENT', 'この法人の規則', '1130', '4110', 'TX_DATE', 901, 1),"
                + " ('default', 9999, 'AUDIT_OTHER_RULE', 'INVOICE_SENT', '他法人の規則', '1130', '4110', 'TX_DATE', 902, 1),"
                + " ('other-tenant', 0, 'AUDIT_TENANT_RULE', 'INVOICE_SENT', '他tenantの規則', '1130', '4110', 'TX_DATE', 903, 1)", ENTITY);
        jdbcTemplate.update("INSERT INTO m_gl_expense_category (tenant_id, legal_entity_id, category_code, name,"
                + " account_code, sort_order, enabled) VALUES"
                + " ('default', 0, 'AUDIT_COMMON_CAT', '共通の区分', '6150', 900, 1),"
                + " ('default', ?, 'AUDIT_ENTITY_CAT', 'この法人の区分', '6150', 901, 1),"
                + " ('default', 9999, 'AUDIT_OTHER_CAT', '他法人の区分', '6150', 902, 1),"
                + " ('other-tenant', 0, 'AUDIT_TENANT_CAT', '他tenantの区分', '6150', 903, 1)", ENTITY);

        Map<String, byte[]> zip = export(FROM, TO);

        List<Map<String, String>> rules = rows(zip, "masters/posting_rules.csv");
        assertThat(rules).filteredOn(r -> r.get("規則コード").startsWith("AUDIT_"))
                .extracting(r -> r.get("規則コード") + "@" + r.get("法人ID"))
                .containsExactlyInAnyOrder("AUDIT_COMMON_RULE@0", "AUDIT_ENTITY_RULE@" + ENTITY);
        List<Map<String, String>> categories = rows(zip, "masters/expense_categories.csv");
        assertThat(categories).filteredOn(r -> r.get("区分コード").startsWith("AUDIT_"))
                .extracting(r -> r.get("区分コード") + "@" + r.get("法人ID"))
                .containsExactlyInAnyOrder("AUDIT_COMMON_CAT@0", "AUDIT_ENTITY_CAT@" + ENTITY);
    }

    @Test
    void 関連仕訳1667は内部IDでなく仕訳番号と期番号で返る() {
        // #1667: 取消・訂正の詳細の「元仕訳 #n」等が内部IDにならないよう、番号を一緒に返す
        EntryView original = post("NORMAL", LocalDate.of(2026, 5, 31), "取消の元", "6150", "1120", "3000", null);
        ReverseRequest reverse = new ReverseRequest();
        reverse.setReason("金額誤り");
        EntryView reversal = entryService.reverseEntry(original.getId(), reverse);
        assertThat(reversal.getOriginalEntryId()).isEqualTo(original.getId());
        assertThat(reversal.getOriginalEntryNumber()).isEqualTo(original.getEntryNumber());
        assertThat(reversal.getOriginalPeriodNumber()).isEqualTo(1);
        assertThat(reversal.getPeriodNumber()).isEqualTo(1);
        EntryView originalAgain = entryService.getEntry(original.getId());
        assertThat(originalAgain.getLinkedReversalEntryNumber()).isEqualTo(reversal.getEntryNumber());
        assertThat(originalAgain.getLinkedReversalPeriodNumber()).isEqualTo(1);

        EntryView closing = post("CLOSING_ADJ", LocalDate.of(2027, 3, 31), "訂正の元", "6150", "1120", "4000", null);
        CorrectRequest correct = new CorrectRequest();
        correct.setReason("金額誤り");
        correct.setCorrectedDate(LocalDate.of(2027, 3, 31));
        correct.setCorrectedSummary("訂正後");
        correct.setCorrectedLines(lines("6150", "1120", "4500", null));
        EntryView corrected = entryService.correctEntry(closing.getId(), correct);
        // 決算整理の訂正は決算整理のまま（画面表示 #1670 の前提）
        assertThat(corrected.getEntryType()).isEqualTo("CLOSING_ADJ");
        assertThat(corrected.getOriginalEntryNumber()).isEqualTo(closing.getEntryNumber());
        assertThat(corrected.getReversalEntryNumber())
                .isEqualTo(entryService.getEntry(corrected.getReversalEntryId()).getEntryNumber());
        EntryView closingAgain = entryService.getEntry(closing.getId());
        assertThat(closingAgain.getLinkedCorrections()).hasSize(1);
        assertThat(closingAgain.getLinkedCorrections().get(0).getId()).isEqualTo(corrected.getId());
        assertThat(closingAgain.getLinkedCorrections().get(0).getEntryNumber())
                .isEqualTo(corrected.getEntryNumber());
        assertThat(closingAgain.getLinkedCorrections().get(0).getPeriodNumber()).isEqualTo(1);
    }

    @Test
    void 範囲が逆のときと仕訳の無い範囲() throws IOException {
        assertThatThrownBy(() -> exportService.export(ENTITY, TO, FROM))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getMessageKey()).isEqualTo("error.gl.audit.rangeInvalid"));
        assertThat(rows(export(FROM, FROM), "journal/journal.csv")).isEmpty();
    }

    @Test
    void 顧客とBP会社と自社と固定資産を変えると前の値と人と時刻が残り関係ない変更は残さない() {
        TenantTestSecurity.ensureLegalEntity(jdbcTemplate, ENTITY, 1L);
        Customer customer = new Customer();
        customer.setCompanyName("架空旧社名");
        customer.setAddress("架空県旧市1");
        customerService.save(customer);
        Customer renamed = customerService.getById(customer.getId());
        renamed.setCompanyName("架空新社名");
        customerService.updateById(renamed);
        Customer onlyRemarks = customerService.getById(customer.getId());
        onlyRemarks.setRemarks("帳簿に関係ない変更");
        customerService.updateById(onlyRemarks);
        List<GlMasterHistory> customerHistory = history("CUSTOMER", customer.getId());
        assertThat(customerHistory).extracting(GlMasterHistory::getOperation).containsExactly("CREATE", "UPDATE");
        GlMasterHistory change = customerHistory.get(1);
        assertThat(change.getBeforeJson()).contains("架空旧社名");
        assertThat(change.getAfterJson()).contains("架空新社名");
        assertThat(change.getChangedByName()).isEqualTo("調査担当");
        assertThat(change.getChangedAt()).isNotNull();

        BpCompany bp = BpCompany.builder().legalName("架空BP").entityType("CORPORATE").status("ACTIVE").build();
        bpCompanyService.createBpCompany(bp);
        BpCompany patch = new BpCompany();
        patch.setId(bp.getId());
        patch.setLegalName("架空BP");
        patch.setInvoiceRegistrationNumber("T7000012050002");
        patch.setVersion(bpCompanyService.getById(bp.getId()).getVersion());
        bpCompanyService.updateBpCompany(patch);
        GlMasterHistory bpChange = history("BP_COMPANY", bp.getId()).get(1);
        assertThat(bpChange.getBeforeJson()).contains("\"invoiceRegistrationNumber\":null");
        assertThat(bpChange.getAfterJson()).contains("\"invoiceRegistrationNumber\":\"T7000012050002\"");

        IssuerProfile before = new IssuerProfile();
        before.setId(77L);
        before.setLegalEntityId(ENTITY);
        before.setRegistrationNumber("T1");
        IssuerProfile after = new IssuerProfile();
        after.setId(77L);
        after.setLegalEntityId(ENTITY);
        after.setRegistrationNumber("T2");
        historyRecorder.issuerProfile(before, after);
        assertThat(history("LEGAL_ENTITY", 77L)).singleElement()
                .satisfies(h -> assertThat(h.getBeforeJson()).contains("\"registrationNumber\":\"T1\""));

        FixedAssetView asset = fixedAssetService.createAsset(asset("架空PC", null));
        fixedAssetService.updateAsset(asset.getId(), asset("架空ノートPC", asset.getVersion()));
        List<GlMasterHistory> assetHistory = history("FIXED_ASSET", asset.getId());
        assertThat(assetHistory).extracting(GlMasterHistory::getOperation).containsExactly("CREATE", "UPDATE");
        assertThat(assetHistory.get(1).getBeforeJson()).contains("架空PC");

        // スイッチを切ると、業務の更新は今までどおり動き、履歴は増えない
        properties.setEnabled(false);
        Customer off = customerService.getById(customer.getId());
        off.setCompanyName("架空OFF社名");
        customerService.updateById(off);
        assertThat(history("CUSTOMER", customer.getId())).hasSize(2);
    }

    @Test
    void 取り消していない仕訳がある業務の行は消せず取り消した後とスイッチOFFは消せる() {
        postAuto("INVOICE", 88001L, "INVOICE_SENT");
        postAuto("BP_PAYMENT", 88002L, "BP_PAYMENT_ACCRUED");
        postAuto("EXPENSE_REQUEST", 88003L, "EXPENSE_APPROVED");
        postAuto("INVOICE_RETURN", 88004L, "RETURN:88005");

        List<org.assertj.core.api.ThrowableAssert.ThrowingCallable> deletes = List.of(
                () -> deletionGuard.assertInvoiceDeletable(88001L),
                () -> deletionGuard.assertBpPaymentDeletable(88002L),
                () -> deletionGuard.assertExpenseDeletable(88003L),
                () -> deletionGuard.assertInvoiceDeletable(88005L));
        for (var delete : deletes) {
            assertThatThrownBy(delete).isInstanceOfSatisfying(BusinessException.class, e -> {
                assertThat(e.getCode()).isEqualTo(409);
                assertThat(e.getMessageKey()).isEqualTo("error.gl.source.postedCannotDelete");
            });
        }
        deletionGuard.assertBpPaymentDeletable(88001L); // 別の種類の同じIDは関係ない

        Long entryId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_gl_entry WHERE source_type = 'BP_PAYMENT' AND source_id = 88002", Long.class);
        entryService.reverseAutoEntry("default", ENTITY, entryId, "BP_PAYMENT", 88002L, "CANCEL:88002",
                null, "試験の取消", 1L, "調査担当");
        deletionGuard.assertBpPaymentDeletable(88002L);

        properties.setEnabled(false);
        deletionGuard.assertInvoiceDeletable(88001L);
    }

    @Test
    void 書類は5つとも版と日付を持ちPDFにできる() {
        assertThat(documentService.list()).hasSize(5).allSatisfy(d -> {
            assertThat(d.getTitle()).isNotBlank();
            assertThat(d.getVersion()).isNotBlank();
            assertThat(d.getDate()).matches("\\d{4}-\\d{2}-\\d{2}");
            assertThat(d.getMarkdown()).isNull();
            assertThat(documentService.get(d.getCode()).getMarkdown()).startsWith("# " + d.getTitle());
            assertThat(new String(documentService.pdf(d.getCode()), 0, 5, StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
        });
        String matrix = documentService.get("REQUIREMENTS").getMarkdown();
        for (int question = 26; question <= 43; question++) {
            assertThat(matrix).as("問" + question).contains("\n| " + question + " | ");
        }
        assertThatThrownBy(() -> documentService.get("../application")).isInstanceOf(BusinessException.class);
    }

    private Map<String, byte[]> export(LocalDate from, LocalDate to) throws IOException {
        GlAuditExportService.ExportFile file = exportService.export(ENTITY, from, to);
        Map<String, byte[]> contents = new LinkedHashMap<>();
        try (ZipInputStream zip = new ZipInputStream(Files.newInputStream(file.path()), StandardCharsets.UTF_8)) {
            for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                assertThat(contents.put(entry.getName(), zip.readAllBytes())).isNull();
            }
        } finally {
            Files.delete(file.path());
        }
        return contents;
    }

    private static List<List<String>> csv(Map<String, byte[]> zip, String name) throws IOException {
        assertThat(zip).containsKey(name);
        return CsvUtils.parse(new ByteArrayInputStream(zip.get(name)));
    }

    private static List<Map<String, String>> rows(Map<String, byte[]> zip, String name) throws IOException {
        List<List<String>> lines = csv(zip, name);
        List<String> header = lines.get(0);
        return lines.stream().skip(1).map(line -> {
            Map<String, String> row = new LinkedHashMap<>();
            for (int i = 0; i < header.size(); i++) {
                row.put(header.get(i), line.get(i));
            }
            return row;
        }).toList();
    }

    private static BigDecimal sum(List<Map<String, String>> journal, String side) {
        return journal.stream().filter(r -> side.equals(r.get("借貸")))
                .map(r -> new BigDecimal(r.get("金額"))).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private List<GlMasterHistory> history(String type, Long id) {
        return historyMapper.selectList(new LambdaQueryWrapper<GlMasterHistory>()
                .eq(GlMasterHistory::getMasterType, type).eq(GlMasterHistory::getMasterId, id)
                .orderByAsc(GlMasterHistory::getId));
    }

    private EntryView post(String type, LocalDate date, String summary, String debit, String credit, String amount,
                           String partner) {
        DraftSaveRequest request = new DraftSaveRequest();
        request.setLegalEntityId(ENTITY);
        request.setTransactionDate(date);
        request.setEntryType(type);
        request.setSummary(summary);
        request.setLines(lines(debit, credit, amount, partner));
        return entryService.postDirect(request);
    }

    private void postAuto(String sourceType, Long sourceId, String event) {
        entryService.postAutoEntry(new GlEntryService.AutoEntryCommand("default", ENTITY, LocalDate.of(2026, 5, 31),
                "NORMAL", "自動の試験", sourceType, sourceId, event, 0, null, lines("6150", "1120", "1000", null),
                1L, "調査担当"));
    }

    private List<LineRequest> lines(String debit, String credit, String amount, String partner) {
        return List.of(line("DEBIT", debit, amount, partner), line("CREDIT", credit, amount, partner));
    }

    private LineRequest line(String side, String code, String amount, String partner) {
        LineRequest line = new LineRequest();
        line.setSide(side);
        line.setAccountId(accounts.get(code).getId());
        line.setAmount(new BigDecimal(amount));
        line.setSubledgerName(partner);
        line.setTaxCode("OUT_OF_SCOPE");
        return line;
    }

    private FixedAssetSaveRequest asset(String name, Integer version) {
        FixedAssetSaveRequest request = new FixedAssetSaveRequest();
        request.setLegalEntityId(ENTITY);
        request.setAssetCode("FA-9501");
        request.setName(name);
        request.setAssetKind("TANGIBLE");
        request.setAssetCategory("TOOLS_EQUIPMENT");
        request.setAcquisitionDate(LocalDate.of(2026, 4, 10));
        request.setInServiceDate(LocalDate.of(2026, 4, 10));
        request.setAcquisitionCost(new BigDecimal("300000"));
        request.setAccountId(accounts.get("1210").getId());
        request.setAccumDeprAccountId(accounts.get("1219").getId());
        request.setExpenseAccountId(accounts.get("6250").getId());
        request.setDepreciationTreatment("NORMAL");
        request.setDepreciationMethod("DECLINING_BALANCE_200");
        request.setUsefulLifeYears(4);
        request.setPostingMode("INDIRECT");
        request.setVersion(version);
        return request;
    }
}
