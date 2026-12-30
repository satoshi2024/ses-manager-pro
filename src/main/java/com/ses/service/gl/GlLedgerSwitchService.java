package com.ses.service.gl;

import com.ses.dto.gl.GlSwitchDtos.View;

/**
 * 正式帳簿の切り替え（AC-10 #1574 切り替え部分・段8）。
 *
 * <p>第1期は freee が正式な帳簿で、本システムは控え。確認表の全項目
 * （自動2項目は実データで判定、手動項目は勾選）が揃い、期が確定済みになった時点で
 * 切り替えを実行し、以後は本システムが正式な帳簿になる。戻しは理由必須で、
 * 勾選を残したまま再切り替えできる（自動項目は再切り替え時に再判定する）。</p>
 */
public interface GlLedgerSwitchService {

    /** 確認表の現在状態。切り替え記録が無ければ PREPARING として返す（行は作らない）。 */
    View getView(Long legalEntityId, Long periodId);

    /** 手動項目の勾選・メモを保存する。自動項目は保存できず 400。 */
    View saveCheck(Long legalEntityId, Long periodId, String itemKey, boolean done, String note);

    /** 全項目完了・期確定済み・未切り替えのときだけ切り替える。不備は 409。 */
    View executeSwitch(Long legalEntityId, Long periodId);

    /** 理由必須で切り替えを戻す。切り替え済みでなければ 409。 */
    View revertSwitch(Long legalEntityId, Long periodId, String reason);

    /**
     * 指定法人が切り替え済み（本システムが正式な帳簿）か。
     * 送信停止等の判定用で、現在のログイン文脈に依存しない。
     */
    boolean isSwitched(String tenantId, Long legalEntityId);
}
