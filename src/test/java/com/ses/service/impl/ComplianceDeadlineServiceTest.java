package com.ses.service.impl;

import com.ses.entity.Contract;
import com.ses.mapper.ContractMapper;
import com.ses.service.ComplianceDeadlineService;
import com.ses.test.EnableDefaultTenantTestContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T065 B2: 期限通知の日付境界・冪等・宛先個人指定と例外承認の失効（L2〜L3）。
 *  - 91日: 通知なし / 90日: 90日前段階 / 89日: 追加なし（同一段階1回）
 *  - 60日: 90+60段階 / 30日: 90+60+30段階（各段階1回）
 *  - 宛先は担当営業（契約sales_user_id）＋HRユーザーの個人指定
 *  - 同一期限・同一段階の再実行で通知が増えない（冪等）
 *  - EXCEPTION_APPROVEDのexpires_at超過でOPENへ戻る
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
@Sql(scripts = "/sql/engineer-schema-h2.sql")
@EnableDefaultTenantTestContext
class ComplianceDeadlineServiceTest {

    @Autowired
    private ComplianceDeadlineService complianceDeadlineService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ContractMapper contractMapper;

    private LocalDateTime asOf = LocalDateTime.of(2026, 8, 10, 6, 0);

    @Test
    void 期限91日は通知なし() {
        Long salesUserId = insertUser("deadline-sales", "営業");
        Long hrUserId = insertUser("deadline-hr", "HR");
        Long contractId = insertContract(salesUserId);
        long f91 = insertFinding(contractId, "D91", asOf.toLocalDate().plusDays(91));

        assertEquals(0, complianceDeadlineService.process(asOf));
        assertEquals(0, notificationCount());
        assertEquals(0, notificationCountFor(f91), "91日は通知なし");
    }

    @Test
    void 期限90日で90日前段階89日で追加されない() {
        Long salesUserId = insertUser("deadline-sales", "営業");
        Long hrUserId = insertUser("deadline-hr", "HR");
        Long contractId = insertContract(salesUserId);
        long f90 = insertFinding(contractId, "D90", asOf.toLocalDate().plusDays(90));

        // 90日ちょうど: 90日前段階×2名=2件
        assertEquals(2, complianceDeadlineService.process(asOf));
        assertEquals(2, notificationCount());
        assertEquals(2, notificationCountFor(f90), "90日ちょうどは90日前段階が2名分");

        // 89日: 同一段階の重複通知なし（90日前段階は送信済み、60日前段階は未到達）
        assertEquals(0, complianceDeadlineService.process(asOf.plusDays(1)));
        assertEquals(2, notificationCount(), "同一期限・同一段階で通知が増えない");
    }

    @Test
    void 期限60日30日で段階が進み境界の翌日は追加されない() {
        Long salesUserId = insertUser("deadline-sales2", "営業");
        Long hrUserId = insertUser("deadline-hr2", "HR");
        Long contractId = insertContract(salesUserId);
        long f = insertFinding(contractId, "D60", asOf.toLocalDate().plusDays(90));

        // 90日: 90日前段階（2名）
        complianceDeadlineService.process(asOf);
        assertEquals(2, notificationCountFor(f));
        // 60日ちょうど: 60日前段階が追加（2名）
        assertEquals(2, complianceDeadlineService.process(asOf.plusDays(30)));
        assertEquals(4, notificationCountFor(f));
        // 59日: 追加なし
        assertEquals(0, complianceDeadlineService.process(asOf.plusDays(31)));
        assertEquals(4, notificationCountFor(f));
        // 30日ちょうど: 30日前段階が追加
        assertEquals(2, complianceDeadlineService.process(asOf.plusDays(60)));
        assertEquals(6, notificationCountFor(f));
        // 29日: 追加なし
        assertEquals(0, complianceDeadlineService.process(asOf.plusDays(61)));
        assertEquals(6, notificationCountFor(f));
    }

