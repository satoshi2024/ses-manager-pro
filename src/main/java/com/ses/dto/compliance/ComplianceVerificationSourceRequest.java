package com.ses.dto.compliance;

import jakarta.validation.constraints.Size;
import lombok.Data;

import java.time.LocalDate;

/**
 * R23-P1-01 §3.8/§8（P0-3）: verification source request。
 * 新規作成時はsourceCode必須・更新時はsourceName等のみ。
 */
@Data
public class ComplianceVerificationSourceRequest {
    @Size(max = 50, message = "error.compliance.validation.sourceCodeTooLong")
    private String sourceCode;
    @Size(max = 200, message = "error.compliance.validation.sourceNameTooLong")
    private String sourceName;
    @Size(max = 1000, message = "error.compliance.validation.officialUrlTooLong")
    private String officialUrl;
    private Boolean enabled;
    private LocalDate effectiveFrom;
    private LocalDate effectiveTo;
}
