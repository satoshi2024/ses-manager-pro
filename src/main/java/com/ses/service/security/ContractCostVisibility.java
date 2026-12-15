package com.ses.service.security;

import com.ses.dto.WorkRecordGridDto;
import com.ses.dto.dashboard.ContractProfitDto;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;

/**
 * 契約原価（{@code contract.cost.view}）の閲覧可否と、原価・原価から計算した値の伏せ方（#626・#636）。
 *
 * <p>契約一覧・詳細・Excel出力だけが確認していたため、利益分析や勤怠グリッドから
 * 契約ごとの原価がそのまま返っていた。原価を持つDTOを返す経路はここを通す。
 * 粗利額・粗利率・支払額は売上と合わせると原価が復元できるため一緒に伏せる。
 */
public final class ContractCostVisibility {

    public static final String ACTION = "contract.cost.view";

    private ContractCostVisibility() {
    }

    /**
     * 現在の認証で原価を見られるか。認可beanが未配線のテストsliceでは従来どおり制限しない
     * （本番では {@link AuthorizationService} が常に存在する）。
     */
    public static boolean canView(AuthorizationService authorizationService, Authentication authentication) {
        return authorizationService == null || authorizationService.isAllowed(authentication, ACTION);
    }

    public static boolean canViewCurrent(AuthorizationService authorizationService) {
        return canView(authorizationService,
                SecurityContextHolder.getContext().getAuthentication());
    }

    public static void maskProfitAnalysis(List<ContractProfitDto> rows) {
        if (rows == null) {
            return;
        }
        for (ContractProfitDto row : rows) {
            row.setCostPrice(null);
            row.setGrossProfitAmount(null);
            row.setGrossProfitRate(null);
        }
    }

    public static void maskWorkRecordGrid(List<WorkRecordGridDto> rows) {
        if (rows == null) {
            return;
        }
        for (WorkRecordGridDto row : rows) {
            row.setCostPrice(null);
            row.setPaymentAmount(null);
        }
    }
}
