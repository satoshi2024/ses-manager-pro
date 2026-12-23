package com.ses.dto.workplace;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.time.LocalDate;

/** 就業事業所の登録・更新。更新時は version が必須（不一致は409）。 */
@Data
public class WorkplaceSaveRequest {
    @NotBlank(message = "error.workplace.validation.nameRequired")
    @Size(max = 200, message = "error.workplace.validation.nameTooLong")
    private String name;

    @Size(max = 500, message = "error.workplace.validation.addressTooLong")
    private String address;

    @Size(max = 200, message = "error.workplace.validation.organizationUnitTooLong")
    private String organizationUnit;

    @Size(max = 50, message = "error.workplace.validation.phoneTooLong")
    private String phone;

    private LocalDate validFrom;
    private LocalDate validTo;

    @Size(max = 20, message = "error.workplace.validation.statusInvalid")
    private String status;

    private Integer version;
}
