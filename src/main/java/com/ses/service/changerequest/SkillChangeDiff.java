package com.ses.service.changerequest;

import java.util.List;
import java.util.Map;

/**
 * スキル変更申請の差分を承認者が読める表現にする（#736）。
 * skillId入りの生JSONではなく「スキル名 / 熟練度 / 経験年数」を並べる。
 */
public final class SkillChangeDiff {

    private SkillChangeDiff() {
    }

    /** 1件分。熟練度・年数が無ければその部分を省く。 */
    public static String formatOne(String skillName, Object proficiency, Object experienceYears) {
        StringBuilder sb = new StringBuilder(skillName == null || skillName.isBlank() ? "-" : skillName);
        if (proficiency != null && !String.valueOf(proficiency).isBlank()) {
            sb.append(" / ").append(proficiency);
        }
        if (experienceYears != null && !String.valueOf(experienceYears).isBlank()) {
            sb.append(" / ").append(experienceYears).append("年");
        }
        return sb.toString();
    }

    public static String join(List<String> rows) {
        return rows == null ? "" : String.join("、", rows);
    }

    /** 差分1項目（承認画面の {label, before, after} 形）。 */
    public static Map<String, Object> diffItem(String before, String after) {
        Map<String, Object> item = new java.util.LinkedHashMap<>();
        item.put("label", "スキル");
        item.put("before", before == null ? "" : before);
        item.put("after", after == null ? "" : after);
        return item;
    }
}