    @Test
    void 期限60日と30日と10日は当該段階windowで1回ずつ通知される() {
        Long salesUserId = insertUser("deadline-sales2", "営業");
        Long hrUserId = insertUser("deadline-hr2", "HR");
        Long contractId = insertContract(salesUserId);
        long f60 = insertFinding(contractId, "D60", asOf.toLocalDate().plusDays(60));
        long f30 = insertFinding(contractId, "D30", asOf.toLocalDate().plusDays(30));
        long f10 = insertFinding(contractId, "D10", asOf.toLocalDate().plusDays(10));

        // banded staging（P3-R3）: 各段階は当該window（(次段階, 自段階]）でのみ1回発火する。
        // f60（60日先）: 60日前段階のみ×2名=2 / f30（30日先）: 30日前段階のみ×2名=2 /
        // f10（10日先）: 30日前段階のみ×2名=2
        int count = complianceDeadlineService.process(asOf);
        assertEquals(6, count);
        assertEquals(6, notificationCount());
        assertEquals(2, notificationCountFor(f60));
        assertEquals(2, notificationCountFor(f30));
        assertEquals(2, notificationCountFor(f10));

        // 宛先が個人指定であること（組織一斉ではない）
        assertEquals(3, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE recipient_user_id=" + salesUserId, Integer.class));
        assertEquals(3, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE recipient_user_id=" + hrUserId, Integer.class));
    }

    @Test
    void 例外承認の有効期限超過でOPENへ戻る() {
        Long hrUserId = insertUser("deadline-hr3", "HR");
        Long contractId = insertContract(null);
        long findingId = insertFinding(contractId, "DEXC", asOf.toLocalDate().plusDays(10));
        jdbcTemplate.update("UPDATE t_compliance_finding SET status='EXCEPTION_APPROVED', "
                + "exception_expires_at='2026-08-09 23:59:59' WHERE id=" + findingId);

        int count = complianceDeadlineService.process(asOf);
        assertEquals("OPEN", jdbcTemplate.queryForObject(
                "SELECT status FROM t_compliance_finding WHERE id=" + findingId, String.class));
        assertEquals(2, count, "失効1件＋HR宛の30日前段階通知1件");

        // OPENに戻ったfindingは期限通知の対象になる（10日先→bandedでは30日前段階のみ×HR1名）
        assertEquals(1, notificationCountFor(findingId), "HR個人宛に30日前段階1件");
    }

    // ===== #1222 抵触日そのものの通知 =====

    @Test
    void 登録された抵触日の90日前と60日前に担当営業とHRへ通知される() {
        Long salesUserId = insertUser("limitation-sales", "営業");
        Long hrUserId = insertUser("limitation-hr", "HR");
        Long contractId = insertContract(salesUserId, "C-202612-0003",
                LocalDate.of(2026, 1, 1), LocalDate.of(2030, 12, 31));
        // 指摘は無い（正しく登録された契約）。事業所単位だけ90日後、組織単位は遠い将来。
        insertProfile(contractId, asOf.toLocalDate().plusDays(90), asOf.toLocalDate().plusDays(400));

        assertEquals(2, complianceDeadlineService.process(asOf), "90日前段階×担当営業・HR");
        assertEquals(2, limitationNotificationCount());
        String message = limitationMessage();
        // #1230: 保存値はkey形式（表示時に閲覧者の言語で解決される）
        assertTrue(message.contains("C-202612-0003"), message);
        assertTrue(message.contains("compliance.deadline.limitation.workplace"), message);
        assertTrue(message.contains("\"90\""), message);

        // 同じ段階の再実行では増えない
        assertEquals(0, complianceDeadlineService.process(asOf.plusDays(1)));
        // 60日前段階で改めて1回ずつ
        assertEquals(2, complianceDeadlineService.process(asOf.plusDays(30)));
        assertEquals(4, limitationNotificationCount());
        assertEquals(2, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE dedupe_key LIKE 'COMPLIANCE_LIMITATION_DATE%'"
                        + " AND recipient_user_id=" + salesUserId, Integer.class));
        assertEquals(2, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE dedupe_key LIKE 'COMPLIANCE_LIMITATION_DATE%'"
                        + " AND recipient_user_id=" + hrUserId, Integer.class));
    }

