package com.ses.service.gl.eltax;

import com.ses.config.LoginUser;
import com.ses.config.gl.GeneralLedgerProperties;
import com.ses.config.gl.GeneralLedgerSwitchFilter;
import com.ses.dto.gl.GlEtaxDtos.LocalTaxView;
import com.ses.dto.gl.GlFoundationDtos.AccountView;
import com.ses.dto.gl.GlFoundationDtos.PeriodSaveRequest;
import com.ses.dto.gl.GlFoundationDtos.SettingSaveRequest;
import com.ses.dto.gl.GlJournalDtos.DraftSaveRequest;
import com.ses.dto.gl.GlJournalDtos.LineRequest;
import com.ses.entity.SysUser;
import com.ses.entity.gl.GlFixedAsset;
import com.ses.entity.gl.GlPeriod;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.gl.GlEntryService;
import com.ses.service.gl.GlFoundationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 法人住民税・事業税の入力用一覧と償却資産申告の12月通知（AC-16 #1580）。会社・金額は全て架空。 */
@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "app.general-ledger.enabled=true")
@Sql(scripts = "/sql/permission-group-seed-h2.sql")
@Transactional
class GlEltaxH2Test {

    private static final Long ENTITY = 9601L;

    @Autowired private GlFoundationService foundationService;
    @Autowired private GlEntryService entryService;
    @Autowired private GlEltaxLocalTaxService localTaxService;
    @Autowired private GlEltaxAssetNotificationService notificationService;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private com.ses.service.SystemConfigService systemConfigService;

    private GlPeriod period;
    private Map<String, AccountView> accounts;

