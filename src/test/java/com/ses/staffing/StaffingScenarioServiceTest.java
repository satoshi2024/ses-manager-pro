package com.ses.staffing;

import com.ses.common.exception.BusinessException;
import com.ses.entity.StaffingScenario;
import com.ses.entity.StaffingScenarioAllocation;
import com.ses.entity.SysUser;
import com.ses.mapper.AllocationPlanMapper;
import com.ses.mapper.ProjectPositionMapper;
import com.ses.mapper.StaffingScenarioAllocationMapper;
import com.ses.mapper.StaffingScenarioMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.staffing.StaffingScenarioService;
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
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T075 F1: シナリオのisolation（R3.3）・dates検証・可視性の対象限定test（L2〜L3）。
 * scenario操作の前後で実データ（t_allocation_plan）が不変であることを固定する。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class StaffingScenarioServiceTest {

    @Autowired
    private StaffingScenarioService scenarioService;

    @Autowired
    private StaffingScenarioMapper scenarioMapper;

    @Autowired
    private StaffingScenarioAllocationMapper scenarioAllocationMapper;

    @Autowired
    private AllocationPlanMapper allocationPlanMapper;

    @Autowired
    private ProjectPositionMapper positionMapper;

    @Autowired
    private SysUserMapper sysUserMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private long engineerId;
    private long positionId;
    private long ownerUserId;
    private long otherUserId;

    @BeforeEach
    void setUp() {
        String suffix = String.valueOf(System.nanoTime());
        jdbcTemplate.update("INSERT INTO t_engineer (full_name, employment_type, status) "
                + "VALUES (?, '正社員', 'Bench')", "T075scen-eng-" + suffix);
        engineerId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_engineer WHERE full_name = ?", Long.class, "T075scen-eng-" + suffix);
        jdbcTemplate.update("INSERT INTO m_customer (company_name) VALUES (?)", "T075scen-" + suffix);
        long customerId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_customer WHERE company_name = ?", Long.class, "T075scen-" + suffix);
        jdbcTemplate.update("INSERT INTO t_project (project_name, customer_id, status) "
                + "VALUES (?, ?, '募集中')", "T075scen-prj-" + suffix, customerId);
        long projectIdRow = jdbcTemplate.queryForObject(
                "SELECT id FROM t_project WHERE project_name = ?", Long.class, "T075scen-prj-" + suffix);

        com.ses.entity.ProjectPosition position = new com.ses.entity.ProjectPosition();
        position.setProjectId(projectIdRow);
        position.setPositionNo("P1");
        position.setRoleName("Javaエンジニア");
        position.setRequiredCount(1);
        position.setAllocationPercent(new BigDecimal("100"));
        positionMapper.insert(position);
        positionId = position.getId();

        ownerUserId = insertUser("t075-owner");
        otherUserId = insertUser("t075-other");
        authenticate(ownerUserId, "管理者");
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void 作成者のみが作成者になり基準日と名前が保存される() {
        StaffingScenario created = scenarioService.create(scenario("S1"));
        assertEquals(ownerUserId, created.getOwnerUserId());
        assertEquals(LocalDate.of(2026, 9, 1), created.getBaseDate());
        assertEquals(0, created.getSharedFlag());
    }

    @Test
    void baseDate未指定時はtenantタイムゾーンの今日が基準日になる() {
        StaffingScenario s = new StaffingScenario();
        s.setName("S2");
        StaffingScenario created = scenarioService.create(s);
        assertEquals(LocalDate.now(java.time.ZoneId.of("Asia/Tokyo")), created.getBaseDate(),
                "baseDate未指定はサーバー（tenant TZ）の今日で補完される（S12-R2-P2-02）");
    }

    @Test
    void scenario操作の前後で実データが不変である() {
        // 実データ側に1件の配置を入れておく
        jdbcTemplate.update("INSERT INTO t_allocation_plan "
                + "(engineer_id, position_id, allocation_type, start_date, end_date, allocation_percent, status) "
                + "VALUES (?, ?, '案件', '2026-09-01', '2026-09-30', 100, '確定')",
                engineerId, positionId);
        long before = allocationPlanMapper.selectCount(null);

        StaffingScenario s = scenarioService.create(scenario("S1"));
        scenarioService.upsertAllocation(alloc(s.getId(), 50, "[\"2026-09-01\",\"2026-09-02\",\"2026-09-03\"]"));
        scenarioService.upsertAllocation(alloc(s.getId(), 60, "[\"2026-09-04\"]"));
        s.setName("S1-updated");
        scenarioService.update(s);
        List<StaffingScenarioAllocation> all = scenarioService.listAllocations(s.getId());
        assertEquals(2, all.size());
        scenarioService.deleteAllocation(all.get(0).getId());
        scenarioService.delete(s.getId());

        assertEquals(before, allocationPlanMapper.selectCount(null),
                "scenario操作はt_allocation_planを一切変更しない（R3.3）");
        assertEquals(0, scenarioAllocationMapper.selectCount(null));
    }

    @Test
    void datesは昇順のISO日付JSON配列に正規化される() {
        StaffingScenario s = scenarioService.create(scenario("S1"));
        StaffingScenarioAllocation saved = scenarioService.upsertAllocation(
                alloc(s.getId(), 50, "[\"2026-09-03\",\"2026-09-01\",\"2026-09-02\"]"));
        assertEquals("[\"2026-09-01\",\"2026-09-02\",\"2026-09-03\"]", saved.getDates());
    }

    @Test
    void 不正なdatesを拒否する() {
        StaffingScenario s = scenarioService.create(scenario("S1"));
        // 重複は正規化で除去される
        StaffingScenarioAllocation deduped = scenarioService.upsertAllocation(
                alloc(s.getId(), 50, "[\"2026-09-01\",\"2026-09-01\"]"));
        assertEquals("[\"2026-09-01\"]", deduped.getDates());
        // 非ISO
        assertThrows(BusinessException.class, () -> scenarioService.upsertAllocation(
                alloc(s.getId(), 50, "[\"2026/09/01\"]")));
        // 空
        assertThrows(BusinessException.class, () -> scenarioService.upsertAllocation(
                alloc(s.getId(), 50, "[]")));
        // 基準日より前
        assertThrows(BusinessException.class, () -> scenarioService.upsertAllocation(
                alloc(s.getId(), 50, "[\"2026-08-31\"]")));
        // 24か月超
        assertThrows(BusinessException.class, () -> scenarioService.upsertAllocation(
                alloc(s.getId(), 50, "[\"2028-09-02\"]")));
    }

    @Test
    void 同じ要員の重なる仮配置は合計100パーセントまで() {
        // #1167: 100%で入れた期間に重ねて100%を入れると、注意なく保存できて
        // 供給FTEに二重計上されていた。
        StaffingScenario s = scenarioService.create(scenario("S1"));
        scenarioService.upsertAllocation(alloc(s.getId(), 100,
                "[\"2026-09-01\",\"2026-09-02\",\"2026-09-03\"]"));
        BusinessException e = assertThrows(BusinessException.class, () -> scenarioService.upsertAllocation(
                alloc(s.getId(), 100, "[\"2026-09-03\",\"2026-09-04\"]")));
        assertEquals("error.staffing.scenarioOverAllocation", e.getMessageKey());
        // 合計ちょうど100%・重ならない期間は保存できる
        scenarioService.upsertAllocation(alloc(s.getId(), 100, "[\"2026-09-04\"]"));
        StaffingScenario s2 = scenarioService.create(scenario("S2"));
        scenarioService.upsertAllocation(alloc(s2.getId(), 60, "[\"2026-09-01\",\"2026-09-02\"]"));
        scenarioService.upsertAllocation(alloc(s2.getId(), 40, "[\"2026-09-02\",\"2026-09-03\"]"));
        assertThrows(BusinessException.class, () -> scenarioService.upsertAllocation(
                alloc(s2.getId(), 1, "[\"2026-09-02\"]")));
    }

    @Test
    void 仮配置の編集で自分自身とは重ならない() {
        StaffingScenario s = scenarioService.create(scenario("S1"));
        StaffingScenarioAllocation saved = scenarioService.upsertAllocation(
                alloc(s.getId(), 100, "[\"2026-09-01\",\"2026-09-02\"]"));
        StaffingScenarioAllocation edit = alloc(s.getId(), 100, "[\"2026-09-02\",\"2026-09-03\"]");
        edit.setId(saved.getId());
        StaffingScenarioAllocation updated = scenarioService.upsertAllocation(edit);
        assertEquals("[\"2026-09-02\",\"2026-09-03\"]", updated.getDates());
    }

    @Test
    void 共有シナリオは他ユーザーが参照できるが編集はownerのみ() {
        StaffingScenario s = scenarioService.create(scenario("S1"));
        s.setSharedFlag(1);
        scenarioService.update(s);

        authenticate(otherUserId, "管理者");
        assertTrue(scenarioService.listVisible().stream().anyMatch(x -> x.getId().equals(s.getId())));
        assertEquals(s.getId(), scenarioService.get(s.getId()).getId());

        StaffingScenario edited = scenarioService.get(s.getId());
        edited.setName("他人による編集");
        BusinessException ex = assertThrows(BusinessException.class, () -> scenarioService.update(edited));
        assertEquals("error.staffing.scenarioForbidden", ex.getMessageKey());
        assertThrows(BusinessException.class, () -> scenarioService.delete(s.getId()));

        // 共有していないシナリオは他ユーザーから不可視（ownerとして作成してから確認）
        authenticate(ownerUserId, "管理者");
        StaffingScenario privateS = scenarioService.create(scenario("S2"));
        authenticate(otherUserId, "管理者");
        assertThrows(BusinessException.class, () -> scenarioService.get(privateS.getId()));
        assertTrue(scenarioService.listVisible().stream().noneMatch(x -> x.getId().equals(privateS.getId())));
    }

    @Test
    void 名前と共有だけの部分更新で基準日が保持される() {
        StaffingScenario created = scenarioService.create(scenario("S1"));
        // 画面の保存payload相当（baseDate未送信）
        StaffingScenario patch = new StaffingScenario();
        patch.setId(created.getId());
        patch.setName("S1-renamed");
        patch.setSharedFlag(1);
        StaffingScenario updated = scenarioService.update(patch);
        assertEquals("S1-renamed", updated.getName());
        assertEquals(1, updated.getSharedFlag());
        assertEquals(LocalDate.of(2026, 9, 1), updated.getBaseDate(),
                "未送信のbaseDateは既存値を保持する（#438）");
    }

    @Test
    void 基準日の明示nullクリアは400で未送信と区別される() {
        StaffingScenario created = scenarioService.create(scenario("S1"));
        StaffingScenario patch = new StaffingScenario();
        patch.setId(created.getId());
        patch.setName("S1-renamed");
        patch.setBaseDate(null);
        BusinessException ex = assertThrows(BusinessException.class, () -> scenarioService.update(patch));
        assertEquals(400, ex.getCode());
        assertEquals("error.staffing.baseDateRequired", ex.getMessageKey());
        // 失敗時に既存値が壊れていないこと
        assertEquals(LocalDate.of(2026, 9, 1), scenarioService.get(created.getId()).getBaseDate());
        assertEquals("S1", scenarioService.get(created.getId()).getName());
    }

    @Test
    void 送信有無フラグはJSON応答に漏れない() throws Exception {
        StaffingScenario s = scenario("S1");
        String json = new com.fasterxml.jackson.databind.ObjectMapper()
                .registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule())
                .writeValueAsString(s);
        assertTrue(!json.contains("Specified"), "内部状態を直列化しない: " + json);
    }

    @Test
    void シナリオ名201文字は500でなく400で200文字は保存できる() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> scenarioService.create(scenario("あ".repeat(201))));
        assertEquals(400, ex.getCode());
        assertEquals("error.staffing.scenarioNameTooLong", ex.getMessageKey());
        StaffingScenario ok = scenarioService.create(scenario("あ".repeat(200)));
        ok.setName("い".repeat(201));
        BusinessException ex2 = assertThrows(BusinessException.class, () -> scenarioService.update(ok));
        assertEquals(400, ex2.getCode());
        assertEquals("あ".repeat(200), scenarioService.get(ok.getId()).getName());
    }

    @Test
    void 共有フラグの不正値は400になる() {
        StaffingScenario s = scenario("S1");
        s.setSharedFlag(2);
        BusinessException ex = assertThrows(BusinessException.class, () -> scenarioService.create(s));
        assertEquals(400, ex.getCode());
        assertEquals("error.staffing.scenarioSharedFlagInvalid", ex.getMessageKey());
    }

    @Test
    void 一覧のeditableはownerのみtrueになる() {
        StaffingScenario s = scenarioService.create(scenario("S1"));
        s.setSharedFlag(1);
        scenarioService.update(s);
        assertTrue(scenarioService.listVisible().stream()
                .filter(x -> x.getId().equals(s.getId())).allMatch(x -> Boolean.TRUE.equals(x.getEditable())));
        authenticate(otherUserId, "管理者");
        assertTrue(scenarioService.listVisible().stream()
                .filter(x -> x.getId().equals(s.getId())).allMatch(x -> Boolean.FALSE.equals(x.getEditable())),
                "他ユーザー所有の共有シナリオは編集不可として画面へ伝える（#439）");
        assertEquals(Boolean.FALSE, scenarioService.get(s.getId()).getEditable());
    }

    @Test
    void 共有シナリオの仮配置の追加と破棄はownerのみで他ユーザーは403になる() {
        StaffingScenario s = scenarioService.create(scenario("S1"));
        s.setSharedFlag(1);
        scenarioService.update(s);
        StaffingScenarioAllocation own = scenarioService.upsertAllocation(alloc(s.getId(), 50, "[\"2026-09-01\"]"));

        authenticate(otherUserId, "管理者");
        assertEquals(1, scenarioService.listAllocations(s.getId()).size(), "共有先は仮配置を閲覧できる");
        BusinessException add = assertThrows(BusinessException.class,
                () -> scenarioService.upsertAllocation(alloc(s.getId(), 10, "[\"2026-09-02\"]")));
        assertEquals(403, add.getCode());
        assertEquals("error.staffing.scenarioForbidden", add.getMessageKey());
        BusinessException del = assertThrows(BusinessException.class,
                () -> scenarioService.deleteAllocation(own.getId()));
        assertEquals(403, del.getCode());

        authenticate(ownerUserId, "管理者");
        assertEquals(1, scenarioService.listAllocations(s.getId()).size(),
                "他ユーザーの操作で仮配置が増減しない（#518）");
    }

    private StaffingScenario scenario(String name) {
        StaffingScenario s = new StaffingScenario();
        s.setName(name);
        s.setBaseDate(LocalDate.of(2026, 9, 1));
        return s;
    }

    private StaffingScenarioAllocation alloc(Long scenarioId, int percent, String datesJson) {
        StaffingScenarioAllocation a = new StaffingScenarioAllocation();
        a.setScenarioId(scenarioId);
        a.setEngineerId(engineerId);
        a.setPositionId(positionId);
        a.setDates(datesJson);
        a.setPercent(new BigDecimal(percent));
        return a;
    }

    private long insertUser(String prefix) {
        SysUser user = SysUser.builder()
                .username(prefix + "-" + System.nanoTime())
                .password("x")
                .realName(prefix)
                .role("管理者")
                .status(1)
                .build();
        sysUserMapper.insert(user);
        return user.getId();
    }

    private void authenticate(long userId, String role) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(String.valueOf(userId), "n/a",
                        List.of(new SimpleGrantedAuthority("ROLE_" + role))));
    }
}
