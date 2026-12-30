package com.ses.service.gl.etax;

import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.dto.gl.GlClosingDtos.MonthCloseRequest;
import com.ses.dto.gl.GlEtaxDtos.DetailFormView;
import com.ses.dto.gl.GlEtaxDtos.DetailRowRequest;
import com.ses.dto.gl.GlEtaxDtos.DetailRowView;
import com.ses.dto.gl.GlEtaxDtos.DetailView;
import com.ses.dto.gl.GlFoundationDtos.AccountView;
import com.ses.dto.gl.GlFoundationDtos.PeriodSaveRequest;
import com.ses.dto.gl.GlFoundationDtos.SettingSaveRequest;
import com.ses.dto.gl.GlJournalDtos.DraftSaveRequest;
import com.ses.dto.gl.GlJournalDtos.LineRequest;
import com.ses.dto.gl.GlYearEndDtos.FinalizePeriodRequest;
import com.ses.entity.SysUser;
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

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 勘定科目内訳明細書の、帳簿からの行・人が入れる値・出力・前の期からの写し（#1578）。会社・人名・金額は全て架空。 */
@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "app.general-ledger.enabled=true")
@Sql(scripts = {"/sql/permission-group-seed-h2.sql", "classpath:db/migration/V297__gl_etax_code_seed.sql",
        "classpath:db/migration/V299__etax_form_seed.sql"})
@Transactional
class GlEtaxDetailH2Test {

    private static final Long ENTITY = 9502L;

    @Autowired private GlFoundationService foundationService;
    @Autowired private GlEntryService entryService;
    @Autowired private GlPeriodClosingService closingService;
    @Autowired private GlYearEndService yearEndService;
    @Autowired private GlEtaxDetailService detailService;
    @Autowired private JdbcTemplate jdbcTemplate;

    private GlPeriod period;
    private Map<String, AccountView> accounts;

