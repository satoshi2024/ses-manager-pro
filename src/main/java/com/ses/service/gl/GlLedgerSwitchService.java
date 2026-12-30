package com.ses.service.gl;

import com.ses.dto.gl.GlSwitchDtos.View;

/**
 * 正式帳簿の切り替え（AC-10 #1574 切り替え部分・段8）。
 *
 * <p>第1期は freee が正式な帳簿で、本システムは控え。確認表の全項目
 * （自動3項目は実データ・実際の設定値で判定、手動項目はチェック）が揃い、期が確定済みになった時点で
 * 切り替えを実行し、以後は本システムが正式な帳簿になる。経費の会計連携先
 * （{@code expense.accounting.provider}）はシステム全体で1つの設定のため、
 * {@code ledger} でない間はどの法人も切り替えられない（複数法人の扱いは
 * admin-guide 8.1.3）。戻しは理由必須で、チェックを残したまま再切り替えできる
 * （自動項目は再切り替え時に再判定する）。切り替え後に第1期を再び開いても
 * 切り替え済みのまま変わらず、freee への送信停止も続く。戻すときは理由を付けて
 * 明示的に戻す（期の再開で自動的には戻らない）。</p>
 */
public interface GlLedgerSwitchService {

    /**
     * 確認表の現在状態。切り替え記録が無ければ PREPARING として返す（行は作らない）。
     * 全月一致の自動項目は期内の各月を比較サービスで再計算して判定するため、
     * 一致記録の後に数値が変わった月は RECHECK へ遷移して保存される。
     */
    View getView(Long legalEntityId, Long periodId);

    /**
     * 手動項目のチェック・メモを保存する。自動項目は保存できず 400。
     * version は画面が持った項目の version（未保存は -1）。null 以外が現在の値と
     * 違えば 409（null は未送信の旧クライアント互換で照合しない）。
     */
    View saveCheck(Long legalEntityId, Long periodId, String itemKey, boolean done, String note,
                   Integer version);
    /**
     * 全項目完了・期確定済み・未切り替えのときだけ切り替える。不備は 409。
     * 全月一致は実行時点でも各月を再計算し、再計算後も AGREED の月だけを数える。
     * version は画面が持った切り替え記録の version（記録なしは -1、null は互換）。
     */
    View executeSwitch(Long legalEntityId, Long periodId, Integer version);

    /**
     * 理由必須で切り替えを戻す。切り替え済みでなければ 409。
     * version は画面が持った切り替え記録の version（null は互換）。
     */
    View revertSwitch(Long legalEntityId, Long periodId, String reason, Integer version);

    /**
     * 指定法人が切り替え済み（本システムが正式な帳簿）か。
     * 送信停止等の判定用で、現在のログイン文脈に依存しない。
     */
    boolean isSwitched(String tenantId, Long legalEntityId);
}
