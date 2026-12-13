package com.ses.dto.lifecycle;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * テンプレートタスク定義DTO。
 * 文字数上限はDB列長（V109: task_code VARCHAR(50)、task_name VARCHAR(100)、
 * assignee_rule VARCHAR(30)、assignee_rule_value VARCHAR(100)、evidence_type VARCHAR(30)、
 * target_employment_types VARCHAR(100)、依存関係のタスクコード VARCHAR(50)）に合わせ、
 * 超過を500ではなく項目別の400入力エラーにする（#341）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LifecycleTemplateTaskDto {

    private Long id;
    private Long templateId;

    @Size(max = 50, message = "error.lifecycle.validation.taskCodeTooLong")
    private String taskCode;
    @Size(max = 100, message = "error.lifecycle.validation.taskNameTooLong")
    @NotBlank(message = "error.lifecycle.blankTaskName")
    private String taskName;

    @Size(max = 2000, message = "error.lifecycle.validation.descriptionTooLong")
    private String description;

    /** 基準日からの相対日数。負は基準日前（#342）。±365日（1年）を超える値は入力誤りとして400にする。 */
    @Min(value = -365, message = "error.lifecycle.validation.relativeDueDaysOutOfRange")
    @Max(value = 365, message = "error.lifecycle.validation.relativeDueDaysOutOfRange")
    private Integer relativeDueDays;

    @Size(max = 30, message = "error.lifecycle.validation.assigneeRuleTooLong")
    private String assigneeRule;

    @Size(max = 100, message = "error.lifecycle.validation.assigneeRuleValueTooLong")
    private String assigneeRuleValue;

    private Integer isMandatory;
    private Integer isBlocking;

    @Size(max = 30, message = "error.lifecycle.validation.evidenceTypeTooLong")
    private String evidenceType;

    private Integer isEngineerVisible;

    @Size(max = 100, message = "error.lifecycle.validation.targetEmploymentTypesTooLong")
    private String targetEmploymentTypes;

    private Integer sortOrder;

    private List<@Size(max = 50, message = "error.lifecycle.validation.predecessorTaskCodeTooLong") String> predecessorTaskCodes;
}
