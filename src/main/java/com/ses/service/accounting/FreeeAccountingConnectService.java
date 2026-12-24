package com.ses.service.accounting;

import com.ses.entity.IntegrationConnection;

/**
 * freee会計接続（m_integration_connection）のOAuth認可を確定するサービス。
 *
 * <p>給与接続（t_freee_connection）と同じOAuth client・redirect URIを使うが、token pairは
 * 認可ごとに別発行して会計接続側へ保存する（freeeのrefresh tokenは使用ごとにrotationするため、
 * 1組のtokenを2つの保存先で共有すると片方のrefreshでもう片方が失効する）。</p>
 */
public interface FreeeAccountingConnectService {

    /**
     * 認可開始前の検証。現在tenantに属するfreee会計接続でなければ404相当のBusinessException。
     */
    IntegrationConnection requireConnectable(Long connectionId);

    /**
     * callback処理: 認可codeを交換し、freee会計の users/me で選択事業所を検証してから
     * 会計接続へtoken・事業所ID・事業所名を保存しCONNECTEDにする。
     * 既に別事業所へ紐付く接続は上書きしない（マッピングの外部IDが事業所固有のため）。
     */
    void completeAuthorization(Long connectionId, String code, Long userId);

    /**
     * 会計接続を解除する（#1183）。freee連携が有効ならaccess/refresh token双方をrevokeし、
     * 成功（または既に無効）を確認できた場合だけローカルのtokenを消してDISCONNECTEDにする。
     * 一時的なprovider障害ではローカル接続を残しBusinessExceptionを投げる（再実行可能）。
     * freee連携が無効の間はfreeeへ通信できないため、ローカルのtoken消去だけを行う
     * （緊急停止後に画面から確実に切り離せるようにする。freee側のtoken自体は期限で失効する）。
     * 既に未接続なら何もしない。
     */
    void disconnect(Long connectionId);
}