    @BeforeEach
    void setup() {
        loginAs("管理者", "default");
        jdbcTemplate.update("INSERT INTO m_organization_unit (legal_entity_id, code, name, type, valid_from, status, deleted_flag) "
                + "VALUES (?, ?, ?, '事業部', '2020-01-01', '有効', 0)", ENTITY, "GL-" + ENTITY, "架空地方税");
        jdbcTemplate.update("INSERT INTO m_organization_unit (legal_entity_id, code, name, type, valid_from, valid_to, status, deleted_flag) "
                + "VALUES (?, ?, ?, '支店', '2026-10-01', NULL, '有効', 0)", ENTITY, "GL-" + ENTITY + "-B", "架空支店");
        SettingSaveRequest s = new SettingSaveRequest();
        s.setLegalEntityId(ENTITY);
        s.setEffectiveFrom(LocalDate.of(2026, 4, 1));
        s.setBookkeepingStartDate(LocalDate.of(2026, 4, 1));
        s.setTaxPayerType("TAXABLE");
        s.setTaxAccountingMethod("EXCLUSIVE");
        s.setTaxCalculationMethod("GENERAL");
        s.setTaxRoundingMode("DOWN");
        s.setOutsourcingDisplaySection("COST_OF_SALES");
        s.setNormalBusinessCycleMonths(2);
        foundationService.saveSetting(s);
        foundationService.initializeDefaultAccounts(ENTITY);
        accounts = foundationService.listAccounts(ENTITY, true).stream()
                .collect(Collectors.toMap(AccountView::getCode, a -> a));
        PeriodSaveRequest r = new PeriodSaveRequest();
        r.setLegalEntityId(ENTITY);
        r.setPeriodNumber(1);
        r.setName("第1期");
        r.setStartDate(LocalDate.of(2026, 4, 1));
        r.setEndDate(LocalDate.of(2027, 3, 31));
        period = foundationService.createPeriod(r);
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void 一覧の期間と資本金と従業者数が台帳と一致し所得と税額は空欄() {
        post("OPENING", "2026-04-01", ln("DEBIT", "1120", "1500000"), ln("CREDIT", "3110", "1000000"),
                ln("CREDIT", "3120", "500000"));
        jdbcTemplate.update("INSERT INTO t_issuer_profile (legal_entity_id, legal_name, postal_code, address_line1, "
                        + "registration_number) VALUES (?, ?, ?, ?, ?)",
                ENTITY, "架空地方税株式会社", "100-0001", "架空都架空区1-2-3", "T1234567890123");
        engineer(960101L, "正社員", "2026-04-01", null);
        engineer(960102L, "契約社員", "2026-04-01", "2027-06-30");
        engineer(960103L, "正社員", "2026-04-01", "2027-03-31");
        engineer(960104L, "BP", "2026-04-01", null);
        engineer(960105L, "正社員", "2027-04-01", null);

        LocalTaxView v = localTaxService.localTax(ENTITY, period.getId());
        assertThat(v.companyName()).isEqualTo("架空地方税株式会社");
        assertThat(v.corporateNumber()).isEqualTo("1234567890123");
        assertThat(v.periodStart()).isEqualTo(LocalDate.of(2026, 4, 1));
        assertThat(v.periodEnd()).isEqualTo(LocalDate.of(2027, 3, 31));
        assertThat(v.months()).isEqualTo(12);
        assertThat(v.capitalAmount()).isEqualByComparingTo("1000000");
        assertThat(v.capitalEtcAmount()).isEqualByComparingTo("1500000");
        // 期末日（2027-03-31）在籍の自社雇用者は2人（退社日=期末日・BP・期末後登録を除く）
        assertThat(v.employeeCountAtPeriodEnd()).isEqualTo(2);
        assertThat(v.incomeAmount()).isNull();
        assertThat(v.taxAmount()).isNull();
        assertThat(v.offices()).hasSize(2);
        assertThat(v.offices().get(0).address()).contains("架空都架空区1-2-3");
        assertThat(v.offices().get(0).months()).isEqualTo(12);
        assertThat(v.offices().get(1).name()).isEqualTo("架空支店");
        assertThat(v.offices().get(1).address()).isNull();
        assertThat(v.offices().get(1).months()).isEqualTo(6);
        assertThat(v.notes()).isNotEmpty();

        var pdf = localTaxService.localTaxPdf(ENTITY, period.getId());
        assertThat(pdf.fileName()).endsWith(".pdf");
        assertThat(new String(pdf.content(), 0, 4, java.nio.charset.StandardCharsets.US_ASCII)).isEqualTo("%PDF");
    }

    @Test
    void 事業年度の月数は切り上げ事業所の保有月数は均等割の切り捨てで数える() {
        // 徳島県の公式例: 11月10日設立・3月31日決算は均等割4か月、法人事業税5か月
        assertThat(GlEltaxLocalTaxService.monthsCeil(
                LocalDate.of(2026, 11, 10), LocalDate.of(2027, 3, 31))).isEqualTo(5);
        assertThat(GlEltaxLocalTaxService.monthsFloor(
                LocalDate.of(2026, 11, 10), LocalDate.of(2027, 3, 31))).isEqualTo(4);
        // 北海道の公式例: 1月10日設立・3月31日決算の均等割は2か月、3月10日設立は1か月
        assertThat(GlEltaxLocalTaxService.monthsFloor(
                LocalDate.of(2027, 1, 10), LocalDate.of(2027, 3, 31))).isEqualTo(2);
        assertThat(GlEltaxLocalTaxService.monthsFloor(
                LocalDate.of(2027, 3, 10), LocalDate.of(2027, 3, 31))).isEqualTo(1);
        // 通常の1年・期中開設の支店（10月15日〜3月31日は均等割5か月）
        assertThat(GlEltaxLocalTaxService.monthsCeil(
                LocalDate.of(2026, 4, 1), LocalDate.of(2027, 3, 31))).isEqualTo(12);
        assertThat(GlEltaxLocalTaxService.monthsFloor(
                LocalDate.of(2026, 4, 1), LocalDate.of(2027, 3, 31))).isEqualTo(12);
        assertThat(GlEltaxLocalTaxService.monthsFloor(
                LocalDate.of(2026, 10, 15), LocalDate.of(2027, 3, 31))).isEqualTo(5);
        assertThat(GlEltaxLocalTaxService.monthsCeil(
                LocalDate.of(2026, 10, 15), LocalDate.of(2027, 3, 31))).isEqualTo(6);
        // 応当日が無い月は月末日にちょうど満了する（端数を足して多算しない）
        assertThat(GlEltaxLocalTaxService.monthsCeil(
                LocalDate.of(2026, 1, 31), LocalDate.of(2026, 2, 28))).isEqualTo(1);
        assertThat(GlEltaxLocalTaxService.monthsCeil(
                LocalDate.of(2026, 8, 31), LocalDate.of(2027, 2, 28))).isEqualTo(6);
        assertThat(GlEltaxLocalTaxService.monthsCeil(
                LocalDate.of(2024, 2, 29), LocalDate.of(2025, 2, 28))).isEqualTo(12);
        assertThat(GlEltaxLocalTaxService.monthsCeil(
                LocalDate.of(2026, 3, 31), LocalDate.of(2026, 4, 30))).isEqualTo(1);
        // 月末始期でも応当日がある月はその前日に満了し、月末日まで届けば端数を切り上げる
        assertThat(GlEltaxLocalTaxService.monthsCeil(
                LocalDate.of(2026, 1, 31), LocalDate.of(2026, 3, 31))).isEqualTo(3);
        assertThat(GlEltaxLocalTaxService.monthsCeil(
                LocalDate.of(2026, 8, 31), LocalDate.of(2027, 3, 31))).isEqualTo(8);
        assertThat(GlEltaxLocalTaxService.monthsCeil(
                LocalDate.of(2026, 10, 31), LocalDate.of(2027, 3, 31))).isEqualTo(6);
        // 30日始まり: 応当日が無い2月は月末満了、応当日がある月は前日満了で切り上げ
        assertThat(GlEltaxLocalTaxService.monthsCeil(
                LocalDate.of(2026, 10, 30), LocalDate.of(2027, 3, 31))).isEqualTo(6);
        assertThat(GlEltaxLocalTaxService.monthsCeil(
                LocalDate.of(2026, 1, 30), LocalDate.of(2026, 2, 28))).isEqualTo(1);
        assertThat(GlEltaxLocalTaxService.monthsCeil(
                LocalDate.of(2026, 1, 30), LocalDate.of(2026, 3, 29))).isEqualTo(2);
        assertThat(GlEltaxLocalTaxService.monthsCeil(
                LocalDate.of(2026, 1, 30), LocalDate.of(2026, 3, 30))).isEqualTo(3);
        // 均等割の切り捨ては月末始期でも満了した月数だけ（切り上げと1か月ずれる）
        assertThat(GlEltaxLocalTaxService.monthsFloor(
                LocalDate.of(2026, 1, 31), LocalDate.of(2026, 3, 31))).isEqualTo(2);
        assertThat(GlEltaxLocalTaxService.monthsFloor(
                LocalDate.of(2026, 8, 31), LocalDate.of(2027, 3, 31))).isEqualTo(7);
        assertThat(GlEltaxLocalTaxService.monthsFloor(
                LocalDate.of(2026, 10, 31), LocalDate.of(2027, 3, 31))).isEqualTo(5);
        assertThat(GlEltaxLocalTaxService.monthsFloor(
                LocalDate.of(2026, 8, 31), LocalDate.of(2027, 2, 28))).isEqualTo(6);
        // 月末でない応当日を過ぎれば切り上げる
        assertThat(GlEltaxLocalTaxService.monthsCeil(
                LocalDate.of(2026, 1, 15), LocalDate.of(2026, 2, 15))).isEqualTo(2);
        assertThat(GlEltaxLocalTaxService.monthsCeil(
                LocalDate.of(2026, 1, 15), LocalDate.of(2026, 2, 14))).isEqualTo(1);
    }

    @Test
    void 資本金は名称だけ合う別科目よりコード3110の科目を先に拾う() {
        var byName = new com.ses.entity.gl.GlAccount();
        byName.setId(1L);
        byName.setCode("3199");
        byName.setName("資本金");
        var byCode = new com.ses.entity.gl.GlAccount();
        byCode.setId(2L);
        byCode.setCode("3110");
        byCode.setName("資本金（旧）");
        var balances = Map.of(1L, new BigDecimal("111"), 2L, new BigDecimal("222"));
        assertThat(GlEltaxLocalTaxService.balanceOf(List.of(byName, byCode), balances, "3110", "資本金"))
                .isEqualByComparingTo("222");
        assertThat(GlEltaxLocalTaxService.balanceOf(List.of(byName), balances, "3110", "資本金"))
                .isEqualByComparingTo("111");
        // 同じコード・同じ名称の科目が複数あれば合算する（先頭だけ拾わない）
        var byCode2 = new com.ses.entity.gl.GlAccount();
        byCode2.setId(3L);
        byCode2.setCode("3110");
        byCode2.setName("資本金（別）");
        var byName2 = new com.ses.entity.gl.GlAccount();
        byName2.setId(4L);
        byName2.setCode("3198");
        byName2.setName("資本金");
        var multi = Map.of(1L, new BigDecimal("111"), 2L, new BigDecimal("222"),
                3L, new BigDecimal("333"), 4L, new BigDecimal("444"));
        assertThat(GlEltaxLocalTaxService.balanceOf(
                List.of(byName, byCode, byCode2, byName2), multi, "3110", "資本金"))
                .isEqualByComparingTo("555");
        assertThat(GlEltaxLocalTaxService.balanceOf(
                List.of(byName, byName2), multi, "3110", "資本金"))
                .isEqualByComparingTo("555");
        // 該当科目に残高が無ければ0円ではなく null
        assertThat(GlEltaxLocalTaxService.balanceOf(List.of(byCode), Map.of(), "3110", "資本金"))
                .isNull();
    }

    @Test
    void 本社組織があるときは発行者行を重ねず住所を補い支店の注記を出す() {
        jdbcTemplate.update("INSERT INTO t_issuer_profile (legal_entity_id, legal_name, postal_code, address_line1, "
                        + "registration_number) VALUES (?, ?, ?, ?, ?)",
                ENTITY, "架空地方税株式会社", "100-0001", "架空都架空区1-2-3", "T1234567890123");
        jdbcTemplate.update("INSERT INTO m_organization_unit (legal_entity_id, code, name, type, valid_from, status, deleted_flag) "
                + "VALUES (?, ?, ?, '本社', '2026-04-01', '有効', 0)", ENTITY, "GL-" + ENTITY + "-H", "架空本社");
        LocalTaxView v = localTaxService.localTax(ENTITY, period.getId());
        // 本社＋支店の2件（発行者の主たる事業所行は重ねない）
        assertThat(v.offices()).hasSize(2);
        assertThat(v.offices().get(0).name()).isEqualTo("架空本社");
        assertThat(v.offices().get(0).address()).contains("架空都架空区1-2-3");
        assertThat(v.offices().get(0).months()).isEqualTo(12);
        assertThat(v.notes()).anyMatch(n -> n.contains("支店・営業所などの事業所を登録できない"));
    }

    @Test
    void 会社名が分からないとき注記へ字面のnullを出さない() throws Exception {
        jdbcTemplate.update("UPDATE m_organization_unit SET name = '' WHERE legal_entity_id = ?", ENTITY);
        jdbcTemplate.update("INSERT INTO t_issuer_profile (legal_entity_id, legal_name, address_line1) "
                + "VALUES (?, '', '')", ENTITY);
        jdbcTemplate.update("UPDATE m_system_config SET config_value = '' WHERE config_key = 'company.name'");
        invalidateConfigCache();
        LocalTaxView v;
        try {
            v = localTaxService.localTax(ENTITY, period.getId());
        } finally {
            // ロールバック後のDBから読み直させる（テスト値をキャッシュに残さない）
            invalidateConfigCache();
        }
        assertThat(v.companyName()).isNull();
        assertThat(v.notes()).noneMatch(n -> n.contains("null"));
    }

    private void invalidateConfigCache() throws Exception {
        Object target = org.springframework.test.util.AopTestUtils
                .getUltimateTargetObject(systemConfigService);
        var cacheField = target.getClass().getDeclaredField("cache");
        cacheField.setAccessible(true);
        ((java.util.Map<?, ?>) cacheField.get(target)).clear();
        var loadedField = target.getClass().getDeclaredField("loaded");
        loadedField.setAccessible(true);
        loadedField.setBoolean(target, false);
    }

    @Test
    void 有効期間外の発行者プロフィールは使わずlegacy設定へ落とす() throws Exception {
        jdbcTemplate.update("INSERT INTO t_issuer_profile (legal_entity_id, legal_name, address_line1, "
                        + "registration_number, effective_to) VALUES (?, ?, ?, ?, '2020-01-01')",
                ENTITY, "期限切れ株式会社", "期限切れ住所", "T9999999999999");
        // legacy設定はキャッシュ経由で読むため、DBへ入れてキャッシュを失効する
        jdbcTemplate.update("INSERT INTO m_system_config (config_key, config_value, description) "
                + "VALUES (?, '架空レガシー住所', 'test')", "legal_entity." + ENTITY + ".address");
        jdbcTemplate.update("INSERT INTO m_system_config (config_key, config_value, description) "
                + "VALUES (?, 'T9234567890123', 'test')",
                "legal_entity." + ENTITY + ".invoice-registration-number");
        invalidateConfigCache();
        LocalTaxView v;
        try {
            v = localTaxService.localTax(ENTITY, period.getId());
        } finally {
            invalidateConfigCache();
        }
        assertThat(v.companyName()).isNotEqualTo("期限切れ株式会社");
        assertThat(v.corporateNumber()).isEqualTo("9234567890123");
        assertThat(v.offices()).isNotEmpty();
        assertThat(v.offices().get(0).address()).contains("架空レガシー住所");
        assertThat(v.offices().get(0).address()).doesNotContain("期限切れ住所");
    }

    @Test
    void 資本金の構成要素が無く雇用形態や登録日が不明な人は注記する() {
        post("OPENING", "2026-04-01", ln("DEBIT", "1120", "1000000"), ln("CREDIT", "3110", "1000000"));
        jdbcTemplate.update("INSERT INTO t_engineer (id, tenant_id, legal_entity_id, full_name, employment_type, "
                        + "created_at, resigned_at, deleted_flag) VALUES (?, 'default', ?, ?, '正社員', NULL, NULL, 0)",
                960112L, ENTITY, "架空要員960112");

        LocalTaxView v = localTaxService.localTax(ENTITY, period.getId());
        assertThat(v.capitalAmount()).isEqualByComparingTo("1000000");
        assertThat(v.capitalEtcAmount()).isEqualByComparingTo("1000000");
        assertThat(v.employeeCountAtPeriodEnd()).isEqualTo(1);
        assertThat(v.notes()).anyMatch(n -> n.contains("資本準備金・その他資本剰余金の一部"));
        assertThat(v.notes()).anyMatch(n -> n.contains("雇用形態が空の人"));
    }

    @Test
    void 一覧PDFは円未満の端数を切らず見出しを画面の言語で出す() throws Exception {
        // 仕訳金額は整数円のため通常は端数が出ないが、PDF側で黙って切り捨てないことを確かめる
        var view = new LocalTaxView(ENTITY, "架空地方税株式会社", "1234567890123",
                LocalDate.of(2026, 4, 1), LocalDate.of(2027, 3, 31), 12,
                new BigDecimal("1000000.5"), new BigDecimal("1000000.5"), 2,
                List.of(), null, null, List.of());
        var pdf = new GlEltaxLocalTaxPdf(
                new com.ses.common.util.PdfFontUtils(new com.ses.config.PdfProperties()));
        var previous = org.springframework.context.i18n.LocaleContextHolder.getLocale();
        try {
            org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.ENGLISH);
            var reader = new com.lowagie.text.pdf.PdfReader(pdf.build(view));
            try {
                String text = new com.lowagie.text.pdf.parser.PdfTextExtractor(reader).getTextFromPage(1);
                assertThat(text).contains("Local Tax Input List");
                assertThat(text).contains("Company name");
                assertThat(text).contains("1,000,000.5");
            } finally {
                reader.close();
            }
        } finally {
            org.springframework.context.i18n.LocaleContextHolder.setLocale(previous);
        }
    }

