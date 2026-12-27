package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.dto.dispatch.DispatchAnnualReportDtos;
import com.ses.service.DispatchAnnualReportService;
import com.ses.service.dispatch.DispatchAnnualReportExcelService;
import com.ses.test.TenantTestSecurity;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayInputStream;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 事業報告書（様式第11号）の集計（#1028）。
 * 要員3人（無期1・有期2。うち1人は年度途中で終了）、派遣先2か所、業務2種類の
 * 見本で全部の欄が手計算と一致すること、不足で確定できないこと、確定後の変更
 * 知らせと旧版不変、実績なし年度、期限通知と提出済み、権限403、
 * Excelの文字列が数式にならないことを確かめる。人名・会社名はすべて架空。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class DispatchAnnualReportServiceImplTest {

    @Autowired
    private DispatchAnnualReportService service;
    @Autowired
    private DispatchAnnualReportExcelService excelService;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    private long officeId;
    private long engineerA;
    private long engineerB;
    private long engineerC;
    private long contractA;
    private long contractB;
    private long contractC;
    private long customerX;
    private long customerY;

    @BeforeEach
    void setUp() {
        TenantTestSecurity.bindAs("default", "HR");
        // 他の試験が残した派遣契約（事業所未設定）を不足一覧に混ぜない。rollbackで戻る。
        jdbcTemplate.update("UPDATE t_contract SET contract_type='準委任' WHERE contract_type='派遣'");
        officeId = insertOffice("架空本社事業所1028", 3);
        engineerA = insertEngineer("架空要員甲1028");
        engineerB = insertEngineer("架空要員乙1028");
        engineerC = insertEngineer("架空要員丙1028");
        customerX = insertCustomer("架空派遣先甲1028", 1);
        customerY = insertCustomer("架空派遣先乙1028", 0);
        long workplaceX = insertWorkplace(customerX, "架空就業事業所甲1028");
        long workplaceY = insertWorkplace(customerY, "架空就業事業所乙1028");
        contractA = insertContract(engineerA, customerX, workplaceX, "10",
                "2026-04-01", "2027-12-31");
        contractB = insertContract(engineerB, customerY, workplaceY, "25",
                "2026-04-01", "2027-06-30");
        contractC = insertContract(engineerC, customerX, workplaceX, "10",
                "2026-04-01", "2026-09-30");
        insertEmployment(engineerA, "INDEFINITE", "2024-04-01", null, "2024-04-01", null, 1);
        insertEmployment(engineerB, "FIXED_TERM", "2026-04-01", "2027-06-30",
                "2026-04-01", null, 1);
        insertEmployment(engineerC, "FIXED_TERM", "2025-04-01", "2026-09-30",
                "2025-04-01", "2026-09-30", 0);
        // 2026-04の実績と賃金。料金は税抜き前提で税込み換算（10%）される。
        insertWorkRecord(contractA, "2026-04", 160, 640000);
        insertWorkRecord(contractC, "2026-04", 160, 640000);
        insertWorkRecord(contractB, "2026-04", 160, 320000);
        insertWage(engineerA, contractA, "2026-04", 320000, 160);
        insertWage(engineerC, contractC, "2026-04", 320000, 160);
        insertWage(engineerB, contractB, "2026-04", 160000, 160);
        // 稼働の無い月は0時間の実績と賃金を作る（実績行の無い月は不足になる）。
        fillZeroMonths(engineerA, contractA, "2026-05", "2027-03");
        fillZeroMonths(engineerB, contractB, "2026-05", "2027-03");
        fillZeroMonths(engineerC, contractC, "2026-05", "2026-09");
        // 訓練: Aのキャリアアップ2回（同じ訓練・実人数1）、Bの安全衛生、A・Bのその他
        insertTraining(contractA, engineerA, "2026-06-01", 480, "架空訓練甲1028",
                "OFF_JT", 1, 1, "CAREER_PLAN");
        insertTraining(contractA, engineerA, "2026-07-01", 240, "架空訓練甲1028",
                "OFF_JT", 1, 1, "CAREER_PLAN");
        insertTraining(contractB, engineerB, "2026-05-01", 90, "架空安全衛生1028",
                "OFF_JT", 1, 1, "SAFETY_HEALTH");
        insertTraining(contractA, engineerA, "2026-08-01", 100, "架空その他訓練1028",
                "OJT", 1, 1, "OTHER");
        insertTraining(contractB, engineerB, "2026-08-02", 100, "架空その他訓練1028",
                "OJT", 1, 1, "OTHER");
        // 相談: A・Bが希望して実施
        insertConsulting(contractA, engineerA, "2026-07-25", "2026-08-01");
        insertConsulting(contractB, engineerB, "2027-01-10", "2027-01-20");
        // 雇用安定措置: Bに希望聴取と1号・4号（教育訓練）の2措置
        insertStability(contractB, engineerB, "HEARING", "2027-01-15", null, null, "B", null);
        insertStability(contractB, engineerB, "MEASURE", null, "DIRECT_HIRE_REQUEST",
                "2027-02-01", "B", 0);
        insertStability(contractB, engineerB, "MEASURE", null, "CONTINUED_EMPLOYMENT_TRAINING",
                "2027-02-15", "B", null);
    }

    @AfterEach
    void tearDown() {
        TenantTestSecurity.clear();
    }

    private DispatchAnnualReportDtos.SaveRequest request() {
        DispatchAnnualReportDtos.SaveRequest request = new DispatchAnnualReportDtos.SaveRequest();
        request.setDispatchOfficeId(officeId);
        request.setFiscalYear(2026);
        Map<String, String> manual = new LinkedHashMap<>();
        manual.put("allWorkers", "5");
        manual.put("contractingSales", "0");
        manual.put("trainingCategory", "1");
        manual.put("informationMethod", "インターネット");
        request.setManual(manual);
        request.setVersion(service.summary(officeId, 2026).getDraftVersion());
        return request;
    }

    private DispatchAnnualReportDtos.Summary summaryWithManual() {
        return service.saveDraft(request());
    }

    private String cell(DispatchAnnualReportDtos.Summary summary, String fieldKey) {
        return summary.getFaces().stream()
                .flatMap(face -> face.getCells().stream())
                .filter(cell -> fieldKey.equals(cell.getFieldKey()))
                .map(DispatchAnnualReportDtos.Cell::getValue)
                .findFirst().orElse(null);
    }

    private DispatchAnnualReportDtos.Cell cellDto(DispatchAnnualReportDtos.Summary summary,
                                                  String fieldKey) {
        return summary.getFaces().stream()
                .flatMap(face -> face.getCells().stream())
                .filter(cell -> fieldKey.equals(cell.getFieldKey()))
                .findFirst().orElse(null);
    }

    @Test
    void 見本の全部の欄が手計算と一致する() {
        DispatchAnnualReportDtos.Summary summary = summaryWithManual();
        assertThat(summary.getPeriodStartDate()).isEqualTo(LocalDate.of(2026, 4, 1));
        assertThat(summary.getPeriodEndDate()).isEqualTo(LocalDate.of(2027, 3, 31));
        assertThat(summary.getJune1AsOfDate()).isEqualTo(LocalDate.of(2027, 6, 1));
        assertThat(summary.getFormYear()).isEqualTo(2027);
        assertThat(summary.isNoResult()).isFalse();
        assertThat(summary.getMissing()).isEmpty();
        assertThat(summary.isConfirmable()).isTrue();

        // 第2面（1）人数は年度末日。年度途中で終わったCは入らない
        assertThat(cell(summary, "2.1.all")).isEqualTo("5");
        assertThat(cell(summary, "2.1.total.total")).isEqualTo("2");
        assertThat(cell(summary, "2.1.indefinite.total")).isEqualTo("1");
        assertThat(cell(summary, "2.1.indefinite.over1y")).isEqualTo("1");
        assertThat(cell(summary, "2.1.indefinite.over1yProspect")).isEqualTo("1");
        assertThat(cell(summary, "2.1.fixed.total")).isEqualTo("1");
        assertThat(cell(summary, "2.1.fixed.under1y")).isEqualTo("1");
        assertThat(cell(summary, "2.1.fixed.under1yProspect")).isEqualTo("1");
        assertThat(cell(summary, "2.1.daily")).isEqualTo("0");
        // （2）売上高は税込み: (640000+640000+320000)*1.1
        assertThat(cell(summary, "2.2.sales")).isEqualTo("1760000");
        // （5）派遣先事業所数・契約件数・上位
        assertThat(cell(summary, "2.5.workplaceCount")).isEqualTo("2");
        assertThat(cell(summary, "2.5.contractCount")).isEqualTo("3");
        assertThat(cell(summary, "2.5.topCustomer.1")).contains("架空派遣先甲1028");
        // （6）第2面訓練: 安全衛生1.5時間、その他は200分÷2人=1.666→1.7
        assertThat(cell(summary, "2.6.safety.1")).contains("受講した派遣労働者数 1人")
                .contains("1.5時間");
        assertThat(cell(summary, "2.6.other.1")).contains("受講した派遣労働者数 2人")
                .contains("1.7時間");
        // （7）紹介予定は既定0
        assertThat(cell(summary, "2.7.applications")).isEqualTo("0");
        // （8）雇用安定措置: Bは対象1、1号と4号教育訓練の両方に1
        assertThat(cell(summary, "2.8.B.target")).isEqualTo("1");
        assertThat(cell(summary, "2.8.B.measure1")).isEqualTo("1");
        assertThat(cell(summary, "2.8.B.measure4Training")).isEqualTo("1");
        assertThat(cell(summary, "2.8.B.none")).isEqualTo("0");
        assertThat(cell(summary, "2.8.TOTAL.target")).isEqualTo("1");

        // 第3面 業務別: 10は料金35200・賃金16000、25は料金17600・賃金8000
        assertThat(cell(summary, "3.9.10.feeAverage")).isEqualTo("35200");
        assertThat(cell(summary, "3.9.10.wageAverage")).isEqualTo("16000");
        assertThat(cell(summary, "3.9.10.wageAgreementIndefinite")).isEqualTo("16000");
        assertThat(cell(summary, "3.9.25.feeAverage")).isEqualTo("17600");
        assertThat(cell(summary, "3.9.25.wageAverage")).isEqualTo("8000");
        // 全業務平均は単純平均
        assertThat(cell(summary, "3.9.all.feeAverage")).isEqualTo("26400");
        assertThat(cell(summary, "3.9.all.wageAverage")).isEqualTo("12000");

        // 第6面 相談: 全派遣労働者3人（退職者含む）、希望2・実施2
        assertThat(cell(summary, "6.11.consulting.all.total")).isEqualTo("3");
        assertThat(cell(summary, "6.11.consulting.all.indefinite")).isEqualTo("1");
        assertThat(cell(summary, "6.11.consulting.all.fixed")).isEqualTo("2");
        assertThat(cell(summary, "6.11.consulting.requested.total")).isEqualTo("2");
        assertThat(cell(summary, "6.11.consulting.implemented.total")).isEqualTo("2");
        // キャリアアップ訓練: Aが2回で延べ12時間・実人数1、3年目
        assertThat(cell(summary, "6.11.course.1")).contains("実施時間の総計 12時間")
                .contains("受講者の実人数 1人");
        assertThat(cell(summary, "6.11.year3")).contains("12時間 / 1人 / 12時間");
        assertThat(cell(summary, "6.11.years1to3")).contains("12時間 / 1人 / 12時間");
        // 年8時間不足: B（1年以上見込みで訓練0時間）
        assertThat(summary.getTrainingShortfalls())
                .extracting(DispatchAnnualReportDtos.TrainingShortfall::getEngineerId)
                .containsExactly(engineerB);

        // 第7面 6月1日: A・Bの2人。Bは通算1年以上（2026-04-01から）
        assertThat(cell(summary, "7.1.total")).isEqualTo("2");
        assertThat(cell(summary, "7.1.over1y.total")).isEqualTo("2");
        assertThat(cell(summary, "7.1.over1y.indefinite")).isEqualTo("1");
        assertThat(cell(summary, "7.1.over1y.indefiniteAgreement")).isEqualTo("1");
        assertThat(cell(summary, "7.1.over1y.fixed")).isEqualTo("1");
        assertThat(cell(summary, "7.1.business.10.total")).isEqualTo("1");
        assertThat(cell(summary, "7.1.business.25.total")).isEqualTo("1");
        // 第9面 保険: 雇用見込み1年以上・無期1人、有期1人
        assertThat(cell(summary, "9.3.employment.over1y.indefinite")).isEqualTo("1");
        assertThat(cell(summary, "9.3.employment.over1y.fixed")).isEqualTo("1");
        assertThat(cell(summary, "9.3.health.over1y.fixed")).isEqualTo("1");

        // 元の一覧の件数が表の数字と合う
        DispatchAnnualReportDtos.Cell total = cellDto(summary, "2.1.total.total");
        assertThat(total.getSourceCount()).isEqualTo(2);
        assertThat(cellDto(summary, "7.1.total").getSourceCount()).isEqualTo(2);

        // 関係派遣先: Xが関係派遣先で320時間、全部480時間 → 66.6%
        assertThat(summary.getRelatedClient().getTotalHours()).isEqualByComparingTo("480");
        assertThat(summary.getRelatedClient().getRelatedHours()).isEqualByComparingTo("320");
        assertThat(summary.getRelatedClient().getRatioPercent()).isEqualByComparingTo("66.6");
        assertThat(summary.getRelatedClient().isOverLimit()).isFalse();

        // 期限: 様式第11号2027-06-30、他2つは2027-06-30（年度末2027-03-31+3か月）
        assertThat(summary.getDeadlines()).hasSize(3);
        assertThat(summary.getDeadlines().get(0).getDeadline())
                .isEqualTo(LocalDate.of(2027, 6, 30));
        assertThat(summary.getDeadlines().get(1).getDeadline())
                .isEqualTo(LocalDate.of(2027, 6, 30));
        assertThat(summary.getDeadlines().get(2).getDeadline())
                .isEqualTo(LocalDate.of(2027, 6, 30));
    }

    @Test
    void 六月一日に始まった人と五月三十一日に終わった人の数え方() {
        long engineerD = insertEngineer("架空要員丁1028");
        long engineerE = insertEngineer("架空要員戊1028");
        long workplaceX = jdbcTemplate.queryForObject(
                "SELECT id FROM m_workplace WHERE customer_id=?", Long.class, customerX);
        insertContract(engineerD, customerX, workplaceX, "10", "2027-06-01", "2027-12-31");
        insertContract(engineerE, customerX, workplaceX, "10", "2026-04-01", "2027-05-31");
        insertEmployment(engineerD, "FIXED_TERM", "2027-06-01", "2027-12-31",
                "2027-06-01", null, 1);
        insertEmployment(engineerE, "FIXED_TERM", "2026-04-01", "2027-05-31",
                "2026-04-01", null, 1);
        DispatchAnnualReportDtos.Summary summary = summaryWithManual();
        // 6月1日に始まったDは入り、5月31日に終わったEは入らない（A・B・Dの3人）
        assertThat(cell(summary, "7.1.total")).isEqualTo("3");
        assertThat(cellDto(summary, "7.1.total").getSourceItems())
                .extracting(DispatchAnnualReportDtos.SourceItem::getId)
                .contains(engineerD).doesNotContain(engineerE);
    }

    @Test
    void 二号措置の結果が就業した人だけうち就業に数える() {
        // #1112: 結果「就業した」と旧・完全一致「就業」は数える
        insertStability(contractA, engineerA, "MEASURE", null, "NEW_DISPATCH_DESTINATION",
                "2026-11-20", "B", null, "就業した");
        insertStability(contractC, engineerC, "MEASURE", null, "NEW_DISPATCH_DESTINATION",
                "2026-08-20", "B", null, "就業");
        DispatchAnnualReportDtos.Summary summary = summaryWithManual();
        assertThat(cell(summary, "2.8.B.measure2")).isEqualTo("2");
        assertThat(cell(summary, "2.8.B.measure2Started")).isEqualTo("2");
        assertThat(cell(summary, "2.8.TOTAL.measure2Started")).isEqualTo("2");
        assertThat(summary.getMissing())
                .extracting(DispatchAnnualReportDtos.Missing::getKind)
                .doesNotContain("MISSING_MEASURE2_OUTCOME");
    }

    @Test
    void 就業に至らなかったと結果なしと区分なし聴取は不足に出て数えない() {
        // #1113: 「就業に至らなかった」はうち就業に入らない（旧・完全一致は判定可）
        insertStability(contractB, engineerB, "MEASURE", null, "NEW_DISPATCH_DESTINATION",
                "2026-11-20", "B", null, "就業に至らなかった");
        // #1112: 結果が自由文のまま／無い2号措置は不足一覧に出る
        insertStability(contractC, engineerC, "MEASURE", null, "NEW_DISPATCH_DESTINATION",
                "2026-08-20", "B", null, "新しい派遣先で就業する予定");
        // #1101: 見込みの期間の区分が無い希望聴取も不足一覧に出る
        insertStability(contractA, engineerA, "HEARING", "2026-10-01", null, null, null, null);
        DispatchAnnualReportDtos.Summary summary = summaryWithManual();
        assertThat(cell(summary, "2.8.B.measure2")).isEqualTo("2");
        assertThat(cell(summary, "2.8.B.measure2Started")).isEqualTo("0");
        assertThat(cell(summary, "2.8.TOTAL.measure2Started")).isEqualTo("0");
        // 区分なし聴取のAは計の対象には入るが内訳には入らず、不足で確定を止める
        assertThat(cell(summary, "2.8.TOTAL.target")).isEqualTo("3");
        assertThat(summary.getMissing())
                .extracting(DispatchAnnualReportDtos.Missing::getKind)
                .contains("MISSING_MEASURE2_OUTCOME", "MISSING_EXPECTED_BAND");
        assertThat(summary.isConfirmable()).isFalse();
    }

    @Test
    void 分類の無い契約と手入力の不足で確定できない() {
        jdbcTemplate.update(
                "UPDATE t_contract_compliance_profile SET business_classification_code=NULL "
                        + "WHERE contract_id=?", contractB);
        DispatchAnnualReportDtos.Summary summary = service.summary(officeId, 2026);
        assertThat(summary.getMissing())
                .extracting(DispatchAnnualReportDtos.Missing::getKind)
                .contains("MISSING_CLASSIFICATION", "MISSING_MANUAL");
        assertThat(summary.isConfirmable()).isFalse();
        assertThatThrownBy(() -> service.confirm(request()))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(409));
        // 分類の無い契約の一覧にも出る
        assertThat(service.classificationOptions(officeId, 2026).getUnclassifiedContracts())
                .extracting(DispatchAnnualReportDtos.SourceItem::getId)
                .containsExactly(contractB);
    }

    @Test
    void 手修正は理由付きで計算値と並べて残る() {
        DispatchAnnualReportDtos.SaveRequest request = request();
        DispatchAnnualReportDtos.Adjustment adjustment =
                new DispatchAnnualReportDtos.Adjustment();
        adjustment.setFieldKey("2.2.sales");
        adjustment.setValue("1700000");
        adjustment.setReason("決算後の金額に合わせた（架空）");
        request.setAdjustments(List.of(adjustment));
        DispatchAnnualReportDtos.Summary summary = service.saveDraft(request);
        DispatchAnnualReportDtos.Cell sales = cellDto(summary, "2.2.sales");
        assertThat(sales.getValue()).isEqualTo("1700000");
        assertThat(sales.getComputedValue()).isEqualTo("1760000");
        assertThat(sales.getAdjustmentReason()).contains("決算後");
        // 理由の無い手修正は受け付けない
        adjustment.setReason(" ");
        assertThatThrownBy(() -> service.saveDraft(request))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(400));
    }

    @Test
    void 確定後に元の記録が変わると知らせが出て確定した数字は変わらない() {
        summaryWithManual();
        DispatchAnnualReportDtos.Snapshot snapshot = service.confirm(request());
        assertThat(snapshot.getVersionNo()).isEqualTo(1);
        assertThat(snapshot.getFormYear()).isEqualTo(2027);
        assertThat(snapshot.isSourceChanged()).isFalse();
        jdbcTemplate.update("UPDATE t_work_record SET actual_hours=160, billing_amount=640000 "
                + "WHERE contract_id=? AND work_month='2026-05'", contractA);
        List<DispatchAnnualReportDtos.Snapshot> snapshots =
                service.listSnapshots(officeId, 2026);
        assertThat(snapshots).hasSize(1);
        assertThat(snapshots.get(0).isSourceChanged()).isTrue();
        String sales = snapshots.get(0).getFaces().stream()
                .flatMap(face -> face.getCells().stream())
                .filter(cell -> "2.2.sales".equals(cell.getFieldKey()))
                .map(DispatchAnnualReportDtos.Cell::getValue)
                .findFirst().orElse(null);
        assertThat(sales).isEqualTo("1760000");
    }

    @Test
    void 組織単位をhashへ足す前の確定版は版を上げただけでは知らせが出ない() throws Exception {
        // #1531: #1521 で組織単位をhashへ足したため、旧計算式で確定した版が
        // 上げた直後に「変わっています」になっていた。旧hashを再現して確かめる。
        DispatchAnnualReportDtos.SaveRequest req = request();
        service.confirm(req);
        Object impl = org.springframework.test.util.AopTestUtils.getTargetObject(service);
        var aggregate = impl.getClass().getDeclaredMethod("aggregate",
                Long.class, int.class, Map.class, List.class);
        aggregate.setAccessible(true);
        Object agg = aggregate.invoke(impl, officeId, 2026, req.getManual(), req.getAdjustments());
        var sourceHash = java.util.Arrays.stream(impl.getClass().getDeclaredMethods())
                .filter(m -> m.getName().equals("sourceHash")).findFirst().orElseThrow();
        sourceHash.setAccessible(true);
        String legacyHash = (String) sourceHash.invoke(impl, agg, false);
        jdbcTemplate.update("UPDATE t_dispatch_annual_report_snapshot SET source_hash=? "
                + "WHERE dispatch_office_id=? AND fiscal_year=2026", legacyHash, officeId);

        assertThat(service.listSnapshots(officeId, 2026).get(0).isSourceChanged()).isFalse();

        // 元の記録が実際に変われば、旧版でも知らせは出る。
        jdbcTemplate.update("UPDATE t_work_record SET actual_hours=160 "
                + "WHERE contract_id=? AND work_month='2026-05'", contractA);
        assertThat(service.listSnapshots(officeId, 2026).get(0).isSourceChanged()).isTrue();
    }

    @Test
    void 実績が無い年度でも零と実績無で確定できる() {
        long emptyOffice = insertOffice("架空空事業所1028", 3);
        DispatchAnnualReportDtos.SaveRequest request = new DispatchAnnualReportDtos.SaveRequest();
        request.setDispatchOfficeId(emptyOffice);
        request.setFiscalYear(2026);
        request.setManual(Map.of("allWorkers", "1", "contractingSales", "0"));
        DispatchAnnualReportDtos.Summary summary = service.saveDraft(request);
        assertThat(summary.isNoResult()).isTrue();
        assertThat(summary.getNoResultLabel()).isEqualTo("労働者派遣事業の実績無");
        assertThat(cell(summary, "2.2.sales")).isEqualTo("0");
        request.setVersion(summary.getDraftVersion());
        DispatchAnnualReportDtos.Snapshot snapshot = service.confirm(request);
        assertThat(snapshot.isNoResult()).isTrue();
    }

    @Test
    void 期限の通知が段階ごとに出て提出済みにすると止まる() {
        insertUser("架空管理者1028", "管理者");
        insertUser("架空人事1028", "HR");
        summaryWithManual();
        // 期限2027-06-30の60日前
        int notified = service.notifyReportDeadlines(LocalDate.of(2027, 5, 1));
        assertThat(notified).isGreaterThan(0);
        // #1215: 題名は生成時の言語で解決せず、本文と同じkey形式で保存する（表示時に訳す）。
        java.util.List<String> titles = jdbcTemplate.queryForList(
                "SELECT title FROM t_notification WHERE dedupe_key LIKE ?",
                String.class, "dispatch-report-deadline-" + officeId + "-%");
        assertThat(titles).isNotEmpty()
                .allSatisfy(title -> assertThat(title).isEqualTo("[\"dispatchReport.notify.title\"]"));
        // 提出済みを人が記録すると、その報告の通知は止まる
        DispatchAnnualReportDtos.SubmissionRequest submission =
                new DispatchAnnualReportDtos.SubmissionRequest();
        submission.setDispatchOfficeId(officeId);
        submission.setFiscalYear(2026);
        submission.setReportKind("FORM11");
        submission.setSubmittedDate(LocalDate.now().minusDays(1));
        submission.setReceiptNumber("架空受付1028");
        DispatchAnnualReportDtos.Deadline deadline = service.recordSubmission(submission);
        assertThat(deadline.isSubmitted()).isTrue();
        assertThat(deadline.getReceiptNumber()).isEqualTo("架空受付1028");
        int after = service.notifyReportDeadlines(LocalDate.of(2027, 5, 31));
        // 30日前は残り2報告分だけ（提出済みの様式第11号は出ない）
        Integer form11Notifications = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE dedupe_key LIKE ?",
                Integer.class, "dispatch-report-deadline-" + officeId + "-FORM11-2026-30");
        assertThat(form11Notifications).isZero();
        assertThat(after).isGreaterThan(0);
    }

    /**
     * #1218: ちょうど60日前の朝に止まっていても、59日前に60日段階として1回だけ出る。
     * 同じ段階で再実行しても増えず、30日以内に入れば30日段階が別に出る。
     */
    @Test
    void 段階の日を過ぎてからでもその段階の通知が1回だけ出る() {
        insertUser("架空管理者1218", "管理者");
        // 期限2027-06-30（様式第11号・第12号・第12号-2とも）の59日前
        int notified = service.notifyReportDeadlines(LocalDate.of(2027, 5, 2));
        assertThat(notified).isGreaterThan(0);
        Integer stage60 = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE dedupe_key LIKE ?",
                Integer.class, "dispatch-report-deadline-" + officeId + "-FORM11-2026-60%");
        assertThat(stage60).isGreaterThan(0);

        // 同じ段階のうちに再実行しても増えない（dedupe keyは従来の -60 を流用）
        service.notifyReportDeadlines(LocalDate.of(2027, 5, 3));
        Integer stage60Again = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE dedupe_key LIKE ?",
                Integer.class, "dispatch-report-deadline-" + officeId + "-FORM11-2026-60%");
        assertThat(stage60Again).isEqualTo(stage60);

        // 29日前は30日段階として別に出る
        service.notifyReportDeadlines(LocalDate.of(2027, 6, 1));
        Integer stage30 = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE dedupe_key LIKE ?",
                Integer.class, "dispatch-report-deadline-" + officeId + "-FORM11-2026-30%");
        assertThat(stage30).isGreaterThan(0);
    }

    /** #1218: 期限を過ぎても未提出なら30日以内に1回だけ知らせる。大きく過ぎた分は出さない。 */
    @Test
    void 期限後も未提出なら1回だけ知らせ大きく過ぎたら出さない() {
        insertUser("架空管理者1218b", "管理者");
        // 期限2027-06-30の5日後
        service.notifyReportDeadlines(LocalDate.of(2027, 7, 5));
        Integer overdue = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE dedupe_key LIKE ?",
                Integer.class, "dispatch-report-deadline-" + officeId + "-FORM11-2026-overdue%");
        assertThat(overdue).isGreaterThan(0);
        String message = jdbcTemplate.queryForObject(
                "SELECT message FROM t_notification WHERE dedupe_key LIKE ? LIMIT 1",
                String.class, "dispatch-report-deadline-" + officeId + "-FORM11-2026-overdue%");
        assertThat(message).contains("dispatchReport.notify.overdueMessage");

        // 再実行しても増えない
        service.notifyReportDeadlines(LocalDate.of(2027, 7, 6));
        Integer overdueAgain = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE dedupe_key LIKE ?",
                Integer.class, "dispatch-report-deadline-" + officeId + "-FORM11-2026-overdue%");
        assertThat(overdueAgain).isEqualTo(overdue);

        // 期限から31日を過ぎた分は新たに出さない（旧年度分の一斉通知を防ぐ上限）
        service.notifyReportDeadlines(LocalDate.of(2027, 7, 31));
        Integer overdueLater = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE dedupe_key LIKE ?",
                Integer.class, "dispatch-report-deadline-" + officeId + "-FORM11-2026-overdue%");
        assertThat(overdueLater).isEqualTo(overdue);
    }

    @Test
    void 管理者とHR以外は403() {
        DispatchAnnualReportDtos.SaveRequest request = request();
        for (String role : List.of("マネージャー", "営業")) {
            TenantTestSecurity.bindAs("default", role);
            assertThatThrownBy(() -> service.summary(officeId, 2026))
                    .isInstanceOfSatisfying(BusinessException.class,
                            e -> assertThat(e.getCode()).isEqualTo(403));
            assertThatThrownBy(() -> service.confirm(request))
                    .isInstanceOfSatisfying(BusinessException.class,
                            e -> assertThat(e.getCode()).isEqualTo(403));
        }
    }

    @Test
    void Excelの文字列が数式として動かず監査ログに残る() throws Exception {
        DispatchAnnualReportDtos.SaveRequest request = request();
        DispatchAnnualReportDtos.Adjustment adjustment =
                new DispatchAnnualReportDtos.Adjustment();
        adjustment.setFieldKey("5.10.note");
        adjustment.setValue("=1+1");
        adjustment.setReason("架空の手修正");
        request.setAdjustments(List.of(adjustment));
        request.setVersion(service.saveDraft(request).getDraftVersion());
        DispatchAnnualReportDtos.Snapshot snapshot = service.confirm(request);
        byte[] excel = excelService.export(service.requireSnapshotForExport(snapshot.getId()));
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(excel))) {
            boolean found = false;
            var sheet = workbook.getSheetAt(0);
            for (var row : sheet) {
                for (var cell : row) {
                    assertThat(cell.getCellType()).isNotEqualTo(CellType.FORMULA);
                    if (cell.getCellType() == CellType.STRING
                            && "'=1+1".equals(cell.getStringCellValue())) {
                        found = true;
                    }
                }
            }
            assertThat(found).isTrue();
            assertThat(sheet.getRow(0).getCell(0).getStringCellValue())
                    .contains("書き写し用です");
        }
        Integer auditCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_audit_log WHERE uri LIKE ?",
                Integer.class, "%annual-report/snapshots/" + snapshot.getId() + "/excel%");
        assertThat(auditCount).isGreaterThan(0);
    }

    private void assertNotConfirmable(String kind, long contractId) {
        DispatchAnnualReportDtos.SaveRequest request = request();
        assertThat(service.summary(officeId, 2026).getMissing()).anySatisfy(m -> {
            assertThat(m.getKind()).isEqualTo(kind);
            assertThat(m.getContractId()).isEqualTo(contractId);
        });
        assertThatThrownBy(() -> service.confirm(request))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getMessageKey())
                                .isEqualTo("dispatchReport.error.notConfirmable"));
    }

    @Test
    void 派遣元事業所の無い契約とprofileの無い契約は不足に出て確定できない() {
        jdbcTemplate.update("UPDATE t_contract_compliance_profile SET dispatch_office_id=NULL "
                + "WHERE contract_id=?", contractB);
        assertNotConfirmable("MISSING_OFFICE", contractB);
        jdbcTemplate.update("DELETE FROM t_contract_compliance_profile WHERE contract_id=?", contractB);
        assertNotConfirmable("MISSING_OFFICE", contractB);
    }

    @Test
    void 実績行の無い月は不足に出て準備中の契約は対象にしない() {
        jdbcTemplate.update("DELETE FROM t_work_record WHERE contract_id=? "
                + "AND work_month IN ('2026-08','2027-01')", contractA);
        assertNotConfirmable("MISSING_RECORD", contractA);
        assertThat(service.summary(officeId, 2026).getMissing())
                .filteredOn(m -> "MISSING_RECORD".equals(m.getKind())).singleElement()
                .satisfies(m -> assertThat(m.getDetail()).contains("2026-08、2027-01"));
        jdbcTemplate.update("UPDATE t_contract SET status='準備中' WHERE id=?", contractA);
        assertThat(service.summary(officeId, 2026).getMissing())
                .noneMatch(m -> "MISSING_RECORD".equals(m.getKind()));
    }

    @Test
    void 分類の決まらない賃金は不足に出て契約を指定すると消える() {
        // 同じ月に分類の違う契約を足し、賃金の契約指定を外す
        long workplaceY = jdbcTemplate.queryForObject(
                "SELECT id FROM m_workplace WHERE customer_id=?", Long.class, customerY);
        long second = insertContract(engineerA, customerY, workplaceY, "25",
                "2026-04-01", "2026-04-30");
        insertWorkRecord(second, "2026-04", 10, 10000);
        jdbcTemplate.update("UPDATE t_dispatch_wage_monthly SET contract_id=NULL "
                + "WHERE engineer_id=? AND target_month='2026-04'", engineerA);
        assertThat(service.summary(officeId, 2026).getMissing())
                .filteredOn(m -> "WAGE_CLASSIFICATION_UNDECIDED".equals(m.getKind()))
                .singleElement().satisfies(m -> {
                    assertThat(m.getEngineerId()).isEqualTo(engineerA);
                    assertThat(m.getTargetMonth()).isEqualTo("2026-04");
                });
        jdbcTemplate.update("UPDATE t_dispatch_wage_monthly SET contract_id=? "
                + "WHERE engineer_id=? AND target_month='2026-04'", contractA, engineerA);
        assertThat(service.summary(officeId, 2026).getMissing())
                .noneMatch(m -> "WAGE_CLASSIFICATION_UNDECIDED".equals(m.getKind()));
    }

    @Test
    void 月の途中で終わった有期の人の料金と賃金が有期の平均に入る() {
        // Cの雇用条件を4月15日で終える。分類10の有期はCだけ
        jdbcTemplate.update("UPDATE t_engineer_dispatch_employment SET valid_to='2026-04-15', "
                + "employment_end_date='2026-04-15', agreement_target_flag=1 WHERE engineer_id=?",
                engineerC);
        DispatchAnnualReportDtos.Summary summary = summaryWithManual();
        assertThat(cell(summary, "3.9.10.feeFixed")).isEqualTo("35200");
        assertThat(cell(summary, "3.9.10.wageFixed")).isEqualTo("16000");
        assertThat(cell(summary, "3.9.10.wageAgreementFixed")).isEqualTo("16000");
    }

    @Test
    void ちょうど1年の有期雇用は1年以上の見込みに数える() {
        jdbcTemplate.update("UPDATE t_engineer_dispatch_employment SET employment_end_date='2027-03-31' "
                + "WHERE engineer_id=?", engineerB);
        DispatchAnnualReportDtos.Summary summary = summaryWithManual();
        assertThat(summary.getTrainingShortfalls())
                .extracting(DispatchAnnualReportDtos.TrainingShortfall::getEngineerId)
                .contains(engineerB);
        assertThat(cell(summary, "2.1.fixed.under1yProspect")).isEqualTo("1");
        assertThat(cell(summary, "9.3.employment.over1y.fixed")).isEqualTo("1");
        // 1日短ければ1年未満
        jdbcTemplate.update("UPDATE t_engineer_dispatch_employment SET employment_end_date='2027-03-30' "
                + "WHERE engineer_id=?", engineerB);
        DispatchAnnualReportDtos.Summary shorter = summaryWithManual();
        assertThat(shorter.getTrainingShortfalls()).isEmpty();
        assertThat(cell(shorter, "9.3.employment.over1y.fixed")).isEqualTo("0");
    }

    @Test
    void 確定後に雇用条件や保険や関係派遣先を直すと知らせが出る() {
        service.confirm(request());
        assertSourceChangedBy("UPDATE t_engineer_dispatch_employment "
                + "SET employment_term_type='FIXED_TERM' WHERE engineer_id=" + engineerA,
                "UPDATE t_engineer_dispatch_employment "
                + "SET employment_term_type='INDEFINITE' WHERE engineer_id=" + engineerA);
        assertSourceChangedBy("UPDATE t_contract_compliance_profile "
                + "SET health_insurance_status='NOT_SUBMITTED' WHERE contract_id=" + contractA,
                "UPDATE t_contract_compliance_profile "
                + "SET health_insurance_status='SUBMITTED' WHERE contract_id=" + contractA);
        assertSourceChangedBy("UPDATE m_customer SET related_dispatch_client_flag=1 WHERE id=" + customerY,
                "UPDATE m_customer SET related_dispatch_client_flag=0 WHERE id=" + customerY);
    }

    private void assertSourceChangedBy(String change, String restore) {
        assertThat(service.listSnapshots(officeId, 2026).get(0).isSourceChanged()).isFalse();
        jdbcTemplate.update(change);
        assertThat(service.listSnapshots(officeId, 2026).get(0).isSourceChanged()).isTrue();
        jdbcTemplate.update(restore);
    }

    @Test
    void 古い版や版なしの下書き保存と確定は409で先の入力を消さない() {
        DispatchAnnualReportDtos.SaveRequest first = request();
        DispatchAnnualReportDtos.SaveRequest openedTogether = request();
        assertThat(first.getVersion()).isNull();
        first.getManual().put("allWorkers", "7");
        DispatchAnnualReportDtos.Summary saved = service.saveDraft(first);
        assertVersionConflict(openedTogether);

        openedTogether.setVersion(saved.getDraftVersion());
        first.setVersion(saved.getDraftVersion());
        first.getManual().put("allWorkers", "8");
        service.saveDraft(first);
        assertVersionConflict(openedTogether);
        assertThatThrownBy(() -> service.confirm(openedTogether))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(409));
        assertThat(cell(service.summary(officeId, 2026), "2.1.all")).isEqualTo("8");
    }

    private void assertVersionConflict(DispatchAnnualReportDtos.SaveRequest request) {
        assertThatThrownBy(() -> service.saveDraft(request))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getMessageKey())
                                .isEqualTo("dispatchReport.error.versionConflict"));
    }

    @Test
    void 提出記録は取り消した後に記録し直せる() {
        DispatchAnnualReportDtos.SubmissionRequest submission =
                new DispatchAnnualReportDtos.SubmissionRequest();
        submission.setDispatchOfficeId(officeId);
        submission.setFiscalYear(2026);
        submission.setReportKind("FORM11");
        submission.setSubmittedDate(LocalDate.now().minusDays(1));
        submission.setReceiptNumber("架空受付1");
        for (int i = 0; i < 2; i++) {
            service.recordSubmission(submission);
            service.deleteSubmission(officeId, 2026, "FORM11");
        }
        submission.setReceiptNumber("架空受付2");
        assertThat(service.recordSubmission(submission).getReceiptNumber()).isEqualTo("架空受付2");
    }

    @Test
    void 範囲外の事業年度は集計も保存も400で止まる() {
        for (int year : new int[]{9999, 0, -1}) {
            assertThatThrownBy(() -> service.summary(officeId, year))
                    .isInstanceOfSatisfying(BusinessException.class, e -> {
                        assertThat(e.getCode()).isEqualTo(400);
                        assertThat(e.getMessageKey())
                                .isEqualTo("dispatchReport.error.fiscalYearRange");
                    });
            DispatchAnnualReportDtos.SaveRequest request = request();
            request.setFiscalYear(year);
            assertThatThrownBy(() -> service.saveDraft(request))
                    .isInstanceOfSatisfying(BusinessException.class,
                            e -> assertThat(e.getCode()).isEqualTo(400));
            assertThatThrownBy(() -> service.confirm(request))
                    .isInstanceOfSatisfying(BusinessException.class,
                            e -> assertThat(e.getCode()).isEqualTo(400));
        }
        // 空欄が0として届く経路（分類・確定版一覧・提出取消）も同じく400（#1117）。
        assertThatThrownBy(() -> service.classificationOptions(officeId, 0))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(400));
        assertThatThrownBy(() -> service.listSnapshots(officeId, 0))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(400));
        assertThatThrownBy(() -> service.deleteSubmission(officeId, 0, "FORM11"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(400));
    }

    @Test
    void 未来の提出日は400で記録されない() {
        DispatchAnnualReportDtos.SubmissionRequest submission =
                new DispatchAnnualReportDtos.SubmissionRequest();
        submission.setDispatchOfficeId(officeId);
        submission.setFiscalYear(2026);
        submission.setReportKind("FORM11");
        submission.setSubmittedDate(LocalDate.now().plusDays(1));
        submission.setReceiptNumber("架空受付1115");
        assertThatThrownBy(() -> service.recordSubmission(submission))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(400);
                    assertThat(e.getMessageKey())
                            .isEqualTo("dispatchReport.error.submittedDateFuture");
                });
        assertThat(service.summary(officeId, 2026).getDeadlines())
                .filteredOn(d -> "FORM11".equals(d.getReportKind()))
                .singleElement()
                .satisfies(d -> assertThat(d.isSubmitted()).isFalse());
    }

    @Test
    void 同じ入力で二度確定しても版は1つで2回目は409() {
        DispatchAnnualReportDtos.SaveRequest request = request();
        assertThat(service.confirm(request).getVersionNo()).isEqualTo(1);
        assertThatThrownBy(() -> service.confirm(request))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(409));
        assertThat(service.listSnapshots(officeId, 2026)).hasSize(1);
    }

    // ---------------------------------------------------------------- insert helpers

    private void fillZeroMonths(long engineerId, long contractId, String from, String to) {
        for (java.time.YearMonth month = java.time.YearMonth.parse(from);
                !month.isAfter(java.time.YearMonth.parse(to)); month = month.plusMonths(1)) {
            insertWorkRecord(contractId, month.toString(), 0, 0);
            insertWage(engineerId, contractId, month.toString(), 0, 0);
        }
    }

    private long insertOffice(String name, int fiscalYearEndMonth) {
        jdbcTemplate.update("INSERT INTO m_dispatch_office "
                        + "(tenant_id, name, license_number, fiscal_year_end_month, default_flag, "
                        + "status, version, deleted_flag) "
                        + "VALUES ('default', ?, '派00-000000', ?, 0, 'ACTIVE', 0, 0)",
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

    private long insertCustomer(String name, int relatedFlag) {
        jdbcTemplate.update("INSERT INTO m_customer (company_name, address, "
                        + "related_dispatch_client_flag) VALUES (?, '架空住所1028', ?)",
                name, relatedFlag);
        return jdbcTemplate.queryForObject(
                "SELECT id FROM m_customer WHERE company_name=?", Long.class, name);
    }

    private long insertWorkplace(long customerId, String name) {
        jdbcTemplate.update("INSERT INTO m_workplace "
                        + "(tenant_id, customer_id, name, organization_unit, valid_from, status, "
                        + "version, deleted_flag) "
                        + "VALUES ('default', ?, ?, '架空開発課1028', '2020-01-01', 'ACTIVE', 0, 0)",
                customerId, name);
        return jdbcTemplate.queryForObject(
                "SELECT id FROM m_workplace WHERE name=?", Long.class, name);
    }

    private long insertContract(long engineerId, long customerId, long workplaceId,
                                String classification, String start, String end) {
        jdbcTemplate.update("INSERT INTO t_project (project_name, customer_id) VALUES (?, ?)",
                "架空案件1028-" + engineerId + "-" + start, customerId);
        Long projectId = jdbcTemplate.queryForObject(
                "SELECT MAX(id) FROM t_project WHERE customer_id=?", Long.class, customerId);
        jdbcTemplate.update("INSERT INTO t_contract "
                        + "(tenant_id, engineer_id, project_id, customer_id, contract_type, "
                        + "start_date, end_date, contract_date, status, selling_price, cost_price) "
                        + "VALUES ('default', ?, ?, ?, '派遣', ?, ?, ?, '稼動中', 100, 50)",
                engineerId, projectId, customerId, start, end, start);
        Long contractId = jdbcTemplate.queryForObject(
                "SELECT MAX(id) FROM t_contract WHERE engineer_id=?", Long.class, engineerId);
        jdbcTemplate.update("INSERT INTO t_contract_compliance_profile "
                        + "(tenant_id, contract_id, dispatch_office_id, workplace_id, "
                        + "business_classification_code, health_insurance_status, "
                        + "pension_insurance_status, employment_insurance_status, "
                        + "version, deleted_flag) "
                        + "VALUES ('default', ?, ?, ?, ?, 'SUBMITTED', 'SUBMITTED', 'SUBMITTED', 0, 0)",
                contractId, officeId, workplaceId, classification);
        return contractId;
    }

    private void insertEmployment(long engineerId, String termType, String start, String end,
                                  String validFrom, String validTo, int agreementTarget) {
        jdbcTemplate.update("INSERT INTO t_engineer_dispatch_employment "
                        + "(tenant_id, engineer_id, employment_term_type, employment_start_date, "
                        + "employment_end_date, continuous_employment_start_date, valid_from, "
                        + "valid_to, agreement_target_flag, version, deleted_flag) "
                        + "VALUES ('default', ?, ?, ?, ?, ?, ?, ?, ?, 0, 0)",
                engineerId, termType, start, end, start, validFrom, validTo, agreementTarget);
    }

    private void insertWorkRecord(long contractId, String month, int hours, long billing) {
        jdbcTemplate.update("INSERT INTO t_work_record "
                        + "(contract_id, work_month, actual_hours, billing_amount, status, version) "
                        + "VALUES (?, ?, ?, ?, '確定', 0)",
                contractId, month, hours, billing);
    }

    private void insertWage(long engineerId, long contractId, String month,
                            long amount, int hours) {
        jdbcTemplate.update("INSERT INTO t_dispatch_wage_monthly "
                        + "(tenant_id, engineer_id, contract_id, target_month, wage_amount, "
                        + "labor_hours, source, version, deleted_flag) "
                        + "VALUES ('default', ?, ?, ?, ?, ?, 'MANUAL', 0, 0)",
                engineerId, contractId, month, amount, hours);
    }

    private void insertTraining(long contractId, long engineerId, String date, int minutes,
                                String content, String method, int paid, int free,
                                String category) {
        jdbcTemplate.update("INSERT INTO t_training_history "
                        + "(tenant_id, contract_id, worker_id, event_id, event_type, "
                        + "training_date, minutes, content, method, paid_flag, free_flag, "
                        + "category, version, deleted_flag) "
                        + "VALUES ('default', ?, ?, ?, 'CREATED', ?, ?, ?, ?, ?, ?, ?, 0, 0)",
                contractId, engineerId, UUID.randomUUID().toString(), date, minutes,
                content, method, paid, free, category);
    }

    private void insertConsulting(long contractId, long engineerId,
                                  String requestedOn, String consultingDate) {
        jdbcTemplate.update("INSERT INTO t_career_consulting_history "
                        + "(tenant_id, contract_id, worker_id, event_id, event_type, "
                        + "consulting_date, requested_on, version, deleted_flag) "
                        + "VALUES ('default', ?, ?, ?, 'CREATED', ?, ?, 0, 0)",
                contractId, engineerId, UUID.randomUUID().toString(),
                consultingDate, requestedOn);
    }

    private void insertStability(long contractId, long engineerId, String recordKind,
                                 String hearingOn, String measureType, String implementedOn,
                                 String band, Integer clientAccepted) {
        insertStability(contractId, engineerId, recordKind, hearingOn, measureType,
                implementedOn, band, clientAccepted, null);
    }

    private void insertStability(long contractId, long engineerId, String recordKind,
                                 String hearingOn, String measureType, String implementedOn,
                                 String band, Integer clientAccepted, String outcome) {
        jdbcTemplate.update("INSERT INTO t_employment_stability_history "
                        + "(tenant_id, contract_id, worker_id, event_id, event_type, "
                        + "record_kind, hearing_on, measure_type, implemented_on, "
                        + "client_accepted, expected_period_band, outcome, version, deleted_flag) "
                        + "VALUES ('default', ?, ?, ?, 'CREATED', ?, ?, ?, ?, ?, ?, ?, 0, 0)",
                contractId, engineerId, UUID.randomUUID().toString(), recordKind,
                hearingOn, measureType, implementedOn, clientAccepted, band, outcome);
    }

    private void insertUser(String username, String role) {
        jdbcTemplate.update("INSERT INTO sys_user "
                        + "(tenant_id, username, password, role, status) "
                        + "VALUES ('default', ?, 'x', ?, 1)",
                username, role);
    }

    @Test
    void 準備中と開始前に解約した契約は人数に入らない() {
        List<DispatchAnnualReportDtos.FaceTable> before = service.summary(officeId, 2026).getFaces();
        for (String status : List.of("準備中", "解約")) {
            long engineer = insertEngineer("架空要員1272" + status);
            long workplace = insertWorkplace(customerX, "架空就業事業所1272" + status);
            long contract = insertContract(engineer, customerX, workplace, "10", "2026-05-01", "2027-12-31");
            jdbcTemplate.update("UPDATE t_contract SET status=?, end_date=? WHERE id=?", status,
                    "解約".equals(status) ? "2026-04-30" : "2027-12-31", contract);
        }
        assertThat(service.summary(officeId, 2026).getFaces()).isEqualTo(before);
    }

    // ---------------------------------------------------------------- #1523 情報提供の方法

    @Test
    void 情報提供の方法は最新の公開の記録のどれかにURLがあればインターネット() {
        // 公開の記録が無ければ空のまま
        long snapshot = insertMarginSnapshot(1);
        assertThat(cell(service.summary(officeId, 2026), "5.10.method")).isEmpty();
        // 2か所のうち1か所だけURLがある
        insertPublication(snapshot, "OTHER", "2027-04-15", null);
        insertPublication(snapshot, "JINZAI_SERVICE_SITE", "2027-04-20", "https://example.invalid/m");
        assertThat(cell(service.summary(officeId, 2026), "5.10.method")).isEqualTo("インターネット");
        // 新しい版はまだ公開していないので、公開済みの前の版で答える
        long newer = insertMarginSnapshot(2);
        assertThat(cell(service.summary(officeId, 2026), "5.10.method")).isEqualTo("インターネット");
        // 新しい版をURL無しで公開したら、その版で答える
        insertPublication(newer, "OTHER", "2027-05-10", null);
        assertThat(cell(service.summary(officeId, 2026), "5.10.method")).isEqualTo("その他");
    }

    private long insertMarginSnapshot(int versionNo) {
        jdbcTemplate.update("INSERT INTO t_dispatch_margin_snapshot "
                + "(tenant_id, dispatch_office_id, office_name, fiscal_year, period_start_month, "
                + "period_end_month, version_no, worker_count_as_of, worker_count_basis, source_hash, "
                + "confirmed_at) VALUES ('default', ?, '架空事業所1523', 2026, '2026-04', '2027-03', ?, "
                + "'2027-03-31', 'LATEST', 'h', '2027-04-01 00:00:00')", officeId, versionNo);
        return jdbcTemplate.queryForObject("SELECT id FROM t_dispatch_margin_snapshot "
                + "WHERE dispatch_office_id=? AND version_no=?", Long.class, officeId, versionNo);
    }

    private void insertPublication(long snapshotId, String placeType, String date, String url) {
        jdbcTemplate.update("INSERT INTO t_dispatch_margin_publication "
                + "(tenant_id, snapshot_id, place_type, published_date, published_url) "
                + "VALUES ('default', ?, ?, ?, ?)", snapshotId, placeType, date, url);
    }

    // ---------------------------------------------------------------- #1521 同じ職場

    @Test
    void 同じ事業所でも別の課への派遣は通算しない() {
        long workplace = insertWorkplace(customerX, "架空就業事業所1521甲");
        long unitA = insertUnit(workplace, "架空A課1521");
        long unitB = insertUnit(workplace, "架空B課1521");
        assertThat(prospectIncrease(workplace,
                new Period("2026-04-01", "2026-11-30", unitA),
                new Period("2026-12-01", "2027-07-31", unitB))).isZero();
        // 同じ課なら通算する
        assertThat(prospectIncrease(workplace,
                new Period("2026-04-01", "2026-11-30", unitA),
                new Period("2026-12-01", "2027-07-31", unitA))).isEqualTo(1);
    }

    @Test
    void 空白の期間は通算に足さない() {
        long workplace = insertWorkplace(customerX, "架空就業事業所1521乙");
        long unit = insertUnit(workplace, "架空A課1521");
        assertThat(prospectIncrease(workplace,
                new Period("2026-05-01", "2026-11-30", unit),
                new Period("2027-02-01", "2027-05-31", unit))).isZero();
        assertThat(prospectIncrease(workplace,
                new Period("2026-05-01", "2026-11-30", unit),
                new Period("2027-02-01", "2027-06-30", unit))).isEqualTo(1);
        // 空白が3か月を超えても、前の期間は捨てない（初期値）
        assertThat(prospectIncrease(workplace,
                new Period("2026-01-01", "2026-07-31", unit),
                new Period("2027-01-01", "2027-05-31", unit))).isEqualTo(1);
    }

    @Test
    void ちょうど1年は数え重なる契約は二重に数えない() {
        long workplace = insertWorkplace(customerX, "架空就業事業所1521丙");
        long unit = insertUnit(workplace, "架空A課1521");
        assertThat(prospectIncrease(workplace,
                new Period("2026-04-01", "2027-03-31", unit))).isEqualTo(1);
        assertThat(prospectIncrease(workplace,
                new Period("2026-08-01", "2027-03-31", unit),
                new Period("2026-10-01", "2027-05-31", unit))).isZero();
    }

    @Test
    void 組織単位の未登録の契約は同じ事業所の中で名前を比べる() {
        // 旧い列の名前（架空開発課1028）と組織単位の名前が同じなら同じ職場
        long workplace = insertWorkplace(customerX, "架空就業事業所1521丁");
        long sameName = insertUnit(workplace, "架空開発課1028");
        long otherName = insertUnit(workplace, "架空A課1521");
        assertThat(prospectIncrease(workplace,
                new Period("2026-04-01", "2026-11-30", null),
                new Period("2026-12-01", "2027-07-31", sameName))).isEqualTo(1);
        assertThat(prospectIncrease(workplace,
                new Period("2026-04-01", "2026-11-30", null),
                new Period("2026-12-01", "2027-07-31", otherName))).isZero();
    }

    @Test
    void 組織単位が分からず判定できない人は不足の一覧に出る() {
        long workplace = insertWorkplace(customerX, "架空就業事業所1521戊");
        jdbcTemplate.update("UPDATE m_workplace SET organization_unit=NULL WHERE id=?", workplace);
        long unit = insertUnit(workplace, "架空A課1521");
        long unknown = insertIndefinite("架空要員1521不明");
        long unknownContract = insertContract(unknown, customerX, workplace, "10",
                "2026-04-01", "2027-06-30");
        // 片方だけ分からない人も、足すと1年に届くなら判定できない
        long partly = insertIndefinite("架空要員1521一部不明");
        long partlyUnknown = insertContract(partly, customerX, workplace, "10",
                "2026-04-01", "2026-11-30");
        setUnit(insertContract(partly, customerX, workplace, "10", "2026-12-01", "2027-07-31"), unit);
        // 分からない契約を足しても1年に届かない人・ほかの契約だけで1年に届く人は判定できる
        long shortTerm = insertIndefinite("架空要員1521短期");
        insertContract(shortTerm, customerX, workplace, "10", "2026-12-01", "2027-05-31");
        long known = insertIndefinite("架空要員1521判定済み");
        insertContract(known, customerX, workplace, "10", "2025-10-01", "2026-03-31");
        setUnit(insertContract(known, customerX, workplace, "10", "2026-04-01", "2027-03-31"), unit);

        DispatchAnnualReportDtos.Summary summary = service.summary(officeId, 2026);
        assertThat(summary.isConfirmable()).isFalse();
        assertThat(summary.getMissing())
                .filteredOn(m -> "MISSING_WORKPLACE_UNIT".equals(m.getKind()))
                .extracting(DispatchAnnualReportDtos.Missing::getEngineerId,
                        DispatchAnnualReportDtos.Missing::getContractId)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple(unknown, unknownContract),
                        org.assertj.core.groups.Tuple.tuple(partly, partlyUnknown));
        // 判定できない人は人数に入れず、黙って1年以上にもしない（元のAと、判定済みの1人）
        assertThat(cell(summary, "2.1.indefinite.over1yProspect")).isEqualTo("2");
    }

    @Test
    void 確定済みの報告の数字は組織単位を変えても変わらない() {
        DispatchAnnualReportDtos.Snapshot confirmed = service.confirm(request());
        assertThat(service.listSnapshots(officeId, 2026).get(0).isSourceChanged()).isFalse();
        String before = jdbcTemplate.queryForObject(
                "SELECT cells_json FROM t_dispatch_annual_report_snapshot WHERE id=?",
                String.class, confirmed.getId());
        jdbcTemplate.update("UPDATE m_workplace SET organization_unit=NULL "
                + "WHERE name LIKE '架空就業事業所%1028'");
        assertThat(service.listSnapshots(officeId, 2026).get(0).isSourceChanged()).isTrue();
        assertThat(service.summary(officeId, 2026).isConfirmable()).isFalse();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT cells_json FROM t_dispatch_annual_report_snapshot WHERE id=?",
                String.class, confirmed.getId())).isEqualTo(before);
    }

    private record Period(String start, String end, Long unitId) {
    }

    /** 無期の人を1人足し、「同じ職場に1年以上派遣見込み」が何人増えたかを返す。 */
    private int prospectIncrease(long workplaceId, Period... periods) {
        int before = Integer.parseInt(
                cell(service.summary(officeId, 2026), "2.1.indefinite.over1yProspect"));
        long engineer = insertIndefinite("架空要員1521-" + UUID.randomUUID());
        for (Period period : periods) {
            long contract = insertContract(engineer, customerX, workplaceId, "10",
                    period.start(), period.end());
            if (period.unitId() != null) {
                setUnit(contract, period.unitId());
            }
        }
        DispatchAnnualReportDtos.Summary after = service.summary(officeId, 2026);
        assertThat(after.getMissing()).noneMatch(m -> "MISSING_WORKPLACE_UNIT".equals(m.getKind()));
        return Integer.parseInt(cell(after, "2.1.indefinite.over1yProspect")) - before;
    }

    private long insertIndefinite(String name) {
        long engineer = insertEngineer(name);
        insertEmployment(engineer, "INDEFINITE", "2024-04-01", null, "2024-04-01", null, 1);
        return engineer;
    }

    private long insertUnit(long workplaceId, String name) {
        jdbcTemplate.update("INSERT INTO m_workplace_unit "
                + "(tenant_id, workplace_id, name, valid_from, status, version, deleted_flag) "
                + "VALUES ('default', ?, ?, '2020-01-01', 'ACTIVE', 0, 0)", workplaceId, name);
        return jdbcTemplate.queryForObject(
                "SELECT id FROM m_workplace_unit WHERE workplace_id=? AND name=?",
                Long.class, workplaceId, name);
    }

    private void setUnit(long contractId, long unitId) {
        jdbcTemplate.update("UPDATE t_contract_compliance_profile SET workplace_unit_id=? "
                + "WHERE contract_id=?", unitId, contractId);
    }

    @Test
    void 派遣の途中で60歳になった人が派遣情報を保存し直していなくても事業報告の高齢者に入る() {
        long workplace = insertWorkplace(customerX, "架空就業事業所1518高齢者");
        // 途中で60歳になった有期の人（limitation_exemption_type は NULL のまま保存し直していない）
        long turnedSixty = insertEngineer("架空要員1518途中60歳");
        jdbcTemplate.update("UPDATE t_engineer SET birth_date='1967-05-01' WHERE id=?", turnedSixty);
        insertEmployment(turnedSixty, "FIXED_TERM", "2027-01-01", "2027-12-31", "2027-01-01", "2027-12-31", 1);
        insertContract(turnedSixty, customerX, workplace, "10", "2027-01-01", "2027-12-31");

        // 6月1日時点で59歳の有期の人（古い手入力値 AGE_60_OR_OVER が残っていても対象外に入れない）
        long underSixty = insertEngineer("架空要員1518未到達");
        jdbcTemplate.update("UPDATE t_engineer SET birth_date='1967-07-01' WHERE id=?", underSixty);
        insertEmployment(underSixty, "FIXED_TERM", "2027-01-01", "2027-12-31", "2027-01-01", "2027-12-31", 1);
        long underSixtyContract = insertContract(underSixty, customerX, workplace, "10", "2027-01-01", "2027-12-31");
        jdbcTemplate.update("UPDATE t_contract_compliance_profile SET limitation_exemption_type='AGE_60_OR_OVER' "
                + "WHERE contract_id=?", underSixtyContract);

        // 60歳未満で手入力の理由（有期プロジェクト）がある有期の人
        long manual = insertEngineer("架空要員1518手入力理由");
        jdbcTemplate.update("UPDATE t_engineer SET birth_date='1990-01-01' WHERE id=?", manual);
        insertEmployment(manual, "FIXED_TERM", "2027-01-01", "2027-12-31", "2027-01-01", "2027-12-31", 1);
        long manualContract = insertContract(manual, customerX, workplace, "10", "2027-01-01", "2027-12-31");
        jdbcTemplate.update("UPDATE t_contract_compliance_profile "
                + "SET limitation_exemption_type='FIXED_TERM_PROJECT', limitation_exemption_basis='有期プロジェクト' "
                + "WHERE contract_id=?", manualContract);

        // 60歳以上で無期雇用の人（無期雇用が優先されるため高齢者には入れない）
        long indefiniteSixty = insertIndefinite("架空要員1518無期60歳");
        jdbcTemplate.update("UPDATE t_engineer SET birth_date='1967-05-01' WHERE id=?", indefiniteSixty);
        insertContract(indefiniteSixty, customerX, workplace, "10", "2027-01-01", "2027-12-31");

        DispatchAnnualReportDtos.Summary summary = service.summary(officeId, 2026);
        assertThat(cell(summary, "8.1.exemption.AGE_60_OR_OVER.total")).isEqualTo("1");
        assertThat(cell(summary, "8.1.exemption.AGE_60_OR_OVER.fixed")).isEqualTo("1");
        assertThat(cell(summary, "8.1.exemption.AGE_60_OR_OVER.indefinite")).isEqualTo("0");
        assertThat(cell(summary, "8.1.exemption.FIXED_TERM_PROJECT.total")).isEqualTo("1");
        assertThat(cell(summary, "8.1.exemption.FIXED_TERM_PROJECT.fixed")).isEqualTo("1");
    }

    @Test
    void 終わった過去の就業先の組織単位が無くても今の就業先で判定でき不足にも混ぜない() {
        long oldNoUnitWorkplace = insertWorkplace(customerX, "架空旧就業先1521無単位");
        jdbcTemplate.update("UPDATE m_workplace SET organization_unit=NULL WHERE id=?", oldNoUnitWorkplace);
        long oldWithUnitWorkplace = insertWorkplace(customerX, "架空旧就業先1521有単位");
        long oldUnit = insertUnit(oldWithUnitWorkplace, "架空旧課1521");
        long currentWorkplace = insertWorkplace(customerY, "架空現就業先1521有単位");
        long currentUnit = insertUnit(currentWorkplace, "架空現課1521");
        long currentNoUnitWorkplace = insertWorkplace(customerY, "架空現就業先1521無単位");
        jdbcTemplate.update("UPDATE m_workplace SET organization_unit=NULL WHERE id=?", currentNoUnitWorkplace);
        long currentMixedWorkplace = insertWorkplace(customerY, "架空現就業先1521混在");
        jdbcTemplate.update("UPDATE m_workplace SET organization_unit=NULL WHERE id=?", currentMixedWorkplace);
        long currentMixedUnit = insertUnit(currentMixedWorkplace, "架空混在課1521");

        int baseProspect = Integer.parseInt(
                cell(summaryWithManual(), "2.1.indefinite.over1yProspect"));

        // 1) 旧就業先（組織単位なし）が終わっており、今の就業先（組織単位あり）は6か月 → 不足なし・確定可・人数は増えない
        long case1 = insertIndefinite("架空要員1521旧無単位");
        insertContract(case1, customerX, oldNoUnitWorkplace, "10", "2021-04-01", "2022-09-30");
        long case1Current = insertContract(case1, customerY, currentWorkplace, "10", "2026-12-01", "2027-05-31");
        setUnit(case1Current, currentUnit);
        fillZeroMonths(case1, case1Current, "2026-12", "2027-03");

        DispatchAnnualReportDtos.Summary afterCase1 = service.summary(officeId, 2026);
        assertThat(afterCase1.getMissing()).noneMatch(m -> "MISSING_WORKPLACE_UNIT".equals(m.getKind()));
        assertThat(afterCase1.isConfirmable()).isTrue();
        assertThat(Integer.parseInt(cell(afterCase1, "2.1.indefinite.over1yProspect"))).isEqualTo(baseProspect);

        // 2) 旧就業先（組織単位あり・1年以上）が終わっていても、今の就業先が6か月なら人数は増えない
        long case2 = insertIndefinite("架空要員1521旧有単位");
        long case2Old = insertContract(case2, customerX, oldWithUnitWorkplace, "10", "2021-04-01", "2022-09-30");
        setUnit(case2Old, oldUnit);
        long case2Current = insertContract(case2, customerY, currentWorkplace, "10", "2026-12-01", "2027-05-31");
        setUnit(case2Current, currentUnit);

        assertThat(Integer.parseInt(cell(service.summary(officeId, 2026), "2.1.indefinite.over1yProspect")))
                .isEqualTo(baseProspect);

        // 3) 旧就業先も今の就業先も組織単位が無いとき、不足には今の契約だけを出す
        long case3 = insertIndefinite("架空要員1521両方無単位");
        long case3Old = insertContract(case3, customerX, oldNoUnitWorkplace, "10", "2021-04-01", "2022-09-30");
        long case3Current = insertContract(case3, customerY, currentNoUnitWorkplace, "10", "2026-04-01", "2027-06-30");

        // 4) 今の就業先の前の契約には組織単位があり、年度末に派遣中の契約に組織単位が無いときも今の契約を出す
        long case4 = insertIndefinite("架空要員1521現契約無単位");
        long case4Earlier = insertContract(case4, customerY, currentMixedWorkplace, "10", "2026-04-01", "2026-11-30");
        setUnit(case4Earlier, currentMixedUnit);
        long case4Current = insertContract(case4, customerY, currentMixedWorkplace, "10", "2026-12-01", "2027-07-31");

        DispatchAnnualReportDtos.Summary summary = service.summary(officeId, 2026);
        List<DispatchAnnualReportDtos.Missing> unitMissing = summary.getMissing().stream()
                .filter(m -> "MISSING_WORKPLACE_UNIT".equals(m.getKind()))
                .toList();
        assertThat(unitMissing)
                .extracting(DispatchAnnualReportDtos.Missing::getEngineerId,
                        DispatchAnnualReportDtos.Missing::getContractId)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple(case3, case3Current),
                        org.assertj.core.groups.Tuple.tuple(case4, case4Current));
        assertThat(unitMissing.stream().filter(m -> Long.valueOf(case3).equals(m.getEngineerId()))
                .findFirst().orElseThrow().getDetail())
                .doesNotContain("契約ID " + case3Old);
    }
}
