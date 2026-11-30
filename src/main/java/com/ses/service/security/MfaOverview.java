package com.ses.service.security;

import java.time.LocalDateTime;

/**
 * 本人の認証アプリ（TOTP）の状態。secret・回復コードは含まない。
 *
 * @param configured             登録済みか
 * @param enabledAt              登録した（し直した）日時
 * @param remainingRecoveryCodes 使っていない回復コードの数
 * @param reenrollRecommended    今の登録の後に回復コードを使った（認証アプリを失った可能性があり、登録し直しを勧める）か
 * @param restrictedUntil        今の登録が権限の高い操作の確認に使えるようになる日時（制限が無ければ null。
 *                               {@link MfaService#restrictedUntil}）
 */
public record MfaOverview(boolean configured, LocalDateTime enabledAt, int remainingRecoveryCodes,
                          boolean reenrollRecommended, LocalDateTime restrictedUntil) {
}