    @Test
    void 資本金の仕訳と登録番号が無ければ空欄と注記で返し他法人は断る() {
        LocalTaxView v = localTaxService.localTax(ENTITY, period.getId());
        assertThat(v.capitalAmount()).isNull();
        assertThat(v.capitalEtcAmount()).isNull();
        assertThat(v.corporateNumber()).isNull();
        assertThat(v.notes().size()).isGreaterThanOrEqualTo(3);
        assertThatThrownBy(() -> localTaxService.localTax(ENTITY + 1, period.getId()))
                .hasMessageContaining("LEGAL_ENTITY_MISMATCH");
        assertThatThrownBy(() -> localTaxService.localTax(ENTITY, null))
                .hasMessageContaining("error.gl.eltax.periodRequired");
    }

    @Test
    void 償却資産の判定表どおりに対象を分ける() {
        LocalDate asOf = LocalDate.of(2027, 1, 1);
        assertThat(GlDepreciableAssetEligibility.isReportable(asset("TANGIBLE", "NORMAL", "ACTIVE", null), asOf)).isTrue();
        assertThat(GlDepreciableAssetEligibility.isReportable(asset("TANGIBLE", "SME_IMMEDIATE", "FULLY_DEPRECIATED", null), asOf)).isTrue();
        assertThat(GlDepreciableAssetEligibility.isReportable(asset("TANGIBLE", "LUMP_SUM_3Y", "ACTIVE", null), asOf)).isFalse();
        assertThat(GlDepreciableAssetEligibility.isReportable(asset("TANGIBLE", "EXPENSE", "ACTIVE", null), asOf)).isFalse();
        assertThat(GlDepreciableAssetEligibility.isReportable(asset("INTANGIBLE", "NORMAL", "ACTIVE", null), asOf)).isFalse();
        assertThat(GlDepreciableAssetEligibility.isReportable(asset("DEFERRED", "DEFERRED_ARBITRARY", "ACTIVE", null), asOf)).isFalse();
        assertThat(GlDepreciableAssetEligibility.isReportable(asset("TANGIBLE", "NORMAL", "RETIRED", "2026-12-31"), asOf)).isFalse();
        assertThat(GlDepreciableAssetEligibility.isReportable(asset("TANGIBLE", "NORMAL", "SOLD", "2027-02-01"), asOf)).isTrue();
        GlFixedAsset future = asset("TANGIBLE", "NORMAL", "ACTIVE", null);
        future.setInServiceDate(LocalDate.of(2027, 1, 2));
        assertThat(GlDepreciableAssetEligibility.isReportable(future, asOf)).isFalse();

        // 一覧・CSVと同じ判定（GlEltaxAssetService.decision）: 上書きが最優先で、
        // 車両（種類5）は初期値対象外、少額特例は10万円未満が対象外。
        GlFixedAsset vehicle = asset("TANGIBLE", "NORMAL", "ACTIVE", null);
        vehicle.setEltDepreciableType(5);
        assertThat(GlDepreciableAssetEligibility.isReportable(vehicle, asOf)).isFalse();
        vehicle.setEltReportFlag(1);
        assertThat(GlDepreciableAssetEligibility.isReportable(vehicle, asOf)).isTrue();

        GlFixedAsset excludedByOverride = asset("TANGIBLE", "NORMAL", "ACTIVE", null);
        excludedByOverride.setEltReportFlag(0);
        assertThat(GlDepreciableAssetEligibility.isReportable(excludedByOverride, asOf)).isFalse();

        GlFixedAsset lumpByOverride = asset("TANGIBLE", "LUMP_SUM_3Y", "ACTIVE", null);
        lumpByOverride.setEltReportFlag(1);
        assertThat(GlDepreciableAssetEligibility.isReportable(lumpByOverride, asOf)).isTrue();

        GlFixedAsset smeUnder = asset("TANGIBLE", "SME_IMMEDIATE", "ACTIVE", null);
        smeUnder.setAcquisitionCost(new java.math.BigDecimal("99999"));
        assertThat(GlDepreciableAssetEligibility.isReportable(smeUnder, asOf)).isFalse();
        smeUnder.setAcquisitionCost(new java.math.BigDecimal("100000"));
        assertThat(GlDepreciableAssetEligibility.isReportable(smeUnder, asOf)).isTrue();

        // 上書きで対象でも、1月1日に持っていなければ対象外
        GlFixedAsset overrideFuture = asset("TANGIBLE", "NORMAL", "ACTIVE", null);
        overrideFuture.setEltReportFlag(1);
        overrideFuture.setInServiceDate(LocalDate.of(2027, 1, 2));
        assertThat(GlDepreciableAssetEligibility.isReportable(overrideFuture, asOf)).isFalse();
        assertThat(GlDepreciableAssetEligibility.isReportable(
                asset("TANGIBLE", "NORMAL", "RETIRED", "2027-01-01"), asOf)).isFalse();
    }

