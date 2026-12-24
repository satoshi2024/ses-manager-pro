package com.ses.service.dispatch;

import com.ses.common.exception.BusinessException;

/**
 * 派遣管理（マージン率・事業報告）の事業年度の範囲（#1117）。
 * 画面の入力欄の min/max（2000〜2100）と同じ範囲をサーバーでも守り、
 * 範囲外は集計せず入力エラー（400）で止める。空欄は画面が 0 として送るため、
 * 0 もここで弾く。
 */
public final class DispatchFiscalYear {

    public static final int MIN = 2000;
    public static final int MAX = 2100;

    private DispatchFiscalYear() {
    }

    /** 未指定・範囲外なら messageKey の400。 */
    public static void requireInRange(Integer fiscalYear, String messageKey) {
        if (fiscalYear == null || fiscalYear < MIN || fiscalYear > MAX) {
            throw BusinessException.of(400, messageKey);
        }
    }

    /** 一覧の絞り込み用。未指定（null）は許し、指定があれば範囲を守る。 */
    public static void requireInRangeIfPresent(Integer fiscalYear, String messageKey) {
        if (fiscalYear != null) {
            requireInRange(fiscalYear, messageKey);
        }
    }
}
