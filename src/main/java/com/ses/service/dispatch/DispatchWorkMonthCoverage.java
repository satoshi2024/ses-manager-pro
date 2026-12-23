package com.ses.service.dispatch;

import com.ses.common.constant.StatusConstants;
import com.ses.mapper.DispatchAnnualReportQueryMapper.ContractRow;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 派遣契約の稼働月に作業実績の行があるかの確認。
 * 事業報告書（#1028）とマージン率等の情報提供（#1027）で同じ数え方を使う。
 */
public final class DispatchWorkMonthCoverage {

    private DispatchWorkMonthCoverage() {
    }

    /** 契約が期間（両端を含む）に重なるか。 */
    public static boolean overlaps(ContractRow contract, LocalDate from, LocalDate to) {
        return contract.getStartDate() != null
                && !contract.getStartDate().isAfter(to)
                && (contract.getEndDate() == null || !contract.getEndDate().isBefore(from));
    }

    /** 契約×月の照合用の値。 */
    public static String key(Long contractId, String workMonth) {
        return contractId + "|" + workMonth;
    }

    /**
     * 期間のうち、契約が続いているのに作業実績の行が無い月（YYYY-MM）。
     * 準備中の契約は実績を作れないため対象にしない。休みで稼働が無い月は0時間の実績を作る。
     *
     * @param recordKeys 実績のある契約×月（{@link #key}。状態を問わない）
     */
    public static List<String> missingMonths(ContractRow contract, YearMonth from, YearMonth to,
                                             Set<String> recordKeys) {
        List<String> months = new ArrayList<>();
        if (StatusConstants.CONTRACT_PREPARING.equals(contract.getContractStatus())) {
            return months;
        }
        for (YearMonth month = from; !month.isAfter(to); month = month.plusMonths(1)) {
            if (overlaps(contract, month.atDay(1), month.atEndOfMonth())
                    && !recordKeys.contains(key(contract.getContractId(), month.toString()))) {
                months.add(month.toString());
            }
        }
        return months;
    }
}
