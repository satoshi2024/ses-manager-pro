package com.ses.service.labor;

import com.ses.entity.LaborCondition;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 有期契約の期限計算（#1259 MR-06）。DBから離した計算だけの部品。
 *
 * <ul>
 *   <li>雇止め予告: 更新3回以上、または1年を超えて続けて雇っている人の契約を
 *       更新しないときは、終わる30日前までに予告する。「更新しない」と先に
 *       明示した契約（renewalType=NONE）は除く。</li>
 *   <li>無期転換: 通算5年を超える契約で申し込める。通算は2013-04-01以後に
 *       始まった契約から数える。特例（高度専門は10年、定年後は特例期間中は
 *       対象外）は認定の記録がある人だけに使う。</li>
 *   <li>クーリング: 契約の間に空きがある人は自動で通算にもリセットにもせず
 *       「確認が必要」とし、HRの判断（RESET / CONTINUOUS）で決める。</li>
 * </ul>
 */
public final class LaborDeadlineCalculator {

    public static final LocalDate CONVERSION_COUNTING_START = LocalDate.of(2013, 4, 1);

    private LaborDeadlineCalculator() {
    }

    public record Result(
            LaborCondition latest,
            int renewalCount,
            LocalDate continuousStartDate,
            boolean coolingNeedsConfirmation,
            boolean nonRenewalNoticeRequired,
            LocalDate nonRenewalNoticeDeadline,
            boolean conversionApplicable,
            LocalDate conversionEligibleFrom) {
    }

    private record Period(LocalDate start, LocalDate end) {
    }

    /**
     * @param confirmedVersions 確定した版（順不同でよい）
     * @param coolingJudgment   HRのクーリング判断（RESET / CONTINUOUS / null=未判断）
     */
    public static Result calculate(List<LaborCondition> confirmedVersions, String coolingJudgment) {
        List<LaborCondition> confirmed = confirmedVersions == null ? List.of()
                : confirmedVersions.stream()
                        .filter(c -> LaborCondition.STATUS_CONFIRMED.equals(c.getStatus()))
                        .sorted(Comparator.comparing(LaborCondition::getEffectiveFrom)
                                .thenComparing(LaborCondition::getId,
                                        Comparator.nullsLast(Comparator.naturalOrder())))
                        .toList();
        if (confirmed.isEmpty()) {
            return new Result(null, 0, null, false, false, null, false, null);
        }
        LaborCondition latest = confirmed.get(confirmed.size() - 1);

        // 契約期間の重複（変更の版など）を除いた期間の一覧。
        List<Period> periods = new ArrayList<>();
        for (LaborCondition c : confirmed) {
            if (!LaborCondition.TERM_FIXED.equals(c.getTermType())
                    || c.getContractStartDate() == null || c.getContractEndDate() == null) {
                continue;
            }
            Period period = new Period(c.getContractStartDate(), c.getContractEndDate());
            if (!periods.contains(period)) {
                periods.add(period);
            }
        }
        periods.sort(Comparator.comparing(Period::start));
        int renewalCount = Math.max(0, periods.size() - 1);

        // 通算の開始日: 台帳の値があればそれ、無ければ2013-04-01以後の最初の契約開始日。
        LocalDate continuousStart = latest.getContinuousStartDate();
        if (continuousStart == null) {
            continuousStart = periods.stream()
                    .map(Period::start)
                    .filter(start -> !start.isBefore(CONVERSION_COUNTING_START))
                    .findFirst().orElse(null);
        } else if (continuousStart.isBefore(CONVERSION_COUNTING_START)) {
            LocalDate firstCounted = periods.stream()
                    .map(Period::start)
                    .filter(start -> !start.isBefore(CONVERSION_COUNTING_START))
                    .findFirst().orElse(null);
            continuousStart = firstCounted;
        }

        // クーリング: 期間の間に空きがあるか。
        LocalDate gapRestart = null;
        for (int i = 1; i < periods.size(); i++) {
            LocalDate previousEnd = periods.get(i - 1).end();
            LocalDate nextStart = periods.get(i).start();
            if (nextStart.isAfter(previousEnd.plusDays(1))) {
                gapRestart = nextStart;
            }
        }
        boolean coolingNeedsConfirmation = gapRestart != null && coolingJudgment == null;
        if (gapRestart != null && "RESET".equals(coolingJudgment)) {
            continuousStart = gapRestart.isBefore(CONVERSION_COUNTING_START)
                    ? continuousStart : gapRestart;
        }

        boolean fixedLatest = LaborCondition.TERM_FIXED.equals(latest.getTermType())
                && latest.getContractEndDate() != null;
        boolean noticeRequired = false;
        LocalDate noticeDeadline = null;
        if (fixedLatest && !"NONE".equals(latest.getRenewalType())) {
            boolean overOneYear = continuousStart != null
                    && !latest.getContractEndDate().isBefore(continuousStart.plusYears(1));
            if (renewalCount >= 3 || overOneYear) {
                noticeRequired = true;
                noticeDeadline = latest.getContractEndDate().minusDays(30);
            }
        }

        boolean conversionApplicable = false;
        LocalDate conversionEligibleFrom = null;
        if (fixedLatest && continuousStart != null && !coolingNeedsConfirmation) {
            int thresholdYears = 5;
            boolean exceptionApplies = latest.getSpecialExceptionType() != null
                    && !"NONE".equals(latest.getSpecialExceptionType())
                    && latest.getSpecialExceptionDetail() != null
                    && !latest.getSpecialExceptionDetail().isBlank();
            if (exceptionApplies && "HIGHLY_SKILLED".equals(latest.getSpecialExceptionType())) {
                thresholdYears = 10;
            }
            boolean postRetirementException = exceptionApplies
                    && "POST_RETIREMENT".equals(latest.getSpecialExceptionType())
                    && (latest.getSpecialExceptionEndDate() == null
                    || !latest.getSpecialExceptionEndDate().isBefore(latest.getContractEndDate()));
            if (!postRetirementException) {
                LocalDate thresholdDate = continuousStart.plusYears(thresholdYears);
                // 通算が閾値を「超える」契約（終了日が閾値日以後）で申し込める。
                if (!latest.getContractEndDate().isBefore(thresholdDate)) {
                    conversionApplicable = true;
                    conversionEligibleFrom = latest.getContractStartDate();
                }
            }
        }
        return new Result(latest, renewalCount, continuousStart, coolingNeedsConfirmation,
                noticeRequired, noticeDeadline, conversionApplicable, conversionEligibleFrom);
    }
}
