package com.ses.service.lifecycle;

import com.ses.dto.lifecycle.LifecycleTemplateDto;
import com.ses.dto.lifecycle.LifecycleTemplateTaskDto;
import com.ses.entity.SysUser;
import com.ses.mapper.SysUserMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * #342: 期限（日）は基準日からの相対日数で、負の値（基準日より前、例: -3=3日前）を
 * 新規作成でも既存テンプレートの改定でも保存できること。画面の入力欄に min="0" が無いことも確かめる。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class LifecycleTemplateNegativeDueDaysTest {

    @Autowired private LifecycleTemplateService templateService;
    @Autowired private SysUserMapper sysUserMapper;

    private SysUser hrUser;

    @BeforeEach
    void setUp() {
        hrUser = SysUser.builder()
                .tenantId("default")
                .username("lc_negative_due_hr_" + System.nanoTime())
                .password("pass")
                .realName("負期限人事")
                .role("HR")
                .status(1)
                .build();
        sysUserMapper.insert(hrUser);
    }

    private LifecycleTemplateDto template(String name) {
        return LifecycleTemplateDto.builder()
                .templateType("JOIN")
                .name(name)
                .validFrom(LocalDate.now())
                .tasks(List.of(
                        LifecycleTemplateTaskDto.builder()
                                .taskCode("PC_PREPARE").taskName("貸与PC準備・手配")
                                .relativeDueDays(-3).assigneeRule("APPLICANT").sortOrder(10).build(),
                        LifecycleTemplateTaskDto.builder()
                                .taskCode("ACCOUNT_ISSUE").taskName("社内アカウント発行")
                                .relativeDueDays(-1).assigneeRule("APPLICANT").sortOrder(20).build()))
                .build();
    }

    @Test
    void 負の期限で新規作成でき改定でもそのまま保存できる() {
        LifecycleTemplateDto created = templateService.createTemplate(
                template("負期限テンプレート-" + System.nanoTime()), hrUser.getId());
        assertEquals(List.of(-3, -1),
                created.getTasks().stream().map(LifecycleTemplateTaskDto::getRelativeDueDays).toList());

        LifecycleTemplateDto revised = templateService.updateTemplate(
                created.getId(), template(created.getName()), hrUser.getId());
        assertEquals(List.of(-3, -1),
                revised.getTasks().stream().map(LifecycleTemplateTaskDto::getRelativeDueDays).toList(),
                "既存の負の期限を持つテンプレートを改定しても期限が変わらないこと");
    }

    @Test
    void 期限欄に0以上の入力制限が無い() throws IOException {
        String js = Files.readString(
                Path.of("src/main/resources/static/js/modules/lifecycle.js"), StandardCharsets.UTF_8);
        String dueDaysInput = js.lines()
                .filter(line -> line.contains("task-due-days") && line.contains("<input"))
                .findFirst().orElseThrow();
        assertFalse(dueDaysInput.contains("min=\"0\""), "負の期限を入力できること: " + dueDaysInput);
    }
}
