package com.ses.dto.organization;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * 全ての組織へ同じ法人を割り当てる要求。{@code fingerprint} は確認画面（{@link LegalEntityAssignmentPreview}）の値で、実行の時に
 * lock した行から作り直した値と違えば 409 にする（確認の後に組織・原価部門が増えた・変わった・別の番号が割り当てられた時に、
 * 見せていない内容を書き換えない）。
 */
public record LegalEntityAssignmentRequest(@NotNull Long legalEntityId, @NotBlank String fingerprint) {
}
