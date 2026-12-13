package com.ses.privacy.production.retention.hold;

import java.util.List;

/**
 * hold 開始の要求（{@code POST /api/privacy/holds}）。subject 参照は本文だけで受け取り、URL には入れない
 * （API の監査は URI を記録するため）。理由本文は保存せず SHA-256 だけを projection に残す。
 *
 * @param targetType            {@code SUBJECT} / {@code DATA_ELEMENT}
 * @param subjectRef            SUBJECT のとき {@code <種別>:<ID>}
 * @param dataElementId         DATA_ELEMENT のとき data element ID
 * @param reasonCode            理由コード（英大文字・数字・下線）
 * @param reasonText            理由本文（hash だけを保存する）
 * @param ticketRef             外部 ticket 参照
 * @param acknowledgePurgeStop  DATA_ELEMENT のとき、その element の purge が解除の開放まで止まることの確認（true 必須）
 * @param unattributableChoices SUBJECT のとき、帰属できない element ごとの選択（全 element に1件ずつ。既定値なし）
 * @param startAdditionalDataElementHolds SUBJECT のとき、{@code DATA_ELEMENT_HOLD} を選んだ未保全の element の
 *                                        DATA_ELEMENT hold も同じ要求で開始するか（#394）。true のときは本人と追加分の
 *                                        全てを検査してから開始し、検査で拒否されればどれも開始しない。
 *                                        {@code acknowledgePurgeStop=true} が必須
 */
public record PrivacyHoldStartRequest(String targetType, String subjectRef, String dataElementId, String reasonCode,
                                      String reasonText, String ticketRef, Boolean acknowledgePurgeStop,
                                      List<ElementChoice> unattributableChoices,
                                      Boolean startAdditionalDataElementHolds) {

    /** 追加の DATA_ELEMENT hold を開始しない従来の要求。 */
    public PrivacyHoldStartRequest(String targetType, String subjectRef, String dataElementId, String reasonCode,
                                   String reasonText, String ticketRef, Boolean acknowledgePurgeStop,
                                   List<ElementChoice> unattributableChoices) {
        this(targetType, subjectRef, dataElementId, reasonCode, reasonText, ticketRef, acknowledgePurgeStop,
                unattributableChoices, null);
    }

    /** 帰属できない element の選択（{@code DATA_ELEMENT_HOLD} / {@code ACCEPT_RISK}）。 */
    public record ElementChoice(String dataElementId, String choice) {
    }
}
