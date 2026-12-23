package com.ses.dto.user;

/**
 * 個人情報の機能を使える管理者（privacy-admin・role-admin。#1017）の人数。
 *
 * @param available  この環境で数えるか（数える部品は本番の環境だけにある）
 * @param verifiable 照会できたか
 * @param count      今の人数（数えられない時は 0）
 * @param required   個人情報の機能を開くのに要る人数
 * @param satisfied  足りているか
 * @param reason     数えられない理由（IDP_UNREGISTERED: シングルサインオンの接続が未登録）。数えた時は null
 */
public record PrivacyAdministratorCountDto(boolean available, boolean verifiable, int count, int required,
                                           boolean satisfied, String reason) {

    public static final String IDP_UNREGISTERED = "IDP_UNREGISTERED";
}
