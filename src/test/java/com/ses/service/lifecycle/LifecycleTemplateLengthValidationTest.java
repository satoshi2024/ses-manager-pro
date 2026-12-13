package com.ses.service.lifecycle;

import com.ses.dto.lifecycle.LifecycleTemplateDto;
import com.ses.dto.lifecycle.LifecycleTemplateTaskDto;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #341: テンプレート名・担当ルール等がDB列長を超えたら、500ではなく項目別の入力エラー（400）になるよう、
 * DTOの長さ検証（タスク定義への入れ子検証を含む）を確かめる。
 */
class LifecycleTemplateLengthValidationTest {

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    private LifecycleTemplateDto template(LifecycleTemplateTaskDto task) {
        return LifecycleTemplateDto.builder()
                .templateType("TRANSFER")
                .name("所属異動テンプレート")
                .validFrom(LocalDate.now())
                .tasks(List.of(task))
                .build();
    }

    private LifecycleTemplateTaskDto task() {
        return LifecycleTemplateTaskDto.builder()
                .taskCode("TRANSFER_STEP")
                .taskName("異動手続き")
                .assigneeRule("APPLICANT")
                .build();
    }

    private Set<String> messages(LifecycleTemplateDto dto) {
        return validator.validate(dto).stream()
                .map(ConstraintViolation::getMessage)
                .collect(Collectors.toSet());
    }

    @Test
    void 上限以内のテンプレートは検証を通る() {
        LifecycleTemplateDto dto = template(task());
        dto.setName("あ".repeat(100));
        dto.getTasks().get(0).setAssigneeRule("A".repeat(30));
        assertTrue(validator.validate(dto).isEmpty());
    }

    @Test
    void テンプレート名101文字は項目別エラーになる() {
        LifecycleTemplateDto dto = template(task());
        dto.setName("あ".repeat(101));
        assertEquals(Set.of("error.lifecycle.validation.templateNameTooLong"), messages(dto));
    }

    @Test
    void 担当ルール31文字は入れ子検証で項目別エラーになる() {
        LifecycleTemplateTaskDto task = task();
        task.setAssigneeRule("APPLICANT_RULE_THAT_IS_TOO_LONG_X");
        assertEquals(Set.of("error.lifecycle.validation.assigneeRuleTooLong"), messages(template(task)));
    }

    @Test
    void タスク定義の各列長超過は項目別エラーになる() {
        LifecycleTemplateTaskDto task = task();
        task.setTaskCode("C".repeat(51));
        task.setTaskName("あ".repeat(101));
        task.setAssigneeRuleValue("V".repeat(101));
        task.setEvidenceType("E".repeat(31));
        task.setTargetEmploymentTypes("あ".repeat(101));
        task.setPredecessorTaskCodes(List.of("P".repeat(51)));
        assertEquals(Set.of(
                "error.lifecycle.validation.taskCodeTooLong",
                "error.lifecycle.validation.taskNameTooLong",
                "error.lifecycle.validation.assigneeRuleValueTooLong",
                "error.lifecycle.validation.evidenceTypeTooLong",
                "error.lifecycle.validation.targetEmploymentTypesTooLong",
                "error.lifecycle.validation.predecessorTaskCodeTooLong"), messages(template(task)));
    }

    @Test
    void 種別とステータスの列長超過も項目別エラーになる() {
        LifecycleTemplateDto dto = template(task());
        dto.setTemplateType("T".repeat(31));
        dto.setStatus("S".repeat(21));
        assertEquals(Set.of(
                "error.lifecycle.validation.templateTypeTooLong",
                "error.lifecycle.validation.templateStatusTooLong"), messages(dto));
    }
}