    @Test
    void 登録が無い抵触日は計算値で通知される() {
        Long salesUserId = insertUser("limitation-sales2", "営業");
        insertUser("limitation-hr2", "HR");
        // 抵触日の登録は無し（就業事業所・組織単位だけ登録）。派遣開始+36か月が計算値で、ちょうど90日後になる契約。
        Long contractId = insertContract(salesUserId, "C-202612-0001",
                asOf.toLocalDate().plusDays(90).minusMonths(36), LocalDate.of(2027, 12, 31));
        insertWorkplaceProfile(contractId, null, null);

        // 事業所単位（参考値）と組織単位（個人単位）の両方が90日前段階×2名
        assertEquals(4, complianceDeadlineService.process(asOf));
        assertEquals(4, limitationNotificationCount());
        assertEquals(0, complianceDeadlineService.process(asOf), "再実行で重複しない");
    }

    @Test
    void 登録値がある場合は計算値より登録値を優先する() {
        Long salesUserId = insertUser("limitation-sales3", "営業");
        insertUser("limitation-hr3", "HR");
        // 計算値は90日後だが、登録値はどちらも遠い将来。登録値優先なので通知しない。
        Long contractId = insertContract(salesUserId, "C-202612-0002",
                asOf.toLocalDate().plusDays(90).minusMonths(36), LocalDate.of(2027, 12, 31));
        insertWorkplaceProfile(contractId, asOf.toLocalDate().plusDays(400), asOf.toLocalDate().plusDays(400));

        assertEquals(0, complianceDeadlineService.process(asOf));
        assertEquals(0, limitationNotificationCount());
    }

    @Test
    void 抵触日を過ぎても続いている契約は超過として1回通知される() {
        Long salesUserId = insertUser("limitation-sales4", "営業");
        insertUser("limitation-hr4", "HR");
        Long contractId = insertContract(salesUserId, "C-202612-0004",
                LocalDate.of(2023, 1, 1), LocalDate.of(2027, 12, 31));
        insertProfile(contractId, asOf.toLocalDate().minusDays(5), asOf.toLocalDate().plusDays(400));

        assertEquals(2, complianceDeadlineService.process(asOf), "超過×担当営業・HR");
        String message = limitationMessage();
        assertTrue(message.contains("C-202612-0004"), message);
        assertTrue(message.contains("compliance.deadline.limitation.overdueMessage"), message);
        assertEquals(0, complianceDeadlineService.process(asOf.plusDays(1)), "超過は1回だけ");
    }

    @Test
    void 抵触日を過ぎていても派遣が終わっていれば通知されない() {
        Long salesUserId = insertUser("limitation-sales5", "営業");
        insertUser("limitation-hr5", "HR");
        Long contractId = insertContract(salesUserId, "C-202612-0005",
                LocalDate.of(2023, 1, 1), asOf.toLocalDate().minusDays(1));
        insertProfile(contractId, asOf.toLocalDate().minusDays(5), asOf.toLocalDate().plusDays(400));

        assertEquals(0, complianceDeadlineService.process(asOf));
        assertEquals(0, limitationNotificationCount());
    }

