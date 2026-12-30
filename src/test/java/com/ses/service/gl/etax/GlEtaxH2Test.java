package com.ses.service.gl.etax;

import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.dto.gl.GlClosingDtos.MonthCloseRequest;
import com.ses.dto.gl.GlEtaxDtos.MappingRow;
import com.ses.dto.gl.GlEtaxDtos.MappingSaveRequest;
import com.ses.dto.gl.GlEtaxDtos.StatementCheck;
import com.ses.dto.gl.GlFoundationDtos.AccountView;
import com.ses.dto.gl.GlFoundationDtos.PeriodSaveRequest;
import com.ses.dto.gl.GlFoundationDtos.SettingSaveRequest;
import com.ses.dto.gl.GlJournalDtos.DraftSaveRequest;
import com.ses.dto.gl.GlJournalDtos.LineRequest;
import com.ses.dto.gl.GlYearEndDtos.FinalizePeriodRequest;
import com.ses.entity.SysUser;
import com.ses.entity.gl.GlEtaxExport;
import com.ses.entity.gl.GlPeriod;
import com.ses.service.gl.GlEntryService;
import com.ses.service.gl.GlFoundationService;
import com.ses.service.gl.GlPeriodClosingService;
import com.ses.service.gl.GlYearEndService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 電子申告用のファイルの、科目の対応・検査・出力・出した記録（#1577）。会社・金額は全て架空。 */
@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "app.general-ledger.enabled=true")
@Sql(scripts = {"/sql/permission-group-seed-h2.sql", "classpath:db/migration/V297__gl_etax_code_seed.sql"})
@Transactional
class GlEtaxH2Test {

    private static final Long ENTITY = 9501L;

    @Autowired private GlFoundationService foundationService;
    @Autowired private GlEntryService entryService;
    @Autowired private GlPeriodClosingService closingService;
    @Autowired private GlYearEndService yearEndService;
    @Autowired private GlEtaxStatementService etaxService;
    @Autowired private JdbcTemplate jdbcTemplate;

    private GlPeriod period;
    private Map<String, AccountView> accounts;

