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
        insertWorkRecord(contractA, "2026-05", 160, 640000);
        insertWage(engineerA, contractA, "2026-05", 320000, 160);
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
        // 提出済みを人が記録すると、その報告の通知は止まる
        DispatchAnnualReportDtos.SubmissionRequest submission =
                new DispatchAnnualReportDtos.SubmissionRequest();
        submission.setDispatchOfficeId(officeId);
        submission.setFiscalYear(2026);
        submission.setReportKind("FORM11");
        submission.setSubmittedDate(LocalDate.of(2027, 5, 1));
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

    @Test
    void 管理者とHR以外は403() {
        for (String role : List.of("マネージャー", "営業")) {
            TenantTestSecurity.bindAs("default", role);
            assertThatThrownBy(() -> service.summary(officeId, 2026))
                    .isInstanceOfSatisfying(BusinessException.class,
                            e -> assertThat(e.getCode()).isEqualTo(403));
            assertThatThrownBy(() -> service.confirm(request()))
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
        service.saveDraft(request);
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

    // ---------------------------------------------------------------- insert helpers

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
                        + "(tenant_id, customer_id, name, valid_from, status, version, deleted_flag) "
                        + "VALUES ('default', ?, ?, '2020-01-01', 'ACTIVE', 0, 0)",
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
        jdbcTemplate.update("INSERT INTO t_employment_stability_history "
                        + "(tenant_id, contract_id, worker_id, event_id, event_type, "
                        + "record_kind, hearing_on, measure_type, implemented_on, "
                        + "client_accepted, expected_period_band, version, deleted_flag) "
                        + "VALUES ('default', ?, ?, ?, 'CREATED', ?, ?, ?, ?, ?, ?, 0, 0)",
                contractId, engineerId, UUID.randomUUID().toString(), recordKind,
                hearingOn, measureType, implementedOn, clientAccepted, band);
    }

    private void insertUser(String username, String role) {
        jdbcTemplate.update("INSERT INTO sys_user "
                        + "(tenant_id, username, password, role, status) "
                        + "VALUES ('default', ?, 'x', ?, 1)",
                username, role);
    }
}