    @Test
    void 期間制限の対象外の契約には抵触日通知が出ない() {
        Long salesUserId = insertUser("limitation-sales6", "営業");
        insertUser("limitation-hr6", "HR");
        Long contractId = insertContract(salesUserId, "C-202612-0006",
                LocalDate.of(2026, 1, 1), LocalDate.of(2030, 12, 31));
        insertProfile(contractId, asOf.toLocalDate().plusDays(90), asOf.toLocalDate().plusDays(90));
        jdbcTemplate.update("UPDATE t_contract_compliance_profile"
                + " SET limitation_exemption_type='FIXED_TERM_PROJECT', limitation_exemption_basis='根拠あり'"
                + " WHERE contract_id=" + contractId);

        assertEquals(0, complianceDeadlineService.process(asOf));
        assertEquals(0, limitationNotificationCount());
    }

    // ===== #1223 削除済み契約の指摘と通知文 =====

    @Test
    void 削除済み契約の指摘は通知されず閉じられる() {
        insertUser("deadline-hr-deleted", "HR");
        long findingId = insertFinding(999999999L, "MISSING_WORKPLACE_LIMITATION_DATE",
                asOf.toLocalDate().plusDays(90));

        assertEquals(0, complianceDeadlineService.process(asOf));
        assertEquals(0, notificationCountFor(findingId));
        assertEquals("RESOLVED", jdbcTemplate.queryForObject(
                "SELECT status FROM t_compliance_finding WHERE id=" + findingId, String.class));
    }

    @Test
    void 期限通知の文には内部コードでなく表示名と契約番号が出る() {
        Long salesUserId = insertUser("deadline-sales-label", "営業");
        insertUser("deadline-hr-label", "HR");
        Long contractId = insertContract(salesUserId, "C-202701-0001",
                LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31));
        insertFinding(contractId, "MISSING_WORKPLACE_LIMITATION_DATE", asOf.toLocalDate().plusDays(90));

