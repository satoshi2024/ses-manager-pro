package com.ses.dto.skillsheet;

import com.ses.dto.engineer.EngineerSkillDetailDto;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerCareer;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SkillSheetDtoMapperTest {

    @Test
    void testToDto_WhiteListCheck() {
        // Arrange
        Engineer engineer = new Engineer();
        engineer.setId(1L);
        engineer.setFullName("山田 太郎");
        engineer.setNearestStation("東京");
        engineer.setAvailableDate(LocalDate.of(2024, 1, 1));
        
        // 機微情報・対象外情報
        engineer.setExpectedUnitPrice(new BigDecimal("800000"));
        engineer.setStatus("稼動中");
        engineer.setRemarks("連絡先: 090-XXXX-XXXX");

        EngineerSkillDetailDto skill = new EngineerSkillDetailDto();
        skill.setSkillName("Java");
        skill.setProficiency("上級");
        skill.setExperienceYears(5);

        EngineerCareer career = new EngineerCareer();
        career.setPeriodFrom(LocalDate.of(2020, 4, 1));
        career.setPeriodTo(LocalDate.of(2023, 3, 31));
        career.setProjectName("極秘プロジェクト"); // 出力対象外
        career.setClientIndustry("金融");
        career.setRole("PL");
        career.setDescription("要件定義からリリースまで");
        career.setTechStack("Java, Spring Boot");
        career.setTeamSize(10);

        // Act（最寄駅は出力時に選択した場合だけ出す）
        SkillSheetOptions options = new SkillSheetOptions();
        options.setIncludeNearestStation(true);
        SkillSheetDto result = SkillSheetDtoMapper.toDto(engineer, List.of(skill), List.of(career), options);

        // Assert
        assertThat(result).isNotNull();
        assertThat(result.getFullName()).isEqualTo("山田 太郎");
        assertThat(result.getNearestStation()).isEqualTo("東京");
        assertThat(result.getAvailableDate()).isEqualTo(LocalDate.of(2024, 1, 1));

        // スキル検証
        assertThat(result.getSkills()).hasSize(1);
        SkillSheetSkillDto resultSkill = result.getSkills().get(0);
        assertThat(resultSkill.getSkillName()).isEqualTo("Java");
        assertThat(resultSkill.getProficiency()).isEqualTo("上級");
        assertThat(resultSkill.getExperienceYears()).isEqualTo(5);

        // 経歴検証
        assertThat(result.getCareers()).hasSize(1);
        SkillSheetCareerDto resultCareer = result.getCareers().get(0);
        assertThat(resultCareer.getPeriodFrom()).isEqualTo(LocalDate.of(2020, 4, 1));
        assertThat(resultCareer.getPeriodTo()).isEqualTo(LocalDate.of(2023, 3, 31));
        assertThat(resultCareer.getClientIndustry()).isEqualTo("金融");
        assertThat(resultCareer.getRole()).isEqualTo("PL");
        assertThat(resultCareer.getDescription()).isEqualTo("要件定義からリリースまで");
        assertThat(resultCareer.getTechStack()).isEqualTo("Java, Spring Boot");
        assertThat(resultCareer.getTeamSize()).isEqualTo(10);

        // 機微情報が含まれていないことをアサーション (クラス定義に存在しないことをリフレクション等で確認するより、そもそもフィールドがないことを以て担保されるが、念の為テストコード上で明示的にコメントを残す)
        // ExpectedUnitPrice, ProjectName, Remarks etc. shouldn't be mapped.
        // Also verify JSON string doesn't contain these sensitive data.
        try {
            com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
            mapper.registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule());
            String json = mapper.writeValueAsString(result);
            assertThat(json).doesNotContain("800000");
            assertThat(json).doesNotContain("稼動中");
            assertThat(json).doesNotContain("090-XXXX-XXXX");
            assertThat(json).doesNotContain("極秘プロジェクト");
        } catch (Exception e) {
            org.junit.jupiter.api.Assertions.fail("JSON mapping failed", e);
        }
    }

    @Test
    void testToDto_WithAnonymize_ShouldUseInitialName() {
        Engineer engineer = new Engineer();
        engineer.setId(1L);
        engineer.setFullName("鈴木 一郎");
        engineer.setInitialName("S.I");
        engineer.setNearestStation("横浜");

        SkillSheetOptions options = new SkillSheetOptions();
        options.setAnonymize(true);
        options.setIncludeNearestStation(true);

        SkillSheetDto result = SkillSheetDtoMapper.toDto(engineer, List.of(), List.of(), options);

        assertThat(result).isNotNull();
        assertThat(result.getFullName()).isEqualTo("S.I");
        // 匿名化時は最寄駅（居住地の手がかり）を選択しても伏せる
        assertThat(result.getNearestStation()).isNull();
    }

    @Test
    void testToDto_WithAnonymizeButNoInitial_ShouldGenerateInitial() {
        Engineer engineer = new Engineer();
        engineer.setId(1L);
        engineer.setFullName("高橋");
        engineer.setFullNameKana("タカハシ");

        SkillSheetOptions options = new SkillSheetOptions();
        options.setAnonymize(true);

        SkillSheetDto result = SkillSheetDtoMapper.toDto(engineer, List.of(), List.of(), options);

        assertThat(result).isNotNull();
        assertThat(result.getFullName()).isEqualTo("タ.");
    }

    @Test
    void testToDto_技術サマリはカテゴリ順にまとまる() {
        Engineer engineer = new Engineer();
        engineer.setFullName("山田 太郎");
        EngineerSkillDetailDto java = skill("Java", "言語", "上級", 8);
        EngineerSkillDetailDto spring = skill("Spring Boot", "FW", "上級", 6);
        EngineerSkillDetailDto oracle = skill("Oracle", "DB", "中級", 5);
        EngineerSkillDetailDto linux = skill("Linux", "OS", "中級", 7);
        EngineerSkillDetailDto aws = skill("AWS", "クラウド", "中級", 3);
        EngineerSkillDetailDto noCategory = skill("独自ツール", null, "初級", 1);

        SkillSheetDto result = SkillSheetDtoMapper.toDto(engineer,
                List.of(aws, oracle, noCategory, java, linux, spring), List.of());

        assertThat(result.getTechnicalSummary())
                .extracting(SkillSheetSkillCategoryDto::getCategory)
                .containsExactly("言語", "FW", "DB", "OS", "クラウド", "その他");
        assertThat(result.getTechnicalSummary().get(0).getSkills().get(0).getSkillName()).isEqualTo("Java");
    }

    @Test
    void testToDto_年齢性別は選択時だけ_所属はBP会社名を出さない() {
        Engineer engineer = new Engineer();
        engineer.setFullName("山田 太郎");
        engineer.setGender("男性");
        engineer.setBirthDate(LocalDate.now().minusYears(32));
        engineer.setEmploymentType("BP");
        engineer.setCareerSummary("職務要約です");
        engineer.setSelfPr("自己PRです");

        SkillSheetDto defaults = SkillSheetDtoMapper.toDto(engineer, List.of(), List.of());
        assertThat(defaults.getAge()).isNull();
        assertThat(defaults.getGender()).isNull();
        assertThat(defaults.getAffiliation()).isEqualTo("協力会社");
        assertThat(defaults.getCareerSummary()).isEqualTo("職務要約です");
        assertThat(defaults.getSelfPr()).isEqualTo("自己PRです");

        SkillSheetOptions options = new SkillSheetOptions();
        options.setIncludeAge(true);
        options.setIncludeGender(true);
        SkillSheetDto optedIn = SkillSheetDtoMapper.toDto(engineer, List.of(), List.of(), options);
        assertThat(optedIn.getAge()).isEqualTo(32);
        assertThat(optedIn.getGender()).isEqualTo("男性");

        engineer.setEmploymentType("正社員");
        assertThat(SkillSheetDtoMapper.toDto(engineer, List.of(), List.of()).getAffiliation())
                .isEqualTo("当社正社員");
    }

    @Test
    void testToDto_匿名化で業界が大手形になり氏名が自由文から消える() {
        Engineer engineer = new Engineer();
        engineer.setFullName("山田 太郎");
        engineer.setFullNameKana("ヤマダ タロウ");
        engineer.setInitialName("Y.T");
        engineer.setCareerSummary("山田 太郎は基幹刷新を担当");
        EngineerCareer career = new EngineerCareer();
        career.setPeriodFrom(LocalDate.of(2024, 4, 1));
        career.setProjectName("株式会社秘密顧客 基幹刷新");
        career.setClientIndustry("金融");
        career.setDescription("山田太郎が詳細設計を担当");
        career.setPhases("BASIC_DESIGN,DETAIL_DESIGN");
        career.setOs("Linux");
        career.setDb("Oracle");
        career.setFramework("Spring Boot");

        SkillSheetOptions options = new SkillSheetOptions();
        options.setAnonymize(true);
        SkillSheetDto result = SkillSheetDtoMapper.toDto(engineer, List.of(), List.of(career), options);

        assertThat(result.getFullName()).isEqualTo("Y.T");
        assertThat(result.getCareerSummary()).doesNotContain("山田").contains("Y.T");
        SkillSheetCareerDto dto = result.getCareers().get(0);
        assertThat(dto.getClientIndustry()).isEqualTo("大手金融業");
        assertThat(dto.getDescription()).doesNotContain("山田");
        assertThat(dto.getPhases()).containsExactly("BASIC_DESIGN", "DETAIL_DESIGN");
        assertThat(dto.getOs()).isEqualTo("Linux");
        assertThat(dto.getDb()).isEqualTo("Oracle");
        assertThat(dto.getFramework()).isEqualTo("Spring Boot");
    }

    @Test
    void testToDto_説明文の担当工程行から工程を拾い本文から外す() {
        Engineer engineer = new Engineer();
        engineer.setFullName("山田 太郎");
        EngineerCareer career = new EngineerCareer();
        career.setPeriodFrom(LocalDate.of(2024, 4, 1));
        career.setDescription("【担当工程】基本設計〜製造\n基幹刷新の開発");

        SkillSheetDto result = SkillSheetDtoMapper.toDto(engineer, List.of(), List.of(career));

        assertThat(result.getCareers().get(0).getPhases())
                .containsExactly("BASIC_DESIGN", "DETAIL_DESIGN", "DEVELOPMENT");
        assertThat(result.getCareers().get(0).getDescription()).isEqualTo("基幹刷新の開発");
    }

    private EngineerSkillDetailDto skill(String name, String category, String proficiency, int years) {
        EngineerSkillDetailDto skill = new EngineerSkillDetailDto();
        skill.setSkillName(name);
        skill.setCategory(category);
        skill.setProficiency(proficiency);
        skill.setExperienceYears(years);
        return skill;
    }
}
