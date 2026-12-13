package com.ses.dto.lifecycle;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;
import java.util.List;

/**
 * ライフサイクルテンプレートDTO。
 * 文字数上限はDB列長（V109: template_type VARCHAR(30)、name VARCHAR(100)、status VARCHAR(20)）に合わせ、
 * 超過を500ではなく項目別の400入力エラーにする（#341）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LifecycleTemplateDto {

    private Long id;

    @NotBlank(message = "error.lifecycle.validation.templateTypeRequired")
    @Size(max = 30, message = "error.lifecycle.validation.templateTypeTooLong")
    private String templateType;

    @NotBlank(message = "error.lifecycle.validation.templateNameRequired")
    @Size(max = 100, message = "error.lifecycle.validation.templateNameTooLong")
    private String name;

    @Size(max = 2000, message = "error.lifecycle.validation.descriptionTooLong")
    private String description;

    private Integer versionNo;

    @Size(max = 20, message = "error.lifecycle.validation.templateStatusTooLong")
    private String status;

    @NotNull(message = "error.lifecycle.validation.validFromRequired")
    private LocalDate validFrom;

    private LocalDate validTo;

    private Integer taskCount;

    private List<@Valid LifecycleTemplateTaskDto> tasks;
}
