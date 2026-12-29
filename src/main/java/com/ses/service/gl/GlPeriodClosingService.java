package com.ses.service.gl;

import com.ses.dto.gl.GlClosingDtos.MonthCloseRequest;
import com.ses.dto.gl.GlClosingDtos.MonthReopenRequest;
import com.ses.dto.gl.GlClosingDtos.MonthStatusView;
import com.ses.dto.gl.GlClosingDtos.PendingItemView;
import com.ses.dto.gl.GlClosingDtos.PeriodEventView;
import com.ses.entity.gl.GlPeriod;
import com.ses.entity.gl.GlPeriodMonth;

import java.time.LocalDate;
import java.util.List;

/** 会計の月の締め・期の確定・申告日ロック（AC-05 #1569）。 */
public interface GlPeriodClosingService {

    /**
     * 取引日に該当する会計期間を解決し、対象月の {@code t_gl_period_month} 行を
     * {@code FOR UPDATE} でロックした上で、月が OPEN であることを検証する。
     * 締め・確定済みなら 409 で拒否する。
     */
    GlPeriod lockAndAssertMonthOpen(String tenantId, Long legalEntityId, LocalDate txDate);

    /** 業務処理（入金登録・取消など）から呼ぶ月のオープン確認。スイッチOFF時は何もしない。 */
    void assertMonthOpenIfEnabled(String tenantId, Long legalEntityId, LocalDate txDate);

    /** 業務月次締めを解除する前に、会計締め済みの法人がないか確認する。スイッチOFF時は何もしない。 */
    void assertNoGlMonthClosedIfEnabled(String tenantId, String workMonth);

    /** 指定月が会計上 OPEN か（ロックなし確認）。 */
    boolean isMonthOpen(String tenantId, Long legalEntityId, LocalDate txDate);

    /** 対象月の締め状態と締める前の確認結果を返す。 */
    MonthStatusView getMonthStatus(Long legalEntityId, String workMonth);

    List<MonthStatusView> listPeriodMonths(Long legalEntityId, Long periodId);

    GlPeriodMonth closeMonth(MonthCloseRequest request);

    GlPeriodMonth reopenMonth(MonthReopenRequest request);

    GlPeriod finalizePeriod(Long periodId, String reason);

    /** 決算確定サービス（{@code finalizeAndCarryForward}）の内部専用: 検証・繰越完了後に期と全月の状態だけを FINALIZED へ遷移する。 */
    GlPeriod finalizePeriodStatusOnly(Long periodId, String reason);

    GlPeriod reopenPeriod(Long periodId, String reason);

    GlPeriod recordTaxFiledDate(Long periodId, LocalDate taxFiledDate, String reason);

    List<PeriodEventView> listEvents(Long legalEntityId, Long periodId);

    List<PendingItemView> listPendingItems(Long legalEntityId, String workMonth);

    PendingItemView ignorePendingItem(Long id, String reason);
}
