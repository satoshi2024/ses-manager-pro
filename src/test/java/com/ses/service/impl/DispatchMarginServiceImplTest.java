package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.dto.dispatch.DispatchMarginDtos;
import com.ses.entity.DispatchMarginSnapshot;
import com.ses.service.DispatchMarginService;
import com.ses.service.SystemConfigService;
import com.ses.service.dispatch.DispatchMarginExportService;
import com.ses.test.TenantTestSecurity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * マージン率等の情報提供（#1027）: 集計の母集団（準委任・他事業所・年度外を混ぜない）、
 * 賃金なし・未確定で確定不可、確定後の変更知らせと旧版不変、出力の個人名なしと
 * HTMLエスケープ、CSVの全件不取込と再取込冪等、権限403、実績なし年度。
 * 人名・会社名はすべて架空。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class DispatchMarginServiceImplTest {

    @Autowired
    private DispatchMarginService dispatchMarginService;
    @Autowired
    private DispatchMarginExportService exportService;
    @Autowired
    private SystemConfigService systemConfigService;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    private long officeId;
    private long otherOfficeId;
    private long engineer1;
    private long engineer2;
    private long contract1;
    private long contract2;

    @BeforeEach
    void setUp() {
        TenantTestSecurity.bindAs("default", "HR");
        // 手計算例をそのまま確かめるため税抜き表示に切り替える（初期値は税込み）。
        putConfig("dispatch.margin.fee-tax-included", "false", "試験用");
        // 他の試験が残した派遣契約（事業所未設定）を混ぜない。rollbackで戻る。
        jdbcTemplate.update("UPDATE t_contract SET contract_type='準委任' WHERE contract_type='派遣'");
        officeId = insertOffice("架空本社事業所1027", 3);
        otherOfficeId = insertOffice("架空支社事業所1027", 3);
        engineer1 = insertEngineer("架空要員甲1027");
        engineer2 = insertEngineer("架空要員乙1027");
        long customer1 = insertCustomer("架空派遣先甲1027");
        long customer2 = insertCustomer("架空派遣先乙1027");
        contract1 = insertContract(engineer1, customer1, "派遣", officeId);
        contract2 = insertContract(engineer2, customer2, "派遣", officeId);
        // 年度の始めの月（2026-04）と終わりの月（2027-03）。合計 料金720万・賃金468万・1600時間。
        insertWorkRecord(contract1, "2026-04", 800, 3600000, "確定");
        insertWorkRecord(contract2, "2027-03", 800, 3600000, "確定");
        insertWage(engineer1, null, "2026-04", 2340000, 800);
        insertWage(engineer2, null, "2027-03", 2340000, 800);
        // 稼働の無い月は0時間の実績と賃金を作る（実績行の無い月は未確定になる）。
        for (java.time.YearMonth month = java.time.YearMonth.of(2026, 4);
                !month.isAfter(java.time.YearMonth.of(2027, 3)); month = month.plusMonths(1)) {
            if (month.getMonthValue() != 4) {
                insertWorkRecord(contract1, month.toString(), 0, 0, "確定");
                insertWage(engineer1, null, month.toString(), 0, 0);
            }
            if (month.getMonthValue() != 3) {
                insertWorkRecord(contract2, month.toString(), 0, 0, "確定");
                insertWage(engineer2, null, month.toString(), 0, 0);
            }
        }
        // 混ざってはいけないもの: 年度外・準委任・別の事業所。
        insertWorkRecord(contract1, "2026-03", 800, 9999999, "確定");
        insertWorkRecord(contract1, "2027-04", 800, 9999999, "確定");
        long quasiContract = insertContract(engineer1, customer1, "準委任", officeId);
        insertWorkRecord(quasiContract, "2026-05", 800, 9999999, "確定");
        long otherOfficeContract = insertContract(engineer2, customer2, "派遣", otherOfficeId);
        insertWorkRecord(otherOfficeContract, "2026-06", 800, 9999999, "確定");
    }

    @AfterEach
    void tearDown() {
        putConfig("dispatch.margin.fee-tax-included", "true", "初期値へ戻す");
        TenantTestSecurity.clear();
    }

    @Test
    void 集計は手計算例と一致し準委任と他事業所と年度外が混ざらない() {
        DispatchMarginDtos.SummaryDto summary = dispatchMarginService.summary(officeId, 2026, "JUNE1");
        assertThat(summary.getPeriodStartMonth()).isEqualTo("2026-04");
        assertThat(summary.getPeriodEndMonth()).isEqualTo("2027-03");
        assertThat(summary.isNoResult()).isFalse();
        assertThat(summary.getFeeAverage()).isEqualTo(36000L);
        assertThat(summary.getWageAverage()).isEqualTo(23400L);
        assertThat(summary.getMarginRate()).isEqualByComparingTo("35.0");
        assertThat(summary.getClientCount()).isEqualTo(2);
        // 6月1日（2027-06-01）に派遣契約が続く2人。いつの数かも返る。
        assertThat(summary.getWorkerCount()).isEqualTo(2);
        assertThat(summary.getWorkerCountAsOf()).isEqualTo(LocalDate.of(2027, 6, 1));
        assertThat(summary.isFeeTaxIncluded()).isFalse();
        // 母集団2人のため確定前の注意が出る。
        assertThat(summary.isSmallPopulationWarning()).isTrue();
        assertThat(summary.isConfirmable()).isTrue();
    }

    @Test
    void 範囲外の事業年度は400で止まる() {
        for (int year : new int[]{9999, 0, -1}) {
            assertThatThrownBy(() -> dispatchMarginService.summary(officeId, year, "LATEST"))
                    .isInstanceOfSatisfying(BusinessException.class, e -> {
                        assertThat(e.getCode()).isEqualTo(400);
                        assertThat(e.getMessageKey())
                                .isEqualTo("dispatchMargin.error.fiscalYearRange");
                    });
        }
    }

    @Test
    void 税込み初期値では税率で換算し明記される() {
        putConfig("dispatch.margin.fee-tax-included", "true", "試験用");
        putConfig("dispatch.margin.fee-tax-rate-percent", "10", "試験用");
        DispatchMarginDtos.SummaryDto summary = dispatchMarginService.summary(officeId, 2026, "LATEST");
        // 税抜き720万 × 1.1 = 792万。792万÷1600×8=39,600円。
        assertThat(summary.isFeeTaxIncluded()).isTrue();
        assertThat(summary.getFeeTotal()).isEqualByComparingTo("7920000.00");
        assertThat(summary.getFeeAverage()).isEqualTo(39600L);
    }

    @Test
    void 賃金の無い月があると確定できず誰の何月か分かる() {
        jdbcTemplate.update("DELETE FROM t_dispatch_wage_monthly WHERE engineer_id=? AND target_month='2027-03'",
                engineer2);
        DispatchMarginDtos.SummaryDto summary = dispatchMarginService.summary(officeId, 2026, "LATEST");
        assertThat(summary.isConfirmable()).isFalse();
        assertThat(summary.getMissingWages()).singleElement().satisfies(missing -> {
            assertThat(missing.getEngineerId()).isEqualTo(engineer2);
            assertThat(missing.getEngineerName()).isEqualTo("架空要員乙1027");
            assertThat(missing.getTargetMonth()).isEqualTo("2027-03");
        });
        assertThatThrownBy(() -> dispatchMarginService.confirm(confirmRequest()))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(409));
    }

    @Test
    void 実績未確定の月が残ると確定できない() {
        jdbcTemplate.update("UPDATE t_work_record SET status='提出済' "
                + "WHERE contract_id=? AND work_month='2026-05'", contract1);
        DispatchMarginDtos.SummaryDto summary = dispatchMarginService.summary(officeId, 2026, "LATEST");
        assertThat(summary.isConfirmable()).isFalse();
        assertThat(summary.getUnconfirmedRecords()).singleElement().satisfies(unconfirmed -> {
            assertThat(unconfirmed.getEngineerName()).isEqualTo("架空要員甲1027");
            assertThat(unconfirmed.getTargetMonth()).isEqualTo("2026-05");
            assertThat(unconfirmed.getStatus()).isEqualTo("提出済");
        });
        jdbcTemplate.update("UPDATE t_work_record SET status='確定' "
                + "WHERE contract_id=? AND work_month='2026-05'", contract1);
        assertThat(dispatchMarginService.summary(officeId, 2026, "LATEST").isConfirmable()).isTrue();
    }

    @Test
    void 確定後の変更で知らせが出て旧版は変わらず新版を作れる() {
        long agreementId = insertAgreement(officeId, "2027-03-31");
        DispatchMarginDtos.ConfirmRequest request = confirmRequest();
        request.setLaborAgreementId(agreementId);
        request.setAgreementFlag(true);
        request.setAgreementScope("架空の対象範囲");
        request.setAgreementValidTo(LocalDate.of(2027, 3, 31));
        request.setTrainingContent("<script>alert(1)</script>架空の訓練");
        request.setConsultationContact("架空の相談窓口");
        DispatchMarginDtos.SnapshotDto v1 = dispatchMarginService.confirm(request);
        assertThat(v1.getVersionNo()).isEqualTo(1);
        assertThat(v1.getMarginRate()).isEqualByComparingTo("35.0");
        assertThat(v1.isSourceChanged()).isFalse();
        assertThat(v1.isRepublishNeeded()).isFalse();

        // 出力に個人名・派遣先名が無く、入力したscriptは動かない。
        DispatchMarginSnapshot snapshot = dispatchMarginService.requireSnapshot(v1.getId());
        String html = exportService.htmlFragment(snapshot);
        assertThat(html).doesNotContain("架空要員甲1027", "架空要員乙1027",
                "架空派遣先甲1027", "架空派遣先乙1027", "<script>");
        assertThat(html).contains("&lt;script&gt;", "35.0%", "36,000円", "23,400円");
        String csv = new String(exportService.csv(snapshot), StandardCharsets.UTF_8);
        assertThat(csv).doesNotContain("架空要員", "架空派遣先");
        assertThat(exportService.pdf(snapshot)).startsWith(new byte[]{'%', 'P', 'D', 'F'});

        // 公開の記録（場所・公開日・URL・記録した人）を付けられる。
        DispatchMarginDtos.SnapshotDto published = dispatchMarginService.addPublication(v1.getId(),
                publication("COMPANY_SITE", "2027-04-15", "https://example.invalid/margin", v1.getVersion()));
        assertThat(published.getPublications()).singleElement().satisfies(p -> {
            assertThat(p.getPlaceType()).isEqualTo("COMPANY_SITE");
            assertThat(p.getPublishedDate()).isEqualTo(LocalDate.of(2027, 4, 15));
            assertThat(p.getPublishedUrl()).isEqualTo("https://example.invalid/margin");
            assertThat(p.getPublishedByName()).isNotBlank();
        });

        // 確定後に実績を変えると知らせが出て、旧版の数字は変わらない。
        jdbcTemplate.update("UPDATE t_work_record SET billing_amount=4000000 "
                + "WHERE contract_id=? AND work_month='2026-04'", contract1);
        List<DispatchMarginDtos.SnapshotDto> snapshots = dispatchMarginService.listSnapshots(officeId, 2026);
        assertThat(snapshots).singleElement().satisfies(dto -> {
            assertThat(dto.isSourceChanged()).isTrue();
            assertThat(dto.getFeeAverage()).isEqualTo(36000L);
        });
        // 協定の期限が変わると出し直しの知らせが出る。
        jdbcTemplate.update("UPDATE m_labor_agreement SET valid_to='2028-03-31' WHERE id=?", agreementId);
        assertThat(dispatchMarginService.listSnapshots(officeId, 2026))
                .singleElement().satisfies(dto -> assertThat(dto.isRepublishNeeded()).isTrue());

        // 直すときは新しい版にする。
        DispatchMarginDtos.SnapshotDto v2 = dispatchMarginService.confirm(confirmRequest());
        assertThat(v2.getVersionNo()).isEqualTo(2);
        assertThat(dispatchMarginService.listSnapshots(officeId, 2026)).hasSize(2);
    }

    @Test
    void CSVに誤りがあると0件で同じファイルの再取込は2倍にならない() {
        long engineer3 = insertEngineer("架空要員丙1027");
        String csv = "engineer_id,contract_id,target_month,wage_amount,labor_hours,note\n"
                + engineer3 + ",,2026-04,300000,160,架空\n"
                + engineer3 + ",,2026-05,310000,160,\n";
        DispatchMarginDtos.CsvImportResult first =
                dispatchMarginService.importWagesCsv(csv.getBytes(StandardCharsets.UTF_8));
        assertThat(first.isSuccess()).isTrue();
        assertThat(first.getInserted()).isEqualTo(2);

        DispatchMarginDtos.CsvImportResult again =
                dispatchMarginService.importWagesCsv(csv.getBytes(StandardCharsets.UTF_8));
        assertThat(again.isSuccess()).isTrue();
        assertThat(again.getInserted()).isZero();
        assertThat(again.getUnchanged()).isEqualTo(2);
        assertThat(countWages(engineer3)).isEqualTo(2);

        String badCsv = "engineer_id,contract_id,target_month,wage_amount,labor_hours,note\n"
                + engineer3 + ",,2026-06,320000,160,\n"
                + "999999999,,2026-06,320000,160,\n";
        DispatchMarginDtos.CsvImportResult bad =
                dispatchMarginService.importWagesCsv(badCsv.getBytes(StandardCharsets.UTF_8));
        assertThat(bad.isSuccess()).isFalse();
        assertThat(bad.getErrors()).isNotEmpty();
        // 誤りの無い1行目も入らない。
        assertThat(countWages(engineer3)).isEqualTo(2);
    }

    @Test
    void ShiftJISの賃金CSVは文字化けせずに取り込める() {
        // #1107: 日本語版Excelの「CSV（コンマ区切り）」はShift_JIS（MS932）で保存される。
        long engineer3 = insertEngineer("架空要員戊1027");
        String csv = "要員,要員ID,契約ID（任意）,対象月,賃金の総額（円）,対象の労働時間（時間）,備考\n"
                + "架空要員戊1027," + engineer3 + ",,2026-04,300000,160,IT31 賞与の備考\n";
        DispatchMarginDtos.CsvImportResult result =
                dispatchMarginService.importWagesCsv(csv.getBytes(Charset.forName("MS932")));
        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getInserted()).isEqualTo(1);
        assertThat(dispatchMarginService.listWages("2026-04", engineer3)).singleElement()
                .satisfies(w -> assertThat(w.getNote()).isEqualTo("IT31 賞与の備考"));
    }

    @Test
    void 読めない文字コードの賃金CSVは化けたまま入れず理由を出す() {
        long engineer3 = insertEngineer("架空要員己1027");
        // UTF-8でもShift_JISでも読めないバイト列（Shift_JISの先行バイト0x82の後に改行）を備考に入れる。
        byte[] head = ("engineer_id,contract_id,target_month,wage_amount,labor_hours,note\n"
                + engineer3 + ",,2026-04,300000,160,").getBytes(StandardCharsets.UTF_8);
        byte[] csv = new byte[head.length + 2];
        System.arraycopy(head, 0, csv, 0, head.length);
        csv[head.length] = (byte) 0x82;
        csv[head.length + 1] = '\n';
        DispatchMarginDtos.CsvImportResult result = dispatchMarginService.importWagesCsv(csv);
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getErrors()).singleElement().satisfies(e -> {
            assertThat(e.getLine()).isZero();
            assertThat(e.getMessage()).contains("文字コード");
        });
        assertThat(countWages(engineer3)).isZero();
    }

    @Test
    void 備考が長すぎる行と大きすぎるファイルは行番号と理由を出して止める() {
        // #1108: 備考2000文字超・ファイル2MB超は500にせず、理由を出して0件にする。
        long engineer3 = insertEngineer("架空要員庚1027");
        String longNoteCsv = "engineer_id,contract_id,target_month,wage_amount,labor_hours,note\n"
                + engineer3 + ",,2026-04,300000,160," + "あ".repeat(2001) + "\n";
        DispatchMarginDtos.CsvImportResult longNote =
                dispatchMarginService.importWagesCsv(longNoteCsv.getBytes(StandardCharsets.UTF_8));
        assertThat(longNote.isSuccess()).isFalse();
        assertThat(longNote.getErrors()).singleElement().satisfies(e -> {
            assertThat(e.getLine()).isEqualTo(2);
            assertThat(e.getMessage()).contains("備考は2000文字以内");
        });
        assertThat(countWages(engineer3)).isZero();

        byte[] tooLarge = new byte[DispatchMarginServiceImpl.WAGE_CSV_MAX_BYTES + 1];
        java.util.Arrays.fill(tooLarge, (byte) 'a');
        DispatchMarginDtos.CsvImportResult large = dispatchMarginService.importWagesCsv(tooLarge);
        assertThat(large.isSuccess()).isFalse();
        assertThat(large.getErrors()).singleElement().satisfies(e -> {
            assertThat(e.getLine()).isZero();
            assertThat(e.getMessage()).contains("ファイルが大きすぎます");
        });
        assertThat(countWages(engineer3)).isZero();
    }

    @Test
    void 見本は日本語見出しで要員の名前の列があり名前が合わない行は止める() {
        // #1109: 見本は日本語の見出し＋要員の名前の列。旧い英語見出しも引き続き読める（上の各試験）。
        String template = dispatchMarginService.wageCsvTemplate();
        assertThat(template).startsWith("\uFEFF要員,要員ID,契約ID（任意）,対象月,賃金の総額（円）,対象の労働時間（時間）,備考");
        // #1522: 有給休暇は賃金と時間の両方を入れることを備考に書く。見出しと列の数は変えない。
        String[] templateLines = template.split("\n");
        assertThat(templateLines).hasSize(2);
        assertThat(templateLines[1]).contains("有給休暇は賃金と時間の両方", "通勤手当はすべて含める");
        assertThat(templateLines[1].split(",", -1)).hasSize(templateLines[0].split(",", -1).length);
        // #1109追加コメント: ダウンロードされるCSVの先頭3バイトがUTF-8 BOM（EF BB BF）であること。
        // BOMが無いとExcelで備考の日本語が化け、保存時にShift_JIS化して取込側の現象につながる。
        byte[] templateBytes = template.getBytes(StandardCharsets.UTF_8);
        assertThat(templateBytes).startsWith(new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF});

        long engineer3 = insertEngineer("架空要員辛1027");
        String mismatchCsv = "要員,要員ID,契約ID（任意）,対象月,賃金の総額（円）,対象の労働時間（時間）,備考\n"
                + "別の要員," + engineer3 + ",,2026-04,300000,160,\n";
        DispatchMarginDtos.CsvImportResult mismatch =
                dispatchMarginService.importWagesCsv(mismatchCsv.getBytes(StandardCharsets.UTF_8));
        assertThat(mismatch.isSuccess()).isFalse();
        assertThat(mismatch.getErrors()).singleElement().satisfies(e -> {
            assertThat(e.getLine()).isEqualTo(2);
            assertThat(e.getMessage()).contains("一致しません");
        });
        assertThat(countWages(engineer3)).isZero();

        // 名前の列は確認用なので、空欄ならそのまま取り込める。
        String blankNameCsv = "要員,要員ID,契約ID（任意）,対象月,賃金の総額（円）,対象の労働時間（時間）,備考\n"
                + "," + engineer3 + ",,2026-04,300000,160,\n";
        assertThat(dispatchMarginService.importWagesCsv(
                blankNameCsv.getBytes(StandardCharsets.UTF_8)).getInserted()).isEqualTo(1);
    }

    @Test
    void 実績行の無い月と派遣元事業所の無い契約が残ると確定できない() {
        jdbcTemplate.update("DELETE FROM t_work_record WHERE contract_id=? "
                + "AND work_month IN ('2026-06','2026-07')", contract1);
        DispatchMarginDtos.SummaryDto summary = dispatchMarginService.summary(officeId, 2026, "LATEST");
        assertThat(summary.isConfirmable()).isFalse();
        assertThat(summary.getUnconfirmedRecords()).singleElement().satisfies(r -> {
            assertThat(r.getEngineerId()).isEqualTo(engineer1);
            assertThat(r.getTargetMonth()).isEqualTo("2026-06、2026-07");
            assertThat(r.getStatus()).isEqualTo("未作成");
        });
        insertWorkRecord(contract1, "2026-06", 0, 0, "確定");
        insertWorkRecord(contract1, "2026-07", 0, 0, "確定");
        assertThat(dispatchMarginService.summary(officeId, 2026, "LATEST").isConfirmable()).isTrue();

        long customer = insertCustomer("架空派遣先丙1027");
        long unassigned = insertContract(engineer1, customer, "派遣", officeId);
        jdbcTemplate.update("UPDATE t_contract_compliance_profile SET dispatch_office_id=NULL "
                + "WHERE contract_id=?", unassigned);
        DispatchMarginDtos.SummaryDto blocked = dispatchMarginService.summary(officeId, 2026, "LATEST");
        assertThat(blocked.isConfirmable()).isFalse();
        assertThat(blocked.getUnassignedContracts())
                .extracting(DispatchMarginDtos.UnassignedContract::getContractId)
                .containsExactly(unassigned);
        assertThatThrownBy(() -> dispatchMarginService.confirm(confirmRequest()))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(409));
    }

    @Test
    void 画面で直した行は再取込で増えず削除した行は取り込み直せる() {
        long engineer3 = insertEngineer("架空要員丁1027");
        byte[] csv = ("engineer_id,contract_id,target_month,wage_amount,labor_hours,note\n"
                + engineer3 + ",,2026-04,300000,160,\n").getBytes(StandardCharsets.UTF_8);
        assertThat(dispatchMarginService.importWagesCsv(csv).getInserted()).isEqualTo(1);
        DispatchMarginDtos.WageDto imported = dispatchMarginService.listWages("2026-04", engineer3).get(0);
        DispatchMarginDtos.WageSaveRequest edit = new DispatchMarginDtos.WageSaveRequest();
        edit.setEngineerId(engineer3);
        edit.setTargetMonth("2026-04");
        edit.setWageAmount(new BigDecimal("310000"));
        edit.setLaborHours(new BigDecimal("160"));
        edit.setVersion(imported.getVersion());
        dispatchMarginService.updateWage(imported.getId(), edit);

        DispatchMarginDtos.CsvImportResult again = dispatchMarginService.importWagesCsv(csv);
        assertThat(again.isSuccess()).isFalse();
        assertThat(again.getErrors()).singleElement()
                .satisfies(e -> assertThat(e.getLine()).isEqualTo(2));
        assertThat(dispatchMarginService.listWages("2026-04", engineer3)).singleElement()
                .satisfies(w -> assertThat(w.getWageAmount()).isEqualByComparingTo("310000"));

        dispatchMarginService.deleteWage(imported.getId());
        // 取り込んだ行を直接削除しても、同じ行を入れ直せる
        for (int i = 0; i < 2; i++) {
            assertThat(dispatchMarginService.importWagesCsv(csv).getInserted()).isEqualTo(1);
            dispatchMarginService.deleteWage(
                    dispatchMarginService.listWages("2026-04", engineer3).get(0).getId());
        }
        assertThat(countWages(engineer3)).isZero();
    }

    @Test
    void 賃金一覧と取込は監査ログに残るが金額は書かない() {
        dispatchMarginService.listWages("2026-04", null);
        String csv = "engineer_id,contract_id,target_month,wage_amount,labor_hours,note\n"
                + engineer1 + "," + contract1 + ",2026-07,777777,160,\n";
        dispatchMarginService.importWagesCsv(csv.getBytes(StandardCharsets.UTF_8));
        List<String> uris = jdbcTemplate.queryForList(
                "SELECT uri FROM t_audit_log WHERE uri LIKE '/api/dispatch-management/margin/wages%'",
                String.class);
        assertThat(uris).isNotEmpty();
        assertThat(uris).noneMatch(uri -> uri.contains("777777") || uri.contains("2340000"));
    }

    // ---------------------------------------------------------------- #1523 公開の記録

    @Test
    void 会社のサイトと人材サービス総合サイトの両方の記録が残り片方だけ直せる() {
        DispatchMarginDtos.SnapshotDto snapshot = dispatchMarginService.confirm(confirmRequest());
        assertThat(snapshot.getPublications()).isEmpty();
        snapshot = dispatchMarginService.addPublication(snapshot.getId(), publication("COMPANY_SITE",
                "2027-04-15", "https://example.invalid/company", snapshot.getVersion()));
        snapshot = dispatchMarginService.addPublication(snapshot.getId(), publication("JINZAI_SERVICE_SITE",
                "2027-04-20", "https://example.invalid/jinzai", snapshot.getVersion()));
        assertThat(snapshot.getPublications())
                .extracting(DispatchMarginDtos.PublicationDto::getPlaceType,
                        p -> p.getPublishedDate().toString(), DispatchMarginDtos.PublicationDto::getPublishedUrl)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("COMPANY_SITE", "2027-04-15", "https://example.invalid/company"),
                        org.assertj.core.groups.Tuple.tuple("JINZAI_SERVICE_SITE", "2027-04-20", "https://example.invalid/jinzai"));

        // 片方だけ直す（URLも消せる）。もう片方は変わらない。
        DispatchMarginDtos.PublicationDto company = snapshot.getPublications().get(0);
        DispatchMarginDtos.PublicationDto jinzai = snapshot.getPublications().get(1);
        snapshot = dispatchMarginService.updatePublication(snapshot.getId(), jinzai.getId(),
                publication("JINZAI_SERVICE_SITE", "2027-04-21", " ", snapshot.getVersion()));
        assertThat(snapshot.getPublications().get(0)).isEqualTo(company);
        assertThat(snapshot.getPublications().get(1).getPublishedDate()).isEqualTo(LocalDate.of(2027, 4, 21));
        assertThat(snapshot.getPublications().get(1).getPublishedUrl()).isNull();

        // 片方だけ消す。
        snapshot = dispatchMarginService.deletePublication(snapshot.getId(), jinzai.getId(), snapshot.getVersion());
        assertThat(snapshot.getPublications()).containsExactly(company);
        assertThat(dispatchMarginService.listSnapshots(officeId, 2026)).singleElement()
                .satisfies(dto -> assertThat(dto.getPublications()).containsExactly(company));
    }

    @Test
    void 公開の記録を同時に触ると後の人は409になる() {
        DispatchMarginDtos.SnapshotDto opened = dispatchMarginService.confirm(confirmRequest());
        DispatchMarginDtos.SnapshotDto first = dispatchMarginService.addPublication(opened.getId(),
                publication("COMPANY_SITE", "2027-04-15", null, opened.getVersion()));
        long publicationId = first.getPublications().get(0).getId();
        // 同じ画面を先に開いていた人が、足す・直す・消す。どれも断り、記録は変わらない。
        DispatchMarginDtos.PublicationRequest stale =
                publication("OTHER", "2027-05-01", null, opened.getVersion());
        for (org.assertj.core.api.ThrowableAssert.ThrowingCallable call
                : List.<org.assertj.core.api.ThrowableAssert.ThrowingCallable>of(
                () -> dispatchMarginService.addPublication(opened.getId(), stale),
                () -> dispatchMarginService.updatePublication(opened.getId(), publicationId, stale),
                () -> dispatchMarginService.deletePublication(opened.getId(), publicationId, opened.getVersion()),
                () -> dispatchMarginService.deletePublication(opened.getId(), publicationId, null))) {
            assertThatThrownBy(call).isInstanceOfSatisfying(BusinessException.class, e -> {
                assertThat(e.getCode()).isEqualTo(409);
                assertThat(e.getMessageKey()).isEqualTo("dispatchMargin.error.versionConflict");
            });
        }
        assertThat(dispatchMarginService.listSnapshots(officeId, 2026)).singleElement()
                .satisfies(dto -> assertThat(dto.getPublications()).isEqualTo(first.getPublications()));
    }

    @Test
    void httpとhttps以外のURLと別の版の公開の記録は断る() {
        DispatchMarginDtos.SnapshotDto v1 = dispatchMarginService.confirm(confirmRequest());
        for (String url : List.of("javascript:alert(1)", "ftp://example.invalid/x", "example.invalid")) {
            assertThatThrownBy(() -> dispatchMarginService.addPublication(v1.getId(),
                    publication("OTHER", "2027-04-15", url, currentVersion(v1.getId()))))
                    .isInstanceOfSatisfying(BusinessException.class,
                            e -> assertThat(e.getMessageKey()).isEqualTo("dispatchMargin.error.urlFormat"));
        }
        DispatchMarginDtos.SnapshotDto withRecord = dispatchMarginService.addPublication(v1.getId(),
                publication("OTHER", "2027-04-15", "http://example.invalid/x", currentVersion(v1.getId())));
        long publicationId = withRecord.getPublications().get(0).getId();
        DispatchMarginDtos.SnapshotDto v2 = dispatchMarginService.confirm(confirmRequest());
        assertThatThrownBy(() -> dispatchMarginService.deletePublication(
                v2.getId(), publicationId, v2.getVersion()))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(404));
    }

    private int currentVersion(long snapshotId) {
        return dispatchMarginService.requireSnapshot(snapshotId).getVersion();
    }

    private DispatchMarginDtos.PublicationRequest publication(String placeType, String date,
                                                              String url, Integer version) {
        DispatchMarginDtos.PublicationRequest request = new DispatchMarginDtos.PublicationRequest();
        request.setPlaceType(placeType);
        request.setPublishedDate(LocalDate.parse(date));
        request.setPublishedUrl(url);
        request.setVersion(version);
        return request;
    }

    @Test
    void マネージャーと営業は403() {
        for (String role : List.of("マネージャー", "営業", "要員")) {
            TenantTestSecurity.bindAs("default", role);
            assertThatThrownBy(() -> dispatchMarginService.summary(officeId, 2026, "LATEST"))
                    .isInstanceOfSatisfying(BusinessException.class,
                            e -> assertThat(e.getCode()).isEqualTo(403));
            assertThatThrownBy(() -> dispatchMarginService.listWages(null, null))
                    .isInstanceOfSatisfying(BusinessException.class,
                            e -> assertThat(e.getCode()).isEqualTo(403));
            assertThatThrownBy(() -> dispatchMarginService.confirm(confirmRequest()))
                    .isInstanceOfSatisfying(BusinessException.class,
                            e -> assertThat(e.getCode()).isEqualTo(403));
            // #1523: 公開の記録を足す・直す・消すのも管理者とHRだけ
            DispatchMarginDtos.PublicationRequest publication =
                    publication("OTHER", "2027-04-15", null, 0);
            for (org.assertj.core.api.ThrowableAssert.ThrowingCallable call
                    : List.<org.assertj.core.api.ThrowableAssert.ThrowingCallable>of(
                    () -> dispatchMarginService.addPublication(1L, publication),
                    () -> dispatchMarginService.updatePublication(1L, 1L, publication),
                    () -> dispatchMarginService.deletePublication(1L, 1L, 0))) {
                assertThatThrownBy(call).isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(403));
            }
        }
    }

    @Test
    void 実績の無い年度でも実績なしで確定と出力ができる() {
        DispatchMarginDtos.SummaryDto summary = dispatchMarginService.summary(otherOfficeId, 2025, "LATEST");
        assertThat(summary.isNoResult()).isTrue();
        assertThat(summary.isConfirmable()).isTrue();
        DispatchMarginDtos.ConfirmRequest request = new DispatchMarginDtos.ConfirmRequest();
        request.setDispatchOfficeId(otherOfficeId);
        request.setFiscalYear(2025);
        request.setAgreementFlag(false);
        DispatchMarginDtos.SnapshotDto snapshot = dispatchMarginService.confirm(request);
        assertThat(snapshot.isNoResult()).isTrue();
        assertThat(snapshot.getMarginRate()).isNull();
        String html = exportService.htmlFragment(dispatchMarginService.requireSnapshot(snapshot.getId()));
        assertThat(html).contains("実績なし");
    }

    @Test
    void 賃金の手入力と期限超過の未確定通知() {
        DispatchMarginDtos.WageSaveRequest request = new DispatchMarginDtos.WageSaveRequest();
        request.setEngineerId(engineer1);
        request.setContractId(contract1);
        request.setTargetMonth("2026-08");
        request.setWageAmount(new BigDecimal("123456"));
        request.setLaborHours(new BigDecimal("160"));
        DispatchMarginDtos.WageDto created = dispatchMarginService.createWage(request);
        assertThat(created.getSource()).isEqualTo("MANUAL");
        request.setWageAmount(new BigDecimal("130000"));
        request.setVersion(created.getVersion());
        assertThat(dispatchMarginService.updateWage(created.getId(), request).getWageAmount())
                .isEqualByComparingTo("130000");
        dispatchMarginService.deleteWage(created.getId());
        assertThat(dispatchMarginService.listWages("2026-08", engineer1))
                .noneMatch(w -> w.getId().equals(created.getId()));

        // 事業年度終了から1か月（設定値）を過ぎても未確定ならHRへ知らせる。
        jdbcTemplate.update("INSERT INTO sys_user (tenant_id, username, real_name, role, status, password) "
                + "VALUES ('default', 'margin-hr-1027', '架空HR1027', 'HR', 1, 'x')");
        int notified = dispatchMarginService.notifyOverdueUnconfirmed();
        assertThat(notified).isGreaterThanOrEqualTo(1);
        Integer rows = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE dedupe_key LIKE ?",
                Integer.class, "%dispatch-margin-unconfirmed-" + officeId + "-%");
        assertThat(rows).isGreaterThanOrEqualTo(1);
        // #1215: 題名は生成時の言語で解決せず、本文と同じkey形式で保存する（表示時に訳す）。
        java.util.List<String> titles = jdbcTemplate.queryForList(
                "SELECT title FROM t_notification WHERE dedupe_key LIKE ?",
                String.class, "%dispatch-margin-unconfirmed-" + officeId + "-%");
        assertThat(titles).isNotEmpty()
                .allSatisfy(title -> assertThat(title).isEqualTo("[\"dispatchMargin.notify.title\"]"));
    }

    @Test
    void 事業年度末月が未設定なら集計できない() {
        long officeWithoutFiscalMonth = insertOffice("架空未設定事業所1027", null);
        assertThatThrownBy(() -> dispatchMarginService.summary(officeWithoutFiscalMonth, 2026, "LATEST"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getMessageKey())
                                .isEqualTo("dispatchMargin.error.fiscalYearEndMonthMissing"));
    }

    /**
     * 設定を書き、キャッシュを失効させる。putのキャッシュ更新はcommit後のため、
     * rollbackする試験transactionの中ではそのままでは読めない。
     */
    private void putConfig(String key, String value, String description) {
        systemConfigService.put(key, value, description);
        Object target = org.springframework.test.util.AopTestUtils.getTargetObject(systemConfigService);
        java.util.Map<?, ?> cache = (java.util.Map<?, ?>) org.springframework.test.util.ReflectionTestUtils.getField(target, "cache");
        if (cache != null) {
            cache.clear();
        }
        org.springframework.test.util.ReflectionTestUtils.setField(target, "loaded", false);
    }

    // ===== データ準備（すべて架空） =====

    private DispatchMarginDtos.ConfirmRequest confirmRequest() {
        DispatchMarginDtos.ConfirmRequest request = new DispatchMarginDtos.ConfirmRequest();
        request.setDispatchOfficeId(officeId);
        request.setFiscalYear(2026);
        request.setWorkerCountBasis("JUNE1");
        request.setAgreementFlag(false);
        return request;
    }

    private long insertOffice(String name, Integer fiscalYearEndMonth) {
        jdbcTemplate.update("INSERT INTO m_dispatch_office "
                        + "(tenant_id, name, fiscal_year_end_month, default_flag, status, version, deleted_flag) "
                        + "VALUES ('default', ?, ?, 0, 'ACTIVE', 0, 0)",
                name, fiscalYearEndMonth);
        return jdbcTemplate.queryForObject(
                "SELECT id FROM m_dispatch_office WHERE name=?", Long.class, name);
    }

    private long insertEngineer(String name) {
        jdbcTemplate.update("INSERT INTO t_engineer (tenant_id, full_name, employment_type, status) "
                + "VALUES ('default', ?, '正社員', 'Bench')", name);
        return jdbcTemplate.queryForObject(
                "SELECT id FROM t_engineer WHERE full_name=?", Long.class, name);
    }

    private long insertCustomer(String name) {
        jdbcTemplate.update("INSERT INTO m_customer (company_name) VALUES (?)", name);
        return jdbcTemplate.queryForObject(
                "SELECT id FROM m_customer WHERE company_name=?", Long.class, name);
    }

    private long insertContract(long engineerId, long customerId, String contractType, long office) {
        jdbcTemplate.update("INSERT INTO t_project (project_name, customer_id) VALUES (?, ?)",
                "架空案件" + engineerId + contractType + office, customerId);
        Long projectId = jdbcTemplate.queryForObject(
                "SELECT MAX(id) FROM t_project WHERE customer_id=?", Long.class, customerId);
        jdbcTemplate.update("INSERT INTO t_contract "
                        + "(tenant_id, engineer_id, project_id, customer_id, contract_type, start_date, end_date, "
                        + "status, selling_price, cost_price) "
                        + "VALUES ('default', ?, ?, ?, ?, '2026-04-01', '2027-12-31', '稼動中', 100, 50)",
                engineerId, projectId, customerId, contractType);
        Long contractId = jdbcTemplate.queryForObject(
                "SELECT MAX(id) FROM t_contract WHERE engineer_id=?", Long.class, engineerId);
        jdbcTemplate.update("INSERT INTO t_contract_compliance_profile "
                        + "(tenant_id, contract_id, dispatch_office_id, version, deleted_flag) "
                        + "VALUES ('default', ?, ?, 0, 0)",
                contractId, office);
        return contractId;
    }

    private long insertWorkRecord(long contractId, String month, int hours, long billing, String status) {
        jdbcTemplate.update("INSERT INTO t_work_record "
                        + "(contract_id, work_month, actual_hours, billing_amount, status, version) "
                        + "VALUES (?, ?, ?, ?, ?, 0)",
                contractId, month, hours, billing, status);
        return jdbcTemplate.queryForObject(
                "SELECT id FROM t_work_record WHERE contract_id=? AND work_month=?",
                Long.class, contractId, month);
    }

    private void insertWage(long engineerId, Long contractId, String month, long amount, int hours) {
        jdbcTemplate.update("INSERT INTO t_dispatch_wage_monthly "
                        + "(tenant_id, engineer_id, contract_id, target_month, wage_amount, labor_hours, "
                        + "source, version, deleted_flag) "
                        + "VALUES ('default', ?, ?, ?, ?, ?, 'MANUAL', 0, 0)",
                engineerId, contractId, month, amount, hours);
    }

    private long insertAgreement(long office, String validTo) {
        jdbcTemplate.update("INSERT INTO m_labor_agreement "
                        + "(tenant_id, dispatch_office_id, target_scope, valid_from, valid_to, "
                        + "counterparty_type, status, version, deleted_flag) "
                        + "VALUES ('default', ?, '架空の対象範囲', '2026-04-01', ?, "
                        + "'MAJORITY_REPRESENTATIVE', 'ACTIVE', 0, 0)",
                office, validTo);
        return jdbcTemplate.queryForObject(
                "SELECT MAX(id) FROM m_labor_agreement WHERE dispatch_office_id=?", Long.class, office);
    }

    private int countWages(long engineerId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_dispatch_wage_monthly WHERE engineer_id=? AND deleted_flag=0",
                Integer.class, engineerId);
        return count == null ? 0 : count;
    }

    @Test
    void 同じ要員と月の賃金を2回登録すると409になり1行だけ残る() {
        DispatchMarginDtos.WageSaveRequest request = new DispatchMarginDtos.WageSaveRequest();
        request.setEngineerId(engineer1);
        request.setTargetMonth("2027-06");
        request.setWageAmount(new java.math.BigDecimal("300000"));
        request.setLaborHours(new java.math.BigDecimal("160"));
        dispatchMarginService.createWage(request);
        assertThatThrownBy(() -> dispatchMarginService.createWage(request))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(409);
                    assertThat(e.getMessageKey()).isEqualTo("dispatchMargin.error.duplicateWage");
                });
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM t_dispatch_wage_monthly "
                + "WHERE engineer_id=? AND target_month='2027-06' AND deleted_flag=0", Integer.class, engineer1))
                .isEqualTo(1);
    }
}
