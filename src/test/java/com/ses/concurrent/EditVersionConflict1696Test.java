package com.ses.concurrent;

import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.controller.api.EmailTemplateApiController;
import com.ses.controller.api.EngineerCareerApiController;
import com.ses.controller.api.EngineerFollowupApiController;
import com.ses.controller.api.ProposalApiController;
import com.ses.controller.api.SkillTagApiController;
import com.ses.dto.mail.EmailTemplateSaveDto;
import com.ses.dto.skill.SkillTagSaveDto;
import com.ses.entity.EmailTemplate;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerCareer;
import com.ses.entity.EngineerFollowup;
import com.ses.entity.ExternalAccountSystem;
import com.ses.entity.LicensePlan;
import com.ses.entity.ProjectPosition;
import com.ses.entity.Proposal;
import com.ses.entity.SkillTag;
import com.ses.entity.SysUser;
import com.ses.entity.Task;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ProposalMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.EmailTemplateService;
import com.ses.service.EngineerCareerService;
import com.ses.service.EngineerFollowupService;
import com.ses.service.ExternalAccountService;
import com.ses.service.LicenseService;
import com.ses.service.RoleMenuService;
import com.ses.service.SkillTagService;
import com.ses.service.SysUserService;
import com.ses.service.TaskService;
import com.ses.service.staffing.PositionService;
import com.ses.test.EnableDefaultTenantTestContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * #1696: 版の確認が無かった編集で、後から保存した人が先の人の変更を黙って
 * 上書きしないこと。画面のある9か所のうち請求書件名・備考は
 * InvoiceServiceImplTest、画面未使用のBP支払階層はBpPaymentServiceImplTestで
 * 同じ形（版なし400・古い版409）を固定し、残りをここで実DB（H2）で確かめる。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
@EnableDefaultTenantTestContext
class EditVersionConflict1696Test {

    @Autowired private ProposalApiController proposalController;
    @Autowired private ProposalMapper proposalMapper;
    @Autowired private PositionService positionService;
    @Autowired private TaskService taskService;
    @Autowired private RoleMenuService roleMenuService;
    @Autowired private EmailTemplateApiController emailTemplateController;
    @Autowired private EmailTemplateService emailTemplateService;
    @Autowired private EngineerCareerApiController careerController;
    @Autowired private EngineerCareerService careerService;
    @Autowired private EngineerFollowupApiController followupController;
    @Autowired private EngineerFollowupService followupService;
    @Autowired private SysUserService sysUserService;
    @Autowired private SysUserMapper sysUserMapper;
    @Autowired private ExternalAccountService externalAccountService;
    @Autowired private LicenseService licenseService;
    @Autowired private SkillTagApiController skillTagController;
    @Autowired private SkillTagService skillTagService;
    @Autowired private EngineerMapper engineerMapper;
    @Autowired private JdbcTemplate jdbc;

    private long engineerId;
    private long projectId;

    @BeforeEach
    void setUp() {
        String suffix = String.valueOf(System.nanoTime());
        Engineer engineer = Engineer.builder().fullName("版テスト要員-" + suffix)
                .employmentType("正社員").status("Bench").tenantId("default").build();
        engineerMapper.insert(engineer);
        engineerId = engineer.getId();
        jdbc.update("INSERT INTO m_customer (company_name, legal_entity_id) VALUES (?, 1)",
                "版テスト顧客-" + suffix);
        long customerId = jdbc.queryForObject(
                "SELECT id FROM m_customer WHERE company_name = ?", Long.class, "版テスト顧客-" + suffix);
        jdbc.update("INSERT INTO t_project (project_name, customer_id, status) VALUES (?, ?, '募集中')",
                "版テスト案件-" + suffix, customerId);
        projectId = jdbc.queryForObject(
                "SELECT id FROM t_project WHERE project_name = ?", Long.class, "版テスト案件-" + suffix);
    }

    private static void assertCode(int code, Executable executable) {
        BusinessException e = assertThrows(BusinessException.class, executable);
        assertEquals(code, e.getCode(), e.getMessageKey());
    }

