package com.ses.service.lifecycle;

import com.ses.common.exception.BusinessException;
import com.ses.dto.lifecycle.LifecycleTemplateDto;
import com.ses.dto.lifecycle.LifecycleTemplateTaskDto;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #344: 空白だけ（画面のtrimで空文字になる）のタスク名は、DTO検証でもサービス側のDAG検証でも
 * 400で拒否され、タスク名が空のタスク定義が保存されないこと。
 */
class LifecycleTemplateBlankTaskNameTest {

    private final LifecycleDagValidator dagValidator = new LifecycleDagValidator();
    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    private LifecycleTemplateTaskDto task(String taskName) {
        return LifecycleTemplateTaskDto.builder()
                .taskCode("STEP_1").taskName(taskName).assigneeRule("APPLICANT").build();
    }

    @Test
    void 空白だけのタスク名はDAG検証で400になる() {
        for (String blank : new String[]{null, "", "   ", "　"}) {
            BusinessException ex = org.junit.jupiter.api.Assertions.assertThrows(BusinessException.class,
                    () -> dagValidator.validateDtoDag(List.of(task(blank))));
            assertEquals(400, ex.getCode());
            assertEquals("error.lifecycle.blankTaskName", ex.getMessageKey());
        }
    }

    @Test
    void 通常のタスク名はDAG検証を通る() {
        dagValidator.validateDtoDag(List.of(task("貸与PC準備・手配")));
    }

    @Test
    void 空白だけのタスク名はDTO検証でも項目別エラーになる() {
        LifecycleTemplateDto dto = LifecycleTemplateDto.builder()
                .templateType("TRANSFER").name("所属異動テンプレート")
                .validFrom(LocalDate.now())
                .tasks(List.of(task("   ")))
                .build();
        assertTrue(validator.validate(dto).stream()
                .anyMatch(v -> "error.lifecycle.blankTaskName".equals(v.getMessage())));
    }
}
