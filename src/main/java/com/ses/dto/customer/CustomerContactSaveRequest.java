package com.ses.dto.customer;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.time.LocalDate;

/** 顧客担当者の登録・更新リクエスト。項目別の入力エラーは message key で返す（#520）。 */
@Data
public class CustomerContactSaveRequest {
    @NotBlank(message = "error.crm.contact.validation.nameRequired")
    @Size(max = 100, message = "error.crm.contact.validation.nameTooLong")
    private String name;

    @Size(max = 100, message = "error.crm.contact.validation.nameKanaTooLong")
    private String nameKana;

    @Size(max = 100, message = "error.crm.contact.validation.departmentTooLong")
    private String department;

    @Size(max = 100, message = "error.crm.contact.validation.positionTooLong")
    private String position;

    @Size(max = 1000, message = "error.crm.contactRolesInvalid")
    private String rolesJson;

    @Email(message = "error.crm.contact.validation.emailInvalid")
    @Size(max = 255, message = "error.crm.contact.validation.emailTooLong")
    private String email;

    @Size(max = 50, message = "error.crm.contact.validation.phoneTooLong")
    private String phone;

    private Integer primaryFlag;

    @NotNull(message = "error.crm.contact.validation.validFromRequired")
    private LocalDate validFrom;

    private LocalDate validTo;

    @NotBlank(message = "error.crm.contactStatusInvalid")
    @Size(max = 20, message = "error.crm.contactStatusInvalid")
    private String status;

    private Integer version;
}