    @Test
    void 提案編集は古い版409版なし400で先の変更が残る() {
        Proposal proposal = new Proposal();
        proposal.setEngineerId(engineerId);
        proposal.setProjectId(projectId);
        proposal.setStatus("書類選考中");
        proposal.setMatchReason("最初");
        proposalMapper.insert(proposal);
        assertEquals(0, proposalMapper.selectById(proposal.getId()).getVersion());

        Proposal first = editProposal(proposal.getId(), 0, "先の人の変更");
        proposalController.update(proposal.getId(), first);

        assertCode(409, () -> proposalController.update(proposal.getId(),
                editProposal(proposal.getId(), 0, "後の人の上書き")));
        assertEquals("先の人の変更", proposalMapper.selectById(proposal.getId()).getMatchReason());

        Proposal noVersion = editProposal(proposal.getId(), null, "版なし");
        assertCode(400, () -> proposalController.update(proposal.getId(), noVersion));
        assertEquals("先の人の変更", proposalMapper.selectById(proposal.getId()).getMatchReason());
    }

    private Proposal editProposal(Long id, Integer version, String matchReason) {
        Proposal p = new Proposal();
        p.setId(id);
        p.setEngineerId(engineerId);
        p.setProjectId(projectId);
        p.setMatchReason(matchReason);
        p.setVersion(version);
        return p;
    }

    @Test
    void ポジション編集は古い版409版なし400で状態を書き戻さない() {
        ProjectPosition created = positionService.create(position("P1"));
        // 状態変更が先に入る（版が進む）。
        positionService.changeStatus(created.getId(), ProjectPosition.STATUS_CANDIDATE);

        ProjectPosition stale = position("P1");
        stale.setId(created.getId());
        stale.setRoleName("古い画面の変更");
        stale.setStatus(ProjectPosition.STATUS_RECRUITING);
        stale.setVersion(0);
        assertCode(409, () -> positionService.update(stale));

        ProjectPosition noVersion = position("P1");
        noVersion.setId(created.getId());
        assertCode(400, () -> positionService.update(noVersion));

        // 今の版でも、編集payloadのstatusは書かれない。
        ProjectPosition current = positionService.get(created.getId());
        ProjectPosition edit = position("P1");
        edit.setId(created.getId());
        edit.setRoleName("新しい役割");
        edit.setStatus(ProjectPosition.STATUS_RECRUITING);
        edit.setVersion(current.getVersion());
        ProjectPosition updated = positionService.update(edit);
        assertEquals("新しい役割", updated.getRoleName());
        assertEquals(ProjectPosition.STATUS_CANDIDATE, updated.getStatus(),
                "編集と状態変更が重なっても状態が元に戻らない");
    }

    private ProjectPosition position(String no) {
        ProjectPosition p = new ProjectPosition();
        p.setProjectId(projectId);
        p.setPositionNo(no);
        p.setRoleName("開発");
        p.setRequiredCount(1);
        p.setAllocationPercent(new BigDecimal("100"));
        p.setStartDate(LocalDate.of(2026, 8, 1));
        return p;
    }

    @Test
    void タスク詳細は古い版409版なし400で先の変更が残る() {
        Task task = new Task();
        task.setTitle("最初の件名");
        task.setAssigneeUserId(1L);
        Task created = taskService.createTask(task, 1L);
        int version = taskService.getById(created.getId()).getVersion();

        taskService.updateTaskDetails(created.getId(), "先の人の件名", null, null, null, null, null,
                version, 1L);
        assertCode(409, () -> taskService.updateTaskDetails(created.getId(), "後の人の件名", null,
                null, null, null, null, version, 1L));
        assertEquals("先の人の件名", taskService.getById(created.getId()).getTitle());
        assertCode(400, () -> taskService.updateTaskDetails(created.getId(), "版なし", null,
                null, null, null, null, null, 1L));
    }

    @Test
    void ロールメニューは開いた時の一覧と違えば409一覧なし400() {
        List<Long> menuIds = jdbc.queryForList(
                "SELECT id FROM m_menu ORDER BY id LIMIT 3", Long.class);
        List<Long> current = jdbc.queryForList(
                "SELECT menu_id FROM t_role_menu WHERE role = 'HR'", Long.class);

        roleMenuService.replaceMenus("HR", menuIds, current);
        assertEquals(new TreeSet<>(menuIds), new TreeSet<>(jdbc.queryForList(
                "SELECT menu_id FROM t_role_menu WHERE role = 'HR'", Long.class)));

        // 古い画面（置換前の一覧）からの保存は409で、先の置換が残る。
        assertCode(409, () -> roleMenuService.replaceMenus("HR", List.of(menuIds.get(0)), current));
        assertEquals(new TreeSet<>(menuIds), new TreeSet<>(jdbc.queryForList(
                "SELECT menu_id FROM t_role_menu WHERE role = 'HR'", Long.class)));
        assertCode(400, () -> roleMenuService.replaceMenus("HR", menuIds, null));
    }

