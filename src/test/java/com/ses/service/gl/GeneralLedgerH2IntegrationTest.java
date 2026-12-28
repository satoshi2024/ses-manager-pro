package com.ses.service.gl;

import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.dto.gl.GlBookDtos.GeneralLedgerResponse;
import com.ses.dto.gl.GlBookDtos.JournalFilter;
import com.ses.dto.gl.GlBookDtos.ReconciliationDiagnostics;
import com.ses.dto.gl.GlBookDtos.TrialBalanceResponse;
import com.ses.dto.gl.GlClosingDtos.MonthCloseRequest;
import com.ses.dto.gl.GlClosingDtos.MonthReopenRequest;
import com.ses.dto.gl.GlClosingDtos.MonthStatusView;
import com.ses.dto.gl.GlFoundationDtos.AccountSaveRequest;
import com.ses.dto.gl.GlFoundationDtos.AccountView;
import com.ses.dto.gl.GlFoundationDtos.PeriodSaveRequest;
import com.ses.dto.gl.GlFoundationDtos.SettingSaveRequest;
import com.ses.dto.gl.GlJournalDtos.CorrectRequest;
import com.ses.dto.gl.GlJournalDtos.DraftSaveRequest;
import com.ses.dto.gl.GlJournalDtos.DraftView;
import com.ses.dto.gl.GlJournalDtos.EntryView;
import com.ses.dto.gl.GlJournalDtos.LineRequest;
import com.ses.dto.gl.GlJournalDtos.ReverseRequest;
import com.ses.entity.MonthlyClosing;
import com.ses.entity.SysUser;
import com.ses.entity.gl.GlPeriod;
import com.ses.entity.gl.GlTaxCode;
import com.ses.mapper.MonthlyClosingMapper;
import com.ses.service.security.ActionPermissionResolver;
import com.ses.service.security.AuthorizationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "app.general-ledger.enabled=true")
@Sql(scripts = "/sql/permission-group-seed-h2.sql")
@Transactional
class GeneralLedgerH2IntegrationTest {

    @Autowired private GlFoundationService foundationService;
    @Autowired private GlEntryService entryService;
    @Autowired private GlBookService bookService;
    @Autowired private GlPeriodClosingService closingService;
    @Autowired private GlJournalIntegrityService integrityService;
    @Autowired private AuthorizationService authorizationService;
    @Autowired private MonthlyClosingMapper monthlyClosingMapper;
    @Autowired private JdbcTemplate jdbcTemplate;

    private static final Long ENTITY_A = 9101L;
    private static final Long ENTITY_B = 9102L;

    @BeforeEach
    void setupOrgsAndAuth() {
        jdbcTemplate.update(
                "INSERT INTO m_organization_unit (legal_entity_id, code, name, type, valid_from, status, deleted_flag) "
                        + "VALUES (?, 'GL-A', 'テスト法人A', '事業部', '2020-01-01', '有効', 0)", ENTITY_A);
        jdbcTemplate.update(
                "INSERT INTO m_organization_unit (legal_entity_id, code, name, type, valid_from, status, deleted_flag) "
                        + "VALUES (?, 'GL-B', 'テスト法人B', '事業部', '2020-01-01', '有効', 0)", ENTITY_B);
        loginAs(9000L, "管理者");
    }

