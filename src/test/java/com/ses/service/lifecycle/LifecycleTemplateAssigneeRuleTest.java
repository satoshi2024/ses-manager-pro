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

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * #343: 担当ルールは既知の集合（APPLICANT / ROLE / SPECIFIC_USER / ORGANIZATION_MANAGER /
 * PRIMARY_SALES / ENGINEER_SELF）だけを保存でき、存在しないルール（FOO等）は400で1件も書かない。
 * 表記揺れは正規化し、未指定はAPPLICANTになる。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class LifecycleTemplateAssigneeRuleTest {

    @Autowired private LifecycleTemplateService templateService;
    @Autowired private LifecycleTemplateMapper templateMapper;
    @Autowired private SysUserMapper sysUserMapper;

    private SysUser hrUser;

    @BeforeEach
    void setUp() {
        hrUser = SysUser.builder()
                .tenantId("default")
                .username("lc_assignee_rule_hr_" + System.nanoTime())
                .password("pass")
                .realName("担当ルール人事")
                .role("HR")
                .status(1)
                .build();
        sysUserMapper.insert(hrUser);
    }

    private LifecycleTemplateDto template(String name, String assigneeRule) {
        return LifecycleTemplateDto.builder()
                .templateType("TRANSFER")
                .name(name)
                .validFrom(LocalDate.now())
                .tasks(List.of(LifecycleTemplateTaskDto.builder()
                        .taskCode("TRANSFER_STEP").taskName("異動手続き")
                        .assigneeRule(assigneeRule).sortOrder(10).build()))
                .build();
    }

    private long countByName(String name) {
        return templateMapper.selectCount(new LambdaQueryWrapper<LifecycleTemplate>()
                .eq(LifecycleTemplate::getName, name));
    }

    @Test
    void 存在しない担当ルールでは作成できず何も残らない() {
        String name = "担当ルール不正-" + System.nanoTime();
        BusinessException ex = assertThrows(BusinessException.class,
                () -> templateService.createTemplate(template(name, "FOO"), hrUser.getId()));
        assertEquals(400, ex.getCode());
        assertEquals("error.lifecycle.invalidAssigneeRule", ex.getMessageKey());
        assertEquals(0L, countByName(name));
    }

    @Test
    void 空白だけの担当ルールも拒否する() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> templateService.createTemplate(
                        template("担当ルール空白-" + System.nanoTime(), "   "), hrUser.getId()));
        assertEquals("error.lifecycle.invalidAssigneeRule", ex.getMessageKey());
    }

    @Test
    void 表記揺れは正規化し未指定は申請者になる() {
        LifecycleTemplateDto created = templateService.createTemplate(
                template("担当ルール正規化-" + System.nanoTime(), " role "), hrUser.getId());
        assertEquals("ROLE", created.getTasks().get(0).getAssigneeRule());

        LifecycleTemplateDto unspecified = templateService.createTemplate(
                template("担当ルール未指定-" + System.nanoTime(), null), hrUser.getId());
        assertEquals("APPLICANT", unspecified.getTasks().get(0).getAssigneeRule());
    }

    @Test
    void 存在しない担当ルールでは改定できず旧版も変わらない() {
        LifecycleTemplateDto created = templateService.createTemplate(
                template("担当ルール改定-" + System.nanoTime(), "APPLICANT"), hrUser.getId());

        BusinessException ex = assertThrows(BusinessException.class, () -> templateService.updateTemplate(
                created.getId(), template(created.getName(), "FOO"), hrUser.getId()));
        assertEquals(400, ex.getCode());
        assertEquals("error.lifecycle.invalidAssigneeRule", ex.getMessageKey());
        assertNull(templateMapper.selectById(created.getId()).getValidTo(), "旧版の有効期限を閉じないこと");
    }
}
