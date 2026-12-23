package com.ses.service.compliance;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 派遣元管理台帳の保存期限の計算（#1023、派遣法37条2項）。
 *
 * <ul>
 *   <li>派遣の終了日から3年。</li>
 *   <li>同じ事業所・組織単位で次の派遣との間が3か月以下なら続いていると見て、
 *       最後の終了日から数える。例: 終了2027-03-31、次開始2027-07-01は継続、
 *       2027-07-02は継続しない（3か月は終了日の翌日から数える）。</li>
 *   <li>派遣が続いている間は期限を決めず「派遣中」とする。</li>
 *   <li>教育訓練・キャリアコンサルティングの記録がある場合は、
 *       労働契約の終了日から3年と遅い方を使う。労働契約が続いている間は
 *       その期限が決まらないため、文書台帳の保存期限は未確定（null）にして
 *       廃棄候補にしない。</li>
 *   <li>期限が来ても自動で消さない。廃棄は文書台帳の既存の流れと
 *       PrivacyHoldPathGuard を通す。</li>
 * </ul>
 *
 * 日の数え方（終了日の翌日から数えるか）は社労士・労働局への確認点として残す。
 */
public final class DispatchLedgerRetention {

    private DispatchLedgerRetention() {
    }

    /** 同じ事業所・組織単位への派遣1件の期間。 */
    public record Period(Long workplaceId, Long workplaceUnitId, LocalDate from, LocalDate to) {
    }

    /**
     * 保存期限の計算結果。
     *
     * @param ongoingDispatch   派遣が続いている（期限は未確定）
     * @param dispatchDueDate   派遣終了（継続の最後）から3年の日（派遣中は見込み）
     * @param employmentDueDate 労働契約終了から3年の日。記録が無い・契約継続中はnull
     * @param dueDate           台帳へ印字する保存期限（遅い方）。未確定ならnull
     * @param retentionUntil    文書台帳へ固定する保存期限。未確定の要素があればnull
     * @param continued         3か月以内の次の派遣で継続と見たか
     * @param chainEndDate      継続と見た最後の派遣終了日
     */
    public record Result(boolean ongoingDispatch, LocalDate dispatchDueDate,
                         LocalDate employmentDueDate, LocalDate dueDate,
                         LocalDate retentionUntil, boolean continued,
                         LocalDate chainEndDate) {
    }

    /**
     * @param current          対象の派遣（事業所・組織単位・期間）
     * @param sameWorkerPeriods 同じ派遣労働者の派遣期間の全部（対象を含む）
     * @param employmentEnd    労働契約の終了日（継続中・無期はnull）
     * @param hasTrainingOrConsulting 教育訓練・相談の有効な記録があるか
     * @param today            基準日
     */
    public static Result compute(Period current, List<Period> sameWorkerPeriods,
                                 LocalDate employmentEnd, boolean hasTrainingOrConsulting,
                                 LocalDate today) {
        if (current == null || current.to() == null) {
            // 終了日が無い派遣は続いているものとして期限を決めない。
            return new Result(true, null, null, null, null, false,
                    current == null ? null : current.to());
        }
        List<Period> chain = new ArrayList<>();
        chain.add(current);
        LocalDate chainEnd = current.to();
        boolean continued = false;
        List<Period> candidates = new ArrayList<>();
        for (Period period : sameWorkerPeriods == null ? List.<Period>of() : sameWorkerPeriods) {
            if (period == null || period.from() == null || period.to() == null) {
                continue;
            }
            if (current.workplaceId() == null
                    || !java.util.Objects.equals(period.workplaceId(), current.workplaceId())
                    || !java.util.Objects.equals(period.workplaceUnitId(),
                            current.workplaceUnitId())) {
                continue;
            }
            candidates.add(period);
        }
        candidates.sort(Comparator.comparing(Period::from));
        boolean extended = true;
        while (extended) {
            extended = false;
            for (Period period : candidates) {
                if (chain.contains(period)) {
                    continue;
                }
                // 間が3か月以下（終了日の翌日から3か月以内に次が始まる）なら継続。
                // 月末の切り詰めを避けるため、抵触日の計算と同じく先に1日足す。
                if (!period.from().isAfter(chainEnd.plusDays(1).plusMonths(3))
                        && period.to().isAfter(chainEnd)) {
                    chain.add(period);
                    chainEnd = period.to();
                    continued = true;
                    extended = true;
                }
            }
        }
        boolean ongoing = today != null && !chainEnd.isBefore(today);
        // 期限そのものは継続の最後の終了日から数えて出す（派遣中は見込み）。
        // 文書台帳へ固定する保存期限は、派遣が終わるまで未確定にして廃棄候補にしない。
        LocalDate dispatchDue = chainEnd.plusYears(3);
        LocalDate employmentDue = hasTrainingOrConsulting && employmentEnd != null
                ? employmentEnd.plusYears(3) : null;
        LocalDate due = dispatchDue;
        if (employmentDue != null && (due == null || employmentDue.isAfter(due))) {
            due = employmentDue;
        }
        // 労働契約が続いていて訓練・相談記録がある間は、遅い方が決まらない。
        boolean employmentPending = hasTrainingOrConsulting && employmentEnd == null;
        LocalDate retentionUntil = ongoing || employmentPending ? null : due;
        return new Result(ongoing, dispatchDue, employmentDue, due, retentionUntil,
                continued, chainEnd);
    }
}
