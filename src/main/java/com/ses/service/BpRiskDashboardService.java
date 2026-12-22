package com.ses.service;

import com.ses.dto.bpcompany.BpRiskSummaryDto;

public interface BpRiskDashboardService {

    BpRiskSummaryDto getRiskSummary();

    int generateRiskNotifications();

    /** 法適用区分が未確認 */
    String RISK_UNCHECKED = "UNCHECKED";
    /** 支払期日が法務設定上限を超える */
    String RISK_PAYMENT = "PAYMENT";

    /** リスクに当たるBP会社のID（通知から開く一覧の絞り込み。#991）。未知の値は空。 */
    java.util.Set<Long> getRiskCompanyIds(String risk);
}
