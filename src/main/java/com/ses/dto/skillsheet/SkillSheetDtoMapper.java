package com.ses.dto.skillsheet;

import com.ses.common.constant.SkillSheetConstants;
import com.ses.common.form.EngineerDisplayNames;
import com.ses.dto.engineer.EngineerSkillDetailDto;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerCareer;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.time.Period;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * スキルシート出力用DTOへの変換（#830）。
 *
 * <p>出力してよい項目だけを写す白名単方式。案件名（顧客名が入り得る）・希望単価・
 * BP会社名は匿名化の有無にかかわらず写さない。匿名化時は氏名をイニシャルにし、
 * 業界を「大手〇〇業」形へ寄せ、自由文中の氏名表記をイニシャルへ置き換える。
 * 年齢・性別・最寄駅は出力時に選択された場合だけ入れる（既定は欄ごと出ない）。
 */
public class SkillSheetDtoMapper {

    /** 技術サマリのカテゴリ並び（スキルタグマスタのカテゴリ値）。 */
    static final List<String> CATEGORY_ORDER = List.of("言語", "FW", "DB", "OS", "クラウド", "ツール", "その他");

    public static SkillSheetDto toDto(Engineer engineer, List<EngineerSkillDetailDto> skills,
                                      List<EngineerCareer> careers,
                                      List<SkillSheetCertificationDto> certifications,
                                      SkillSheetOptions options) {
        if (engineer == null) {
            return null;
        }
        if (options == null) {
            options = new SkillSheetOptions();
        }
        boolean anonymize = options.isAnonymize();
        String displayName = displayName(engineer, anonymize);

        List<SkillSheetSkillDto> skillDtos = skills != null ? skills.stream()
                .map(s -> SkillSheetSkillDto.builder()
                        .skillName(s.getSkillName())
                        .category(StringUtils.hasText(s.getCategory()) ? s.getCategory().strip() : "その他")
                        .proficiency(s.getProficiency())
                        .experienceYears(s.getExperienceYears())
                        .build())
                .collect(Collectors.toList()) : List.of();

        List<SkillSheetCareerDto> careerDtos = careers != null ? careers.stream()
                .sorted(Comparator.comparing(EngineerCareer::getPeriodFrom,
                        Comparator.nullsLast(Comparator.reverseOrder())))
                .map(c -> toCareerDto(c, engineer, displayName, anonymize))
                .collect(Collectors.toList()) : List.of();

        return SkillSheetDto.builder()
                .fullName(displayName)
                .age(options.isIncludeAge() ? age(engineer.getBirthDate()) : null)
                .gender(options.isIncludeGender() && StringUtils.hasText(engineer.getGender())
                        ? engineer.getGender() : null)
                .nearestStation(nearestStation(engineer, options))
                .availableDate(engineer.getAvailableDate())
                .affiliation(affiliation(engineer.getEmploymentType()))
                .careerSummary(scrub(engineer.getCareerSummary(), engineer, displayName, anonymize))
                .selfPr(scrub(engineer.getSelfPr(), engineer, displayName, anonymize))
                .skills(skillDtos)
                .technicalSummary(technicalSummary(skillDtos))
                .certifications(certifications != null ? certifications : List.of())
                .careers(careerDtos)
                .build();
    }

    public static SkillSheetDto toDto(Engineer engineer, List<EngineerSkillDetailDto> skills,
                                      List<EngineerCareer> careers, SkillSheetOptions options) {
        return toDto(engineer, skills, careers, List.of(), options);
    }

    public static SkillSheetDto toDto(Engineer engineer, List<EngineerSkillDetailDto> skills,
                                      List<EngineerCareer> careers) {
        return toDto(engineer, skills, careers, new SkillSheetOptions());
    }

    private static SkillSheetCareerDto toCareerDto(EngineerCareer career, Engineer engineer,
                                                   String displayName, boolean anonymize) {
        Set<String> phases = CareerPhases.parse(career.getPhases());
        String description = career.getDescription();
        // 取込が説明文へ入れた「【担当工程】…」行は、工程列へ移して本文からは外す
        // （構造化列が空の旧データ・AI解析分もここで拾う）。
        if (description != null && description.startsWith("【担当工程】")) {
            int nl = description.indexOf('\n');
            String phaseLine = nl >= 0 ? description.substring("【担当工程】".length(), nl)
                    : description.substring("【担当工程】".length());
            if (phases.isEmpty()) {
                phases = CareerPhases.parse(phaseLine);
            }
            description = nl >= 0 ? description.substring(nl + 1).strip() : "";
        }
        return SkillSheetCareerDto.builder()
                .periodFrom(career.getPeriodFrom())
                .periodTo(career.getPeriodTo())
                .clientIndustry(industryLabel(career.getClientIndustry(), anonymize))
                .role(career.getRole())
                .description(scrub(description, engineer, displayName, anonymize))
                .techStack(career.getTechStack())
                .teamSize(career.getTeamSize())
                .phases(phases)
                .os(career.getOs())
                .db(career.getDb())
                .framework(career.getFramework())
                .build();
    }

