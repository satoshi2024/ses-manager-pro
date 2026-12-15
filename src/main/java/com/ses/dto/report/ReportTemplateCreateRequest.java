package com.ses.dto.report;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 管理レポートtemplate作成要求。
 * 文字数の上限は t_report_template（V112）の列長に合わせ、桁あふれの500を項目別の400にする（#553）。
 */
@Data
public class ReportTemplateCreateRequest {
    @NotBlank(message = "error.managementReport.validation.templateKeyRequired")
    @Size(max = 100, message = "error.managementReport.validation.templateKeyTooLong")
    private String templateKey;
    @NotBlank(message = "error.managementReport.validation.templateNameRequired")
    @Size(max = 200, message = "error.managementReport.validation.templateNameTooLong")
    private String templateName;
}
