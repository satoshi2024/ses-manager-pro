package com.ses.staffing;

import com.ses.common.exception.BusinessException;
import com.ses.entity.AllocationPlan;
import com.ses.entity.ApprovalRequest;
import com.ses.entity.ApprovalRoute;
import com.ses.entity.ApprovalRouteStep;
import com.ses.entity.ProjectPosition;
import com.ses.entity.SysUser;
import com.ses.mapper.AllocationPlanMapper;
import com.ses.mapper.ApprovalRequestMapper;
import com.ses.mapper.ApprovalRouteMapper;
import com.ses.mapper.ApprovalRouteStepMapper;
import com.ses.mapper.ProjectPositionMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.approval.ApprovalEngineService;
import com.ses.service.staffing.AllocationPlanService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.transaction.AfterTransaction;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static com.ses.entity.AllocationPlan.STATUS_CONFIRMED;
import static com.ses.entity.AllocationPlan.STATUS_DISCARDED;
import static com.ses.entity.AllocationPlan.STATUS_DRAFT;
import static com.ses.entity.AllocationPlan.TYPE_BENCH;
import static com.ses.entity.AllocationPlan.TYPE_INTERNAL;
import static com.ses.entity.AllocationPlan.TYPE_PROJECT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * T075 F1: 過配賦判定（日単位）・例外承認・状態機械・scenario外の区間代数の対象限定test（L2〜L3）。
 * 受入条件R5: 50+50許可 / 60+50拒否 / 重複なし許可 / 1日重複拒否 / 隣接OK・同日NG / 例外承認で許可。
 *
 * <p>reviseのrollback（変更前の区間へ戻る）はREQUIRES_NEWなtransactionで実行し、
 * 実DB状態で検証する（外側transaction内ではrollback前の書込みが見えるため）。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class AllocationPlanServiceTest {

    private static final LocalDate SEPT = LocalDate.of(2026, 9, 1);
    private static final LocalDate SEP30 = LocalDate.of(2026, 9, 30);

    @Autowired
    private AllocationPlanService allocationService;

    @Autowired
    private AllocationPlanMapper allocationMapper;

    @Autowired
    private ProjectPositionMapper positionMapper;

    @Autowired
    private ApprovalEngineService approvalEngineService;

    @Autowired
    private ApprovalRequestMapper approvalRequestMapper;

    @Autowired
    private ApprovalRouteMapper approvalRouteMapper;

    @Autowired
    private ApprovalRouteStepMapper approvalRouteStepMapper;

    @Autowired
    private SysUserMapper sysUserMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private long engineerId;
    private long positionId;
    private long applicantUserId;
    private long approverUserId;

    /** REQUIRES_NEWで確定したfixture。テストTXのrollbackでは消えないため、TX終了後に削除する。 */
    private CommittedFixture committedFixture;

    private record CommittedFixture(long engineerId, long customerId, long projectId) {
    }

    @BeforeEach
    void setUp() {
        String suffix = String.valueOf(System.nanoTime());
        jdbcTemplate.update("INSERT INTO m_customer (tenant_id, company_name) VALUES ('default', ?)", "T075alloc-" + suffix);
        long customerId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_customer WHERE company_name = ?", Long.class, "T075alloc-" + suffix);
        jdbcTemplate.update("INSERT INTO t_project (project_name, customer_id, status) "
                + "VALUES (?, ?, '募集中')", "T075alloc-prj-" + suffix, customerId);
        long projectIdRow = jdbcTemplate.queryForObject(
                "SELECT id FROM t_project WHERE project_name = ?", Long.class, "T075alloc-prj-" + suffix);
        jdbcTemplate.update("INSERT INTO t_engineer (tenant_id, full_name, employment_type, status) "
                + "VALUES ('default', ?, '正社員', 'Bench')", "T075alloc-eng-" + suffix);
        engineerId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_engineer WHERE full_name = ?", Long.class, "T075alloc-eng-" + suffix);

        ProjectPosition position = new ProjectPosition();
        position.setProjectId(projectIdRow);
        position.setPositionNo("P1");
        position.setRoleName("Javaエンジニア");
        position.setRequiredCount(2);
        position.setAllocationPercent(new BigDecimal("100"));
        positionMapper.insert(position);
        positionId = position.getId();

        applicantUserId = insertUser("t075-applicant");
        approverUserId = insertUser("t075-approver");
        insertRoute("staffing.overallocation", List.of(List.of(approverUserId)));
        authenticate(applicantUserId, "管理者");
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    /**
     * REQUIRES_NEWでcommitした行を、テストTXのrollback後に削除する。
     * 残すと法人NULLの顧客・案件・要員が共有H2に残り、全tenantを検査する
     * {@code LegalEntityReadinessService#assertReady} に依存するテスト
     * （ExternalApiReadSnapshotIntegrationTest 等）が実行順次第で LEGAL_ENTITY_BACKFILL_INCOMPLETE になる。
     */
    @AfterTransaction
    void deleteCommittedFixture() {
        CommittedFixture fixture = committedFixture;
        committedFixture = null;
        if (fixture == null) {
            return;
        }
        jdbcTemplate.update("DELETE FROM t_allocation_plan WHERE engineer_id = ?", fixture.engineerId());
        jdbcTemplate.update("DELETE FROM t_project_position WHERE project_id = ?", fixture.projectId());
        jdbcTemplate.update("DELETE FROM t_project WHERE id = ?", fixture.projectId());
        jdbcTemplate.update("DELETE FROM m_customer WHERE id = ?", fixture.customerId());
        jdbcTemplate.update("DELETE FROM t_engineer WHERE id = ?", fixture.engineerId());
    }

    // ---------------------------------------------------------------
    // 過配賦の日単位判定（R5）
    // ---------------------------------------------------------------

    @Test
    void 完全重複の50パーセントプラス50パーセントは許可される() {
        AllocationPlan a = save(percent(50), SEPT, SEP30);
        allocationService.confirm(a.getId());
        AllocationPlan b = save(percent(50), SEPT, SEP30);
        AllocationPlan confirmed = allocationService.confirm(b.getId());
        assertEquals(STATUS_CONFIRMED, confirmed.getStatus());
    }

    @Test
    void 完全重複の60パーセントプラス50パーセントは拒否される() {
        AllocationPlan a = save(percent(60), SEPT, SEP30);
        allocationService.confirm(a.getId());
        BusinessException ex = assertThrows(BusinessException.class,
                () -> allocationService.saveDraft(plan(percent(50), SEPT, SEP30)));
        assertEquals("error.staffing.overAllocation", ex.getMessageKey());
    }

    @Test
    void 重複なしの60パーセントプラス50パーセントは許可される() {
        AllocationPlan a = save(percent(60), SEPT, LocalDate.of(2026, 9, 15));
        allocationService.confirm(a.getId());
        AllocationPlan b = save(percent(50), LocalDate.of(2026, 9, 16), SEP30);
        allocationService.confirm(b.getId());
        assertEquals(STATUS_CONFIRMED, allocationMapper.selectById(b.getId()).getStatus());
    }

    @Test
    void 一日だけ重複する60パーセントプラス50パーセントはその日で拒否される() {
        AllocationPlan a = save(percent(60), SEPT, LocalDate.of(2026, 9, 15));
        allocationService.confirm(a.getId());
        // 前end_date(9/15)と次start_date(9/15)は同日＝重複あり（両端inclusive）
        BusinessException ex = assertThrows(BusinessException.class,
                () -> allocationService.saveDraft(plan(percent(50), LocalDate.of(2026, 9, 15), SEP30)));
        assertEquals("error.staffing.overAllocation", ex.getMessageKey());
        // 隣接（前end_dateの翌日=次start_date）は重複なし＝許可
        AllocationPlan b = save(percent(50), LocalDate.of(2026, 9, 16), SEP30);
        allocationService.confirm(b.getId());
        assertEquals(STATUS_CONFIRMED, allocationMapper.selectById(b.getId()).getStatus());
    }

    @Test
    void openEndの配置は計画window末までとみなされ重複判定される() {
        AllocationPlan a = save(percent(60), SEPT, null);
        allocationService.confirm(a.getId());
        BusinessException ex = assertThrows(BusinessException.class,
                () -> allocationService.saveDraft(plan(percent(50), SEPT, SEP30)));
        assertEquals("error.staffing.overAllocation", ex.getMessageKey());
    }

    @Test
    void 破棄済み配置は重複判定の対象外になる() {
        AllocationPlan a = save(percent(60), SEPT, SEP30);
        allocationService.confirm(a.getId());
        allocationService.discard(a.getId());
        AllocationPlan b = save(percent(50), SEPT, SEP30);
        allocationService.confirm(b.getId());
        assertEquals(STATUS_CONFIRMED, allocationMapper.selectById(b.getId()).getStatus());
        assertEquals(STATUS_DISCARDED, allocationMapper.selectById(a.getId()).getStatus());
    }

    // ---------------------------------------------------------------
    // 例外承認（R2.2）
    // ---------------------------------------------------------------

    @Test
    void 例外理由がなければ過配賦を拒否する() {
        AllocationPlan a = save(percent(60), SEPT, SEP30);
        allocationService.confirm(a.getId());
        BusinessException ex = assertThrows(BusinessException.class,
                () -> allocationService.saveDraft(plan(percent(50), SEPT, SEP30)));
        assertEquals("error.staffing.overAllocation", ex.getMessageKey());
    }

    @Test
    void 例外理由と承認で60パーセントプラス50パーセントを確定できる() {
        AllocationPlan a = save(percent(60), SEPT, SEP30);
        allocationService.confirm(a.getId());
        AllocationPlan draft = plan(percent(50), SEPT, SEP30);
        draft.setExceptionReason("特例: 短期集中対応");
        AllocationPlan saved = allocationService.saveDraft(draft);
        assertEquals(STATUS_DRAFT, saved.getStatus());
        assertNotNull(saved.getApprovalRequestId());
        ApprovalRequest approval = approvalRequestMapper.selectById(saved.getApprovalRequestId());
        assertEquals("staffing.overallocation", approval.getRequestType());

        // 承認前の確定は拒否される
        BusinessException before = assertThrows(BusinessException.class,
                () -> allocationService.confirm(saved.getId()));
        assertEquals("error.staffing.exceptionNotApproved", before.getMessageKey());

        // 承認後の確定は許可される
        authenticate(approverUserId, "管理者");
        approvalEngineService.approve(approval.getId(), approverUserId, "例外承認");
        authenticate(applicantUserId, "管理者");
        AllocationPlan confirmed = allocationService.confirm(saved.getId());
        assertEquals(STATUS_CONFIRMED, confirmed.getStatus());
    }

    @Test
    void 例外承認が却下された場合は確定できない() {
        AllocationPlan a = save(percent(60), SEPT, SEP30);
        allocationService.confirm(a.getId());
        AllocationPlan draft = plan(percent(50), SEPT, SEP30);
        draft.setExceptionReason("特例: 却下検証");
        AllocationPlan saved = allocationService.saveDraft(draft);
        authenticate(approverUserId, "管理者");
        approvalEngineService.reject(saved.getApprovalRequestId(), approverUserId, "却下");
        authenticate(applicantUserId, "管理者");
        BusinessException ex = assertThrows(BusinessException.class,
                () -> allocationService.confirm(saved.getId()));
        // 却下後は承認待ちではなく「再申請できる」案内になる（#1246）
        assertEquals("error.staffing.exceptionApprovalRequestable", ex.getMessageKey());
    }

    @Test
    void 下書き同士で保存し確定時点で過配賦になったらその場で承認申請できる() {
        // #1246 再現: 80%と60%（例外理由つき）を両方下書きで作ると、保存時点では
        // 確定済みだけを数えるため承認申請は作られない。
        AllocationPlan a = save(percent(80), SEPT, SEP30);
        AllocationPlan draft = plan(percent(60), SEPT, SEP30);
        draft.setExceptionReason("兼務のため");
        AllocationPlan b = allocationService.saveDraft(draft);
        assertNull(b.getApprovalRequestId());

        allocationService.confirm(a.getId());
        // 確定は拒否されるが、保存し直さなくても申請できることが分かるエラーになる
        BusinessException ex = assertThrows(BusinessException.class,
                () -> allocationService.confirm(b.getId()));
        assertEquals("error.staffing.exceptionApprovalRequestable", ex.getMessageKey());

        AllocationPlan requested = allocationService.requestExceptionApproval(b.getId());
        assertNotNull(requested.getApprovalRequestId());
        assertEquals(STATUS_DRAFT, requested.getStatus());
        // 審査中の再申請では新規申請を作らない
        AllocationPlan again = allocationService.requestExceptionApproval(b.getId());
        assertEquals(requested.getApprovalRequestId(), again.getApprovalRequestId());

        BusinessException pending = assertThrows(BusinessException.class,
                () -> allocationService.confirm(b.getId()));
        assertEquals("error.staffing.exceptionNotApproved", pending.getMessageKey());

        authenticate(approverUserId, "管理者");
        approvalEngineService.approve(requested.getApprovalRequestId(), approverUserId, "例外承認");
        authenticate(applicantUserId, "管理者");
        assertEquals(STATUS_CONFIRMED, allocationService.confirm(b.getId()).getStatus());
    }

    @Test
    void 却下された過配賦例外は保存し直さず再申請できる() {
        AllocationPlan a = save(percent(60), SEPT, SEP30);
        allocationService.confirm(a.getId());
        AllocationPlan draft = plan(percent(50), SEPT, SEP30);
        draft.setExceptionReason("特例: 再申請検証");
        AllocationPlan saved = allocationService.saveDraft(draft);
        Long rejectedId = saved.getApprovalRequestId();
        authenticate(approverUserId, "管理者");
        approvalEngineService.reject(rejectedId, approverUserId, "却下");
        authenticate(applicantUserId, "管理者");

        AllocationPlan rerequested = allocationService.requestExceptionApproval(saved.getId());
        assertNotNull(rerequested.getApprovalRequestId());
        org.junit.jupiter.api.Assertions.assertNotEquals(rejectedId, rerequested.getApprovalRequestId());

        authenticate(approverUserId, "管理者");
        approvalEngineService.approve(rerequested.getApprovalRequestId(), approverUserId, "例外承認");
        authenticate(applicantUserId, "管理者");
        assertEquals(STATUS_CONFIRMED, allocationService.confirm(saved.getId()).getStatus());
    }

    @Test
    void 過配賦でなければ例外理由があっても承認申請不要で確定できる() {
        AllocationPlan draft = plan(percent(60), SEPT, SEP30);
        draft.setExceptionReason("兼務のため");
        AllocationPlan saved = allocationService.saveDraft(draft);
        BusinessException ex = assertThrows(BusinessException.class,
                () -> allocationService.requestExceptionApproval(saved.getId()));
        assertEquals("error.staffing.exceptionApprovalNotNeeded", ex.getMessageKey());
        assertEquals(STATUS_CONFIRMED, allocationService.confirm(saved.getId()).getStatus());
    }

    @Test
    void 例外理由が無い過配賦は承認申請できない() {
        AllocationPlan b = save(percent(60), SEPT, SEP30);
        AllocationPlan a = save(percent(80), SEPT, SEP30);
        allocationService.confirm(a.getId());
        BusinessException ex = assertThrows(BusinessException.class,
                () -> allocationService.requestExceptionApproval(b.getId()));
        assertEquals("error.staffing.exceptionReasonRequired", ex.getMessageKey());
        BusinessException confirmEx = assertThrows(BusinessException.class,
                () -> allocationService.confirm(b.getId()));
        assertEquals("error.staffing.overAllocation", confirmEx.getMessageKey());
    }

    // ---------------------------------------------------------------
    // 状態機械・競合（design §5.4）
    // ---------------------------------------------------------------

    @Test
    void 確定済みへの再確定と楽観ロック競合を拒否する() {
        AllocationPlan a = save(percent(50), SEPT, SEP30);
        allocationService.confirm(a.getId());
        // 状態CAS: 確定済みへの再確定は拒否
        BusinessException transition = assertThrows(BusinessException.class,
                () -> allocationService.confirm(a.getId()));
        assertEquals("error.staffing.invalidTransition", transition.getMessageKey());
        // version CAS: 別操作でversionが進んでいた下書きの上書きは拒否
        AllocationPlan draft = save(percent(40), LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31));
        jdbcTemplate.update("UPDATE t_allocation_plan SET version = 99 WHERE id = ?", draft.getId());
        AllocationPlan stale = allocationMapper.selectById(draft.getId());
        stale.setAllocationPercent(new BigDecimal("45"));
        stale.setVersion(0);
        BusinessException lock = assertThrows(BusinessException.class,
                () -> allocationService.saveDraft(stale));
        assertEquals("error.common.optimisticLock", lock.getMessageKey());
    }

    @Test
    void reviseは旧区間を破棄して新区間を確定する() {
        AllocationPlan a = save(percent(60), SEPT, LocalDate.of(2026, 9, 15));
        allocationService.confirm(a.getId());
        AllocationPlan b = save(percent(50), LocalDate.of(2026, 9, 16), SEP30);
        allocationService.confirm(b.getId());

        // 新区間(50% 9/16-9/30)はBと重なるが100%なので許可され、旧区間Aは破棄される
        AllocationPlan revised = allocationService.revise(a.getId(), plan(percent(50), LocalDate.of(2026, 9, 16), SEP30));
        assertEquals(STATUS_CONFIRMED, revised.getStatus());
        assertEquals(STATUS_DISCARDED, allocationMapper.selectById(a.getId()).getStatus());
        assertEquals(LocalDate.of(2026, 9, 16), revised.getStartDate());
    }

    @Test
    void reviseの失敗時は変更前の区間へ戻る() {
        // REQUIRES_NEWなtransactionで準備と失敗ケースを実行し、rollback後に実DB状態で検証する。
        // 外側transaction（@Transactional）からはuncommitted行が見えないため、
        // 準備も同じREQUIRES_NEW内で完結させる。commitした準備行は deleteCommittedFixture が削除する。
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        Long aId = tx.execute(s -> {
            String suffix = String.valueOf(System.nanoTime());
            jdbcTemplate.update("INSERT INTO t_engineer (full_name, employment_type, status) "
                    + "VALUES (?, '正社員', 'Bench')", "T075rv-eng-" + suffix);
            long engId = jdbcTemplate.queryForObject(
                    "SELECT id FROM t_engineer WHERE full_name = ?", Long.class, "T075rv-eng-" + suffix);
            jdbcTemplate.update("INSERT INTO m_customer (company_name) VALUES (?)", "T075rv-" + suffix);
            long custId = jdbcTemplate.queryForObject(
                    "SELECT id FROM m_customer WHERE company_name = ?", Long.class, "T075rv-" + suffix);
            jdbcTemplate.update("INSERT INTO t_project (project_name, customer_id, status) "
                    + "VALUES (?, ?, '募集中')", "T075rv-prj-" + suffix, custId);
            long prjId = jdbcTemplate.queryForObject(
                    "SELECT id FROM t_project WHERE project_name = ?", Long.class, "T075rv-prj-" + suffix);
            committedFixture = new CommittedFixture(engId, custId, prjId);
            ProjectPosition position = new ProjectPosition();
            position.setProjectId(prjId);
            position.setPositionNo("P1");
            position.setRoleName("Javaエンジニア");
            position.setRequiredCount(1);
            position.setAllocationPercent(new BigDecimal("100"));
            positionMapper.insert(position);
            AllocationPlan a = planFor(engId, position.getId(), percent(60), SEPT, LocalDate.of(2026, 9, 15));
            AllocationPlan confirmedA = allocationService.confirm(allocationService.saveDraft(a).getId());
            AllocationPlan b = planFor(engId, position.getId(), percent(50), LocalDate.of(2026, 9, 16), SEP30);
            allocationService.confirm(allocationService.saveDraft(b).getId());
            return confirmedA.getId();
        });
        BusinessException thrown = null;
        try {
            tx.executeWithoutResult(s -> {
                AllocationPlan overPlan = allocationMapper.selectById(aId);
                overPlan.setStartDate(LocalDate.of(2026, 9, 16));
                overPlan.setEndDate(SEP30);
                overPlan.setAllocationPercent(percent(60));
                allocationService.revise(aId, overPlan);
            });
        } catch (BusinessException e) {
            thrown = e;
        }
        assertNotNull(thrown);
        assertEquals("error.staffing.overAllocation", thrown.getMessageKey());

        // 失敗時は旧区間（確定）が維持され、破棄された行が残らない
        AllocationPlan a = allocationMapper.selectById(aId);
        assertEquals(STATUS_CONFIRMED, a.getStatus());
        assertEquals(0, new BigDecimal("60").compareTo(a.getAllocationPercent()));
        assertEquals(LocalDate.of(2026, 9, 1), a.getStartDate());
        assertEquals(0, allocationMapper.selectCount(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<AllocationPlan>()
                        .eq(AllocationPlan::getEngineerId, a.getEngineerId())
                        .eq(AllocationPlan::getStatus, STATUS_DISCARDED)));
    }

    @Test
    void 実契約由来の配置は直接変更できない() {
        AllocationPlan a = save(percent(50), SEPT, SEP30);
        allocationService.confirm(a.getId());
        allocationMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<AllocationPlan>()
                .set(AllocationPlan::getSourceContractId, 999999L)
                .eq(AllocationPlan::getId, a.getId()));
        BusinessException ex = assertThrows(BusinessException.class, () -> allocationService.discard(a.getId()));
        assertEquals("error.staffing.actualManagedByContract", ex.getMessageKey());
    }

    // ---------------------------------------------------------------
    // 種別・境界（design §5.1/§5.2）
    // ---------------------------------------------------------------

    @Test
    void 社内待機はpositionIdなし案件はpositionId必須() {
        AllocationPlan internal = plan(percent(50), SEPT, SEP30);
        internal.setAllocationType(TYPE_INTERNAL);
        internal.setPositionId(null);
        AllocationPlan saved = allocationService.saveDraft(internal);
        assertEquals(STATUS_DRAFT, saved.getStatus());

        AllocationPlan bench = plan(percent(50), SEPT, SEP30);
        bench.setAllocationType(TYPE_BENCH);
        bench.setPositionId(null);
        allocationService.saveDraft(bench);

        AllocationPlan projectWithoutPosition = plan(percent(50), SEPT, SEP30);
        projectWithoutPosition.setPositionId(null);
        BusinessException ex = assertThrows(BusinessException.class,
                () -> allocationService.saveDraft(projectWithoutPosition));
        assertEquals("error.staffing.positionRequired", ex.getMessageKey());

        AllocationPlan internalWithPosition = plan(percent(50), SEPT, SEP30);
        internalWithPosition.setAllocationType(TYPE_INTERNAL);
        BusinessException ex2 = assertThrows(BusinessException.class,
                () -> allocationService.saveDraft(internalWithPosition));
        assertEquals("error.staffing.noPositionForInternal", ex2.getMessageKey());
    }

    @Test
    void 計画window24か月を超える要求は拒否される() {
        LocalDate beyond = LocalDate.now().plusMonths(24).plusDays(1);
        BusinessException ex = assertThrows(BusinessException.class,
                () -> allocationService.saveDraft(plan(percent(50), beyond, beyond)));
        assertEquals("error.staffing.horizonExceeded", ex.getMessageKey());
        BusinessException ex2 = assertThrows(BusinessException.class,
                () -> allocationService.saveDraft(plan(percent(50), SEPT, beyond)));
        assertEquals("error.staffing.horizonExceeded", ex2.getMessageKey());
        // open end（end_date NULL）はwindow末まで
        AllocationPlan openEnd = save(percent(50), SEPT, null);
        allocationService.confirm(openEnd.getId());
        assertEquals(STATUS_CONFIRMED, allocationMapper.selectById(openEnd.getId()).getStatus());
    }

    @Test
    void 期間が逆転する配置は拒否される() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> allocationService.saveDraft(plan(percent(50), SEP30, SEPT)));
        assertEquals("error.staffing.invalidPeriod", ex.getMessageKey());
    }

    @Test
    void 下書き作成時はクライアントのsourceContractIdとapprovalRequestIdを無視する() {
        AllocationPlan draft = plan(percent(40), SEPT, SEP30);
        draft.setSourceContractId(999L);
        draft.setApprovalRequestId(888L);
        AllocationPlan saved = allocationService.saveDraft(draft);
        assertNull(saved.getSourceContractId());
        assertNull(saved.getApprovalRequestId());
        AllocationPlan reloaded = allocationMapper.selectById(saved.getId());
        assertNull(reloaded.getSourceContractId());
        assertNull(reloaded.getApprovalRequestId());
    }

    @Test
    void 例外理由付き下書きの部分更新でexceptionReasonは保持される() {
        AllocationPlan a = save(percent(60), SEPT, SEP30);
        allocationService.confirm(a.getId());

        AllocationPlan draft = plan(percent(50), SEPT, SEP30);
        draft.setExceptionReason("特例: ドラッグ保持検証");
        AllocationPlan saved = allocationService.saveDraft(draft);
        assertEquals("特例: ドラッグ保持検証", saved.getExceptionReason());
        assertNotNull(saved.getApprovalRequestId());

        ProjectPosition other = new ProjectPosition();
        other.setProjectId(positionMapper.selectById(positionId).getProjectId());
        other.setPositionNo("P2");
        other.setRoleName("別ポジション");
        other.setRequiredCount(1);
        other.setAllocationPercent(new BigDecimal("100"));
        positionMapper.insert(other);

        // カンバン移動 POST を模擬: exceptionReason キー未出現
        AllocationPlan move = new AllocationPlan();
        move.setId(saved.getId());
        move.setEngineerId(engineerId);
        move.setAllocationType(TYPE_PROJECT);
        move.setPositionId(other.getId());
        move.setStartDate(saved.getStartDate());
        move.setEndDate(saved.getEndDate());
        move.setAllocationPercent(saved.getAllocationPercent());
        move.setVersion(saved.getVersion());

        AllocationPlan updated = allocationService.saveDraft(move);
        assertEquals(other.getId(), updated.getPositionId());
        assertEquals("特例: ドラッグ保持検証", updated.getExceptionReason());
        assertEquals("特例: ドラッグ保持検証",
                allocationMapper.selectById(saved.getId()).getExceptionReason());
    }

    @Test
    void 承認待ちの過配賦下書きを編集すると旧申請はconflictになり新申請の承認で確定できる() {
        AllocationPlan a = save(percent(60), SEPT, SEP30);
        allocationService.confirm(a.getId());
        AllocationPlan draft = plan(percent(50), SEPT, SEP30);
        draft.setExceptionReason("特例: 承認待ち編集検証");
        AllocationPlan saved = allocationService.saveDraft(draft);
        Long oldApprovalId = saved.getApprovalRequestId();
        assertNotNull(oldApprovalId);

        // 承認待ちのまま配賦率を変える。重複申請ガードで編集自体を409にせず、
        // 旧versionの申請をconflictへ寄せて新versionの申請だけを審査中に残す。
        AllocationPlan edit = allocationMapper.selectById(saved.getId());
        edit.setAllocationPercent(new BigDecimal("55"));
        AllocationPlan updated = allocationService.saveDraft(edit);
        assertEquals(0, new BigDecimal("55").compareTo(updated.getAllocationPercent()));
        org.junit.jupiter.api.Assertions.assertNotEquals(oldApprovalId, updated.getApprovalRequestId());

        ApprovalRequest oldApproval = approvalRequestMapper.selectById(oldApprovalId);
        assertEquals("conflict", oldApproval.getStatus());
        assertNull(oldApproval.getIdempotencyKey());
        ApprovalRequest newApproval = approvalRequestMapper.selectById(updated.getApprovalRequestId());
        assertEquals("in_review", newApproval.getStatus());
        assertEquals(updated.getVersion().longValue(), newApproval.getTargetVersion());
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_approval_request WHERE target_type = 'ALLOCATION_PLAN' "
                        + "AND target_id = ? AND status IN ('requested', 'in_review') AND deleted_flag = 0",
                Integer.class, saved.getId()));

        // conflict化した旧申請を、新しい審査中と並べて再申請で復活させることはできない。
        BusinessException resubmit = assertThrows(BusinessException.class,
                () -> approvalEngineService.resubmit(oldApprovalId, applicantUserId, null, null, null));
        assertEquals(409, resubmit.getCode());
        assertEquals("error.approval.alreadyRequested", resubmit.getMessageKey());
        assertEquals("conflict", approvalRequestMapper.selectById(oldApprovalId).getStatus());

        // 確定は下書きが現在指す新申請の承認で通る。
        authenticate(approverUserId, "管理者");
        approvalEngineService.approve(newApproval.getId(), approverUserId, "例外承認");
        authenticate(applicantUserId, "管理者");
        assertEquals(STATUS_CONFIRMED, allocationService.confirm(saved.getId()).getStatus());
    }

    @Test
    void 過配賦かつ例外理由が空の部分更新は拒否される() {
        AllocationPlan a = save(percent(60), SEPT, SEP30);
        allocationService.confirm(a.getId());

        AllocationPlan draft = plan(percent(50), SEPT, SEP30);
        draft.setExceptionReason("特例: クリア拒否検証");
        AllocationPlan saved = allocationService.saveDraft(draft);

        // 明示 null で理由を消そうとしても、過配賦なら 400
        AllocationPlan clearReason = new AllocationPlan();
        clearReason.setId(saved.getId());
        clearReason.setEngineerId(engineerId);
        clearReason.setAllocationType(TYPE_PROJECT);
        clearReason.setPositionId(positionId);
        clearReason.setStartDate(saved.getStartDate());
        clearReason.setEndDate(saved.getEndDate());
        clearReason.setAllocationPercent(saved.getAllocationPercent());
        clearReason.setVersion(saved.getVersion());
        clearReason.setExceptionReason(null);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> allocationService.saveDraft(clearReason));
        assertEquals("error.staffing.overAllocation", ex.getMessageKey());
    }

    // ---------------------------------------------------------------
    // ヘルパー
    // ---------------------------------------------------------------

    private AllocationPlan save(BigDecimal percent, LocalDate start, LocalDate end) {
        return allocationService.saveDraft(plan(percent, start, end));
    }

    /** 指定の要員/ポジションで配置計画を作る（REQUIRES_NEW内でfixtureを完結させる用）。 */
    private AllocationPlan planFor(long engineerId, long positionId, BigDecimal percent,
                                   LocalDate start, LocalDate end) {
        AllocationPlan p = new AllocationPlan();
        p.setEngineerId(engineerId);
        p.setPositionId(positionId);
        p.setAllocationType(TYPE_PROJECT);
        p.setStartDate(start);
        p.setEndDate(end);
        p.setAllocationPercent(percent);
        return p;
    }

    private AllocationPlan plan(BigDecimal percent, LocalDate start, LocalDate end) {
        AllocationPlan p = new AllocationPlan();
        p.setEngineerId(engineerId);
        p.setPositionId(positionId);
        p.setAllocationType(TYPE_PROJECT);
        p.setStartDate(start);
        p.setEndDate(end);
        p.setAllocationPercent(percent);
        return p;
    }

    private BigDecimal percent(int value) {
        return new BigDecimal(value);
    }

    private long insertUser(String prefix) {
        SysUser user = SysUser.builder()
                .tenantId("default")
                .username(prefix + "-" + System.nanoTime())
                .password("x")
                .realName(prefix)
                .role("管理者")
                .status(1)
                .build();
        sysUserMapper.insert(user);
        return user.getId();
    }

    private void insertRoute(String requestType, List<List<Long>> steps) {
        ApprovalRoute route = ApprovalRoute.builder()
                .tenantId(1L).requestType(requestType).organizationId(null)
                .minAmount(null).maxAmount(null).versionNo(1)
                .validFrom(LocalDate.now().minusDays(1)).activeFlag(1).build();
        approvalRouteMapper.insert(route);
        for (int i = 0; i < steps.size(); i++) {
            int stepNo = i + 1;
            for (Long approverId : steps.get(i)) {
                ApprovalRouteStep step = ApprovalRouteStep.builder()
                        .routeId(route.getId()).stepNo(stepNo).parallelGroup(stepNo)
                        .approverType("USER").approverValue(String.valueOf(approverId)).build();
                approvalRouteStepMapper.insert(step);
            }
        }
    }

    private void authenticate(long userId, String role) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(String.valueOf(userId), "n/a",
                        List.of(new SimpleGrantedAuthority("ROLE_" + role))));
    }
}