    @Test
    void 十二月通知は対象があるときだけ会計権限の人へ1回だけ送る() {
        user(960201L, "管理者");
        user(960202L, "マネージャー");
        user(960203L, "営業");
        // 対象法人の組織に所属するマネージャーだけが法人スコープ内に入る
        assignOrganization(960202L, ENTITY);
        assignGroup(960202L, 4L);
        // 他法人だけのマネージャー・所属の無いマネージャー・会計権限の無い
        // マネージャー（営業group）には、件数も含めて通知しない
        jdbcTemplate.update("INSERT INTO m_organization_unit (legal_entity_id, code, name, type, valid_from, status, deleted_flag) "
                + "VALUES (9602, 'GL-9602', '架空他法人', '事業部', '2020-01-01', '有効', 0)");
        user(960204L, "マネージャー");
        assignOrganization(960204L, 9602L);
        assignGroup(960204L, 4L);
        user(960205L, "マネージャー");
        assignGroup(960205L, 4L);
        user(960206L, "マネージャー");
        assignOrganization(960206L, ENTITY);
        assignGroup(960206L, 2L);
        // 対象なし（一括償却だけ）では通知しない
        fixedAsset("FA-1", "LUMP_SUM_3Y");
        assertThat(notify(2026)).isZero();
        assertThat(notificationCount()).isZero();

        fixedAsset("FA-2", "NORMAL");
        int recipients = notify(2026);
        // 宛先は管理者・マネージャーだけ（既存seedの管理者を含む）。営業には送らない
        assertThat(recipients).isGreaterThanOrEqualTo(2);
        assertThat(notificationCount()).isEqualTo(recipients);
        for (long excluded : new long[]{960203L, 960204L, 960205L, 960206L}) {
            assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM t_notification "
                    + "WHERE type = 'GL_ELTAX_ASSET_FILING' AND recipient_user_id = ?",
                    Integer.class, excluded)).as("recipient %s", excluded).isZero();
        }
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM t_notification "
                + "WHERE type = 'GL_ELTAX_ASSET_FILING' AND recipient_user_id = 960202", Integer.class))
                .isEqualTo(1);
        String message = jdbcTemplate.queryForObject(
                "SELECT message FROM t_notification WHERE type = 'GL_ELTAX_ASSET_FILING' LIMIT 1", String.class);
        // 2027-01-31 は日曜のため期限は翌営業日の2月1日（#1580）
        assertThat(message).contains("2027-02-01");
        // 題名・本文は生成時の言語で解決せず key 形式で保存する（表示時に訳す）
        assertThat(message).startsWith("[\"gl.eltax.notification.message\"");
        String title = jdbcTemplate.queryForObject(
                "SELECT title FROM t_notification WHERE type = 'GL_ELTAX_ASSET_FILING' LIMIT 1", String.class);
        assertThat(title).startsWith("[\"gl.eltax.notification.title\"");
        // 同じ年の再実行は dedupe で増えない
        assertThat(notify(2026)).isEqualTo(recipients);
        assertThat(notificationCount()).isEqualTo(recipients);
    }

    @Test
    void 申告期限は土日なら翌営業日へ繰り延べる() {
        assertThat(GlEltaxAssetNotificationService.filingDeadline(2026))
                .isEqualTo(LocalDate.of(2026, 2, 2));
        assertThat(GlEltaxAssetNotificationService.filingDeadline(2027))
                .isEqualTo(LocalDate.of(2027, 2, 1));
        assertThat(GlEltaxAssetNotificationService.filingDeadline(2028))
                .isEqualTo(LocalDate.of(2028, 1, 31));
    }

    @Test
    void スイッチOFFでは一覧APIの経路が404になる() throws Exception {
        GeneralLedgerProperties off = new GeneralLedgerProperties();
        off.setEnabled(false);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/general-ledger/eltax/local-tax");
        MockHttpServletResponse response = new MockHttpServletResponse();
        new GeneralLedgerSwitchFilter(off).doFilter(request, response, new MockFilterChain());
        assertThat(response.getStatus()).isEqualTo(404);
    }

    private int notify(int year) {
        return AccountingTenantContextHolder.runWithTenant("default",
                () -> notificationService.notifyForTenant("default", year));
    }

    private int notificationCount() {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE type = 'GL_ELTAX_ASSET_FILING'", Integer.class);
    }

    private void assignOrganization(Long userId, Long legalEntityId) {
        Long organizationId = jdbcTemplate.queryForObject(
                "SELECT MIN(id) FROM m_organization_unit WHERE legal_entity_id = ? AND deleted_flag = 0",
                Long.class, legalEntityId);
        jdbcTemplate.update("INSERT INTO t_user_organization (tenant_id, user_id, organization_id, "
                        + "primary_flag, valid_from, deleted_flag) VALUES ('default', ?, ?, 1, '2020-01-01', 0)",
                userId, organizationId);
    }

    private void assignGroup(Long userId, Long groupId) {
        jdbcTemplate.update("INSERT INTO t_user_permission_group (tenant_id, user_id, group_id, assigned_at, deleted_flag) "
                + "VALUES ('default', ?, ?, CURRENT_TIMESTAMP, 0)", userId, groupId);
    }

    private void user(Long id, String role) {
        jdbcTemplate.update("INSERT INTO sys_user (id, username, password, real_name, role, status, tenant_id, deleted_flag) "
                + "VALUES (?, ?, 'dummy', ?, ?, 1, 'default', 0)", id, "eltax" + id, "架空" + id, role);
    }

    private void fixedAsset(String code, String treatment) {
        jdbcTemplate.update("INSERT INTO t_fixed_asset (tenant_id, legal_entity_id, asset_code, name, asset_kind, "
                        + "asset_category, acquisition_date, in_service_date, acquisition_cost, account_id, "
                        + "expense_account_id, depreciation_treatment, depreciation_method, status, deleted_flag) "
                        + "VALUES ('default', ?, ?, '架空資産', 'TANGIBLE', 'TOOLS_EQUIPMENT', '2026-04-01', '2026-04-01', "
                        + "500000, ?, ?, ?, 'STRAIGHT_LINE', 'ACTIVE', 0)",
                ENTITY, code, accounts.get("1120").getId(), accounts.get("6120").getId(), treatment);
    }

    private static GlFixedAsset asset(String kind, String treatment, String status, String disposalDate) {
        GlFixedAsset a = new GlFixedAsset();
        a.setAssetKind(kind);
        a.setDepreciationTreatment(treatment);
        a.setStatus(status);
        a.setInServiceDate(LocalDate.of(2026, 4, 1));
        a.setAcquisitionCost(new java.math.BigDecimal("300000"));
        a.setDisposalDate(disposalDate == null ? null : LocalDate.parse(disposalDate));
        return a;
    }

    private void engineer(Long id, String employmentType, String createdAt, String resignedAt) {
        jdbcTemplate.update("INSERT INTO t_engineer (id, tenant_id, legal_entity_id, full_name, employment_type, "
                        + "created_at, resigned_at, deleted_flag) VALUES (?, 'default', ?, ?, ?, ?, ?, 0)",
                id, ENTITY, "架空要員" + id, employmentType,
                java.sql.Timestamp.valueOf(createdAt + " 00:00:00"),
                resignedAt == null ? null : java.sql.Date.valueOf(resignedAt));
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

    private LineRequest ln(String side, String code, String amount) {
        LineRequest l = new LineRequest();
        l.setSide(side);
        l.setAccountId(accounts.get(code).getId());
        l.setAmount(new BigDecimal(amount));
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
