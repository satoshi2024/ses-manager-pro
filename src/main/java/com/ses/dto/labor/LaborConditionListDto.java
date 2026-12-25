package com.ses.dto.labor;

import lombok.Data;

import java.util.List;

/** 労働条件の一覧（#1257）。 */
@Data
public class LaborConditionListDto {
    private Long engineerId;
    private Long candidateId;
    private boolean canEdit;
    private Long currentId;
    private List<LaborConditionDto> items;
    private List<String> dispatchDifferences;
}
