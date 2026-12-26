package com.ses.service.health;

import com.ses.entity.HealthCheckupItemDef;
import com.ses.entity.HealthWorker;

import java.time.LocalDate;
import java.time.Period;
import java.time.YearMonth;
import java.util.List;

/**
 * 健康管理の判定（#1260〜#1263）。DBに触らない純粋な計算だけを置き、試験で境界を固定する。
 */
public final class HealthRules {

    private HealthRules() {
    }

    /** 年度は4月始まり（1〜3月は前年度）。暦年で扱うと年度の計画・集計がずれる。 */
    public static int fiscalYear(LocalDate date) {
        return date.getMonthValue() >= 4 ? date.getYear() : date.getYear() - 1;
    }

    /** 対象判定の結果。reason は画面に出す理由コード（文言は messages）。 */
    public record Eligibility(boolean eligible, boolean recommended, String reason) {
    }

    /**
     * 健診・ストレスチェックの対象（1年以上の雇用見込み＋週所定が通常の4分の3以上）。
     * 特定業務健診は雇用の条件が6か月以上になる。
     */
    public static Eligibility eligibility(HealthWorker worker, boolean specificWork, LocalDate today) {
        if (worker == null) {
            return new Eligibility(false, false, "NO_WORKER");
        }
        if (worker.getRetirementDate() != null && worker.getRetirementDate().isBefore(today)) {
            return new Eligibility(false, false, "RETIRED");
        }
        if (specificWork && !Integer.valueOf(1).equals(worker.getSpecificWorkFlag())) {
            return new Eligibility(false, false, "NOT_SPECIFIC_WORK");
        }
        int requiredMonths = specificWork ? 6 : 12;
        if (!employmentLongEnough(worker, requiredMonths, today)) {
            return new Eligibility(false, false, specificWork ? "EMPLOYMENT_UNDER_6_MONTHS" : "EMPLOYMENT_UNDER_1_YEAR");
        }
        Integer weekly = worker.getWeeklyScheduledMinutes();
        Integer standard = worker.getStandardWeeklyMinutes();
        if (weekly == null || standard == null || standard <= 0) {
            return new Eligibility(false, false, "HOURS_UNKNOWN");
        }
        // 4分の3以上（分で比べ、丸めない）。
        if ((long) weekly * 4 >= (long) standard * 3) {
            return new Eligibility(true, false, "ELIGIBLE");
        }
        // 2分の1以上4分の3未満は「義務ではないが、行うのが望ましい」。
        if ((long) weekly * 2 >= standard) {
            return new Eligibility(false, true, "RECOMMENDED_HALF_OR_MORE");
        }
        return new Eligibility(false, false, "HOURS_UNDER_HALF");
    }

    private static boolean employmentLongEnough(HealthWorker worker, int requiredMonths, LocalDate today) {
        if (Integer.valueOf(1).equals(worker.getIndefiniteFlag())) {
            return true;
        }
        if (worker.getExpectedEmploymentMonths() != null
                && worker.getExpectedEmploymentMonths() >= requiredMonths) {
            return true;
        }
        // 既にその期間働いている場合も対象（見込みの入力が無くても落とさない）。
        return worker.getHireDate() != null
                && !worker.getHireDate().plusMonths(requiredMonths).isAfter(today);
    }

    /** 上書きがあればそれを優先する（理由必須は service が確かめる）。 */
    public static Eligibility withOverride(Eligibility base, String override) {
        if ("ELIGIBLE".equals(override)) {
            return new Eligibility(true, false, "OVERRIDE_ELIGIBLE");
        }
        if ("INELIGIBLE".equals(override)) {
            return new Eligibility(false, false, "OVERRIDE_INELIGIBLE");
        }
        return base;
    }

    /** 受診日で項目を選ぶ（valid_from/valid_to の範囲内だけ）。 */
    public static boolean itemValidOn(HealthCheckupItemDef item, LocalDate date) {
        if (date == null) {
            return true;
        }
        if (item.getValidFrom() != null && date.isBefore(item.getValidFrom())) {
            return false;
        }
        return item.getValidTo() == null || !date.isAfter(item.getValidTo());
    }

