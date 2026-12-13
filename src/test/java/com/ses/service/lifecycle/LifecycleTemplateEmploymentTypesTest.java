package com.ses.service.lifecycle;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.dto.lifecycle.LifecycleTemplateDto;
import com.ses.dto.lifecycle.LifecycleTemplateTaskDto;
import com.ses.entity.LifecycleTemplate;
import com.ses.entity.SysUser;
import com.ses.mapper.LifecycleTemplateMapper;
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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #352: タスク定義の対象雇用形態（正社員・契約社員・BP）を設定でき、改定でも失われないこと。
 * 未指定は全形態（null）、未知の値は400で1件も書かない。画面が選択欄を持ち保存時に送ることも確かめる。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class LifecycleTemplateEmploymentTypesTest {

    @Autowired private LifecycleTemplateService templateService;
    @Autowired private LifecycleTemplateMapper templateMapper;
    @Autowired private SysUserMapper sysUserMapper;

    private SysUser hrUser;

    @BeforeEach
    void setUp() {
        hrUser = SysUser.builder()
                .tenantId("default")
                .username("lc_employment_types_hr_" + System.nanoTime())
                .password("pass")
                .realName("対象雇用形態人事")
                .role("HR")
                .status(1)
                .build();
        sysUserMapper.insert(hrUser);
    }

    private LifecycleTemplateDto template(String name, String targetEmploymentTypes) {
        return LifecycleTemplateDto.builder()
                .templateType("JOIN")
                .name(name)
                .validFrom(LocalDate.now())
                .tasks(List.of(LifecycleTemplateTaskDto.builder()
                        .taskCode("JOIN_STEP").taskName("入社手続き")
                        .assigneeRule("APPLICANT")
                        .targetEmploymentTypes(targetEmploymentTypes)
                        .sortOrder(10).build()))
                .build();
    }

    @Test
    void 対象雇用形態を設定でき改定でも消えない() {
        LifecycleTemplateDto created = templateService.createTemplate(
                template("対象雇用形態-" + System.nanoTime(), "BP, 正社員"), hrUser.getId());
        assertEquals("正社員,BP", created.getTasks().get(0).getTargetEmploymentTypes(),
                "重複なく正規の並び順で保存されること");

        // 画面の改定は既存値を選択欄へ戻して送り返す。その値で改定しても設定が残ること
        LifecycleTemplateDto revised = templateService.updateTemplate(created.getId(),
                template(created.getName(), created.getTasks().get(0).getTargetEmploymentTypes()),
                hrUser.getId());
        assertEquals("正社員,BP", revised.getTasks().get(0).getTargetEmploymentTypes());
    }

    @Test
    void 未指定は全形態として保存される() {
        LifecycleTemplateDto created = templateService.createTemplate(
                template("対象雇用形態未指定-" + System.nanoTime(), "  "), hrUser.getId());
        assertNull(created.getTasks().get(0).getTargetEmploymentTypes());
    }

    @Test
    void 未知の雇用形態では作成できず何も残らない() {
        String name = "対象雇用形態不正-" + System.nanoTime();
        BusinessException ex = assertThrows(BusinessException.class,
                () -> templateService.createTemplate(template(name, "派遣社員"), hrUser.getId()));
        assertEquals(400, ex.getCode());
        assertEquals("error.lifecycle.invalidTargetEmploymentType", ex.getMessageKey());
        assertEquals(0L, templateMapper.selectCount(new LambdaQueryWrapper<LifecycleTemplate>()
                .eq(LifecycleTemplate::getName, name)));
    }

    @Test
    void 画面に対象雇用形態の選択欄があり保存時に送る() throws IOException {
        String js = Files.readString(
                Path.of("src/main/resources/static/js/modules/lifecycle.js"), StandardCharsets.UTF_8);
        assertTrue(js.contains("task-target-employment-types"), "選択欄の入れ物があること");
        assertTrue(js.contains("addTargetEmploymentTypeOptions(row, task.targetEmploymentTypes)"),
                "改定時に既存値を選択欄へ戻すこと");
        assertTrue(js.contains("targetEmploymentTypes: Array.from(row.querySelectorAll('.task-employment-type:checked'))"),
                "保存時に選択値を送ること");
    }
}
