package com.ses.service.security;

import com.ses.config.LoginUser;
import com.ses.entity.SysUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * role別のaction権限matrixを、実際のseed状態に対してH2上で検証する。
 *
 * <p>この観点のtestが無かったためV64のseedがR3.1の後方互換を破っていた。
 * V64は各roleへ許可actionを列挙したが、action keyは{@link ActionPermissionResolver}が
 * URI rootから機械生成するため列挙しきれず、{@code dashboard.view}・{@code analytics.view}・
 * {@code quotation.view}・{@code *.delete}などが全roleで拒否されていた。
 *
 * <p>V67以降はinventory登録済みresource wildcardだけを許可し、未知rootは拒否する。
 */
@SpringBootTest
@ActiveProfiles("test")
@Sql(scripts = "/sql/permission-group-seed-h2.sql")
@Transactional
class ActionPermissionMatrixTest {

    /** 旧menu権限で到達できた既知業務action。 */
    private static final List<String> BUSINESS_ACTIONS = List.of(
            "dashboard.view", "analytics.view", "quotation.view", "quotation.create",
            "work-record.view", "sales-performance.view", "monthly-closing.view",
            "email.view", "skill-tag.view", "organization.view",
            "invoice.view", "engineer.view", "engineer.update", "customer.view",
            "contract.view", "export.execute", "file.download",
            "document.view", "document.create");

    @Autowired
    private AuthorizationService authorizationService;

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void group割当済みの営業は旧menu相当の業務actionを全て実行できる() {
        Authentication authentication = authenticate(9001L, "営業");
        for (String action : BUSINESS_ACTIONS) {
            assertTrue(authorizationService.isAllowed(authentication, action), action + " が拒否された");
        }
    }

    @Test
    void group割当済みのHRも旧menu相当の業務actionを全て実行できる() {
        Authentication authentication = authenticate(9002L, "HR");
        for (String action : BUSINESS_ACTIONS) {
            assertTrue(authorizationService.isAllowed(authentication, action), action + " が拒否された");
        }
    }

    /**
     * CRM(S08)。V73が `/crm/*` menuを 管理者/マネージャー/営業 へ付与しているので、
     * action層の母集団もそれに一致していなければならない（design §6.2）。
     * `crm` を RESOURCE_NAMES へ登録しただけでは足りず、V66_1以降は
     * 既知resource wildcardの列挙制なので `crm.*` のseed（V74）も要る。
     */
    @Test
    void CRMは営業とマネージャーに許可されHRと要員には許可されない() {
        for (String action : List.of("crm.view", "crm.create", "crm.update", "crm.delete")) {
            assertTrue(authorizationService.isAllowed(authenticate(9001L, "営業"), action),
                    "営業に " + action + " が拒否された");
            assertTrue(authorizationService.isAllowed(authenticate(9003L, "マネージャー"), action),
                    "マネージャーに " + action + " が拒否された");
            assertFalse(authorizationService.isAllowed(authenticate(9002L, "HR"), action),
                    "HRに " + action + " が許可された（design §6.2でCRMはHR不可視）");
            assertFalse(authorizationService.isAllowed(authenticate(9004L, "要員"), action),
                    "要員に " + action + " が許可された");
        }
    }

    /**
     * S05(V68/V69)・S06(V70)が m_menu へ足した resource は、`RESOURCE_NAMES` には登録済みだったが
     * `t_permission_group_action` へのseedが無く、group割当済みの非管理者が出荷済み機能で
     * 403になっていた（S08 Round 2 で発見。V74で補完）。
     */
    @Test
    void 生産性向上機能とBP会社管理もmenu付与と同じroleで実行できる() {
        for (String action : List.of("search.view", "task.view", "task.create",
                "saved-view.view", "batch-operation.create")) {
            assertTrue(authorizationService.isAllowed(authenticate(9001L, "営業"), action),
                    "営業に " + action + " が拒否された");
            assertTrue(authorizationService.isAllowed(authenticate(9002L, "HR"), action),
                    "HRに " + action + " が拒否された");
            assertTrue(authorizationService.isAllowed(authenticate(9003L, "マネージャー"), action),
                    "マネージャーに " + action + " が拒否された");
        }
        // V70のmenu付与は 管理者/営業/マネージャー なのでHRは対象外
        assertTrue(authorizationService.isAllowed(authenticate(9001L, "営業"), "bp-company.view"));
        assertTrue(authorizationService.isAllowed(authenticate(9003L, "マネージャー"), "bp-company.view"));
        assertFalse(authorizationService.isAllowed(authenticate(9002L, "HR"), "bp-company.view"));
    }

    /** URI→action keyの解決自体が壊れると、上のmatrixは全て素通り(null)になる。 */
    @Test
    void CRMのURIがaction_keyへ解決される() {
        assertEquals("crm.view", ActionPermissionResolver.resolve("GET", "/api/crm/leads"));
        assertEquals("crm.view", ActionPermissionResolver.resolve("GET", "/api/crm/opportunities"));
        assertEquals("crm.create", ActionPermissionResolver.resolve("POST", "/api/crm/leads"));
        assertEquals("crm.update", ActionPermissionResolver.resolve("PUT", "/api/crm/opportunities/1"));
        assertEquals("crm.delete", ActionPermissionResolver.resolve("DELETE", "/api/crm/leads/1"));
        assertEquals("customer.view", ActionPermissionResolver.resolve("GET", "/api/customers/1/activities"));
        assertEquals("customer.update", ActionPermissionResolver.resolve("PUT", "/api/customers/1/activities/2"));
        assertEquals("crm.view", ActionPermissionResolver.resolve("GET", "/api/customers/1/contacts"));
    }

