package com.ses.service.health;

import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.dto.health.HealthDtos;
import com.ses.entity.HealthCheckup;
import com.ses.entity.HealthCheckupItemResult;
import com.ses.entity.HealthPolicy;
import com.ses.entity.HealthWorker;
import com.ses.entity.LaborWorkplace;
import com.ses.entity.SysUser;
import com.ses.entity.UserPermissionGroup;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserPermissionGroupMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #1534 の健康系2件の H2 結合テスト:
 * 1. KB-14b: 定期健診で胸部エックス線検査は 20・25・30・35・40 歳で省略不可、
 *    19・21・24・26・29・31・34・36・39 歳と誕生日の前日は省略可、
 *    貧血等 5 項目は変わらず、雇入れ時は全年齢で省略不可。
 * 4. KA-23b: 有効な取扱い方針が 5 つの役割すべてで見え、PDF を開ける。
 *    適用前・終了後・周知日なしは出ず、担当者用 API の権限は緩めない。
 */
@SpringBootTest
@ActiveProfiles("test")
@Sql(scripts = "/sql/permission-group-seed-h2.sql")
@Transactional
class HealthIssue1534H2Test {

    private static final byte[] PDF_BYTES = "%PDF-1.4\n1 0 obj\n<<>>\nendobj\ntrailer\n<<>>\n%%EOF\n"
            .getBytes(StandardCharsets.US_ASCII);

    @Autowired
    private HealthServiceImpl healthService;
    @Autowired
    private UserPermissionGroupMapper userPermissionGroupMapper;
    @Autowired
    private SysUserMapper sysUserMapper;
    @Autowired
    private JdbcTemplate jdbc;

    private SysUser officer;
    private LaborWorkplace workplace;
    private int sequence;

    @BeforeEach
    void setUp() {
        officer = insertUser("issue1534-officer", "HR");
        assign(officer.getId(), 7L);
        authenticate(officer);

        LaborWorkplace wp = new LaborWorkplace();
        wp.setName("架空事業場1534");
        wp.setConfirmedHeadcount(60);
        workplace = healthService.saveWorkplace(wp);

        ensureHealthPolicyDocumentType();

        // schema-health-h2.sql は CREATE TABLE を含むため @Sql で実行すると H2 が自動 commit し、
        // 他テストの前提（URINE など）を壊す。必要な6項目だけをトランザクション内で投入する。
        seedCheckupItemsFromSchemaH2();
    }

    /**
     * HEALTH_POLICY の文書種別行を有効な状態で用意する（#1543）。
     * 共有H2では他テストの残した行が deleted_flag=1 や direction違いのまま
     * 残ることがあり、WHERE NOT EXISTS だけの投入ではその行を拾って
     * selectActiveByCode が空になり、実行順で savePolicy が落ちていた。
     * 既存行は正規化し、無ければ投入する。
     */
    private void ensureHealthPolicyDocumentType() {
        jdbc.update("INSERT INTO m_document_type "
                + "(code, name, direction, retention_years, retention_start_rule, legal_hold_supported) "
                + "SELECT 'HEALTH_POLICY', '健康情報の取扱規程', 'INTERNAL', 5, 'TRANSACTION_DATE', 1 "
                + "WHERE NOT EXISTS (SELECT 1 FROM m_document_type WHERE code = 'HEALTH_POLICY')");
        jdbc.update("UPDATE m_document_type SET name = '健康情報の取扱規程', direction = 'INTERNAL', "
                + "retention_years = 5, retention_start_rule = 'TRANSACTION_DATE', "
                + "legal_hold_supported = 1, deleted_flag = 0 WHERE code = 'HEALTH_POLICY'");
    }

    @Test
    void 文書種別行が論理削除や方向違いで残っていても方針を保存できる() {
        // #1543 の再現: 他テストが残した無効な行を模してから前提を用意し直す。
        jdbc.update("UPDATE m_document_type SET deleted_flag = 1, direction = 'OUTGOING' "
                + "WHERE code = 'HEALTH_POLICY'");
        ensureHealthPolicyDocumentType();
        HealthPolicy saved = savePolicy("v1543", LocalDate.now().minusDays(10),
                LocalDate.now().minusDays(10), null, true);
        assertNotNull(saved.getId());
        assertNotNull(saved.getDocumentId());
    }