    /**
     * 定期健診で医師の判断により省略できるか。年齢だけで一律に省く設定は作らないため、
     * 省略できる年齢の外では拒む（例: 血液検査は35歳と40歳以上で省略不可）。
     */
    public static boolean canOmitByDoctor(HealthCheckupItemDef item, LocalDate birthDate, LocalDate takenDate) {
        if (item == null || !Integer.valueOf(1).equals(item.getOmittableFlag())) {
            return false;
        }
        if (birthDate == null || takenDate == null) {
            return false;
        }
        int age = Period.between(birthDate, takenDate).getYears();
        if (item.getOmitAlwaysAges() != null && !item.getOmitAlwaysAges().isBlank()) {
            for (String part : item.getOmitAlwaysAges().split(",")) {
                try {
                    if (Integer.parseInt(part.trim()) == age) {
                        return false;
                    }
                } catch (NumberFormatException ignored) {
                    return false;
                }
            }
        }
        if (item.getOmitMaxAge() != null && age > item.getOmitMaxAge()) {
            return false;
        }
        return item.getOmitMinAge() == null || age >= item.getOmitMinAge();
    }

    /** 期限: 前回受診日から1年（特定業務は6か月）。前回が無ければ null（期限切れと決めつけない）。 */
    public static LocalDate dueDate(LocalDate lastTaken, boolean specificWork) {
        if (lastTaken == null) {
            return null;
        }
        return specificWork ? lastTaken.plusMonths(6) : lastTaken.plusYears(1);
    }

    /** 医師の意見を聴く期限（健診の日から3か月以内）。月末も plusMonths の規則に従う。 */
    public static LocalDate opinionDueDate(LocalDate takenDate) {
        return takenDate == null ? null : takenDate.plusMonths(3);
    }

    /**
     * 長時間労働の面接指導の対象か（#1262）。
     * 1か月の総労働時間 −（暦の日数÷7）×40時間が80時間を超えるか。分で比べ、途中で丸めない。
     * worked_minutes には休日の時間がもう入っているため holiday_minutes は足さない。
     *
     * @return 超えた分（分）。対象でなければ0以下
     */
    public static long excessMinutes(long workedMinutes, YearMonth month) {
        long days = month.lengthOfMonth();
        // (worked - days/7*2400) - 4800 > 0  <=>  worked*7 - days*2400 - 4800*7 > 0
        long numerator = workedMinutes * 7 - days * 2400L - 4800L * 7;
        return numerator <= 0 ? numerator / 7 : (numerator + 6) / 7;
    }

    public static boolean isLongHoursTarget(long workedMinutes, YearMonth month) {
        long days = month.lengthOfMonth();
        return workedMinutes * 7 - days * 2400L > 4800L * 7;
    }

    /** 研究開発等で100時間を超えたら申出が無くても行う（mandatory の判定用）。 */
    public static boolean exceeds100Hours(long workedMinutes, YearMonth month) {
        long days = month.lengthOfMonth();
        return workedMinutes * 7 - days * 2400L > 6000L * 7;
    }

    /** ストレスチェック: 50人未満の事業場の義務表示（日付は設定で持つ）。 */
    public static String stressObligation(Integer confirmedHeadcount, LocalDate today,
                                          LocalDate smallWorkplaceMandatoryFrom) {
        if (confirmedHeadcount != null && confirmedHeadcount >= 50) {
            return "MANDATORY";
        }
        if (smallWorkplaceMandatoryFrom != null && !today.isBefore(smallWorkplaceMandatoryFrom)) {
            return "MANDATORY";
        }
        // 人数が未入力なら50人未満とも言えない（#1382）。判定できないと出す。
        if (confirmedHeadcount == null) {
            return "UNKNOWN";
        }
        return "EFFORT";
    }

    /** 集団分析は10人以上の集団だけ登録できる。 */
    public static boolean groupAnalysisAllowed(Integer takenCount) {
        return takenCount != null && takenCount >= 10;
    }

    /** CSVの見出しが許可した列だけか（知らない列が1つでもあれば全体を拒む）。 */
    public static boolean headerAllowed(List<String> header, List<String> allowed) {
        if (header == null || header.isEmpty()) {
            return false;
        }
        java.util.Set<String> allowedSet = new java.util.HashSet<>(allowed);
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (String column : header) {
            String normalized = column == null ? "" : column.trim();
            if (!allowedSet.contains(normalized) || !seen.add(normalized)) {
                return false;
            }
        }
        return seen.containsAll(allowed);
    }
}