    /**
     * CROSS-P1-01: bp-affiliations / bp-migrations が未登録だと管理者も含めfilter 403になる。
     * affiliationsは既存のbp-company権限、migrationsは管理者到達可能な専用resourceへ解決する。
     */
    @Test
    void bpAffiliationsとbpMigrationsのURIがaction_keyへ解決され管理者は実行できる() {
        assertEquals("bp-company.view",
                ActionPermissionResolver.resolve("GET", "/api/bp-affiliations/engineer/1"));
        assertEquals("bp-migration.view",
                ActionPermissionResolver.resolve("GET", "/api/bp-migrations/exceptions"));
        assertTrue(authorizationService.isAllowed(authenticate(9000L, "管理者"), "bp-company.view"));
        assertTrue(authorizationService.isAllowed(authenticate(9000L, "管理者"), "bp-migration.view"));
        assertTrue(authorizationService.isAllowed(authenticate(9001L, "営業"), "bp-company.view"));
    }

    @Test
    void HRは顧客の活動を参照できるが登録変更とCRM専用導線は拒否される() {
        Authentication hr = authenticate(9002L, "HR");
        assertTrue(authorizationService.isAllowed(hr, "customer.view"));
        assertFalse(authorizationService.isAllowed(hr, "customer.update"));
        assertFalse(authorizationService.isAllowed(hr, "crm.view"));
    }

    @Test
    void 承認画面の口座actionは営業とマネージャーを拒否し管理者だけ表示できる() {
        assertFalse(authorizationService.isAllowed(authenticate(9001L, "営業"),
                "bp-company.bank-account.view"));
        assertFalse(authorizationService.isAllowed(authenticate(9003L, "マネージャー"),
                "bp-company.bank-account.view"));
        assertTrue(authorizationService.isAllowed(authenticate(9000L, "管理者"),
                "bp-company.bank-account.view"));
    }

    @Test
    void 既知resource許可を持つroleでも機密actionは拒否指定が優先される() {
        Authentication sales = authenticate(9001L, "営業");
        assertFalse(authorizationService.isAllowed(sales, "user.view"));
        assertFalse(authorizationService.isAllowed(sales, "user.delete"));
        assertFalse(authorizationService.isAllowed(sales, "identity-provider.create"));
        assertFalse(authorizationService.isAllowed(sales, "system-config.view"));
        assertFalse(authorizationService.isAllowed(sales, "permission.manage"));
        assertFalse(authorizationService.isAllowed(sales, "audit.security.view"));
        assertFalse(authorizationService.isAllowed(sales, "file.scan.retry"));
        assertFalse(authorizationService.isAllowed(sales, "payroll.view"));
        // NF07 W-5: privacy は既知resourceでも営業には開かない（role検査とV191のdeny）。
        assertFalse(authorizationService.isAllowed(sales, "privacy.view"));
        assertFalse(authorizationService.isAllowed(sales, "privacy.hold.manage"));
    }

    @Test
    void マネージャーは全権限wildcardを持たず機密actionを実行できない() {
        Authentication manager = authenticate(9003L, "マネージャー");
        // V64はrole-managerへ '*' をseedしており、action層が素通しになっていた。
        assertFalse(authorizationService.isAllowed(manager, "user.update"));
        assertFalse(authorizationService.isAllowed(manager, "identity-provider.create"));
        assertFalse(authorizationService.isAllowed(manager, "system-config.view"));
        assertFalse(authorizationService.isAllowed(manager, "permission.manage"));
        assertFalse(authorizationService.isAllowed(manager, "payroll.view"));
        assertFalse(authorizationService.isAllowed(manager, "audit.security.view"));
        assertFalse(authorizationService.isAllowed(manager, "file.scan.retry"));
        assertFalse(authorizationService.isAllowed(manager, "privacy.view"));
        assertFalse(authorizationService.isAllowed(manager, "privacy.hold.manage"));
        // 業務actionは従来どおり通る
        assertTrue(authorizationService.isAllowed(manager, "dashboard.view"));
        assertTrue(authorizationService.isAllowed(manager, "contract.cost.view"));
    }

    @Test
    void 原価参照はHRだけ拒否される() {
        assertFalse(authorizationService.isAllowed(authenticate(9002L, "HR"), "contract.cost.view"));
        assertTrue(authorizationService.isAllowed(authenticate(9001L, "営業"), "contract.cost.view"));
    }

    @Test
    void payrollはHRだけ許可される() {
        assertTrue(authorizationService.isAllowed(authenticate(9002L, "HR"), "payroll.view"));
        assertFalse(authorizationService.isAllowed(authenticate(9001L, "営業"), "payroll.view"));
        assertFalse(authorizationService.isAllowed(authenticate(9003L, "マネージャー"), "payroll.view"));
    }

    /**
     * 派遣管理（#1020）。賃金・待遇・苦情を扱うため管理者とHRだけ。
     * group割当済みはrole-hrへのdispatch-management.* seed（V242）で決まり、
     * group未割当のlegacy fallbackでも営業・マネージャーを拒否する。
     */
    @Test
    void 派遣管理は管理者とHRだけに許可される() {
        assertEquals("dispatch-management.view",
                ActionPermissionResolver.resolve("GET", "/api/dispatch-management/offices"));
        assertEquals("dispatch-management.create",
                ActionPermissionResolver.resolve("POST", "/api/dispatch-management/offices"));
        assertEquals("dispatch-management.update",
                ActionPermissionResolver.resolve("PUT", "/api/dispatch-management/offices/1"));
        assertEquals("dispatch-management.delete",
                ActionPermissionResolver.resolve("DELETE", "/api/dispatch-management/offices/1"));
        assertEquals("dispatch-management.view",
                ActionPermissionResolver.resolve("GET", "/dispatch-management"));
        for (String action : List.of("dispatch-management.view", "dispatch-management.create",
                "dispatch-management.update", "dispatch-management.delete")) {
            assertTrue(authorizationService.isAllowed(authenticate(9000L, "管理者"), action), action);
            assertTrue(authorizationService.isAllowed(authenticate(9002L, "HR"), action),
                    "group割当済みHRに " + action + " が拒否された");
            assertFalse(authorizationService.isAllowed(authenticate(9001L, "営業"), action), action);
            assertFalse(authorizationService.isAllowed(authenticate(9003L, "マネージャー"), action), action);
            assertFalse(authorizationService.isAllowed(authenticate(9004L, "要員"), action), action);
            // group未割当（legacy fallback）でも同じ結論になること。
            assertTrue(authorizationService.isAllowed(authenticate(9997L, "HR"), action),
                    "legacy HRに " + action + " が拒否された");
            assertFalse(authorizationService.isAllowed(authenticate(9999L, "営業"), action), action);
            assertFalse(authorizationService.isAllowed(authenticate(9996L, "マネージャー"), action), action);
        }
    }

