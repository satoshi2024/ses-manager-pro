package com.ses.dto.skillsheet;

import lombok.Builder;
import lombok.Data;

import java.time.LocalDate;
import java.util.Set;

@Data
@Builder
public class SkillSheetCareerDto {
    private LocalDate periodFrom;
    private LocalDate periodTo;
    /** 業界の表示名（匿名化時は「大手〇〇業」形へ寄せたもの。案件名・顧客名は含めない） */
    private String clientIndustry;
    private String role;
    private String description;
    private String techStack;
    private Integer teamSize;
    /** 担当工程の正規コード集合（{@link CareerPhases}） */
    private Set<String> phases;
    private String os;
    private String db;
    private String framework;
}