    @Test
    void メール雛形は古い版409版なし400で先の変更が残る() {
        EmailTemplate template = new EmailTemplate();
        template.setTemplateName("版テスト雛形-" + System.nanoTime());
        template.setSubjectTemplate("最初の件名");
        template.setBodyTemplate("本文");
        template.setTemplateType("その他");
        emailTemplateService.save(template);
        int version = emailTemplateService.getById(template.getId()).getVersion();

        emailTemplateController.updateTemplate(template.getId(), templateDto("先の人の件名", version));
        assertCode(409, () -> emailTemplateController.updateTemplate(template.getId(),
                templateDto("後の人の件名", version)));
        assertEquals("先の人の件名",
                emailTemplateService.getById(template.getId()).getSubjectTemplate());
        assertCode(400, () -> emailTemplateController.updateTemplate(template.getId(),
                templateDto("版なし", null)));
    }

    private EmailTemplateSaveDto templateDto(String subject, Integer version) {
        EmailTemplateSaveDto dto = new EmailTemplateSaveDto();
        dto.setTemplateName("版テスト雛形");
        dto.setSubjectTemplate(subject);
        dto.setBodyTemplate("本文");
        dto.setTemplateType("その他");
        dto.setVersion(version);
        return dto;
    }

    @Test
    void 職務経歴は古い版409版なし400で先の変更が残る() {
        EngineerCareer career = new EngineerCareer();
        career.setEngineerId(engineerId);
        career.setPeriodFrom(LocalDate.of(2024, 4, 1));
        career.setProjectName("最初の案件");
        careerService.save(career);
        int version = careerService.getById(career.getId()).getVersion();

        careerController.update(engineerId, career.getId(), careerDto("先の人の案件", version));
        assertCode(409, () -> careerController.update(engineerId, career.getId(),
                careerDto("後の人の案件", version)));
        assertEquals("先の人の案件", careerService.getById(career.getId()).getProjectName());
        assertCode(400, () -> careerController.update(engineerId, career.getId(),
                careerDto("版なし", null)));
    }

    private EngineerCareer careerDto(String projectName, Integer version) {
        EngineerCareer career = new EngineerCareer();
        career.setPeriodFrom(LocalDate.of(2024, 4, 1));
        career.setProjectName(projectName);
        career.setVersion(version);
        return career;
    }

    @Test
    void フォロー記録は古い版409版なし400で先の変更が残る() {
        EngineerFollowup followup = new EngineerFollowup();
        followup.setEngineerId(engineerId);
        followup.setFollowupType("面談");
        followup.setFollowupDate(LocalDate.now().minusDays(1));
        followup.setTopic("最初の話題");
        followupService.save(followup);
        int version = followupService.getById(followup.getId()).getVersion();

        followupController.update(engineerId, followup.getId(), followupDto("先の人の話題", version));
        assertCode(409, () -> followupController.update(engineerId, followup.getId(),
                followupDto("後の人の話題", version)));
        assertEquals("先の人の話題", followupService.getById(followup.getId()).getTopic());
        assertCode(400, () -> followupController.update(engineerId, followup.getId(),
                followupDto("版なし", null)));
    }

    private EngineerFollowup followupDto(String topic, Integer version) {
        EngineerFollowup followup = new EngineerFollowup();
        followup.setFollowupType("面談");
        followup.setFollowupDate(LocalDate.now().minusDays(1));
        followup.setTopic(topic);
        followup.setVersion(version);
        return followup;
    }

    @Test
    void 利用者の氏名メールは古い版409版なし400で先の変更が残る() {
        SysUser operator = insertUser("管理者", "版テスト管理者");
        SysUser target = insertUser("営業", "最初の氏名");
        Authentication authentication = authenticate(operator);
        int version = sysUserMapper.selectById(target.getId()).getVersion();

        sysUserService.updateUser(target.getId(), userEdit("先の人の氏名", "first@example.com", version),
                authentication);
        assertCode(409, () -> sysUserService.updateUser(target.getId(),
                userEdit("後の人の氏名", "second@example.com", version), authentication));
        SysUser saved = sysUserMapper.selectById(target.getId());
        assertEquals("先の人の氏名", saved.getRealName());
        assertEquals("first@example.com", saved.getEmail());
        assertCode(400, () -> sysUserService.updateUser(target.getId(),
                userEdit("版なし", "none@example.com", null), authentication));
    }