    @Test
    void identityProviderとSystemConfigは管理者だけ許可される() {
        assertTrue(authorizationService.isAllowed(authenticate(9000L, "管理者"), "identity-provider.create"));
        assertTrue(authorizationService.isAllowed(authenticate(9000L, "管理者"), "system-config.view"));
        assertFalse(authorizationService.isAllowed(authenticate(9002L, "HR"), "identity-provider.create"));
        assertFalse(authorizationService.isAllowed(authenticate(9002L, "HR"), "system-config.view"));
        assertFalse(authorizationService.isAllowed(authenticate(9003L, "マネージャー"), "identity-provider.create"));
        assertFalse(authorizationService.isAllowed(authenticate(9003L, "マネージャー"), "system-config.view"));
    }

    /**
     * ENT-UI-A: 休日の設定（V210）。参照は管理者と HR、登録・変更は管理者だけ。HR の group は {@code work-calendar.*} を持つが、
     * 登録・変更は code（isAdminOnlyAction）が group の行に関係なく拒む。group の無い HR・営業も同じ結論になる。
     */
    @Test
    void 休日の設定は参照だけをHRに開き登録と変更は管理者だけにする() {
        assertEquals("work-calendar.view", ActionPermissionResolver.resolve("GET", "/api/work-calendars/1"));
        assertEquals("work-calendar.create", ActionPermissionResolver.resolve("POST", "/api/work-calendars"));
        assertEquals("work-calendar.update", ActionPermissionResolver.resolve("PUT", "/api/work-calendars/1/days"));
        assertTrue(authorizationService.isAllowed(authenticate(9002L, "HR"), "work-calendar.view"));
        assertFalse(authorizationService.isAllowed(authenticate(9001L, "営業"), "work-calendar.view"));
        assertFalse(authorizationService.isAllowed(authenticate(9003L, "マネージャー"), "work-calendar.view"));
        assertFalse(authorizationService.isAllowed(authenticate(9004L, "要員"), "work-calendar.view"));
        for (String action : List.of("work-calendar.create", "work-calendar.update", "work-calendar.delete",
                "work-calendar.unknown")) {
            assertTrue(authorizationService.isAllowed(authenticate(9000L, "管理者"), action), action);
            for (Authentication other : List.of(authenticate(9001L, "営業"), authenticate(9002L, "HR"),
                    authenticate(9003L, "マネージャー"), authenticate(9004L, "要員"), authenticate(9997L, "HR"),
                    authenticate(9999L, "営業"))) {
                SecurityContextHolder.getContext().setAuthentication(other);
                assertFalse(authorizationService.isAllowed(other, action), action);
            }
        }
    }

    /**
     * ENT-UI-A: 全ての組織への法人の割当ては、組織の登録とは別の action で、{@code organization.*} を持つ group でも管理者以外に許可しない。
     * 組織の他の操作の action は変わらない。
     */
    @Test
    void 全ての組織への法人の割当ては組織のwildcardを持つgroupでも管理者だけに許可される() {
        assertEquals("organization.legal-entity.view",
                ActionPermissionResolver.resolve("GET", "/api/organizations/legal-entity/preview"));
        assertEquals("organization.legal-entity.manage",
                ActionPermissionResolver.resolve("POST", "/api/organizations/legal-entity/assign"));
        assertEquals("organization.create", ActionPermissionResolver.resolve("POST", "/api/organizations"));
        assertEquals("organization.view", ActionPermissionResolver.resolve("GET", "/api/organizations/12"));
        for (String action : List.of("organization.legal-entity.view", "organization.legal-entity.manage")) {
            assertTrue(authorizationService.isAllowed(authenticate(9000L, "管理者"), action), action);
            assertFalse(authorizationService.isAllowed(authenticate(9001L, "営業"), action), action);
            assertFalse(authorizationService.isAllowed(authenticate(9002L, "HR"), action), action);
            assertFalse(authorizationService.isAllowed(authenticate(9003L, "マネージャー"), action), action);
            assertFalse(authorizationService.isAllowed(authenticate(9999L, "営業"), action), action);
        }
        assertTrue(authorizationService.isAllowed(authenticate(9003L, "マネージャー"), "organization.create"));
    }

    /** ENT-UI-A: 隔離中のファイルは管理者だけ。誤って {@code file.*} や '*' を持つ group でも開かない。 */
    @Test
    void 隔離中のファイルは管理者だけに許可される() {
        assertEquals("file-quarantine.view", ActionPermissionResolver.resolve("GET", "/api/file-quarantine/targets"));
        assertEquals("file-quarantine.create", ActionPermissionResolver.resolve("POST", "/api/file-quarantine/rescan"));
        assertEquals("file-quarantine.view", ActionPermissionResolver.resolve("GET", "/file-quarantine"));
        jdbcTemplate.update("INSERT INTO t_permission_group_action (tenant_id, group_id, action_key, deny_flag, deleted_flag) "
                + "VALUES ('default', 2, 'file-quarantine.*', 0, 0)");
        for (String action : List.of("file-quarantine.view", "file-quarantine.create")) {
            assertTrue(authorizationService.isAllowed(authenticate(9000L, "管理者"), action), action);
            assertFalse(authorizationService.isAllowed(authenticate(9001L, "営業"), action), action);
            assertFalse(authorizationService.isAllowed(authenticate(9002L, "HR"), action), action);
            assertFalse(authorizationService.isAllowed(authenticate(9003L, "マネージャー"), action), action);
            assertFalse(authorizationService.isAllowed(authenticate(9004L, "要員"), action), action);
            assertFalse(authorizationService.isAllowed(authenticate(9999L, "営業"), action), action);
        }
    }

