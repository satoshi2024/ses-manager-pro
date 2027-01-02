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
import java.time.ZoneId;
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
        // 他の試験がcommitした月次締めの行が残る実行順でも、締め行の登録が一意制約に当たらないようにする。
        jdbcTemplate.update("DELETE FROM t_monthly_closing WHERE tenant_id = 'default'");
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

    /** #1675: 編集で表示順・有効/無効等の未送信項目を既定値へ戻さない。明示送信だけを反映する。 */
    @Test
    void issue1675_科目編集で表示順と無効状態が保持され明示送信だけ反映される() {
        foundationService.saveSetting(settingReq(ENTITY_A, "TAXABLE", "EXCLUSIVE"));
        foundationService.initializeDefaultAccounts(ENTITY_A);
        AccountView meeting = accountsByCode(ENTITY_A).get("6210");
        assertThat(meeting.getSortOrder()).isEqualTo(6210);

        // 編集画面と同じく表示順・有効/無効を送らず名称だけ変える
        AccountSaveRequest rename = toSaveReq(meeting, meeting.getCategory(), "会議費（改）");
        rename.setEnabled(null);
        rename.setSortOrder(null);
        rename.setSubledgerType(null);
        rename.setValidFrom(null);
        rename.setVersion(meeting.getVersion());
        AccountView renamed = foundationService.updateAccount(meeting.getId(), rename);
        assertThat(renamed.getSortOrder()).isEqualTo(6210);
        assertThat(renamed.getEnabled()).isEqualTo(1);
        assertThat(renamed.getSubledgerType()).isEqualTo(meeting.getSubledgerType());
        assertThat(renamed.getValidFrom()).isEqualTo(meeting.getValidFrom());

        // 明示送信（表示順0・無効0）は反映され、その後の未送信編集でも保持される
        AccountSaveRequest explicit = toSaveReq(renamed, renamed.getCategory(), renamed.getName());
        explicit.setSortOrder(0);
        explicit.setEnabled(0);
        AccountView disabled = foundationService.updateAccount(meeting.getId(), explicit);
        assertThat(disabled.getSortOrder()).isEqualTo(0);
        assertThat(disabled.getEnabled()).isEqualTo(0);
        AccountSaveRequest renameAgain = toSaveReq(disabled, disabled.getCategory(), "会議費（再）");
        renameAgain.setEnabled(null);
        renameAgain.setSortOrder(null);
        AccountView kept = foundationService.updateAccount(meeting.getId(), renameAgain);
        assertThat(kept.getSortOrder()).isEqualTo(0);
        assertThat(kept.getEnabled()).isEqualTo(0);

        // 古い version での更新は409
        AccountSaveRequest stale = toSaveReq(kept, kept.getCategory(), "会議費（古）");
        stale.setVersion(kept.getVersion() - 1);
        assertThatThrownBy(() -> foundationService.updateAccount(meeting.getId(), stale))
                .isInstanceOf(BusinessException.class);

        // 新規科目の表示順未送信はコード数値が既定になり先頭へ出ない
        AccountSaveRequest create = new AccountSaveRequest();
        create.setLegalEntityId(ENTITY_A);
        create.setCode("6290");
        create.setName("雑費（追加）");
        create.setCategory("EXPENSE");
        create.setDisplaySection("SGA");
        create.setNormalBalance("DEBIT");
        // 科目区分に合わない表示区分は、決算書の別の場所へ載るため断る（#1852）
        create.setDisplaySection("CURRENT_ASSET");
        assertThatThrownBy(() -> foundationService.createAccount(create))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getMessageKey()).isEqualTo("error.gl.account.sectionCategoryMismatch"));
        create.setDisplaySection("SGA");
        AccountView created = foundationService.createAccount(create);
        assertThat(created.getSortOrder()).isEqualTo(6290);
        assertThat(created.getEnabled()).isEqualTo(1);
        assertThat(created.getSubledgerType()).isEqualTo("NONE");

        // 会計設定も未送信の任意項目は既存値を保持する
        SettingSaveRequest setting = settingReq(ENTITY_A, "TAXABLE", "EXCLUSIVE");
        setting.setSmallAmountExceptionEnabled(0);
        setting.setDepreciationPostingFrequency("MONTHLY");
        setting.setOutsourcingDisplaySection("SGA");
        setting.setNormalBusinessCycleMonths(1);
        foundationService.saveSetting(setting);
        SettingSaveRequest partial = settingReq(ENTITY_A, "TAXABLE", "EXCLUSIVE");
        partial.setNormalBusinessCycleMonths(null);
        var saved = foundationService.saveSetting(partial);
        assertThat(saved.getSmallAmountExceptionEnabled()).isEqualTo(0);
        assertThat(saved.getDepreciationPostingFrequency()).isEqualTo("MONTHLY");
        assertThat(saved.getOutsourcingDisplaySection()).isEqualTo("SGA");
        assertThat(saved.getNormalBusinessCycleMonths()).isEqualTo(1);
    }

    /** 低3: 修正前の編集で表示順0になった科目を、編集画面の表示順・有効欄で直せる。 */
    @Test
    void reviewC_表示順0の残留科目を明示送信で直せて無効も戻せる() {
        foundationService.saveSetting(settingReq(ENTITY_A, "TAXABLE", "EXCLUSIVE"));
        foundationService.initializeDefaultAccounts(ENTITY_A);
        AccountView meeting = accountsByCode(ENTITY_A).get("6210");

        // 修正前の編集で起きた状態（表示順0・無効）を再現する
        AccountSaveRequest broken = toSaveReq(meeting, meeting.getCategory(), meeting.getName());
        broken.setSortOrder(0);
        broken.setEnabled(0);
        AccountView zero = foundationService.updateAccount(meeting.getId(), broken);
        assertThat(zero.getSortOrder()).isZero();
        assertThat(foundationService.listAccounts(ENTITY_A, true).get(0).getCode()).isEqualTo("6210");

        // 編集画面で表示順と有効を直して保存する
        AccountSaveRequest fix = toSaveReq(zero, zero.getCategory(), zero.getName());
        fix.setSortOrder(6210);
        fix.setEnabled(1);
        fix.setVersion(zero.getVersion());
        AccountView fixed = foundationService.updateAccount(meeting.getId(), fix);
        assertThat(fixed.getSortOrder()).isEqualTo(6210);
        assertThat(fixed.getEnabled()).isEqualTo(1);
        assertThat(foundationService.listAccounts(ENTITY_A, true).get(0).getCode()).isNotEqualTo("6210");

        // 負の表示順と0/1以外の有効値は断る
        AccountSaveRequest negative = toSaveReq(fixed, fixed.getCategory(), fixed.getName());
        negative.setSortOrder(-1);
        assertThatThrownBy(() -> foundationService.updateAccount(meeting.getId(), negative))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(400);
                    assertThat(e.getMessageKey()).isEqualTo("error.gl.validation.sortOrderRange");
                });
        AccountSaveRequest badEnabled = toSaveReq(fixed, fixed.getCategory(), fixed.getName());
        badEnabled.setEnabled(2);
        assertThatThrownBy(() -> foundationService.updateAccount(meeting.getId(), badEnabled))
                .isInstanceOfSatisfying(BusinessException.class, e ->
                        assertThat(e.getMessageKey()).isEqualTo("error.gl.validation.enabledRange"));
    }

    /** 低4: 適用開始日を別の既存設定の日付へ変えた場合は重複案内、本当の競合だけ楽観ロック。 */
    @Test
    void reviewC_設定の適用開始日重複と更新競合を区別する() {
        var first = foundationService.saveSetting(settingReq(ENTITY_A, "TAXABLE", "EXCLUSIVE"));

        // 未登録の日付へ変えると新しい設定ができ、元の設定は残る
        SettingSaveRequest secondReq = settingReq(ENTITY_A, "TAXABLE", "EXCLUSIVE");
        secondReq.setId(first.getId());
        secondReq.setVersion(first.getVersion());
        secondReq.setEffectiveFrom(LocalDate.of(2026, 1, 1));
        secondReq.setBookkeepingStartDate(LocalDate.of(2026, 1, 1));
        var createdSecond = foundationService.saveSetting(secondReq);
        assertThat(createdSecond.getId()).isNotEqualTo(first.getId());
        assertThat(foundationService.listSettings(ENTITY_A)).hasSize(2);
        // 画面が一覧から得るのと同じく、DB上の version を読み直して使う
        var firstSaved = foundationService.listSettings(ENTITY_A).stream()
                .filter(s -> s.getId().equals(first.getId())).findFirst().orElseThrow();
        var second = foundationService.listSettings(ENTITY_A).stream()
                .filter(s -> s.getId().equals(createdSecond.getId())).findFirst().orElseThrow();

        // 開いた設定（first）の適用開始日を別設定（second）の日付へ変える。
        // version が偶然一致しても別設定を上書きせず、重複として案内する。
        SettingSaveRequest collide = settingReq(ENTITY_A, "TAXABLE", "EXCLUSIVE");
        collide.setId(first.getId());
        collide.setVersion(second.getVersion());
        collide.setEffectiveFrom(LocalDate.of(2026, 1, 1));
        collide.setBookkeepingStartDate(LocalDate.of(2026, 1, 1));
        collide.setTaxRoundingMode("HALF_UP");
        assertThatThrownBy(() -> foundationService.saveSetting(collide))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(409);
                    assertThat(e.getMessageKey()).isEqualTo("error.gl.setting.duplicateEffectiveFrom");
                });
        assertThat(foundationService.listSettings(ENTITY_A))
                .filteredOn(s -> s.getId().equals(second.getId()))
                .singleElement()
                .extracting(s -> s.getTaxRoundingMode()).isEqualTo("DOWN");

        // 同じ設定の古い version は本当の競合として楽観ロックのまま
        SettingSaveRequest stale = settingReq(ENTITY_A, "TAXABLE", "EXCLUSIVE");
        stale.setId(first.getId());
        stale.setVersion(firstSaved.getVersion() + 99);
        assertThatThrownBy(() -> foundationService.saveSetting(stale))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(409);
                    assertThat(e.getMessageKey()).isEqualTo("error.common.optimisticLock");
                });

        // 一覧からその設定自体を開いた場合（id・version一致）は更新できる
        SettingSaveRequest editSecond = settingReq(ENTITY_A, "TAXABLE", "EXCLUSIVE");
        editSecond.setId(second.getId());
        editSecond.setVersion(second.getVersion());
        editSecond.setEffectiveFrom(LocalDate.of(2026, 1, 1));
        editSecond.setBookkeepingStartDate(LocalDate.of(2026, 1, 1));
        editSecond.setTaxRoundingMode("HALF_UP");
        assertThat(foundationService.saveSetting(editSecond).getTaxRoundingMode()).isEqualTo("HALF_UP");
    }

    /**
     * PR #1684 第2回review低1: 過去・未来の設定を保存しても外注費（5110）の現在の
     * 表示区分は変わらず、今日時点で有効な設定の保存だけが同期する。
     */
    @Test
    void reviewR2_過去と未来の設定保存で外注費表示区分が変わらない() {
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Tokyo"));
        foundationService.initializeDefaultAccounts(ENTITY_A);
        assertThat(accountsByCode(ENTITY_A).get("5110").getDisplaySection()).isEqualTo("COST_OF_SALES");

        // 過去設定（売上原価）の後に現在有効な設定（販管費）を作ると販管費へ同期する
        var past = foundationService.saveSetting(settingReqAt(ENTITY_A, today.minusYears(2), "COST_OF_SALES"));
        var current = foundationService.saveSetting(settingReqAt(ENTITY_A, today.minusYears(1), "SGA"));
        assertThat(accountsByCode(ENTITY_A).get("5110").getDisplaySection()).isEqualTo("SGA");

        // 指摘の再現: 過去設定の変更理由だけ直して保存しても販管費のまま
        foundationService.saveSetting(editSettingReq(ENTITY_A, past.getId(), "COST_OF_SALES", "理由だけ修正"));
        assertThat(accountsByCode(ENTITY_A).get("5110").getDisplaySection()).isEqualTo("SGA");

        // さらに過去の設定を新規作成しても販管費のまま
        foundationService.saveSetting(settingReqAt(ENTITY_A, today.minusYears(3), "COST_OF_SALES"));
        assertThat(accountsByCode(ENTITY_A).get("5110").getDisplaySection()).isEqualTo("SGA");

        // 未来設定の新規作成・編集でも今日の表示区分は変えない
        var future = foundationService.saveSetting(settingReqAt(ENTITY_A, today.plusYears(1), "COST_OF_SALES"));
        assertThat(accountsByCode(ENTITY_A).get("5110").getDisplaySection()).isEqualTo("SGA");
        foundationService.saveSetting(editSettingReq(ENTITY_A, future.getId(), "COST_OF_SALES", "理由だけ修正"));
        assertThat(accountsByCode(ENTITY_A).get("5110").getDisplaySection()).isEqualTo("SGA");

        // 今日時点で有効な設定の編集はこれまでどおり同期する
        foundationService.saveSetting(editSettingReq(ENTITY_A, current.getId(), "COST_OF_SALES", "区分変更"));
        assertThat(accountsByCode(ENTITY_A).get("5110").getDisplaySection()).isEqualTo("COST_OF_SALES");

        // 初期科目の投入時も今日時点で有効な設定（販管費）に合わせる
        foundationService.saveSetting(settingReqAt(ENTITY_B, today.minusYears(1), "SGA"));
        foundationService.initializeDefaultAccounts(ENTITY_B);
        assertThat(accountsByCode(ENTITY_B).get("5110").getDisplaySection()).isEqualTo("SGA");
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

        // 解除は履歴に残り、closed_at / closed_by が DB で NULL に戻る
        MonthReopenRequest reopenReq = new MonthReopenRequest();
        reopenReq.setLegalEntityId(ENTITY_A);
        reopenReq.setWorkMonth("2026-01");
        reopenReq.setReason("修正仕訳のため");
        closingService.reopenMonth(reopenReq);
        assertThat(closingService.listEvents(ENTITY_A, pA.getId()))
                .anyMatch(ev -> "MONTH_REOPEN".equals(ev.getEventType()) && "修正仕訳のため".equals(ev.getReason()));
        Map<String, Object> reopenedRow = jdbcTemplate.queryForMap(
                "SELECT status, closed_at, closed_by FROM t_gl_period_month WHERE legal_entity_id = ? AND work_month = '2026-01'",
                ENTITY_A);
        assertThat(reopenedRow.get("STATUS")).isEqualTo("OPEN");
        assertThat(reopenedRow.get("CLOSED_AT")).isNull();
        assertThat(reopenedRow.get("CLOSED_BY")).isNull();

        // 再締め → 期確定 → 申告日記録後は再開不可
        closingService.closeMonth(closeReq);
        closingService.finalizePeriod(pA.getId(), "期末確定");
        closingService.recordTaxFiledDate(pA.getId(), LocalDate.of(2026, 3, 20), "申告完了");
        assertThatThrownBy(() -> closingService.reopenPeriod(pA.getId(), "やり直し"))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void 指摘修正_中1から中8と低の回帰検証() {
        GlPeriod p1 = seedBasicEntity(ENTITY_A, LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 30));
        GlPeriod p2 = foundationService.createPeriod(periodReq(ENTITY_A, 2, "第2期",
                LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31)));
        Map<String, AccountView> accts = accountsByCode(ENTITY_A);

        // 低: normal_business_cycle_days を NULL に戻せる
        SettingSaveRequest withDays = settingReq(ENTITY_A, "TAXABLE", "EXCLUSIVE");
        withDays.setNormalBusinessCycleDays(30);
        foundationService.saveSetting(withDays);
        assertThat(foundationService.getCurrentSetting(ENTITY_A, LocalDate.of(2026, 9, 1)).getNormalBusinessCycleDays())
                .isEqualTo(30);
        withDays.setNormalBusinessCycleDays(null);
        foundationService.saveSetting(withDays);
        assertThat(foundationService.getCurrentSetting(ENTITY_A, LocalDate.of(2026, 9, 1)).getNormalBusinessCycleDays())
                .isNull();

        // 中3: 入力者（下書き作成者）と確定者が別々に保存される
        jdbcTemplate.update("INSERT INTO sys_user (id, username, password, real_name, role, status, tenant_id, deleted_flag) "
                + "VALUES (9010, 'drafter', 'x', '入力担当', '管理者', 1, 'default', 0)");
        loginAs(9010L, "管理者");
        DraftView drafted = entryService.createDraft(entryReq(ENTITY_A, LocalDate.of(2026, 9, 10), "NORMAL", "別担当者確定",
                line("DEBIT", accts.get("1120").getId(), "10000", null, null),
                line("CREDIT", accts.get("4110").getId(), "10000", null, null)));
        loginAs(9000L, "管理者");
        EntryView postedByOther = entryService.postDraft(drafted.getId());
        assertThat(postedByOther.getEnteredBy()).isEqualTo(9010L);
        assertThat(postedByOther.getConfirmedBy()).isEqualTo(9000L);

        // 中8: 仕訳が存在する期は日付変更不可
        assertThatThrownBy(() -> foundationService.updatePeriod(p1.getId(), periodReq(ENTITY_A, 1, "第1期",
                LocalDate.of(2026, 8, 1), LocalDate.of(2026, 9, 30))))
                .isInstanceOf(BusinessException.class);

        // 中5・中4(2回目): 決算整理前の第2期試算表・元帳・仕訳帳で、
        //   - 第1期の決算整理は期首残高に残り、第2期の日付で取り消した分は反映される
        //   - 第2期の決算整理とその取消だけ除かれる
        EntryView p1Adj = entryService.postDirect(entryReq(ENTITY_A, LocalDate.of(2026, 9, 30), "CLOSING_ADJ", "第1期決算整理",
                line("DEBIT", accts.get("6250").getId(), "2000", null, null),
                line("CREDIT", accts.get("1219").getId(), "2000", null, null)));
        EntryView p2Adj = entryService.postDirect(entryReq(ENTITY_A, LocalDate.of(2026, 10, 31), "CLOSING_ADJ", "第2期決算整理",
                line("DEBIT", accts.get("6250").getId(), "3000", null, null),
                line("CREDIT", accts.get("1219").getId(), "3000", null, null)));
        ReverseRequest revAdj = new ReverseRequest();
        revAdj.setReason("第2期決算整理取消");
        entryService.reverseEntry(p2Adj.getId(), revAdj);

        TrialBalanceResponse tbPre = bookService.getTrialBalance(ENTITY_A,
                LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31), false);
        assertThat(tbPre.getRows()).anySatisfy(r -> {
            if ("6250".equals(r.getAccountCode())) {
                assertThat(r.getOpeningDebit()).isEqualByComparingTo("2000");
                assertThat(r.getPeriodDebit()).isEqualByComparingTo("0");
                assertThat(r.getPeriodCredit()).isEqualByComparingTo("0");
            }
        });

        // 中6・中7: 経過措置 80% の仕訳を 10月以降（70%期間）・科目無効化後に取り消しても、元の 80% と科目スナップショットが保たれる
        EntryView sepPurchase = entryService.postDirect(entryReq(ENTITY_A, LocalDate.of(2026, 9, 30), "NORMAL", "経過措置仕入",
                line("DEBIT", accts.get("5110").getId(), "10000", "PUR_10_NO_INV", "BP架空"),
                line("CREDIT", accts.get("2110").getId(), "10000", null, "BP架空")));
        AccountView outAcct = accts.get("5110");
        AccountSaveRequest disableReq = toSaveReq(outAcct, outAcct.getCategory(), outAcct.getName());
        disableReq.setEnabled(0);
        foundationService.updateAccount(outAcct.getId(), disableReq);
        assertThat(foundationService.listAccounts(ENTITY_A, false))
                .noneMatch(a -> "5110".equals(a.getCode()));
        // 無効科目での新規確定は拒否
        assertThatThrownBy(() -> entryService.postDirect(entryReq(ENTITY_A, LocalDate.of(2026, 10, 5), "NORMAL", "無効科目テスト",
                line("DEBIT", outAcct.getId(), "1000", null, null),
                line("CREDIT", accts.get("1120").getId(), "1000", null, null))))
                .isInstanceOf(BusinessException.class);
        // 業務9月締め→会計9月締め後でも、10/5の取消は元の80%スナップショットを維持
        MonthlyClosing bizSep = new MonthlyClosing();
        bizSep.setTenantId("default");
        bizSep.setWorkMonth("2026-09");
        bizSep.setConfirmedBy(9000L);
        bizSep.setConfirmedAt(LocalDateTime.now());
        bizSep.setVersion(0);
        monthlyClosingMapper.insert(bizSep);
        MonthCloseRequest closeSep = new MonthCloseRequest();
        closeSep.setLegalEntityId(ENTITY_A);
        closeSep.setWorkMonth("2026-09");
        closingService.closeMonth(closeSep);

        // 中4(2回目): 前期(9月)の決算整理を今期(10月)で取り消したとき、「決算整理前」に取消が反映されること
        ReverseRequest revP1Adj = new ReverseRequest();
        revP1Adj.setReason("前期決算整理の今期取消");
        revP1Adj.setReversalDate(LocalDate.of(2026, 10, 15));
        entryService.reverseEntry(p1Adj.getId(), revP1Adj);

        TrialBalanceResponse tbPreAfterRev = bookService.getTrialBalance(ENTITY_A,
                LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31), false);
        assertThat(tbPreAfterRev.getRows()).anySatisfy(r -> {
            if ("6250".equals(r.getAccountCode())) {
                assertThat(r.getOpeningDebit()).isEqualByComparingTo("2000");
                assertThat(r.getPeriodDebit()).isEqualByComparingTo("0");
                assertThat(r.getPeriodCredit()).isEqualByComparingTo("2000");
            }
        });
        GeneralLedgerResponse glPreAfterRev = bookService.getGeneralLedger(ENTITY_A, accts.get("6250").getId(),
                LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31), false);
        assertThat(glPreAfterRev.getOpeningBalance()).isEqualByComparingTo("2000");
        assertThat(glPreAfterRev.getRows()).hasSize(1);
        assertThat(glPreAfterRev.getRows().get(0).getCredit()).isEqualByComparingTo("2000");
        assertThat(glPreAfterRev.getClosingBalance()).isEqualByComparingTo("0");

        JournalFilter preFilter = filter(ENTITY_A);
        preFilter.setDateFrom(LocalDate.of(2026, 10, 1));
        preFilter.setDateTo(LocalDate.of(2026, 10, 31));
        preFilter.setIncludeClosingAdj(false);
        assertThat(bookService.searchJournal(preFilter).getItems())
                .anyMatch(e -> "REVERSAL".equals(e.getEntryType()) && p1Adj.getId().equals(e.getOriginalEntryId()))
                .noneMatch(e -> "CLOSING_ADJ".equals(e.getEntryType()))
                .noneMatch(e -> p2Adj.getId().equals(e.getOriginalEntryId()));

        ReverseRequest revSep = new ReverseRequest();
        revSep.setReason("税率変更後取消");
        revSep.setReversalDate(LocalDate.of(2026, 10, 5));
        EntryView revEntry = entryService.reverseEntry(sepPurchase.getId(), revSep);
        assertThat(revEntry.getLines()).anySatisfy(l -> {
            if ("5110".equals(l.getAccountCode())) {
                assertThat(l.getDeductibleRatio()).isEqualByComparingTo("0.8000");
            }
        });

        // 中2: 毎月下書きは0円で作成され、削除・確定後も再生成されない
        int gen = entryService.generateMonthlyRecurringDrafts(ENTITY_A, "2026-10");
        assertThat(gen).isGreaterThan(0);
        List<DraftView> draftsOct = entryService.listDrafts(ENTITY_A);
        assertThat(draftsOct).allSatisfy(d -> assertThat(d.getTotalDebit()).isEqualByComparingTo("0"));
        for (DraftView d : draftsOct) {
            entryService.deleteDraft(d.getId());
        }
        assertThat(entryService.generateMonthlyRecurringDrafts(ENTITY_A, "2026-10")).isZero();

        // 中1: 段1（自動仕訳未稼働）では未入金請求書があっても業務売掛差異は warning 扱いで月締めできる
        jdbcTemplate.update("INSERT INTO m_customer (id, tenant_id, legal_entity_id, company_name, deleted_flag) "
                + "VALUES (9910, 'default', ?, '架空顧客Z', 0)", ENTITY_A);
        jdbcTemplate.update("INSERT INTO t_invoice (id, invoice_no, customer_id, legal_entity_id, billing_month, invoice_type, status, "
                + "issued_date, subtotal, tax, total, deleted_flag) "
                + "VALUES (9910, 'INV-GL-9910', 9910, ?, '2026-10', 'NORMAL', '送付済', '2026-10-15', 100000, 10000, 110000, 0)", ENTITY_A);
        MonthStatusView octStatus = closingService.getMonthStatus(ENTITY_A, "2026-10");
        assertThat(octStatus.getWarnings()).anyMatch(w -> "BUSINESS_AR_MISMATCH_MANUAL_PHASE".equals(w.getCode()));
        assertThat(octStatus.getBlockers()).noneMatch(b -> "BUSINESS_AR_MISMATCH".equals(b.getCode()));

        // 中1(2回目): 科目不足で止まった PENDING は2回実行しても1行のまま、科目復旧後の生成で RESOLVED に解消される
        AccountView rentAcct = accts.get("6200");
        AccountSaveRequest disableRent = toSaveReq(rentAcct, rentAcct.getCategory(), rentAcct.getName());
        disableRent.setEnabled(0);
        foundationService.updateAccount(rentAcct.getId(), disableRent);
        entryService.generateMonthlyRecurringDrafts(ENTITY_A, "2026-11");
        entryService.generateMonthlyRecurringDrafts(ENTITY_A, "2026-11");
        var novPending = closingService.listPendingItems(ENTITY_A, "2026-11");
        assertThat(novPending).hasSize(1);
        assertThat(novPending.get(0).getStatus()).isEqualTo("PENDING");
        assertThat(closingService.getMonthStatus(ENTITY_A, "2026-11").getPendingAutoJournalCount()).isEqualTo(1);

        AccountSaveRequest enableRent = toSaveReq(rentAcct, rentAcct.getCategory(), rentAcct.getName());
        enableRent.setEnabled(1);
        foundationService.updateAccount(rentAcct.getId(), enableRent);
        entryService.generateMonthlyRecurringDrafts(ENTITY_A, "2026-11");
        var novAfter = closingService.listPendingItems(ENTITY_A, "2026-11");
        assertThat(novAfter).hasSize(1);
        assertThat(novAfter.get(0).getStatus()).isEqualTo("RESOLVED");
        assertThat(closingService.getMonthStatus(ENTITY_A, "2026-11").getPendingAutoJournalCount()).isZero();

        // 中1(2回目): 不要なひな形の PENDING は理由つきで IGNORED にでき、二重処理は 409 で拒否される
        foundationService.updateAccount(rentAcct.getId(), disableRent);
        entryService.generateMonthlyRecurringDrafts(ENTITY_A, "2026-12");
        Long decPendingId = closingService.listPendingItems(ENTITY_A, "2026-12").get(0).getId();
        var ignored = closingService.ignorePendingItem(decPendingId, "当月は家賃計上不要");
        assertThat(ignored.getStatus()).isEqualTo("IGNORED");
        assertThat(ignored.getResolutionNote()).isEqualTo("当月は家賃計上不要");
        assertThat(closingService.getMonthStatus(ENTITY_A, "2026-12").getPendingAutoJournalCount()).isZero();
        assertThatThrownBy(() -> closingService.ignorePendingItem(decPendingId, "再実行"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("alreadyResolved");

        // 低(3回目): IGNORED 済の月に再度「下書きを作る」を実行しても PENDING は復活しない
        entryService.generateMonthlyRecurringDrafts(ENTITY_A, "2026-12");
        var decAfterRerun = closingService.listPendingItems(ENTITY_A, "2026-12");
        assertThat(decAfterRerun).hasSize(1);
        assertThat(decAfterRerun.get(0).getStatus()).isEqualTo("IGNORED");
        assertThat(closingService.getMonthStatus(ENTITY_A, "2026-12").getPendingAutoJournalCount()).isZero();

        // 低(3回目): enabled=1 のまま valid_to が過ぎた科目でも定期下書き生成時に PENDING として止まる
        AccountSaveRequest expiredRent = toSaveReq(rentAcct, rentAcct.getCategory(), rentAcct.getName());
        expiredRent.setEnabled(1);
        expiredRent.setValidTo(LocalDate.of(2026, 12, 31));
        foundationService.updateAccount(rentAcct.getId(), expiredRent);
        entryService.generateMonthlyRecurringDrafts(ENTITY_A, "2027-01");
        var janPending = closingService.listPendingItems(ENTITY_A, "2027-01");
        assertThat(janPending).hasSize(1);
        assertThat(janPending.get(0).getStatus()).isEqualTo("PENDING");
        assertThat(janPending.get(0).getReasonMessage()).contains("6200");

        // 低(2回目): postDraft は古い version を 409 で拒否し、最新 version なら確定する
        DraftView dv0 = entryService.createDraft(entryReq(ENTITY_A, LocalDate.of(2026, 10, 20), "NORMAL", "版管理テスト",
                line("DEBIT", accts.get("1120").getId(), "3000", null, null),
                line("CREDIT", accts.get("4110").getId(), "3000", null, null)));
        DraftSaveRequest upd = entryReq(ENTITY_A, LocalDate.of(2026, 10, 20), "NORMAL", "版管理テスト更新",
                line("DEBIT", accts.get("1120").getId(), "3000", null, null),
                line("CREDIT", accts.get("4110").getId(), "3000", null, null));
        upd.setVersion(dv0.getVersion());
        DraftView dv1 = entryService.updateDraft(dv0.getId(), upd);
        assertThat(dv0.getVersion()).isEqualTo(0);
        assertThat(dv1.getVersion()).isEqualTo(1);
        assertThatThrownBy(() -> entryService.postDraft(dv0.getId(), dv0.getVersion()))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("optimisticLock");
        EntryView postedVer = entryService.postDraft(dv1.getId(), dv1.getVersion());
        assertThat(postedVer.getSummary()).isEqualTo("版管理テスト更新");
        assertThat(p2.getId()).isNotNull();
    }

    @Test
    void ac1677_金額の桁上限を超える仕訳は500でなく400で断る() {
        seedBasicEntity(ENTITY_A, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31));
        Map<String, AccountView> accts = accountsByCode(ENTITY_A);
        Long debit = accts.get("1120").getId();
        Long credit = accts.get("4110").getId();

        // 18桁の上限ちょうどは確定できる
        EntryView max = entryService.postDirect(entryReq(ENTITY_A, LocalDate.of(2026, 5, 10), "NORMAL", "上限ちょうど",
                line("DEBIT", debit, "999999999999999999", null, null),
                line("CREDIT", credit, "999999999999999999", null, null)));
        assertThat(max.getTotalDebit()).isEqualByComparingTo("999999999999999999");

        // 19桁は即時確定・下書きとも400（#1677。DB例外の500にしない）
        assertThatThrownBy(() -> entryService.postDirect(entryReq(ENTITY_A, LocalDate.of(2026, 5, 10), "NORMAL", "19桁",
                line("DEBIT", debit, "9999999999999999999", null, null),
                line("CREDIT", credit, "9999999999999999999", null, null))))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.gl.validation.amountTooLarge");
        assertThatThrownBy(() -> entryService.createDraft(entryReq(ENTITY_A, LocalDate.of(2026, 5, 10), "NORMAL", "19桁下書き",
                line("DEBIT", debit, "1000000000000000000", null, null),
                line("CREDIT", credit, "1000000000000000000", null, null))))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.gl.validation.amountTooLarge");

        // 明細が上限内でも合計が上限を超えれば400
        assertThatThrownBy(() -> entryService.postDirect(entryReq(ENTITY_A, LocalDate.of(2026, 5, 10), "NORMAL", "合計超過",
                line("DEBIT", debit, "999999999999999999", null, null),
                line("DEBIT", debit, "1", null, null),
                line("CREDIT", credit, "999999999999999999", null, null),
                line("CREDIT", credit, "1", null, null))))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.gl.validation.amountTooLarge");

        // 税額・数量・単価の桁超過も400
        LineRequest taxTooLarge = line("DEBIT", debit, "1000", null, null);
        taxTooLarge.setTaxAmount(new BigDecimal("9999999999999999999"));
        assertThatThrownBy(() -> entryService.createDraft(entryReq(ENTITY_A, LocalDate.of(2026, 5, 10), "NORMAL", "税額19桁",
                taxTooLarge, line("CREDIT", credit, "1000", null, null))))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.gl.validation.amountTooLarge");
        LineRequest qtyTooLarge = line("DEBIT", debit, "1000", null, null);
        qtyTooLarge.setQuantity(new BigDecimal("9999999999999.99"));
        assertThatThrownBy(() -> entryService.createDraft(entryReq(ENTITY_A, LocalDate.of(2026, 5, 10), "NORMAL", "数量超過",
                qtyTooLarge, line("CREDIT", credit, "1000", null, null))))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.gl.validation.numberTooLarge");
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

    private static SettingSaveRequest settingReqAt(Long entityId, LocalDate effectiveFrom, String outsourcingSection) {
        SettingSaveRequest r = settingReq(entityId, "TAXABLE", "EXCLUSIVE");
        r.setEffectiveFrom(effectiveFrom);
        r.setBookkeepingStartDate(effectiveFrom);
        r.setOutsourcingDisplaySection(outsourcingSection);
        return r;
    }

    /** 一覧から読み直した id・version で既存設定の編集リクエストを作る。 */
    private SettingSaveRequest editSettingReq(Long entityId, Long settingId, String outsourcingSection, String reason) {
        var saved = foundationService.listSettings(entityId).stream()
                .filter(s -> s.getId().equals(settingId)).findFirst().orElseThrow();
        SettingSaveRequest r = settingReqAt(entityId, saved.getEffectiveFrom(), outsourcingSection);
        r.setId(saved.getId());
        r.setVersion(saved.getVersion());
        r.setReason(reason);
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
