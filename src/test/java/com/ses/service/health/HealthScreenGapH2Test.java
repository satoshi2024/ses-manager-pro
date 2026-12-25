package com.ses.service.health;

import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.entity.DoctorInterview;
import com.ses.entity.HealthCheckup;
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
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 画面の追加に伴うサーバー側の確認（本人提出の個人票・制限の通知・期限通知・回を作る担当の事業場）。架空の名前だけを使う。 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Sql(scripts = "/sql/permission-group-seed-h2.sql")
@Transactional
class HealthScreenGapH2Test {

    @Autowired
    private HealthServiceImpl healthService;
    @Autowired
    private UserPermissionGroupMapper userPermissionGroupMapper;
    @Autowired
    private SysUserMapper sysUserMapper;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private MockMvc mockMvc;

    private SysUser officer;
    private SysUser workerUser;
    private LaborWorkplace workplace;
    private HealthCheckup checkup;

    @BeforeEach
    void setUp() {
        officer = insertUser("gap-officer", "HR");
        workerUser = insertUser("gap-worker", "営業");
        assign(officer.getId(), 7L);
        authenticate(officer);

        LaborWorkplace input = new LaborWorkplace();
        input.setName("架空事業場");
        input.setConfirmedHeadcount(60);
        input.setHeadcountConfirmedOn(LocalDate.now());
        workplace = healthService.saveWorkplace(input);

        HealthWorker worker = new HealthWorker();
        worker.setUserId(workerUser.getId());
        worker.setWorkplaceId(workplace.getId());
        worker.setHireDate(LocalDate.of(2024, 4, 1));
        worker.setWeeklyScheduledMinutes(2400);
        worker.setStandardWeeklyMinutes(2400);
        worker.setIndefiniteFlag(1);
        healthService.saveWorker(worker);

        HealthPolicy policy = new HealthPolicy();
        policy.setVersionLabel("v1");
        policy.setDecidedOn(LocalDate.now().minusDays(30));
        policy.setNotifiedOn(LocalDate.now().minusDays(20));
        healthService.savePolicy(policy, null);

        assertEquals(1, healthService.createCheckupPlan(workplace.getId(), 2026, "PERIODIC"));
        checkup = healthService.checkups(workplace.getId(), 2026, null).checkups().get(0).checkup();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private SysUser insertUser(String username, String role) {
        SysUser user = new SysUser();
        user.setUsername(username);
        user.setPassword("x");
        user.setRealName(username);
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

    private Authentication authenticate(SysUser user) {
        Authentication authentication = new UsernamePasswordAuthenticationToken(new LoginUser(user, List.of()),
                null, List.of(new SimpleGrantedAuthority("ROLE_" + user.getRole())));
        SecurityContextHolder.getContext().setAuthentication(authentication);
        return authentication;
    }

    private long notifications(String dedupeFragment) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM t_notification WHERE dedupe_key LIKE ?",
                Long.class, "%" + dedupeFragment + "%");
    }

    @Test
    void 本人が出した個人票は担当者だけが開けて採用できる() throws Exception {
        authenticate(workerUser);
        healthService.submitOwnCheckupDocument(checkup.getId(), new MockMultipartFile("file", "kenshin.pdf",
                "application/pdf", "%PDF-1.4\n%%EOF\n".getBytes(StandardCharsets.UTF_8)));

        // 割当の無い管理者とHRは開けない。
        for (String role : List.of("管理者", "HR")) {
            authenticate(insertUser("gap-unassigned-" + role.hashCode(), role));
            assertThrows(BusinessException.class,
                    () -> healthService.openSubmittedCheckupDocument(checkup.getId()), role);
        }

        authenticate(officer);
        try (var in = healthService.openSubmittedCheckupDocument(checkup.getId())) {
            assertEquals('%', in.read());
        }
        // 別の健診の番号では開けない。
        assertThrows(BusinessException.class, () -> healthService.openSubmittedCheckupDocument(999_999L));
        healthService.confirmSubmittedDocument(checkup.getId(), true);
        assertEquals("CONFIRMED", healthService.checkups(workplace.getId(), 2026, null)
                .checkups().get(0).checkup().getSubmittedStatus());
    }

    @Test
    void 差し戻し後の出し直しも担当者に通知される() {
        String key = "health-checkup-submitted:" + checkup.getId() + ":";
        authenticate(workerUser);
        healthService.submitOwnCheckupDocument(checkup.getId(), pdf());
        authenticate(officer);
        healthService.confirmSubmittedDocument(checkup.getId(), false);
        authenticate(workerUser);
        healthService.submitOwnCheckupDocument(checkup.getId(), pdf());
        assertEquals(2, notifications(key));
    }