    @Test
    void 要員は本人向け経路だけ実行できる() {
        Authentication member = authenticate(9004L, "要員");
        assertTrue(authorizationService.isAllowed(member, "my.view"));
        assertTrue(authorizationService.isAllowed(member, "my.update"));
        assertTrue(authorizationService.isAllowed(member, "file.download"));
        assertTrue(authorizationService.isAllowed(member, "profile.update"));
        assertFalse(authorizationService.isAllowed(member, "engineer.view"));
        assertFalse(authorizationService.isAllowed(member, "dashboard.view"));
        assertFalse(authorizationService.isAllowed(member, "contract.cost.view"));
    }

    /** group未割当（新規作成直後・移行漏れ）でも同じ結論になること。 */
    @Test
    void group未割当のlegacyFallbackもbaseline相当の範囲を維持する() {
        Authentication sales = authenticate(9999L, "営業");
        for (String action : BUSINESS_ACTIONS) {
            assertTrue(authorizationService.isAllowed(sales, action), "legacy: " + action + " が拒否された");
        }
        assertFalse(authorizationService.isAllowed(sales, "user.view"));
        assertFalse(authorizationService.isAllowed(sales, "identity-provider.create"));
        assertFalse(authorizationService.isAllowed(sales, "system-config.view"));
        assertFalse(authorizationService.isAllowed(sales, "payroll.view"));
        assertFalse(authorizationService.isAllowed(sales, "permission.manage"));

        Authentication member = authenticate(9998L, "要員");
        assertTrue(authorizationService.isAllowed(member, "my.view"));
        assertFalse(authorizationService.isAllowed(member, "dashboard.view"));

        Authentication hr = authenticate(9997L, "HR");
        assertTrue(authorizationService.isAllowed(hr, "payroll.view"));
        assertFalse(authorizationService.isAllowed(hr, "contract.cost.view"));
        assertFalse(authorizationService.isAllowed(hr, "identity-provider.create"));
        assertFalse(authorizationService.isAllowed(hr, "system-config.view"));
    }

    /** #1770・#1776・#1777: 標準groupでも、groupの無い利用者でも同じ境界になる。 */
    @Test
    void 営業とHRの書き込みの境界はgroupの有無で変わらない() {
        for (long salesId : new long[]{9001L, 9999L}) {
            Authentication sales = authenticate(salesId, "営業");
            for (String denied : List.of("engineer.delete", "email.create", "email.update", "email.delete")) {
                assertFalse(authorizationService.isAllowed(sales, denied), "営業 " + salesId + " に " + denied);
            }
            for (String kept : List.of("engineer.create", "engineer.update", "engineer.detail.delete", "email.view",
                    "customer.delete", "project.delete", "proposal.delete", "contract.delete",
                    "customer.workplace.update", "contract.labor.update",
                    "invoice.create", "invoice.update", "invoice.delete")) {
                assertTrue(authorizationService.isAllowed(sales, kept), "営業 " + salesId + " の " + kept);
            }
        }
        for (long hrId : new long[]{9002L, 9997L}) {
            Authentication hr = authenticate(hrId, "HR");
            for (String resource : List.of("customer", "project", "proposal", "contract")) {
                assertTrue(authorizationService.isAllowed(hr, resource + ".view"), "HR " + hrId + " の " + resource);
                for (String operation : List.of("create", "update", "delete")) {
                    assertFalse(authorizationService.isAllowed(hr, resource + "." + operation),
                            "HR " + hrId + " に " + resource + "." + operation);
                }
            }
            for (String kept : List.of("payroll.view", "monthly-closing.create", "monthly-closing.update",
                    "engineer.create", "engineer.update", "engineer.delete", "engineer.detail.delete",
                    "customer.workplace.create", "customer.workplace.update", "customer.workplace.delete",
                    "contract.labor.create", "contract.labor.update", "interview.view", "email.update")) {
                if (hrId == 9002L && kept.startsWith("interview.")) {
                    continue; // このH2のseedには面談（V269）の行が無い
                }
                assertTrue(authorizationService.isAllowed(hr, kept), "HR " + hrId + " の " + kept);
            }
        }
        Authentication manager = authenticate(9003L, "マネージャー");
        for (String kept : List.of("engineer.delete", "email.update", "customer.delete", "project.create",
                "proposal.update", "contract.delete", "contract.labor.update", "reconciliation.create",
                "invoice.create", "organization.create")) {
            assertTrue(authorizationService.isAllowed(manager, kept), "マネージャーの " + kept);
        }
    }

    /** 分けた action の URL の対応。派遣の労務の記録・配下の記録の削除は、親の登録・変更・削除と別に判定する。 */
    @Test
    void 派遣の労務と要員の配下の削除は別のactionへ解決される() {
        assertEquals("engineer.delete", ActionPermissionResolver.resolve("DELETE", "/api/engineers/5"));
        assertEquals("engineer.detail.delete", ActionPermissionResolver.resolve("DELETE", "/api/engineers/5/careers/1"));
        assertEquals("engineer.update", ActionPermissionResolver.resolve("PUT", "/api/engineers/5/careers/1"));
        assertEquals("customer.workplace.create",
                ActionPermissionResolver.resolve("POST", "/api/customers/3/workplaces"));
        assertEquals("customer.workplace.delete",
                ActionPermissionResolver.resolve("DELETE", "/api/customers/3/workplaces/2/units/1"));
        assertEquals("customer.view", ActionPermissionResolver.resolve("GET", "/api/customers/3/workplaces"));
        assertEquals("customer.create", ActionPermissionResolver.resolve("POST", "/api/customers/3/activities"));
        for (String child : List.of("compliance-documents/generate", "compliance-documents/8/confirm",
                "compliance-findings/2/resolve", "dispatch-records/complaints", "client-treatment-info")) {
            assertEquals("contract.labor.create", ActionPermissionResolver.resolve("POST", "/api/contracts/7/" + child));
        }
        assertEquals("contract.labor.update",
                ActionPermissionResolver.resolve("PUT", "/api/contracts/7/compliance-profile"));
        assertEquals("contract.view", ActionPermissionResolver.resolve("GET", "/api/contracts/7/compliance-profile"));
        assertEquals("contract.update", ActionPermissionResolver.resolve("PUT", "/api/contracts/7/renewal-decision"));
        assertEquals("contract.create", ActionPermissionResolver.resolve("POST", "/api/contracts/7/price-revisions"));
        assertEquals("contract.create", ActionPermissionResolver.resolve("POST", "/api/contracts/7/bp-orders"));
    }

