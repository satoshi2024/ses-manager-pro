package com.ses.service.security;

import com.ses.config.LoginUser;
import com.ses.entity.OrganizationUnit;
import com.ses.entity.SysUser;
import com.ses.entity.UserOrganization;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.EngineerAccountLinkMapper;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerAccountLink;
import com.ses.service.OrganizationService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.test.DisableDefaultLegalEntityTestFixture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 管理者・部門責任者・一般ユーザーの組織scopeをSQL境界で検証する。 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
@Sql("/sql/engineer-schema-h2.sql")
@DisableDefaultLegalEntityTestFixture
class OrganizationScopeServiceImplTest {

    @Autowired
    private OrganizationScopeService scopeService;

    @Autowired
    private DataScopeService dataScopeService;

    @Autowired
    private OrganizationService organizationService;

    @Autowired
    private SysUserMapper sysUserMapper;

    @Autowired
    private EngineerMapper engineerMapper;

    @Autowired
    private com.ses.mapper.CustomerMapper customerMapper;

    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    @Autowired
    private EngineerAccountLinkMapper engineerAccountLinkMapper;

    @BeforeEach
    void bindTenant() {
        AccountingTenantContextHolder.setTenantId("default");
    }

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.clear();
    }

    @Test
    void 部門責任者は自組織と子組織をSQL条件で閲覧できる() {
        OrganizationUnit root = organization("SCOPE-ROOT", "営業本部", null);
        organizationService.save(root);
        OrganizationUnit child = organization("SCOPE-CHILD", "営業一課", root.getId());
        organizationService.save(child);
        OrganizationUnit other = organization("SCOPE-OTHER", "人事部", null);
        organizationService.save(other);

        SysUser manager = insertUser("scope-manager", "部門長", "マネージャー");
        organizationService.assignUser(UserOrganization.builder()
                .userId(manager.getId()).organizationId(root.getId()).primaryFlag(1)
                .validFrom(LocalDate.of(2026, 1, 1)).build());
        authenticate(manager);

        assertEquals(2, scopeService.listVisibleOrganizations(null, LocalDate.of(2026, 7, 1)).size());
        assertEquals(2, scopeService.countVisibleOrganizations(null, LocalDate.of(2026, 7, 1)));
        assertEquals(2, scopeService.exportVisibleOrganizations(null, LocalDate.of(2026, 7, 1)).size());
        assertTrue(scopeService.allowedOrganizationIds(LocalDate.of(2026, 7, 1)).contains(child.getId()));
        assertFalse(scopeService.allowedOrganizationIds(LocalDate.of(2026, 7, 1)).contains(other.getId()));
        assertTrue(scopeService.allowedEngineerIds(LocalDate.of(2026, 7, 1)).isEmpty());
        assertTrue(scopeService.allowedContractIds(LocalDate.of(2026, 7, 1)).isEmpty());
        assertTrue(scopeService.allowedInvoiceIds(LocalDate.of(2026, 7, 1)).isEmpty());
        assertThrows(com.ses.common.exception.BusinessException.class,
                () -> scopeService.assertAllowedOrganization(other.getId()));
    }

    /** #1599: 登録したばかりの顧客には契約が無い。登録した本人には見え、ほかの部門責任者には見えない。 */
    @Test
    void 部門責任者は自分で登録した顧客を閲覧できる() {
        OrganizationUnit root = organization("SCOPE-CUST", "営業三部", null);
        organizationService.save(root);
        SysUser manager = insertUser("scope-cust-manager", "部門長", "マネージャー");
        SysUser other = insertUser("scope-cust-other", "別の部門長", "マネージャー");
        for (SysUser user : List.of(manager, other)) {
            organizationService.assignUser(UserOrganization.builder()
                    .userId(user.getId()).organizationId(root.getId()).primaryFlag(1)
                    .validFrom(LocalDate.of(2026, 1, 1)).build());
        }
        com.ses.entity.Customer customer = com.ses.entity.Customer.builder()
                .tenantId("default").legalEntityId(1L).companyName("登録者テスト顧客")
                .createdBy(manager.getId()).build();
        customerMapper.insert(customer);

        authenticate(manager);
        assertTrue(scopeService.allowedCustomerIds(LocalDate.of(2026, 7, 1)).contains(customer.getId()));
        assertTrue(dataScopeService.allowedCustomerIds().contains(customer.getId()));

        authenticate(other);
        assertFalse(scopeService.allowedCustomerIds(LocalDate.of(2026, 7, 1)).contains(customer.getId()));

        // 契約ができた後は、登録者という理由では見えない（契約からたどる範囲に戻る）。
        jdbcTemplate.update("INSERT INTO t_contract (tenant_id, contract_no, engineer_id, project_id, customer_id, "
                + "start_date, selling_price, cost_price, status) VALUES ('default', 'C-1599', 1599001, 1599001, ?, "
                + "'2026-07-01', 0, 0, '準備中')", customer.getId());
        authenticate(manager);
        assertFalse(scopeService.allowedCustomerIds(LocalDate.of(2026, 7, 1)).contains(customer.getId()));
    }

    /**
     * R3.1「一般ユーザーは既存role/data scope範囲だけを閲覧する」。
     * 営業部の営業が技術部所属の要員の契約を担当する運用は普通にあるので、
     * ここで組織を重ねて絞ると自分の担当データが見えなくなる。組織で追加制限しないことを固定する。
     */
    @Test
    void 営業は組織で追加制限されず既存DataScopeの母集団を維持する() {
        OrganizationUnit root = organization("SCOPE-SALES", "営業", null);
        organizationService.save(root);
        OrganizationUnit child = organization("SCOPE-SALES-CHILD", "営業課", root.getId());
        organizationService.save(child);
        SysUser sales = insertUser("scope-sales", "営業", "営業");
        organizationService.assignUser(UserOrganization.builder()
                .userId(sales.getId()).organizationId(root.getId()).primaryFlag(1)
                .validFrom(LocalDate.of(2026, 1, 1)).build());
        authenticate(sales);

        assertTrue(scopeService.hasFullAccess());
        assertTrue(scopeService.allowedOrganizationIds(LocalDate.of(2026, 7, 1)).isEmpty());
        // 「制限なし」なので要員・契約・請求書のID集合も空集合(=条件を付けない)になる。
        assertTrue(scopeService.allowedEngineerIds(LocalDate.of(2026, 7, 1)).isEmpty());
        assertTrue(scopeService.allowedContractIds(LocalDate.of(2026, 7, 1)).isEmpty());
    }

    /** HRは組織マスタの管理者役なので、一覧・件数・exportとも全組織を同じ母集団で見る。 */
    @Test
    void HRは組織マスタを一覧件数出力で同じ母集団として参照する() {
        OrganizationUnit root = organization("SCOPE-HR", "人事", null);
        organizationService.save(root);
        OrganizationUnit child = organization("SCOPE-HR-CHILD", "採用課", root.getId());
        organizationService.save(child);
        SysUser hr = insertUser("scope-hr", "人事", "HR");
        organizationService.assignUser(UserOrganization.builder()
                .userId(hr.getId()).organizationId(root.getId()).primaryFlag(1)
                .validFrom(LocalDate.of(2026, 1, 1)).build());
        authenticate(hr);

        long count = scopeService.countVisibleOrganizations(null, LocalDate.of(2026, 7, 1));
        assertEquals(count, scopeService.listVisibleOrganizations(null, LocalDate.of(2026, 7, 1)).size());
        assertEquals(count, scopeService.exportVisibleOrganizations(null, LocalDate.of(2026, 7, 1)).size());
        assertTrue(count >= 2);
    }

    @Test
    void 管理者は全組織を閲覧し組織条件を追加しない() {
        OrganizationUnit root = organization("SCOPE-ADMIN", "全社", null);
        organizationService.save(root);
        SysUser admin = sysUserMapper.selectByUsername("admin");
        // @Sqlの既存fixtureは実行環境によって日本語seedの文字コードが崩れるため、
        // 認証主体のロールはテストの意図を明示して設定する。
        admin.setRole("管理者");
        authenticate(admin);

        assertTrue(scopeService.hasFullAccess());
        assertTrue(scopeService.allowedOrganizationIds().isEmpty(), "全件は空集合ではなくSQL無条件で表現する");
        assertEquals(1, scopeService.listVisibleOrganizations(null, LocalDate.of(2026, 7, 1)).size());
    }

    @Test
    void 直属管理の外部組織ユーザーは個人だけ許可し組織全体へ拡張しない() {
        OrganizationUnit own = organization("SCOPE-MANAGER-OWN", "自組織", null);
        organizationService.save(own);
        OrganizationUnit external = organization("SCOPE-MANAGER-EXT", "外部組織", null);
        organizationService.save(external);

        SysUser manager = insertUser("scope-manager-direct", "部門長", "マネージャー");
        SysUser subordinate = insertUser("scope-subordinate", "直属要員", "要員");
        SysUser peer = insertUser("scope-peer", "外部同僚", "要員");
        organizationService.assignUser(UserOrganization.builder()
                .userId(manager.getId()).organizationId(own.getId()).primaryFlag(1)
                .validFrom(LocalDate.of(2026, 1, 1)).build());
        organizationService.assignUser(UserOrganization.builder()
                .userId(subordinate.getId()).organizationId(external.getId()).managerUserId(manager.getId())
                .validFrom(LocalDate.of(2026, 1, 1)).build());
        organizationService.assignUser(UserOrganization.builder()
                .userId(peer.getId()).organizationId(external.getId())
                .validFrom(LocalDate.of(2026, 1, 1)).build());
        authenticate(manager);

        LocalDate asOf = LocalDate.of(2026, 7, 1);
        assertFalse(scopeService.allowedOrganizationIds(asOf).contains(external.getId()));
        assertTrue(scopeService.allowedDirectUserIds(asOf).contains(subordinate.getId()));
        assertTrue(scopeService.isAllowedUser(subordinate.getId(), asOf));
        assertFalse(scopeService.isAllowedUser(peer.getId(), asOf));
    }

    @Test
    void 要員一覧の組織scopeは所属組織と直属ユーザーをSQLで交差する() {
        OrganizationUnit own = organization("SCOPE-ENGINEER-OWN", "要員自組織", null);
        organizationService.save(own);
        OrganizationUnit other = organization("SCOPE-ENGINEER-OTHER", "要員他組織", null);
        organizationService.save(other);

        SysUser manager = insertUser("scope-engineer-manager", "要員部門長", "マネージャー");
        SysUser ownUser = insertUser("scope-engineer-own", "自組織要員", "要員");
        SysUser otherUser = insertUser("scope-engineer-other", "他組織要員", "要員");
        organizationService.assignUser(UserOrganization.builder()
                .userId(manager.getId()).organizationId(own.getId()).primaryFlag(1)
                .validFrom(LocalDate.of(2026, 1, 1)).build());
        organizationService.assignUser(UserOrganization.builder()
                .userId(ownUser.getId()).organizationId(own.getId()).primaryFlag(1)
                .validFrom(LocalDate.of(2026, 1, 1)).build());
        organizationService.assignUser(UserOrganization.builder()
                .userId(otherUser.getId()).organizationId(other.getId()).primaryFlag(1)
                .validFrom(LocalDate.of(2026, 1, 1)).build());

        Engineer ownEngineer = Engineer.builder().fullName("自組織要員").employmentType("正社員")
                .status("Bench").build();
        Engineer otherEngineer = Engineer.builder().fullName("他組織要員").employmentType("正社員")
                .status("Bench").build();
        engineerMapper.insert(ownEngineer);
        engineerMapper.insert(otherEngineer);
        EngineerAccountLink ownLink = new EngineerAccountLink();
        ownLink.setEngineerId(ownEngineer.getId());
        ownLink.setSysUserId(ownUser.getId());
        engineerAccountLinkMapper.insert(ownLink);
        EngineerAccountLink otherLink = new EngineerAccountLink();
        otherLink.setEngineerId(otherEngineer.getId());
        otherLink.setSysUserId(otherUser.getId());
        engineerAccountLinkMapper.insert(otherLink);

        authenticate(manager);
        assertEquals(java.util.Set.of(ownEngineer.getId()),
                scopeService.allowedEngineerIds(LocalDate.of(2026, 7, 1)));
        assertTrue(dataScopeService.isScoped(), "マネージャーも既存DataScope入口を組織scopeで保護する");
        assertEquals(java.util.Set.of(ownEngineer.getId()), dataScopeService.allowedEngineerIds());
        assertThrows(com.ses.common.exception.BusinessException.class,
                () -> dataScopeService.assertAllowedEngineer(otherEngineer.getId()));
    }

    @Test
    void 標準principalはusernameからローカルユーザーへ解決する() {
        OrganizationUnit own = organization("SCOPE-STANDARD-PRINCIPAL", "標準principal組織", null);
        organizationService.save(own);
        SysUser sales = insertUser("standard-scope-sales", "標準部門長", "マネージャー");
        organizationService.assignUser(UserOrganization.builder()
                .userId(sales.getId()).organizationId(own.getId()).primaryFlag(1)
                .validFrom(LocalDate.of(2026, 1, 1)).build());

        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                sales.getUsername(), null, List.of(new SimpleGrantedAuthority("ROLE_マネージャー"))));

        // 標準のUserDetails principal(=usernameのみ)でもローカルユーザーIDを解決し、
        // 部門責任者として自組織のscopeを組み立てられること。
        assertEquals(java.util.Set.of(own.getId()),
                scopeService.allowedOrganizationIds(LocalDate.of(2026, 7, 1)));
    }

    /**
     * リクエストスレッド以外（バッチ・{@code @Async}・承認処理のワーカースレッド）から呼んでも
     * scope解決が例外にならないこと。
     *
     * <p>{@code @RequestScope}に戻すとここで
     * {@code ScopeNotActiveException: No thread-bound request found}になり、
     * {@code WorkRecordService#approve}のような業務処理そのものが失敗する
     * （実MySQLの{@code ConcurrentUpdateTest}で顕在化した回帰）。
     */
    @Test
    void リクエスト外のスレッドでもscope解決が例外にならない() throws Exception {
        OrganizationUnit own = organization("SCOPE-NO-REQUEST", "非同期組織", null);
        organizationService.save(own);
        SysUser manager = insertUser("no-request-manager", "非同期部門長", "マネージャー");
        organizationService.assignUser(UserOrganization.builder()
                .userId(manager.getId()).organizationId(own.getId()).primaryFlag(1)
                .validFrom(LocalDate.of(2026, 1, 1)).build());

        java.util.concurrent.ExecutorService executor =
                java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            // 認証なしのワーカースレッド＝バッチ相当。ロール未解決なので全件アクセス扱いになり、
            // 例外ではなく通常の結果を返すこと。
            java.util.concurrent.Future<Boolean> unauthenticated =
                    executor.submit(() -> scopeService.hasFullAccess());
            assertTrue(unauthenticated.get(), "リクエスト外の未認証スレッドは全件アクセス扱い");

            // 認証つきワーカースレッドでも、リクエスト属性が無いだけでscope解決は最後まで走ること。
            // 本テストは@Transactionalで未コミットのため、別スレッド(別コネクション)からは
            // 登録した組織が見えない。ここで確認するのは「例外にならず、ロール判定が効くこと」。
            java.util.concurrent.Future<java.util.Set<Long>> scoped = executor.submit(() -> {
                AccountingTenantContextHolder.setTenantId("default");
                authenticate(manager);
                try {
                    assertFalse(scopeService.hasFullAccess(), "部門責任者はリクエスト外でも全件にしない");
                    return scopeService.allowedOrganizationIds(LocalDate.of(2026, 7, 1));
                } finally {
                    SecurityContextHolder.clearContext();
                    AccountingTenantContextHolder.clear();
                }
            });
            assertTrue(scoped.get().isEmpty(), "未コミットの組織は別コネクションから見えない");
        } finally {
            executor.shutdownNow();
        }
    }

    /** #304: 無効化した配下組織は通常一覧から消えるが、管理一覧（includeInactive）には残り、有効化に戻せる。 */
    @Test
    void 無効化した配下組織は管理一覧に残り有効化のscope検査を通る() {
        OrganizationUnit root = organization("SCOPE-INACTIVE-ROOT", "営業本部", null);
        organizationService.save(root);
        OrganizationUnit child = organization("SCOPE-INACTIVE-CHILD", "営業一課", root.getId());
        organizationService.save(child);
        OrganizationUnit other = organization("SCOPE-INACTIVE-OTHER", "人事部", null);
        organizationService.save(other);
        OrganizationUnit otherChild = organization("SCOPE-INACTIVE-OTHER-CHILD", "人事一課", other.getId());
        organizationService.save(otherChild);

        SysUser manager = insertUser("scope-inactive-manager", "部門長", "マネージャー");
        organizationService.assignUser(UserOrganization.builder()
                .userId(manager.getId()).organizationId(root.getId()).primaryFlag(1)
                .validFrom(LocalDate.of(2026, 1, 1)).build());

        organizationService.updateStatus(child.getId(), "無効",
                organizationService.getById(child.getId()).getVersion());
        organizationService.updateStatus(otherChild.getId(), "無効",
                organizationService.getById(otherChild.getId()).getVersion());
        authenticate(manager);

        LocalDate today = LocalDate.now();
        // 通常の母集団（補完・会計など）は従来どおり有効のみ。
        assertTrue(scopeService.listVisibleOrganizations(null, today).stream()
                .noneMatch(unit -> unit.getId().equals(child.getId())), "通常一覧には無効を出さない");
        assertFalse(scopeService.allowedOrganizationIds(today).contains(child.getId()),
                "通常のscopeは広げない");
        // 管理一覧には無効として残る。他部門の無効組織は出ない。
        List<OrganizationUnit> managed = scopeService.listVisibleOrganizations(null, today, true);
        assertTrue(managed.stream().anyMatch(unit -> unit.getId().equals(child.getId())
                && "無効".equals(unit.getStatus())), "管理一覧に無効として残る");
        assertTrue(managed.stream().noneMatch(unit -> unit.getId().equals(otherChild.getId())),
                "他部門の無効組織は出さない");
        // 有効化のscope検査は通る。他部門は通らない。
        scopeService.assertAllowedOrganizationIncludingInactive(child.getId());
        assertThrows(com.ses.common.exception.BusinessException.class,
                () -> scopeService.assertAllowedOrganizationIncludingInactive(otherChild.getId()));
        // 実際に有効化へ戻せる。
        organizationService.updateStatus(child.getId(), "有効",
                organizationService.getById(child.getId()).getVersion());
        // scope の cache はリクエスト単位のため、有効化後の確認は翌日時点で照会する
        // （実画面では有効化と一覧取得は別リクエストになる）。
        assertTrue(scopeService.listVisibleOrganizations(null, today.plusDays(1)).stream()
                .anyMatch(unit -> unit.getId().equals(child.getId())), "有効化後は通常一覧に戻る");
    }

    private OrganizationUnit organization(String code, String name, Long parentId) {
        return OrganizationUnit.builder()
                .code(code).name(name).type("部").parentId(parentId)
                .validFrom(LocalDate.of(2026, 1, 1)).status("有効").version(0).build();
    }

    private SysUser insertUser(String username, String realName, String role) {
        SysUser user = new SysUser();
        user.setUsername(username);
        user.setPassword("pass");
        user.setRealName(realName);
        user.setRole(role);
        user.setStatus(1);
        sysUserMapper.insert(user);
        return user;
    }

    private void authenticate(SysUser user) {
        LoginUser principal = new LoginUser(user,
                List.of(new SimpleGrantedAuthority("ROLE_" + user.getRole())));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
    }
}
