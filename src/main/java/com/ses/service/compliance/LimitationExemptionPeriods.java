package com.ses.service.compliance;

import com.ses.entity.EngineerDispatchEmployment;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/**
 * 派遣期間を「期間制限の対象」と「対象外（無期・60歳以上）」の区間に分ける（#1518、純ロジック）。
 * 対象外になる日の初期値は、無期は雇用条件の適用開始日、60歳以上は60歳の誕生日。
 * 雇用条件・生年月日が未登録なら推測せず、対象として扱う。
 */
public final class LimitationExemptionPeriods {

    /** 60歳以上の境目。 */
    private static final int AGE_LIMIT = 60;

    /** 1区間。toがnullなら終わりが決まっていない。typeがnullなら期間制限の対象。 */
    public record Segment(LocalDate from, LocalDate to, LimitationExemptionType type) {
        boolean contains(LocalDate date) {
            return !date.isBefore(from) && (to == null || !date.isAfter(to));
        }
    }

    /**
     * 基準日の自動判定。
     *
     * @param type           対象外の理由
     * @param from           対象外が始まった日（派遣開始日より前からなら派遣開始日）
     * @param duringDispatch 派遣の途中で今の理由になったか
     */
    public record AutomaticExemption(LimitationExemptionType type, LocalDate from, boolean duringDispatch) {

        /**
         * 帳票と画面に出す根拠。派遣開始日から対象外の人の文は今までと同じにする。
         * 60歳になった日は生年月日が分かるため、派遣先へ渡る帳票の文には入れない。
         */
        public String basisJa() {
            if (type == LimitationExemptionType.INDEFINITE_EMPLOYMENT) {
                return duringDispatch ? "雇用条件の登録（派遣の途中で無期）" : "雇用条件の登録（無期）";
            }
            return duringDispatch ? "生年月日（派遣の途中で60歳以上）" : "生年月日と派遣開始日（60歳以上）";
        }
    }

    private LimitationExemptionPeriods() {
    }

    /** 1日だけの判定。無期を60歳以上より先に見る。 */
    public static LimitationExemptionType typeAt(List<EngineerDispatchEmployment> employments,
                                                 LocalDate birthDate, LocalDate date) {
        EngineerDispatchEmployment employment = WorkerSnapshotAssembler.selectValidAt(employments, date);
        if (employment != null
                && EngineerDispatchEmployment.TERM_INDEFINITE.equals(employment.getEmploymentTermType())) {
            return LimitationExemptionType.INDEFINITE_EMPLOYMENT;
        }
        return birthDate != null && WorkerSnapshotAssembler.ageAt(birthDate, date) >= AGE_LIMIT
                ? LimitationExemptionType.AGE_60_OR_OVER : null;
    }

    /** 派遣期間を理由が変わる日で区切る。開始日が無い・期間が逆なら空。 */
    public static List<Segment> segments(List<EngineerDispatchEmployment> employments, LocalDate birthDate,
                                         LocalDate start, LocalDate end) {
        if (start == null || (end != null && end.isBefore(start))) {
            return List.of();
        }
        TreeSet<LocalDate> boundaries = new TreeSet<>();
        for (EngineerDispatchEmployment row : employments == null
                ? List.<EngineerDispatchEmployment>of() : employments) {
            if (row.getValidFrom() != null) {
                boundaries.add(row.getValidFrom());
            }
            if (row.getValidTo() != null) {
                boundaries.add(row.getValidTo().plusDays(1));
            }
        }
        if (birthDate != null) {
            boundaries.add(sixtiethDay(birthDate));
        }
        List<Segment> result = new ArrayList<>();
        LocalDate from = start;
        LimitationExemptionType type = typeAt(employments, birthDate, start);
        for (LocalDate boundary : boundaries.tailSet(start, false)) {
            if (end != null && boundary.isAfter(end)) {
                break;
            }
            LimitationExemptionType next = typeAt(employments, birthDate, boundary);
            if (next != type) {
                result.add(new Segment(from, boundary.minusDays(1), type));
                from = boundary;
                type = next;
            }
        }
        result.add(new Segment(from, end, type));
        return result;
    }

    /** 基準日の判定と、対象外が始まった日。対象ならnull。 */
    public static AutomaticExemption automaticAt(List<EngineerDispatchEmployment> employments,
                                                 LocalDate birthDate, LocalDate start, LocalDate end,
                                                 LocalDate referenceDate) {
        if (referenceDate == null) {
            return null;
        }
        List<Segment> segments = segments(employments, birthDate, start, end);
        LocalDate exemptFrom = null;
        for (Segment segment : segments) {
            if (segment.type() == null) {
                exemptFrom = null;
            } else if (exemptFrom == null) {
                exemptFrom = segment.from();
            }
            if (segment.contains(referenceDate)) {
                return segment.type() == null ? null : new AutomaticExemption(
                        segment.type(), exemptFrom, segment.from().isAfter(start));
            }
        }
        return null;
    }

    /** 満60歳になる最初の日。うるう日生まれは年齢計算（ageAt）と同じ日にそろえる。 */
    private static LocalDate sixtiethDay(LocalDate birthDate) {
        LocalDate day = birthDate.plusYears(AGE_LIMIT);
        return WorkerSnapshotAssembler.ageAt(birthDate, day) >= AGE_LIMIT ? day : day.plusDays(1);
    }
}