    private static String displayName(Engineer engineer, boolean anonymize) {
        if (!anonymize) {
            return engineer.getFullName();
        }
        String display = EngineerDisplayNames.of(engineer.getInitialName(),
                engineer.getFullNameKana(), engineer.getFullName());
        return display != null ? display : "No Name";
    }

    private static Integer age(LocalDate birthDate) {
        if (birthDate == null) {
            return null;
        }
        int years = Period.between(birthDate, LocalDate.now()).getYears();
        return years >= 0 ? years : null;
    }

    private static String nearestStation(Engineer engineer, SkillSheetOptions options) {
        // 最寄駅は居住地の手がかりのため、匿名化時と簡易様式では選択されても出さない
        if (!options.isIncludeNearestStation() || options.isAnonymize()
                || SkillSheetConstants.TEMPLATE_SIMPLE.equals(options.getTemplate())) {
            return null;
        }
        return StringUtils.hasText(engineer.getNearestStation()) ? engineer.getNearestStation() : null;
    }

    /** 所属表示。BPの場合は会社名を出さず「協力会社」とだけ書く。 */
    static String affiliation(String employmentType) {
        if (employmentType == null) {
            return null;
        }
        return switch (employmentType.strip()) {
            case "正社員" -> "当社正社員";
            case "契約社員" -> "当社契約社員";
            case "BP" -> "協力会社";
            default -> null;
        };
    }

    /**
     * 業界の表示名。匿名化時は「大手〇〇業」形へ寄せる。会社名らしい値
     * （株式会社等を含む）は業界として出さず伏せる。
     */
    static String industryLabel(String clientIndustry, boolean anonymize) {
        if (!StringUtils.hasText(clientIndustry)) {
            return anonymize ? null : clientIndustry;
        }
        String industry = clientIndustry.strip();
        if (!anonymize) {
            return industry;
        }
        if (industry.contains("株式会社") || industry.contains("有限会社") || industry.contains("合同会社")
                || industry.contains("(株)") || industry.contains("（株）")
                || industry.contains("ホールディングス")) {
            return "業界非公開";
        }
        String base = industry.startsWith("大手") ? industry.substring(2) : industry;
        return "大手" + base + (base.endsWith("業") ? "" : "業");
    }

    /** 匿名化時、自由文中の氏名表記（空白あり・なし・カナ）をイニシャルへ置き換える。 */
    private static String scrub(String text, Engineer engineer, String displayName, boolean anonymize) {
        if (!anonymize || !StringUtils.hasText(text)) {
            return text;
        }
        String result = text;
        for (String name : new String[]{engineer.getFullName(), engineer.getFullNameKana()}) {
            if (StringUtils.hasText(name)) {
                result = result.replace(name, displayName);
                String compact = name.replaceAll("[\\s　]+", "");
                if (!compact.equals(name)) {
                    result = result.replace(compact, displayName);
                }
            }
        }
        // 自由文に書かれた電話番号・メールアドレスも伏せる（#1273）。
        return com.ses.service.ai.AiPiiMasker.maskEmailAndPhone(result, "（非公開）");
    }

    private static List<SkillSheetSkillCategoryDto> technicalSummary(List<SkillSheetSkillDto> skills) {
        Map<String, List<SkillSheetSkillDto>> byCategory = new LinkedHashMap<>();
        for (SkillSheetSkillDto skill : skills) {
            byCategory.computeIfAbsent(skill.getCategory(), k -> new ArrayList<>()).add(skill);
        }
        List<String> categories = new ArrayList<>(byCategory.keySet());
        categories.sort(Comparator
                .comparingInt((String c) -> {
                    int i = CATEGORY_ORDER.indexOf(c);
                    return i >= 0 ? i : CATEGORY_ORDER.size();
                })
                .thenComparing(Comparator.naturalOrder()));
        List<SkillSheetSkillCategoryDto> result = new ArrayList<>();
        for (String category : categories) {
            List<SkillSheetSkillDto> list = new ArrayList<>(byCategory.get(category));
            list.sort(Comparator
                    .comparing(SkillSheetSkillDto::getExperienceYears,
                            Comparator.nullsLast(Comparator.reverseOrder()))
                    .thenComparing(SkillSheetSkillDto::getSkillName,
                            Comparator.nullsLast(Comparator.naturalOrder())));
            result.add(SkillSheetSkillCategoryDto.builder().category(category).skills(list).build());
        }
        return result;
    }
}
