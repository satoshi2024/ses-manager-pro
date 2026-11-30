package com.ses.dto.security;

import java.time.LocalDateTime;

/**
 * 現在ユーザーのMFA状態。secretやrecovery codeは含めない。このsessionで本人が第二要素を確かめるまでは、{@code configured} と
 * {@code pending} だけを返す（パスワードだけを知る人に、登録の日時・回復コードの残数・使用の有無を見せない。ENT-AUTH-D2 P3-7）。
 *
 * @param required               認証アプリを使える（使う必要がある）主体か（確かめるまではnull）
 * @param configured             登録済みか
 * @param pending                第二要素の前のsessionか
 * @param verified               このsessionで本人が第二要素を確かめたか
 * @param method                 確かめた方法（TOTP・RECOVERY_CODE。確かめるまではnull）
 * @param enabledAt              登録した日時（確かめるまではnull）
 * @param remainingRecoveryCodes 使える回復コードの数（確かめるまではnull）
 * @param reenrollRecommended    今の登録の後に回復コードを使った（登録し直しを勧める）か（確かめるまではnull）
 * @param restrictedUntil        権限の高い操作の確認に使えるようになる日時（制限が無い・確かめるまではnull）
 */
public record MfaStatusResponse(
        Boolean required,
        boolean configured,
        boolean pending,
        boolean verified,
        String method,
        LocalDateTime enabledAt,
        Integer remainingRecoveryCodes,
        Boolean reenrollRecommended,
        LocalDateTime restrictedUntil) {

    /** 第二要素を確かめる前の応答。 */
    public static MfaStatusResponse beforeSecondFactor(boolean configured, boolean pending) {
        return new MfaStatusResponse(null, configured, pending, false, null, null, null, null, null);
    }
}
