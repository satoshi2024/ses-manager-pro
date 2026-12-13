package com.ses.dto.organization;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;

/**
 * 原価部門の登録・更新リクエスト。
 *
 * <p>{@code confirmed} は、法人の番号が混ざる（今の唯一の番号と違う）・空のままになる保存を、影響を見たうえで行うか。</p>
 */
public record CostCenterSaveRequest(
        @Positive @Max(999_999_999L) Long legalEntityId,
        // 文字数上限は m_cost_center のカラム定義（V1）に合わせる（#305 と同型）。
        @NotBlank(message = "{validation.costCenter.code.required}")
        @Size(max = 50, message = "{validation.costCenter.code.tooLong}") String code,
        @NotBlank(message = "{validation.costCenter.name.required}")
        @Size(max = 200, message = "{validation.costCenter.name.tooLong}") String name,
        Long organizationId,
        @NotNull(message = "{validation.organization.validFrom.required}") LocalDate validFrom,
        LocalDate validTo,
        @Size(max = 20, message = "{validation.costCenter.status.tooLong}") String status,
        Integer version,
        Boolean confirmed) {
}