    private void seedCheckupItemsFromSchemaH2() {
        java.util.Set<String> targetCodes = java.util.Set.of(
                "CHEST_XRAY", "ANEMIA", "LIVER", "LIPID", "GLUCOSE", "ECG");
        java.util.regex.Pattern rowPattern = java.util.regex.Pattern.compile(
                "UNION ALL SELECT '([A-Z_]+)', '([^']+)', (\\d+), NULL, (\\d+), '([^']+)', NULL, NULL, (\\d+)");
        String sql;
        try {
            sql = java.nio.file.Files.readString(
                    java.nio.file.Path.of("src/test/resources/sql/schema-health-h2.sql"),
                    StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            throw new IllegalStateException("schema-health-h2.sql を読めません", e);
        }
        int inserted = 0;
        java.util.regex.Matcher matcher = rowPattern.matcher(sql);
        while (matcher.find()) {
            String code = matcher.group(1);
            if (!targetCodes.contains(code)) {
                continue;
            }
            jdbc.update("INSERT INTO m_health_checkup_item "
                            + "(tenant_id, item_code, item_name, omittable_flag, omit_min_age, omit_max_age, "
                            + "omit_always_ages, valid_from, valid_to, sort_order) "
                            + "SELECT 'default', ?, ?, ?, NULL, ?, ?, NULL, NULL, ? "
                            + "WHERE NOT EXISTS (SELECT 1 FROM m_health_checkup_item "
                            + "WHERE tenant_id = 'default' AND item_code = ?)",
                    code,
                    matcher.group(2),
                    Integer.parseInt(matcher.group(3)),
                    Integer.parseInt(matcher.group(4)),
                    matcher.group(5),
                    Integer.parseInt(matcher.group(6)),
                    code);
            inserted++;
        }
        assertEquals(targetCodes.size(), inserted, "schema-health-h2.sql から対象6項目を読めること");
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void 胸部エックス線は20_25_30_35_40歳で省略を断り境界年齢と誕生日前日と他5項目と雇入れ時は期待どおり() {
        savePolicy("v1", LocalDate.now().minusDays(10), LocalDate.now().minusDays(10), null, false);
        LocalDate taken = LocalDate.of(2026, 6, 1);

        // 20・25・30・35・40 歳は断る、誕生日前日は通る
        for (int age : List.of(20, 25, 30, 35, 40)) {
            HealthWorker exact = createWorker(taken.minusYears(age));
            BusinessException ex = assertThrows(BusinessException.class,
                    () -> saveOmitted("PERIODIC", exact.getId(), taken, "CHEST_XRAY"));
            assertEquals("error.health.omitNotAllowedForAge", ex.getMessageKey(), age + "歳は省略不可");

            HealthWorker dayBefore = createWorker(taken.minusYears(age).plusDays(1));
            assertNotNull(saveOmitted("PERIODIC", dayBefore.getId(), taken, "CHEST_XRAY").getId(),
                    age + "歳の誕生日前日は省略可");
        }
        // 19・21・24・26・29・31・34・36・39 歳は理由があれば省略できる
        for (int age : List.of(19, 21, 24, 26, 29, 31, 34, 36, 39)) {
            HealthWorker w = createWorker(taken.minusYears(age));
            assertNotNull(saveOmitted("PERIODIC", w.getId(), taken, "CHEST_XRAY").getId(),
                    age + "歳は省略可");
        }
        // 貧血等の 5 項目は '35' のまま（30歳は省略可、35歳は不可。1年度1件制約のため要員を分ける）
        for (String code : List.of("ANEMIA", "LIVER", "LIPID", "GLUCOSE", "ECG")) {
            HealthWorker age30 = createWorker(taken.minusYears(30));
            HealthWorker age35 = createWorker(taken.minusYears(35));
            assertNotNull(saveOmitted("PERIODIC", age30.getId(), taken, code).getId(), code + " 30歳は省略可");
            BusinessException ex = assertThrows(BusinessException.class,
                    () -> saveOmitted("PERIODIC", age35.getId(), taken, code));
            assertEquals("error.health.omitNotAllowedForAge", ex.getMessageKey(), code + " 35歳は省略不可");
        }
        // 雇入れ時はどの年齢でも省略不可
        for (int age : List.of(24, 30, 39)) {
            HealthWorker w = createWorker(taken.minusYears(age));
            BusinessException ex = assertThrows(BusinessException.class,
                    () -> saveOmitted("HIRE", w.getId(), taken, "CHEST_XRAY"));
            assertEquals("error.health.hireCannotOmit", ex.getMessageKey(), "雇入れ時 " + age + "歳は省略不可");
        }
    }

    @Test
    void 有効な取扱い方針とPDFは5役割すべてで開けて担当者用APIは403のまま() throws Exception {
        LocalDate today = LocalDate.now();
        // 古い版（終了済み）・適用前・周知日なしを混在させても、いま有効な版だけが返る
        savePolicy("v0-old", today.minusDays(90), today.minusDays(80), today.minusDays(10), true);
        HealthPolicy active = savePolicy("v1-active", today.minusDays(20), today.minusDays(10),
                today.plusDays(30), true);
        savePolicy("v2-future", today.minusDays(5), today.plusDays(1), today.plusDays(60), true);
        savePolicy("v3-unnotified", today.minusDays(1), null, today.plusDays(90), true);

        // 登録者名や古い版の文言がDTOに出ない構造であること
        var fields = java.util.Arrays.stream(HealthDtos.EffectivePolicyView.class.getRecordComponents())
                .map(java.lang.reflect.RecordComponent::getName).toList();
        assertEquals(List.of("versionLabel", "effectiveFrom", "notifiedOn", "hasDocument"), fields);

        for (String role : List.of("管理者", "営業", "HR", "マネージャー", "要員")) {
            SysUser viewer = insertUser("policy-viewer-" + role, role);
            authenticate(viewer);

            HealthDtos.ProfileHealthView profile = healthService.profileHealth();
            assertNull(profile.worker(), role + " は対象者未登録でも方針を受け取れる");
            assertNotNull(profile.effectivePolicy());
            assertEquals("v1-active", profile.effectivePolicy().versionLabel());
            assertEquals(today.minusDays(10), profile.effectivePolicy().effectiveFrom());
            assertEquals(today.minusDays(20), profile.effectivePolicy().notifiedOn());
            assertTrue(profile.effectivePolicy().hasDocument());

            try (InputStream in = healthService.openOwnEffectivePolicyDocument()) {
                assertArrayEquals(PDF_BYTES, in.readAllBytes(), role + " が開く PDF は登録物と同じ");
            }

            // 担当者用の入口は引き続き 403
            BusinessException denied = assertThrows(BusinessException.class,
                    () -> healthService.openPolicyDocument(active.getId()));
            assertEquals(403, denied.getCode(), role + " は担当者用 PDF 入口を開けない");
        }

        // 対象者登録済みの本人でも、自分の情報と一緒に有効な方針だけが見える
        authenticate(officer);
        HealthWorker registered = createWorker(LocalDate.of(1990, 4, 1));
        SysUser registeredUser = sysUserMapper.selectById(registered.getUserId());
        authenticate(registeredUser);
        HealthDtos.ProfileHealthView registeredProfile = healthService.profileHealth();
        assertNotNull(registeredProfile.worker());
        assertNotNull(registeredProfile.effectivePolicy());
        assertEquals("v1-active", registeredProfile.effectivePolicy().versionLabel());
    }

    @Test
    void 適用前_終了後_周知日なしの方針は出ず_PDFなしならhasDocumentがfalseになる() {
        LocalDate today = LocalDate.now();
        savePolicy("future", today.minusDays(1), today.plusDays(1), today.plusDays(30), true);
        savePolicy("expired", today.minusDays(20), today.minusDays(30), today.minusDays(1), true);
        savePolicy("unnotified", today.minusDays(5), today.minusDays(10), today.plusDays(30), true);
        jdbc.update("UPDATE t_health_policy SET notified_on = NULL WHERE version_label = 'unnotified'");

        SysUser viewer = insertUser("policy-none", "要員");
        authenticate(viewer);
        assertNull(healthService.profileHealth().effectivePolicy());
        assertEquals(404, assertThrows(BusinessException.class,
                () -> healthService.openOwnEffectivePolicyDocument()).getCode());

        // PDF 無しの有効方針を足すと、版と日付だけ出て download は 404
        authenticate(officer);
        savePolicy("no-pdf", today.minusDays(1), today.minusDays(1), null, false);
        authenticate(viewer);
        var effective = healthService.profileHealth().effectivePolicy();
        assertNotNull(effective);
        assertEquals("no-pdf", effective.versionLabel());
        assertEquals(today.minusDays(1), effective.effectiveFrom());
        assertEquals(today.minusDays(1), effective.notifiedOn());
        assertFalse(effective.hasDocument());
        assertEquals(404, assertThrows(BusinessException.class,
                () -> healthService.openOwnEffectivePolicyDocument()).getCode());
    }

    private HealthPolicy savePolicy(String label, LocalDate notifiedOn,
                                    LocalDate effectiveFrom, LocalDate effectiveTo, boolean withPdf) {
        HealthPolicy policy = new HealthPolicy();
        policy.setVersionLabel(label);
        policy.setDecidedOn(LocalDate.now().minusDays(30));
        policy.setNotifiedOn(notifiedOn);
        policy.setEffectiveFrom(effectiveFrom);
        policy.setEffectiveTo(effectiveTo);
        MockMultipartFile file = withPdf
                ? new MockMultipartFile("file", "policy.pdf", "application/pdf", PDF_BYTES)
                : null;
        return healthService.savePolicy(policy, file);
    }

    private HealthWorker createWorker(LocalDate birthDate) {
        HealthWorker input = new HealthWorker();
        input.setUserId(insertUser("worker-1534", "営業").getId());
        input.setWorkplaceId(workplace.getId());
        input.setBirthDate(birthDate);
        input.setHireDate(LocalDate.of(2020, 4, 1));
        input.setWeeklyScheduledMinutes(2400);
        input.setStandardWeeklyMinutes(2400);
        input.setIndefiniteFlag(1);
        return healthService.saveWorker(input);
    }

    private HealthCheckup saveOmitted(String type, Long workerId, LocalDate takenDate, String itemCode) {
        HealthCheckup checkup = new HealthCheckup();
        checkup.setWorkerId(workerId);
        checkup.setWorkplaceId(workplace.getId());
        checkup.setCheckupType(type);
        checkup.setFiscalYear(HealthRules.fiscalYear(takenDate));
        checkup.setTakenDate(takenDate);
        checkup.setStatus("TAKEN");
        HealthCheckupItemResult item = new HealthCheckupItemResult();
        item.setItemCode(itemCode);
        item.setResultStatus("OMITTED_BY_DOCTOR");
        item.setOmitReason("医師の判断により省略");
        return healthService.saveCheckup(checkup, List.of(item), null);
    }

    private SysUser insertUser(String prefix, String role) {
        SysUser user = new SysUser();
        user.setUsername(prefix + "-" + (++sequence));
        user.setPassword("x");
        user.setRealName(prefix);
        user.setRole(role);
        user.setTenantId("default");
        user.setStatus(1);
        sysUserMapper.insert(user);
        return user;
    }

    private void assign(Long userId, Long groupId) {
        UserPermissionGroup assignment = new UserPermissionGroup();
        assignment.setTenantId("default");
        assignment.setUserId(userId);
        assignment.setGroupId(groupId);
        userPermissionGroupMapper.insert(assignment);
    }

    private void authenticate(SysUser user) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(new LoginUser(user, List.of()), null, List.of()));
    }
}