    @BeforeEach
    void setup() {
        jdbcTemplate.update("DELETE FROM t_monthly_closing WHERE tenant_id = 'default'");
        loginAs("管理者", "default");
        period = entity(ENTITY, "架空電子申告");
        accounts = foundationService.listAccounts(ENTITY, true).stream()
                .collect(Collectors.toMap(AccountView::getCode, a -> a));
        post("OPENING", "2026-04-01", ln("DEBIT", "1120", "1000000", null), ln("CREDIT", "3110", "1000000", null));
        post("NORMAL", "2026-05-31", ln("DEBIT", "1130", "300000", null), ln("CREDIT", "4110", "300000", "OUT_OF_SCOPE"));
        post("NORMAL", "2026-06-30", ln("DEBIT", "6120", "500000", "OUT_OF_SCOPE"), ln("CREDIT", "1120", "500000", null));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void 初期科目は対応が入った状態で作られ対応の保存は履歴に残り間違いは断る() {
        List<MappingRow> rows = etaxService.mapping(ENTITY);
        assertThat(rows).allMatch(MappingRow::codeValid);
        MappingRow receivable = row(rows, "1130");
        assertThat(receivable.etaxAccountCode()).isEqualTo("10A100090");
        assertThat(receivable.etaxLabel()).isEqualTo("売掛金");
        assertThat(receivable.detailStatementType()).isEqualTo("HOI030");

        assertThat(receivable.version()).isNotNull();
        MappingRow savedMapping = save(receivable, "10A100010-3", "HOI030");
        assertThat(savedMapping.etaxLabel()).isEqualTo("流動資産 -3");
        assertThat(savedMapping.version()).isEqualTo(receivable.version() + 1);
        // 古い画面（更新前の version）からの上書きは409で、対応は変わらない
        assertThatThrownBy(() -> save(receivable, "10A100090", "HOI030"))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(409);
                    assertThat(e.getMessage()).contains("error.common.optimisticLock");
                });
        assertThat(row(etaxService.mapping(ENTITY), "1130").etaxAccountCode()).isEqualTo("10A100010-3");
        // version 未送信の旧クライアントは互換で通る（同じ値の再送）
        MappingSaveRequest legacy = new MappingSaveRequest();
        legacy.setEtaxAccountCode("10A100010-3");
        legacy.setDetailStatementType("HOI030");
        assertThat(etaxService.saveMapping(receivable.accountId(), legacy).etaxAccountCode())
                .isEqualTo("10A100010-3");
        assertThatThrownBy(() -> save(savedMapping, "10D100030", null)).hasMessageContaining("error.gl.etax.codeInvalid");
        assertThatThrownBy(() -> save(savedMapping, "10A100010", null)).hasMessageContaining("error.gl.etax.codeInvalid");
        assertThatThrownBy(() -> save(savedMapping, "10A100090", "HOI999"))
                .hasMessageContaining("error.gl.etax.detailTypeInvalid");
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM m_gl_master_history WHERE master_type = 'ACCOUNT' "
                + "AND master_id = ? AND after_json LIKE '%10A100010-3%'", Integer.class, receivable.accountId())).isEqualTo(1);

        // 空にした科目だけに初期値が戻り、人が選んだ値は残る
        save(row(rows, "1120"), "", "");
        assertThat(row(etaxService.mapping(ENTITY), "1120").codeValid()).isFalse();
        assertThat(etaxService.applyDefaults(ENTITY)).isEqualTo(1);
        assertThat(row(etaxService.mapping(ENTITY), "1120").etaxAccountCode()).isEqualTo("10A100020-2");
        assertThat(row(etaxService.mapping(ENTITY), "1130").etaxAccountCode()).isEqualTo("10A100010-3");
        assertThat(etaxService.applyDefaults(ENTITY)).isZero();
    }

    @Test
    void コードは科目名とコードで探せる() {
        assertThat(etaxService.searchCodes("BS", "売掛金").codes()).extracting(c -> c.getCode()).contains("10A100090");
        assertThat(etaxService.searchCodes("PL", "売掛金").codes()).isEmpty();
        assertThat(etaxService.searchCodes(null, "10E2").codes()).hasSize(50).allMatch(c -> c.getCode().startsWith("10E2"));
        assertThat(etaxService.searchCodes("BS", "%").codes()).isEmpty();
    }

    @Test
    void 確定前の版は検査だけで出せず確定した版は出せて同じ版からは同じ中身になる() {
        issuer("架空電子申告株式会社");
        Long draft = yearEndService.saveSnapshot(ENTITY, period.getId()).getId();
        StatementCheck before = etaxService.check(draft, false);
        assertThat(before.issues()).isEmpty();
        assertThat(before.exportable()).isFalse();
        assertThatThrownBy(() -> etaxService.export(draft, "ALL", false)).hasMessageContaining("error.gl.etax.notFinalized");

        Long statement = finalizePeriod();
        assertThat(etaxService.overview(ENTITY).periods()).anySatisfy(p ->
                assertThat(p.finalizedStatementId()).isEqualTo(statement));
        StatementCheck check = etaxService.check(statement, false);
        assertThat(check.issues()).isEmpty();
        assertThat(check.exportable()).isTrue();
        assertThat(check.statements()).hasSize(4);

        var first = etaxService.export(statement, "ALL", false);
        assertThat(first.fileName()).isEqualTo("HOT010_3.0.csv");
        String csv = new String(first.content(), EtaxText.CSV_CHARSET);
        assertThat(csv).startsWith("A,BS,,,\r\nB,架空電子申告株式会社,,,\r\nC1,2026-04-01,,,\r\nC2,2027-03-31,,,\r\n")
                .contains("普通預金,500000,1,5,10A100020-1\r\n", "当期純損失,-200000,1,2,10F000160\r\n",
                        "繰越利益剰余金,-200000,1,6,10C130370\r\n");

        // 前の確定前の版からは、確定後も出せない
        assertThatThrownBy(() -> etaxService.export(draft, "BS", false)).hasMessageContaining("error.gl.etax.notFinalized");

        // 出した後に会社名と対応を変えても、同じ版からは同じ中身。作り直しを選んだときだけ変わる
        jdbcTemplate.update("UPDATE t_issuer_profile SET legal_name = '架空改名株式会社' WHERE legal_entity_id = ?", ENTITY);
        save(row(etaxService.mapping(ENTITY), "1130"), "10A100010-1", "HOI030");
        assertThat(etaxService.export(statement, "ALL", false).content()).isEqualTo(first.content());
        StatementCheck changed = etaxService.check(statement, false);
        assertThat(changed.frozen()).isTrue();
        assertThat(changed.mappingChanged()).isTrue();
        assertThat(new String(etaxService.export(statement, "ALL", true).content(), EtaxText.CSV_CHARSET))
                .contains("架空改名株式会社", "売掛金,300000,1,4,10A100010-1");
        assertThat(etaxService.check(statement, false).mappingChanged()).isFalse();
        assertThat(etaxService.export(statement, "PL", false).fileName()).isEqualTo("HOT010_3.0_PL.csv");
        assertThatThrownBy(() -> etaxService.export(statement, "XX", false)).hasMessageContaining("error.gl.etax.targetInvalid");

        List<GlEtaxExport> log = etaxService.overview(ENTITY).exports();
        assertThat(log).hasSize(4);
        assertThat(log).extracting(GlEtaxExport::getTargetCode).containsExactly("PL", "ALL", "ALL", "ALL");
        assertThat(log.get(3).getFileSha256()).isEqualTo(log.get(2).getFileSha256())
                .isEqualTo(GlEtaxStatementService.sha256(first.content()));
        assertThat(log.get(3).getExportedByName()).isNotBlank();
        assertThat(log).allMatch(e -> e.getInputJson() == null);
    }

    @Test
    void 直す所があるときはどこを直すかを出してfileも記録も作らない() {
        issuer("髙橋①株式会社");
        Long statement = finalizePeriod();
        save(row(etaxService.mapping(ENTITY), "1130"), "", "HOI030");
        StatementCheck check = etaxService.check(statement, false);
        assertThat(check.exportable()).isFalse();
        assertThat(check.issues()).extracting(i -> i.code())
                .contains("COMPANY_NAME_CHAR", "ACCOUNT_CODE_MISSING");
        assertThat(check.issues()).anySatisfy(i -> assertThat(i.message()).contains("1130", "売掛金"))
                .anySatisfy(i -> assertThat(i.message()).contains("髙")).anySatisfy(i -> assertThat(i.message()).contains("①"));
        assertThatThrownBy(() -> etaxService.export(statement, "ALL", false)).hasMessageContaining("error.gl.etax.hasIssues");
        assertThat(etaxService.overview(ENTITY).exports()).isEmpty();
    }

    @Test
    void 再開した期からは出せず別テナントからは見えない() {
        issuer("架空電子申告株式会社");
        Long statement = finalizePeriod();
        etaxService.export(statement, "ALL", false);
        closingService.reopenPeriod(period.getId(), "試験の再開");
        assertThat(etaxService.check(statement, false).exportable()).isFalse();
        assertThatThrownBy(() -> etaxService.export(statement, "ALL", false)).hasMessageContaining("error.gl.etax.notFinalized");

        Long account = accounts.get("1130").getId();
        loginAs("管理者", "other");
        assertThatThrownBy(() -> etaxService.check(statement, false)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> etaxService.saveMapping(account, new MappingSaveRequest())).isInstanceOf(BusinessException.class);
    }

    // ---- 部品 ----

    private MappingRow save(MappingRow row, String code, String detail) {
        MappingSaveRequest r = new MappingSaveRequest();
        r.setEtaxAccountCode(code);
        r.setDetailStatementType(detail);
        r.setVersion(row.version());
        return etaxService.saveMapping(row.accountId(), r);
    }

    private static MappingRow row(List<MappingRow> rows, String code) {
        return rows.stream().filter(r -> r.accountCode().equals(code)).findFirst().orElseThrow();
    }

    private void issuer(String name) {
        jdbcTemplate.update("INSERT INTO t_issuer_profile (legal_entity_id, legal_name) VALUES (?, ?)",
                ENTITY, name);
    }

    private Long finalizePeriod() {
        for (YearMonth m = YearMonth.of(2026, 4); !m.isAfter(YearMonth.of(2027, 3)); m = m.plusMonths(1)) {
            jdbcTemplate.update("INSERT INTO t_monthly_closing (tenant_id, work_month, confirmed_by, confirmed_at, version) "
                    + "VALUES ('default', ?, 1, CURRENT_TIMESTAMP, 0)", m.toString());
            MonthCloseRequest mc = new MonthCloseRequest();
            mc.setLegalEntityId(ENTITY);
            mc.setWorkMonth(m.toString());
            closingService.closeMonth(mc);
        }
        FinalizePeriodRequest f = new FinalizePeriodRequest();
        f.setLegalEntityId(ENTITY);
        f.setPeriodId(period.getId());
        assertThat(yearEndService.getChecklist(ENTITY, period.getId()).getItems().stream()
                .filter(i -> "BLOCKER".equals(i.getLevel()) && !i.isOk()).map(i -> i.getCode() + ":" + i.getDetail()))
                .isEmpty();
        return yearEndService.finalizeAndCarryForward(f).getStatementId();
    }

    private GlPeriod entity(Long id, String name) {
        jdbcTemplate.update("INSERT INTO m_organization_unit (legal_entity_id, code, name, type, valid_from, status, deleted_flag) "
                + "VALUES (?, ?, ?, '事業部', '2020-01-01', '有効', 0)", id, "GL-" + id, name);
        SettingSaveRequest s = new SettingSaveRequest();
        s.setLegalEntityId(id);
        s.setEffectiveFrom(LocalDate.of(2026, 4, 1));
        s.setBookkeepingStartDate(LocalDate.of(2026, 4, 1));
        s.setTaxPayerType("TAXABLE");
        s.setTaxAccountingMethod("EXCLUSIVE");
        s.setTaxCalculationMethod("GENERAL");
        s.setTaxRoundingMode("DOWN");
        s.setOutsourcingDisplaySection("COST_OF_SALES");
        s.setNormalBusinessCycleMonths(2);
        foundationService.saveSetting(s);
        foundationService.initializeDefaultAccounts(id);
        GlPeriod first = null;
        for (int i = 0; i < 2; i++) {
            PeriodSaveRequest r = new PeriodSaveRequest();
            r.setLegalEntityId(id);
            r.setPeriodNumber(i + 1);
            r.setName("第" + (i + 1) + "期");
            r.setStartDate(LocalDate.of(2026 + i, 4, 1));
            r.setEndDate(LocalDate.of(2027 + i, 3, 31));
            GlPeriod p = foundationService.createPeriod(r);
            first = first == null ? p : first;
        }
        return first;
    }

    private void post(String type, String date, LineRequest... lines) {
        DraftSaveRequest r = new DraftSaveRequest();
        r.setLegalEntityId(ENTITY);
        r.setTransactionDate(LocalDate.parse(date));
        r.setEntryType(type);
        r.setSummary("架空の取引");
        r.setLines(List.of(lines));
        entryService.postDirect(r);
    }

    private LineRequest ln(String side, String code, String amount, String taxCode) {
        LineRequest l = new LineRequest();
        l.setSide(side);
        l.setAccountId(accounts.get(code).getId());
        l.setAmount(new BigDecimal(amount));
        l.setTaxCode(taxCode);
        l.setSubledgerName("1130".equals(code) ? "架空顧客" : null);
        return l;
    }

    private static void loginAs(String role, String tenant) {
        SysUser u = new SysUser();
        u.setId(1L);
        u.setUsername("user1");
        u.setPassword("dummy");
        u.setRole(role);
        u.setStatus(1);
        LoginUser login = new LoginUser(u, List.of(new SimpleGrantedAuthority("ROLE_" + role)), tenant);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(login, null, login.getAuthorities()));
    }
}
