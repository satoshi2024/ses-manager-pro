package com.ses.service.ai;

import com.ses.dto.ai.MatchScore;
import com.ses.dto.engineer.EngineerSkillDetailDto;
import com.ses.entity.BpAvailability;
import com.ses.entity.Engineer;
import com.ses.entity.Project;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * G10 allowlist の送信fieldだけを組み立てる。内部ID（engineer/project/bp）は入れない。
 */
public final class AiAllowlistFields {

    private AiAllowlistFields() {
    }

    public static Map<String, Object> engineer(Engineer engineer, List<EngineerSkillDetailDto> skills) {
        return engineer(engineer, skills, false);
    }

    /**
     * 客先向け提案文用の要員項目（#1213）。希望単価と社内状態（Bench／提案中 等）は
     * 客先メールへ出てはならないため、ここでは最初から入れない（除去漏れに倒れないよう
     * 内部向け {@link #engineer} とは別に組み立てる）。
     */
    public static Map<String, Object> engineerForClientProposal(Engineer engineer,
                                                                List<EngineerSkillDetailDto> skills) {
        return engineer(engineer, skills, true);
    }

    private static Map<String, Object> engineer(Engineer engineer, List<EngineerSkillDetailDto> skills,
                                                boolean clientFacing) {
        Map<String, Object> fields = new LinkedHashMap<>();
        if (engineer == null) {
            return fields;
        }
        put(fields, "engineer.initialName", engineer.getInitialName());
        put(fields, "engineer.experienceYears", engineer.getExperienceYears());
        if (!clientFacing) {
            put(fields, "engineer.expectedUnitPrice", engineer.getExpectedUnitPrice());
        }
        put(fields, "engineer.availableDate", engineer.getAvailableDate());
        if (!clientFacing) {
            put(fields, "engineer.status", engineer.getStatus());
        }
        put(fields, "engineer.employmentType", engineer.getEmploymentType());
        put(fields, "engineer.prefecture", engineer.getPrefecture());
        put(fields, "engineer.nearestStation", engineer.getNearestStation());
        put(fields, "engineer.railwayCompany", engineer.getRailwayCompany());
        put(fields, "engineer.japaneseLevel", engineer.getJapaneseLevel());
        if (skills != null && !skills.isEmpty()) {
            fields.put("engineerSkill.skillName", skills.stream()
                    .map(EngineerSkillDetailDto::getSkillName)
                    .filter(n -> n != null && !n.isBlank())
                    .collect(Collectors.joining(",")));
        }
        return fields;
    }

    /**
     * 案件のallow-list項目。案件名は、紐づく顧客名が含まれていたら
     * {@code [顧客]} へ伏せてから入れる（#879）。customerNamesには
     * customerIdから解決した会社名・フリガナを渡すこと（解決できない場合は空）。
     */
    public static Map<String, Object> project(Project project, String... customerNames) {
        return project(project, false, customerNames);
    }

    /**
     * 客先向け提案文用の案件項目（#1213）。案件単価の上限・下限は交渉上の社内情報のため
     * 入れない。客先へ出す単価は画面で入力した提案単価（{@link #proposalPrice}）だけ。
     */
    public static Map<String, Object> projectForClientProposal(Project project, String... customerNames) {
        return project(project, true, customerNames);
    }

    private static Map<String, Object> project(Project project, boolean clientFacing,
                                               String... customerNames) {
        Map<String, Object> fields = new LinkedHashMap<>();
        if (project == null) {
            return fields;
        }
        // フリガナ未登録等で要素がnull/空文字になる（List.ofはnull要素でNPEになるため除去する）。
        put(fields, "project.projectName", AiPiiMasker.maskCustomerName(project.getProjectName(),
                customerNames == null ? List.of()
                        : java.util.Arrays.stream(customerNames)
                                .filter(n -> n != null && !n.isBlank())
                                .toList()));
        if (!clientFacing) {
            put(fields, "project.unitPriceMin", project.getUnitPriceMin());
            put(fields, "project.unitPriceMax", project.getUnitPriceMax());
        }
        put(fields, "project.workLocation", project.getWorkLocation());
        put(fields, "project.remoteType", project.getRemoteType());
        put(fields, "project.startDate", project.getStartDate());
        put(fields, "project.endDate", project.getEndDate());
        put(fields, "project.requiredCount", project.getRequiredCount());
        return fields;
    }

