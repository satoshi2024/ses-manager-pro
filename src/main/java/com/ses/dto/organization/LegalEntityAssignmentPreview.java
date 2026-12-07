package com.ses.dto.organization;

import java.util.List;

/**
 * 全ての組織へ同じ法人を割り当てる操作の、実行の前の件数。
 *
 * @param legalEntityId              割り当てる番号
 * @param organizationCount          対象（論理削除されていない）の組織の件数
 * @param organizationUnset          番号が未設定の組織の件数
 * @param organizationDifferent      別の番号が付いている組織の件数
 * @param organizationChange         番号が変わる組織の件数（未設定と別の番号の合計）
 * @param costCenterCount            対象の原価部門の件数
 * @param costCenterChange           番号が変わる原価部門の件数
 * @param currentLegalEntityIds      今の組織に付いている番号
 * @param otherRecords               別の番号が付いている業務の記録（1件でもあれば割り当てられない）
 * @param recordsWithoutLegalEntity  番号の無い業務の記録（割り当てても埋まらない。案内だけ）
 * @param codeConflicts              割り当てるとコードと期間が重なる組織・原価部門のコード（1件でもあれば割り当てられない）
 * @param assignable                 割り当てられるか
 * @param fingerprint                割り当てる番号と、対象の組織・原価部門の ID・版・番号から作る値（確認の後の変化の検出）
 */
public record LegalEntityAssignmentPreview(
        Long legalEntityId,
        int organizationCount,
        int organizationUnset,
        int organizationDifferent,
        int organizationChange,
        int costCenterCount,
        int costCenterChange,
        List<Long> currentLegalEntityIds,
        List<LegalEntityUsageCount> otherRecords,
        List<LegalEntityUsageCount> recordsWithoutLegalEntity,
        List<String> codeConflicts,
        boolean assignable,
        String fingerprint) {
}
