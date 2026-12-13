package com.ses.service.lifecycle.impl;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.dto.lifecycle.CompleteLifecycleTaskCommand;
import com.ses.dto.lifecycle.CreateLifecycleCaseCommand;
import com.ses.dto.lifecycle.LifecycleCaseDto;
import com.ses.dto.lifecycle.LifecycleEventDto;
import com.ses.dto.lifecycle.LifecycleTemplateDto;
import com.ses.dto.lifecycle.LifecycleTemplateTaskDto;
import com.ses.entity.Engineer;
import com.ses.entity.LifecycleEvent;
import com.ses.entity.LifecycleTask;
import com.ses.entity.LifecycleTemplateTask;
import com.ses.entity.SysUser;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.LifecycleEventMapper;
import com.ses.mapper.LifecycleTaskMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.approval.ApprovalSnapshot;
import com.ses.service.lifecycle.LifecycleCaseService;
import com.ses.service.lifecycle.LifecycleDagValidator;
import com.ses.service.lifecycle.LifecycleEventDetailsJson;
import com.ses.service.lifecycle.LifecycleTaskService;
import com.ses.service.lifecycle.LifecycleTemplateService;
import com.ses.test.TenantTestSecurity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * PR #353 review（ライフサイクル）: 担当変更イベントの「null」/生ID表示、detailsJson の escape、
 * legacy定義の防御、前提タスク重複、期限・説明・ステータス検証、是正完了期限検証の回帰テスト。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class LifecycleReviewFixesTest {

    @Autowired private LifecycleTemplateService templateService;
    @Autowired private LifecycleCaseService caseService;
    @Autowired private LifecycleTaskService taskService;
    @Autowired private EngineerMapper engineerMapper;
    @Autowired private SysUserMapper sysUserMapper;
    @Autowired private LifecycleTaskMapper taskMapper;
    @Autowired private LifecycleEventMapper eventMapper;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private SysUser adminUser;
    private SysUser hrUser;
    private Engineer engineer;
    private long suffix;

    @BeforeEach
    void setUp() {
        TenantTestSecurity.bindAs("default", "管理者");
        suffix = System.nanoTime();
        adminUser = user("admin_rf_" + suffix, "管理者一郎", "管理者");
        hrUser = user("hr_rf_" + suffix, "人事花子", "HR");
        engineer = Engineer.builder().tenantId("default").legalEntityId(1L)
                .fullName("要員三郎-" + suffix).status("稼動中").employmentType("正社員").build();
        engineerMapper.insert(engineer);
    }

    @AfterEach
    void clearTenant() {
        TenantTestSecurity.clear();
    }

    private SysUser user(String username, String realName, String role) {
        SysUser user = SysUser.builder().tenantId("default").username(username)
                .password("pass").realName(realName).role(role).status(1).build();
        sysUserMapper.insert(user);
        return user;
    }

    private LifecycleTemplateDto template(String name, LifecycleTemplateTaskDto... tasks) {
        return LifecycleTemplateDto.builder().templateType("TRANSFER").name(name)
                .validFrom(LocalDate.now().minusDays(1)).tasks(List.of(tasks)).build();
    }

    private LifecycleTemplateTaskDto task(String code, String name) {
        return LifecycleTemplateTaskDto.builder().taskCode(code).taskName(name)
                .assigneeRule("APPLICANT").sortOrder(10).build();
    }

    @Test
    void detailsJsonは改行バックスラッシュ引用符を含んでも正しいJSONになる() throws Exception {
        String nasty = "1行目\n2行目\\パス\"引用\"\t制御";
        String json = LifecycleEventDetailsJson.of("reason", nasty);
        assertEquals(nasty, objectMapper.readTree(json).get("reason").asText());
    }

    @Test
    void legacy定義の空白タスク名と重複コードは依存が無くても拒否される() {
        LifecycleDagValidator validator = new LifecycleDagValidator();
        BusinessException blank = assertThrows(BusinessException.class, () -> validator.validateTemplateDag(
                List.of(LifecycleTemplateTask.builder().taskCode("A").taskName("　").build()), List.of()));
        assertEquals("error.lifecycle.blankTaskName", blank.getMessageKey());
        BusinessException dup = assertThrows(BusinessException.class, () -> validator.validateTemplateDag(
                List.of(LifecycleTemplateTask.builder().taskCode("A").taskName("甲").build(),
                        LifecycleTemplateTask.builder().taskCode("A").taskName("乙").build()), List.of()));
        assertEquals("error.lifecycle.duplicateTaskCode", dup.getMessageKey());
    }

    @Test
    void 対象雇用形態はtrimして比べ未設定要員には制限付きを展開せず未知値と空tokenは読み飛ばす() {
        assertTrue(LifecycleCaseServiceImpl.isTargetEmploymentMatch(" 正社員 , BP ", " 正社員 "));
        assertTrue(LifecycleCaseServiceImpl.isTargetEmploymentMatch(null, null));
        // 要員の雇用形態が未設定（=未知）なら制限付きタスクは展開しない（安全側）。
        assertEquals(false, LifecycleCaseServiceImpl.isTargetEmploymentMatch("BP", null));
        assertEquals(false, LifecycleCaseServiceImpl.isTargetEmploymentMatch("BP", " "));
        // 起票時は未知値・空tokenで400にせず読み飛ばす（厳密な検証はテンプレート保存時）。
        // 末尾カンマの空tokenがあっても既知値で判定できる。
        assertTrue(LifecycleCaseServiceImpl.isTargetEmploymentMatch("正社員,", "正社員"));
        assertEquals(false, LifecycleCaseServiceImpl.isTargetEmploymentMatch("正社員,", "BP"));
        // 未知値と既知値が混ざる場合は既知値だけで判定する。
        assertTrue(LifecycleCaseServiceImpl.isTargetEmploymentMatch("派遣社員,正社員", "正社員"));
        assertEquals(false, LifecycleCaseServiceImpl.isTargetEmploymentMatch("派遣社員,正社員", "派遣社員"));
        // 未知値だけの制限は誰にも展開しない（全員へ倒さない）。
        assertEquals(false, LifecycleCaseServiceImpl.isTargetEmploymentMatch("派遣社員", "正社員"));
        assertEquals(false, LifecycleCaseServiceImpl.isTargetEmploymentMatch("派遣社員", null));
        // 空tokenだけは未指定と同じく全形態。
        assertTrue(LifecycleCaseServiceImpl.isTargetEmploymentMatch(",", "BP"));
        assertTrue(LifecycleCaseServiceImpl.isTargetEmploymentMatch(" , ", null));
    }

    @Test
    void 是正完了期限は形式と過去日を検証する() {
        LifecycleExceptionApprovalAdapter adapter =
                new LifecycleExceptionApprovalAdapter(null, null, null, null, null, null, null);
        for (String invalid : new String[]{"2026/12/31", "not-a-date", "2026-02-30",
                LocalDate.now().minusDays(1).toString()}) {
            ApprovalSnapshot snapshot = new ApprovalSnapshot(0L, BigDecimal.ZERO, null,
                    Map.of("reason", "理由", "riskOwner", "HR", "remedyDeadline", invalid), Map.of());
            BusinessException ex = assertThrows(BusinessException.class,
                    () -> adapter.validateBeforeRequest(snapshot), invalid);
            assertEquals(400, ex.getCode());
        }
        ApprovalSnapshot ok = new ApprovalSnapshot(0L, BigDecimal.ZERO, null,
                Map.of("reason", "理由", "riskOwner", "HR",
                        "remedyDeadline", LocalDate.now().toString()), Map.of());
        adapter.validateBeforeRequest(ok);
    }

    @Test
    void 前提タスクの重複指定は500にならず1件に寄る() {
        LifecycleTemplateTaskDto second = task("STEP_2", "後続");
        second.setSortOrder(20);
        second.setPredecessorTaskCodes(List.of("STEP_1", "STEP_1"));
        LifecycleTemplateDto created = templateService.createTemplate(
                template("重複前提-" + suffix, task("STEP_1", "先行"), second), adminUser.getId());
        assertEquals(List.of("STEP_1"), created.getTasks().get(1).getPredecessorTaskCodes());
    }

    @Test
    void 期限範囲と説明長と作成時ステータスを検証する() {
        LifecycleTemplateTaskDto due = task("STEP_1", "先行");
        due.setRelativeDueDays(366);
        assertEquals(400, assertThrows(BusinessException.class, () -> templateService.createTemplate(
                template("期限超過-" + suffix, due), adminUser.getId())).getCode());
        due.setRelativeDueDays(-366);
        assertEquals(400, assertThrows(BusinessException.class, () -> templateService.createTemplate(
                template("期限超過負-" + suffix, due), adminUser.getId())).getCode());

        LifecycleTemplateTaskDto desc = task("STEP_1", "先行");
        desc.setDescription("あ".repeat(2001));
        assertEquals(400, assertThrows(BusinessException.class, () -> templateService.createTemplate(
                template("説明超過-" + suffix, desc), adminUser.getId())).getCode());

        LifecycleTemplateDto tplDesc = template("テンプレ説明超過-" + suffix, task("STEP_1", "先行"));
        tplDesc.setDescription("あ".repeat(2001));
        assertEquals(400, assertThrows(BusinessException.class,
                () -> templateService.createTemplate(tplDesc, adminUser.getId())).getCode());

        LifecycleTemplateDto badStatus = template("不正ステータス-" + suffix, task("STEP_1", "先行"));
        badStatus.setStatus("ENABLED");
        BusinessException ex = assertThrows(BusinessException.class,
                () -> templateService.createTemplate(badStatus, adminUser.getId()));
        assertEquals("error.lifecycle.invalidTemplateStatus", ex.getMessageKey());

        LifecycleTemplateDto inactive = template("無効作成-" + suffix, task("STEP_1", "先行"));
        inactive.setStatus(" inactive ");
        assertEquals("INACTIVE", templateService.createTemplate(inactive, adminUser.getId()).getStatus());
    }

    @Test
    void 旧担当未割当の担当変更はマイナス表示で詳細JSONも壊れない() throws Exception {
        LifecycleTemplateTaskDto only = task("STEP_1", "異動手続き");
        only.setEvidenceType("COMMENT");
        LifecycleTemplateDto created = templateService.createTemplate(
                template("担当変更-" + suffix, only), adminUser.getId());
        LifecycleCaseDto caseDto = caseService.createCase(adminUser.getId(),
                CreateLifecycleCaseCommand.builder().engineerId(engineer.getId())
                        .lifecycleType("TRANSFER").templateId(created.getId())
                        .anchorDate(LocalDate.now()).build());
        Long taskId = caseDto.getTasks().get(0).getId();

        // 旧担当を未割当（legacy状態）にし、理由に改行・バックスラッシュ・引用符を含めて担当変更する
        taskMapper.update(null, new LambdaUpdateWrapper<LifecycleTask>()
                .eq(LifecycleTask::getId, taskId)
                .set(LifecycleTask::getAssigneeUserId, null)
                .set(LifecycleTask::getEvidenceType, " comment "));
        String reason = "交代\n理由\\パス\"引用\"";
        taskService.reassignTask(taskId, hrUser.getId(), adminUser.getId(), reason);

        LifecycleEvent stored = eventMapper.selectByCaseIdAndTenant(caseDto.getId(), "default").stream()
                .filter(e -> "TASK_REASSIGNED".equals(e.getEventType())).findFirst().orElseThrow();
        assertEquals("-", stored.getBeforeState(), "文字列 null ではなく - で保存されること");
        assertEquals(reason, objectMapper.readTree(stored.getDetailsJson()).get("reason").asText());

        LifecycleEventDto event = caseService.getCaseDetail(caseDto.getId(), adminUser).getEvents().stream()
                .filter(e -> "TASK_REASSIGNED".equals(e.getEventType())).findFirst().orElseThrow();
        assertEquals("-", event.getBeforeStateLabel());
        assertEquals("人事花子", event.getAfterStateLabel());
        assertNull(event.getBeforeState(), "生IDをDTOへ出さないこと");
        assertNull(event.getAfterState(), "生IDをDTOへ出さないこと");

        // legacyの小文字・空白付き COMMENT でも証跡コメント必須がすり抜けない
        CompleteLifecycleTaskCommand blank = new CompleteLifecycleTaskCommand();
        blank.setCompletionComment(" ");
        BusinessException ex = assertThrows(BusinessException.class,
                () -> taskService.completeTask(taskId, hrUser.getId(), blank));
        assertEquals("error.lifecycle.evidenceCommentRequired", ex.getMessageKey());

        String comment = "完了\n確認\\済\"引用\"";
        CompleteLifecycleTaskCommand cmd = new CompleteLifecycleTaskCommand();
        cmd.setCompletionComment(comment);
        taskService.completeTask(taskId, hrUser.getId(), cmd);
        LifecycleEvent completed = eventMapper.selectByCaseIdAndTenant(caseDto.getId(), "default").stream()
                .filter(e -> "TASK_COMPLETED".equals(e.getEventType())).findFirst().orElseThrow();
        assertEquals(comment, objectMapper.readTree(completed.getDetailsJson()).get("comment").asText());
    }
}
