package com.ses.dto.workplace;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.time.LocalDate;

/** 組織単位の登録・更新。更新時は version が必須（不一致は409）。 */
@Data
public class WorkplaceUnitSaveRequest {
    @NotBlank(message = "error.workplace.validation.unitNameRequired")
    @Size(max = 200, message = "error.workplace.validation.unitNameTooLong")
    private String name;

    @Size(max = 100, message = "error.workplace.validation.headTitleTooLong")
    private String headTitle;

    @Size(max = 50, message = "error.workplace.validation.phoneTooLong")
    private String phone;

    private LocalDate validFrom;
    private LocalDate validTo;

    @Size(max = 20, message = "error.workplace.validation.statusInvalid")
    private String status;

    private Integer version;
}
