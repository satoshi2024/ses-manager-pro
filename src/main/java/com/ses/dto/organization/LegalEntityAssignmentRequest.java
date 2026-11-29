package com.ses.dto.organization;

import jakarta.validation.constraints.NotNull;

/**
 * 全ての組織へ同じ法人を割り当てる要求。件数は確認画面で見せた値で、実行の時に数え直した値と違えば 409 にする
 * （確認の後に組織が増えた・変わった時に、見せていない組織を書き換えない）。
 */
public record LegalEntityAssignmentRequest(
        @NotNull Long legalEntityId,
        @NotNull Integer organizationCount,
        @NotNull Integer organizationChange,
        @NotNull Integer costCenterChange) {
}
