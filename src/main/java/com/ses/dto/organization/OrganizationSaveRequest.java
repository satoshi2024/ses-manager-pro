package com.ses.dto.organization;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import java.time.LocalDate;

/**
 * 組織マスタの登録・更新リクエスト。監査対象外の内部列を受け付けない。
 *
 * <p>{@code confirmed} は、法人の番号が混ざる（今の唯一の番号と違う）・空のままになる保存を、影響を見たうえで行うか。</p>
 */
public record OrganizationSaveRequest(
        @Positive @Max(999_999_999L) Long legalEntityId,
        @NotBlank(message = "{validation.organization.code}") String code,
        @NotBlank(message = "{validation.organization.name}") String name,
        @NotBlank(message = "{validation.organization.type}") String type,
        Long parentId,
        @NotNull(message = "{validation.organization.validFrom}") LocalDate validFrom,
        LocalDate validTo,
        String status,
        Integer version,
        Boolean confirmed) {
}
