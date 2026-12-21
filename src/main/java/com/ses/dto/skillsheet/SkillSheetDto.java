package com.ses.dto.skillsheet;

import lombok.Builder;
import lombok.Data;

import java.time.LocalDate;
import java.util.List;

@Data
@Builder
public class SkillSheetDto {
    // 基本情報（年齢・性別・最寄駅は出力時に選択された場合だけ入る。既定は null で欄ごと出ない）
    private String fullName;
    private Integer age;
    private String gender;
    private String nearestStation;
    private LocalDate availableDate;
    /** 所属表示（当社正社員／当社契約社員／協力会社。BP会社名は出さない） */
    private String affiliation;

    /** 職務要約 */
    private String careerSummary;
    /** 自己PR */
    private String selfPr;

    // スキル一覧（平坦）と、カテゴリ別にまとめた技術サマリ
    private List<SkillSheetSkillDto> skills;
    private List<SkillSheetSkillCategoryDto> technicalSummary;

    // 保有資格（有効なものだけ）
    private List<SkillSheetCertificationDto> certifications;

    // 職務経歴一覧（新しい順）
    private List<SkillSheetCareerDto> careers;
}