    private SysUser insertUser(String role, String realName) {
        SysUser user = SysUser.builder()
                .username("ver1696-" + System.nanoTime())
                .password("x").realName(realName).role(role).status(1).tenantId("default")
                .build();
        sysUserMapper.insert(user);
        return user;
    }

    private SysUser userEdit(String realName, String email, Integer version) {
        SysUser user = new SysUser();
        user.setRealName(realName);
        user.setEmail(email);
        user.setVersion(version);
        return user;
    }

    private Authentication authenticate(SysUser user) {
        var authorities = List.of(new SimpleGrantedAuthority("ROLE_" + user.getRole()));
        LoginUser principal = new LoginUser(user, authorities, "default");
        Authentication authentication =
                new UsernamePasswordAuthenticationToken(principal, null, authorities);
        SecurityContextHolder.getContext().setAuthentication(authentication);
        return authentication;
    }

    @Test
    void 外部システムマスタは古い版409版なし400で先の変更が残る() {
        ExternalAccountSystem created = externalAccountService.saveSystem(
                ExternalAccountSystem.builder()
                        .systemCode("VER1696-" + System.nanoTime())
                        .systemName("最初の名称").systemType("SAAS_MAIL").isActive(1).build());
        int version = created.getVersion() == null ? 0 : created.getVersion();

        externalAccountService.saveSystem(systemEdit(created.getId(), "先の人の名称", version));
        assertCode(409, () -> externalAccountService.saveSystem(
                systemEdit(created.getId(), "後の人の名称", version)));
        assertCode(400, () -> externalAccountService.saveSystem(
                systemEdit(created.getId(), "版なし", null)));
    }

    private ExternalAccountSystem systemEdit(Long id, String name, Integer version) {
        ExternalAccountSystem system = new ExternalAccountSystem();
        system.setId(id);
        system.setSystemName(name);
        system.setVersion(version);
        return system;
    }

    @Test
    void ライセンスプランは古い版409版なし400で先の変更が残る() {
        LicensePlan created = licenseService.savePlan(LicensePlan.builder()
                .planCode("VER1696-" + System.nanoTime()).planName("最初のプラン")
                .seatLimit(5).status("ACTIVE").build(), 1L);
        int version = created.getVersion();

        licenseService.savePlan(planEdit(created, "先の人のプラン", version), 1L);
        assertCode(409, () -> licenseService.savePlan(planEdit(created, "後の人のプラン", version), 1L));
        assertCode(400, () -> licenseService.savePlan(planEdit(created, "版なし", null), 1L));
        assertEquals("先の人のプラン", licenseService.getById(created.getId()).getPlanName());
    }

    private LicensePlan planEdit(LicensePlan created, String name, Integer version) {
        LicensePlan plan = LicensePlan.builder().planCode(created.getPlanCode())
                .planName(name).seatLimit(5).status("ACTIVE").version(version).build();
        plan.setId(created.getId());
        return plan;
    }

    @Test
    void スキルタグは古い版409版なし400で先の変更が残る() {
        SkillTag tag = new SkillTag();
        tag.setSkillName("版テストスキル-" + System.nanoTime());
        tag.setCategory("言語");
        skillTagService.save(tag);
        int version = skillTagService.getById(tag.getId()).getVersion();

        skillTagController.update(tag.getId(), skillDto("先の人のスキル", version));
        assertCode(409, () -> skillTagController.update(tag.getId(), skillDto("後の人のスキル", version)));
        assertEquals("先の人のスキル", skillTagService.getById(tag.getId()).getSkillName());
        assertCode(400, () -> skillTagController.update(tag.getId(), skillDto("版なし", null)));
    }

    private SkillTagSaveDto skillDto(String name, Integer version) {
        SkillTagSaveDto dto = new SkillTagSaveDto();
        dto.setSkillName(name);
        dto.setCategory("言語");
        dto.setVersion(version);
        return dto;
    }
}
