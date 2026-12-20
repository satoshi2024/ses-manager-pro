package com.ses.dto.skillsheet;

import lombok.Builder;
import lombok.Data;

import java.util.List;

/** 技術サマリの1カテゴリ分（#830）。 */
@Data
@Builder
public class SkillSheetSkillCategoryDto {
    private String category;
    private List<SkillSheetSkillDto> skills;
}
