package com.ses.dto.salesactivity;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.time.LocalDate;

@Data
public class SalesActivityUpdateRequest {
    @NotNull(message = "error.salesActivity.validation.versionRequired")
    private Integer version;
    private Long contactId;
    private Long opportunityId;
    private Long assigneeUserId;

    @NotBlank(message = "error.salesActivity.validation.activityTypeRequired")
    @Size(max = 20, message = "error.salesActivity.validation.activityTypeTooLong")
    private String activityType;

    @NotNull(message = "error.salesActivity.validation.activityDateRequired")
    private LocalDate activityDate;

    @NotBlank(message = "error.salesActivity.validation.titleRequired")
    @Size(max = 200, message = "error.salesActivity.validation.titleTooLong")
    private String title;

    private String content;
    private LocalDate nextActionDate;
    private Integer completedFlag;
}