    @BeforeEach
    void setup() {
        jdbcTemplate.update("DELETE FROM t_monthly_closing WHERE tenant_id = 'default'");
        loginAs("管理者", "default");
        period = entity(ENTITY, "架空内訳");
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
    void 帳簿の相手先から行を作り補いと役員給与を入れると全部の様式が合い確定後にZIPで出せる() throws Exception {
        DetailView before = detailService.view(period.getId());
        assertThat(before.statementId()).isNull();
        assertThat(before.forms()).extracting(DetailFormView::code).containsExactly("HOI010", "HOI030", "HOI040", "HOI090",
                "HOI100", "HOI110", "HOI141", "HOI150", "HOI160");
        assertThat(form(before, "HOI030").sections().get(0).rows().get(0).values()).contains("架空顧客", "300000");
        // 口座・役員の行が無いことを、直す所として知らせる
        assertThat(form(before, "HOI010").issues()).extracting(i -> i.code()).containsExactly("DETAIL_NAME_MISSING");
        assertThat(form(before, "HOI141").issues()).isEmpty();
        assertThat(before.notices()).extracting(i -> i.code()).containsExactly("DETAIL_BUSINESS_OFFICE");
        assertThatThrownBy(() -> detailService.export(period.getId(), "ALL")).hasMessageContaining("error.gl.etax.notFinalized");

        DetailRowView bank = form(before, "HOI010").sections().get(0).rows().get(0);
        DetailRowRequest fill = request("HOI010", "1", bank.sourceKey(), Map.of(3, "架空中央都市信用金庫本店", 7, "1"));
        detailService.saveRow(period.getId(), fill);
        DetailFormView tooLong = form(detailService.view(period.getId()), "HOI010");
        assertThat(tooLong.issues()).singleElement().satisfies(i -> assertThat(i.message()).contains("架空中央都市（信）本店", "11"));
        // 帳簿の額は、送っても変わらない
        DetailRowView saved = tooLong.sections().get(0).rows().get(0);
        assertThat(saved.amount()).isEqualTo("500000");
        // 同じ行に別の人が先に入れていたら、新しい行を作らずに断る
        assertThatThrownBy(() -> detailService.saveRow(period.getId(), fill)).hasMessageContaining("optimisticLock");
        fill.setId(saved.id());
        fill.setVersion(saved.version());
        fill.setValues(Map.of(3, "架空中央都市（信）本店", 5, "普通預金", 6, "0000001"));
        detailService.saveRow(period.getId(), fill);
        assertThatThrownBy(() -> detailService.saveRow(period.getId(), fill)).hasMessageContaining("optimisticLock");
        DetailView done = detailService.view(period.getId());
        assertThat(done.forms()).allSatisfy(f -> assertThat(f.issues()).as(f.code()).isEmpty());

        finalizePeriod();
        assertThat(detailService.view(period.getId()).exportable()).isTrue();
        assertThat(new String(detailService.export(period.getId(), "HOI010").content(), EtaxText.CSV_CHARSET))
                .isEqualTo("1,0,架空中央都市（信）本店,,普通預金,0000001,500000,\r\n1,1,,,,,500000,\r\n");
        var zip = detailService.export(period.getId(), "ALL");
        assertThat(zip.content()).isEqualTo(detailService.export(period.getId(), "ALL").content());
        List<String> names = new ArrayList<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip.content()))) {
            for (ZipEntry e = in.getNextEntry(); e != null; e = in.getNextEntry()) {
                names.add(e.getName());
            }
        }
        assertThat(names).containsExactly("HOI010_4.0.csv", "HOI030_4.0.csv", "HOI141_5.0.csv");
        assertThatThrownBy(() -> detailService.export(period.getId(), "HOI110")).hasMessageContaining("error.gl.etax.noRows");
        assertThatThrownBy(() -> detailService.export(period.getId(), "HOI999")).hasMessageContaining("error.gl.etax.targetInvalid");
        assertThat(jdbcTemplate.queryForList("SELECT target_code FROM t_gl_etax_export WHERE period_id = ? AND export_kind = 'DETAIL' "
                + "ORDER BY id", String.class, period.getId())).containsExactly("HOI010", "ALL", "ALL");
        byte[] pdf = detailService.checklist(period.getId()).content();
        assertThat(new String(pdf, 0, 5, java.nio.charset.StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
    }

    @Test
    void 役員報酬は役員の行と合うまで止まり該当なしの様式と対応の無い残高は知らせる() {
        post("NORMAL", "2026-07-31", ln("DEBIT", "6110", "400000", "OUT_OF_SCOPE"), ln("CREDIT", "1120", "400000", null));
        assertThat(form(detailService.view(period.getId()), "HOI141").issues()).extracting(i -> i.code())
                .containsExactly("DETAIL_TOTAL_MISMATCH");
        Map<Integer, String> officer = Map.of(3, "01", 5, "架空太郎", 6, "01", 8, "1", 9, "400000", 11, "400000");
        detailService.saveRow(period.getId(), request("HOI141", "14-1", null, officer));
        DetailView view = detailService.view(period.getId());
        assertThat(form(view, "HOI141").issues()).isEmpty();
        assertThat(form(view, "HOI141").sections().get(2).rows().get(0).values())
                .containsExactly("14-3", "0", "400000", "", "500000", "", "", "", "900000", "");

        // 次の期は、役員の行を写してから始める。同じ区分に行があれば重ねない
        Long next = jdbcTemplate.queryForObject("SELECT id FROM t_gl_period WHERE legal_entity_id = ? AND period_number = 2",
                Long.class, ENTITY);
        assertThat(detailService.copyPrevious(next)).isEqualTo(1);
        assertThat(detailService.copyPrevious(next)).isZero();
        assertThat(form(detailService.view(next), "HOI141").sections().get(0).rows().get(0).values()).contains("架空太郎", "400000");
        assertThatThrownBy(() -> detailService.copyPrevious(period.getId())).hasMessageContaining("error.gl.etax.noPreviousPeriod");

        // 該当なしの様式に当たる科目に残高があれば、出力は止めずに知らせる
        jdbcTemplate.update("UPDATE m_gl_account SET detail_statement_type = 'HOI060' WHERE id = ?", accounts.get("1130").getId());
        assertThat(detailService.view(period.getId()).notices()).anySatisfy(i -> {
            assertThat(i.code()).isEqualTo("DETAIL_NOT_APPLICABLE");
            assertThat(i.message()).contains("HOI060", "1130", "300000");
        });

        DetailRowView row = form(view, "HOI141").sections().get(0).rows().get(0);
        // 古い画面の version では消せず、行は残る
        assertThatThrownBy(() -> detailService.deleteRow(period.getId(), row.id(), row.version() + 1))
                .hasMessageContaining("optimisticLock");
        assertThat(form(detailService.view(period.getId()), "HOI141").sections().get(0).rows()).hasSize(1);
        detailService.deleteRow(period.getId(), row.id(), row.version());
        assertThat(form(detailService.view(period.getId()), "HOI141").sections().get(0).rows()).isEmpty();
        assertThat(jdbcTemplate.queryForObject("SELECT deleted_flag FROM t_gl_etax_form_row WHERE id = ?", Integer.class, row.id()))
                .isEqualTo(1);
    }

    @Test
    void 長い摘要の還付金は後の仕訳があっても書き相手が変わった補いと対象の無い科目は知らせる() {
        String memo = "令和７年度消費税及び地方消費税の確定申告に係る中間納付分の還付金の入金";
        jdbcTemplate.update("UPDATE m_gl_account SET detail_statement_type = 'HOI160-1' WHERE id = ?", accounts.get("4220").getId());
        misc("2026-08-31", memo, "50000");
        misc("2026-09-30", "端数の調整", "30000");
        DetailFormView form = form(detailService.view(period.getId()), "HOI160");
        assertThat(form.issues()).isEmpty();
        assertThat(form.sections().get(0).rows()).filteredOn(r -> "LISTED".equals(r.status())).singleElement()
                .satisfies(r -> assertThat(r.amount()).isEqualTo("80000"));
        assertThat(form.notices()).singleElement().satisfies(n -> {
            assertThat(n.code()).isEqualTo("DETAIL_MEMO_DROPPED");
            assertThat(n.message()).contains(memo);
        });

        detailService.saveRow(period.getId(), request("HOI160", "16-1", "4220|N:昔の架空税務署", Map.of(3, "雑収入")));
        DetailFormView stale = form(detailService.view(period.getId()), "HOI160");
        assertThat(stale.notices()).extracting(n -> n.code()).contains("DETAIL_INPUT_UNUSED");
        DetailRowView unused = stale.sections().get(0).rows().stream().filter(r -> "UNUSED".equals(r.status())).findFirst().orElseThrow();
        detailService.deleteRow(period.getId(), unused.id(), unused.version());
        assertThat(form(detailService.view(period.getId()), "HOI160").notices()).extracting(n -> n.code())
                .containsExactly("DETAIL_MEMO_DROPPED");

        jdbcTemplate.update("UPDATE m_gl_account SET detail_statement_type = NULL WHERE id = ?", accounts.get("1130").getId());
        assertThat(detailService.view(period.getId()).notices()).anySatisfy(n -> {
            assertThat(n.code()).isEqualTo("DETAIL_TYPE_MISSING");
            assertThat(n.message()).contains("HOI030", "1130", "300000");
        });
    }

    @Test
    void 種類が違う同じ番号の相手は分け固定資産の名前は相手先にしない() {
        jdbcTemplate.update("UPDATE m_gl_account SET detail_statement_type = 'HOI160-2' WHERE id = ?", accounts.get("7320").getId());
        jdbcTemplate.update("UPDATE m_gl_account SET detail_statement_type = 'HOI160-1' WHERE id = ?", accounts.get("7210").getId());
        post("NORMAL", "2026-08-31", sub(ln("DEBIT", "1130", "600000", null), "PARTNER", 3L, "架空商事"),
                ln("CREDIT", "4110", "600000", "OUT_OF_SCOPE"));
        post("NORMAL", "2026-09-30", sub(ln("DEBIT", "1130", "700000", null), "FIXED_ASSET", 3L, "開発用サーバー"),
                sub(ln("CREDIT", "7210", "700000", "OUT_OF_SCOPE"), "FIXED_ASSET", 3L, "開発用サーバー"));
        post("NORMAL", "2026-10-31", sub(ln("DEBIT", "7320", "200000", "OUT_OF_SCOPE"), "FIXED_ASSET", 4L, "検証用端末"),
                ln("CREDIT", "1120", "200000", null));
        DetailView view = detailService.view(period.getId());
        assertThat(form(view, "HOI030").sections().get(0).rows()).filteredOn(r -> r.values().contains("架空商事")).singleElement()
                .satisfies(r -> assertThat(r.amount()).isEqualTo("600000"));
        assertThat(form(view, "HOI030").issues()).extracting(i -> i.code()).containsExactly("DETAIL_NAME_MISSING");
        assertThat(form(view, "HOI160").sections()).flatExtracting(s -> s.rows())
                .allSatisfy(r -> assertThat(r.values()).doesNotContain("開発用サーバー", "検証用端末"));
        // 除却には相手がいないため止めないが、売却の買主の漏れに気付けるよう知らせる
        assertThat(form(view, "HOI160").issues()).isEmpty();
        assertThat(form(view, "HOI160").notices()).extracting(i -> i.code()).containsOnly("DETAIL_BLANK").isNotEmpty();

        // 科目の補助の種類が固定資産でも、人が入れた買主の名前は残す
        post("NORMAL", "2026-11-30", ln("DEBIT", "1120", "300000", null),
                sub(ln("CREDIT", "7210", "300000", "OUT_OF_SCOPE"), null, null, "架空の買主"));
        assertThat(form(detailService.view(period.getId()), "HOI160").sections().get(0).rows())
                .anySatisfy(r -> assertThat(r.values()).contains("架空の買主", "300000"));
    }

    @Test
    void 初期値を消すと戻らず変えていない列は帳簿の値のまま動き前の期の摘要は写さない() {
        jdbcTemplate.update("INSERT INTO m_bp_company (id, legal_name, entity_type, invoice_registration_number, corporate_number, address) "
                + "VALUES (98701, '架空協力', '法人', 'T1234567890123', '1234567890123', '架空県架空市1')");
        jdbcTemplate.update("UPDATE m_gl_account SET detail_statement_type = 'HOI160-1' WHERE id = ?", accounts.get("4220").getId());
        post("NORMAL", "2026-08-31", ln("DEBIT", "6120", "600000", "OUT_OF_SCOPE"),
                sub(ln("CREDIT", "2110", "600000", null), "PARTNER", 98701L, "架空協力"));
        DetailRowView bp = form(detailService.view(period.getId()), "HOI090").sections().get(0).rows().get(0);
        assertThat(bp.values()).contains("T1234567890123".substring(1)).doesNotContain("架空県架空市1");
        var columns = form(detailService.view(period.getId()), "HOI090").sections().get(0).columns();
        Map<Integer, String> all = new java.util.HashMap<>();
        int reg = -1;
        for (int i = 0; i < columns.size(); i++) {
            all.put(columns.get(i).no(), bp.values().get(i));
            reg = "登録番号".equals(columns.get(i).name()) ? columns.get(i).no() : reg;
        }
        all.put(reg, "");
        detailService.saveRow(period.getId(), request("HOI090", "9-1", bp.sourceKey(), all));
        assertThat(jdbcTemplate.queryForObject("SELECT values_json FROM t_gl_etax_form_row WHERE period_id = ?", String.class,
                period.getId())).isEqualTo("{\"" + reg + "\":\"\"}");
        DetailRowView cleared = form(detailService.view(period.getId()), "HOI090").sections().get(0).rows().get(0);
        assertThat(cleared.values()).contains("1234567890123");
        int corp = columns.stream().map(c -> c.name()).toList().indexOf("法人番号");
        assertThat(cleared.values().get(corp)).isEqualTo("1234567890123");

        misc("2026-08-31", "今の期の内容", "150000");
        DetailRowView income = form(detailService.view(period.getId()), "HOI160").sections().get(0).rows().get(0);
        detailService.saveRow(period.getId(), request("HOI160", "16-1", income.sourceKey(),
                Map.of(4, "前の期の還付金", 8, "架空県架空市2")));
        Long next = jdbcTemplate.queryForObject("SELECT id FROM t_gl_period WHERE legal_entity_id = ? AND period_number = 2",
                Long.class, ENTITY);
        detailService.copyPrevious(next);
        assertThat(jdbcTemplate.queryForObject("SELECT values_json FROM t_gl_etax_form_row WHERE period_id = ? AND form_code = 'HOI160'",
                String.class, next)).contains("架空県架空市2").doesNotContain("還付");
    }

    @Test
    void 作らない様式に当たる科目は名前が長くても知らせ似た名前の別の科目は知らせない() {
        Long id = accounts.get("1130").getId();
        jdbcTemplate.update("UPDATE m_gl_account SET detail_statement_type = NULL, etax_account_code = NULL WHERE id = ?", id);
        for (Map.Entry<String, Boolean> e : Map.of("投資有価証券", true, "関係会社株式", true, "営業外受取手形", true,
                "株式交付費", false, "建物附属設備", false).entrySet()) {
            jdbcTemplate.update("UPDATE m_gl_account SET name = ? WHERE id = ?", e.getKey(), id);
            assertThat(detailService.view(period.getId()).notices().stream().filter(n -> "DETAIL_NOT_APPLICABLE".equals(n.code()))
                    .count()).as(e.getKey()).isEqualTo(e.getValue() ? 1 : 0);
        }
    }

    private static LineRequest sub(LineRequest l, String type, Long id, String name) {
        l.setSubledgerType(type);
        l.setSubledgerId(id);
        l.setSubledgerName(name);
        return l;
    }

    private void misc(String date, String summary, String amount) {
        DraftSaveRequest r = new DraftSaveRequest();
        r.setLegalEntityId(ENTITY);
        r.setTransactionDate(LocalDate.parse(date));
        r.setEntryType("NORMAL");
        r.setSummary(summary);
        LineRequest income = ln("CREDIT", "4220", amount, "OUT_OF_SCOPE");
        income.setSubledgerName("架空税務署");
        r.setLines(List.of(ln("DEBIT", "1120", amount, null), income));
        entryService.postDirect(r);
    }

    @Test
    void 様式に無い区分や決まりに無い行は断り別テナントからは見えない() {
        for (DetailRowRequest r : List.of(request("HOI999", "1", null, Map.of()), request("HOI010", "3", null, Map.of()),
                request("HOI010", "1", null, Map.of()), request("HOI090", "9-2", "x", Map.of()),
                request("HOI141", "14-3", "x", Map.of()), request("HOI141", "14-1", HoiBuilder.PAYROLL_KEY, Map.of()),
                request("HOI110", "11", "x", Map.of(3, "あ".repeat(501))))) {
            assertThatThrownBy(() -> detailService.saveRow(period.getId(), r)).hasMessageContaining("error.gl.etax.rowInvalid");
        }
        DetailRowRequest route = request("HOI030", "3", "x", Map.of());
        route.setRoute("9-2");
        assertThatThrownBy(() -> detailService.saveRow(period.getId(), route)).hasMessageContaining("error.gl.etax.rowInvalid");
        detailService.saveRow(period.getId(), request("HOI141", "14-1", null, Map.of(5, "架空太郎")));
        Long id = jdbcTemplate.queryForObject("SELECT id FROM t_gl_etax_form_row WHERE period_id = ?", Long.class, period.getId());
        loginAs("管理者", "other");
        assertThatThrownBy(() -> detailService.view(period.getId())).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> detailService.deleteRow(period.getId(), id, null)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> detailService.export(period.getId(), "ALL")).isInstanceOf(BusinessException.class);
    }

    private static DetailFormView form(DetailView view, String code) {
        return view.forms().stream().filter(f -> f.code().equals(code)).findFirst().orElseThrow();
    }

    private static DetailRowRequest request(String form, String section, String key, Map<Integer, String> values) {
        DetailRowRequest r = new DetailRowRequest();
        r.setFormCode(form);
        r.setSectionCode(section);
        r.setSourceKey(key);
        r.setValues(values);
        return r;
    }

    // ---- 部品 ----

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