    @Test
    void group割当済みとlegacyFallbackの双方で未知actionを拒否する() {
        assertFalse(authorizationService.isAllowed(
                authenticate(9001L, "営業"), "future-sensitive.view"));
        assertFalse(authorizationService.isAllowed(
                authenticate(9999L, "営業"), "future-sensitive.view"));
    }

    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    @Test
    void permissionGroupSeedの内容そのものを検査する() {
        // 非管理者group (2, 3, 4, 5) に action_key='*' AND deny_flag=0 が存在しないこと
        Integer nonAdminWildcardCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_permission_group_action WHERE group_id IN (2, 3, 4, 5) AND action_key = '*' AND deny_flag = 0",
                Integer.class);
        org.junit.jupiter.api.Assertions.assertEquals(0, nonAdminWildcardCount, "非管理者groupにグローバルな*許可が存在する");

        // role-admin (group 1) に baseline ('*') が1件存在すること
        Integer adminBaselineCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_permission_group_action WHERE group_id = 1 AND action_key = '*' AND deny_flag = 0",
                Integer.class);
        org.junit.jupiter.api.Assertions.assertEquals(1, adminBaselineCount, "管理者groupにbaselineが未セット");

        // manager(4) と sales(2) はV66の5件 + V78口座action + Fix Batch 1の2件で計8件。
        // V191（NF07 W-5）で privacy.* の deny、V193（NF-06）で import.metadata.manage の deny が各1件加わり、
        // 営業 10・HR 9・マネージャー 10 件。V317（#1770・#1776）で営業に4件、HRに12件を足した。
        Integer salesDenyCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_permission_group_action WHERE group_id = 2 AND deny_flag = 1", Integer.class);
        org.junit.jupiter.api.Assertions.assertEquals(14, salesDenyCount, "営業groupのdeny行数が不一致");

        Integer hrDenyCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_permission_group_action WHERE group_id = 3 AND deny_flag = 1", Integer.class);
        org.junit.jupiter.api.Assertions.assertEquals(21, hrDenyCount, "HRgroupのdeny行数が不一致");

        Integer managerDenyCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_permission_group_action WHERE group_id = 4 AND deny_flag = 1", Integer.class);
        org.junit.jupiter.api.Assertions.assertEquals(10, managerDenyCount, "マネージャーgroupのdeny行数が不一致");

        Integer salesBankDeny = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_permission_group_action WHERE group_id = 2 "
                        + "AND action_key = 'bp-company.bank-account.view' AND deny_flag = 1", Integer.class);
        org.junit.jupiter.api.Assertions.assertEquals(1, salesBankDeny,
                "営業groupにV78の口座action denyが必要");
        Integer managerBankDeny = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_permission_group_action WHERE group_id = 4 "
                        + "AND action_key = 'bp-company.bank-account.view' AND deny_flag = 1", Integer.class);
        org.junit.jupiter.api.Assertions.assertEquals(1, managerBankDeny,
                "マネージャーgroupにV78の口座action denyが必要");
    }

    // ---------------------------------------------------------------- NF07 W-5（production-bridge-phased-plan.md §6.5）

    /** privacy の代表action（未知subpathを含む）。BUSINESS_ACTIONS には足さない。 */
    private static final List<String> PRIVACY_ACTIONS = List.of(
            "privacy.view", "privacy.policy.view", "privacy.hold.manage", "privacy.hold.release",
            "privacy.unknown-sub.view");

    @Test
    void privacy系actionはprivacy_adminかrole_admin所属の管理者だけに許可される() {
        for (String action : PRIVACY_ACTIONS) {
            assertTrue(authorizationService.isAllowed(authenticate(9005L, "管理者"), action),
                    "privacy-adminだけの管理者に " + action + " が拒否された");
            // #1017: 管理者（標準）のままで使える
            assertTrue(authorizationService.isAllowed(authenticate(9007L, "管理者"), action),
                    "role-adminだけの管理者に " + action + " が拒否された");
            assertTrue(authorizationService.isAllowed(authenticate(9008L, "管理者"), action),
                    "role-adminとprivacy-adminの両方の管理者に " + action + " が拒否された");
            assertFalse(authorizationService.isAllowed(authenticate(9000L, "管理者"), action),
                    "group未割当の管理者に " + action + " が許可された");
            assertFalse(authorizationService.isAllowed(authenticate(9001L, "営業"), action));
            assertFalse(authorizationService.isAllowed(authenticate(9002L, "HR"), action));
            assertFalse(authorizationService.isAllowed(authenticate(9003L, "マネージャー"), action));
            assertFalse(authorizationService.isAllowed(authenticate(9004L, "要員"), action));
            // 9006: 営業を privacy-admin へ直接所属させた誤割当の再現。code の role 検査で拒否する。
            assertFalse(authorizationService.isAllowed(authenticate(9006L, "営業"), action),
                    "privacy-adminへ誤割当された営業に " + action + " が許可された");
        }
    }

    @Test
    void role_adminの管理者も他のgroupの拒否行があれば拒否優先でprivacyは使えない() {
        // 9013: 管理者を role-admin と role-sales（privacy.* の拒否行を持つ）の両方へ所属させる
        for (int groupId : new int[]{1, 2}) {
            jdbcTemplate.update("INSERT INTO t_user_permission_group (tenant_id, user_id, group_id, assigned_at, deleted_flag) "
                    + "VALUES ('default', 9013, ?, CURRENT_TIMESTAMP, 0)", groupId);
        }
        Authentication both = authenticate(9013L, "管理者");
        for (String action : PRIVACY_ACTIONS) {
            assertFalse(authorizationService.isAllowed(both, action), action);
        }
        // 管理者の業務actionは '*' で通るが、one-on-one.confidential は明示割当が無いため通らない（#750）
        assertTrue(authorizationService.isAllowed(both, "dashboard.view"));
        assertFalse(authorizationService.isAllowed(both, "one-on-one.confidential"));
    }

    @Test
    void privacy_admin所属の管理者は管理者の既存actionを失わない() {
        Authentication privacyAdmin = authenticate(9005L, "管理者");
        assertTrue(authorizationService.isAllowed(privacyAdmin, "dashboard.view"));
        assertTrue(authorizationService.isAllowed(privacyAdmin, "user.view"));
        // privacy-admin の '*' は one-on-one.confidential の明示割当ではない（#750）
        assertFalse(authorizationService.isAllowed(privacyAdmin, "one-on-one.confidential"));
        for (String action : BUSINESS_ACTIONS) {
            assertTrue(authorizationService.isAllowed(privacyAdmin, action), action + " が拒否された");
        }
    }

    @Test
    void legacy_fallbackはprivacy系actionを誰にも許可しない() {
        for (String action : PRIVACY_ACTIONS) {
            assertFalse(authorizationService.isAllowed(authenticate(9000L, "管理者"), action), "管理者: " + action);
            assertFalse(authorizationService.isAllowed(authenticate(9999L, "営業"), action), "営業: " + action);
            assertFalse(authorizationService.isAllowed(authenticate(9997L, "HR"), action), "HR: " + action);
        }
        // legacy の管理者は privacy 以外の既存actionを維持する
        assertTrue(authorizationService.isAllowed(authenticate(9000L, "管理者"), "dashboard.view"));
    }

    @Test
    void 全体baselineはprivacyの許可根拠にならない() {
        // '*' だけを複製し privacy.* の deny を欠いた group（運用上の誤り）を一時的に作る。
        jdbcTemplate.update("INSERT INTO m_permission_group (id, tenant_id, group_key, group_name, enabled, deleted_flag) "
                + "VALUES (99, 'default', 'copied-admin', '複製された管理者group', 1, 0)");
        jdbcTemplate.update("INSERT INTO t_permission_group_action (tenant_id, group_id, action_key, deny_flag, deleted_flag) "
                + "VALUES ('default', 99, '*', 0, 0)");
        jdbcTemplate.update("INSERT INTO t_user_permission_group (tenant_id, user_id, group_id, assigned_at, deleted_flag) "
                + "VALUES ('default', 9010, 99, CURRENT_TIMESTAMP, 0)");
        Authentication copiedAdmin = authenticate(9010L, "管理者");

        for (String action : PRIVACY_ACTIONS) {
            assertFalse(authorizationService.isAllowed(copiedAdmin, action), "'*' だけで " + action + " が許可された");
        }
        // privacy 以外の業務actionでは '*' は従来どおり baseline として働くが、
        // one-on-one.confidential は '*' だけでは開かない（#750）
        assertTrue(authorizationService.isAllowed(copiedAdmin, "dashboard.view"));
        assertFalse(authorizationService.isAllowed(copiedAdmin, "one-on-one.confidential"));
    }

    /**
     * #750: 1on1機密メモは HR と {@code one-on-one.confidential} 明示割当の管理者だけ。
     * role-admin（'*'）だけの一般管理者・privacy-admin・group未割当の管理者は読めない。
     * {@code one-on-one.*}（営業・HR・マネージャー既定 group の resource wildcard）も許可根拠にしない。
     */
    @Test
    void oneOnOneConfidentialはHRと明示割当の管理者だけに許可される() {
        assertTrue(authorizationService.isAllowed(authenticate(9002L, "HR"), "one-on-one.confidential"),
                "HRは機密メモを読める");
        assertFalse(authorizationService.isAllowed(authenticate(9007L, "管理者"), "one-on-one.confidential"),
                "role-adminだけの一般管理者に許可された");
        assertFalse(authorizationService.isAllowed(authenticate(9005L, "管理者"), "one-on-one.confidential"),
                "privacy-adminだけの管理者に許可された");
        assertFalse(authorizationService.isAllowed(authenticate(9000L, "管理者"), "one-on-one.confidential"),
                "group未割当の管理者に許可された");
        assertFalse(authorizationService.isAllowed(authenticate(9001L, "営業"), "one-on-one.confidential"));
        assertFalse(authorizationService.isAllowed(authenticate(9003L, "マネージャー"), "one-on-one.confidential"));
        assertFalse(authorizationService.isAllowed(authenticate(9004L, "要員"), "one-on-one.confidential"));

        // 明示割当 group（one-on-one.confidential 本体）を role-admin と併せ持つ指定管理者は読める
        jdbcTemplate.update("INSERT INTO m_permission_group (id, tenant_id, group_key, group_name, enabled, deleted_flag) "
                + "VALUES (98, 'default', 'confidential-designated', '機密相談の指定管理者', 1, 0)");
        jdbcTemplate.update("INSERT INTO t_permission_group_action (tenant_id, group_id, action_key, deny_flag, deleted_flag) "
                + "VALUES ('default', 98, 'one-on-one.confidential', 0, 0)");
        jdbcTemplate.update("INSERT INTO t_user_permission_group (tenant_id, user_id, group_id, assigned_at, deleted_flag) "
                + "VALUES ('default', 9011, 1, CURRENT_TIMESTAMP, 0)");
        jdbcTemplate.update("INSERT INTO t_user_permission_group (tenant_id, user_id, group_id, assigned_at, deleted_flag) "
                + "VALUES ('default', 9011, 98, CURRENT_TIMESTAMP, 0)");
        assertTrue(authorizationService.isAllowed(authenticate(9011L, "管理者"), "one-on-one.confidential"),
                "明示割当の指定管理者に拒否された");

        // resource wildcard だけの group を持つ管理者は読めない
        jdbcTemplate.update("INSERT INTO m_permission_group (id, tenant_id, group_key, group_name, enabled, deleted_flag) "
                + "VALUES (97, 'default', 'one-on-one-wildcard', '1on1全体', 1, 0)");
        jdbcTemplate.update("INSERT INTO t_permission_group_action (tenant_id, group_id, action_key, deny_flag, deleted_flag) "
                + "VALUES ('default', 97, 'one-on-one.*', 0, 0)");
        jdbcTemplate.update("INSERT INTO t_user_permission_group (tenant_id, user_id, group_id, assigned_at, deleted_flag) "
                + "VALUES ('default', 9012, 97, CURRENT_TIMESTAMP, 0)");
        assertFalse(authorizationService.isAllowed(authenticate(9012L, "管理者"), "one-on-one.confidential"),
                "one-on-one.* だけで許可された");
    }

    @Test
    void privacyのURIはexportとdownloadと画面判定より先にprivacy_actionへ解決される() {
        for (String uri : List.of("/api/privacy/holds/export", "/api/privacy/unknown/download")) {
            assertTrue(ActionPermissionResolver.resolve("GET", uri).startsWith("privacy."), uri);
        }
        assertEquals("privacy.hold.manage", ActionPermissionResolver.resolve("POST", "/api/privacy/holds"));
        assertEquals("privacy.view", ActionPermissionResolver.resolve("GET", "/api/privacy/unknown-sub"));
        assertEquals("privacy.view", ActionPermissionResolver.resolve("GET", "/privacy/holds"));
        assertEquals("privacy.create", ActionPermissionResolver.resolve("POST", "/privacy/holds"));
        org.junit.jupiter.api.Assertions.assertNull(ActionPermissionResolver.resolve("OPTIONS", "/api/privacy/holds"));
        // 営業・要員が持つ汎用actionには解決されない
        for (String action : List.of("export.execute", "file.download")) {
            org.junit.jupiter.api.Assertions.assertNotEquals(action,
                    ActionPermissionResolver.resolve("GET", "/api/privacy/holds/export"));
        }
    }

    @Test
    void privacyの権限seedは管理者の2group以外の全groupでdenyしprivacy_adminとrole_adminだけが明示許可を持つ() {
        for (int groupId : new int[]{2, 3, 4, 5}) {
            assertEquals(1, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM t_permission_group_action WHERE group_id = ? "
                            + "AND action_key = 'privacy.*' AND deny_flag = 1", Integer.class, groupId),
                    "group " + groupId + " に privacy.* の deny が必要");
        }
        for (int groupId : new int[]{1, 6}) {
            for (String key : List.of("*", "privacy.*")) {
                assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM t_permission_group_action "
                        + "WHERE group_id = ? AND action_key = ? AND deny_flag = 0", Integer.class, groupId, key));
            }
        }
        assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM t_permission_group_action "
                + "WHERE group_id = 6 AND deny_flag = 1", Integer.class));
        assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM m_permission_group g "
                + "WHERE g.group_key NOT IN ('privacy-admin', 'role-admin', 'health-officer', 'stress-check-operator') "
                + "AND NOT EXISTS (SELECT 1 FROM t_permission_group_action a "
                + "WHERE a.group_id = g.id AND a.action_key = 'privacy.*' AND a.deny_flag = 1)", Integer.class),
                "privacy-admin・role-admin・健康管理2group以外で privacy.* の deny を持たない group がある");
        // V277（#1482）: 健康管理2groupは '*' を持たないため privacy.* の拒否行（も許可行も）持たない。
        assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM t_permission_group_action a "
                + "JOIN m_permission_group g ON g.id = a.group_id "
                + "WHERE g.group_key IN ('health-officer', 'stress-check-operator') "
                + "AND a.action_key LIKE 'privacy.%'", Integer.class),
                "健康管理2groupに privacy.* 行は残さない（管理者との兼務を塞がない）");
        assertEquals("privacy-admin", jdbcTemplate.queryForObject(
                "SELECT group_key FROM m_permission_group WHERE id = 6", String.class));
    }

    // ---------------------------------------------------------------- NF-06（W3-12・V193）

    /**
     * import.metadata.manage は管理者専用 group（role-admin・privacy-admin）だけが明示許可を持ち、他の group は deny する。
     * 取込のservice層は '*' を許可根拠に数えず明示許可行を要求する（ImportMetadataAuthorizationService）ため、
     * seedが無いとNF-06をONにしても全管理者が403になる（W3-05 review P2-3(a)）。
     */
    @Test
    void 取込metadata管理actionは管理者専用groupだけが明示許可を持ち他groupはdenyする() {
        for (int groupId : new int[]{1, 6}) {
            assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM t_permission_group_action "
                    + "WHERE group_id = ? AND action_key = 'import.metadata.manage' AND deny_flag = 0 "
                    + "AND deleted_flag = 0", Integer.class, groupId), "group " + groupId + " の明示許可");
        }
        for (int groupId : new int[]{2, 3, 4, 5}) {
            assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM t_permission_group_action "
                    + "WHERE group_id = ? AND action_key = 'import.metadata.manage' AND deny_flag = 1", Integer.class,
                    groupId), "group " + groupId + " の deny");
        }
        assertTrue(authorizationService.isAllowed(authenticate(9007L, "管理者"), "import.metadata.manage"));
        assertTrue(authorizationService.isAllowed(authenticate(9005L, "管理者"), "import.metadata.manage"));
        assertFalse(authorizationService.isAllowed(authenticate(9001L, "営業"), "import.metadata.manage"));
        assertFalse(authorizationService.isAllowed(authenticate(9002L, "HR"), "import.metadata.manage"));
        assertFalse(authorizationService.isAllowed(authenticate(9003L, "マネージャー"), "import.metadata.manage"));
        assertFalse(authorizationService.isAllowed(authenticate(9004L, "要員"), "import.metadata.manage"));
        assertFalse(authorizationService.isAllowed(authenticate(9999L, "営業"), "import.metadata.manage"),
                "group未割当のlegacy fallbackも許可しない");
        // 業務actionは従来どおり（V193は他のactionを変えない）
        for (String action : BUSINESS_ACTIONS) {
            assertTrue(authorizationService.isAllowed(authenticate(9001L, "営業"), action), action);
        }
    }

    // ---------------------------------------------------------------- NF-03 資格番号（FINAL P3-4-1・V121・V126）

    /**
     * 資格番号の復号（{@code certification.pii.view}）は本人と HR・管理者だけ（approval-decision:45）。
     * マネージャーは V126 で {@code certification-learning-gap.*} を持つが別resourceであり、
     * {@code certification.pii.view} の候補（action本体・{@code certification.*}・{@code '*'}）には当たらない。
     * 将来のseedが営業・マネージャーへ {@code certification.*} や全体baselineを与えた場合はここで落ちる。
     */
    @Test
    void 資格番号の復号actionはマネージャーと営業を拒否しHRと管理者だけに許可する() {
        String pii = "certification.pii.view";
        assertFalse(authorizationService.isAllowed(authenticate(9003L, "マネージャー"), pii), "マネージャーに許可された");
        assertFalse(authorizationService.isAllowed(authenticate(9001L, "営業"), pii), "営業に許可された");
        assertFalse(authorizationService.isAllowed(authenticate(9004L, "要員"), pii), "要員に許可された");
        // group未割当のlegacy fallbackでも開かない（certification は既知resourceではなく未知actionとして拒否）
        assertFalse(authorizationService.isAllowed(authenticate(9996L, "マネージャー"), pii), "legacyのマネージャーに許可された");
        assertFalse(authorizationService.isAllowed(authenticate(9999L, "営業"), pii), "legacyの営業に許可された");
        // 対照: V121 の明示許可を持つHRと、管理者には許可される（上の拒否がfixtureの欠落によるものでないこと）
        assertTrue(authorizationService.isAllowed(authenticate(9002L, "HR"), pii), "HRが拒否された");
        assertTrue(authorizationService.isAllowed(authenticate(9007L, "管理者"), pii), "管理者が拒否された");
        // マネージャーは同じ画面の別resource（V126）を使える。拒否がresourceの境界によるものであることの確認
        assertTrue(authorizationService.isAllowed(authenticate(9003L, "マネージャー"), "certification-learning-gap.view"));
    }

    @Test
    void 資格番号の復号actionの許可根拠は管理者とHRのgroupだけが持つ() {
        // AuthorizationServiceImpl の候補キー（action本体・resource wildcard・'*'）を許可で持つ非管理者・非HRのgroupは無い
        assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM t_permission_group_action "
                + "WHERE group_id IN (2, 4, 5) AND deny_flag = 0 AND deleted_flag = 0 "
                + "AND action_key IN ('certification.pii.view', 'certification.*', '*')", Integer.class));
        for (int groupId : new int[]{1, 3}) {
            assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM t_permission_group_action "
                    + "WHERE group_id = ? AND action_key = 'certification.pii.view' AND deny_flag = 0 "
                    + "AND deleted_flag = 0", Integer.class, groupId), "group " + groupId + " の明示許可（V121）");
        }
    }

    /**
     * ENT-BREAKGLASS-UI: 緊急の手続の一覧・起票・承認・終了と緊急の口座の登録し直しは {@code break-glass.manage}。どの group にも seed せず、
     * 既知の resource でもないため、管理者（group の '*' と role の短絡）だけが通り、他の role は group の有無に関わらず拒否される。
     */
    @Test
    void 緊急の手続の管理は管理者だけが使え他のroleはgroupの有無に関わらず拒否される() {
        for (String uri : List.of("/api/security/break-glass/incidents", "/api/security/break-glass/incidents/1/approve",
                "/api/security/break-glass/account-resets", "/api/security/break-glass/account-resets/targets")) {
            assertEquals("break-glass.manage", ActionPermissionResolver.resolve("POST", uri), uri);
            assertEquals("break-glass.manage", ActionPermissionResolver.resolve("GET", uri), uri);
        }
        assertFalse(ActionPermissionResolver.isKnownAction("break-glass.manage"));
        assertTrue(authorizationService.isAllowed(authenticate(9007L, "管理者"), "break-glass.manage"), "管理者（group）");
        assertTrue(authorizationService.isAllowed(authenticate(9000L, "管理者"), "break-glass.manage"), "管理者（legacy）");
        assertFalse(authorizationService.isAllowed(authenticate(9001L, "営業"), "break-glass.manage"), "営業（group）");
        assertFalse(authorizationService.isAllowed(authenticate(9002L, "HR"), "break-glass.manage"), "HR（group）");
        assertFalse(authorizationService.isAllowed(authenticate(9003L, "マネージャー"), "break-glass.manage"), "マネージャー（group）");
        assertFalse(authorizationService.isAllowed(authenticate(9004L, "要員"), "break-glass.manage"), "要員（group）");
        assertFalse(authorizationService.isAllowed(authenticate(9999L, "営業"), "break-glass.manage"), "営業（legacy）");
        assertFalse(authorizationService.isAllowed(authenticate(9997L, "HR"), "break-glass.manage"), "HR（legacy）");
        assertFalse(authorizationService.isAllowed(authenticate(9996L, "マネージャー"), "break-glass.manage"), "マネージャー（legacy）");
        assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM t_permission_group_action "
                + "WHERE action_key LIKE 'break-glass%' AND deleted_flag = 0", Integer.class));
    }

    private Authentication authenticate(Long id, String role) {
        SysUser user = new SysUser();
        user.setId(id);
        user.setUsername("user-" + id);
        user.setRole(role);
        Authentication authentication = new UsernamePasswordAuthenticationToken(
                new LoginUser(user, List.of()), null, List.of());
        SecurityContextHolder.getContext().setAuthentication(authentication);
        return authentication;
    }
}
