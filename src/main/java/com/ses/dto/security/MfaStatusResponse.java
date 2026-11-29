package com.ses.dto.security;

import java.time.LocalDateTime;

/**
 * 現在ユーザーのMFA状態。secretやrecovery codeは含めない。
 *
 * @param required               認証アプリを使える（使う必要がある）主体か
 * @param configured             登録済みか
 * @param pending                第二要素の前のsessionか
 * @param verified               このsessionで本人が第二要素を確かめたか
 * @param method                 確かめた方法（TOTP・RECOVERY_CODE。確かめていなければnull）
 * @param enabledAt              登録した日時
 * @param remainingRecoveryCodes 使っていない回復コードの数
 * @param reenrollRecommended    今の登録の後に回復コードを使った（登録し直しを勧める）か
 */
public record MfaStatusResponse(
        boolean required,
        boolean configured,
        boolean pending,
        boolean verified,
        String method,
        LocalDateTime enabledAt,
        int remainingRecoveryCodes,
        boolean reenrollRecommended) {
}