    @AfterEach
    void clearAuth() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void ac02_税区分の境界日と免税制限と短期間第1期と科目変更制限が機能する() {
        // 登録なし仕入経過措置の境界日（80%→70%→70%→50%）
        assertTax("PUR_10_NO_INV", LocalDate.of(2026, 9, 30), "0.1000", "0.8000");
        assertTax("PUR_10_NO_INV", LocalDate.of(2026, 10, 1), "0.1000", "0.7000");
        assertTax("PUR_10_NO_INV", LocalDate.of(2028, 9, 30), "0.1000", "0.7000");
        assertTax("PUR_10_NO_INV", LocalDate.of(2028, 10, 1), "0.1000", "0.5000");

        // 飲食料品1%時限措置の境界日（8%→1%→1%→8%）と新聞8%維持
        assertTax("PUR_FOOD_INV", LocalDate.of(2027, 3, 31), "0.0800", "1.0000");
        assertTax("PUR_FOOD_INV", LocalDate.of(2027, 4, 1), "0.0100", "1.0000");
        assertTax("PUR_FOOD_INV", LocalDate.of(2029, 3, 31), "0.0100", "1.0000");
        assertTax("PUR_FOOD_INV", LocalDate.of(2029, 4, 1), "0.0800", "1.0000");
        assertTax("PUR_NEWSPAPER_8", LocalDate.of(2027, 4, 1), "0.0800", "1.0000");

        // 免税事業者で税抜経理は拒否
        SettingSaveRequest exemptExclusive = settingReq(ENTITY_A, "EXEMPT", "EXCLUSIVE");
        assertThatThrownBy(() -> foundationService.saveSetting(exemptExclusive))
                .isInstanceOf(BusinessException.class);

        // 正常設定＋短い第1期登録＋空き・重複拒否
        foundationService.saveSetting(settingReq(ENTITY_A, "TAXABLE", "EXCLUSIVE"));
        GlPeriod p1 = foundationService.createPeriod(periodReq(ENTITY_A, 1, "第1期",
                LocalDate.of(2026, 7, 15), LocalDate.of(2026, 9, 30)));
        assertThat(p1.getStartDate()).isEqualTo(LocalDate.of(2026, 7, 15));

        assertThatThrownBy(() -> foundationService.createPeriod(periodReq(ENTITY_A, 2, "重複期",
                LocalDate.of(2026, 9, 30), LocalDate.of(2027, 9, 30))))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> foundationService.createPeriod(periodReq(ENTITY_A, 2, "空き期",
                LocalDate.of(2026, 10, 2), LocalDate.of(2027, 9, 30))))
                .isInstanceOf(BusinessException.class);

        foundationService.createPeriod(periodReq(ENTITY_A, 2, "第2期",
                LocalDate.of(2026, 10, 1), LocalDate.of(2027, 9, 30)));

        // 初期科目投入 & 法人Bには見えない
        int countA = foundationService.initializeDefaultAccounts(ENTITY_A);
        assertThat(countA).isGreaterThanOrEqualTo(45);
        assertThat(foundationService.listAccounts(ENTITY_B, true)).isEmpty();

        // 仕訳確定後の科目削除・区分変更不可 & 名称変更の履歴保存・スナップショット不変
        Map<String, AccountView> accts = accountsByCode(ENTITY_A);
        entryService.postDirect(entryReq(ENTITY_A, LocalDate.of(2026, 8, 1), "NORMAL", "資本金払込",
                line("DEBIT", accts.get("1120").getId(), "1000000", null, "銀行"),
                line("CREDIT", accts.get("3110").getId(), "1000000", "OUT_OF_SCOPE", null)));

        AccountView bank = accts.get("1120");
        assertThatThrownBy(() -> foundationService.deleteAccount(bank.getId(), "削除試行"))
                .isInstanceOf(BusinessException.class);

        AccountSaveRequest changeCat = toSaveReq(bank, "LIABILITY", bank.getName());
        assertThatThrownBy(() -> foundationService.updateAccount(bank.getId(), changeCat))
                .isInstanceOf(BusinessException.class);

        AccountSaveRequest rename = toSaveReq(bank, bank.getCategory(), "普通預金（本店）");
        rename.setReason("名称整理");
        foundationService.updateAccount(bank.getId(), rename);
        assertThat(foundationService.listMasterHistory(ENTITY_A, "ACCOUNT", 20))
                .anyMatch(h -> "UPDATE".equals(h.getOperation()) && h.getBeforeJson().contains("普通預金"));

