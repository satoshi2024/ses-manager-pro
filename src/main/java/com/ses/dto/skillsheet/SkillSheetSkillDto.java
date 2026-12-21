package com.ses.dto.skillsheet;

import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class SkillSheetSkillDto {
    private String skillName;
    /** スキルタグマスタのカテゴリ（言語・FW・DB・OS・クラウド・ツール・その他） */
    private String category;
    private String proficiency;
    private Integer experienceYears;
}
