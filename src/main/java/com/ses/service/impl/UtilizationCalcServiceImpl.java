package com.ses.service.impl;

import com.ses.common.constant.RenewalState;
import com.ses.common.constant.StatusConstants;
import com.ses.entity.Contract;
import com.ses.entity.Engineer;
import com.ses.service.UtilizationCalcService;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * 稼働率の共通集計基準サービス実装(純粋ロジック、DBアクセス無し)。
 *
 * @see UtilizationCalcService 集計基準の定義
 */
@Service
public class UtilizationCalcServiceImpl implements UtilizationCalcService {

    @Override
    public boolean isActiveInMonth(List<Contract> engineerContracts, YearMonth month, boolean assumeRenew) {
        if (engineerContracts == null || engineerContracts.isEmpty()) {
            return false;
        }
        LocalDate monthStart = month.atDay(1);
        LocalDate monthEnd = month.atEndOfMonth();

        for (Contract c : engineerContracts) {
            String status = c.getStatus();
            if (!StatusConstants.CONTRACT_ACTIVE.equals(status)
                    && !StatusConstants.CONTRACT_PREPARING.equals(status)
                    && !StatusConstants.CONTRACT_ENDED.equals(status)) {
                continue;
            }
            // 準備中は契約開始前の見込みなので、将来月だけ数える。当月以前に数えると、まだ稼働していない
            // 待機要員で全社稼働率が100%になる（売上は準備中を含まないため画面内で食い違う）。
            if (StatusConstants.CONTRACT_PREPARING.equals(status) && !month.isAfter(YearMonth.now())) {
                continue;
            }
            if (c.getStartDate() == null || c.getStartDate().isAfter(monthEnd)) {
                continue;
            }
            if (c.getEndDate() == null) {
                return true;
            }
            if (!c.getEndDate().isBefore(monthStart)) {
                return true;
            }
            // 終了日が対象月より前でも、自動更新契約は更新継続とみなす(将来月の見込み)。
            if ((StatusConstants.CONTRACT_ACTIVE.equals(status) || StatusConstants.CONTRACT_PREPARING.equals(status))
                    && assumeRenew
                    && Integer.valueOf(1).equals(c.getAutoRenew())
                    && !RenewalState.DECISION_END.equals(c.getRenewalDecision())) {
                return true;
            }
        }
        return false;
    }

    @Override
    public UtilizationSnapshot calc(YearMonth month, List<Engineer> engineers,
                                    Map<Long, List<Contract>> contractsByEngineer, boolean assumeRenew) {
        if (engineers == null || engineers.isEmpty()) {
            return new UtilizationSnapshot(0, 0, 0, 0.0);
        }
        Map<Long, List<Contract>> byEngineer = contractsByEngineer != null ? contractsByEngineer : Collections.emptyMap();

        // 退社済みは退社した月以降の在籍母数から外す（#697）。退社前の月は従来どおり数える。
        java.time.LocalDate monthEnd = month.atEndOfMonth();
        List<Engineer> enrolled = engineers.stream()
                .filter(e -> e.getResignedAt() == null || e.getResignedAt().isAfter(monthEnd))
                .toList();
        if (enrolled.isEmpty()) {
            return new UtilizationSnapshot(0, 0, 0, 0.0);
        }
        int totalCount = enrolled.size();
        int workingCount = 0;
        for (Engineer e : enrolled) {
            List<Contract> engContracts = byEngineer.getOrDefault(e.getId(), Collections.emptyList());
            if (isActiveInMonth(engContracts, month, assumeRenew)) {
                workingCount++;
            }
        }

        int benchCount = Math.max(0, totalCount - workingCount);
        double rate = (double) workingCount / totalCount * 100.0;
        return new UtilizationSnapshot(workingCount, benchCount, totalCount, Math.round(rate * 10.0) / 10.0);
    }
}
