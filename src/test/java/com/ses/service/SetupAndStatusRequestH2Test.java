package com.ses.service;

import com.ses.dto.contract.ContractStatusRequestDto;
import com.ses.dto.dashboard.SetupChecklistItemDto;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 初期設定のチェックリスト（#1602）と、契約の状態変更の申請の状況（#1595）の SQL を H2 で通す。 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class SetupAndStatusRequestH2Test {

    @Autowired
    private SetupChecklistService checklistService;
    @Autowired
    private ContractStatusRequestQuery statusRequestQuery;
    @Autowired
    private com.ses.controller.api.DashboardApiController dashboardController;
    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void bindTenant() {
        AccountingTenantContextHolder.setTenantId("default");
    }

    @AfterEach
    void clearTenant() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void 所属と紐付けの無い利用者を数え所属を登録すると減る() {
        Map<String, SetupChecklistItemDto> before = byKey();
        assertEquals(List.of("legalEntity", "issuerProfile", "bankAccount", "registrationNumber", "affiliation",
                        "employeeLink", "calendar", "expenseRoute", "leaveRoute", "lifecycleTemplate", "paidLeave",
                        "payroll", "portalDomain"),
                checklistService.list().stream().map(SetupChecklistItemDto::key).toList());

        long sales = insertUser("setup-sales", "営業");
        insertUser("setup-member", "要員");
        insertUser("setup-admin", "管理者");
        Map<String, SetupChecklistItemDto> missing = byKey();
        // 管理者は所属が無くても登録できるため数えない。要員は紐付けの項目だけで数える。
        assertEquals(before.get("affiliation").missingCount() + 1, missing.get("affiliation").missingCount());
        assertEquals(before.get("employeeLink").missingCount() + 1, missing.get("employeeLink").missingCount());
        assertFalse(missing.get("affiliation").done());

        jdbc.update("INSERT INTO m_organization_unit (legal_entity_id, code, name, type, valid_from, status, deleted_flag) "
                + "VALUES (1, 'SETUP-1602', '初期設定テスト', '事業部', '2020-01-01', '有効', 0)");
        Long organizationId = jdbc.queryForObject(
                "SELECT id FROM m_organization_unit WHERE code = 'SETUP-1602'", Long.class);
        jdbc.update("INSERT INTO t_user_organization (user_id, organization_id, primary_flag, valid_from, deleted_flag) "
                + "VALUES (?, ?, 1, '2020-01-01', 0)", sales, organizationId);
        assertEquals(before.get("affiliation").missingCount(), byKey().get("affiliation").missingCount());
    }

    @Test
    void 全社の休日の表は済みにせず法人の表で済みになる() {
        jdbc.update("UPDATE m_work_calendar SET deleted_flag = 1");
        jdbc.update("UPDATE m_organization_unit SET deleted_flag = 1");
        jdbc.update("INSERT INTO m_organization_unit (legal_entity_id, code, name, type, valid_from, status, deleted_flag) "
                + "VALUES (1602, 'SETUP-CAL-1', '法人Aの組織', '事業部', '2020-01-01', '有効', 0), "
                + "(1603, 'SETUP-CAL-2', '法人Bの組織', '事業部', '2020-01-01', '有効', 0)");
        jdbc.update("INSERT INTO m_work_calendar (name, valid_from, status, deleted_flag) VALUES ('全社', '2020-01-01', '有効', 0)");
        assertFalse(byKey().get("calendar").done());
        jdbc.update("INSERT INTO m_work_calendar (legal_entity_id, name, valid_from, status, deleted_flag) "
                + "VALUES (1602, '法人A', '2020-01-01', '有効', 0)");
        assertEquals(1, byKey().get("calendar").missingCount(), "ほかの法人の組織はまだ使えない");
        jdbc.update("INSERT INTO m_work_calendar (legal_entity_id, name, valid_from, status, deleted_flag) "
                + "VALUES (1603, '法人B', '2020-01-01', '有効', 0)");
        assertTrue(byKey().get("calendar").done());
    }

    /** 2027-01-01 の再確認で、案内の無いまま残っていた会社情報・振込先・登録番号・ポータルの URL。 */
    @Test
    void 会社情報と振込先と登録番号とポータルの公開先の不足を数える() {
        jdbc.update("UPDATE m_organization_unit SET deleted_flag = 1");
        jdbc.update("INSERT INTO m_organization_unit (legal_entity_id, code, name, type, valid_from, status, deleted_flag) "
                + "VALUES (1604, 'SETUP-ISS-1', '法人Cの組織1', '事業部', '2020-01-01', '有効', 0), "
                + "(1604, 'SETUP-ISS-2', '法人Cの組織2', '事業部', '2020-01-01', '有効', 0)");
        for (String key : List.of("issuerProfile", "bankAccount", "registrationNumber")) {
            assertEquals(1, byKey().get(key).missingCount(), key + " は組織でなく法人の数で数える");
            assertEquals("/system-config/issuer-profile", byKey().get(key).link());
        }
        assertTrue(byKey().get("registrationNumber").optional(), "免税事業者は登録番号を持たない");

        jdbc.update("INSERT INTO t_issuer_profile (legal_entity_id, legal_name, address_line1, phone) "
                + "VALUES (1604, '株式会社テスト', '東京都', ' ')");
        assertFalse(byKey().get("issuerProfile").done(), "電話が空なら済みにしない");
        jdbc.update("UPDATE t_issuer_profile SET phone = '03-0000-0000', registration_number = 'T1234567890123' "
                + "WHERE legal_entity_id = 1604");
        jdbc.update("INSERT INTO t_issuer_bank_account (legal_entity_id, bank_name) VALUES (1604, 'テスト銀行')");
        for (String key : List.of("issuerProfile", "bankAccount", "registrationNumber")) {
            assertTrue(byKey().get(key).done(), key);
        }
        assertFalse(byKey().get("portalDomain").done(), "初期値の localhost は未設定として出す");
        assertTrue(byKey().get("portalDomain").optional());
    }

    @Test
    void 反映されていない最新の申請だけを理由つきで返す() {
        insertRequest("SR-1", "contract.activate", 990001L, "rejected", "{\"status\":\"稼動中\"}");
        Long rejected = jdbc.queryForObject("SELECT id FROM t_approval_request WHERE request_no = 'SR-1'", Long.class);
        jdbc.update("INSERT INTO t_approval_action (tenant_id, request_id, round_no, step_no, slot_index, "
                + "approver_user_id, approver_slot_user_id, action, comment, acted_at) "
                + "VALUES ('default', ?, 1, 1, 0, 1, 1, 'REJECT', '単価の確認が必要', CURRENT_TIMESTAMP)", rejected);
        insertRequest("SR-2", "contract.status", 990002L, "in_review", "{\"status\":\"解約\"}");
        insertRequest("SR-3", "contract.activate", 990003L, "approved", "{\"status\":\"稼動中\"}");

        Map<Long, ContractStatusRequestDto> result =
                statusRequestQuery.latest(List.of(990001L, 990002L, 990003L), "default");

        assertEquals("稼動中", result.get(990001L).requestedStatus());
        assertEquals("rejected", result.get(990001L).approvalStatus());
        assertEquals("単価の確認が必要", result.get(990001L).comment());
        assertEquals("解約", result.get(990002L).requestedStatus());
        assertFalse(result.containsKey(990003L), "承認が済んだ申請は状態に反映されているので返さない");
        assertTrue(statusRequestQuery.latest(List.of(990001L), "other-tenant").isEmpty());
    }

    /** 件数だけでも設定の状況が分かるため、管理者以外には返さない。 */
    @Test
    void チェックリストは管理者だけが取得できる() {
        try {
            loginAs("HR");
            org.junit.jupiter.api.Assertions.assertThrows(
                    org.springframework.security.access.AccessDeniedException.class,
                    () -> dashboardController.getSetupChecklist());
            loginAs("管理者");
            assertEquals(13, dashboardController.getSetupChecklist().getData().size());
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    private static void loginAs(String role) {
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                new org.springframework.security.authentication.UsernamePasswordAuthenticationToken("u", "n/a",
                        List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_" + role))));
    }

    private Map<String, SetupChecklistItemDto> byKey() {
        return checklistService.list().stream()
                .collect(Collectors.toMap(SetupChecklistItemDto::key, Function.identity()));
    }

    private long insertUser(String username, String role) {
        jdbc.update("INSERT INTO sys_user (tenant_id, username, password, real_name, role, status, deleted_flag) "
                + "VALUES ('default', ?, 'x', ?, ?, 1, 0)", username, username, role);
        return jdbc.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
    }

    private void insertRequest(String no, String type, long contractId, String status, String payload) {
        jdbc.update("INSERT INTO t_approval_request (tenant_id, request_no, request_type, target_type, target_id, "
                        + "target_version, applicant_id, payload_json, route_snapshot_json, status, current_step, round_no, requested_at, "
                        + "idempotency_key, version) VALUES ('default', ?, ?, 'CONTRACT', ?, 0, 1, ?, '{}', ?, 1, 1, "
                        + "CURRENT_TIMESTAMP, ?, 0)",
                no, type, contractId, payload, status, no);
    }
}
