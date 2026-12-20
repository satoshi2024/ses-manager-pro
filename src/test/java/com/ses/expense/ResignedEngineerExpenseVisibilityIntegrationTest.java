package com.ses.expense;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.config.LoginUser;
import com.ses.entity.ApprovalRequest;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerAccountLink;
import com.ses.entity.ExpenseRequest;
import com.ses.entity.SysUser;
import com.ses.mapper.EngineerAccountLinkMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ExpenseRequestMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.expense.ExpenseRequestService;
import com.ses.service.impl.ExpenseRequestApprovalAdapter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #765: 退社完了で account link が履歴へ移っても（link行なし）、退社要員の経費が
 * 経費管理一覧・詳細・承認・会計対象から消えないことの回帰テスト。
 * tenant境界は要員行の所有権で維持され、他tenantからは見えないことも合わせて確認する。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class ResignedEngineerExpenseVisibilityIntegrationTest {

    @Autowired
    private ExpenseRequestMapper expenseRequestMapper;
    @Autowired
    private EngineerMapper engineerMapper;
    @Autowired
    private EngineerAccountLinkMapper engineerAccountLinkMapper;
    @Autowired
    private SysUserMapper sysUserMapper;
    @Autowired
    private ExpenseRequestService expenseRequestService;
    @Autowired
    private ExpenseRequestApprovalAdapter approvalAdapter;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.clear();
    }

    @Test
    void link行の無い退社要員の経費が一覧詳細承認会計対象に残り支払まで進める() {
        String orgCode = "EXP765-" + System.nanoTime();
        jdbcTemplate.update("INSERT INTO m_organization_unit (tenant_id, legal_entity_id, code, name, type, valid_from, status) "
                + "VALUES (1, 70001, ?, ?, '部門', '2026-01-01', '有効')", orgCode, "退社経費テスト組織");
        long orgId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_organization_unit WHERE code = ?", Long.class, orgCode);
        Engineer resigned = insertEngineer("default", "退社済み経費要員", orgId, LocalDate.of(2026, 12, 20));
        // 退社完了後の状態: account link行は存在しない（履歴へ移動済み）。
        assertEquals(0, engineerAccountLinkMapper.selectCount(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<EngineerAccountLink>()
                        .eq(EngineerAccountLink::getEngineerId, resigned.getId())));

        LocalDate expenseDate = LocalDate.now(java.time.ZoneId.of("Asia/Tokyo")).minusDays(1);
        ExpenseRequest applied = insertExpense(resigned.getId(), "申請中", expenseDate);

        authenticateAdmin();
        AccountingTenantContextHolder.setTenantId("default");

        // 管理一覧（表示名も解決される）
        Page<ExpenseRequestService.ExpenseRequestDto> page =
                expenseRequestService.pageManagement("退社済み経費要員", null, 1, 10);
        assertEquals(List.of(applied.getId()),
                page.getRecords().stream().map(ExpenseRequestService.ExpenseRequestDto::id).toList());
        assertEquals("退社済み経費要員", page.getRecords().get(0).engineerName());

        // 管理詳細
        ExpenseRequestService.ExpenseRequestDto detail = expenseRequestService.detailManagement(applied.getId());
        assertEquals("退社済み経費要員", detail.engineerName());

        // 本人一覧の母集団・単件・FOR UPDATE・表示名解決
        assertTrue(expenseRequestMapper.selectPageForEngineerTenant(
                        new Page<>(1, 10), resigned.getId(), null, null, "default")
                .getRecords().stream().anyMatch(e -> applied.getId().equals(e.getId())));
        assertNotNull(expenseRequestMapper.selectByIdForTenant(applied.getId(), "default"));
        assertNotNull(expenseRequestMapper.selectByIdForUpdateForTenant(applied.getId(), "default"));
        assertEquals("退社済み経費要員",
                engineerMapper.selectByIdForOwnerTenant(resigned.getId(), "default").getFullName());
        assertEquals(List.of(resigned.getId()),
                engineerMapper.selectByIdsForOwnerTenant(List.of(resigned.getId()), "default").stream()
                        .map(Engineer::getId).toList());

        // 会計プレビュー（組織scope付き）・月次照合の母集団
        assertNotNull(expenseRequestMapper.selectForPreviewScoped(applied.getId(), List.of(orgId), "default"));
        assertTrue(expenseRequestMapper.selectForReconciliationByTenant(
                        expenseDate, expenseDate, "default").stream()
                .anyMatch(e -> applied.getId().equals(e.getId())));
        assertTrue(expenseRequestMapper.selectForReconciliationScoped(
                        expenseDate, expenseDate, List.of(orgId), "default").stream()
                .anyMatch(e -> applied.getId().equals(e.getId())));

        // 他tenantからは見えない（LEFT JOIN化で境界を広げていない）
        assertNull(expenseRequestMapper.selectByIdForTenant(applied.getId(), "other-tenant"));
        assertNull(engineerMapper.selectByIdForOwnerTenant(resigned.getId(), "other-tenant"));
        assertTrue(expenseRequestMapper.selectManagementPage(new Page<>(1, 10), "other-tenant",
                null, "退社済み経費要員", null).getRecords().isEmpty());

        // 承認（adapter require経由で申請中→承認済へ進める）
        ApprovalRequest approval = new ApprovalRequest();
        approval.setTargetId(applied.getId());
        approval.setTargetVersion(approvalAdapter.currentVersion(applied.getId()));
        approvalAdapter.applyApproved(approval);
        assertEquals("承認済", expenseRequestMapper.selectById(applied.getId()).getStatus());

        // 会計対象（未連携一覧・freee送信候補）
        assertTrue(expenseRequestMapper.selectApprovedUnaccountedByTenant("default", 100).stream()
                .anyMatch(e -> applied.getId().equals(e.getId())));
        assertTrue(expenseRequestMapper.selectApprovedByTenant("default", 100).stream()
                .anyMatch(e -> applied.getId().equals(e.getId())));
        assertTrue(expenseRequestMapper.selectApprovedUnaccountedByTenant("other-tenant", 100).stream()
                .noneMatch(e -> applied.getId().equals(e.getId())));

        // 会計WorkerのCAS更新→支払済まで進める
        assertEquals(1, expenseRequestMapper.updateStatusForTenant(
                applied.getId(), "default", "承認済", "会計連携済"));
        assertEquals(0, expenseRequestMapper.updateStatusForTenant(
                applied.getId(), "other-tenant", "会計連携済", "支払済"));
        ExpenseRequestService.ExpenseRequestDto paid = expenseRequestService.markPaid(applied.getId());
        assertEquals("支払済", paid.status());
        assertEquals("退社済み経費要員", paid.engineerName());
    }

    @Test
    void tenant列の無いlegacy要員は従来どおり信頼できるlinkがあるtenantだけ表示名が解決される() {
        Engineer legacy = insertEngineer("default", "legacy経費要員", null, null);
        jdbcTemplate.update("UPDATE t_engineer SET tenant_id = NULL WHERE id = ?", legacy.getId());
        SysUser user = SysUser.builder()
                .username("legacy-link-" + System.nanoTime())
                .password("x")
                .realName("legacy連携")
                .role("要員")
                .tenantId("default")
                .status(1)
                .build();
        sysUserMapper.insert(user);
        EngineerAccountLink link = new EngineerAccountLink();
        link.setEngineerId(legacy.getId());
        link.setSysUserId(user.getId());
        link.setTenantId("default");
        engineerAccountLinkMapper.insert(link);

        assertEquals("legacy経費要員",
                engineerMapper.selectByIdForOwnerTenant(legacy.getId(), "default").getFullName());
        assertNull(engineerMapper.selectByIdForOwnerTenant(legacy.getId(), "other-tenant"));
    }

    private Engineer insertEngineer(String tenantId, String name, Long organizationId, LocalDate resignedAt) {
        Engineer engineer = Engineer.builder()
                .tenantId(tenantId)
                .fullName(name)
                .employmentType("正社員")
                .status("Bench")
                .organizationId(organizationId)
                .resignedAt(resignedAt)
                .build();
        engineerMapper.insert(engineer);
        // 組織scope判定を現在のorganization_id fallbackで見るため、自動生成の履歴は外す。
        jdbcTemplate.update("DELETE FROM t_engineer_accounting_history WHERE engineer_id = ?", engineer.getId());
        return engineer;
    }

    private ExpenseRequest insertExpense(Long engineerId, String status, LocalDate expenseDate) {
        ExpenseRequest expense = ExpenseRequest.builder()
                .engineerId(engineerId)
                .expenseNo("EX-765-" + System.nanoTime())
                .expenseDate(expenseDate)
                .category("交通費")
                .amount(new BigDecimal("3300"))
                .description("退社要員の未払経費")
                .status(status)
                .version(0)
                .build();
        expenseRequestMapper.insert(expense);
        return expense;
    }

    private void authenticateAdmin() {
        SysUser admin = SysUser.builder()
                .username("expense-admin-" + System.nanoTime())
                .password("x")
                .realName("経費管理者")
                .role("管理者")
                .tenantId("default")
                .status(1)
                .build();
        sysUserMapper.insert(admin);
        LoginUser principal = new LoginUser(admin,
                List.of(new SimpleGrantedAuthority("ROLE_管理者")));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, "n/a", principal.getAuthorities()));
    }
}