        complianceDeadlineService.process(asOf);
        // 抵触日系findingは抵触日通知とdedupeKeyを共有する（未入力時の二重通知防止）
        String message = jdbcTemplate.queryForObject(
                "SELECT message FROM t_notification WHERE dedupe_key LIKE 'COMPLIANCE_LIMITATION_DATE%'"
                        + " ORDER BY id LIMIT 1", String.class);
        assertTrue(message.contains("C-202701-0001"), message);
        assertTrue(message.contains("compliance.deadline.label.missingWorkplaceLimitationDate"), message);
        assertFalse(message.contains("MISSING_WORKPLACE_LIMITATION_DATE"), message);
        assertFalse(message.contains("契約?"), message);
    }

    @Test
    void 未知の指摘コードでも内部名を通知文に出さない() {
        Long salesUserId = insertUser("deadline-sales-unknown", "営業");
        insertUser("deadline-hr-unknown", "HR");
        Long contractId = insertContract(salesUserId, "C-202701-0002",
                LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31));
        insertFinding(contractId, "SOME_INTERNAL_CODE", asOf.toLocalDate().plusDays(30));

        complianceDeadlineService.process(asOf);
        String message = jdbcTemplate.queryForObject(
                "SELECT message FROM t_notification WHERE dedupe_key LIKE 'COMPLIANCE_DEADLINE%'"
                        + " ORDER BY id LIMIT 1", String.class);
        assertTrue(message.contains("compliance.deadline.label.unknown"), message);
        assertFalse(message.contains("SOME_INTERNAL_CODE"), message);
    }

    // ===== 自review P2: 抵触日未入力の二重通知とownership不一致 =====

    @Test
    void 抵触日未入力ではfinding経由と抵触日通知で同一段階同一宛先に1件だけ送られる() {
        Long salesUserId = insertUser("limitation-dup-sales", "営業");
        Long hrUserId = insertUser("limitation-dup-hr", "HR");
        // 登録値なし・計算値（派遣開始+36か月）がちょうど90日後。未算定findingのdue_dateも同じ計算値。
        Long contractId = insertContract(salesUserId, "C-202612-0010",
                asOf.toLocalDate().plusDays(90).minusMonths(36), LocalDate.of(2027, 12, 31));
        insertWorkplaceProfile(contractId, null, null);
        insertFinding(contractId, "MISSING_WORKPLACE_LIMITATION_DATE", asOf.toLocalDate().plusDays(90));
        insertFinding(contractId, "MISSING_ORGANIZATION_LIMITATION_DATE", asOf.toLocalDate().plusDays(90));

        // 事業所・組織の2種類×担当営業・HRの2名=4件。finding経由と抵触日通知で二重にならない。
        assertEquals(4, complianceDeadlineService.process(asOf));
        assertEquals(4, totalNotificationCount());
        assertEquals(2, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE recipient_user_id=" + salesUserId, Integer.class));
        assertEquals(2, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE recipient_user_id=" + hrUserId, Integer.class));

        assertEquals(0, complianceDeadlineService.process(asOf.plusDays(1)), "同一段階では増えない");
        // 60日前段階では改めて2種類×2名。ここでも二重にならない。
        assertEquals(4, complianceDeadlineService.process(asOf.plusDays(30)));
        assertEquals(8, totalNotificationCount());
    }

    @Test
    void 登録値と計算値が食い違うmismatchは日付が異なるため両経路とも送られる() {
        Long salesUserId = insertUser("limitation-mismatch-sales", "営業");
        insertUser("limitation-mismatch-hr", "HR");
        Long contractId = insertContract(salesUserId, "C-202612-0011",
                LocalDate.of(2026, 1, 1), LocalDate.of(2030, 12, 31));
        // 登録値（事業所）は90日後、mismatch findingのdue_date（計算値）は60日後で日付が異なる。
        insertProfile(contractId, asOf.toLocalDate().plusDays(90), asOf.toLocalDate().plusDays(400));
        jdbcTemplate.update("INSERT INTO t_compliance_finding "
                + "(tenant_id, contract_id, code, severity, status, condition_fingerprint, due_date) "
                + "VALUES ('default', ?, 'LIMITATION_DATE_MISMATCH', 'WARNING', 'OPEN', 'workplace:1', ?)",
                contractId, asOf.toLocalDate().plusDays(60));

        // finding経由60日前段階×2名＋抵触日通知90日前段階×2名=4件（併存が正しい）
        assertEquals(4, complianceDeadlineService.process(asOf));
        assertEquals(4, totalNotificationCount());
    }

    @Test
    void 担当営業と要員が論理削除されても稼動中契約のfindingは閉じられずHRへ通知される() {
        Long salesUserId = insertUser("ownership-sales", "営業");
        Long hrUserId = insertUser("ownership-hr", "HR");
        Long contractId = insertContract(salesUserId, "C-202612-0012",
                LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31));
        long findingId = insertFinding(contractId, "D-OWNERSHIP", asOf.toLocalDate().plusDays(30));
        jdbcTemplate.update("UPDATE sys_user SET deleted_flag=1 WHERE id=" + salesUserId);
        jdbcTemplate.update("UPDATE t_engineer SET deleted_flag=1 WHERE id="
                + "(SELECT engineer_id FROM t_contract WHERE id=" + contractId + ")");

        // 契約行は生きているので閉じない。担当営業へは送れず、少なくともHRへ1件。
        assertEquals(1, complianceDeadlineService.process(asOf));
        assertEquals("OPEN", jdbcTemplate.queryForObject(
                "SELECT status FROM t_compliance_finding WHERE id=" + findingId, String.class));
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE recipient_user_id=" + hrUserId, Integer.class));
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE recipient_user_id=" + salesUserId, Integer.class));
    }

    @Test
    void 担当営業と要員が論理削除されても稼動中派遣契約の抵触日通知はHRへ送られる() {
        Long salesUserId = insertUser("ownership-limitation-sales", "営業");
        Long hrUserId = insertUser("ownership-limitation-hr", "HR");
        Long contractId = insertContract(salesUserId, "C-202612-0013",
                LocalDate.of(2026, 1, 1), LocalDate.of(2030, 12, 31));
        insertProfile(contractId, asOf.toLocalDate().plusDays(90), asOf.toLocalDate().plusDays(400));
        jdbcTemplate.update("UPDATE sys_user SET deleted_flag=1 WHERE id=" + salesUserId);
        jdbcTemplate.update("UPDATE t_engineer SET deleted_flag=1 WHERE id="
                + "(SELECT engineer_id FROM t_contract WHERE id=" + contractId + ")");

        assertEquals(1, complianceDeadlineService.process(asOf), "HR宛の90日前段階1件");
        assertEquals(1, limitationNotificationCount());
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE recipient_user_id=" + hrUserId, Integer.class));
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE recipient_user_id=" + salesUserId, Integer.class));
    }

    @Test
    void 論理削除済み契約のfindingは通知されず閉じられる() {
        insertUser("deadline-hr-logical-deleted", "HR");
        Long contractId = insertContract(null, "C-202612-0014",
                LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31));
        long findingId = insertFinding(contractId, "D-DELETED", asOf.toLocalDate().plusDays(90));
        jdbcTemplate.update("UPDATE t_contract SET deleted_flag=1 WHERE id=" + contractId);

        assertEquals(0, complianceDeadlineService.process(asOf));
        assertEquals(0, totalNotificationCount());
        assertEquals("RESOLVED", jdbcTemplate.queryForObject(
                "SELECT status FROM t_compliance_finding WHERE id=" + findingId, String.class));
    }

    // ===== データ準備 =====

    private Long insertUser(String username, String role) {
        jdbcTemplate.update("INSERT INTO sys_user (username, real_name, role, status, password) "
                + "VALUES (?, ?, ?, 1, 'x')", username, username + "名", role);
        return jdbcTemplate.queryForObject("SELECT id FROM sys_user WHERE username=?", Long.class, username);
    }

    private long insertContract(Long salesUserId) {
        jdbcTemplate.update("INSERT INTO m_customer (company_name) VALUES ('dl customer')");
        Long customerId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_customer WHERE company_name='dl customer'", Long.class);
        jdbcTemplate.update("INSERT INTO t_engineer (full_name, employment_type, status) VALUES ('dl engineer', '正社員', 'Bench')");
        Long engineerId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_engineer WHERE full_name='dl engineer'", Long.class);
        jdbcTemplate.update("INSERT INTO t_project (project_name, customer_id) VALUES ('dl project', ?)", customerId);
        Long projectId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_project WHERE project_name='dl project'", Long.class);
        jdbcTemplate.update("INSERT INTO t_contract "
                + "(engineer_id, project_id, customer_id, contract_type, start_date, end_date, status, selling_price, cost_price, sales_user_id) "
                + "VALUES (?, ?, ?, '派遣', '2026-01-01', '2026-12-31', '稼動中', 100, 50, ?)",
                engineerId, projectId, customerId, salesUserId);
        return jdbcTemplate.queryForObject("SELECT id FROM t_contract WHERE engineer_id=?", Long.class, engineerId);
    }

    private Long insertContract(Long salesUserId, String contractNo, LocalDate startDate, LocalDate endDate) {
        jdbcTemplate.update("INSERT INTO m_customer (company_name) VALUES (?)", "dl customer " + contractNo);
        Long customerId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_customer WHERE company_name=?", Long.class, "dl customer " + contractNo);
        jdbcTemplate.update("INSERT INTO t_engineer (full_name, employment_type, status) VALUES (?, '正社員', 'Bench')",
                "dl engineer " + contractNo);
        Long engineerId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_engineer WHERE full_name=?", Long.class, "dl engineer " + contractNo);
        jdbcTemplate.update("INSERT INTO t_project (project_name, customer_id) VALUES (?, ?)",
                "dl project " + contractNo, customerId);
        Long projectId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_project WHERE project_name=?", Long.class, "dl project " + contractNo);
        jdbcTemplate.update("INSERT INTO t_contract "
                + "(contract_no, engineer_id, project_id, customer_id, contract_type, start_date, end_date, status, selling_price, cost_price, sales_user_id) "
                + "VALUES (?, ?, ?, ?, '派遣', ?, ?, '稼動中', 100, 50, ?)",
                contractNo, engineerId, projectId, customerId, startDate, endDate, salesUserId);
        return jdbcTemplate.queryForObject("SELECT id FROM t_contract WHERE contract_no=?", Long.class, contractNo);
    }

    private void insertProfile(Long contractId, LocalDate workplaceLimitationDate,
                               LocalDate organizationLimitationDate) {
        jdbcTemplate.update("INSERT INTO t_contract_compliance_profile "
                + "(tenant_id, contract_id, workplace_limitation_date, organization_limitation_date) "
                + "VALUES ('default', ?, ?, ?)", contractId, workplaceLimitationDate, organizationLimitationDate);
    }

    /** 就業事業所・組織単位を登録したprofile（計算値が出る前提）。抵触日の登録値は引数どおり。 */
    private void insertWorkplaceProfile(Long contractId, LocalDate workplaceLimitationDate,
                                        LocalDate organizationLimitationDate) {
        Long customerId = jdbcTemplate.queryForObject(
                "SELECT customer_id FROM t_contract WHERE id=?", Long.class, contractId);
        jdbcTemplate.update("INSERT INTO m_workplace (tenant_id, customer_id, name) VALUES ('default', ?, ?)",
                customerId, "dl workplace " + contractId);
        Long workplaceId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_workplace WHERE name=?", Long.class, "dl workplace " + contractId);
        jdbcTemplate.update("INSERT INTO m_workplace_unit (tenant_id, workplace_id, name) VALUES ('default', ?, ?)",
                workplaceId, "dl unit " + contractId);
        Long unitId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_workplace_unit WHERE name=?", Long.class, "dl unit " + contractId);
        jdbcTemplate.update("INSERT INTO t_contract_compliance_profile "
                + "(tenant_id, contract_id, workplace_id, workplace_unit_id,"
                + " workplace_limitation_date, organization_limitation_date) "
                + "VALUES ('default', ?, ?, ?, ?, ?)",
                contractId, workplaceId, unitId, workplaceLimitationDate, organizationLimitationDate);
    }

    private int limitationNotificationCount() {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE dedupe_key LIKE 'COMPLIANCE_LIMITATION_DATE%'",
                Integer.class);
        return count == null ? 0 : count;
    }

    private String limitationMessage() {
        return jdbcTemplate.queryForObject(
                "SELECT message FROM t_notification WHERE dedupe_key LIKE 'COMPLIANCE_LIMITATION_DATE%'"
                        + " ORDER BY id LIMIT 1", String.class);
    }

    private long insertFinding(long contractId, String code, LocalDate dueDate) {
        jdbcTemplate.update("INSERT INTO t_compliance_finding "
                + "(tenant_id, contract_id, code, severity, status, condition_fingerprint, due_date) "
                + "VALUES ('default', ?, ?, 'WARNING', 'OPEN', 'fp-" + code + "', ?)", contractId, code, dueDate);
        return jdbcTemplate.queryForObject(
                "SELECT id FROM t_compliance_finding WHERE code=? AND condition_fingerprint='fp-" + code + "'", Long.class, code);
    }

    private int totalNotificationCount() {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_notification", Integer.class);
        return count == null ? 0 : count;
    }

    private int notificationCount() {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE dedupe_key LIKE 'COMPLIANCE_DEADLINE%'", Integer.class);
        return count == null ? 0 : count;
    }

    private int notificationCountFor(long findingId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE dedupe_key LIKE 'COMPLIANCE_DEADLINE:" + findingId + "%'",
                Integer.class);
        return count == null ? 0 : count;
    }
}