    @Test
    void 希望ありで保存すると申出日が入り記録済みの日は上書きしない() {
        DoctorInterview input = new DoctorInterview();
        input.setWorkerId(checkup.getWorkerId());
        input.setRequestedFlag(1);
        DoctorInterview saved = healthService.saveInterview(input, null);
        assertEquals(LocalDate.now(), saved.getRequestedDate());

        jdbc.update("UPDATE t_doctor_interview SET requested_date = ? WHERE id = ?",
                LocalDate.now().minusDays(10), saved.getId());
        DoctorInterview again = new DoctorInterview();
        again.setId(saved.getId());
        again.setWorkerId(checkup.getWorkerId());
        again.setRequestedFlag(1);
        assertEquals(LocalDate.now().minusDays(10), healthService.saveInterview(again, null).getRequestedDate());
    }

    @Test
    void 実施済みは申し出られず日程確定は状態を戻さない() {
        DoctorInterview done = new DoctorInterview();
        done.setWorkerId(checkup.getWorkerId());
        done.setImplementedDate(LocalDate.now().minusDays(1));
        Long doneId = healthService.saveInterview(done, null).getId();
        DoctorInterview scheduled = new DoctorInterview();
        scheduled.setWorkerId(checkup.getWorkerId());
        scheduled.setScheduledAt(LocalDateTime.now().plusDays(3));
        Long scheduledId = healthService.saveInterview(scheduled, null).getId();

        authenticate(workerUser);
        assertThrows(BusinessException.class, () -> healthService.requestOwnInterview(doneId, null, null));
        DoctorInterview after = healthService.requestOwnInterview(scheduledId, null, null);
        assertEquals("SCHEDULED", after.getStatus());
        assertEquals(1, after.getRequestedFlag());
        assertEquals(LocalDate.now(), after.getRequestedDate());
    }

    private MockMultipartFile pdf() {
        return new MockMultipartFile("file", "kenshin.pdf", "application/pdf",
                "%PDF-1.4\n%%EOF\n".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void 制限の通知は内容が変わったときだけもう一度届く() {
        SysUser manager = insertUser("gap-manager", "マネージャー");
        String key = "health-restriction:" + checkup.getId() + ":" + manager.getId() + ":";
        healthService.shareRestriction(checkup.getId(), manager.getId(), "残業は月20時間まで");
        healthService.shareRestriction(checkup.getId(), manager.getId(), "残業は月20時間まで");
        assertEquals(1, notifications(key));
        healthService.shareRestriction(checkup.getId(), manager.getId(), "深夜の作業は不可");
        assertEquals(2, notifications(key));
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE dedupe_key LIKE ? AND link_url IS NOT NULL",
                Long.class, "%" + key + "%"));
    }

    @Test
    void 判定日に止まっていても過ぎた段は1回だけ届く() {
        String key = "health-checkup-due:" + checkup.getId() + ":";
        // 30日前の当日を逃して29日前になった。
        jdbc.update("UPDATE t_health_checkup SET due_date = ? WHERE id = ?",
                LocalDate.now().plusDays(29), checkup.getId());
        healthService.dispatchNotifications();
        healthService.dispatchNotifications();
        assertEquals(1, notifications(key));
        assertEquals(1, notifications(key + "30"));
        // 次の段に入れば1回。
        jdbc.update("UPDATE t_health_checkup SET due_date = ? WHERE id = ?",
                LocalDate.now().plusDays(3), checkup.getId());
        healthService.dispatchNotifications();
        healthService.dispatchNotifications();
        assertEquals(2, notifications(key));
        assertEquals(1, notifications(key + "7"));
    }

    @Test
    void 複数の段を過ぎていても1回だけ届く() {
        jdbc.update("UPDATE t_health_checkup SET due_date = ? WHERE id = ?",
                LocalDate.now().plusDays(2), checkup.getId());
        healthService.dispatchNotifications();
        assertEquals(1, notifications("health-checkup-due:" + checkup.getId() + ":"));
    }

    @Test
    void ストレスチェックの担当だけの人は事業場を取れるが対象者の管理は開けない() throws Exception {
        SysUser operator = insertUser("gap-operator", "営業");
        assign(operator.getId(), 8L);
        Authentication auth = authenticate(operator);
        mockMvc.perform(get("/api/stress-checks/workplaces").with(authentication(auth)))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/health-workers/foundation").with(authentication(auth)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/health-workers").with(authentication(auth)))
                .andExpect(status().isForbidden());
    }
}
