package com.ses.service.expense;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.entity.LearningPlan;
import com.ses.mapper.LearningPlanMapper;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;

/**
 * 経費の日付・金額と由来の共通規則（#640 / #645）。
 * 本人画面の申請・再申請だけでなく、汎用承認画面の再申請（adapter snapshot）と
 * 最終承認（adapter applyApproved）でも同じ判定を使うため、service実装の外へ置く。
 */
public final class ExpenseRequestRules {

    /**
     * 1件の経費として受け付ける上限（1,000万円、#640）。要員本人の交通費・立替経費と
     * 学習計画の研修費が対象で、999億円のような桁外れの入力（桁の打ち間違い）を400で返す。
     * 以前は金額カラム DECIMAL(14,0) の物理上限（#475）しか無く、物理上限以下なら申請できた。
     * 社内規程で別の上限が決まったらここ（と画面の max・文言）を変える。
     */
    public static final BigDecimal MAX_AMOUNT = new BigDecimal("10000000");

    private ExpenseRequestRules() {
    }

    /**
     * 経費日と金額の検証（#640）。発生済みの経費なので未来日は受け付けない（当日まで。
     * 学習計画の予定費用だけ {@code planned} で未来日を許す）。金額は1円以上・上限以下。
     */
    public static void validateDateAndAmount(LocalDate expenseDate, BigDecimal amount, boolean planned,
                                             Clock clock) {
        if (expenseDate == null) {
            throw BusinessException.of(400, "error.expense.dateRequired");
        }
        if (!planned && expenseDate.isAfter(LocalDate.now(clock))) {
            throw BusinessException.of(400, "error.expense.futureDate");
        }
        validateAmount(amount);
    }

    /** 金額だけの検証（承認snapshotの金額など、日付を持たない判定用）。 */
    public static void validateAmount(BigDecimal amount) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw BusinessException.of(400, "error.expense.invalidAmount");
        }
        // 円未満は保存時に丸められ、入力と違う金額になるため受け付けない（#1842）。
        if (amount.stripTrailingZeros().scale() > 0) {
            throw BusinessException.of(400, "error.expense.amountInteger");
        }
        if (amount.compareTo(MAX_AMOUNT) > 0) {
            throw BusinessException.of(400, "error.expense.amountTooLarge");
        }
    }

    /**
     * 学習計画の費用か（#645）。経費行に由来列は無く、計画側の
     * {@code t_learning_plan.expense_request_id} が唯一の参照であるため、そちらを正とする。
     * 計画が取消・却下でも参照は残る（その経費を本人編集で出し直すと計画と脱同期・二重になる）。
     */
    public static boolean isLearningPlanExpense(LearningPlanMapper planMapper, Long expenseId, String tenantId) {
        if (planMapper == null || expenseId == null) {
            return false;
        }
        Long count = planMapper.selectCount(new LambdaQueryWrapper<LearningPlan>()
                .eq(LearningPlan::getTenantId, tenantId)
                .eq(LearningPlan::getExpenseRequestId, expenseId));
        return count != null && count > 0;
    }
}