        // 過去仕訳の科目名スナップショットは変わらない
        EntryView posted = entryService.getEntry(
                bookService.searchJournal(filter(ENTITY_A)).getItems().get(0).getId());
        assertThat(posted.getLines().get(0).getAccountName()).isEqualTo("普通預金");
    }

    @Test
    void ac02_権限チェックで営業HR要員は拒否されglViewerは閲覧専用になる() {
        assertThat(ActionPermissionResolver.resolve("GET", "/api/general-ledger/books/journal/export-csv"))
                .isEqualTo("general-ledger.view");
        assertThat(ActionPermissionResolver.resolve("POST", "/api/general-ledger/entries"))
                .isEqualTo("general-ledger.create");

        loginAs(9001L, "営業");
        assertThat(authorizationService.isAllowed(SecurityContextHolder.getContext().getAuthentication(), "general-ledger.view")).isFalse();
        loginAs(9002L, "HR");
        assertThat(authorizationService.isAllowed(SecurityContextHolder.getContext().getAuthentication(), "general-ledger.view")).isFalse();
        loginAs(9004L, "要員");
        assertThat(authorizationService.isAllowed(SecurityContextHolder.getContext().getAuthentication(), "general-ledger.view")).isFalse();
        loginAs(9003L, "マネージャー");
        assertThat(authorizationService.isAllowed(SecurityContextHolder.getContext().getAuthentication(), "general-ledger.create")).isTrue();

        // gl-viewer グループ（id=9）を明示割当したマネージャーは閲覧可・更新不可
        jdbcTemplate.update("INSERT INTO t_user_permission_group (tenant_id, user_id, group_id) VALUES ('default', 9099, 9)");
        loginAs(9099L, "マネージャー");
        var viewerAuth = SecurityContextHolder.getContext().getAuthentication();
        assertThat(authorizationService.isAllowed(viewerAuth, "general-ledger.view")).isTrue();
        assertThat(authorizationService.isAllowed(viewerAuth, "general-ledger.create")).isFalse();
        assertThat(authorizationService.isAllowed(viewerAuth, "general-ledger.update")).isFalse();
        assertThat(authorizationService.isAllowed(viewerAuth, "general-ledger.delete")).isFalse();
    }

    @Test
    void ac03_ac04_仕訳一致検証と取消訂正と帳簿諸口CSVとPDFと1000件整合が通る() throws Exception {
        seedBasicEntity(ENTITY_A, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31));
        Map<String, AccountView> accts = accountsByCode(ENTITY_A);

        // 1円違いの仕訳は拒否
        DraftSaveRequest unbalanced = entryReq(ENTITY_A, LocalDate.of(2026, 5, 1), "NORMAL", "不一致",
                line("DEBIT", accts.get("1120").getId(), "10000", null, null),
                line("CREDIT", accts.get("4110").getId(), "9999", null, null));
        assertThatThrownBy(() -> entryService.postDirect(unbalanced)).isInstanceOf(BusinessException.class);

        // 下書きは帳簿に出ない
        DraftView draft = entryService.createDraft(entryReq(ENTITY_A, LocalDate.of(2026, 5, 2), "NORMAL", "下書きのみ",
                line("DEBIT", accts.get("1120").getId(), "50000", null, null),
                line("CREDIT", accts.get("4110").getId(), "50000", null, null)));
        assertThat(draft.getId()).isNotNull();
        assertThat(bookService.searchJournal(filter(ENTITY_A)).getTotal()).isZero();

        // 複合仕訳（相手科目が「諸口」になる）
        EntryView compound = entryService.postDirect(entryReq(ENTITY_A, LocalDate.of(2026, 5, 10), "NORMAL", "=SUM(A1)売上計上",
                line("DEBIT", accts.get("1130").getId(), "110000", null, "架空商事"),
                line("CREDIT", accts.get("4110").getId(), "100000", "SALE_10", "架空商事"),
                line("CREDIT", accts.get("2180").getId(), "10000", null, "架空商事")));
        assertThat(compound.getEntryNumber()).isEqualTo(1);

        GeneralLedgerResponse gl = bookService.getGeneralLedger(ENTITY_A, accts.get("1130").getId(),
                LocalDate.of(2026, 5, 1), LocalDate.of(2026, 5, 31), true);
        assertThat(gl.getRows().get(0).getCounterpartAccount()).isEqualTo("諸口");

        // 訂正（元・取消・訂正の3つが残り、差し引きが正しい額）
        CorrectRequest corr = new CorrectRequest();
        corr.setReason("金額誤り");
        corr.setCorrectedDate(LocalDate.of(2026, 5, 10));
        corr.setCorrectedSummary("修正売上計上");
        corr.setCorrectedLines(List.of(
                line("DEBIT", accts.get("1130").getId(), "220000", null, "架空商事"),
                line("CREDIT", accts.get("4110").getId(), "200000", "SALE_10", "架空商事"),
                line("CREDIT", accts.get("2180").getId(), "20000", null, "架空商事")));
        EntryView corrected = entryService.correctEntry(compound.getId(), corr);
        assertThat(corrected.getOriginalEntryId()).isEqualTo(compound.getId());
        assertThat(corrected.getReversalEntryId()).isNotNull();

        // 二重取消拒否
        ReverseRequest rev = new ReverseRequest();
        rev.setReason("再取消試行");
        assertThatThrownBy(() -> entryService.reverseEntry(compound.getId(), rev))
                .isInstanceOf(BusinessException.class);

        // 開始残高は期に1件だけ
        entryService.postDirect(entryReq(ENTITY_A, LocalDate.of(2026, 1, 1), "OPENING", "開始残高",
                line("DEBIT", accts.get("1120").getId(), "500000", null, null),
                line("CREDIT", accts.get("3110").getId(), "500000", null, null)));
        assertThatThrownBy(() -> entryService.postDirect(entryReq(ENTITY_A, LocalDate.of(2026, 1, 1), "OPENING", "開始残高2",
                line("DEBIT", accts.get("1120").getId(), "100", null, null),
                line("CREDIT", accts.get("3110").getId(), "100", null, null))))
                .isInstanceOf(BusinessException.class);

        // 1,000件のランダム仕訳で照合の点検が一致する
        Random rng = new Random(42L);
        List<AccountView> allAccts = List.copyOf(accts.values());
        for (int i = 0; i < 1000; i++) {
            long amt = 1000 + rng.nextInt(50000);
            AccountView d = allAccts.get(rng.nextInt(allAccts.size()));
            AccountView c = allAccts.get(rng.nextInt(allAccts.size()));
            entryService.postDirect(entryReq(ENTITY_A, LocalDate.of(2026, 6, 1 + rng.nextInt(28)), "NORMAL", "ランダム#" + i,
                    line("DEBIT", d.getId(), String.valueOf(amt), null, "取引先" + (i % 5)),
                    line("CREDIT", c.getId(), String.valueOf(amt), null, "取引先" + (i % 5))));
        }
        ReconciliationDiagnostics diag = bookService.diagnose(ENTITY_A, LocalDate.of(2026, 12, 31));
        assertThat(diag.isJournalTrialBalanceMatch()).isTrue();
        assertThat(diag.isSubledgerGlMatch()).isTrue();
        assertThat(integrityService.checkTenant("default", false).isOk()).isTrue();

        // 試算表 & CSV（UTF-8 BOM / Shift-JIS）& PDF 検証
        TrialBalanceResponse tb = bookService.getTrialBalance(ENTITY_A,
                LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31), true);
        assertThat(tb.isBalanced()).isTrue();

        ByteArrayOutputStream utf8Out = new ByteArrayOutputStream();
        bookService.writeJournalCsv(filter(ENTITY_A), "utf8bom", utf8Out);
        String utf8 = utf8Out.toString(StandardCharsets.UTF_8);
        assertThat(utf8).startsWith("\uFEFF");
        assertThat(utf8).contains("'=SUM(A1)売上計上"); // CSV数式無害化

        ByteArrayOutputStream sjisOut = new ByteArrayOutputStream();
        bookService.writeJournalCsv(filter(ENTITY_A), "sjis", sjisOut);
        assertThat(sjisOut.toString(Charset.forName("MS932"))).contains("仕訳番号");

        byte[] pdfBytes = bookService.buildTrialBalancePdf(ENTITY_A,
                LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31), true);
        assertThat(new String(pdfBytes, 0, 5, StandardCharsets.ISO_8859_1)).isEqualTo("%PDF-");

        // 毎日点検が DB 改ざんを検出すること
        jdbcTemplate.update("UPDATE t_gl_line SET amount = amount + 1 WHERE entry_id = ? AND line_no = 1", compound.getId());
        assertThat(integrityService.checkTenant("default", false).isOk()).isFalse();
    }

    @Test
    void ac05_月の締めと解除履歴と法人分離と期確定申告日ロックが機能する() {
        GlPeriod pA = seedBasicEntity(ENTITY_A, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 31));
        seedBasicEntity(ENTITY_B, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 31));
        Map<String, AccountView> acctsA = accountsByCode(ENTITY_A);
        Map<String, AccountView> acctsB = accountsByCode(ENTITY_B);

        // 業務月次締め前は会計締め不可
        MonthStatusView beforeBiz = closingService.getMonthStatus(ENTITY_A, "2026-01");
        assertThat(beforeBiz.isReadyToClose()).isFalse();
        assertThat(beforeBiz.getBlockers()).isNotEmpty();

        // 業務月次締めを完了させる
        MonthlyClosing biz = new MonthlyClosing();
        biz.setTenantId("default");
        biz.setWorkMonth("2026-01");
        biz.setConfirmedBy(9000L);
        biz.setConfirmedAt(LocalDateTime.now());
        biz.setVersion(0);
        monthlyClosingMapper.insert(biz);

        // 下書き残ありだと止められる
        DraftView d = entryService.createDraft(entryReq(ENTITY_A, LocalDate.of(2026, 1, 15), "NORMAL", "残下書き",
                line("DEBIT", acctsA.get("1120").getId(), "1000", null, null),
                line("CREDIT", acctsA.get("4110").getId(), "1000", null, null)));
        MonthCloseRequest closeReq = new MonthCloseRequest();
        closeReq.setLegalEntityId(ENTITY_A);
        closeReq.setWorkMonth("2026-01");
        assertThatThrownBy(() -> closingService.closeMonth(closeReq)).isInstanceOf(BusinessException.class);

        entryService.deleteDraft(d.getId());
        closingService.closeMonth(closeReq);

        // 締めた法人Aの月へ仕訳確定不可
        assertThatThrownBy(() -> entryService.postDirect(entryReq(ENTITY_A, LocalDate.of(2026, 1, 20), "NORMAL", "締後入力",
                line("DEBIT", acctsA.get("1120").getId(), "5000", null, null),
                line("CREDIT", acctsA.get("4110").getId(), "5000", null, null))))
                .isInstanceOf(BusinessException.class);

        // 法人Bは影響を受けない
        EntryView entryB = entryService.postDirect(entryReq(ENTITY_B, LocalDate.of(2026, 1, 20), "NORMAL", "法人B入力",
                line("DEBIT", acctsB.get("1120").getId(), "5000", null, null),
                line("CREDIT", acctsB.get("4110").getId(), "5000", null, null)));
        assertThat(entryB.getEntryNumber()).isEqualTo(1);

        // 解除は履歴に残る
        MonthReopenRequest reopenReq = new MonthReopenRequest();
        reopenReq.setLegalEntityId(ENTITY_A);
        reopenReq.setWorkMonth("2026-01");
        reopenReq.setReason("修正仕訳のため");
        closingService.reopenMonth(reopenReq);
        assertThat(closingService.listEvents(ENTITY_A, pA.getId()))
                .anyMatch(ev -> "MONTH_REOPEN".equals(ev.getEventType()) && "修正仕訳のため".equals(ev.getReason()));

        // 再締め → 期確定 → 申告日記録後は再開不可
        closingService.closeMonth(closeReq);
        closingService.finalizePeriod(pA.getId(), "期末確定");
        closingService.recordTaxFiledDate(pA.getId(), LocalDate.of(2026, 3, 20), "申告完了");
        assertThatThrownBy(() -> closingService.reopenPeriod(pA.getId(), "やり直し"))
                .isInstanceOf(BusinessException.class);
    }

    private GlPeriod seedBasicEntity(Long entityId, LocalDate start, LocalDate end) {
        foundationService.saveSetting(settingReq(entityId, "TAXABLE", "EXCLUSIVE"));
        GlPeriod p = foundationService.createPeriod(periodReq(entityId, 1, "第1期", start, end));
        foundationService.initializeDefaultAccounts(entityId);
        return p;
    }

    private void assertTax(String code, LocalDate date, String expectedRate, String expectedDeductible) {
        GlTaxCode tc = foundationService.resolveTaxCode("default", code, date);
        assertThat(tc.getTaxRate()).as(code + " rate on " + date).isEqualByComparingTo(expectedRate);
        assertThat(tc.getDeductibleRatio()).as(code + " deductible on " + date).isEqualByComparingTo(expectedDeductible);
    }

    private Map<String, AccountView> accountsByCode(Long entityId) {
        return foundationService.listAccounts(entityId, true).stream()
                .collect(Collectors.toMap(AccountView::getCode, a -> a));
    }

    private static SettingSaveRequest settingReq(Long entityId, String payer, String method) {
        SettingSaveRequest r = new SettingSaveRequest();
        r.setLegalEntityId(entityId);
        r.setEffectiveFrom(LocalDate.of(2025, 1, 1));
        r.setBookkeepingStartDate(LocalDate.of(2025, 1, 1));
        r.setTaxPayerType(payer);
        r.setTaxAccountingMethod(method);
        r.setTaxCalculationMethod("GENERAL");
        r.setTaxRoundingMode("DOWN");
        r.setNormalBusinessCycleMonths(2);
        return r;
    }

    private static PeriodSaveRequest periodReq(Long entityId, int no, String name, LocalDate s, LocalDate e) {
        PeriodSaveRequest r = new PeriodSaveRequest();
        r.setLegalEntityId(entityId);
        r.setPeriodNumber(no);
        r.setName(name);
        r.setStartDate(s);
        r.setEndDate(e);
        return r;
    }

    private static AccountSaveRequest toSaveReq(AccountView a, String category, String name) {
        AccountSaveRequest r = new AccountSaveRequest();
        r.setLegalEntityId(a.getLegalEntityId());
        r.setCode(a.getCode());
        r.setName(name);
        r.setCategory(category);
        r.setDisplaySection(a.getDisplaySection());
        r.setNormalBalance(a.getNormalBalance());
        r.setSubledgerType(a.getSubledgerType());
        r.setValidFrom(a.getValidFrom());
        r.setEnabled(1);
        return r;
    }

    private static DraftSaveRequest entryReq(Long entityId, LocalDate date, String type, String summary, LineRequest... lines) {
        DraftSaveRequest r = new DraftSaveRequest();
        r.setLegalEntityId(entityId);
        r.setTransactionDate(date);
        r.setEntryType(type);
        r.setSummary(summary);
        r.setLines(List.of(lines));
        return r;
    }

    private static LineRequest line(String side, Long acctId, String amt, String taxCode, String partner) {
        LineRequest l = new LineRequest();
        l.setSide(side);
        l.setAccountId(acctId);
        l.setAmount(new BigDecimal(amt));
        l.setTaxCode(taxCode);
        l.setSubledgerName(partner);
        return l;
    }

    private static JournalFilter filter(Long entityId) {
        JournalFilter f = new JournalFilter();
        f.setLegalEntityId(entityId);
        f.setSize(200);
        return f;
    }

    private static UsernamePasswordAuthenticationToken authFor(Long userId, String role) {
        SysUser user = new SysUser();
        user.setId(userId);
        user.setUsername("gl-user-" + userId);
        user.setPassword("dummy");
        user.setRole(role);
        user.setStatus(1);
        LoginUser lu = new LoginUser(user,
                List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_" + role)),
                "default");
        return new UsernamePasswordAuthenticationToken(lu, null, lu.getAuthorities());
    }

    private static void loginAs(Long userId, String role) {
        SecurityContextHolder.getContext().setAuthentication(authFor(userId, role));
    }
}
