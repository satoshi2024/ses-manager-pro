package com.ses.dto.compliance;

import com.ses.entity.ComplianceMappingReviewRequirementGroup;
import com.ses.entity.ComplianceMappingReviewRequirementType;

import java.util.List;

/** 審査要件グループと、その配下の確認者種別（画面表示用のallow-list）。 */
public record ComplianceRequirementGroupDto(
        Long id,
        Long mappingId,
        String requirementGroupCode,
        String displayName,
        Integer minimumDistinctReviewers,
        List<RequirementType> requirementTypes) {

    /** 種別は凍結時のsnapshotを返す（種別マスタの後日の変更に影響されない）。 */
    public record RequirementType(
            Long id,
            Long reviewerTypeId,
            String reviewerTypeCodeSnapshot,
            String reviewerTypeNameSnapshot,
            Integer credentialRequiredSnapshot) {
    }

    public static ComplianceRequirementGroupDto fromEntity(ComplianceMappingReviewRequirementGroup group,
                                                           List<ComplianceMappingReviewRequirementType> types) {
        return new ComplianceRequirementGroupDto(group.getId(), group.getMappingId(),
                group.getRequirementGroupCode(), group.getDisplayName(), group.getMinimumDistinctReviewers(),
                types.stream().map(t -> new RequirementType(t.getId(), t.getReviewerTypeId(),
                        t.getReviewerTypeCodeSnapshot(), t.getReviewerTypeNameSnapshot(),
                        t.getCredentialRequiredSnapshot())).toList());
    }
}