    /**
     * 案件の必須・歓迎スキル（#1212）。これが無いと AI は要員の保有スキルを
     * 案件の必須スキルと誤って説明する。必須が無い案件では空欄にせず
     * 「必須スキル指定なし」と明示する（充足率も渡さないこと。{@link #ruleScore} 参照）。
     */
    public static Map<String, Object> projectSkills(List<String> mustSkillNames,
                                                    List<String> niceSkillNames) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("projectSkill.mustSkillNames", joinSkillNames(mustSkillNames, "必須スキル指定なし"));
        fields.put("projectSkill.niceSkillNames", joinSkillNames(niceSkillNames, "歓迎スキル指定なし"));
        return fields;
    }

    private static String joinSkillNames(List<String> names, String whenEmpty) {
        if (names == null) {
            return whenEmpty;
        }
        String joined = names.stream()
                .filter(n -> n != null && !n.isBlank())
                .distinct()
                .sorted()
                .collect(Collectors.joining(","));
        return joined.isEmpty() ? whenEmpty : joined;
    }

    /**
     * 客先向け提案文へ渡す単価は、画面で入力した提案単価だけ（#1213）。
     * 未入力・0以下は渡さない（指示文側で単価に触れないよう伝える）。
     */
    public static Map<String, Object> proposalPrice(BigDecimal proposedUnitPrice) {
        if (proposedUnitPrice == null || proposedUnitPrice.signum() <= 0) {
            return Map.of();
        }
        return Map.of("proposal.proposedUnitPrice", proposedUnitPrice);
    }

    public static Map<String, Object> bp(BpAvailability bp, String skillNames) {
        Map<String, Object> fields = new LinkedHashMap<>();
        if (bp == null) {
            return fields;
        }
        put(fields, "bp.initialName", bp.getInitialName());
        put(fields, "bp.bpCompany", bp.getBpCompany());
        put(fields, "bp.experienceYears", bp.getExperienceYears());
        put(fields, "bp.unitPrice", bp.getUnitPrice());
        put(fields, "bp.availableFrom", bp.getAvailableFrom());
        put(fields, "bp.skillNames", skillNames);
        return fields;
    }

    public static Map<String, Object> ruleScore(MatchScore score) {
        return ruleScore(score, null, null, null);
    }

    /**
     * 規則スコアに単価判定の事実文を添える（#834）。単価の数値と点数だけでは
     * AIが大小比較を誤るため、判定（レンジ内／外・方向・差額）を確定した文で渡す。
     * 金額が渡されない呼出しでは判定区分だけの文になる。
     */
    public static Map<String, Object> ruleScore(MatchScore score, BigDecimal expectedPrice,
                                                BigDecimal priceMin, BigDecimal priceMax) {
        return ruleScore(score, expectedPrice, priceMin, priceMax, true);
    }

    /**
     * @param hasMustSkills 案件に必須スキルがあるか。無い案件では充足率（計算上1.0）を
     *                      渡さない（#1212。渡すと AI が「必須スキルを満たしている」と
     *                      誤説明する）。規則スコア自体の計算・並び順は変えない。
     */
    public static Map<String, Object> ruleScore(MatchScore score, BigDecimal expectedPrice,
                                                BigDecimal priceMin, BigDecimal priceMax,
                                                boolean hasMustSkills) {
        Map<String, Object> fields = new LinkedHashMap<>();
        if (score == null) {
            return fields;
        }
        fields.put("ruleScore.total", score.getTotalScore());
        if (hasMustSkills) {
            fields.put("ruleScore.mustCoverage", score.getMustCoverage());
        }
        fields.put("ruleScore.priceScore", score.getPriceScore());
        fields.put("ruleScore.dateScore", score.getDateScore());
        fields.put("ruleScore.priceVerdict",
                MatchScoreCalculator.priceVerdictFact(expectedPrice, priceMin, priceMax));
        return fields;
    }

    /** 要員と案件の両方を指定したチャット用に、単価判定の事実文だけを返す（#834）。 */
    public static Map<String, Object> priceVerdict(BigDecimal expectedPrice,
                                                   BigDecimal priceMin, BigDecimal priceMax) {
        return Map.of("ruleScore.priceVerdict",
                MatchScoreCalculator.priceVerdictFact(expectedPrice, priceMin, priceMax));
    }

    @SafeVarargs
    public static Map<String, Object> merge(Map<String, Object>... parts) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (parts == null) {
            return out;
        }
        for (Map<String, Object> part : parts) {
            if (part != null) {
                out.putAll(part);
            }
        }
        return out;
    }

    private static void put(Map<String, Object> fields, String key, Object value) {
        if (value == null) {
            return;
        }
        if (value instanceof String str && str.isBlank()) {
            return;
        }
        fields.put(key, value);
    }
}
